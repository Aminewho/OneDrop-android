"""
One real segment and the PC's output for it, for the phone to compare with.

    tools/.venv/Scripts/python tools/demucs/make_check.py

Takes 7.8 s of a separated track from the desktop library (the sum of its
stems, which is close to the song), normalized like the full pipeline does,
and writes to tools/out/check/ raw little-endian float32 files:
check_mix.f32 (1, 2, 343980), check_mag.f32 (1, 4, 2048, 336), and ONNX
Runtime's outputs on this PC, check_spec.f32 (1, 4, 4, 2048, 336) and
check_wave.f32 (1, 4, 2, 343980).
"""

import os
import sys
from pathlib import Path

import numpy as np
import soundfile as sf

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import reference  # noqa: E402
from export_htdemucs import OUT, ort_core  # noqa: E402


def library_mix(seconds_in=60.0):
    tracks = Path(os.environ["LOCALAPPDATA"]) / "OneDrop" / "tracks"
    for track in sorted(tracks.iterdir()):
        stems = [track / f"{s}.flac" for s in reference.SOURCES]
        if all(p.exists() for p in stems):
            start = int(seconds_in * reference.SAMPLE_RATE)
            mix = 0
            for p in stems:
                data, sr = sf.read(p, start=start, frames=reference.SEGMENT, dtype="float32", always_2d=True)
                assert sr == reference.SAMPLE_RATE
                mix = mix + data.T
            print(f"segment from track {track.name}, {seconds_in:.0f} s in")
            return mix
    raise SystemExit(f"no separated track in {tracks}")


def main():
    mix = library_mix()
    ref = mix.mean(0)
    seg = ((mix - ref.mean()) / (ref.std(ddof=1) + 1e-8)).astype(np.float32)
    _, mag = reference.spec(seg)
    spec, wave = ort_core(OUT / "htdemucs_fp16w.onnx")(seg[None], mag)

    out = OUT / "check"
    out.mkdir(parents=True, exist_ok=True)
    for name, arr in (("mix", seg[None]), ("mag", mag), ("spec", spec), ("wave", wave)):
        arr = np.ascontiguousarray(arr, dtype="<f4")
        arr.tofile(out / f"check_{name}.f32")
        print(f"check_{name}.f32 {arr.shape} {arr.nbytes / 1e6:.1f} MB")


if __name__ == "__main__":
    main()
