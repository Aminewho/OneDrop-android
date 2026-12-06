"""
Where the desktop app's files are, which some tools use (never the app): its
models (OneDrop/pretrained_models/) and its Python (OneDrop/tools/python-embed/),
which its git doesn't track, and some of its source.

The desktop has its own repository. ONEDROP_DESKTOP points to a checkout of it;
without it, a folder named OneDrop next to this repository is tried.
"""

import os
from functools import lru_cache
from pathlib import Path

HERE = Path(__file__).resolve().parent


@lru_cache(maxsize=None)
def desktop_root() -> Path:
    candidates = []
    if os.environ.get("ONEDROP_DESKTOP"):
        candidates.append(Path(os.environ["ONEDROP_DESKTOP"]))
    candidates.append(HERE.parents[1] / "OneDrop")  # next to this repository
    for root in candidates:
        if (root / "OneDrop" / "pretrained_models").is_dir():
            return root
    raise SystemExit("Can't find the desktop's OneDrop/pretrained_models/; set ONEDROP_DESKTOP to a checkout of the desktop's repository")


def pretrained_models() -> Path:
    return desktop_root() / "OneDrop" / "pretrained_models"


def python_embed() -> Path:
    return desktop_root() / "OneDrop" / "tools" / "python-embed"
