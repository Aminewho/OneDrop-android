"""
Does the player clip? For a song's Opus stems: each stem's peak (above 1.0, the
player's 16-bit cache chops it), and the mix's peak at the starting volume (0.8
per stem) and at full volume, with how many samples go over full scale.

    tools/.venv/Scripts/python tools/library/clip_check.py <folder with the 4 .opus>
"""

import subprocess
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from desktop import desktop_root  # noqa: E402

STEMS = ("vocals", "drums", "bass", "other")


def decode(path):
    ffmpeg = desktop_root() / "OneDrop" / "tools" / "ffmpeg.exe"
    raw = subprocess.run([str(ffmpeg), "-v", "error", "-i", str(path), "-f", "f32le", "-ac", "2", "-ar", "48000", "-"],
                         capture_output=True, check=True).stdout
    return np.frombuffer(raw, dtype="<f4").reshape(-1, 2)


def main():
    folder = Path(sys.argv[1])
    stems = {s: decode(folder / f"{s}.opus") for s in STEMS}
    n = min(len(x) for x in stems.values())
    for s, x in stems.items():
        over = np.count_nonzero(np.abs(x[:n]) > 1.0)
        print(f"  {s:7s} peak {np.abs(x).max():.3f}   samples over 1.0: {over}")
    for gain in (0.8, 1.0):
        mix = sum(gain * np.clip(x[:n], -1, 1) for x in stems.values())  # as the player: stems clipped to 16-bit
        over = np.abs(mix) > 1.0
        seconds = len(np.unique(np.nonzero(over)[0] // 48000))
        print(f"  mix at {gain:.1f} per stem: peak {np.abs(mix).max():.3f}, samples over 1.0: {np.count_nonzero(over)} "
              f"(in {seconds} different seconds of the song)")


if __name__ == "__main__":
    main()
