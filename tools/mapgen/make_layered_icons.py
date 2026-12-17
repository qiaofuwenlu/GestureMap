"""Generate PICO OS spatial layered icon resources from the 2D launcher icon.

PICO OS 6 spatial desktop reads icon.3d.list / icon.sdf.list (layered icon + SDF)
from AndroidManifest.xml; the template ships default placeholder drawables, so
replacing only mipmap/ic_spatial_launcher does not change the desktop icon.

Outputs (app/src/main/res/drawable/):
  icon_3d_layer_0.png  background layer (opaque inside the inscribed circle)
  icon_3d_layer_1.png  foreground layer (bright city/hand glow content)
  icon_3d_sdf_0.png    signed distance field of layer 0 (gray, 128 = boundary)
  icon_3d_sdf_1.png    signed distance field of layer 1

Run: python tools/mapgen/make_layered_icons.py
"""
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter
from scipy import ndimage

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "app"/"src"/"main"/"res"/"mipmap-xxxhdpi"/"ic_spatial_launcher.png"
OUT_DIR = ROOT / "app" / "src" / "main" / "res" / "drawable"
SIZE = 1024


def circle_mask(radius: float) -> np.ndarray:
    yy, xx = np.mgrid[0:SIZE, 0:SIZE]
    r = np.hypot(xx - (SIZE - 1) / 2.0, yy - (SIZE - 1) / 2.0)
    # soft 2 px edge
    return np.clip((radius - r) / 2.0 + 0.5, 0.0, 1.0)


def to_rgba(rgb: np.ndarray, alpha: np.ndarray) -> np.ndarray:
    out = np.zeros((SIZE, SIZE, 4), dtype=np.uint8)
    out[..., :3] = rgb.astype(np.uint8)
    out[..., 3] = np.clip(alpha * 255.0, 0, 255).astype(np.uint8)
    return out


def encode_sdf(mask: np.ndarray) -> np.ndarray:
    """Inside = 255, boundary = 128, outside = 0, gradient over ~32 px."""
    inside = ndimage.distance_transform_edt(mask)
    outside = ndimage.distance_transform_edt(~mask)
    signed = inside - outside
    gray = np.clip(128.0 + signed * 4.0, 0.0, 255.0).astype(np.uint8)
    return np.dstack([gray, gray, gray, gray])


def main() -> None:
    src = np.array(Image.open(SRC).convert("RGBA"))
    assert src.shape == (SIZE, SIZE, 4), src.shape
    rgb = src[..., :3].astype(np.float32)
    alpha = src[..., 3].astype(np.float32) / 255.0

    # Background color sampled from the icon's own dark navy corners.
    bg = np.array([17, 30, 55], dtype=np.float32)

    # --- layer 0: background, fully opaque inside the inscribed circle ---
    # 半径略大于内切圆（512）以保证内切圆内 alpha 全为 255，仅四角透明。
    disc = circle_mask(SIZE / 2.0 + 2.0)
    # Any pixel not covered by the original rounded icon falls back to navy.
    a = np.maximum(alpha, 0.0)[..., None]
    base_rgb = rgb * a + bg * (1.0 - a)
    layer0 = to_rgba(np.clip(base_rgb, 0, 255), disc)

    # --- layer 1: foreground (bright skyline / grid / hand glow) ---
    lum = 0.2126 * rgb[..., 0] + 0.7152 * rgb[..., 1] + 0.0722 * rgb[..., 2]
    fg_mask = (lum > 108.0) & (disc > 0.5)
    # clean isolated speckles, keep main glowing content edges crisp
    fg_mask = ndimage.binary_opening(fg_mask, structure=np.ones((3, 3)))
    fg_mask = ndimage.binary_closing(fg_mask, structure=np.ones((5, 5)))
    # slight dilation so the foreground layer does not look eroded on hover
    fg_alpha = ndimage.gaussian_filter(fg_mask.astype(np.float32), sigma=0.6)
    fg_alpha = np.clip((fg_alpha - 0.35) / 0.3, 0.0, 1.0)
    layer1_rgb = np.where(fg_mask[..., None], rgb, rgb)
    layer1 = to_rgba(np.clip(layer1_rgb, 0, 255), fg_alpha * disc)

    # --- SDF for both layers ---
    sdf0 = encode_sdf(layer0[..., 3] > 127)
    sdf1 = encode_sdf(layer1[..., 3] > 127)

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    Image.fromarray(layer0, "RGBA").save(OUT_DIR / "icon_3d_layer_0.png", optimize=True)
    Image.fromarray(layer1, "RGBA").save(OUT_DIR / "icon_3d_layer_1.png", optimize=True)
    Image.fromarray(sdf0, "RGBA").save(OUT_DIR / "icon_3d_sdf_0.png", optimize=True)
    Image.fromarray(sdf1, "RGBA").save(OUT_DIR / "icon_3d_sdf_1.png", optimize=True)
    print(
        "layered icons written: layer0 opaque=%.3f layer1 opaque=%.3f sdf1=%.3f"
        % (
            float((layer0[..., 3] > 127).mean()),
            float((layer1[..., 3] > 127).mean()),
            float((sdf1[..., 0] > 127).mean()),
        )
    )


if __name__ == "__main__":
    main()
