"""
How good is a song's audio? The bandwidth of its stems (where the spectrum
falls away: ~15-16 kHz for YouTube's 96 kb/s AAC, ~20 kHz for its Opus), and
how much the Android copy (Opus 160 kb/s) differs from the desktop's FLAC.

    tools/.venv/Scripts/python tools/library/audio_check.py <videoId> [...]
"""

import os
import subprocess
import sys
from pathlib import Path

import numpy as np
import soundfile as sf

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from desktop import desktop_root  # noqa: E402

LOCAL = Path(os.environ["LOCALAPPDATA"]) / "OneDrop"
OUT = HERE.parent / "out" / "tracks"
STEMS = ("vocals", "drums", "bass", "other")


def spectrum_db(x, sr, n=8192):
    """Average power spectrum (dB) of a mono signal, Hann windows of n samples."""
    hop = n // 2
    frames = [x[i:i + n] * np.hanning(n) for i in range(0, len(x) - n, hop)]
    power = np.mean([np.abs(np.fft.rfft(f)) ** 2 for f in frames], axis=0)
    return np.fft.rfftfreq(n, 1 / sr), 10 * np.log10(power + 1e-20)


def bandwidth(x, sr, drop_db=50):
    """The frequency above which the spectrum stays `drop_db` under its 1-5 kHz level."""
    freqs, db = spectrum_db(x, sr)
    ref = np.median(db[(freqs > 1000) & (freqs < 5000)])
    above = np.where(db > ref - drop_db)[0]
    return freqs[above[-1]] if len(above) else 0.0


def decode_opus(path):
    ffmpeg = desktop_root() / "OneDrop" / "tools" / "ffmpeg.exe"
    raw = subprocess.run([str(ffmpeg), "-v", "error", "-i", str(path), "-f", "f32le", "-ac", "2", "-ar", "44100", "-"],
                         capture_output=True, check=True).stdout
    return np.frombuffer(raw, dtype="<f4").reshape(-1, 2)


def main():
    for track in sys.argv[1:]:
        print(f"== {track}")
        mix = None
        for stem in STEMS:
            flac, sr = sf.read(LOCAL / "tracks" / track / f"{stem}.flac", dtype="float32", always_2d=True)
            mix = flac if mix is None else mix + flac
            line = f"  {stem:7s} desktop FLAC: bandwidth {bandwidth(flac.mean(1), sr) / 1000:5.1f} kHz"
            opus_path = OUT / track / f"{stem}.opus"
            if opus_path.exists():
                opus = decode_opus(opus_path)
                n = min(len(opus), len(flac))
                # Opus delays by a few ms: align on the best offset before comparing.
                a, b = flac[:n, 0], opus[:n, 0]
                win = slice(sr * 30, sr * 40)
                corr = [np.dot(a[win], np.roll(b, -k)[win]) for k in range(0, 2000)]
                k = int(np.argmax(corr))
                b = np.roll(opus[:n], -k, axis=0)
                err = flac[:n - 2000] - b[:n - 2000]
                snr = 10 * np.log10(np.sum(flac[:n - 2000] ** 2) / max(np.sum(err ** 2), 1e-20))
                line += f" | Android Opus: bandwidth {bandwidth(opus.mean(1), 44100) / 1000:5.1f} kHz, SNR vs FLAC {snr:5.1f} dB"
            print(line)
        print(f"  all stems summed: bandwidth {bandwidth(mix.mean(1), sr) / 1000:5.1f} kHz, peak {np.abs(mix).max():.2f}")


if __name__ == "__main__":
    main()
