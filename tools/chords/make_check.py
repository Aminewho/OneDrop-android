"""
The NumPy reference (reference.py) on the golden songs: its chords against the desktop's, and the
files the C++ tests compare with.

    tools/.venv/Scripts/python tools/chords/make_check.py [videoId ...] [--resampled]

Needs golden.py's output and chordnet.onnx (export_chordnet.py). For each song:
1. reference.recognize() on the desktop's 22050 Hz mix, compared with a fresh lv_chordia run
   (chords_lv.json) and with the desktop's database (chords_db.json): share of the song's time
   with the same chord, and whether the lists are identical.
2. Writes tools/out/chords/check/<id>/ for native-test: tuning.txt, cqt.f32 [T x 288],
   probs.f32 [T x 100] (the network on that CQT), ids.i32 [T] (the HMM's chord per frame),
   all float32/int32 little-endian, and mix22050.f32 (the input).
With --resampled, also: the same songs when the 44.1 kHz mix is brought to 22050 Hz by our
halving filter instead of soxr (how much the phone's resampler may change the chords).
"""

import argparse
import json
import shutil
import subprocess
import sys
import time
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent))
import reference  # noqa: E402

OUT = HERE.parent / "out" / "chords"
GOLDEN = OUT / "golden"
CHECK = OUT / "check"


def compare(name, ours, theirs):
    same = reference.agreement(ours, theirs)
    identical = ours == theirs
    print(f"    vs {name}: {'identical' if identical else f'{100 * same:.2f} % of the time the same chord'}"
          f" ({len(ours)} / {len(theirs)} segments)")
    return {"agreement": same, "identical": identical}


def resampled_mix(video_id):
    """The desktop's amix of bass + other, to mono, halved by our filter instead of soxr."""
    import os
    import soundfile as sf

    from desktop import desktop_root

    local = Path(os.environ["LOCALAPPDATA"]) / "OneDrop" / "tracks" / video_id
    wav = OUT / f"{video_id}_mix.wav"
    ffmpeg = desktop_root() / "OneDrop" / "tools" / "ffmpeg.exe"
    try:
        subprocess.run([str(ffmpeg), "-y", "-hide_banner", "-loglevel", "error", "-i", str(local / "bass.flac"),
                        "-i", str(local / "other.flac"), "-filter_complex", "amix=inputs=2:duration=longest",
                        "-ar", "44100", str(wav)], check=True)
        y, sr = sf.read(str(wav), dtype="float32")
    finally:
        wav.unlink(missing_ok=True)
    assert sr == 44100
    mono = np.mean(y, axis=1).astype(np.float32)
    return reference.decimate2(mono) * np.float32(np.sqrt(0.5))  # librosa.load doesn't rescale


def stereo_mix(video_id):
    """What the app will have: (bass + other) / 2 of the 44.1 kHz stems, stereo, float32 interleaved."""
    import os
    import soundfile as sf

    local = Path(os.environ["LOCALAPPDATA"]) / "OneDrop" / "tracks" / video_id
    bass, sr = sf.read(str(local / "bass.flac"), dtype="float32")
    other, sr2 = sf.read(str(local / "other.flac"), dtype="float32")
    assert sr == sr2 == 44100 and bass.shape == other.shape and bass.shape[1] == 2
    return ((bass + other) / 2).astype("<f4")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("ids", nargs="*")
    ap.add_argument("--resampled", action="store_true")
    ap.add_argument("--stereo", action="store_true",
                    help="only write check/<id>/mix44100.f32, the stems' stereo mix at 44.1 kHz (chords_test run44)")
    args = ap.parse_args()
    ids = args.ids or sorted(p.name for p in GOLDEN.iterdir() if (p / "cqt.npy").exists())
    if args.stereo:
        for video_id in ids:
            (CHECK / video_id).mkdir(parents=True, exist_ok=True)
            stereo_mix(video_id).tofile(CHECK / video_id / "mix44100.f32")
        return
    summary = {}
    for video_id in ids:
        g = GOLDEN / video_id
        y = np.fromfile(g / "mix22050.f32", np.float32)
        print(f"{video_id} ({len(y) / reference.SR:.0f} s):")
        t = time.time()
        tuning = reference.estimate_tuning(y)
        cqt = reference.hybrid_cqt(y, tuning)
        t_cqt = time.time() - t
        t = time.time()
        probs = reference.network(cqt)
        t_net = time.time() - t
        names, cols, penalty = reference.chord_table()
        ids_ = reference.viterbi(reference.observations(probs, cols), penalty)
        chords = reference.segments(ids_, names)
        print(f"    tuning {tuning:+.2f}, CQT {t_cqt:.1f} s, network {t_net:.1f} s (this PC)")
        lv = json.loads((g / "chords_lv.json").read_text())
        db = json.loads((g / "chords_db.json").read_text()).get("chords") or []
        summary[video_id] = {"lv_chordia": compare("fresh lv_chordia", chords, lv),
                             "database": compare("the desktop's database", chords, db)}

        d = CHECK / video_id
        d.mkdir(parents=True, exist_ok=True)
        (d / "tuning.txt").write_text(f"{tuning:.2f}\n")
        cqt.astype("<f4").tofile(d / "cqt.f32")
        probs.astype("<f4").tofile(d / "probs.f32")
        ids_.astype("<i4").tofile(d / "ids.i32")
        shutil.copyfile(g / "mix22050.f32", d / "mix22050.f32")
        (d / "chords.json").write_text(json.dumps(chords))

        if args.resampled:
            y2 = resampled_mix(video_id)
            other = reference.recognize(y2[: len(y)] if len(y2) >= len(y) else y2)
            summary[video_id]["our_halving_instead_of_soxr"] = compare("lv_chordia, input resampled by our filter", other, lv)
    (OUT / "make_check.json").write_text(json.dumps(summary, indent=1))


if __name__ == "__main__":
    main()
