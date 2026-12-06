"""
What the desktop computes for the chords of the songs in its library, kept as
golden data for the phone's port. Run with the DESKTOP's Python (it has
librosa, lv_chordia and torch), read-only:

    PYTHONDONTWRITEBYTECODE=1 NUMBA_CACHE_DIR=tools/out/chords/numba \
        "$ONEDROP_DESKTOP"/OneDrop/tools/python-embed/python.exe -B tools/chords/golden.py [videoId ...]

(-B and PYTHONDONTWRITEBYTECODE keep .pyc files out of the desktop's folder;
NUMBA_CACHE_DIR keeps librosa's compiled functions out of it too.)

For each song with stems in %LOCALAPPDATA%/OneDrop/tracks/<id>/, writes
tools/out/chords/golden/<id>/:
- mix22050.f32   bass + other as lv_chordia hears it: the desktop's ffmpeg amix
                 (ChordKeyDetector.mixStems), then librosa.load(sr=22050, mono);
                 raw float32, the input of the phone's recognizeChords()
- cqt.npy        librosa.hybrid_cqt as lv_chordia's CQTV2 computes it, [T, 288]
- tuning.json    librosa's tuning estimate (fmin moves by it) and the timings
- probs.npy      each model's probabilities, [5, T, 100]: triad 73, bass 13,
                 7th 4, 9th 4, 11th 3, 13th 3 (ChordNet.inference's 6 softmaxes)
- chords_lv.json a fresh lv_chordia.chord_recognition() of the mix (the desktop's
                 chord_detect.py), the chords to match
- chords_db.json the chords and key the desktop's database holds for the song
- chords_check.json  lv_chordia's own HMM on the averaged probs.npy, which must
                 equal chords_lv.json (proves the saved steps are the real ones)
"""

import json
import os
import sqlite3
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
OUT = HERE.parent / "out" / "chords" / "golden"
LOCAL = Path(os.environ["LOCALAPPDATA"]) / "OneDrop"
DESKTOP_TOOLS = Path(sys.executable).resolve().parents[1]  # OneDrop/tools/python-embed/python.exe
FFMPEG = DESKTOP_TOOLS / "ffmpeg.exe"

assert sys.dont_write_bytecode, "run with -B: never write .pyc files into the desktop's Python"
assert os.environ.get("NUMBA_CACHE_DIR"), "set NUMBA_CACHE_DIR: librosa's numba cache must not go into the desktop's folder"

import numpy as np  # noqa: E402
import librosa  # noqa: E402
import torch  # noqa: E402
from lv_chordia.chord_recognition import MODEL_NAMES, chord_recognition  # noqa: E402
from lv_chordia.chordnet_ismir_naive import ChordNet  # noqa: E402
from lv_chordia.extractors.xhmm_ismir import XHMMDecoder  # noqa: E402
from lv_chordia.mir.nn.train import NetworkInterface  # noqa: E402
import importlib.resources  # noqa: E402


def database_rows():
    con = sqlite3.connect(f"file:{LOCAL / 'database' / 'onedrop.db'}?mode=ro", uri=True)
    try:
        return {r[0]: {"chords": json.loads(r[1]) if r[1] else None, "key": r[2]}
                for r in con.execute("SELECT video_id, chords, musical_key FROM video_entry")}
    finally:
        con.close()


def mix(track_dir, wav):
    # Exactly ChordKeyDetector.mixStems.
    subprocess.run([str(FFMPEG), "-y", "-hide_banner", "-loglevel", "error",
                    "-i", str(track_dir / "bass.flac"), "-i", str(track_dir / "other.flac"),
                    "-filter_complex", "amix=inputs=2:duration=longest", "-ar", "44100", str(wav)], check=True)


def segments(chordlab):
    return [{"start_time": float(f"{s:.2f}"), "end_time": float(f"{e:.2f}"), "chord": str(c)} for s, e, c in chordlab]


class Entry:
    """The two properties XHMMDecoder.decode_to_chordlab reads from lv_chordia's DataEntry."""
    class prop:
        sr = 22050
        hop_length = 512


def run(video_id, db):
    track_dir = LOCAL / "tracks" / video_id
    out = OUT / video_id
    out.mkdir(parents=True, exist_ok=True)
    wav = out / "mix.wav"
    info = {"id": video_id}
    try:
        mix(track_dir, wav)

        t = time.time()
        chords = chord_recognition(audio_path=str(wav))
        info["lv_chordia_seconds"] = round(time.time() - t, 1)
        (out / "chords_lv.json").write_text(json.dumps(chords))

        # The same steps one by one (chord_recognition.py, extractors/cqt.py CQTV2, mir MusicIO).
        y, sr = librosa.load(str(wav), sr=22050, mono=True)
        assert y.dtype == np.float32
        y.tofile(out / "mix22050.f32")
        tuning = float(librosa.estimate_tuning(y=y, sr=22050, bins_per_octave=36))
        t = time.time()
        cqt = np.abs(librosa.hybrid_cqt(y, bins_per_octave=36, fmin=librosa.note_to_hz("F#0"), n_bins=288,
                                        tuning=None, hop_length=512).T).astype(np.float32)
        info["cqt_seconds"] = round(time.time() - t, 2)
        np.save(out / "cqt.npy", cqt)

        per_model = []
        t = time.time()
        for name in MODEL_NAMES:
            net = NetworkInterface(ChordNet(None), name, load_checkpoint=False)
            per_model.append(np.concatenate(net.inference(cqt), axis=1))
        info["network_seconds"] = round(time.time() - t, 1)
        probs = np.stack(per_model)
        np.save(out / "probs.npy", probs)

        # lv_chordia averages each head over the models, then decodes.
        heads = np.cumsum([0, 73, 13, 4, 4, 3, 3])
        mean = [np.mean([p[:, heads[i]:heads[i + 1]] for p in per_model], axis=0) for i in range(6)]
        with importlib.resources.path("lv_chordia.data", "submission_chord_list.txt") as f:
            hmm = XHMMDecoder(template_file=str(f))
        check = segments(hmm.decode_to_chordlab(Entry, mean, False))
        (out / "chords_check.json").write_text(json.dumps(check))
        info.update(tuning=tuning, frames=int(cqt.shape[0]), seconds=round(len(y) / 22050, 2),
                    check_equals_lv=check == chords)
        (out / "chords_db.json").write_text(json.dumps(db.get(video_id, {})))
        (out / "tuning.json").write_text(json.dumps(info, indent=1))
        print(json.dumps(info))
    finally:
        wav.unlink(missing_ok=True)


def main():
    torch.set_num_threads(os.cpu_count() or 4)
    db = database_rows()
    ids = sys.argv[1:] or sorted(p.name for p in (LOCAL / "tracks").iterdir()
                                 if (p / "bass.flac").exists() and (p / "other.flac").exists())
    for video_id in ids:
        run(video_id, db)


if __name__ == "__main__":
    main()
