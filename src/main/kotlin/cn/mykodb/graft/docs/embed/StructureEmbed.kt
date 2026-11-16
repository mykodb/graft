package cn.mykodb.graft.docs.embed

import cn.mykodb.graft.docs.DocsLang

import cn.mykodb.graft.docs.model.Embed
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.TagParser
import net.minecraft.resources.Identifier
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate
import org.slf4j.LoggerFactory
import kotlin.math.min

/**
 * 结构块：`<structure id="graft:demo/house"/>` 或 `<structure snbt="{size:[..],palette:[..],blocks:[..]}"/>`
 *
 * 两种来源都交给 [StructureTemplate] 解析：一个是原版 `.nbt` 文件
 * （`assets/<ns>/structure/<path>.nbt`），一个是直接写在文档里的 SNBT（标签结构和 `.nbt` 一样）。
 * 画面交给 [StructurePictureInPictureRenderer]：交出状态，原版 PiP 管线负责离屏纹理、投影、
 * 深度和贴回，这里不碰任何 GL 资源。
 */
object StructureBlockEmbed : BlockEmbed {

    private val LOGGER = LoggerFactory.getLogger("graft-docs")

    private const val PAD = 6
    private const val MAX_SIDE = 232
    private const val MAX_BLOCKS = 24000
    private const val ERROR_HEIGHT = 22

    private const val DEFAULT_YAW = -45f
    private const val DEFAULT_PITCH = 26f

    private val cache = HashMap<String, StructurePreview?>()

    /** 文档重开 / F3+T 之后清缓存。 */
    fun clearStructureCache() {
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
        val side = side(box.width)
        val localX = box.x + (box.width - side) / 2
        val localY = box.y + PAD
        val graphics = box.graphics
        val left = screenX(graphics, localX, localY)
        val top = screenY(graphics, localX, localY)
        graphics.submitPictureInPictureRenderState(
            StructureRenderState(
                preview = preview,
                yaw = box.embed.attr("yaw")?.toFloatOrNull() ?: DEFAULT_YAW,
                pitch = box.embed.attr("pitch")?.toFloatOrNull() ?: DEFAULT_PITCH,
                left = left,
                top = top,
                right = left + side,
                bottom = top + side,
                scissor = graphics.peekScissorStack(),
            ),
        )
    }

    private fun side(width: Int): Int = min(width, MAX_SIDE)

    private fun failureMessage(embed: Embed): String {
        val snbt = embed.attr("snbt")?.takeIf { it.isNotBlank() }
        if (snbt != null) {
            return if (Minecraft.getInstance().level == null) {
                DocsLang.s("graft.docs.error.needs_level", DocsLang.kind("structure"))
            } else {
                DocsLang.s("graft.docs.error.structure_snbt")
            }
        }
        val id = EmbedIds.raw(embed) ?: return DocsLang.s("graft.docs.error.missing_kind", DocsLang.kind("structure"))
        return when {
            Minecraft.getInstance().level == null -> DocsLang.s(
                "graft.docs.error.needs_level_id",
                DocsLang.kind("structure"),
                id
            )

            resourceId(embed) == null -> "结构文件路径不合法：$id"
            else -> DocsLang.s("graft.docs.error.structure_file", id)
        }
    }

    private fun preview(embed: Embed): StructurePreview? {
        val key = cacheKey(embed) ?: return null
        cache[key]?.let { return it }
        val loaded = runCatching { load(embed) }
            .onFailure { LOGGER.warn("structure load failed for {}: {}", key, it.toString()) }
            .getOrNull()
        cache[key] = loaded
        return loaded
    }

    /** 同一个结构文件 / 同一段 snbt 只解析一次。 */
    private fun cacheKey(embed: Embed): String? {
        embed.attr("snbt")?.takeIf { it.isNotBlank() }?.let { return "#snbt:$it" }
        EmbedIds.raw(embed)?.let { return "#id:$it" }
        return null
    }

    private fun load(embed: Embed): StructurePreview? {
        val client = Minecraft.getInstance()
        val level = client.level ?: return null
        val blockLookup = level.registryAccess().lookupOrThrow(Registries.BLOCK)
        val inline = embed.attr("snbt")?.takeIf { it.isNotBlank() }

        // 文件或 snbt 都交给原版 StructureTemplate 解析，自己不去读标签
        val tag = if (inline != null) {
            TagParser.parseCompoundFully(inline)
        } else {
            val resourceId = resourceId(embed) ?: return null
            val resource = client.resourceManager.getResource(resourceId).orElse(null)
            if (resource == null) {
                LOGGER.warn("structure resource not found: {}", resourceId)
                return null
            }
            resource.open().use { NbtIo.readCompressed(it, NbtAccounter.unlimitedHeap()) }
        }
        val template = StructureTemplate()
        template.load(blockLookup, tag)
        val size = template.size
        if (size.x <= 0 || size.y <= 0 || size.z <= 0) {
            LOGGER.warn("structure has empty size: {} -> {}x{}x{}", cacheKey(embed), size.x, size.y, size.z)
            return null
        }

        // 原版没有「列出所有方块」的公开接口，只能按注册表逐个方块问它在这份结构里有没有
        val settings = StructurePlaceSettings()
        val voxels = ArrayList<StructureVoxel>()
        for (block in BuiltInRegistries.BLOCK) {
            val found = template.filterBlocks(BlockPos.ZERO, settings, block)
            if (found.isEmpty()) continue
            for (info in found) {
                if (info.state().isAir) continue
                if (voxels.size >= MAX_BLOCKS) break
                val pos = info.pos()
                voxels += StructureVoxel(pos.x, pos.y, pos.z, info.state(), info.nbt())
            }
            if (voxels.size >= MAX_BLOCKS) break
        }
        if (voxels.isEmpty()) {
            LOGGER.warn("structure has no visible blocks: {}", cacheKey(embed))
            return null
        }
        return StructurePreview(size.y, voxels)
    }

    private fun resourceId(embed: Embed): Identifier? {
        val idText = EmbedIds.raw(embed) ?: return null
        val id = EmbedIds.parse(idText, namespace = "graft") ?: return null
        return Identifier.fromNamespaceAndPath(id.namespace, "structure/${id.path}.nbt")
    }
}
