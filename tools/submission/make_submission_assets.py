# -*- coding: utf-8 -*-
"""Generate Vibe Lab / PICO Space Program platform assets from the promo video.

Outputs (submit/platform):
  icon_1024.png                              exact copy of APK launcher icon
  icon_1024.jpg                              JPG fallback (same pixels, alpha dropped)
  poster_16x9_2560x1440.jpg                  promo poster
  poster_1x1_1024x1024.jpg                   square poster
  detail_01..06_*.jpg                        16:9 detail images (2560x1440)
  video_cover_2560x1440.jpg                  promo video cover

Usage:
  python tools/submission/make_submission_assets.py \
      --video "C:/Users/.../空间共享地图.mp4" \
      --icon app/src/main/res/mipmap-xxxhdpi/ic_spatial_launcher.png \
      --out submit/platform
"""
import argparse
import shutil
import subprocess
import tempfile
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

# (timestamp seconds in the promo video, output base name, caption)
DETAIL_SHOTS = [
    (20.0, "detail_01_main_window", "主界面：双手合十召唤，多窗口集中控制城市/地区/比例尺/渲染风格"),
    (46.0, "detail_02_palm_joystick", "掌心摇杆：推动左手心移动地图内容"),
    (84.0, "detail_03_scale_slider", "四指滑条：左手拇指滑动更改地图比例尺"),
    (150.0, "detail_04_night_style", "渲染风格：夜景城市与主界面（广州·珠江新城）"),
    (104.0, "detail_05_multiplayer_sync", "局域网联机：联机共享后所有地图效果全部同步"),
    (128.0, "detail_06_circle_poi", "圆形基座与地标 POI 卡片（深圳·福田）"),
]
HERO_TS = 128.0
COVER_TS = 150.0

BG_TOP = (6, 17, 32)
BG_BOTTOM = (13, 36, 62)
CYAN = (103, 232, 249)
TEXT_MAIN = (244, 250, 255)
TEXT_SUB = (190, 216, 234)


def find_font(*names):
    for name in names:
        for base in (Path(r"C:\Windows\Fonts"), Path("/usr/share/fonts"), Path("/Library/Fonts")):
            p = base / name
            if p.exists():
                return str(p)
    raise FileNotFoundError(f"font not found: {names}")


def font(path, size):
    return ImageFont.truetype(path, size)


def gradient_bg(w, h):
    strip = Image.new("RGB", (1, h))
    for y in range(h):
        t = y / max(1, h - 1)
        strip.putpixel((0, y), tuple(int(BG_TOP[i] + (BG_BOTTOM[i] - BG_TOP[i]) * t) for i in range(3)))
    return strip.resize((w, h)).convert("RGBA")


def add_glow(img, center, radius, color, blur=180):
    glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(glow)
    d.ellipse((center[0] - radius, center[1] - radius, center[0] + radius, center[1] + radius), fill=color)
    glow = glow.filter(ImageFilter.GaussianBlur(blur))
    return Image.alpha_composite(img, glow)


def rounded_image(img, size, radius):
    im = img.convert("RGB").resize(size, Image.LANCZOS)
    mask = Image.new("L", size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size[0] - 1, size[1] - 1), radius=radius, fill=255)
    return im, mask


def paste_hero(canvas, frame, xy, size, radius=30, border=4):
    x, y = xy
    w, h = size
    shadow = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle((x - 10, y + 14, x + w + 10, y + h + 26), radius=radius + 8, fill=(0, 0, 0, 150))
    shadow = shadow.filter(ImageFilter.GaussianBlur(30))
    canvas.alpha_composite(shadow)
    im, mask = rounded_image(frame, size, radius)
    canvas.paste(im, (x, y), mask)
    ImageDraw.Draw(canvas).rounded_rectangle((x, y, x + w - 1, y + h - 1), radius=radius, outline=CYAN, width=border)
    return canvas


def draw_pill(draw, x, y, text, fnt, pad_x=22, pad_y=11, fill=(18, 56, 82), outline=(52, 126, 158), color=(196, 238, 252)):
    tb = draw.textbbox((0, 0), text, font=fnt)
    tw, th = tb[2] - tb[0], tb[3] - tb[1]
    w, h = tw + pad_x * 2, th + pad_y * 2
    draw.rounded_rectangle((x, y, x + w, y + h), radius=h // 2, fill=fill, outline=outline, width=2)
    draw.text((x + pad_x, y + pad_y - tb[1]), text, font=fnt, fill=color)
    return x + w


def save_jpg_capped(img, path, max_bytes=5 * 1024 * 1024):
    for quality in (93, 90, 87, 84, 80, 76):
        img.save(path, "JPEG", quality=quality, optimize=True, subsampling=0)
        if path.stat().st_size <= max_bytes:
            return
    raise RuntimeError(f"{path} exceeds {max_bytes} bytes")


def extract_frame(ffmpeg, video, ts, out_png):
    subprocess.run(
        [ffmpeg, "-y", "-hide_banner", "-loglevel", "error", "-ss", str(ts), "-i", str(video), "-frames:v", "1", str(out_png)],
        check=True,
    )
    return Image.open(out_png).convert("RGB")


def make_icon(icon_src, out_dir):
    target = out_dir / "icon_1024.png"
    shutil.copyfile(icon_src, target)  # byte-identical to the in-APK launcher icon
    im = Image.open(icon_src)
    assert im.size == (1024, 1024), im.size
    rgb = Image.new("RGB", im.size, (11, 22, 48))
    rgb.paste(im.convert("RGB"), mask=im.getchannel("A"))
    save_jpg_capped(rgb, out_dir / "icon_1024.jpg", max_bytes=4 * 1024 * 1024)
    return target


def make_poster_16x9(font_bold, font_reg, hero, out_path):
    W, H = 2560, 1440
    canvas = gradient_bg(W, H)
    canvas = add_glow(canvas, (1840, 200), 720, (20, 150, 190, 70), 230)
    canvas = add_glow(canvas, (240, 1320), 660, (34, 90, 210, 60), 240)
    draw = ImageDraw.Draw(canvas)

    f_kicker = font(font_reg, 30)
    f_title = font(font_bold, 150)
    f_en = font(font_reg, 62)
    f_tag = font(font_reg, 46)
    f_bullet = font(font_reg, 31)
    f_badge = font(font_reg, 25)

    # right hero
    paste_hero(canvas, hero, (1000, 315), (1440, 810), radius=32, border=5)
    # hero caption pill
    draw_pill(draw, 1042, 357, "PICO Space Pro 实机演示 · 全空间手势交互", f_badge, pad_x=22, pad_y=12)

    # left column
    draw.text((120, 118), "PICO SPACE PROGRAM 2026  ·  SPATIAL 空间应用创作", font=f_kicker, fill=CYAN)
    icon = Image.open(Path(__file__).resolve().parents[2] / "app/src/main/res/mipmap-xxxhdpi/ic_spatial_launcher.png").convert("RGBA").resize((144, 144), Image.LANCZOS)
    canvas.alpha_composite(icon, (120, 198))
    draw = ImageDraw.Draw(canvas)
    draw.text((292, 200), "掌驭城境", font=f_title, fill=TEXT_MAIN)
    draw.text((120, 410), "GestureMap", font=f_en, fill=CYAN)
    draw.line((120, 510, 820, 510), fill=(48, 106, 138), width=2)
    draw.text((120, 556), "在现实空间里，用双手掌控一座城", font=f_tag, fill=TEXT_MAIN)

    bullets = [
        "5 城真实 OSM 3D 地图 + 无限程序化城市",
        "掌心摇杆 / 四指环 / 滑条，手势即操控",
        "局域网多人联机，主机操作 1:1 同步",
    ]
    y = 688
    for b in bullets:
        draw.ellipse((122, y + 14, 138, y + 30), fill=CYAN)
        draw.text((160, y), b, font=f_bullet, fill=TEXT_SUB)
        y += 66

    bx = 120
    for label in ("PICO Spatial SDK 6.3.4", "PICO OS 6 · Full Space", "Kotlin + SpatialUI"):
        bx = draw_pill(draw, bx, 1264, label, f_badge) + 16

    save_jpg_capped(canvas.convert("RGB"), out_path)
    return out_path


def make_poster_1x1(font_bold, font_reg, hero, out_path):
    S = 1024
    canvas = gradient_bg(S, S)
    canvas = add_glow(canvas, (820, 160), 360, (20, 150, 190, 70), 130)
    draw = ImageDraw.Draw(canvas)
    icon = Image.open(Path(__file__).resolve().parents[2] / "app/src/main/res/mipmap-xxxhdpi/ic_spatial_launcher.png").convert("RGBA").resize((124, 124), Image.LANCZOS)
    canvas.alpha_composite(icon, (64, 58))
    draw = ImageDraw.Draw(canvas)
    draw.text((212, 44), "掌驭城境", font=font(font_bold, 112), fill=TEXT_MAIN)
    draw.text((216, 188), "GestureMap · 空间手势地图", font=font(font_reg, 34), fill=CYAN)
    paste_hero(canvas, hero, (64, 292), (896, 504), radius=26, border=4)
    draw = ImageDraw.Draw(canvas)
    draw.text((64, 836), "在现实空间里，用双手掌控一座城", font=font(font_reg, 44), fill=TEXT_MAIN)
    draw.text((64, 912), "5 城真实 OSM 地图 · 无限程序化城市 · 多人联机同步", font=font(font_reg, 27), fill=TEXT_SUB)
    draw_pill(draw, 64, 964, "PICO Spatial SDK 6.3.4 · Full Space", font(font_reg, 23))
    save_jpg_capped(canvas.convert("RGB"), out_path)
    return out_path


def make_video_cover(font_bold, font_reg, frame, out_path):
    W, H = 2560, 1440
    canvas = frame.resize((W, H), Image.LANCZOS).convert("RGBA")
    # darken bottom for title legibility
    grad = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    gd = ImageDraw.Draw(grad)
    for y in range(760, H):
        a = int(200 * ((y - 760) / (H - 760)) ** 1.5)
        gd.line((0, y, W, y), fill=(4, 13, 24, a))
    canvas = Image.alpha_composite(canvas, grad)
    draw = ImageDraw.Draw(canvas)
    draw.text((110, 1040), "掌驭城境", font=font(font_bold, 150), fill=TEXT_MAIN)
    draw.text((116, 1236), "空间手势地图 · 宣传演示", font=font(font_reg, 50), fill=CYAN)
    draw.text((116, 1322), "PICO Space Pro 实机 · PICO Spatial SDK 6.3.4", font=font(font_reg, 30), fill=TEXT_SUB)
    save_jpg_capped(canvas.convert("RGB"), out_path)
    return out_path


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--video", required=True)
    ap.add_argument("--icon", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--ffmpeg", default=shutil.which("ffmpeg") or r"C:\Soft\ffmpeg\bin\ffmpeg.exe")
    args = ap.parse_args()

    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    font_bold = find_font("msyhbd.ttc", "simhei.ttf", "NotoSansCJK-Bold.ttc")
    font_reg = find_font("msyh.ttc", "simhei.ttf", "NotoSansCJK-Regular.ttc")

    make_icon(Path(args.icon), out)
    print("icon ok", (out / "icon_1024.png").stat().st_size, (out / "icon_1024.jpg").stat().st_size)

    with tempfile.TemporaryDirectory() as td:
        td = Path(td)
        frames = {}
        for ts, name, _ in DETAIL_SHOTS:
            frames[name] = extract_frame(args.ffmpeg, args.video, ts, td / f"{name}.png")
        hero = frames["detail_06_circle_poi"]
        cover_frame = extract_frame(args.ffmpeg, args.video, COVER_TS, td / "cover.png")

        for _, name, caption in DETAIL_SHOTS:
            im = frames[name].resize((2560, 1440), Image.LANCZOS)
            im = im.filter(ImageFilter.UnsharpMask(radius=1.6, percent=55, threshold=2))
            save_jpg_capped(im, out / f"{name}.jpg")
            print(name, (out / f"{name}.jpg").stat().st_size)

        make_poster_16x9(font_bold, font_reg, hero, out / "poster_16x9_2560x1440.jpg")
        make_poster_1x1(font_bold, font_reg, hero, out / "poster_1x1_1024x1024.jpg")
        make_video_cover(font_bold, font_reg, cover_frame, out / "video_cover_2560x1440.jpg")
        print("posters/cover ok")


if __name__ == "__main__":
    main()
