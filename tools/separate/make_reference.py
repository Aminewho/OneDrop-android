"""
The PC's side of the phone tests (tools/separate/README.md): what the phone's C++ is compared with.

    tools/.venv/Scripts/python tools/separate/make_reference.py segment
    tools/.venv/Scripts/python tools/separate/make_reference.py song ggGzE5KfCio [seconds]
    tools/.venv/Scripts/python tools/separate/make_reference.py excerpts

Writes into tools/out/separate/ (raw little-endian float32, interleaved stereo at 44100 Hz):
- segment: check_out.f32, reference.py's ispec + time branch for the check segment
  (tools/out/check/, make_check.py), (4, 2, 343980) planar: checks the inverse spectrogram alone.
- song <id> [seconds]: song.f32, a desktop track (or its first seconds) as one stereo mix (the sum of its FLAC stems, as
  make_check.py does), and ref_<stem>.f32, reference.py's separation of it with the model's two
  parts (split.py) in ONNX Runtime on this PC. Also song.wav and ref_<stem>.wav, the same audio as
  16-bit WAVs (rounded as ffmpeg does) for the desktop's Java BPM detector.
- excerpts: the first 61 s of every other desktop track (the BPM reads 60 s), as
  excerpt_<id>.f32 and .wav, more inputs to compare the BPM on.
"""

import json
import os
import sys
import time
from pathlib import Path

import numpy as np
import soundfile as sf

HERE = Path(__file__).resolve().parent
DEMUCS = HERE.parent / "demucs"
OUT = HERE.parent / "out"
DEST = OUT / "separate"
sys.path.insert(0, str(DEMUCS))
import reference  # noqa: E402

TRACKS = Path(os.environ["LOCALAPPDATA"]) / "OneDrop" / "tracks"


def save_f32(path, interleaved):
    np.ascontiguousarray(interleaved, dtype="<f4").tofile(path)
    print(f"{path.name}: {interleaved.shape}, {path.stat().st_size / 1e6:.1f} MB")


def save_wav16(path, interleaved):
    # ffmpeg's float -> s16 (libswresample): av_clip_int16(lrintf(x * 32768)), ties to even.
    x = np.rint(interleaved.astype(np.float32) * np.float32(32768))
    sf.write(path, np.clip(x, -32768, 32767).astype(np.int16), reference.SAMPLE_RATE, subtype="PCM_16")


def track_mix(track_id, frames=None):
    """The sum of a desktop track's stems, (N, 2) float32 (soundfile's int16 / 32768)."""
    mix = 0
    for s in reference.SOURCES:
        data, sr = sf.read(TRACKS / track_id / f"{s}.flac", frames=-1 if frames is None else frames,
                           dtype="float32", always_2d=True)
        assert sr == reference.SAMPLE_RATE
        mix = mix + data
    return mix


def two_part_core():
    import onnxruntime as ort

    from split import load_parts, run_parts

    opts = ort.SessionOptions()
    opts.enable_mem_pattern = False
    opts.enable_cpu_mem_arena = False
    parts = json.loads((OUT / "parts.json").read_text())
    sessions = load_parts(parts, opts)
    return lambda mix, mag: run_parts(parts, sessions, {"mix": mix, "mag": mag})


def segment():
    check = OUT / "check"
    shape_spec = (1, 4, 4, 2048, 336)
    spec = np.fromfile(check / "check_spec.f32", dtype="<f4").reshape(shape_spec)
    wave = np.fromfile(check / "check_wave.f32", dtype="<f4").reshape(1, 4, 2, reference.SEGMENT)
    out = reference.ispec(spec, reference.SEGMENT) + wave[0].astype(np.float64)
    DEST.mkdir(parents=True, exist_ok=True)
    save_f32(DEST / "check_out.f32", out)


def song(track_id, seconds=None):
    DEST.mkdir(parents=True, exist_ok=True)
    mix = track_mix(track_id, frames=None if seconds is None else int(seconds * reference.SAMPLE_RATE))
    print(f"track {track_id}: {len(mix) / reference.SAMPLE_RATE:.1f} s, peak {np.abs(mix).max():.3f}")
    save_f32(DEST / "song.f32", mix)
    save_wav16(DEST / "song.wav", mix)
    core = two_part_core()
    t = time.perf_counter()
    stems = reference.separate(mix.T, core, progress=lambda i, n: print(f"  {i}/{n}", end="\r"))
    print(f"reference.py on this PC: {time.perf_counter() - t:.0f} s")
    for name, stem in zip(reference.SOURCES, stems):
        save_f32(DEST / f"ref_{name}.f32", stem.T)
        save_wav16(DEST / f"ref_{name}.wav", stem.T)


def excerpts(skip=("ggGzE5KfCio",)):
    DEST.mkdir(parents=True, exist_ok=True)
    for track in sorted(TRACKS.iterdir()):
        if track.name in skip or not all((track / f"{s}.flac").exists() for s in reference.SOURCES):
            continue
        mix = track_mix(track.name, frames=61 * reference.SAMPLE_RATE)
        save_f32(DEST / f"excerpt_{track.name}.f32", mix)
        save_wav16(DEST / f"excerpt_{track.name}.wav", mix)


if __name__ == "__main__":
    what = sys.argv[1] if len(sys.argv) > 1 else ""
    if what == "segment":
        segment()
    elif what == "song" and len(sys.argv) > 2:
        song(sys.argv[2], float(sys.argv[3]) if len(sys.argv) > 3 else None)
    elif what == "excerpts":
        excerpts()
    else:
        print(__doc__)
