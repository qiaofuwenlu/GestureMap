"""Bake a compact, fast-loading 3D city map GLB (Lujiazui, Shanghai) from OSM data.

Outputs:
  app/src/main/assets/maps/lujiazui.glb
  tools/mapgen/out/map_meta.json   (landmark coordinates for in-app labels)

Data (c) OpenStreetMap contributors, ODbL 1.0.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import struct
import xml.etree.ElementTree as ET
from pathlib import Path

from earcut.earcut import earcut as earcut_triangulate
import numpy as np
from PIL import Image, ImageDraw
from shapely.geometry import LineString, Point, Polygon, box
from shapely.geometry.polygon import orient
from shapely.validation import make_valid

# ---------------------------------------------------------------------------
# Region config (Lujiazui, Shanghai)
# ---------------------------------------------------------------------------
WEST, EAST = 121.4890, 121.5130
SOUTH, NORTH = 31.2270, 31.2470
LAT0 = (SOUTH + NORTH) / 2
LON0 = (WEST + EAST) / 2
MX = 111320.0 * math.cos(math.radians(LAT0))
MY = 110540.0

X_MIN = (WEST - LON0) * MX
X_MAX = (EAST - LON0) * MX
Y_MIN = (SOUTH - LAT0) * MY  # south
Y_MAX = (NORTH - LAT0) * MY  # north
MAP_W = X_MAX - X_MIN
MAP_H = Y_MAX - Y_MIN
REGION = box(X_MIN, Y_MIN, X_MAX, Y_MAX)

TEX_SIZE = 1280

LANDMARKS = {
    "上海中心大厦": "shanghai_tower",
    "上海环球金融中心": "swfc",
    "金茂大厦": "jinmao",
    "东方明珠电视塔": "oriental_pearl",
}


# Multi-city configs. Non-Lujiazui cities use the same physical extent
# (half_x=1142.2m, half_z=1105.4m) so runtime viewport clipping constants
# (REAL_HALF_X / REAL_HALF_Z / BASE_HALF_*) are shared by every city.
CITY_CONFIGS = {
    "lujiazui": {
        "title": "Lujiazui, Shanghai",
        "glb_name": "LujiazuiMap",
        "bbox": (31.2270, 121.4890, 31.2470, 121.5130),
        "landmarks": True,
    },
    "guomao": {
        "title": "Guomao, Beijing",
        "glb_name": "GuomaoMap",
        "center": (39.9088, 116.4595),
        "landmarks": False,
        "height_cap": 620.0,
    },
    "futian": {
        "title": "Futian, Shenzhen",
        "glb_name": "FutianMap",
        "center": (22.5400, 114.0570),
        "landmarks": False,
        "height_cap": 620.0,
    },
    "zhujiang": {
        "title": "Zhujiang New Town, Guangzhou",
        "glb_name": "ZhujiangMap",
        "center": (23.1150, 113.3215),
        "landmarks": False,
        "height_cap": 620.0,
    },
    "qianjiang": {
        "title": "Qianjiang New Town, Hangzhou",
        "glb_name": "QianjiangMap",
        "center": (30.2460, 120.2120),
        "landmarks": False,
        "height_cap": 620.0,
    },
}

# 其他城市 OSM 缺失高度标签的知名地标：按名称补高度（米）。
NAME_HEIGHT_OVERRIDES = {
    "广州塔": 600.0,
    "广州周大福金融中心": 530.0,
}

# 建筑高度上限（Lujiazui 保持 280m，其余城市允许记录真实超高层到 620m）。
HEIGHT_CAP = 280.0

CITY_TITLE = "Lujiazui, Shanghai"
GLB_NAME = "LujiazuiMap"


def configure_city(city: str, tile_x: int = 0, tile_z: int = 0) -> None:
    """Switch module-level projection / bbox globals to the requested city (and optional 3x3 tile).

    Tile (0,0) is the center tile (same extent as the original city map).
    Tiles (dx,dz) in {-1,0,1} share the SAME projection origin (city center LAT0/LON0) so all
    tiles of a city can be rendered together in one city-local meter coordinate system;
    only the bbox/clip REGION shifts to the requested tile.
    """
    global WEST, EAST, SOUTH, NORTH, LAT0, LON0, MX, MY
    global X_MIN, X_MAX, Y_MIN, Y_MAX, MAP_W, MAP_H, REGION, LANDMARKS, CITY_TITLE, GLB_NAME, HEIGHT_CAP
    cfg = CITY_CONFIGS[city]
    HEIGHT_CAP = float(cfg.get("height_cap", 280.0))
    if "bbox" in cfg:
        south0, west0, north0, east0 = cfg["bbox"]
        lat0 = (south0 + north0) / 2
        lon0 = (west0 + east0) / 2
        dlat = (north0 - south0) / 2
        dlon = (east0 - west0) / 2
        LANDMARKS = {
            "上海中心大厦": "shanghai_tower",
            "上海环球金融中心": "swfc",
            "金茂大厦": "jinmao",
            "东方明珠电视塔": "oriental_pearl",
        } if (tile_x == 0 and tile_z == 0) else {}
    else:
        lat0, lon0 = cfg["center"]
        mx0 = 111320.0 * math.cos(math.radians(lat0))
        dlat = 1105.4 / 110540.0
        dlon = 1142.2 / mx0
        LANDMARKS = {}
    clat = lat0 + tile_z * 2 * dlat
    clon = lon0 + tile_x * 2 * dlon
    SOUTH, NORTH = clat - dlat, clat + dlat
    WEST, EAST = clon - dlon, clon + dlon
    LAT0 = lat0
    LON0 = lon0
    MX = 111320.0 * math.cos(math.radians(LAT0))
    MY = 110540.0
    X_MIN = (WEST - LON0) * MX
    X_MAX = (EAST - LON0) * MX
    Y_MIN = (SOUTH - LAT0) * MY
    Y_MAX = (NORTH - LAT0) * MY
    MAP_W = X_MAX - X_MIN
    MAP_H = Y_MAX - Y_MIN
    REGION = box(X_MIN, Y_MIN, X_MAX, Y_MAX)
    CITY_TITLE = cfg["title"]
    GLB_NAME = cfg["glb_name"]

# ---------------------------------------------------------------------------
# OSM parsing
# ---------------------------------------------------------------------------


def project(lat: float, lon: float) -> tuple[float, float]:
    return (lon - LON0) * MX, (lat - LAT0) * MY


class Osm:
    def __init__(self, path: Path) -> None:
        root = ET.parse(path).getroot()
        self.nodes: dict[str, tuple[float, float]] = {}
        self.ways: dict[str, tuple[dict[str, str], list[str]]] = {}
        self.rels: list[tuple[dict[str, str], list[tuple[str, str, str]]]] = []
        for el in root:
            if el.tag == "node":
                self.nodes[el.attrib["id"]] = project(
                    float(el.attrib["lat"]), float(el.attrib["lon"])
                )
            elif el.tag == "way":
                tags = {t.attrib["k"]: t.attrib["v"] for t in el.findall("tag")}
                nds = [n.attrib["ref"] for n in el.findall("nd")]
                self.ways[el.attrib["id"]] = (tags, nds)
            elif el.tag == "relation":
                tags = {t.attrib["k"]: t.attrib["v"] for t in el.findall("tag")}
                mem = [(m.attrib["type"], m.attrib["ref"], m.attrib["role"]) for m in el.findall("member")]
                self.rels.append((tags, mem))


def assemble_ring_ways(way_ids: list[str], osm: Osm) -> list[list[str]]:
    segs = [list(osm.ways[w][1]) for w in way_ids if w in osm.ways and len(osm.ways[w][1]) >= 2]
    rings: list[list[str]] = []
    while segs:
        chain = segs.pop(0)
        guard = 0
        while chain[0] != chain[-1] and segs and guard < 10000:
            guard += 1
            matched = False
            for i, s in enumerate(segs):
                if s[0] == chain[-1]:
                    chain = chain + s[1:]
                elif s[-1] == chain[-1]:
                    chain = chain + list(reversed(s))[1:]
                elif s[-1] == chain[0]:
                    chain = s + chain[1:]
                elif s[0] == chain[0]:
                    chain = list(reversed(s)) + chain[1:]
                else:
                    continue
                segs.pop(i)
                matched = True
                break
            if not matched:
                break
        if len(chain) >= 4 and chain[0] == chain[-1]:
            rings.append(chain)
    return rings


def relation_polys(
    tags: dict[str, str], members: list[tuple[str, str, str]], osm: Osm
) -> list[Polygon]:
    outer_w = [ref for t, ref, role in members if t == "way" and role != "inner"]
    inner_w = [ref for t, ref, role in members if t == "way" and role == "inner"]
    outer_rings = assemble_ring_ways(outer_w, osm)
    inner_rings = assemble_ring_ways(inner_w, osm)
    outer_pts = [[osm.nodes[n] for n in r if n in osm.nodes] for r in outer_rings]
    inner_pts = [[osm.nodes[n] for n in r if n in osm.nodes] for r in inner_rings]
    out: list[Polygon] = []
    for o in outer_pts:
        if len(o) < 4:
            continue
        poly = Polygon(o)
        if not poly.is_valid:
            poly = make_valid(poly)
        polys = [poly] if poly.geom_type == "Polygon" else [g for g in getattr(poly, "geoms", []) if g.geom_type == "Polygon"]
        for p in polys:
            holes = []
            for h in inner_pts:
                if len(h) >= 4 and p.contains(Point(h[0])):
                    holes.append(h)
            if holes:
                p = Polygon(list(p.exterior.coords), holes)
            if p.area > 1.0:
                out.append(p)
    return out


def clean_polys(geoms, simplify_m: float = 0.8) -> list[Polygon]:
    out: list[Polygon] = []
    for g in geoms:
        if g is None or g.is_empty:
            continue
        if not g.is_valid:
            g = make_valid(g)
        if g.geom_type == "Polygon":
            polys = [g]
        elif g.geom_type in ("MultiPolygon", "GeometryCollection"):
            polys = [p for p in getattr(g, "geoms", []) if p.geom_type == "Polygon"]
        else:
            continue
        for p in polys:
            p = p.intersection(REGION)
            if p.is_empty:
                continue
            if p.geom_type == "Polygon" and p.area > 8.0:
                p = p.simplify(simplify_m, preserve_topology=True)
                if p.geom_type == "Polygon" and p.area > 8.0:
                    out.append(p)
            elif p.geom_type == "MultiPolygon":
                for q in p.geoms:
                    if q.area > 8.0:
                        q = q.simplify(simplify_m, preserve_topology=True)
                        if not q.is_empty and q.geom_type == "Polygon":
                            out.append(q)
    return out


def way_polygon(nds: list[str], osm: Osm) -> Polygon | None:
    if len(nds) < 4 or nds[0] != nds[-1]:
        return None
    pts = [osm.nodes[n] for n in nds if n in osm.nodes]
    if len(pts) < 4 or pts[0] != pts[-1]:
        return None
    p = Polygon(pts)
    if not p.is_valid:
        p = make_valid(p)
    if p.geom_type != "Polygon" or p.area <= 0:
        return None
    return p


# ---------------------------------------------------------------------------
# Geometry buffers / GLB writer
# ---------------------------------------------------------------------------


def norm(v):
    n = np.linalg.norm(v)
    return v / n if n > 1e-9 else np.array([0.0, 1.0, 0.0])


class MeshBuf:
    def __init__(self, with_color: bool = False, with_uv: bool = False) -> None:
        self.with_color = with_color
        self.with_uv = with_uv
        self.pos: list[tuple[float, float, float]] = []
        self.nor: list[tuple[float, float, float]] = []
        self.col: list[tuple[float, float, float]] = []
        self.uv: list[tuple[float, float]] = []
        self.idx: list[int] = []

    def add_vertex(self, p, n, c=None, uv=None):
        i = len(self.pos)
        self.pos.append((float(p[0]), float(p[1]), float(p[2])))
        self.nor.append((float(n[0]), float(n[1]), float(n[2])))
        if self.with_color:
            self.col.append((float(c[0]), float(c[1]), float(c[2])))
        if self.with_uv:
            self.uv.append((float(uv[0]), float(uv[1])))
        return i

    def add_tri(self, p0, p1, p2, normal, colors=None, uvs=None):
        p0 = np.array(p0, dtype=float)
        p1 = np.array(p1, dtype=float)
        p2 = np.array(p2, dtype=float)
        n = np.array(normal, dtype=float)
        cr = np.cross(p1 - p0, p2 - p0)
        if float(np.dot(cr, n)) < 0:
            p1, p2 = p2, p1
            if colors:
                colors = (colors[0], colors[2], colors[1])
            if uvs:
                uvs = (uvs[0], uvs[2], uvs[1])
        c = colors or (None, None, None)
        u = uvs or (None, None, None)
        i0 = self.add_vertex(p0, n, c[0], u[0])
        i1 = self.add_vertex(p1, n, c[1], u[1])
        i2 = self.add_vertex(p2, n, c[2], u[2])
        self.idx += [i0, i1, i2]

    def add_quad(self, p0, p1, p2, p3, normal, colors=None):
        c = colors or (None, None, None, None)
        self.add_tri(p0, p1, p2, normal, (c[0], c[1], c[2]))
        self.add_tri(p0, p2, p3, normal, (c[0], c[2], c[3]))

    def add_quad_outward(self, p0, p1, p2, p3, outward, colors=None):
        """Quad with vertices in order around the face; outward is a hint vector."""
        p0 = np.array(p0, dtype=float)
        p1 = np.array(p1, dtype=float)
        p2 = np.array(p2, dtype=float)
        p3 = np.array(p3, dtype=float)
        n = norm(np.cross(p1 - p0, p3 - p0))
        if float(np.dot(n, outward)) < 0:
            n = -n
        self.add_quad(p0, p1, p2, p3, n, colors)

    def triangle_count(self) -> int:
        return len(self.idx) // 3


class GlbBuilder:
    def __init__(self) -> None:
        self.bin = bytearray()
        self.buffer_views: list[dict] = []
        self.accessors: list[dict] = []
        self.meshes: list[dict] = []
        self.nodes: list[dict] = []
        self.materials: list[dict] = []
        self.mat_index: dict[str, int] = {}
        self.textures: list[dict] = []
        self.images: list[dict] = []
        self.samplers = [{"magFilter": 9729, "minFilter": 9987, "wrapS": 33071, "wrapT": 33071}]

    def add_material(
        self,
        name: str,
        base_color=(1.0, 1.0, 1.0, 1.0),
        metallic=0.0,
        roughness=0.9,
        texture=None,
    ) -> int:
        pbr = {
            "baseColorFactor": [float(x) for x in base_color],
            "metallicFactor": float(metallic),
            "roughnessFactor": float(roughness),
        }
        if texture is not None:
            pbr["baseColorTexture"] = {"index": texture}
        mat = {"name": name, "pbrMetallicRoughness": pbr}
        self.materials.append(mat)
        self.mat_index[name] = len(self.materials) - 1
        return len(self.materials) - 1

    def add_buffer_view(self, data: bytes, target: int | None = None) -> int:
        while len(self.bin) % 4:
            self.bin.append(0)
        off = len(self.bin)
        self.bin += data
        bv = {"buffer": 0, "byteOffset": off, "byteLength": len(data)}
        if target is not None:
            bv["target"] = target
        self.buffer_views.append(bv)
        return len(self.buffer_views) - 1

    def add_accessor(self, arr: np.ndarray, type_: str, comp: int, target: int | None, minmax=False) -> int:
        bv = self.add_buffer_view(arr.tobytes(), target)
        acc = {
            "bufferView": bv,
            "componentType": comp,
            "count": int(arr.shape[0]),
            "type": type_,
        }
        if minmax:
            acc["min"] = [float(x) for x in arr.min(axis=0)]
            acc["max"] = [float(x) for x in arr.max(axis=0)]
        self.accessors.append(acc)
        return len(self.accessors) - 1

    def add_mesh_node(self, name: str, buf: MeshBuf, material_name: str, mesh_name: str | None = None) -> int:
        if not buf.idx:
            return -1
        pos = np.asarray(buf.pos, dtype=np.float32)
        nor = np.asarray(buf.nor, dtype=np.float32)
        if len(buf.pos) <= 65535:
            idx = np.asarray(buf.idx, dtype=np.uint16)
            idx_comp = 5123
        else:
            idx = np.asarray(buf.idx, dtype=np.uint32)
            idx_comp = 5125
        attrs = {
            "POSITION": self.add_accessor(pos, "VEC3", 5126, 34962, minmax=True),
            "NORMAL": self.add_accessor(nor, "VEC3", 5126, 34962),
        }
        if buf.with_color and buf.col:
            col = np.asarray(buf.col, dtype=np.float32)
            attrs["COLOR_0"] = self.add_accessor(col, "VEC3", 5126, 34962)
        if buf.with_uv and buf.uv:
            uv = np.asarray(buf.uv, dtype=np.float32)
            attrs["TEXCOORD_0"] = self.add_accessor(uv, "VEC2", 5126, 34962)
        idx_acc = self.add_accessor(idx.reshape(-1, 1), "SCALAR", idx_comp, 34963)
        prim = {
            "attributes": attrs,
            "indices": idx_acc,
            "material": self.mat_index[material_name],
            "mode": 4,
        }
        self.meshes.append({"name": mesh_name or name, "primitives": [prim]})
        mesh_idx = len(self.meshes) - 1
        self.nodes.append({"name": name, "mesh": mesh_idx})
        return len(self.nodes) - 1

    def write(self, out_path: Path, root_name: str, child_nodes: list[int], extra: dict | None = None) -> None:
        children = [i for i in child_nodes if i >= 0]
        root_idx = len(self.nodes)
        self.nodes.append({"name": root_name, "children": children})
        gltf = {
            "asset": {"version": "2.0", "generator": "GestureMap MapBake"},
            "scene": 0,
            "scenes": [{"name": root_name, "nodes": [root_idx]}],
            "nodes": self.nodes,
            "meshes": self.meshes,
            "materials": self.materials,
            "accessors": self.accessors,
            "bufferViews": self.buffer_views,
            "buffers": [{"byteLength": len(self.bin)}],
        }
        if self.textures:
            gltf["textures"] = self.textures
            gltf["images"] = self.images
            gltf["samplers"] = self.samplers
        if extra:
            gltf.update(extra)
        json_bytes = json.dumps(gltf, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
        while len(json_bytes) % 4:
            json_bytes += b" "
        bin_bytes = bytes(self.bin)
        while len(bin_bytes) % 4:
            bin_bytes += b"\x00"
        total = 12 + 8 + len(json_bytes) + 8 + len(bin_bytes)
        out = bytearray()
        out += struct.pack("<4sII", b"glTF", 2, total)
        out += struct.pack("<I4s", len(json_bytes), b"JSON")
        out += json_bytes
        out += struct.pack("<I4s", len(bin_bytes), b"BIN\x00")
        out += bin_bytes
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_bytes(out)


# ---------------------------------------------------------------------------
# Ground texture
# ---------------------------------------------------------------------------

PARK_TAGS = (
    "leisure=park",
    "leisure=garden",
    "leisure=playground",
    "landuse=grass",
    "landuse=forest",
    "landuse=meadow",
    "landuse=recreation_ground",
    "landuse=village_green",
    "natural=wood",
    "natural=scrub",
)

ROAD_WIDTH_M = {
    "motorway": 18.0,
    "trunk": 16.0,
    "primary": 14.0,
    "secondary": 11.0,
    "tertiary": 9.0,
    "residential": 6.5,
    "unclassified": 6.5,
    "living_street": 6.0,
    "service": 4.5,
    "pedestrian": 6.0,
    "footway": 2.2,
    "cycleway": 2.2,
    "path": 2.0,
    "steps": 2.2,
}


def to_px(x: float, y: float, size: int) -> tuple[float, float]:
    px = (x - X_MIN) / MAP_W * size
    py = (Y_MAX - y) / MAP_H * size
    return px, py


def px_ring(ring_coords, size: int) -> list[tuple[float, float]]:
    return [to_px(x, y, size) for x, y in ring_coords]


def draw_poly_layer(draw: ImageDraw.ImageDraw, polys: list[Polygon], fill, outline=None, width=1, size=TEX_SIZE):
    for p in polys:
        ext = px_ring(list(p.exterior.coords), size)
        draw.polygon(ext, fill=fill)
        for h in p.interiors:
            draw.polygon(px_ring(list(h.coords), size), fill=(236, 240, 245))
    if outline is not None:
        for p in polys:
            ext = px_ring(list(p.exterior.coords), size)
            draw.line(ext + [ext[0]], fill=outline, width=width, joint="curve")


def build_ground_texture(
    buildings: list[dict],
    water: list[Polygon],
    parks: list[Polygon],
    plazas: list[Polygon],
    roads: list[tuple[str, LineString]],
    size: int,
) -> Image.Image:
    img = Image.new("RGB", (size, size), (233, 237, 243))
    draw = ImageDraw.Draw(img)
    px_per_m = size / ((MAP_W + MAP_H) / 2)

    # Warm city-floor tone under built-up blocks (very subtle)
    draw_poly_layer(draw, plazas, (242, 236, 224), outline=(224, 215, 199), width=1, size=size)
    draw_poly_layer(draw, parks, (162, 214, 150), outline=(140, 197, 128), width=2, size=size)
    draw_poly_layer(draw, water, (104, 177, 240), outline=(176, 216, 252), width=3, size=size)

    # Building footprints with soft "shadow" offset to SE
    for b in buildings:
        p: Polygon = b["poly"]
        ext = px_ring(list(p.exterior.coords), size)
        shadow = [(x + 3.2, y + 4.2) for x, y in ext]
        draw.polygon(shadow, fill=(190, 197, 208))
        draw.polygon(ext, fill=(206, 213, 224), outline=(178, 187, 202))
        for h in p.interiors:
            draw.polygon(px_ring(list(h.coords), size), fill=(233, 237, 243))

    # Roads: casing first, then fills
    def road_px(line: LineString) -> list[tuple[float, float]]:
        return [to_px(x, y, size) for x, y in line.coords]

    def width_px(cls: str, mul: float = 1.0) -> int:
        return max(2, int(round(ROAD_WIDTH_M[cls] * px_per_m * mul)))

    for cls, line in roads:
        w = width_px(cls)
        if cls in ("footway", "cycleway", "path", "steps"):
            continue
        draw.line(road_px(line), fill=(196, 204, 216), width=w + 3, joint="curve")

    for cls, line in roads:
        pts = road_px(line)
        if cls in ("footway", "cycleway", "path", "steps"):
            draw.line(pts, fill=(223, 212, 195), width=max(2, int(round(2.0 * px_per_m))), joint="curve")
        elif cls in ("motorway", "trunk", "primary"):
            draw.line(pts, fill=(255, 208, 128), width=width_px(cls), joint="curve")
        elif cls in ("secondary", "tertiary"):
            draw.line(pts, fill=(255, 255, 255), width=width_px(cls), joint="curve")
        else:
            draw.line(pts, fill=(252, 252, 252), width=width_px(cls), joint="curve")
    return img


# ---------------------------------------------------------------------------
# Meshes
# ---------------------------------------------------------------------------


def add_flat_polygon(buf: MeshBuf, poly: Polygon, y: float, normal, color=None, uv_rect=None):
    """Triangulate a polygon (with holes) and add it at height y. uv_rect=(u0,v0,u1,v1) maps xy->uv."""
    ext = list(poly.exterior.coords)[:-1]
    rings = [ext]
    hole_idx = []
    flat: list[float] = []
    for x, yy in ext:
        flat += [x, yy]
    for h in poly.interiors:
        hole_idx.append(len(flat) // 2)
        for x, yy in list(h.coords)[:-1]:
            flat += [x, yy]
    tris = earcut_triangulate(flat, hole_idx, 2)
    for k in range(0, len(tris), 3):
        pts = []
        uvs = []
        for j in range(3):
            idx = tris[k + j]
            x, yy = flat[idx * 2], flat[idx * 2 + 1]
            pts.append((x, y, -yy))
            if uv_rect:
                u0, v0, u1, v1 = uv_rect
                u = (x - X_MIN) / MAP_W
                v = (Y_MAX - yy) / MAP_H
                uvs.append((u, v))
        cols = (color, color, color) if color is not None else None
        buf.add_tri(pts[0], pts[1], pts[2], normal, colors=cols, uvs=uvs if uv_rect else None)


def add_extruded_building(buf: MeshBuf, poly: Polygon, height: float, color: tuple[float, float, float]):
    p = orient(poly, 1.0)
    cb = (color[0] * 0.90, color[1] * 0.90, color[2] * 0.90)
    ct = (min(1.08, color[0] * 1.04), min(1.08, color[1] * 1.04), min(1.08, color[2] * 1.04))
    roof_c = (min(1.10, color[0] * 1.08), min(1.10, color[1] * 1.08), min(1.10, color[2] * 1.08))

    def walls(ring_coords):
        pts = list(ring_coords)
        if len(pts) >= 2 and pts[0] == pts[-1]:
            pts = pts[:-1]
        n = len(pts)
        for i in range(n):
            x1, y1 = pts[i]
            x2, y2 = pts[(i + 1) % n]
            dx, dy = x2 - x1, y2 - y1
            if abs(dx) + abs(dy) < 1e-6:
                continue
            L = math.hypot(dx, dy)
            nx2, ny2 = dy / L, -dx / L
            n3 = (nx2, 0.0, -ny2)
            p0 = (x1, 0.0, -y1)
            p1 = (x2, 0.0, -y2)
            p2 = (x2, height, -y2)
            p3 = (x1, height, -y1)
            buf.add_quad(p0, p1, p2, p3, n3, colors=(cb, cb, ct, ct))

    walls(p.exterior.coords)
    for h in p.interiors:
        walls(h.coords)

    # Roof (flat)
    add_flat_polygon(buf, p, height, (0.0, 1.0, 0.0), color=roof_c)


def add_slab(buf: MeshBuf):
    m = 64.0
    ch = 38.0
    x0, x1 = X_MIN - m, X_MAX + m
    y0, y1 = Y_MIN - m, Y_MAX + m
    z0, z1 = -y1, -y0
    top_y, bot_y = -6.0, -68.0
    # chamfered rectangle ring (CCW in x, y_north)
    ring2d = [
        (x0 + ch, y0), (x1 - ch, y0), (x1, y0 + ch), (x1, y1 - ch),
        (x1 - ch, y1), (x0 + ch, y1), (x0, y1 - ch), (x0, y0 + ch),
    ]
    poly2 = Polygon(ring2d)
    # top
    flat: list[float] = []
    for x, y in ring2d:
        flat += [x, y]
    tris = earcut_triangulate(flat, [], 2)
    for k in range(0, len(tris), 3):
        pts = [(flat[tris[k + j] * 2], top_y, -flat[tris[k + j] * 2 + 1]) for j in range(3)]
        buf.add_tri(pts[0], pts[1], pts[2], (0.0, 1.0, 0.0))
    # walls
    n = len(ring2d)
    for i in range(n):
        xa, ya = ring2d[i]
        xb, yb = ring2d[(i + 1) % n]
        dx, dy = xb - xa, yb - ya
        L = math.hypot(dx, dy)
        outward = (dy / L, 0.0, -(-dx / L))
        p0 = (xa, bot_y, -ya)
        p1 = (xb, bot_y, -yb)
        p2 = (xb, top_y, -yb)
        p3 = (xa, top_y, -ya)
        buf.add_quad_outward(p0, p1, p2, p3, outward)
    # bottom (flat, facing down)
    for k in range(0, len(tris), 3):
        pts = [(flat[tris[k + j] * 2], bot_y, -flat[tris[k + j] * 2 + 1]) for j in range(3)]
        buf.add_tri(pts[0], pts[1], pts[2], (0.0, -1.0, 0.0))


def add_prism(buf: MeshBuf, cx: float, cy: float, h: float, sides: int, segs: int, profile, mod_fn=None):
    """Generic stacked/twisted prism. profile(t) -> (radius_x, radius_y); mod_fn(angle, t) -> radius multiplier."""
    cz = -cy

    def ring_at(t: float):
        y = h * t
        rx, ry = profile(t)
        twist = math.radians(120.0 * t) if mod_fn and mod_fn.__name__ == "shanghai" else 0.0
        pts = []
        for i in range(sides):
            a = 2 * math.pi * i / sides + twist
            mult = mod_fn(a, t) if mod_fn else 1.0
            pts.append((cx + rx * mult * math.cos(a), y, cz + ry * mult * math.sin(a)))
        return pts

    rings = [ring_at(i / segs) for i in range(segs + 1)]
    for s in range(segs):
        r0, r1 = rings[s], rings[s + 1]
        for i in range(sides):
            j = (i + 1) % sides
            p0, p1, p2, p3 = r0[i], r0[j], r1[j], r1[i]
            mid = np.array([(p0[0] + p2[0]) / 2 - cx, 0.0, (p0[2] + p2[2]) / 2 - cz])
            buf.add_quad_outward(p0, p1, p2, p3, mid)
    # top cap
    top = rings[-1]
    c = (cx, h, cz)
    for i in range(sides):
        j = (i + 1) % sides
        buf.add_tri(c, top[i], top[j], (0.0, 1.0, 0.0))


def add_cylinder(buf: MeshBuf, cx: float, cy: float, y0: float, y1: float, r0: float, r1: float, sides: int = 12):
    cz = -cy
    ring0 = [(cx + r0 * math.cos(2 * math.pi * i / sides), y0, cz + r0 * math.sin(2 * math.pi * i / sides)) for i in range(sides)]
    ring1 = [(cx + r1 * math.cos(2 * math.pi * i / sides), y1, cz + r1 * math.sin(2 * math.pi * i / sides)) for i in range(sides)]
    for i in range(sides):
        j = (i + 1) % sides
        mid_a = 2 * math.pi * (i + 0.5) / sides
        outward = (math.cos(mid_a), 0.0, math.sin(mid_a))
        buf.add_quad_outward(ring0[i], ring0[j], ring1[j], ring1[i], outward)
    for i in range(sides):
        j = (i + 1) % sides
        buf.add_tri((cx, y1, cz), ring1[i], ring1[j], (0.0, 1.0, 0.0))


def add_slanted_column(buf: MeshBuf, x0: float, z0: float, x1: float, z1: float, y1: float, r: float, sides: int = 10):
    b = [(x0 + r * math.cos(2 * math.pi * i / sides), 0.0, z0 + r * math.sin(2 * math.pi * i / sides)) for i in range(sides)]
    t = [(x1 + r * math.cos(2 * math.pi * i / sides), y1, z1 + r * math.sin(2 * math.pi * i / sides)) for i in range(sides)]
    for i in range(sides):
        j = (i + 1) % sides
        mid_a = 2 * math.pi * (i + 0.5) / sides
        outward = (math.cos(mid_a), 0.1, math.sin(mid_a))
        buf.add_quad_outward(b[i], b[j], t[j], t[i], outward)


def add_sphere(buf: MeshBuf, cx: float, cy: float, cz: float, r: float, lat_segs: int = 12, lon_segs: int = 20):
    """Smooth-shaded UV sphere."""
    grid = []
    for a in range(lat_segs + 1):
        phi = math.pi * a / lat_segs  # 0 = north pole
        y = cy + r * math.cos(phi)
        rr = r * math.sin(phi)
        row = []
        for b in range(lon_segs + 1):
            theta = 2 * math.pi * b / lon_segs
            x = cx + rr * math.cos(theta)
            z = cz + rr * math.sin(theta)
            n = (math.sin(phi) * math.cos(theta), math.cos(phi), math.sin(phi) * math.sin(theta))
            row.append((x, y, z, n))
        grid.append(row)
    base = len(buf.pos)
    for a in range(lat_segs + 1):
        for b in range(lon_segs + 1):
            x, y, z, n = grid[a][b]
            buf.add_vertex((x, y, z), n)
    def vid(a, b):
        return base + a * (lon_segs + 1) + b
    for a in range(lat_segs):
        for b in range(lon_segs):
            v00, v01 = vid(a, b), vid(a, b + 1)
            v10, v11 = vid(a + 1, b), vid(a + 1, b + 1)
            # triangles (skip degenerate at poles)
            if a != 0:
                buf.idx += [v00, v10, v01]
            if a != lat_segs - 1:
                buf.idx += [v01, v10, v11]


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------


def parse_height(tags: dict[str, str], name: str, area: float, ident: str) -> float | None:
    if name in LANDMARKS:
        return None
    for key, val in NAME_HEIGHT_OVERRIDES.items():
        if key in name:
            return val
    h = tags.get("height")
    if h:
        try:
            return float(h.lower().replace("m", "").replace(",", ".").strip().split()[0])
        except Exception:
            pass
    lv = tags.get("building:levels")
    if lv:
        try:
            return float(lv) * 3.2 + 2.0
        except Exception:
            pass
    btype = tags.get("building", "yes")
    seed = int(hashlib.md5(ident.encode()).hexdigest()[:8], 16) / 0xFFFFFFFF
    base = {
        "apartments": 14.0,
        "residential": 12.0,
        "commercial": 22.0,
        "office": 30.0,
        "retail": 9.0,
        "hotel": 34.0,
        "school": 13.0,
        "hospital": 22.0,
        "dormitory": 16.0,
        "kindergarten": 8.0,
        "yes": 10.0,
    }.get(btype, 10.0)
    hh = base + seed * (14.0 if btype in ("yes", "commercial", "office") else 7.0)
    if area > 2500:
        hh *= 1.35
    return min(hh, 80.0)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--osm", type=Path, default=Path(__file__).parent / "data" / "osm_merged.xml")
    ap.add_argument("--out", type=Path, default=Path(__file__).parents[2] / "app" / "src" / "main" / "assets" / "maps" / "lujiazui.glb")
    ap.add_argument("--meta", type=Path, default=Path(__file__).parent / "out" / "map_meta.json")
    ap.add_argument("--texture-size", type=int, default=TEX_SIZE)
    ap.add_argument("--height-scale", type=float, default=1.0)
    ap.add_argument("--city", default="lujiazui", choices=sorted(CITY_CONFIGS))
    ap.add_argument("--tile-x", type=int, default=0, choices=(-1, 0, 1))
    ap.add_argument("--tile-z", type=int, default=0, choices=(-1, 0, 1))
    ap.add_argument("--ground-out", type=Path, default=None)
    args = ap.parse_args()

    configure_city(args.city, args.tile_x, args.tile_z)
    out_dir = Path(__file__).parent / "out"
    out_dir.mkdir(parents=True, exist_ok=True)
    is_tile = args.tile_x != 0 or args.tile_z != 0
    if is_tile:
        tile_dir = out_dir / "tiles"
        tile_dir.mkdir(parents=True, exist_ok=True)
        stem = f"{args.city}_t{args.tile_x}_{args.tile_z}"
        args.out = tile_dir / f"{stem}.glb"
        args.meta = tile_dir / f"{stem}_meta.json"
        if args.ground_out is None:
            args.ground_out = tile_dir / f"{stem}_ground.jpg"
    elif args.city != "lujiazui":
        args.out = out_dir / f"{args.city}.glb"
        args.meta = out_dir / f"{args.city}_meta.json"
    if args.ground_out is None:
        args.ground_out = out_dir / ("lujiazui_ground.jpg" if args.city == "lujiazui" else f"{args.city}_ground.jpg")

    osm = Osm(args.osm)
    print(f"osm nodes={len(osm.nodes)} ways={len(osm.ways)} rels={len(osm.rels)}")

    # ---- classify relations / member ways -----------------------------------
    building_rel_members: set[str] = set()
    water_rel_members: set[str] = set()
    park_rel_members: set[str] = set()
    for tags, mem in osm.rels:
        refs = {ref for t, ref, _ in mem if t == "way"}
        if "building" in tags:
            building_rel_members |= refs
        if tags.get("natural") == "water" or tags.get("water") == "river" and tags.get("natural") == "water":
            water_rel_members |= refs
        if "leisure" in tags and tags.get("leisure") in ("park", "garden") or "landuse" in tags and tags.get("landuse") in ("grass", "forest", "meadow", "recreation_ground") or tags.get("natural") in ("wood", "scrub"):
            park_rel_members |= refs

    # ---- buildings ----------------------------------------------------------
    buildings: list[dict] = []
    landmark_centers: dict[str, tuple[float, float]] = {}

    def register_building(ident: str, tags: dict[str, str], poly: Polygon):
        name = tags.get("name", "")
        if any(k in name for k in LANDMARKS):
            key = next(v for k, v in LANDMARKS.items() if k in name)
            c = poly.centroid
            landmark_centers[key] = (c.x, c.y)
            return
        polys = clean_polys([poly])
        for q in polys:
            if q.area < 14.0:
                continue
            h = parse_height(tags, name, q.area, ident)
            if h is None or h < 2.0:
                continue
            buildings.append({"id": ident, "name": name, "poly": q, "height": min(h, HEIGHT_CAP), "tags": tags})

    for wid, (tags, nds) in osm.ways.items():
        if "building" not in tags or wid in building_rel_members:
            continue
        p = way_polygon(nds, osm)
        if p is not None:
            register_building("w" + wid, tags, p)

    for ri, (tags, mem) in enumerate(osm.rels):
        if "building" not in tags:
            continue
        for p in relation_polys(tags, mem, osm):
            register_building(f"r{ri}", tags, p)

    # ---- water --------------------------------------------------------------
    water: list[Polygon] = []
    for wid, (tags, nds) in osm.ways.items():
        if wid in water_rel_members:
            continue
        if tags.get("natural") == "water" or tags.get("waterway") == "riverbank" or tags.get("landuse") == "reservoir":
            p = way_polygon(nds, osm)
            if p is not None:
                water += clean_polys([p], 1.2)
    for tags, mem in osm.rels:
        if tags.get("type") == "multipolygon" and (tags.get("natural") == "water" or tags.get("water") == "river"):
            water += clean_polys(relation_polys(tags, mem, osm), 1.5)

    # ---- parks / plazas -----------------------------------------------------
    parks: list[Polygon] = []
    for wid, (tags, nds) in osm.ways.items():
        if wid in park_rel_members:
            continue
        if any(
            tags.get("leisure") in ("park", "garden", "playground")
            or tags.get("landuse") in ("grass", "forest", "meadow", "recreation_ground", "village_green")
            or tags.get("natural") in ("wood", "scrub")
            for _ in (0,)
        ):
            p = way_polygon(nds, osm)
            if p is not None:
                parks += clean_polys([p], 1.0)
    for tags, mem in osm.rels:
        if tags.get("type") == "multipolygon" and (
            tags.get("leisure") in ("park", "garden")
            or tags.get("landuse") in ("grass", "forest", "meadow", "recreation_ground", "village_green")
            or tags.get("natural") in ("wood", "scrub")
        ):
            parks += clean_polys(relation_polys(tags, mem, osm), 1.0)

    plazas: list[Polygon] = []
    for wid, (tags, nds) in osm.ways.items():
        if tags.get("highway") == "pedestrian" and (tags.get("area") == "yes" or tags.get("place") == "square"):
            p = way_polygon(nds, osm)
            if p is not None:
                plazas += clean_polys([p], 1.0)

    # ---- roads --------------------------------------------------------------
    roads: list[tuple[str, LineString]] = []
    for wid, (tags, nds) in osm.ways.items():
        hw = tags.get("highway")
        if hw not in ROAD_WIDTH_M:
            continue
        if tags.get("area") == "yes":
            continue
        pts = [osm.nodes[n] for n in nds if n in osm.nodes]
        if len(pts) < 2:
            continue
        line = LineString(pts).intersection(REGION)
        if line.is_empty:
            continue
        if line.geom_type == "LineString":
            lines = [line]
        elif line.geom_type == "MultiLineString":
            lines = list(line.geoms)
        else:
            continue
        for ln in lines:
            if ln.length > 1.0:
                roads.append((hw, ln))

    print(
        f"features: buildings={len(buildings)} water={len(water)} parks={len(parks)} plazas={len(plazas)} roads={len(roads)}"
    )
    print("landmarks:", landmark_centers)

    # ---- ground texture -----------------------------------------------------
    tex = build_ground_texture(buildings, water, parks, plazas, roads, args.texture_size)
    tex_path = args.ground_out
    tex_path.parent.mkdir(parents=True, exist_ok=True)
    tex.save(tex_path, format="JPEG", quality=86, optimize=True)
    print(f"ground texture {tex.size} -> {tex_path} ({tex_path.stat().st_size / 1024:.0f} KB)")

    # ---- GLB ----------------------------------------------------------------
    g = GlbBuilder()
    ground_bv = g.add_buffer_view(tex_path.read_bytes())
    g.images.append({"bufferView": ground_bv, "mimeType": "image/jpeg", "name": "ground_basemap"})
    g.textures.append({"source": 0, "sampler": 0})

    m_ground = g.add_material("Ground", (1, 1, 1, 1), 0.0, 0.92, texture=0)
    m_water = g.add_material("Water", (0.32, 0.63, 0.93, 1), 0.05, 0.06)
    m_low = g.add_material("BuildingLow", (0.83, 0.74, 0.62, 1), 0.0, 0.90)
    m_mid = g.add_material("BuildingMid", (0.65, 0.73, 0.83, 1), 0.0, 0.80)
    m_high = g.add_material("BuildingHigh", (0.52, 0.66, 0.84, 1), 0.10, 0.50)
    m_glass = g.add_material("BuildingGlass", (0.40, 0.66, 0.92, 1), 0.20, 0.25)
    m_slab = g.add_material("BaseSlab", (0.80, 0.84, 0.90, 1), 0.0, 0.65)
    m_sh = g.add_material("LandmarkShanghaiTower", (0.42, 0.72, 0.98, 1), 0.30, 0.15)
    m_swfc = g.add_material("LandmarkSWFC", (0.40, 0.60, 0.88, 1), 0.32, 0.16)
    m_jm = g.add_material("LandmarkJinMao", (0.88, 0.81, 0.66, 1), 0.45, 0.25)
    m_pearl_rose = g.add_material("LandmarkPearlRose", (0.95, 0.26, 0.54, 1), 0.20, 0.22)
    m_pearl_steel = g.add_material("LandmarkPearlSteel", (0.90, 0.90, 0.92, 1), 0.5, 0.25)

    node_ids: list[int] = []

    # Ground
    ground = MeshBuf(with_uv=True)
    gx0, gx1 = X_MIN, X_MAX
    gy0, gy1 = Y_MIN, Y_MAX
    p0 = (gx0, 0.0, -gy0)
    p1 = (gx1, 0.0, -gy0)
    p2 = (gx1, 0.0, -gy1)
    p3 = (gx0, 0.0, -gy1)
    uv0 = ((gx0 - X_MIN) / MAP_W, (Y_MAX - gy0) / MAP_H)
    uv1 = ((gx1 - X_MIN) / MAP_W, (Y_MAX - gy0) / MAP_H)
    uv2 = ((gx1 - X_MIN) / MAP_W, (Y_MAX - gy1) / MAP_H)
    uv3 = ((gx0 - X_MIN) / MAP_W, (Y_MAX - gy1) / MAP_H)
    ground.add_tri(p0, p1, p2, (0, 1, 0), uvs=(uv0, uv1, uv2))
    ground.add_tri(p0, p2, p3, (0, 1, 0), uvs=(uv0, uv2, uv3))
    node_ids.append(g.add_mesh_node("Ground", ground, "Ground"))

    # Water mesh (glossy overlay)
    wbuf = MeshBuf()
    for wp in water:
        add_flat_polygon(wbuf, wp, 0.6, (0, 1, 0))
    wbuf.idx = [i for i in wbuf.idx]
    node_ids.append(g.add_mesh_node("Water", wbuf, "Water"))

    # Buildings by category
    b_low, b_mid, b_high, b_glass = MeshBuf(True), MeshBuf(True), MeshBuf(True), MeshBuf(True)
    for b in buildings:
        h = b["height"] * args.height_scale
        ident = b["id"]
        hsh = hashlib.md5(ident.encode()).hexdigest()
        r = int(hsh[0:2], 16) / 255.0
        gg = int(hsh[2:4], 16) / 255.0
        # subtle per-building tint near 1.0 (multiplied with material base color)
        scale = 0.90 + 0.14 * r
        col = (
            min(1.12, scale * (0.97 + 0.06 * gg)),
            min(1.12, scale * (0.97 + 0.03 * r)),
            min(1.12, scale * (0.96 + 0.06 * (1 - gg))),
        )
        if h < 24:
            add_extruded_building(b_low, b["poly"], h, col)
        elif h < 70:
            add_extruded_building(b_mid, b["poly"], h, col)
        elif h < 160:
            add_extruded_building(b_high, b["poly"], h, col)
        else:
            add_extruded_building(b_glass, b["poly"], h, col)

    node_ids.append(g.add_mesh_node("BuildingsLow", b_low, "BuildingLow"))
    node_ids.append(g.add_mesh_node("BuildingsMid", b_mid, "BuildingMid"))
    node_ids.append(g.add_mesh_node("BuildingsHigh", b_high, "BuildingHigh"))
    node_ids.append(g.add_mesh_node("BuildingsGlass", b_glass, "BuildingGlass"))

    # ---- landmarks ----------------------------------------------------------
    skip_landmarks = (
        not CITY_CONFIGS[args.city]["landmarks"]
        or args.tile_x != 0 or args.tile_z != 0
    )
    if not skip_landmarks:
        hs = args.height_scale
        meta_landmarks: list[dict] = []

        def lm_center(key: str, fallback: tuple[float, float]) -> tuple[float, float]:
            c = landmark_centers.get(key, fallback)
            meta_landmarks.append({"id": key, "x": c[0], "y": c[1]})
            return c

        # Shanghai Tower
        cx, cy = lm_center("shanghai_tower", project(31.23554, 121.50131))
        sh_buf = MeshBuf()
        add_prism(
            sh_buf, cx, cy, 632.0 * hs, sides=28, segs=14,
            profile=lambda t: (44.0 * (1 - t) + 22.0 * t + 3.0 * math.sin(t * math.pi), 44.0 * (1 - t) + 22.0 * t + 3.0 * math.sin(t * math.pi)),
            mod_fn=lambda a, t: 1.0 + 0.10 * math.cos(3 * a),
        )
        add_cylinder(sh_buf, cx, cy, 632.0 * hs, 650.0 * hs, 8.0, 2.0, 12)
        node_ids.append(g.add_mesh_node("Landmark_ShanghaiTower", sh_buf, "LandmarkShanghaiTower"))

        # SWFC
        cx, cy = lm_center("swfc", project(31.23659, 121.50299))
        sw_buf = MeshBuf()
        add_prism(
            sw_buf, cx, cy, 492.0 * hs, sides=4, segs=12,
            profile=lambda t: (58.0 * (1 - 0.50 * t ** 1.2), 58.0 * (1 - 0.88 * t ** 0.85) + 4.5),
        )
        add_cylinder(sw_buf, cx, cy, 492.0 * hs, 497.0 * hs, 6.0, 1.5, 8)
        node_ids.append(g.add_mesh_node("Landmark_SWFC", sw_buf, "LandmarkSWFC"))

        # Jin Mao (stepped octagonal pagoda)
        cx, cy = lm_center("jinmao", project(31.23726, 121.50139))
        jm_buf = MeshBuf()
        tiers = [
            (30.0, 0.0, 78.0), (27.0, 78.0, 132.0), (24.0, 132.0, 182.0),
            (21.0, 182.0, 228.0), (18.0, 228.0, 270.0), (15.0, 270.0, 308.0),
            (12.0, 308.0, 342.0), (9.0, 342.0, 374.0), (7.0, 374.0, 398.0),
        ]
        for rad, ya, yb in tiers:
            hh = (yb - ya) * hs
            y0 = ya * hs
            cz = -cy
            ring_b = [(cx + rad * math.cos(2 * math.pi * i / 8), y0, cz + rad * math.sin(2 * math.pi * i / 8)) for i in range(8)]
            ring_t = [(cx + rad * 0.94 * math.cos(2 * math.pi * i / 8), y0 + hh, cz + rad * 0.94 * math.sin(2 * math.pi * i / 8)) for i in range(8)]
            for i in range(8):
                j = (i + 1) % 8
                mid_a = 2 * math.pi * (i + 0.5) / 8
                jm_buf.add_quad_outward(ring_b[i], ring_b[j], ring_t[j], ring_t[i], (math.cos(mid_a), 0, math.sin(mid_a)))
                jm_buf.add_tri((cx, y0 + hh, cz), ring_t[i], ring_t[j], (0, 1, 0))
        add_cylinder(jm_buf, cx, cy, 398.0 * hs, 420.5 * hs, 5.0, 0.6, 8)
        node_ids.append(g.add_mesh_node("Landmark_JinMao", jm_buf, "LandmarkJinMao"))

        # Oriental Pearl Tower
        cx, cy = lm_center("oriental_pearl", project(31.24194, 121.49517))
        cz = -cy
        pr_buf = MeshBuf()
        ps_buf = MeshBuf()
        # 3 slanted legs
        for k in range(3):
            a = math.radians(30 + k * 120)
            bx = cx + 27.0 * math.cos(a)
            bz = cz + 27.0 * math.sin(a)
            tx = cx + 10.0 * math.cos(a)
            tz = cz + 10.0 * math.sin(a)
            add_slanted_column(ps_buf, bx, bz, tx, tz, 86.0 * hs, 4.6, 10)
        # central column
        add_cylinder(ps_buf, cx, cy, 0.0, 352.0 * hs, 5.8, 4.4, 14)
        # main spheres
        add_sphere(pr_buf, cx, 93.0 * hs, cz, 25.0 * hs, 12, 22)
        add_sphere(pr_buf, cx, 263.0 * hs, cz, 22.5 * hs, 12, 22)
        add_sphere(pr_buf, cx, 348.0 * hs, cz, 8.5 * hs, 10, 16)
        for yy in (168.0, 196.0, 222.0):
            add_sphere(pr_buf, cx, yy * hs, cz, 4.2 * hs, 8, 14)
        # antenna
        add_cylinder(ps_buf, cx, cy, 348.0 * hs, 430.0 * hs, 2.8, 1.4, 10)
        add_cylinder(ps_buf, cx, cy, 430.0 * hs, 468.0 * hs, 1.2, 0.4, 8)
        node_ids.append(g.add_mesh_node("Landmark_OrientalPearl_Rose", pr_buf, "LandmarkPearlRose"))
        node_ids.append(g.add_mesh_node("Landmark_OrientalPearl_Steel", ps_buf, "LandmarkPearlSteel"))
    else:
        meta_landmarks = []

    # Slab
    slab = MeshBuf()
    add_slab(slab)
    node_ids.append(g.add_mesh_node("BaseSlab", slab, "BaseSlab"))

    g.write(args.out, GLB_NAME, node_ids)
    size_kb = args.out.stat().st_size / 1024
    tris = sum(len(m["primitives"]) for m in g.meshes)
    total_verts = sum(len(a.get("min", [])) for a in [])
    print(f"GLB written: {args.out} ({size_kb:.0f} KB), meshes={len(g.meshes)}")

    # ---- meta ---------------------------------------------------------------
    meta = {
        "name": CITY_TITLE,
        "attribution": "Map data (c) OpenStreetMap contributors (ODbL 1.0)",
        "bounds": {
            "west": WEST, "east": EAST, "south": SOUTH, "north": NORTH,
            "xMin": X_MIN, "xMax": X_MAX, "yMin": Y_MIN, "yMax": Y_MAX,
            "width": MAP_W, "height": MAP_H,
        },
        "landmarks": meta_landmarks,
        "buildings": len(buildings),
        "triangles": {
            "ground": ground.triangle_count(),
            "water": wbuf.triangle_count(),
            "buildingsLow": b_low.triangle_count(),
            "buildingsMid": b_mid.triangle_count(),
            "buildingsHigh": b_high.triangle_count(),
            "buildingsGlass": b_glass.triangle_count(),
            "slab": slab.triangle_count(),
        },
    }
    if not skip_landmarks:
        meta["triangles"].update({
            "shanghaiTower": sh_buf.triangle_count(),
            "swfc": sw_buf.triangle_count(),
            "jinMao": jm_buf.triangle_count(),
            "pearl": pr_buf.triangle_count() + ps_buf.triangle_count(),
        })
    meta["triangles"]["total"] = sum(meta["triangles"].values())
    args.meta.parent.mkdir(parents=True, exist_ok=True)
    args.meta.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    print("triangles:", meta["triangles"])
    print(f"GLB size: {args.out.stat().st_size / 1024:.0f} KB")


if __name__ == "__main__":
    main()
