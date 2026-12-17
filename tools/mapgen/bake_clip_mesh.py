"""Bake the existing lujiazui.glb into data for runtime RawMesh viewport clipping.

Outputs (under app/src/main/assets/maps/):
  lujiazui_mesh.bin   - little-endian binary:
                        magic 'GMC1' | u32 vertexCount | u32 indexCount | u32 triangleCount
                        positions f32[3V] | normals f32[3V] | uvs f32[2V] | indices u32[I]
  lujiazui_atlas.jpg  - 1280 x 1408 atlas: top 1280x1280 = ground texture from the GLB,
                        bottom 128x1280 strip = flat color swatches for non-ground materials.

Run: python tools/mapgen/bake_clip_mesh.py
"""
import argparse
import io
import json
import os
import struct
import sys

import numpy as np
from PIL import Image

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
GLB = os.path.join(ROOT, "app", "src", "main", "assets", "maps", "lujiazui.glb")
OUT_BIN = os.path.join(ROOT, "app", "src", "main", "assets", "maps", "lujiazui_mesh.bin")
# TextureResource.load 对 JPEG 表现异常（疑似解码失败→未初始化显存乱色），图集使用 PNG。
OUT_ATLAS = os.path.join(ROOT, "app", "src", "main", "assets", "maps", "lujiazui_atlas.png")

TEX = 1280
STRIP = 128  # atlas bottom palette strip height
SWATCHES = 16
SW = TEX // SWATCHES  # 80 px per swatch

COMP = {5120: ("b", 1), 5121: ("B", 1), 5122: ("h", 2), 5123: ("H", 2), 5125: ("I", 4), 5126: ("f", 4)}
NCOMP = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4}


def load_glb(path):
    data = open(path, "rb").read()
    magic, ver, length = struct.unpack_from("<4sII", data, 0)
    assert magic == b"glTF" and ver == 2
    off = 12
    jjson = None
    binchunk = None
    while off < length:
        clen, ctype = struct.unpack_from("<II", data, off)
        chunk = data[off + 8: off + 8 + clen]
        if ctype == 0x4E4F534A:
            jjson = json.loads(chunk.decode("utf-8"))
        elif ctype == 0x004E4942:
            binchunk = chunk
        off += 8 + clen + ((4 - clen % 4) % 4 if False else 0)
        # chunks are already 4-byte aligned per spec (length includes padding)
    return jjson, binchunk


def accessor_array(j, binchunk, idx):
    acc = j["accessors"][idx]
    bv = j["bufferViews"][acc["bufferView"]]
    fmt, size = COMP[acc["componentType"]]
    n = NCOMP[acc["type"]]
    start = bv.get("byteOffset", 0) + acc.get("byteOffset", 0)
    stride = bv.get("byteStride", size * n)
    count = acc["count"]
    out = np.empty((count, n), dtype=np.float64 if fmt == "f" else np.int64)
    raw = binchunk
    if stride == size * n:
        arr = np.frombuffer(raw, dtype=np.dtype("<" + fmt), count=count * n, offset=start)
        out = arr.reshape(count, n).astype(np.float64 if fmt == "f" else np.int64)
    else:
        for i in range(count):
            vals = struct.unpack_from("<" + fmt * n, raw, start + i * stride)
            out[i] = vals
    return out


def lin_to_srgb(c):
    c = max(0.0, min(1.0, c))
    return 255 if c >= 1.0 else int(round((1.055 * (c ** (1 / 2.4)) - 0.055) * 255)) if c > 0.0031308 else int(round(c * 12.92 * 255))


def main():
    global TEX, SW
    ap = argparse.ArgumentParser()
    ap.add_argument("--glb", default=GLB)
    ap.add_argument("--out-bin", default=OUT_BIN)
    ap.add_argument("--out-atlas", default=OUT_ATLAS)
    args = ap.parse_args()
    out_bin = args.out_bin
    out_atlas = args.out_atlas

    j, binchunk = load_glb(args.glb)
    acc = j["accessors"]
    mats = j["materials"]

    # ---- palette from materials (skip Ground=0 and BaseSlab=6) ----
    swatch_of_material = {}
    swatch_colors = []
    for mi, m in enumerate(mats):
        if mi in (0, 6) or m["name"] == "BaseSlab":
            continue
        bc = m.get("pbrMetallicRoughness", {}).get("baseColorFactor", [1, 1, 1, 1])
        swatch_of_material[mi] = len(swatch_colors)
        swatch_colors.append((lin_to_srgb(bc[0]), lin_to_srgb(bc[1]), lin_to_srgb(bc[2])))
    print("palette swatches:", swatch_colors)

    # ---- ground texture ----
    img_info = j["images"][0]
    bv = j["bufferViews"][img_info["bufferView"]]
    raw_img = binchunk[bv.get("byteOffset", 0): bv.get("byteOffset", 0) + bv["byteLength"]]
    ground = Image.open(io.BytesIO(raw_img)).convert("RGB")
    assert ground.size[0] == ground.size[1], ground.size
    TEX = ground.size[0]
    SW = TEX // SWATCHES

    atlas = Image.new("RGB", (TEX, TEX + STRIP), (255, 255, 255))
    atlas.paste(ground, (0, 0))
    px = atlas.load()
    for si, (r, g, b) in enumerate(swatch_colors):
        x0 = (si % SWATCHES) * SW
        for y in range(TEX, TEX + STRIP):
            for x in range(x0, x0 + SW):
                px[x, y] = (r, g, b)
    atlas.save(out_atlas, optimize=True)
    print("atlas saved:", out_atlas, atlas.size, os.path.getsize(out_atlas), "bytes")

    V_SCALE = TEX / (TEX + STRIP)

    pos_list = []
    nrm_list = []
    uv_list = []
    idx_list = []
    v_base = 0
    for m in j["meshes"]:
        if m["name"] == "BaseSlab":
            continue
        for pr in m["primitives"]:
            a = pr["attributes"]
            P = accessor_array(j, binchunk, a["POSITION"]).astype(np.float32)
            N = accessor_array(j, binchunk, a["NORMAL"]).astype(np.float32)
            nv = P.shape[0]
            if "TEXCOORD_0" in a:
                UV = accessor_array(j, binchunk, a["TEXCOORD_0"]).astype(np.float32)
                # glTF: v=0 为图片顶部；运行时采样 v=0 为图片底部 → 输出 v' = 1 - v_gltf * V_SCALE
                UV[:, 1] = 1.0 - UV[:, 1] * V_SCALE
            else:
                mi = pr.get("material", 0)
                si = swatch_of_material.get(mi, 0)
                cu = ((si % SWATCHES) * SW + SW * 0.5) / TEX
                cv = 1.0 - (TEX + STRIP * 0.5) / (TEX + STRIP)
                UV = np.tile(np.array([[cu, cv]], dtype=np.float32), (nv, 1))
            if "indices" in pr:
                I = accessor_array(j, binchunk, pr["indices"]).reshape(-1).astype(np.int64)
            else:
                I = np.arange(nv, dtype=np.int64)
            pos_list.append(P)
            nrm_list.append(N)
            uv_list.append(UV)
            idx_list.append((I + v_base).astype(np.uint32))
            v_base += nv

    P = np.concatenate(pos_list, axis=0)
    N = np.concatenate(nrm_list, axis=0)
    UV = np.concatenate(uv_list, axis=0)
    I = np.concatenate(idx_list, axis=0)
    V = P.shape[0]
    T = I.shape[0] // 3
    print("baked vertices:", V, "indices:", I.shape[0], "triangles:", T, "uvdtype", UV.dtype, "P", P.dtype, "I", I.dtype)
    # runtime ClippedMapMesh uses UNSIGNED_INT indices, no 65535 vertex limit
    assert int(I.max()) < V

    with open(out_bin, "wb") as f:
        f.write(b"GMC1")
        f.write(struct.pack("<III", V, I.shape[0], T))
        f.write(P.astype("<f4").tobytes())
        f.write(N.astype("<f4").tobytes())
        f.write(UV.astype("<f4").tobytes())
        f.write(I.astype("<u4").tobytes())
    print("bin saved:", out_bin, os.path.getsize(out_bin), "bytes")


if __name__ == "__main__":
    main()
