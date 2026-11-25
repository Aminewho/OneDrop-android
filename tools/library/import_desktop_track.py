"""
Copy separated tracks from the desktop app's library to the phone, in the
Android app's format: four Ogg Opus stems (160 kb/s, 48 kHz) and a track.json.

    tools/.venv/Scripts/python tools/library/import_desktop_track.py --list
    tools/.venv/Scripts/python tools/library/import_desktop_track.py <videoId> [...] [--push]

Reads the desktop database read-only (%LOCALAPPDATA%/OneDrop/database/onedrop.db)
and its stems (%LOCALAPPDATA%/OneDrop/tracks/<id>/); converts with the
desktop's own ffmpeg. Writes tools/out/tracks/<id>/; --push copies that to the
app's files folder on the connected phone (files/tracks/<id>/).

track.json is the app's description of a track (see app/.../library/Track.kt):
{id, title, duration (s), bpm, key, chords: [{start_time, end_time, chord}],
stems: [...], sampleRate}. The chords keep the desktop's format.
"""

import argparse
import json
import os
import sqlite3
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from desktop import desktop_root  # noqa: E402

LOCAL = Path(os.environ["LOCALAPPDATA"]) / "OneDrop"
OUT = HERE.parent / "out" / "tracks"
STEMS = ("vocals", "drums", "bass", "other")
BITRATE = "160k"


def database():
    return sqlite3.connect(f"file:{LOCAL / 'database' / 'onedrop.db'}?mode=ro", uri=True)


def rows(con, ids=None):
    cols = {r[1] for r in con.execute("PRAGMA table_info(video_entry)")}
    key_col = "musical_key" if "musical_key" in cols else "NULL"
    chords_col = "chords" if "chords" in cols else "NULL"
    sql = f"SELECT video_id, video_title, duration, status, bpm, {key_col}, {chords_col} FROM video_entry"
    for r in con.execute(sql):
        if ids is None or r[0] in ids:
            yield dict(zip(("id", "title", "duration", "status", "bpm", "key", "chords"), r))


def stem_file(track_id, stem):
    for ext in ("flac", "wav"):
        p = LOCAL / "tracks" / track_id / f"{stem}.{ext}"
        if p.exists():
            return p
    return None


def convert(row):
    ffmpeg = desktop_root() / "OneDrop" / "tools" / "ffmpeg.exe"
    out = OUT / row["id"]
    out.mkdir(parents=True, exist_ok=True)
    for stem in STEMS:
        src = stem_file(row["id"], stem)
        if src is None:
            raise SystemExit(f"{row['id']}: no {stem} stem")
        subprocess.run([str(ffmpeg), "-hide_banner", "-loglevel", "error", "-y", "-i", str(src),
                        "-ac", "2", "-ar", "48000", "-c:a", "libopus", "-b:a", BITRATE, "-vbr", "on",
                        "-application", "audio", str(out / f"{stem}.opus")], check=True)
    probe = subprocess.run([str(ffmpeg.with_name("ffprobe.exe")), "-v", "error", "-show_entries", "format=duration",
                            "-of", "csv=p=0", str(stem_file(row["id"], "vocals"))], capture_output=True, text=True, check=True)
    track = {
        "id": row["id"],
        "title": row["title"],
        "duration": round(float(probe.stdout.strip()), 3),
        "bpm": row["bpm"] if row["bpm"] and row["bpm"] > 0 else None,
        "key": row["key"],
        "chords": json.loads(row["chords"]) if row["chords"] else [],
        "stems": list(STEMS),
        "sampleRate": 48000,
    }
    (out / "track.json").write_text(json.dumps(track, ensure_ascii=False, indent=1), encoding="utf-8")
    size = sum(f.stat().st_size for f in out.glob("*.opus"))
    print(f"{row['id']}: {track['title']} — {track['duration']:.0f} s, stems {size / 1e6:.1f} MB "
          f"(desktop FLAC {sum(stem_file(row['id'], s).stat().st_size for s in STEMS) / 1e6:.0f} MB)")
    return out


def push(folder: Path):
    adb = Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk" / "platform-tools" / "adb.exe"
    dest = f"/sdcard/Android/data/tn.onedropmusic.app/files/tracks/{folder.name}"
    subprocess.run([str(adb), "shell", "mkdir", "-p", dest], check=True)
    subprocess.run([str(adb), "push", *[str(f) for f in sorted(folder.iterdir())], dest + "/"], check=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("ids", nargs="*")
    ap.add_argument("--list", action="store_true")
    ap.add_argument("--push", action="store_true")
    args = ap.parse_args()
    con = database()
    if args.list or not args.ids:
        for r in rows(con):
            stems = all(stem_file(r["id"], s) for s in STEMS)
            print(f"{r['id']}  {r['status']:10s} bpm {r['bpm']}  key {r['key']}  chords {len(json.loads(r['chords'])) if r['chords'] else 0:4d}  "
                  f"{'stems ok' if stems else 'no stems'}  {r['title']}")
        return
    found = list(rows(con, set(args.ids)))
    for r in found:
        folder = convert(r)
        if args.push:
            push(folder)


if __name__ == "__main__":
    main()
