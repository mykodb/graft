package cn.mykodb.graft.docs.embed

import cn.mykodb.graft.docs.DocsLang

import cn.mykodb.graft.docs.model.Embed
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.TagParser
import net.minecraft.util.ProblemReporter
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.EntityType
import net.minecraft.world.level.Level
import net.minecraft.world.level.storage.TagValueInput
import org.joml.Quaternionf
import org.joml.Vector3f
import org.slf4j.LoggerFactory
import kotlin.math.max
import kotlin.math.min

/**
 * 实体块：`<entity id="minecraft:zombie" nbt="{equipment:{mainhand:{id:'minecraft:diamond_sword'}}}"/>`
 *
 * 和结构预览走同一条路：这里只把「画什么、画多大、什么角度」交代给原版 GUI 的
 * 实体预览管线（[net.minecraft.client.gui.GuiGraphicsExtractor.entity]），离屏纹理、
 * 投影、深度、光照全由原版负责。
 *
 * 实体的额外数据一律走 SNBT（和 `/summon` 的写法一样），不在这边发明属性：
 * 装备、附魔、名字、驯服状态、村民职业……原版实体认什么，这里就能写什么。
 */
object EntityBlockEmbed : BlockEmbed {

    private val LOGGER = LoggerFactory.getLogger("graft-docs")

    private const val PAD = 6
    private const val MAX_SIDE = 232
    private const val ERROR_HEIGHT = 22

    /** 默认正面略微俯视。 */
    private const val DEFAULT_YAW = 180f
    private const val DEFAULT_PITCH = 12f

    private class Cached(val level: Level, val entity: Entity)

    private val cache = HashMap<String, Cached>()

    /** 文档重开 / F3+T 之后清缓存。 */
    fun clearEntityCache() {
        cache.clear()
    }

    override fun measure(embed: Embed, width: Int, font: Font): Int {
        state(embed) ?: return ERROR_HEIGHT + PAD
        return side(width) + PAD * 2
    }

    override fun render(box: EmbedBox) {
        val state = state(box.embed)
        if (state == null) {
            DocEmbeds.renderError(box, failureMessage(box.embed))
            return
        }
        val side = side(box.width)
        val localX = box.x + (box.width - side) / 2
        val localY = box.y + PAD
        val graphics = box.graphics
        val left = screenX(graphics, localX, localY)
        val top = screenY(graphics, localX, localY)

        val yawRad = Math.toRadians(yaw(box.embed).toDouble()).toFloat()
        val pitchRad = Math.toRadians(pitch(box.embed).toDouble()).toFloat()
        if (state is LivingEntityRenderState) {
            // 幼年实体的 bbox 被 scale 缩过，这里复原成 1，让预览统一占满框
            if (state.scale > 0f) state.boundingBoxWidth /= state.scale
            if (state.scale > 0f) state.boundingBoxHeight /= state.scale
            state.scale = 1f
        }
        val entityHeight = state.boundingBoxHeight.coerceAtLeast(0.1f)
        val entityWidth = state.boundingBoxWidth.coerceAtLeast(0.1f)
        // 一格的 GUI 像素数。宽的东西（船、蜘蛛、猪）长度可能超过 bbox 宽度，留一点余量
        val scale = side * 0.8f / max(entityHeight, entityWidth * 1.45f)
        val translation = Vector3f(0f, entityHeight / 2f, 0f)
        // 模型只需要立起来（GUI 的 y 轴朝下），转视角交给相机
        val rotation = Quaternionf().rotateZ(Math.PI.toFloat())
        val camera = Quaternionf().rotateY(yawRad).rotateX(-pitchRad)
        graphics.entity(state, scale, translation, rotation, camera, left, top, left + side, top + side)
    }

    private fun side(width: Int): Int = min(width, MAX_SIDE)

    private fun yaw(embed: Embed): Float = embed.attr("yaw")?.toFloatOrNull() ?: DEFAULT_YAW

    private fun pitch(embed: Embed): Float = embed.attr("pitch")?.toFloatOrNull() ?: DEFAULT_PITCH

    private fun state(embed: Embed): EntityRenderState? {
        val entity = entity(embed) ?: return null
        val dispatcher = Minecraft.getInstance().entityRenderDispatcher
        val extracted = runCatching { dispatcher.extractEntity(entity, 1.0f) }
            .onFailure { LOGGER.warn("entity render state failed for {}: {}", embed.attr("id"), it.toString()) }
            .getOrNull() ?: return null
        // 影子在离屏纹理里会糊成一片，名字牌也不需要
        extracted.shadowPieces.clear()
        extracted.shadowRadius = 0f
        extracted.outlineColor = 0
        extracted.nameTag = null
        return extracted
    }

    private fun entity(embed: Embed): Entity? {
        val rawId = EmbedIds.raw(embed) ?: return null
        val nbtText = embed.attr("nbt")?.trim()?.takeIf { it.isNotEmpty() }
        val level = Minecraft.getInstance().level ?: return null
        val cacheKey = "$rawId#$nbtText"
        cache[cacheKey]?.let { if (it.level === level) return it.entity }

        val fullId = EmbedIds.qualify(rawId)
        val id = EmbedIds.parse(rawId) ?: return null
        if (BuiltInRegistries.ENTITY_TYPE.get(id).isEmpty) return null

        val tag = CompoundTag()
        if (nbtText != null) {
            val parsed = runCatching { TagParser.parseCompoundFully(nbtText) }
                .onFailure { LOGGER.warn("entity nbt parse failed for {}: {}", rawId, it.toString()) }
                .getOrNull() ?: return null
            tag.merge(parsed)
        }
        tag.putString("id", fullId)

        val created = runCatching {
            val input = TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), tag)
            EntityType.create(input, level, EntitySpawnReason.COMMAND).orElse(null)
        }
            .onFailure { LOGGER.warn("entity create failed for {}: {}", rawId, it.toString()) }
            .getOrNull() ?: return null
        // 预览固定在原点，别被 NBT 里的 Pos 带跑
        created.setPos(0.0, 0.0, 0.0)
        created.xOld = created.x
        created.yOld = created.y
        created.zOld = created.z
        created.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO)
        cache[cacheKey] = Cached(level, created)
        return created
    }

    private fun failureMessage(embed: Embed): String {
        val id = EmbedIds.raw(embed) ?: return EmbedIds.missing(DocsLang.kind("entity"))
        val nbtText = embed.attr("nbt")?.trim()?.takeIf { it.isNotEmpty() }
        if (nbtText != null) {
            val parsed = runCatching { TagParser.parseCompoundFully(nbtText) }.getOrNull()
                ?: return DocsLang.s("graft.docs.error.nbt", DocsLang.kind("entity"), nbtText)
            if (parsed.isEmpty) return "实体 nbt 是空的"
        }
        val client = Minecraft.getInstance()
        if (client.level == null) return DocsLang.s("graft.docs.error.needs_level_id", DocsLang.kind("entity"), id)
        val parsed = EmbedIds.parse(id) ?: return "实体 id 不合法：$id"
        if (BuiltInRegistries.ENTITY_TYPE.get(parsed).isEmpty) return EmbedIds.unknown(DocsLang.kind("entity"), id)
        return DocsLang.s("graft.docs.error.cannot_draw", DocsLang.kind("entity"), id)
    }
}
