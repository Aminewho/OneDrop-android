"""
The app's icon from the desktop's logo (OneDropMusic/client/src/assets/logos/OneDrop.png: the drop
with the band, on a dark rounded square).

Android draws launcher icons from two layers that it crops to the phone's shape (circle, squircle,
rounded square): the background is the logo's dark gradient (res/drawable/ic_launcher_background.xml,
written by hand), the foreground is the drop alone, cut out of the logo here, with its edges kept
smooth. Also writes the drop for the app's own screens (drawable-nodpi/logo_drop.png).

    tools/.venv/Scripts/python.exe tools/icon/make_icon.py

Needs Pillow and numpy.
"""

import os
import sys

import numpy as np
from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
ANDROID = os.path.dirname(os.path.dirname(HERE))
# The desktop's repository: ONEDROP_DESKTOP, else a folder named OneDrop next to this one.
DESKTOP = os.environ.get("ONEDROP_DESKTOP") or os.path.join(os.path.dirname(ANDROID), "OneDrop")
LOGO = os.path.join(DESKTOP, "OneDropMusic", "client", "src", "assets", "logos", "OneDrop.png")
RES = os.path.join(ANDROID, "app", "src", "main", "res")

# Adaptive icon: a 108 dp layer, of which launchers show the middle 72 dp at most and only the
# middle 66 dp circle for sure. The drop takes 60 dp in height: inside that circle, and about the
# share of the square it has on the desktop.
LAYER_DP = 108
DROP_DP = 60
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
IN_APP_HEIGHT = 288  # px: 96 dp on the phone's xxhdpi screen

# Background pixels: those within this distance of their row's background color (the logo is a
# vertical gradient, slightly dithered).
BACKGROUND_DISTANCE = 14
# A color this far from the background is fully the drop: the edge's pixels in between are partly
# drop, partly background (anti-aliasing), and get that share as alpha.
EDGE_DISTANCE = 90
BACKGROUND_POINT = (110, 256)  # left of the drop
DROP_POINT = (256, 200)        # in the drop's blue


def cut_drop(logo):
    rgba = np.asarray(logo.convert("RGBA")).astype(np.float32)
    rgb, alpha = rgba[..., :3], rgba[..., 3]
    h, w = alpha.shape
    # The background's color on each row, left of the drop (which starts around x = 135).
    rows = np.median(rgb[:, 105:118], axis=1)
    for y in range(h):  # rows above and below the rounded square: the nearest row inside
        if alpha[y, 105:118].min() < 255:
            rows[y] = np.nan
    valid = np.where(~np.isnan(rows[:, 0]))[0]
    for y in range(h):
        if np.isnan(rows[y, 0]):
            rows[y] = rows[valid[np.argmin(np.abs(valid - y))]]
    distance = np.abs(rgb - rows[:, None, :]).max(axis=2)

    # The background: what's background-like and reachable from a point of it beside the drop;
    # dark pixels inside the drop (the band's silhouettes) aren't reachable from there.
    like = ((distance < BACKGROUND_DISTANCE) & (alpha == 255)).astype(np.uint8) * 255
    mask = Image.fromarray(like, "L").copy()  # (Pillow 13 doesn't fill an image backed by an array)
    ImageDraw.floodfill(mask, BACKGROUND_POINT, 128)
    # The drop: what isn't background and is connected to a point of the drop (the square's
    # lighter rim isn't: background lies between them).
    rest = Image.fromarray(((np.asarray(mask) != 128) & (alpha == 255)).astype(np.uint8) * 255, "L").copy()
    ImageDraw.floodfill(rest, DROP_POINT, 64)
    drop = np.asarray(rest) == 64
    background = ~drop

    # Alpha: 0 on the background, 1 inside the drop; on its edge (a 2-pixel band), the share of drop.
    near = drop.copy()
    for _ in range(2):  # the background pixels next to the drop
        grown = near.copy()
        grown[1:, :] |= near[:-1, :]
        grown[:-1, :] |= near[1:, :]
        grown[:, 1:] |= near[:, :-1]
        grown[:, :-1] |= near[:, 1:]
        near = grown
    a = np.where(drop, 1.0, 0.0)
    edge = near & background
    a[edge] = np.clip(distance[edge] / EDGE_DISTANCE, 0, 1)
    # The drop's own outermost pixels are anti-aliased too.
    inner_edge = drop & ~np.roll(drop, 1, 0) | drop & ~np.roll(drop, -1, 0) | drop & ~np.roll(drop, 1, 1) | drop & ~np.roll(drop, -1, 1)
    a[inner_edge] = np.clip(distance[inner_edge] / EDGE_DISTANCE, 0.0, 1.0)
    # Un-mix the background out of the edge's colors.
    bg = np.broadcast_to(rows[:, None, :], rgb.shape)
    safe = np.maximum(a, 1e-3)[..., None]
    color = np.where(a[..., None] > 0, (rgb - (1 - a[..., None]) * bg) / safe, 0)
    out = np.dstack([np.clip(color, 0, 255), a * 255]).astype(np.uint8)
    image = Image.fromarray(out, "RGBA")
    box = image.getbbox()
    print(f"drop: {box} in the {w}x{h} logo; background from {rows[60]} (top) to {rows[450]} (bottom)")
    return image.crop(box)


def scaled(drop, height):
    width = round(drop.width * height / drop.height)
    return drop.resize((width, height), Image.LANCZOS)


def main():
    if not os.path.isfile(LOGO):
        sys.exit(f"no logo at {LOGO}")
    drop = cut_drop(Image.open(LOGO))
    for name, scale in DENSITIES.items():
        size = round(LAYER_DP * scale)
        layer = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        d = scaled(drop, round(DROP_DP * scale))
        layer.alpha_composite(d, ((size - d.width) // 2, (size - d.height) // 2))
        folder = os.path.join(RES, f"mipmap-{name}")
        os.makedirs(folder, exist_ok=True)
        layer.save(os.path.join(folder, "ic_launcher_foreground.png"), optimize=True)
    folder = os.path.join(RES, "drawable-nodpi")
    os.makedirs(folder, exist_ok=True)
    scaled(drop, IN_APP_HEIGHT).save(os.path.join(folder, "logo_drop.png"), optimize=True)
    print("written to", RES)


if __name__ == "__main__":
    main()
