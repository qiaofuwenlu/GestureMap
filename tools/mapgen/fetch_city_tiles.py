"""Fetch surrounding OSM tiles (3x3 grid around each city center) for offline real-map expansion.

For every city, fetches the 8 neighboring tiles (dx, dz in {-1,0,1} except 0,0).
Each tile is one OSM API bbox request (same physical size as the center tile:
~2.28km x ~2.21km); if the API rejects it as too large, falls back to 2x2 subcells merged.
Saves to tools/mapgen/data/<city>/tiles/t<dx>_<dz>/osm_merged.xml.

Data (c) OpenStreetMap contributors, ODbL 1.0.
"""

from __future__ import annotations

import math
import os
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

import requests

PROXY = os.environ.get("OSM_PROXY", "http://127.0.0.1:7897")
API = "https://api.openstreetmap.org/api/0.6/map"
HEADERS = {"User-Agent": "GestureMap-MapBake/1.0 (offline 3D map for PICO Spatial SDK)"}

# (lat0, lon0, half_lat, half_lon) — matches build_map_glb.py tile geometry.
CITIES = {
    "lujiazui": (31.2370, 121.5010, (31.2470 - 31.2270) / 2, (121.5130 - 121.4890) / 2),
    "guomao": None,
    "futian": None,
    "zhujiang": None,
    "qianjiang": None,
}
CENTER_COORDS = {
    "guomao": (39.9088, 116.4595),
    "futian": (22.5400, 114.0570),
    "zhujiang": (23.1150, 113.3215),
    "qianjiang": (30.2460, 120.2120),
}


def city_geom(city: str):
    if city == "lujiazui":
        return CITIES[city]
    lat, lon = CENTER_COORDS[city]
    dlat = 1105.4 / 110540.0
    dlon = 1142.2 / (111320.0 * math.cos(math.radians(lat)))
    return lat, lon, dlat, dlon


def fetch_raw(south: float, west: float, north: float, east: float) -> tuple[int, bytes]:
    proxies = {"http": PROXY, "https": PROXY} if PROXY else None
    params = {"bbox": f"{west},{south},{east},{north}"}
    last = None
    for attempt in range(4):
        try:
            r = requests.get(API, params=params, headers=HEADERS, proxies=proxies, timeout=150)
            if r.status_code == 200:
                return 200, r.content
            if r.status_code == 400:
                return 400, r.text.encode("utf-8")
            last = f"HTTP {r.status_code}"
        except Exception as e:  # noqa: BLE001
            last = f"{type(e).__name__}: {str(e)[:100]}"
        time.sleep(2 + attempt * 2)
    raise RuntimeError(f"fetch failed {south},{west},{north},{east}: {last}")


def merge_xml_parts(parts: list[bytes]) -> bytes:
    nodes: dict[str, ET.Element] = {}
    ways: dict[str, ET.Element] = {}
    rels: dict[str, ET.Element] = {}
    for data in parts:
        root = ET.fromstring(data)
        for el in root:
            if el.tag == "node":
                nodes.setdefault(el.attrib["id"], el)
            elif el.tag == "way":
                ways.setdefault(el.attrib["id"], el)
            elif el.tag == "relation":
                rels.setdefault(el.attrib["id"], el)
    root = ET.Element("osm", version="0.6", generator="GestureMap-fetch-tiles")
    for n in nodes.values():
        root.append(n)
    for w in ways.values():
        root.append(w)
    for r in rels.values():
        root.append(r)
    return ET.tostring(root, encoding="utf-8", xml_declaration=True)


def fetch_tile(south: float, west: float, north: float, east: float) -> tuple[bytes, str]:
    code, data = fetch_raw(south, west, north, east)
    if code == 200:
        return data, "1x1"
    # Too many nodes: split into 2x2 subcells and merge.
    mlat = (south + north) / 2
    mlon = (west + east) / 2
    parts = []
    for (s, n) in ((south, mlat), (mlat, north)):
        for (w, e) in ((west, mlon), (mlon, east)):
            c, d = fetch_raw(s, w, n, e)
            if c != 200:
                raise RuntimeError(f"subcell rejected {s},{w},{n},{e}: {d[:120]!r}")
            parts.append(d)
            time.sleep(0.3)
    return merge_xml_parts(parts), "2x2"


def main() -> int:
    base = Path(__file__).parent / "data"
    only = sys.argv[1:] or list(CITIES.keys())
    for city in only:
        if city not in CITIES:
            continue
        lat0, lon0, dlat, dlon = city_geom(city)
        for dz in (-1, 0, 1):
            for dx in (-1, 0, 1):
                if dx == 0 and dz == 0:
                    continue
                out = base / city / "tiles" / f"t{dx}_{dz}" / "osm_merged.xml"
                if out.exists() and out.stat().st_size > 1000:
                    print(f"[skip] {city} t{dx}_{dz} exists {out.stat().st_size} bytes", flush=True)
                    continue
                clat = lat0 + dz * 2 * dlat
                clon = lon0 + dx * 2 * dlon
                s, n = clat - dlat, clat + dlat
                w, e = clon - dlon, clon + dlon
                t0 = time.time()
                print(f"[fetch] {city} t{dx}_{dz} bbox={w:.5f},{s:.5f},{e:.5f},{n:.5f}", flush=True)
                data, mode = fetch_tile(s, w, n, e)
                out.parent.mkdir(parents=True, exist_ok=True)
                out.write_bytes(data)
                print(
                    f"  -> {mode} {len(data)} bytes in {time.time() - t0:.1f}s : {out}",
                    flush=True,
                )
    return 0


if __name__ == "__main__":
    sys.exit(main())
