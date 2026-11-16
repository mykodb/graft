package cn.mykodb.graft.docs.embed

import cn.mykodb.graft.docs.DocsLang

import cn.mykodb.graft.docs.layout.DocTheme
import cn.mykodb.graft.docs.model.Embed
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.level.material.Fluids

/**
 * `<fluid id="minecraft:water"/>`
 *
 * 流体没有物品形态，这里直接用流体静止态的贴图画成图标：
 * 行内是一个 16×16 的小图标，块级是图标加名字。属性：id（必填）、size（可选，
 * 图标边长，默认行内 16、块级 32）。
 *
 * 只画静止态，所以看不出水位高低和流动方向；要看立体的水用 `<block/>` 或结构。
 */
private val fluidCache = HashMap<String, FluidState?>()

private fun resolveFluid(embed: Embed): FluidState? {
    val idText = EmbedIds.raw(embed) ?: return null
    fluidCache[idText]?.let { return it }
    if (fluidCache.containsKey(idText)) return null
    val id = EmbedIds.parse(idText) ?: return null
    val fluid = BuiltInRegistries.FLUID.getValue(id)
    if (fluid == Fluids.EMPTY) {
        fluidCache[idText] = null
        return null
    }
    // 资源没加载完时流体模型还没烘出来，先记失败，等重开文档再试
    val state = runCatching { fluid.defaultFluidState() }.getOrNull()
    if (state == null || state.isEmpty) {
        fluidCache[idText] = null
        return null
    }
    fluidCache[idText] = state
    return state
}

fun clearFluidCache() {
    fluidCache.clear()
}

private fun iconSize(embed: Embed, default: Int): Int =
    embed.attrs["size"]?.toIntOrNull()?.coerceIn(8, 256) ?: default

private fun errorOf(embed: Embed): String? {
    val idText = EmbedIds.raw(embed) ?: return EmbedIds.missing(DocsLang.kind("fluid"))
    EmbedIds.parse(idText) ?: return EmbedIds.badFormat(DocsLang.kind("fluid"), idText)
    if (resolveFluid(embed) == null) return EmbedIds.unknown(DocsLang.kind("fluid"), idText)
    return null
}

private fun drawFluid(box: EmbedBox, size: Int) {
    val state = resolveFluid(box.embed)
    if (state == null) {
        DocEmbeds.renderError(
            box,
            errorOf(box.embed) ?: DocsLang.s("graft.docs.error.cannot_draw_generic", DocsLang.kind("fluid"))
        )
        return
    }
    val sprite = runCatching {
        Minecraft.getInstance().modelManager.fluidStateModelSet.get(state).stillMaterial().sprite()
    }.getOrNull()
    if (sprite == null) {
        DocEmbeds.renderError(box, "流体贴图还没加载：${EmbedIds.raw(box.embed) ?: ""}")
        return
    }
    val tint = runCatching {
        Minecraft.getInstance().modelManager.fluidStateModelSet.get(state).fluidTintSource()?.color(state) ?: -1
    }.getOrDefault(-1)
    box.graphics.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, box.x, box.y, size, size, tint)
}

object FluidInlineEmbed : InlineEmbed {
    override fun width(embed: Embed, font: Font): Int = iconSize(embed, 16) + 1

    override fun height(embed: Embed, font: Font): Int = iconSize(embed, 16)

    override fun errorOf(embed: Embed, font: Font): String? = errorOf(embed)

    override fun render(box: EmbedBox) {
        drawFluid(box, iconSize(box.embed, 16))
    }
}

object FluidBlockEmbed : BlockEmbed {
    override fun measure(embed: Embed, width: Int, font: Font): Int =
        maxOf(iconSize(embed, 32), 18) + 2

    override fun render(box: EmbedBox) {
        val size = iconSize(box.embed, 32)
        drawFluid(box, size)
        if (resolveFluid(box.embed) == null) return
        val idText = EmbedIds.raw(box.embed) ?: return
        val name = box.embed.attr("label")
            ?: runCatching {
                net.minecraft.core.registries.BuiltInRegistries.FLUID.getValue(EmbedIds.parse(idText) ?: return)
                    .fluidType.description.string
            }.getOrNull()
            ?: idText.substringAfter(':').replace('_', ' ')
        box.graphics.text(
            box.font,
            name,
            box.x + size + 4,
            box.y + (size - box.font.lineHeight) / 2,
            DocTheme.TEXT,
            false
        )
    }
}
