"""Bake the 8 surrounding OSM tiles of each city (3x3 city map) into runtime assets.

For each city and each tile (dx,dz) in {-1,0,1} except (0,0):
  - build_map_glb.py --city <city> --tile-x dx --tile-z dz --texture-size 512
  - bake_clip_mesh.py -> app/src/main/assets/maps/tiles/<city>_t<dx>_<dz>_mesh.bin + _atlas.png

Center tiles (0,0) keep the existing high-res assets (<city>_mesh.bin / <city>_atlas.png).
Run: python tools/mapgen/bake_city_tiles.py [city ...]
"""

from __future__ import annotations

import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).parents[2]
MAPGEN = Path(__file__).parent
OUT_MAPS = ROOT / "app" / "src" / "main" / "assets" / "maps" / "tiles"
CITIES = ["lujiazui", "guomao", "futian", "zhujiang", "qianjiang"]


def run(cmd: list[str]) -> None:
    r = subprocess.run(cmd, cwd=str(ROOT))
    if r.returncode != 0:
        raise SystemExit(f"command failed: {' '.join(cmd)}")


def main() -> int:
    cities = sys.argv[1:] or CITIES
    OUT_MAPS.mkdir(parents=True, exist_ok=True)
    total = 0
    for city in cities:
        for dz in (-1, 0, 1):
            for dx in (-1, 0, 1):
                if dx == 0 and dz == 0:
                    continue
                stem = f"{city}_t{dx}_{dz}"
                src = MAPGEN / "data" / city / "tiles" / f"t{dx}_{dz}" / "osm_merged.xml"
                if not src.exists():
                    print(f"[skip] missing OSM tile {src}", flush=True)
                    continue
                out_bin = OUT_MAPS / f"{stem}_mesh.bin"
                out_atlas = OUT_MAPS / f"{stem}_atlas.png"
                if out_bin.exists() and out_atlas.exists():
                    print(f"[skip] baked {stem}", flush=True)
                    continue
                t0 = time.time()
                print(f"[bake] {city} t{dx}_{dz}", flush=True)
                run([
                    sys.executable, "-X", "utf8", str(MAPGEN / "build_map_glb.py"),
                    "--city", city, "--tile-x", str(dx), "--tile-z", str(dz),
                    "--texture-size", "512",
                    "--osm", str(src),
                ])
                glb = MAPGEN / "out" / "tiles" / f"{stem}.glb"
                run([
                    sys.executable, "-X", "utf8", str(MAPGEN / "bake_clip_mesh.py"),
                    "--glb", str(glb),
                    "--out-bin", str(out_bin),
                    "--out-atlas", str(out_atlas),
                ])
                total += 1
                print(f"[done] {stem} in {time.time() - t0:.1f}s", flush=True)
    print(f"baked {total} tiles", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
