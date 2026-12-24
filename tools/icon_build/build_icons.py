#!/usr/bin/env python3
"""OpenHC 应用图标生成脚本（自适应图标 + 旧版图标）。

输入：source.png —— 1536x1536 的圆角方形设计稿（四周白边）
输出：
  ic_launcher_legacy_<px>.png    旧版图标（API 23-25，圆角 + 透明外角）
  ic_launcher_fg_<px>.png        自适应图标前景层（108dp 画布，图形居中）
  preview.png                    预览：圆形 / 圆角 / 方形遮罩 + 小尺寸效果
"""
from PIL import Image, ImageFilter
import numpy as np, os

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, "source.png")
OUT = HERE
BIG = 1024

# 设计稿里圆角方形本体的位置（由非白像素包围盒量出）
SIDE = 1252
CX, CY = 768, 766.5

# 背景渐变（从设计稿采样）：顶部深海军蓝 → 底部亮蓝
BG_START = (0x0E, 0x1A, 0x33)
BG_MID = (0x1B, 0x46, 0x8F)
BG_END = (0x2E, 0x6B, 0xD0)


def squircle_mask(size, exponent=4.2, ss=4):
    S = size * ss
    yy, xx = np.mgrid[0:S, 0:S]
    r = S / 2
    val = np.abs((xx - r) / r) ** exponent + np.abs((yy - r) / r) ** exponent
    m = (val <= 1.0).astype(np.float32) * 255
    return np.array(Image.fromarray(m.astype(np.uint8)).resize((size, size), Image.LANCZOS))


def crop_art(scale=1.0, inset=0.0):
    s = SIDE * scale * (1 - inset)
    box = (int(CX - s / 2), int(CY - s / 2), int(CX + s / 2), int(CY + s / 2))
    return Image.open(SRC).convert("RGBA").crop(box)


# ---------- 1. 旧版图标：整块圆角方形，外角透明 ----------
art = crop_art().resize((BIG, BIG), Image.LANCZOS)
arr = np.array(art).astype(np.float32)
arr[:, :, 3] = squircle_mask(BIG)
legacy_img = Image.fromarray(arr.astype(np.uint8), "RGBA")

LEGACY = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
for dpi, px in LEGACY.items():
    legacy_img.resize((px, px), Image.LANCZOS).save(os.path.join(OUT, f"ic_launcher_legacy_{px}.png"))
legacy_img.save(os.path.join(OUT, "icon_legacy_1024.png"))
print("旧版图标完成")


# ---------- 2. 前景层：把白色屏幕 + 光轨从背景里抠出来 ----------
def extract_glyph(pad=0.04):
    """把白色屏幕（含屏上投影）+ 光轨从深蓝背景里分离出来。

    屏幕用亮区闭运算得到的整体轮廓做 alpha，屏与屏重叠处的投影因此保留；
    光轨在轮廓之外，用亮度做 alpha，青色得以保留。
    """
    src = np.array(crop_art(inset=pad).resize((BIG, BIG), Image.LANCZOS)).astype(np.float32)
    lum = src[:, :, :3].mean(axis=2)
    mx = src[:, :, :3].max(axis=2, keepdims=True) + 1e-6
    color = np.clip(src[:, :, :3] / mx, 0, 1)          # 保留色相（光轨的青色不丢）

    # 屏幕轮廓：亮区 -> 闭运算填掉屏间投影造成的小缺口 -> 羽化
    bright = ((lum > 205) * 255).astype(np.uint8)
    b = Image.fromarray(bright).filter(ImageFilter.MaxFilter(41)).filter(ImageFilter.MinFilter(41))
    silhouette = np.array(b.filter(ImageFilter.GaussianBlur(2))).astype(np.float32) / 255.0

    # 光轨：轮廓之外按亮度取 alpha
    glow = np.clip((lum - 135) / (215 - 135), 0, 1) ** 1.1
    glow[lum < 150] *= 0.3
    alpha = np.maximum(glow, silhouette)

    # 屏幕内部保留原始像素（含投影），轮廓外用品红归一化得的饱和色
    mix = silhouette[:, :, None]
    rgb = np.clip(src[:, :, :3] * mix + color * 255 * (1 - mix), 0, 255)

    # 圆角方形之外的白底不算图形，乘一个略缩的圆角遮罩去掉
    inner_mask = squircle_mask(BIG, exponent=4.2) / 255.0
    inner_mask = np.array(Image.fromarray((inner_mask * 255).astype(np.uint8))
                          .filter(ImageFilter.GaussianBlur(4))) / 255.0
    alpha *= inner_mask

    out = np.dstack([rgb, alpha * 255]).astype(np.uint8)
    return Image.fromarray(out, "RGBA")


glyph = extract_glyph()
glyph.save(os.path.join(OUT, "glyph.png"))

# 前景层里图形实心部分的宽度目标：48dp / 108dp ≈ 44%
a = np.array(glyph)
solid = (a[:, :, 3] > 230) & (a[:, :, :3].mean(axis=2) > 200)
ys, xs = np.where(solid)
glyph_w = xs.max() - xs.min()
glyph_cx, glyph_cy = (xs.max() + xs.min()) / 2, (ys.max() + ys.min()) / 2
print(f"前景图形宽 {glyph_w}px（占 {glyph_w / BIG * 100:.1f}%）")

FG_SIZES = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
TARGET_RATIO = 0.575
for dpi, px in FG_SIZES.items():
    canvas = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    scale = (px * TARGET_RATIO) / glyph_w
    gw = int(BIG * scale)
    g = glyph.resize((gw, gw), Image.LANCZOS)
    # 让图形中心落在画布中心
    ox = int(px / 2 - glyph_cx * scale)
    oy = int(px / 2 - glyph_cy * scale)
    canvas.alpha_composite(g, (ox, oy))
    canvas.save(os.path.join(OUT, f"ic_launcher_fg_{px}.png"))
print("前景层完成")


# ---------- 3. 预览 ----------
def bg_gradient(size):
    yy, xx = np.mgrid[0:size, 0:size]
    t = np.clip((xx / size * 0.2 + yy / size * 0.8), 0, 1)[:, :, None]
    start, mid, end = (np.array(c) for c in (BG_START, BG_MID, BG_END))
    lo = start + (mid - start) * np.clip(t * 2, 0, 1)
    hi = mid + (end - mid) * np.clip(t * 2 - 1, 0, 1)
    out = np.where(t < 0.5, lo, hi)
    return Image.fromarray(out.astype(np.uint8)).convert("RGBA")


def adaptive_preview(size):
    """模拟自适应图标：渐变底 + 前景层，前景占 108dp 画布。"""
    canvas = bg_gradient(size)
    fg = Image.open(os.path.join(OUT, f"ic_launcher_fg_{size}.png")).convert("RGBA")
    canvas.alpha_composite(fg)
    return canvas


def masked(img, size, kind):
    layer = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    src = img.resize((size, size), Image.LANCZOS)
    if kind == "circle":
        m = Image.new("L", (size * 4, size * 4), 0)
        from PIL import ImageDraw
        ImageDraw.Draw(m).ellipse((0, 0, size * 4 - 1, size * 4 - 1), fill=255)
        m = m.resize((size, size), Image.LANCZOS)
    elif kind == "squircle":
        m = Image.fromarray(squircle_mask(size, exponent=4.0).astype(np.uint8))
    else:
        m = Image.new("L", (size, size), 255)
    layer.paste(src, (0, 0), m)
    return layer


S = 300
sheet = Image.new("RGBA", (S * 3 + 80, S + 210), (246, 247, 249, 255))
base = adaptive_preview(432)
sheet.alpha_composite(masked(base, S, "circle"), (20, 40))
sheet.alpha_composite(masked(base, S, "squircle"), (20 + S + 20, 40))
sheet.alpha_composite(masked(base, S, "square"), (20 + (S + 20) * 2, 40))
for i, px in enumerate([48, 72, 96]):
    small = legacy_img.resize((px, px), Image.LANCZOS)
    sheet.alpha_composite(small, (30 + i * 120, S + 105))
sheet.save(os.path.join(OUT, "preview.png"))
print("预览完成")