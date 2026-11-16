package cn.mykodb.graft.docs.embed

import cn.mykodb.graft.docs.DocsLang

import cn.mykodb.graft.docs.model.Embed
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.TagParser
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.min

/**
 * 单个方块：`<block id="minecraft:chest" nbt="{...}"/>`
 *
 * 直接复用结构预览那套 PiP 管线：把一个方块包成 1×1×1 的「结构」，方块模型、
 * 逐面明暗、AO、方块实体（箱子/告示牌）就都能画出来。
 *
 * 方块状态照原版写法带属性：`minecraft:oak_stairs[facing=east,half=top]`；
 * 方块实体数据用 SNBT，和 `/setblock ... {}` 一样。
 */
object SingleBlockEmbed : BlockEmbed {

    private const val PAD = 6
    private const val MAX_SIDE = 232
    private const val ERROR_HEIGHT = 22

    private const val DEFAULT_YAW = -45f
    private const val DEFAULT_PITCH = 26f

    private val cache = HashMap<String, StructurePreview?>()

    fun clearBlockCache() {
        cache.clear()
    }

    override fun measure(embed: Embed, width: Int, font: Font): Int {
        preview(embed) ?: return ERROR_HEIGHT + PAD
        return side(width) + PAD * 2
    }

    override fun render(box: EmbedBox) {
        val preview = preview(box.embed)
        if (preview == null) {
            DocEmbeds.renderError(box, failureMessage(box.embed))
            return
        }
        // 告示牌、箱子这类几何在方块实体里的方块，由结构预览那条管线里的方块实体提交队列画出来。
        val side = side(box.width)
        val localX = box.x + (box.width - side) / 2
        val localY = box.y + PAD
        val graphics = box.graphics
        val left = screenX(graphics, localX, localY)
        val top = screenY(graphics, localX, localY)
        graphics.submitPictureInPictureRenderState(
            StructureRenderState(
                preview,
                yaw(box.embed),
                pitch(box.embed),
                left,
                top,
                left + side,
                top + side,
                graphics.peekScissorStack(),
            ),
        )
    }

    private fun side(width: Int): Int = min(width, MAX_SIDE)

    private fun yaw(embed: Embed): Float = embed.attr("yaw")?.toFloatOrNull() ?: DEFAULT_YAW

    private fun pitch(embed: Embed): Float = embed.attr("pitch")?.toFloatOrNull() ?: DEFAULT_PITCH

    private fun preview(embed: Embed): StructurePreview? {
        val text = EmbedIds.raw(embed) ?: return null
        val nbtText = embed.attr("nbt")?.trim()?.takeIf { it.isNotEmpty() }
        val cacheKey = "$text#$nbtText"
        if (cache.containsKey(cacheKey)) return cache[cacheKey]
        val parsed = parse(embed)
        if (parsed == null) {
            cache[cacheKey] = null
            return null
        }
        val preview =
            StructurePreview(1, listOf(StructureVoxel(0, 0, 0, parsed.first, parsed.second.takeIf { !it.isEmpty })))
        cache[cacheKey] = preview
        return preview
    }

    private fun parse(embed: Embed): Pair<BlockState, CompoundTag>? {
        val text = EmbedIds.raw(embed) ?: return null
        val level = Minecraft.getInstance().level ?: return null
        val blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK)
        // allowNbt = true：也接受 `minecraft:chest{...}` 这种原版命令写法
        val result = runCatching { BlockStateParser.parseForBlock(blocks, text, true) }
            .getOrNull() ?: return null
        val tag = result.nbt()?.copy() ?: CompoundTag()
        embed.attr("nbt")?.trim()?.takeIf { it.isNotEmpty() }?.let { extra ->
            val parsed = runCatching { TagParser.parseCompoundFully(extra) }.getOrNull() ?: return null
            tag.merge(parsed)
        }
        return result.blockState() to tag
    }

    private fun failureMessage(embed: Embed): String {
        val text = EmbedIds.raw(embed) ?: return EmbedIds.missing(DocsLang.kind("block"))
        if (Minecraft.getInstance().level == null) return DocsLang.s(
            "graft.docs.error.needs_level_id",
            DocsLang.kind("block"),
            text
        )
        val nbtText = embed.attr("nbt")?.trim()?.takeIf { it.isNotEmpty() }
        if (nbtText != null && runCatching { TagParser.parseCompoundFully(nbtText) }.getOrNull() == null) {
            return DocsLang.s("graft.docs.error.nbt", DocsLang.kind("block"), nbtText)
        }
        val level = Minecraft.getInstance().level ?: return DocsLang.s(
            "graft.docs.error.needs_level_id",
            DocsLang.kind("block"),
            text
        )
        return DocsLang.s("graft.docs.error.cannot_draw", DocsLang.kind("block"), text)
    }
}
