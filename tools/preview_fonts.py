#!/usr/bin/env python3
"""把 tools/fonts 下的字体渲染成预览图，便于直接看字形。"""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent / "fonts"
OUT = ROOT / "preview"
OUT.mkdir(exist_ok=True)

SAMPLE = "> sd 大苏打 电视大赛的 abc 123"
ZOOM = 4
W, H = 900, 70

entries = []
for path in sorted(ROOT.glob("*.ttf")):
    if path.stat().st_size < 20_000:
        continue
    try:
        font = ImageFont.truetype(str(path), 12)
    except Exception:
        continue
    entries.append((path.stem, font))

img = Image.new("RGB", (W, H * len(entries)), (16, 16, 16))
draw = ImageDraw.Draw(img)
label = ImageFont.load_default()
for i, (name, font) in enumerate(entries):
    y = i * H
    draw.text((10, y + 10), name, font=label, fill=(170, 170, 170))
    draw.text((330, y + 10), SAMPLE, font=font, fill=(120, 220, 120))
img = img.resize((W * ZOOM, H * len(entries) * ZOOM), Image.NEAREST)
img.save(OUT / "sheet.png")
for i, (name, font) in enumerate(entries):
    one = Image.new("RGB", (W, H), (16, 16, 16))
    d = ImageDraw.Draw(one)
    d.text((10, 24), SAMPLE, font=font, fill=(120, 220, 120))
    one = one.resize((W * ZOOM, H * ZOOM), Image.NEAREST)
    one.save(OUT / f"{name}.png")
print(f"{len(entries)} fonts -> {OUT / 'sheet.png'}")
