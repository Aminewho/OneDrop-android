"""
Separate songs with Demucs' 6-stem model (htdemucs_6s: vocals, drums, bass,
guitar, piano, other) on the PC, so the user can compare them by ear with the
4-stem versions in the phone's player, before choosing.

    tools/.venv/Scripts/python tools/demucs/try_6stems.py <videoId> [...] [--push]

Same settings as the phone's pipeline (overlap 0.1, no random shift, the song
normalized as demucs' api.py does), the audio as the app downloads it (YouTube's
Opus), the stems as the app writes them (Opus 192 kb/s, 48 kHz). The phone
computes what the PC does (tools/separate/README.md), so this is what the app
would give. Each song goes to tools/out/tracks/<id>-6s/ with a track.json whose
BPM, key and chords come from the desktop's database (read-only); --push copies
it into the app's library on the phone.
"""

import argparse
import json
import os
import sqlite3
import subprocess
import sys
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
OUT = HERE.parent / "out"
sys.path.insert(0, str(HERE.parent))
from desktop import desktop_root  # noqa: E402

os.environ.setdefault("TORCH_HOME", str(OUT / "torch"))  # the model's download stays in tools/out
LOCAL = Path(os.environ["LOCALAPPDATA"]) / "OneDrop"
STEMS_ORDER = ["vocals", "drums", "bass", "guitar", "piano", "other"]  # on the player's screen


def ffmpeg():
    return str(desktop_root() / "OneDrop" / "tools" / "ffmpeg.exe")


def download(video_id, work):
    import yt_dlp

    opts = {"quiet": True, "no_warnings": True, "format": "bestaudio/best", "source_address": "0.0.0.0",
            "outtmpl": str(work / "%(id)s.%(ext)s"),
            # This PC's antivirus re-signs HTTPS (README): the PC tool only, never the app.
            "nocheckcertificate": True}
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(f"https://www.youtube.com/watch?v={video_id}", download=True)
        return Path(ydl.prepare_filename(info)), info.get("title") or video_id, info.get("format_id")


def decode(path):
    raw = subprocess.run([ffmpeg(), "-v", "error", "-i", str(path), "-f", "f32le", "-ac", "2", "-ar", "44100", "-"],
                         capture_output=True, check=True).stdout
    return np.frombuffer(raw, dtype="<f4").reshape(-1, 2).T.copy()


def desktop_row(video_id):
    con = sqlite3.connect(f"file:{LOCAL / 'database' / 'onedrop.db'}?mode=ro", uri=True)
    row = con.execute("SELECT video_title, bpm, musical_key, chords FROM video_entry WHERE video_id = ?", (video_id,)).fetchone()
    return row or (None, None, None, None)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("ids", nargs="+")
    ap.add_argument("--push", action="store_true")
    args = ap.parse_args()

    import torch
    from demucs.apply import apply_model
    from demucs.pretrained import get_model

    model = get_model("htdemucs_6s")
    sources = list(model.sources)
    print("model sources:", sources)
    for video_id in args.ids:
        work = OUT / "try6" / video_id
        work.mkdir(parents=True, exist_ok=True)
        path, title, fmt = download(video_id, work)
        wav = torch.from_numpy(decode(path))
        print(f"{video_id}: {title} (YouTube format {fmt}), {wav.shape[1] / 44100:.0f} s")
        ref = wav.mean(0)
        mean, std = ref.mean(), ref.std() + 1e-8
        with torch.no_grad():
            out = apply_model(model, ((wav - mean) / std)[None], shifts=0, split=True, overlap=0.1, progress=True)[0]
        out = out * std + mean

        folder = OUT / "tracks" / f"{video_id}-6s"
        folder.mkdir(parents=True, exist_ok=True)
        for i, name in enumerate(sources):
            pcm = out[i].T.contiguous().numpy().astype("<f4").tobytes()
            subprocess.run([ffmpeg(), "-v", "error", "-y", "-f", "f32le", "-ar", "44100", "-ac", "2", "-i", "-",
                            "-ar", "48000", "-c:a", "libopus", "-b:a", "192k", "-vbr", "on", "-application", "audio",
                            str(folder / f"{name}.opus")], input=pcm, check=True)
        desk_title, bpm, key, chords = desktop_row(video_id)
        track = {
            "id": f"{video_id}-6s",
            "title": f"{desk_title or title} (6 stems)",
            "duration": round(wav.shape[1] / 44100, 3),
            "bpm": bpm if bpm and bpm > 0 else None,
            "key": key,
            "chords": json.loads(chords) if chords else [],
            "stems": [s for s in STEMS_ORDER if s in sources],
            "sampleRate": 48000,
        }
        (folder / "track.json").write_text(json.dumps(track, ensure_ascii=False, indent=1), encoding="utf-8")
        print(f"  -> {folder} ({sum(f.stat().st_size for f in folder.glob('*.opus')) / 1e6:.1f} MB)")
        if args.push:
            adb = Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk" / "platform-tools" / "adb.exe"
            dest = f"/sdcard/Android/data/tn.onedropmusic.app/files/tracks/{folder.name}"
            env = dict(os.environ, MSYS_NO_PATHCONV="1")
            subprocess.run([str(adb), "shell", "mkdir", "-p", dest], check=True, env=env)
            subprocess.run([str(adb), "push", *[str(f) for f in sorted(folder.iterdir())], dest + "/"], check=True, env=env,
                           stdout=subprocess.DEVNULL)
            print("  pushed to the phone")


if __name__ == "__main__":
    main()
