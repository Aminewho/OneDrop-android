"""
reference.py's tuning and CQT against librosa's own, piece by piece. Run with
the DESKTOP's Python (it has librosa):

    PYTHONDONTWRITEBYTECODE=1 NUMBA_CACHE_DIR=tools/out/chords/numba \
        "$ONEDROP_DESKTOP"/OneDrop/tools/python-embed/python.exe -B tools/chords/check_cqt.py [videoId ...]

On the golden songs (golden.py): the tuning must be the same; the CQT is
compared as relative error, |ours - librosa| / max(librosa) per frame... see
`report` for the measures.
"""

import json
import os
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
GOLDEN = HERE.parent / "out" / "chords" / "golden"
sys.path.insert(0, str(HERE))

assert sys.dont_write_bytecode, "run with -B: never write .pyc files into the desktop's Python"
assert os.environ.get("NUMBA_CACHE_DIR"), "set NUMBA_CACHE_DIR"

import numpy as np  # noqa: E402
import librosa  # noqa: E402
import scipy.signal  # noqa: E402

import reference as ref  # noqa: E402

import importlib  # noqa: E402
constantq = importlib.import_module("librosa.core.constantq")


def report(name, ours, theirs):
    """Errors relative to the largest value of the same frame (bins far below a frame's peak are
    noise to the network: InstanceNorm and 3x3 convolutions see the whole frame), and overall."""
    ours = np.asarray(ours, np.float64)
    theirs = np.asarray(theirs, np.float64)
    err = np.abs(ours - theirs)
    frame_peak = np.max(np.abs(theirs), axis=-1, keepdims=True) if theirs.ndim > 1 else np.max(np.abs(theirs))
    rel_frame = err / np.maximum(frame_peak, 1e-30)
    total = np.sqrt(np.sum(err ** 2) / max(np.sum(theirs ** 2), 1e-30))
    print(f"  {name}: max |diff| / frame max {rel_frame.max():.2e} (99.9 % {np.quantile(rel_frame, 0.999):.2e}),"
          f" overall rms ratio {total:.2e}, max |diff| / global max {err.max() / np.abs(theirs).max():.2e}")
    return rel_frame.max()


def unit_checks():
    print("windows, filters:")
    for n in (1024, 2048, 49529, 387):
        assert np.array_equal(ref.hann(n), scipy.signal.get_window("hann", n, fftbins=True)), n
    for tuning in (0.0, -0.13, 0.28):
        fmin = ref.FMIN * 2.0 ** (tuning / ref.BPO)
        freqs = ref.cqt_frequencies(238, fmin)
        assert np.array_equal(freqs, librosa.cqt_frequencies(238, fmin=fmin, bins_per_octave=36))
        alpha = ref.relative_bandwidth(freqs)
        assert np.array_equal(alpha, librosa.filters._relative_bandwidth(freqs=freqs))
        for sl, sr, hop in ((slice(-36, None), 11025.0, None), (slice(0, 22), 11025.0 / 64, None)):
            theirs, n_fft, _ = constantq.__dict__["__vqt_filter_fft"](sr, freqs[sl], 1, 1, 0.01, hop_length=hop,
                                                                       window="hann", dtype=np.complex64,
                                                                       alpha=alpha[sl])
            ours, n_fft2, _ = ref.filter_spectra(freqs[sl], alpha[sl], sr)
            assert n_fft == n_fft2
            theirs = theirs.toarray()
            same_support = np.array_equal(theirs != 0, ours != 0)
            print(f"  tuning {tuning:+.2f} bins {sl.start}..: n_fft {n_fft}, same kept values {same_support},"
                  f" max diff {np.abs(theirs - ours).max():.2e} (max {np.abs(theirs).max():.2e})")


def song(video_id):
    d = GOLDEN / video_id
    y = np.fromfile(d / "mix22050.f32", np.float32)
    info = json.loads((d / "tuning.json").read_text())
    print(f"{video_id} ({info['seconds']:.0f} s):")
    tuning = ref.estimate_tuning(y)
    print(f"  tuning ours {tuning:+.2f}, librosa {info['tuning']:+.2f}", "SAME" if tuning == info["tuning"] else "DIFFERENT")

    # The halving filter on its own: ours vs soxr through librosa.
    ours = ref.decimate2(y)
    theirs = librosa.resample(y, orig_sr=2, target_sr=1, res_type="soxr_hq", scale=True)
    assert ours.shape == theirs.shape
    e = np.abs(ours.astype(np.float64) - theirs)
    print(f"  halving: max |diff| {e.max():.2e} (signal max {np.abs(theirs).max():.2e}), rms ratio"
          f" {np.sqrt(np.sum(e ** 2) / np.sum(theirs.astype(np.float64) ** 2)):.2e}")

    cqt = ref.hybrid_cqt(y, tuning=info["tuning"])
    golden = np.load(d / "cqt.npy")
    assert cqt.shape == golden.shape, (cqt.shape, golden.shape)
    worst = report("CQT, all 288 bins", cqt, golden)
    report("CQT, the network's bins 18-269", cqt[:, 18:270], golden[:, 18:270])
    report("CQT, pseudo part (238-287)", cqt[:, 238:], golden[:, 238:])
    report("CQT, full part (0-237)", cqt[:, :238], golden[:, :238])
    return worst


def main():
    unit_checks()
    ids = sys.argv[1:] or sorted(p.name for p in GOLDEN.iterdir() if (p / "cqt.npy").exists())
    for video_id in ids:
        song(video_id)


if __name__ == "__main__":
    main()
