"""
The whole htdemucs separation around the ONNX core, in plain NumPy.

This is the specification the phone's C++ code follows, step by step, and what
its tests compare against. It reproduces what the desktop runs
(`demucs -n htdemucs --overlap 0.1`, through `demucs/api.py` and
`demucs/apply.py`) except the random shift: the phone uses none
(`shifts=0`), so its output is deterministic. With `shifts=1` (the desktop's
default) the input is moved by a random 0-0.5 s before separation, which is
why two desktop runs don't give the same samples either.

Steps:
1. Normalize the whole song by the mean and standard deviation of its mono mix.
2. Cut it into segments of 343980 samples (7.8 s), one every 90 % of that
   (overlap 0.1); the last one is padded with zeros.
3. For each segment: spectrogram (`spec`), the ONNX core, then the sources'
   spectrograms back to sound (`ispec`) plus the time branch.
4. Blend the segments with triangular weights, divide by the summed weights.
5. Undo the normalization.
"""

import math

import numpy as np

SAMPLE_RATE = 44100
SEGMENT = 343980  # int(Fraction(39, 5) * 44100), the model's training length
NFFT = 4096
HOP = 1024
SOURCES = ("drums", "bass", "other", "vocals")  # htdemucs' output order
SOURCES_6S = ("drums", "bass", "other", "vocals", "guitar", "piano")  # htdemucs_6s' (the app's)

# torch.hann_window(4096) is periodic
WINDOW = (0.5 - 0.5 * np.cos(2 * np.pi * np.arange(NFFT) / NFFT)).astype(np.float64)


def _reflect_pad(x, left, right):
    return np.pad(x, ((0, 0), (left, right)), mode="reflect")


def _stft(x):
    """torch.stft(n_fft=4096, hop=1024, hann, normalized=True, center=True, reflect), x: (C, N)."""
    x = _reflect_pad(x, NFFT // 2, NFFT // 2)
    frames = 1 + (x.shape[-1] - NFFT) // HOP
    idx = np.arange(NFFT)[None, :] + HOP * np.arange(frames)[:, None]
    seg = x[:, idx] * WINDOW  # (C, frames, NFFT)
    z = np.fft.rfft(seg, axis=-1) / math.sqrt(NFFT)  # (C, frames, 2049)
    return np.transpose(z, (0, 2, 1))  # (C, 2049, frames)


def _istft(z, length):
    """torch.istft(n_fft=4096, hop=1024, hann, normalized=True, center=True, length), z: (..., 2049, T)."""
    *other, freqs, frames = z.shape
    z = z.reshape(-1, freqs, frames)
    seg = np.fft.irfft(np.transpose(z, (0, 2, 1)) * math.sqrt(NFFT), n=NFFT, axis=-1)
    seg = seg * WINDOW  # (K, T, NFFT)
    total = NFFT + HOP * (frames - 1)
    y = np.zeros((z.shape[0], total))
    env = np.zeros(total)
    for t in range(frames):
        y[:, t * HOP:t * HOP + NFFT] += seg[:, t]
        env[t * HOP:t * HOP + NFFT] += WINDOW ** 2
    start = NFFT // 2
    y = y[:, start:start + length]
    env = env[start:start + length]
    if y.shape[-1] < length:
        raise ValueError("istft: not enough frames for the requested length")
    y = y / np.where(env > 1e-11, env, 1.0)
    return y.reshape(*other, length)


def spec(segment):
    """HTDemucs._spec then _magnitude: (2, L) -> complex (2, 2048, T) and mag (1, 4, 2048, T)."""
    length = segment.shape[-1]
    le = int(math.ceil(length / HOP))
    pad = HOP // 2 * 3
    x = _reflect_pad(segment, pad, pad + le * HOP - length)
    z = _stft(x)[:, :-1, :]
    assert z.shape[-1] == le + 4
    z = z[..., 2:2 + le]
    mag = np.stack([z.real, z.imag], axis=1).reshape(1, 4, z.shape[1], le)  # ch0 re, ch0 im, ch1 re, ch1 im
    return z, mag.astype(np.float32)


def ispec(spec_out, length):
    """HTDemucs._mask (cac) then _ispec: (1, S, 4, 2048, T) -> (S, 2, length)."""
    _, S, _, Fr, T = spec_out.shape
    m = spec_out.reshape(S, 2, 2, Fr, T).astype(np.float64)
    z = m[:, :, 0] + 1j * m[:, :, 1]  # (S, 2, Fr, T)
    z = np.pad(z, ((0, 0), (0, 0), (0, 1), (2, 2)))
    pad = HOP // 2 * 3
    le = HOP * int(math.ceil(length / HOP)) + 2 * pad
    x = _istft(z, le)
    return x[..., pad:pad + length]


def separate_segment(segment, core):
    """One segment of SEGMENT samples, (2, SEGMENT) -> (S, 2, SEGMENT)."""
    assert segment.shape == (2, SEGMENT)
    _, mag = spec(segment)
    spec_out, wave_out = core(segment[None].astype(np.float32), mag)
    return ispec(spec_out, SEGMENT) + wave_out[0].astype(np.float64)


def segment_offsets(length, overlap=0.1):
    stride = int((1 - overlap) * SEGMENT)
    return list(range(0, length, stride))


def transition_weight():
    half = SEGMENT // 2
    w = np.concatenate([np.arange(1, half + 1), np.arange(SEGMENT - half, 0, -1)]).astype(np.float64)
    return w / w.max()


def separate(wav, core, overlap=0.1, progress=None):
    """wav: (2, N) float at 44100 Hz -> (S, 2, N). core(mix, mag) -> (spec, wave)."""
    wav = wav.astype(np.float64)
    ref = wav.mean(0)
    mean = ref.mean()
    std = ref.std(ddof=1) + 1e-8  # torch's std is the unbiased one
    mix = (wav - mean) / std

    n = mix.shape[-1]
    out = None  # (sources, 2, n): as many sources as the model gives (4, or 6 for htdemucs_6s)
    sum_weight = np.zeros(n)
    weight = transition_weight()
    offsets = segment_offsets(n, overlap)
    for i, offset in enumerate(offsets):
        length = min(SEGMENT, n - offset)
        # TensorChunk.padded: the window grows around the segment, centered, and
        # takes the song's own samples there; zeros only outside the song. (The
        # last segment so gets real audio before it, not silence.)
        delta = SEGMENT - length
        left = delta // 2
        start = offset - left
        lo, hi = max(0, start), min(n, start + SEGMENT)
        padded = np.pad(mix[:, lo:hi], ((0, 0), (lo - start, start + SEGMENT - hi)))
        res = separate_segment(padded, core)
        res = res[..., left:left + length]  # center_trim
        if out is None:
            out = np.zeros((res.shape[0], 2, n))
        out[..., offset:offset + length] += weight[:length] * res
        sum_weight[offset:offset + length] += weight[:length]
        if progress:
            progress(i + 1, len(offsets))
    assert sum_weight.min() > 0
    out /= sum_weight
    return out * std + mean
