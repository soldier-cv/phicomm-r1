# -*- coding: utf-8 -*-
"""生成 R1 配网助手的黑金印章图标。
用 PIL 画各密度 launcher PNG + adaptive icon 前景/背景，无需外部字体依赖。
"""
import os
from PIL import Image, ImageDraw, ImageFont

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "res")
OUT = os.path.abspath(OUT)

BG = "#0c0e12"          # 黑金底色
GOLD = "#f5c872"        # 主金
GOLD_DEEP = "#e5b359"   # 深金
GOLD_LIGHT = "#fdd68c"  # 浅金
INK = "#231602"         # 印章刻字深色

# 找一个可用的中/英文字体
FONT_CANDIDATES = [
    "C:/Windows/Fonts/segoeuib.ttf",
    "C:/Windows/Fonts/arialbd.ttf",
    "C:/Windows/Fonts/georgiab.ttf",
    "C:/Windows/Fonts/simsun.ttc",
]

def load_font(size):
    for p in FONT_CANDIDATES:
        if os.path.exists(p):
            try:
                return ImageFont.truetype(p, size)
            except Exception:
                pass
    return ImageFont.load_default()


def rounded_square(draw, box, radius, fill, outline=None, width=0):
    draw.rounded_rectangle(box, radius=radius, fill=fill, outline=outline, width=width)


def draw_stamp(size, path, adaptive=False):
    """画一个黑金印章。size 为画布尺寸（正方形）。"""
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    # adaptive 前景只画图案、背景透明； launcher 画满底色圆角方
    pad = int(size * (0.0 if adaptive else 0.0))
    s = size - 2 * pad

    if not adaptive:
        # 黑金底 + 圆角方
        rounded_square(d, (pad, pad, pad + s, pad + s), int(s * 0.22), BG)

    cx = cy = size / 2
    # 印章外环（双环）
    outer_r = s * 0.40
    inner_r = s * 0.34
    ring_w = max(2, int(s * 0.022))
    d.ellipse((cx - outer_r, cy - outer_r, cx + outer_r, cy + outer_r),
              outline=GOLD, width=ring_w)
    d.ellipse((cx - inner_r, cy - inner_r, cx + inner_r, cy + inner_r),
              outline=GOLD_DEEP, width=max(1, int(s * 0.012)))

    # 四角刻痕（印章感）
    tick = int(s * 0.055)
    for ang in range(0, 360, 90):
        import math
        a = math.radians(ang)
        x1 = cx + math.cos(a) * (inner_r - tick * 0.2)
        y1 = cy + math.sin(a) * (inner_r - tick * 0.2)
        x2 = cx + math.cos(a) * (outer_r + tick * 0.5)
        y2 = cy + math.sin(a) * (outer_r + tick * 0.5)
        d.line((x1, y1, x2, y2), fill=GOLD, width=max(1, int(s * 0.014)))

    # 中心 R1 印章字（金色描边 + 深金填充，像压印）
    f = load_font(int(s * 0.40))
    text = "R1"
    bbox = d.textbbox((0, 0), text, font=f)
    tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
    tx = cx - tw / 2 - bbox[0]
    ty = cy - th / 2 - bbox[1] - s * 0.02
    d.text((tx + 2, ty + 2), text, font=f, fill=GOLD_DEEP)
    d.text((tx, ty), text, font=f, fill=GOLD_LIGHT)

    # 底部小星芒（配网/信号感）
    star_y = cy + s * 0.235
    for i in range(3):
        sx = cx + (i - 1) * s * 0.055
        r = s * 0.012 if i != 1 else s * 0.017
        d.ellipse((sx - r, star_y - r, sx + r, star_y + r), fill=GOLD)

    img.save(path)
    print("wrote", os.path.relpath(path, OUT), size)


def main():
    # launcher 各密度（mdpi 48 起）
    densities = {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }
    for folder, sz in densities.items():
        dr = os.path.join(OUT, folder)
        os.makedirs(dr, exist_ok=True)
        draw_stamp(sz, os.path.join(dr, "ic_launcher.png"))
        draw_stamp(sz, os.path.join(dr, "ic_launcher_round.png"))

    # adaptive icon 前景 108dp -> 432px (xxxhdpi)
    dr = os.path.join(OUT, "drawable")
    os.makedirs(dr, exist_ok=True)
    draw_stamp(432, os.path.join(dr, "ic_launcher_foreground.png"), adaptive=True)

    # 预览大图（便于人眼检查）
    preview = os.path.join(os.path.dirname(OUT), "tools", "icon-preview.png")
    draw_stamp(512, preview)


if __name__ == "__main__":
    main()
