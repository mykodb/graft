#!/usr/bin/env python3
"""只改 advance、不缩放字形：把比例字体排成半角/全角两档等宽。"""
import sys
from fontTools.ttLib import TTFont
from fontTools.pens.boundsPen import BoundsPen
from fontTools.pens.transformPen import TransformPen
from fontTools.pens.ttGlyphPen import TTGlyphPen
from fontTools.misc.transform import Transform

HALF = 800
FULL = 1600

def is_wide(ch: str) -> bool:
    c = ord(ch)
    return (0x1100 <= c <= 0x115F or 0x2E80 <= c <= 0xA4CF or 0xAC00 <= c <= 0xD7A3
            or 0xF900 <= c <= 0xFAFF or 0xFE30 <= c <= 0xFE4F
            or 0xFF00 <= c <= 0xFF60 or 0xFFE0 <= c <= 0xFFE6)

def main(src: str, dst: str) -> None:
    font = TTFont(src)
    glyphs = font.getGlyphSet()
    cmap = font.getBestCmap()
    glyf = font["glyf"]
    hmtx = font["hmtx"]
    targets: dict[str, int] = {}
    for code, name in cmap.items():
        targets[name] = FULL if is_wide(chr(code)) else HALF
    for name in font.getGlyphOrder():
        target = targets.get(name, HALF)
        pen = BoundsPen(glyphs)
        glyphs[name].draw(pen)
        if pen.bounds is None:
            hmtx[name] = (target, 0)
            continue
        x_min, _, x_max, _ = pen.bounds
        width = max(1, x_max - x_min)
        inner = target - 100
        scale_x = min(1.0, inner / width)
        new_width = width * scale_x
        offset_x = (target - new_width) / 2 - x_min * scale_x
        # 吸附到 100 units（12px 下正好 1px），避免半像素渲染撕裂。
        offset_x = round(offset_x / 100.0) * 100.0
        out = TTGlyphPen(glyphs)
        glyphs[name].draw(TransformPen(out, Transform(scale_x, 0, 0, 1, offset_x, 0)))
        glyf[name] = out.glyph()
        hmtx[name] = (target, int(offset_x + x_min))
    font.save(dst)

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
