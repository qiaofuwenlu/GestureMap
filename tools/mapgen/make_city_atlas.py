"""Generate the procedural city atlas used by the infinite map (ProcCityMesh).

Output:
  app/src/main/assets/maps/city_atlas.png   (1024 x 512, 8 cols x 4 rows of 128 px tiles)

Layout (row from top):
  row 0: ground cells
    0 asphalt road (block tile base)   1 sidewalk / block pavement
    2 park (paths + trees)             3 plaza (stone + ring)
    4 residential yard                 5 modern pavement
    6 park 2                           7 dark asphalt
  row 1: facade styles 0..7
  row 2: facade styles 8..15
  row 3: roof styles 0..7

Runtime samples v=0 at the bottom of the PNG (OpenGL convention), so the Kotlin side
maps rowFromTop to v = 1 - row/ROWS. Keep this layout in sync with CityAtlas in
ProcCityMesh.kt.

Run: python tools/mapgen/make_city_atlas.py
"""
from __future__ import annotations

import math
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "app" / "src" / "main" / "assets" / "maps" / "city_atlas.png"

TILE = 128
COLS = 8
ROWS = 4
W = TILE * COLS
H = TILE * ROWS


def noisy(base, amp=4.0, seed=0):
    rng = np.random.default_rng(seed)
    n = rng.normal(0.0, amp, (TILE, TILE, 1))
    arr = np.clip(np.array(base, dtype=np.float32)[None, None, :] + n, 0, 255).astype(np.uint8)
    return Image.fromarray(arr, mode="RGB")


def draw_ground():
    tiles = []

    # 0 asphalt road tile (visible strips are the outer margins of each block tile)
    img = noisy((48, 52, 60), 4.0, 101)
    d = ImageDraw.Draw(img)
    # subtle speckles + lane dashes along the block-boundary road centerlines
    rng = np.random.default_rng(102)
    for _ in range(80):
        x, y = int(rng.integers(0, TILE)), int(rng.integers(0, TILE))
        c = int(rng.integers(-10, 14))
        d.point((x, y), fill=(58 + c, 62 + c, 70 + c))
    for k in range(0, TILE, 16):
        d.line([(0, k), (0, k + 7)], fill=(196, 178, 132), width=2)
        d.line([(TILE - 1, k), (TILE - 1, k + 7)], fill=(196, 178, 132), width=2)
        d.line([(k, 0), (k + 7, 0)], fill=(196, 178, 132), width=2)
        d.line([(k, TILE - 1), (k + 7, TILE - 1)], fill=(196, 178, 132), width=2)
    tiles.append(img)

    # 1 sidewalk / block pavement
    img = noisy((186, 186, 180), 3.0, 111)
    d = ImageDraw.Draw(img)
    for k in range(0, TILE, 16):
        d.line([(k, 0), (k, TILE)], fill=(166, 166, 160), width=1)
        d.line([(0, k), (TILE, k)], fill=(166, 166, 160), width=1)
    d.rectangle([0, 0, TILE - 1, TILE - 1], outline=(150, 152, 148), width=3)
    tiles.append(img)

    # 2 park with paths + trees
    img = noisy((96, 150, 88), 5.0, 121)
    d = ImageDraw.Draw(img)
    rng = np.random.default_rng(122)
    d.line([(0, 74), (34, 66), (70, 72), (128, 58)], fill=(198, 188, 162), width=7)
    d.line([(64, 0), (60, 30), (74, 74), (68, 128)], fill=(198, 188, 162), width=5)
    for _ in range(90):
        x, y = int(rng.integers(4, TILE - 4)), int(rng.integers(4, TILE - 4))
        r = int(rng.integers(2, 5))
        g = int(rng.integers(-18, 22))
        d.ellipse([x - r, y - r, x + r, y + r], fill=(78 + g // 2, 132 + g, 70 + g // 2))
    tiles.append(img)

    # 3 plaza: warm stone + circular motif
    img = noisy((196, 182, 160), 3.0, 131)
    d = ImageDraw.Draw(img)
    for k in range(0, TILE, 16):
        d.line([(k, 0), (k, TILE)], fill=(178, 164, 142), width=1)
        d.line([(0, k), (TILE, k)], fill=(178, 164, 142), width=1)
    for r, c in ((44, (172, 158, 136)), (30, (206, 192, 170)), (18, (176, 162, 140))):
        d.ellipse([64 - r, 64 - r, 64 + r, 64 + r], outline=c, width=4)
    tiles.append(img)

    # 4 residential yard
    img = noisy((202, 196, 184), 2.5, 141)
    d = ImageDraw.Draw(img)
    for k in range(0, TILE, 24):
        d.line([(k, 0), (k, TILE)], fill=(184, 178, 166), width=1)
        d.line([(0, k), (TILE, k)], fill=(184, 178, 166), width=1)
    d.rectangle([24, 28, 54, 58], fill=(150, 170, 130))
    d.rectangle([76, 70, 104, 96], fill=(150, 170, 130))
    tiles.append(img)

    # 5 modern pavement (cool grey)
    img = noisy((176, 186, 194), 3.0, 151)
    d = ImageDraw.Draw(img)
    for k in range(0, TILE, 12):
        d.line([(k, 0), (k, TILE)], fill=(158, 168, 178), width=1)
        d.line([(0, k), (TILE, k)], fill=(158, 168, 178), width=1)
    tiles.append(img)

    # 6 park 2 (denser trees, diagonal path)
    img = noisy((88, 146, 90), 5.0, 161)
    d = ImageDraw.Draw(img)
    d.line([(0, 0), (128, 128)], fill=(200, 190, 164), width=6)
    d.line([(128, 0), (86, 42), (42, 86), (0, 128)], fill=(198, 188, 162), width=4)
    rng = np.random.default_rng(162)
    for _ in range(110):
        x, y = int(rng.integers(4, TILE - 4)), int(rng.integers(4, TILE - 4))
        r = int(rng.integers(2, 4))
        g = int(rng.integers(-18, 20))
        d.ellipse([x - r, y - r, x + r, y + r], fill=(74 + g // 2, 126 + g, 66 + g // 2))
    tiles.append(img)

    # 7 dark asphalt variant
    img = noisy((58, 62, 70), 4.0, 171)
    d = ImageDraw.Draw(img)
    for k in range(0, TILE, 20):
        d.line([(0, k), (4, k)], fill=(186, 186, 186), width=1)
    tiles.append(img)

    return tiles


def facade(base, window, band, pattern, seed, glass=False):
    img = noisy(base, 2.5, seed)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, TILE - 1, TILE - 1], outline=band, width=2)
    if pattern == "ribbon":
        # 4 horizontal window bands with mullions
        for row in range(4):
            y0 = 12 + row * 28
            d.rectangle([3, y0, TILE - 4, y0 + 15], fill=window)
            for x in range(6, TILE - 4, 10):
                d.line([(x, y0), (x, y0 + 15)], fill=band, width=2)
            d.line([(3, y0), (TILE - 4, y0)], fill=tuple(min(255, c + 22) for c in window), width=1)
            if glass:
                for x in range(8, TILE - 8, 20):
                    d.line([(x, y0 + 2), (x + 5, y0 + 13)], fill=tuple(min(255, c + 30) for c in window), width=1)
    elif pattern == "grid":
        # 4 x 4 punched windows
        for row in range(4):
            for col in range(4):
                x0 = 10 + col * 28
                y0 = 10 + row * 28
                d.rectangle([x0, y0, x0 + 18, y0 + 16], fill=window)
                d.rectangle([x0, y0, x0 + 18, y0 + 2], fill=tuple(min(255, c + 20) for c in window))
                d.line([(x0 + 9, y0), (x0 + 9, y0 + 16)], fill=band, width=1)
        for y in range(0, TILE, 28):
            d.line([(0, y), (TILE, y)], fill=band, width=1)
    else:  # "strip"
        for row in range(5):
            y0 = 8 + row * 23
            d.rectangle([4, y0, TILE - 5, y0 + 11], fill=window)
            d.line([(4, y0 + 11), (TILE - 5, y0 + 11)], fill=band, width=2)
            for x in range(18, TILE - 6, 22):
                d.line([(x, y0), (x, y0 + 11)], fill=band, width=1)
    return img


FACADES = [
    # base, window, band, pattern, glass
    ((98, 140, 190), (156, 208, 246), (72, 108, 152), "ribbon", True),   # 0 blue glass
    ((82, 142, 148), (152, 220, 216), (60, 112, 122), "ribbon", True),   # 1 teal glass
    ((154, 160, 168), (104, 124, 148), (126, 132, 142), "grid", False),  # 2 grey office
    ((206, 188, 160), (124, 130, 132), (174, 156, 130), "grid", False),  # 3 beige residential
    ((168, 110, 86), (116, 130, 142), (132, 86, 66), "grid", False),     # 4 brick
    ((218, 218, 212), (126, 150, 172), (186, 188, 184), "strip", False), # 5 white modern
    ((148, 124, 94), (112, 128, 142), (116, 96, 72), "grid", False),     # 6 bronze
    ((62, 74, 98), (102, 148, 194), (44, 54, 74), "ribbon", True),       # 7 dark glass
    ((132, 164, 194), (188, 222, 246), (104, 134, 166), "ribbon", True), # 8 light blue glass
    ((148, 164, 138), (170, 198, 188), (118, 134, 112), "strip", False), # 9 sage
    ((220, 202, 172), (108, 130, 146), (190, 170, 142), "grid", False),  # 10 cream
    ((122, 132, 146), (176, 194, 210), (96, 104, 120), "ribbon", True),  # 11 steel
    ((194, 166, 132), (116, 122, 130), (162, 136, 106), "grid", False),  # 12 sand
    ((56, 72, 108), (98, 144, 208), (38, 50, 80), "strip", False),       # 13 navy glass
    ((186, 126, 98), (140, 146, 150), (150, 98, 76), "strip", False),    # 14 terracotta
    ((96, 100, 108), (162, 178, 192), (72, 76, 84), "grid", False),      # 15 graphite
]


def roofs():
    cols = [
        (196, 198, 196), (92, 96, 102), (110, 124, 142), (150, 112, 92),
        (112, 150, 104), (215, 210, 198), (140, 148, 156), (70, 76, 86),
    ]
    out = []
    for i, c in enumerate(cols):
        img = noisy(c, 3.0, 200 + i)
        d = ImageDraw.Draw(img)
        dark = tuple(max(0, v - 34) for v in c)
        light = tuple(min(255, v + 22) for v in c)
        d.rectangle([0, 0, TILE - 1, TILE - 1], outline=dark, width=6)
        d.rectangle([18, 18, 54, 44], fill=light, outline=dark)
        d.rectangle([72, 58, 108, 100], fill=dark)
        d.rectangle([76, 62, 104, 96], fill=tuple(min(255, v + 10) for v in c))
        out.append(img)
    return out


def main():
    atlas = Image.new("RGB", (W, H), (0, 0, 0))
    grounds = draw_ground()
    for i, img in enumerate(grounds):
        atlas.paste(img, (i * TILE, 0))
    for i, (base, win, band, pattern, glass) in enumerate(FACADES):
        row = 1 + i // COLS
        col = i % COLS
        atlas.paste(facade(base, win, band, pattern, 300 + i, glass), (col * TILE, row * TILE))
    for i, img in enumerate(roofs()):
        atlas.paste(img, (i * TILE, 3 * TILE))
    OUT.parent.mkdir(parents=True, exist_ok=True)
    atlas.save(OUT, optimize=True)
    print(f"city atlas saved: {OUT} {atlas.size} {OUT.stat().st_size} bytes")


if __name__ == "__main__":
    main()
