"""
Chord recognition as the desktop does it (lv_chordia 1.1.0 on librosa 1.0), in
plain NumPy around the ONNX model: the specification the phone's C++ follows
(app/src/main/cpp/chords/), and what its tests compare against.

Input: the bass + other mix, mono, 22050 Hz, float32 (what librosa.load gives
lv_chordia). Steps:
1. Tuning (librosa.estimate_tuning): spectral peaks between 150 and 4000 Hz,
   how far each is from the 36-per-octave grid, the most common offset in
   0.01-bin steps. The CQT's lowest frequency moves by it, so the filters
   depend on the song and are built at run time.
2. The hybrid CQT (librosa.hybrid_cqt, as lv_chordia's CQTV2 asks for it):
   288 bins from F#0, 36 per octave, one frame every 512 samples.
   - The top 50 bins (short filters) are a "pseudo CQT": filter magnitudes
     applied to the magnitude of a 1024-point Hann STFT.
   - The other 238 are a real CQT, an octave (36 bins) at a time from the top,
     each octave on the signal halved again in sample rate (after a first
     halving before the top octave): one 512-point rectangular-window STFT per
     octave and the filters' (sparse) spectra.
   librosa halves the sample rate with soxr (LGPL, not usable here). We use our
   own linear-phase filter with the same passband (flat to 91.3 % of the new
   Nyquist) and stopband (< -130 dB from 100 %), see decimate2().
3. The network (chordnet.onnx, export_chordnet.py): the 5 ChordNet models over
   the whole song, their 100 probabilities per frame averaged.
4. The HMM (lv_chordia's XHMMDecoder): per frame, each of the 301 chords
   (chord_table.json) scores the sum of the logs of its parts' probabilities;
   Viterbi, where changing chord costs 30; then frames → segments.

Everything is computed in the precision librosa and lv_chordia use (float32
where they do), so the results match theirs, not only approximately.

lv_chordia is MIT-licensed (Copyright (c) 2023 Music X Lab); librosa is ISC-licensed
(Copyright (c) 2013--2026, librosa development team). This file ports parts of both; their
license texts are in app/src/main/cpp/chords/NOTICE.txt.
"""

import json
import math
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent

SR = 22050
HOP = 512
BPO = 36
N_BINS = 288
FMIN = 440.0 * 2.0 ** ((18 - 69.0) / 12.0)  # F#0, librosa.note_to_hz("F#0")
HANN_BANDWIDTH = 1.50018310546875  # librosa.filters.WINDOW_BANDWIDTHS["hann"]
SPARSITY = 0.01  # librosa's default: each filter's spectrum drops its smallest values, 1 % of its L1 mass

# What lv_chordia feeds the network: CQT bins 18 to 269 (ChordNet.inference).
NET_FIRST_BIN = 18
NET_BINS = 252
HEADS = (73, 13, 4, 4, 3, 3)  # triad, bass, 7th, 9th, 11th, 13th: 100 outputs


# ---------------------------------------------------------------- basics

def hann(n):
    """scipy.signal.get_window("hann", n, fftbins=True): periodic."""
    fac = np.linspace(-np.pi, np.pi, n + 1)
    w = np.zeros(n + 1)
    w += 0.5 * np.cos(0 * fac)
    w += 0.5 * np.cos(1 * fac)
    return w[:-1]


def stft(y, n_fft, hop, window, block=4096):
    """librosa.stft (center=True, zero padding) of float32 y: complex64 [n_fft/2+1, frames].

    Like librosa, the frames are windowed and transformed in float64, the result stored as complex64.
    """
    pad = n_fft // 2
    yp = np.pad(y, (pad, pad))
    n_frames = 1 + (len(yp) - n_fft) // hop
    out = np.empty((n_fft // 2 + 1, n_frames), np.complex64)
    for s in range(0, n_frames, block):
        e = min(n_frames, s + block)
        idx = np.arange(n_fft)[None, :] + hop * np.arange(s, e)[:, None]
        out[:, s:e] = np.fft.rfft(window[None, :] * yp[idx].astype(np.float64), axis=1).T
    return out


# ---------------------------------------------------------------- 1. tuning

def estimate_tuning(y):
    """librosa.estimate_tuning(y=y, sr=22050, bins_per_octave=36), via piptrack: in bins (-0.5 .. 0.49)."""
    n_fft = 2048
    S = np.abs(stft(y, n_fft, n_fft // 4, hann(n_fft)))  # float32 [1025, T]
    fft_freqs = np.arange(n_fft // 2 + 1) * (1.0 / (n_fft * (1.0 / SR)))  # np.fft.rfftfreq
    avg = np.gradient(S, axis=0)
    # Parabolic interpolation of each bin with its neighbours (librosa's numba stencil, whose
    # integer constants make it compute in float64).
    x1 = S[2:].astype(np.float32)
    x0 = S[1:-1]
    xm = S[:-2]
    a = (x1 + xm).astype(np.float64) - 2 * x0.astype(np.float64)
    b = (x1 - xm).astype(np.float64) / 2
    with np.errstate(divide="ignore", invalid="ignore"):
        inner = np.where(np.abs(b) >= np.abs(a), 0.0, -b / a)
    shift = np.zeros_like(S)
    shift[1:-1] = inner
    dskew = 0.5 * avg * shift

    freq_mask = ((150.0 <= fft_freqs) & (fft_freqs < 4000.0))[:, None]
    ref_value = (0.1 * np.max(S, axis=0))[None, :]
    x = S * (S > ref_value)
    lmax = np.zeros(S.shape, bool)
    lmax[1:-1] = (x[1:-1] > x[:-2]) & (x[1:-1] >= x[2:])
    lmax[-1] = x[-1] > x[-2]
    idx = np.nonzero(freq_mask & lmax)
    pitches = np.zeros_like(S)
    mags = np.zeros_like(S)
    pitches[idx] = (idx[0] + shift[idx]) * float(SR) / n_fft
    mags[idx] = S[idx] + dskew[idx]

    pitch_mask = pitches > 0
    threshold = np.median(mags[pitch_mask]) if pitch_mask.any() else 0.0
    freqs = pitches[(mags >= threshold) & pitch_mask]
    freqs = freqs[freqs > 0]
    if not np.any(freqs):
        return 0.0
    residual = np.mod(BPO * np.log2(freqs / (440.0 / 16)), 1.0)
    residual[residual >= 0.5] -= 1.0
    bins = np.linspace(-0.5, 0.5, int(np.ceil(1.0 / 0.01)) + 1)
    counts, edges = np.histogram(residual, bins)
    return float(edges[np.argmax(counts)])


# ---------------------------------------------------------------- 2. the CQT filters

def cqt_frequencies(n_bins, fmin):
    return fmin * 2.0 ** (np.arange(0, n_bins, dtype=float) / BPO)


def relative_bandwidth(freqs):
    """librosa.filters._relative_bandwidth: the same for every bin of an even grid, but computed per bin."""
    bpo = np.empty_like(freqs)
    logf = np.log2(freqs)
    bpo[0] = 1 / (logf[1] - logf[0])
    bpo[-1] = 1 / (logf[-1] - logf[-2])
    bpo[1:-1] = 2 / (logf[2:] - logf[:-2])
    return (2.0 ** (2 / bpo) - 1) / (2.0 ** (2 / bpo) + 1)


def wavelet_lengths(freqs, sr, alpha):
    """librosa.filters.wavelet_lengths (Hann, filter_scale 1, gamma 0): filter lengths and the highest cutoff."""
    Q = 1.0 / alpha
    cutoff = np.max(freqs * (1 + 0.5 * HANN_BANDWIDTH / Q))
    return Q * sr / freqs, cutoff


def filter_spectra(freqs, alpha, sr, min_n_fft=0):
    """
    librosa's __vqt_filter_fft: each filter (a Hann-windowed complex sinusoid, unit L1 norm, as long as
    its bandwidth asks), centred in a power-of-2 frame, scaled by length/n_fft, its spectrum's
    non-negative half, then sparsified. Returns (complex64 [n, n_fft/2+1] with zeros, n_fft, lengths).
    """
    lengths, _ = wavelet_lengths(freqs, sr, alpha)
    n_fft = int(2.0 ** np.ceil(np.log2(np.max(lengths))))
    filters = []
    for ilen, freq in zip(lengths, freqs):
        k = np.arange(-ilen // 2, ilen // 2, dtype=float)
        angles = k * 2 * np.pi * freq / sr
        sig = np.cos(angles) + 1j * np.sin(angles)
        sig *= hann(len(sig))
        sig = sig / np.sum(np.abs(sig))
        lpad = (n_fft - len(sig)) // 2
        filters.append(np.pad(sig, (lpad, n_fft - len(sig) - lpad)))
    basis = np.asarray(filters, dtype=np.complex64)
    if n_fft < min_n_fft:
        n_fft = min_n_fft
    basis *= lengths[:, None] / float(n_fft)
    spectra = np.fft.fft(basis, n=n_fft, axis=1)[:, : n_fft // 2 + 1]
    return sparsify_rows(spectra), n_fft, lengths


def sparsify_rows(x):
    """librosa.util.sparsify_rows(quantile=0.01): per row, zero the smallest values that add up to < 1 %."""
    mags = np.abs(x)
    norms = np.sum(mags, axis=1, keepdims=True)
    mag_sort = np.sort(mags, axis=1)
    cumulative = np.cumsum(mag_sort / norms, axis=1)
    threshold_idx = np.argmin(cumulative < SPARSITY, axis=1)
    thresh = mag_sort[np.arange(x.shape[0]), threshold_idx]
    return (x * (mags >= thresh[:, None])).astype(np.complex64)


# ---------------------------------------------------------------- halving the sample rate

def halfband_filter(taps=431, cutoff=0.9565, beta=14.0):
    """
    Our stand-in for soxr "HQ" at 2:1: a Kaiser-windowed sinc, odd length, centred (linear phase, no
    delay), unit gain at DC. `cutoff` is in units of the new Nyquist frequency: soxr is flat to 0.913
    and -138 dB from 1.0 (measured), so the transition sits between them.
    """
    c = taps // 2
    n = np.arange(taps) - c
    fc = cutoff * 0.25  # cycles per input sample
    h = 2 * fc * np.sinc(2 * fc * n) * np.kaiser(taps, beta)
    return h / np.sum(h)


HALFBAND = halfband_filter()


def decimate2(y, h=HALFBAND):
    """
    librosa.resample(y, orig_sr=2, target_sr=1, res_type="soxr_hq", scale=True) with our filter:
    out[m] = sum_j h[j] y[2m + c - j] (zeros outside y), ceil(n/2) samples, times sqrt(2) (scale=True:
    the same energy), float32 like soxr's output.
    """
    n = len(y)
    c = len(h) // 2
    # Full convolution by FFT (exact to float64 rounding), then every other sample from the centre.
    size = 1 << int(math.ceil(math.log2(n + len(h) - 1)))
    full = np.fft.irfft(np.fft.rfft(y.astype(np.float64), size) * np.fft.rfft(h, size), size)
    out = full[c:c + n:2][: (n + 1) // 2].astype(np.float32)
    out /= np.sqrt(0.5)
    return out


# ---------------------------------------------------------------- 2. the hybrid CQT

def pseudo_cqt(y, fmin, n_bins):
    """librosa.pseudo_cqt: |filter spectra| applied to |Hann STFT|, divided by sqrt(n_fft). float32 [n_bins, T]."""
    freqs = cqt_frequencies(n_bins, fmin)
    alpha = relative_bandwidth(freqs)
    spectra, n_fft, _ = filter_spectra(freqs, alpha, SR, min_n_fft=int(2.0 ** (1 + np.ceil(np.log2(HOP)))))
    D = np.abs(stft(y, n_fft, HOP, hann(n_fft)))
    C = np.abs(spectra) @ D
    C /= np.sqrt(n_fft)
    return C


def full_cqt(y, fmin, n_bins):
    """librosa.cqt (scale=True): an octave at a time from the top, halving the sample rate in between."""
    freqs = cqt_frequencies(n_bins, fmin)
    alpha = relative_bandwidth(freqs)
    _, cutoff = wavelet_lengths(freqs, SR, alpha)
    n_octaves = int(np.ceil(float(n_bins) / BPO))
    nyquist = SR / 2.0

    # Early downsampling: as many halvings as the top filter and the hop allow, before the top octave.
    count1 = max(0, int(np.ceil(np.log2(nyquist / cutoff)) - 1) - 1)
    twos = (HOP & -HOP).bit_length() - 1
    count = min(count1, max(0, twos - n_octaves + 1))
    assert count == 1, count  # for these settings, whatever the tuning (a 2**count resampling otherwise)
    y = decimate2(y)
    hop = HOP // 2
    sr = SR / 2.0

    responses = []
    my_y, my_sr, my_hop = y, sr, hop
    for i in range(n_octaves):
        sl = slice(-BPO, None) if i == 0 else slice(-BPO * (i + 1), -BPO * i)
        spectra, n_fft, _ = filter_spectra(freqs[sl], alpha[sl], my_sr)
        spectra *= np.sqrt(sr / my_sr)
        D = stft(my_y, n_fft, my_hop, np.ones(n_fft))
        responses.append(spectra @ D)
        if i < n_octaves - 1:
            f_max_next = freqs[sl.start - 1]  # the top bin of the next octave down
            if my_hop % 2 == 0 and f_max_next <= my_sr / 5:
                my_hop //= 2
                my_sr /= 2.0
                my_y = decimate2(my_y)

    frames = min(r.shape[1] for r in responses)
    V = np.empty((n_bins, frames), np.complex64)
    end = n_bins
    for r in responses:
        n = r.shape[0]
        if end < n:
            V[:end] = r[-end:, :frames]
        else:
            V[end - n:end] = r[:, :frames]
        end -= n
    lengths, _ = wavelet_lengths(freqs, sr, alpha)
    V /= np.sqrt(lengths)[:, None]
    return np.abs(V)


def hybrid_cqt(y, tuning=None):
    """librosa.hybrid_cqt(y, sr=22050, hop_length=512, fmin=F#0, n_bins=288, bins_per_octave=36, tuning=None),
    lv_chordia's CQTV2: |CQT|, float32 [T, 288]."""
    if tuning is None:
        tuning = estimate_tuning(y)
    fmin = FMIN * 2.0 ** (tuning / BPO)
    freqs = cqt_frequencies(N_BINS, fmin)
    lengths, _ = wavelet_lengths(freqs, SR, relative_bandwidth(freqs))
    pseudo = 2.0 ** np.ceil(np.log2(lengths)) < 2 * HOP  # the short filters, all at the top
    n_pseudo = int(np.sum(pseudo))
    n_full = N_BINS - n_pseudo
    assert n_pseudo and pseudo[n_full:].all()
    top = pseudo_cqt(y, freqs[n_full], n_pseudo)
    low = full_cqt(y, fmin, n_full)
    frames = min(top.shape[1], low.shape[1])
    return np.concatenate([low[:, :frames], top[:, :frames]], axis=0).T.astype(np.float32)


# ---------------------------------------------------------------- 3. the network

def network(cqt, model=None, threads=0):
    """chordnet.onnx on the whole song: [T, 288] float32 -> averaged probabilities [T, 100] float32."""
    import onnxruntime as ort

    opts = ort.SessionOptions()
    if threads:
        opts.intra_op_num_threads = threads
    sess = ort.InferenceSession(str(model or HERE.parent / "out" / "chords" / "chordnet.onnx"), opts,
                                providers=["CPUExecutionProvider"])
    return sess.run(None, {"cqt": np.ascontiguousarray(cqt, np.float32)})[0]


# ---------------------------------------------------------------- 4. the HMM

def chord_table():
    data = json.loads((HERE / "chord_table.json").read_text())
    names = [c["name"] for c in data["chords"]]
    cols = np.array([c["columns"] for c in data["chords"]], dtype=np.int64)
    return names, cols, np.float32(data["switch_penalty"])


def observations(probs, cols):
    """XHMMDecoder.get_chord_tag_obs: log-probability of each chord per frame, float32 [T, n_chords]."""
    probs = probs.astype(np.float32, copy=False)
    obs = np.log(probs[:, cols[:, 0]])
    for i in range(1, 6):
        used = cols[:, i] >= 0
        obs[:, used] += np.log(probs[:, cols[used, i]])
    return obs


def viterbi(obs, penalty):
    """XHMMDecoder.decode without beats: stay, or switch from the best chord paying `penalty`. Float32."""
    n, k = obs.shape
    pre = np.zeros((n, k), np.int16)
    ar = np.arange(k, dtype=np.int16)
    dp = np.full(k, -np.inf, np.float32)
    dp[0] = 0
    dp = dp + obs[0]
    best = int(np.argmax(dp))
    for t in range(1, n):
        diff = dp[best] - penalty
        stay = dp > diff  # ties switch, as in lv_chordia
        dp = np.maximum(diff, dp) + obs[t]
        pre[t] = np.where(stay, ar, np.int16(best))
        best = int(np.argmax(dp))
    ids = np.empty(n, np.int64)
    ids[-1] = best
    for t in range(n - 2, -1, -1):
        ids[t] = pre[t + 1, ids[t + 1]]
    return ids


def segments(ids, names):
    """decode_to_chordlab, then chord_recognition's JSON: [{start_time, end_time, chord}], 2 decimals."""
    delta = HOP / SR
    out = []
    last = 0
    n = len(ids)
    for i in range(n):
        if i + 1 == n or ids[i + 1] != ids[i]:
            out.append({"start_time": float(f"{last * delta:.2f}"), "end_time": float(f"{(i + 1) * delta:.2f}"),
                        "chord": names[ids[i]]})
            last = i + 1
    return out


def decode(probs):
    names, cols, penalty = chord_table()
    return segments(viterbi(observations(probs, cols), penalty), names)


def recognize(y, model=None):
    """Chords of a mono 22050 Hz float32 signal, as lv_chordia.chord_recognition gives them."""
    return decode(network(hybrid_cqt(y), model))


# ---------------------------------------------------------------- comparing chord lists

def agreement(a, b, step=0.01):
    """Share of the time (over the longer of the two) where two chord lists name the same chord."""
    end = max(a[-1]["end_time"] if a else 0, b[-1]["end_time"] if b else 0)
    t = np.arange(0, end, step) + step / 2

    def labels(chords):
        starts = np.array([c["start_time"] for c in chords])
        i = np.clip(np.searchsorted(starts, t, side="right") - 1, 0, len(chords) - 1)
        lab = np.array([c["chord"] for c in chords], dtype=object)[i]
        lab[t >= chords[-1]["end_time"]] = None
        return lab

    return float(np.mean(labels(a) == labels(b)))
