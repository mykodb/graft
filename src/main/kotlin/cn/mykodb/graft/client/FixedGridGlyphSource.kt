package cn.mykodb.graft.client

import com.mojang.blaze3d.font.GlyphInfo
import net.minecraft.client.gui.GlyphSource
import net.minecraft.client.gui.font.TextRenderable
import net.minecraft.client.gui.font.glyphs.BakedGlyph
import net.minecraft.network.chat.Style
import net.minecraft.util.RandomSource

/** 把原版 Unifont 的点阵字形强制成 8/16 固定网格。 */
class FixedGridGlyphSource(private val delegate: GlyphSource) : GlyphSource {

    override fun getGlyph(codepoint: Int): BakedGlyph {
        val glyph = delegate.getGlyph(codepoint)
        val advance = if (isWide(codepoint)) 8f else 4f
        val info = object : GlyphInfo {
            override fun getAdvance(): Float = advance
        }
        return object : BakedGlyph {
            override fun info(): GlyphInfo = info

            override fun createGlyph(
                x: Float,
                y: Float,
                color: Int,
                shadowColor: Int,
                style: Style,
                boldOffset: Float,
                shadowOffset: Float,
            ): TextRenderable.Styled? =
                glyph.createGlyph(x, y, color, shadowColor, style, boldOffset, shadowOffset)
        }
    }

    override fun getRandomGlyph(random: RandomSource, codepoint: Int): BakedGlyph =
        getGlyph(codepoint)

    private fun isWide(code: Int): Boolean =
        (code in 0x1100..0x115F) ||
            (code in 0x2E80..0xA4CF) ||
            (code in 0xAC00..0xD7A3) ||
            (code in 0xF900..0xFAFF) ||
            (code in 0xFE30..0xFE4F) ||
            (code in 0xFF00..0xFF60) ||
            (code in 0xFFE0..0xFFE6)
}
