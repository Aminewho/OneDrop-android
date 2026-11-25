"""
Where the desktop app's files are that git doesn't track: its models
(OneDrop/pretrained_models/) and its Python (OneDrop/tools/python-embed/).

They exist only in the main checkout, not in a worktree (OneDropAndroid is
developed in one, on its own branch). ONEDROP_DESKTOP can point elsewhere.
"""

import os
import subprocess
from functools import lru_cache
from pathlib import Path

HERE = Path(__file__).resolve().parent


@lru_cache(maxsize=None)
def desktop_root() -> Path:
    candidates = []
    if os.environ.get("ONEDROP_DESKTOP"):
        candidates.append(Path(os.environ["ONEDROP_DESKTOP"]))
    candidates.append(HERE.parents[1])  # this checkout
    try:
        common = subprocess.run(["git", "rev-parse", "--path-format=absolute", "--git-common-dir"],
                                cwd=HERE, capture_output=True, text=True, check=True).stdout.strip()
        candidates.append(Path(common).parent)  # the main checkout
    except (OSError, subprocess.CalledProcessError):
        pass
    for root in candidates:
        if (root / "OneDrop" / "pretrained_models").is_dir():
            return root
    raise SystemExit("Can't find the desktop's OneDrop/pretrained_models/; set ONEDROP_DESKTOP to the main checkout")


def pretrained_models() -> Path:
    return desktop_root() / "OneDrop" / "pretrained_models"


def python_embed() -> Path:
    return desktop_root() / "OneDrop" / "tools" / "python-embed"
