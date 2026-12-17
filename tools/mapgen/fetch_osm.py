"""Fetch OSM data tiles for a bounding box via the OSM API (uses local proxy when needed).

Data (c) OpenStreetMap contributors, ODbL 1.0.
"""

from __future__ import annotations

import argparse
import os
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

import requests

PROXY = os.environ.get("OSM_PROXY", "http://127.0.0.1:7897")
API = "https://api.openstreetmap.org/api/0.6/map"
HEADERS = {"User-Agent": "GestureMap-MapBake/1.0 (offline 3D map for PICO Spatial SDK)"}


def fetch_bbox(south: float, west: float, north: float, east: float) -> bytes:
    params = {"bbox": f"{west},{south},{east},{north}"}
    proxies = {"http": PROXY, "https": PROXY} if PROXY else None
    for attempt in range(4):
        try:
            r = requests.get(API, params=params, headers=HEADERS, proxies=proxies, timeout=120)
            if r.status_code == 200:
                return r.content
            print(f"  HTTP {r.status_code}: {r.text[:160]}", flush=True)
        except Exception as e:  # noqa: BLE001
            print(f"  attempt {attempt + 1} failed: {e}", flush=True)
        time.sleep(2 + attempt * 2)
    raise RuntimeError(f"failed to fetch bbox {south},{west},{north},{east}")


def merge_into(out_dir: Path, south: float, west: float, north: float, east: float,
               nx: int, ny: int) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    nodes: dict[str, ET.Element] = {}
    ways: dict[str, ET.Element] = {}
    rels: dict[str, ET.Element] = {}

    dx = (east - west) / nx
    dy = (north - south) / ny
    for iy in range(ny):
        for ix in range(nx):
            s = south + iy * dy
            n = s + dy
            w = west + ix * dx
            e = w + dx
            tag = f"t{iy}_{ix}"
            print(f"fetch {tag}: {w:.5f},{s:.5f},{e:.5f},{n:.5f}", flush=True)
            data = fetch_bbox(s, w, n, e)
            root = ET.fromstring(data)
            c_nodes = c_ways = c_rels = 0
            for el in root:
                if el.tag == "node":
                    if el.attrib["id"] not in nodes:
                        nodes[el.attrib["id"]] = el
                        c_nodes += 1
                elif el.tag == "way":
                    if el.attrib["id"] not in ways:
                        ways[el.attrib["id"]] = el
                        c_ways += 1
                elif el.tag == "relation":
                    if el.attrib["id"] not in rels:
                        rels[el.attrib["id"]] = el
                        c_rels += 1
            print(f"  +nodes={c_nodes} +ways={c_ways} +rels={c_rels}", flush=True)

    root = ET.Element("osm", version="0.6", generator="GestureMap-fetch")
    for n in nodes.values():
        root.append(n)
    for w in ways.values():
        root.append(w)
    for r in rels.values():
        root.append(r)
    out = out_dir / "osm_merged.xml"
    ET.ElementTree(root).write(out, encoding="utf-8", xml_declaration=True)
    print(f"merged -> {out} nodes={len(nodes)} ways={len(ways)} rels={len(rels)}", flush=True)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--south", type=float, default=31.2270)
    ap.add_argument("--west", type=float, default=121.4890)
    ap.add_argument("--north", type=float, default=31.2470)
    ap.add_argument("--east", type=float, default=121.5130)
    ap.add_argument("--nx", type=int, default=3)
    ap.add_argument("--ny", type=int, default=3)
    ap.add_argument("--out", type=Path, default=Path(__file__).parent / "data")
    args = ap.parse_args()
    merge_into(args.out, args.south, args.west, args.north, args.east, args.nx, args.ny)


if __name__ == "__main__":
    sys.exit(main())
