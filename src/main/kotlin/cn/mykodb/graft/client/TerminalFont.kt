package cn.mykodb.graft.client

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GlyphSource
import net.minecraft.client.gui.font.glyphs.EffectGlyph
import net.minecraft.network.chat.FontDescription

/** 用原版 `minecraft:uniform` 的点阵字形构造固定 advance 的终端字体。 */
object TerminalFont {

    /** 只用原版 Unifont 点阵 + 固定 advance；没有回退。 */
    fun get(): Font = fixedGridFont() ?: error("vanilla unifont font set missing")

    private fun fixedGridFont(): Font? = runCatching {
        val managerField = Minecraft::class.java.getDeclaredField("fontManager").apply { isAccessible = true }
        val manager = managerField.get(Minecraft.getInstance())
        val setsField = manager.javaClass.getDeclaredField("fontSets").apply { isAccessible = true }
        val sets = setsField.get(manager) as Map<*, *>
        val set = sets[Minecraft.UNIFORM_FONT] ?: return null
        val anyField = set.javaClass.getDeclaredField("anyGlyphs").apply { isAccessible = true }
        val whiteField = set.javaClass.getDeclaredField("whiteGlyph").apply { isAccessible = true }
        val any = anyField.get(set) as GlyphSource
        val white = whiteField.get(set) as EffectGlyph
        val grid = FixedGridGlyphSource(any)
        val provider = object : Font.Provider {
            override fun glyphs(description: FontDescription): GlyphSource = grid
            override fun effect(): EffectGlyph = white
        }
        Font(provider)
    }.getOrNull()

}
