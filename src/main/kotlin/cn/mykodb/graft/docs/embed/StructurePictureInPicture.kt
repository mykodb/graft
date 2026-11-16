package cn.mykodb.graft.docs.embed

import cn.mykodb.graft.docs.DocsCaches
import com.mojang.blaze3d.platform.Lighting
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer
import net.minecraft.client.renderer.BiomeColors
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.OutlineBufferSource
import net.minecraft.client.renderer.SubmitNodeStorage
import net.minecraft.client.renderer.block.BlockAndTintGetter
import net.minecraft.client.renderer.block.BlockQuadOutput
import net.minecraft.client.renderer.block.FluidRenderer
import net.minecraft.client.renderer.block.ModelBlockRenderer
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState
import net.minecraft.client.renderer.chunk.ChunkSectionLayer
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.nbt.CompoundTag
import net.minecraft.util.RandomSource
import net.minecraft.world.level.*
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.lighting.LevelLightEngine
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3f
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 一个解析好的结构：方块清单 + 包围尺寸。
 *
 * 用普通类而不是 data class：缓存命中时同一个实例会被反复比较，
 * 按身份比较比逐个比列表快得多。
 */
class StructurePreview(
    /** 结构的竖向尺寸，缺省只有方块模型时才用到（光照/剔除）。 */
    val sizeY: Int,
    val voxels: List<StructureVoxel>,
)

class StructureVoxel(
    val x: Int,
    val y: Int,
    val z: Int,
    val state: BlockState,
    /** 结构里存的方块实体数据（告示牌文字之类），没有就是 null。 */
    val nbt: CompoundTag? = null,
)

/**
 * 结构预览的离屏渲染状态。
 *
 * 位置直接用屏幕坐标，不带 pose —— 原版的实体/告示牌预览也是这么做的。
 * 好处是滚动只是把同一张纹理换个地方 blit，状态变了但纹理内容没变，
 * [StructurePictureInPictureRenderer.textureIsReadyToBlit] 会认出这一点，不会重绘。
 *
 * 坐标必须是屏幕坐标：`GuiRenderState.addPicturesInPictureState` 用 [bounds] 决定层级，
 * bounds 为 null 会被整条丢掉。
 */
class StructureRenderState(
    val preview: StructurePreview,
    val yaw: Float,
    val pitch: Float,
    private val left: Int,
    private val top: Int,
    private val right: Int,
    private val bottom: Int,
    private val scissor: ScreenRectangle?,
) : PictureInPictureRenderState {

    override fun x0(): Int = left

    override fun x1(): Int = right

    override fun y0(): Int = top

    override fun y1(): Int = bottom

    override fun scale(): Float = 1f

    override fun scissorArea(): ScreenRectangle? = scissor

    override fun bounds(): ScreenRectangle? =
        PictureInPictureRenderState.getBounds(left, top, right, bottom, scissor)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StructureRenderState) return false
        return preview === other.preview &&
                yaw == other.yaw &&
                pitch == other.pitch &&
                left == other.left &&
                top == other.top &&
                right == other.right &&
                bottom == other.bottom &&
                scissor == other.scissor
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(preview)
        result = 31 * result + yaw.hashCode()
        result = 31 * result + pitch.hashCode()
        result = 31 * result + left
        result = 31 * result + top
        result = 31 * result + right
        result = 31 * result + bottom
        result = 31 * result + (scissor?.hashCode() ?: 0)
        return result
    }
}

/**
 * 把结构画进 PiP 的离屏纹理。
 *
 * 纹理/投影/清屏都是原版 [PictureInPictureRenderer] 管，这里只负责往
 * [MultiBufferSource] 里塞方块模型的 quad，和原版 `BlockFeatureRenderer` 画移动方块是同一条路。
 *
 * 方块实体（告示牌文字、箱子、床等）也画：几何在方块实体里的方块只有这条路能出图。
 */
private val RENDER_LOGGER = com.mojang.logging.LogUtils.getLogger()

class StructurePictureInPictureRenderer(buffers: MultiBufferSource.BufferSource) :
    PictureInPictureRenderer<StructureRenderState>(buffers) {

    private var renderedPreview: StructurePreview? = null
    private var renderedYaw = Float.NaN
    private var renderedPitch = Float.NaN
    private var cachedFeatureDispatcher: FeatureRenderDispatcher? = null
    private var renderedWidth = -1
    private var renderedHeight = -1
    private var renderedEpoch = -1
    private var cachedEntitiesPreview: StructurePreview? = null
    private var cachedEntitiesLevel: net.minecraft.world.level.Level? = null
    private var cachedEntitiesEpoch = -1
    private var cachedEntities: List<Pair<StructureVoxel, BlockEntity>> = emptyList()
    private var cachedStatesEpoch = -1
    private var cachedStates: List<Pair<StructureVoxel, BlockEntityRenderState>> = emptyList()

    private val parts = ArrayList<BlockStateModelPart>()
    private val random = RandomSource.create(42L)

    private var cachedPreview: StructurePreview? = null
    private var cachedYaw = Float.NaN
    private var cachedPitch = Float.NaN
    private var cachedProjection: Projection? = null

    /** 模型空间包围盒中心只跟结构本身有关，跟 yaw/pitch 无关，单独缓存。 */
    private var boundsPreview: StructurePreview? = null
    private var boundsCenter: Vector3f? = null

    /** 渲染器与假世界都是无状态复用件，按 preview + epoch 缓存，不必每帧重建。 */
    private var cachedLevelViewPreview: StructurePreview? = null
    private var cachedLevelView: StructureLevelView? = null
    private var cachedLevelViewEpoch = -1
    private var cachedBlockRenderer: ModelBlockRenderer? = null
    private var cachedBlockRendererEpoch = -1
    private var cachedFluidRenderer: FluidRenderer? = null
    private var cachedFluidRendererEpoch = -1

    override fun getRenderStateClass(): Class<StructureRenderState> = StructureRenderState::class.java

    override fun getTextureLabel(): String = "graft structure"

    /** 纹理中心就是原点，结构自己再按投影包围盒居中。 */
    override fun getTranslateY(height: Int, guiScale: Int): Float = height / 2f

    override fun textureIsReadyToBlit(state: StructureRenderState): Boolean =
        renderedPreview === state.preview &&
                renderedYaw == state.yaw &&
                renderedPitch == state.pitch &&
                renderedWidth == state.x1() - state.x0() &&
                renderedHeight == state.y1() - state.y0() &&
                renderedEpoch == DocsCaches.epoch

    override fun renderToTexture(state: StructureRenderState, poseStack: PoseStack) {
        val minecraft = Minecraft.getInstance()
        minecraft.gameRenderer.lighting.setupFor(Lighting.Entry.ITEMS_3D)

        val preview = state.preview
        // pose 空间 1 单位 = 1 个 GUI 单位（基类把 width/2 像素平移到原点再乘 guiScale），
        // 所以这里量的是 GUI 单位，不是像素。
        val boxWidth = (state.x1() - state.x0()).toFloat()
        val boxHeight = (state.y1() - state.y0()).toFloat()

        val projection = projection(preview, state.yaw, state.pitch)
        val pxPerBlock = min(
            boxWidth * MARGIN / projection.spanX,
            boxHeight * MARGIN / projection.spanY,
        )

        // 纹理中心是原点：把投影包围盒中心挪到原点，再按 pxPerBlock 缩放。
        // 包围盒量的是方块模型的真实顶点，所以屋顶、台阶这种不满一格的内容也能贴边居中。
        poseStack.mulPose(
            Matrix4f()
                .translate(-projection.centerX * pxPerBlock, -projection.centerY * pxPerBlock, 0f)
                .scale(pxPerBlock)
                .mul(projection.basis)
                .translate(
                    -projection.modelCenter.x,
                    -projection.modelCenter.y,
                    -projection.modelCenter.z,
                ),
        )
        // 走原版的方块模型渲染器：它负责逐面明暗（顶亮、侧面暗）、环境光遮蔽（AO）、
        // 面剔除和 tint 染色。自己 putBakedQuad 时这些全都没有，白混凝土三个面会糊成一片。
        val levelView = levelView(preview)
        val blockRenderer = blockRenderer(minecraft)
        val output = BlockQuadOutput { x, y, z, bakedQuad, instance ->
            val buffer = movingBuffer(bakedQuad.materialInfo().layer())
            poseStack.pushPose()
            poseStack.translate(x, y, z)
            buffer.putBakedQuad(poseStack.last(), bakedQuad, instance)
            poseStack.popPose()
        }
        val models = minecraft.modelManager.blockStateModelSet
        for (voxel in preview.voxels) {
            val pos = BlockPos(voxel.x, voxel.y, voxel.z)
            val blockState = voxel.state
            blockRenderer.tesselateBlock(
                output,
                voxel.x.toFloat(),
                voxel.y.toFloat(),
                voxel.z.toFloat(),
                levelView,
                pos,
                blockState,
                models.get(blockState),
                blockState.getSeed(pos),
            )
        }

        // 水、岩浆不是方块模型，得单独走流体渲染器。
        // 原版在区块编译时把流体顶点直接写进区块的 BufferBuilder（世界坐标、绘制时不带 pose），
        // 而这里顶点是用自己的 pose 画进离屏纹理的，所以只能在写入时手动把顶点和法线过一遍 pose。
        val fluidRenderer = fluidRenderer(minecraft)
        for (voxel in preview.voxels) {
            val fluidState = voxel.state.fluidState
            if (fluidState.isEmpty) continue
            val pos = BlockPos(voxel.x, voxel.y, voxel.z)
            // FluidRenderer 写的是「区块内局部坐标」（pos & 15），所以平移量要给所在 16³ 段的原点，
            // 不然坐标会被乘两遍（pos & 15 + 平移量）。
            poseStack.pushPose()
            poseStack.translate(
                (voxel.x shr 4 shl 4).toFloat(),
                (voxel.y shr 4 shl 4).toFloat(),
                (voxel.z shr 4 shl 4).toFloat(),
            )
            val pose = poseStack.last()
            val fluidOutput = FluidRenderer.Output { layer ->
                val delegate = movingBuffer(layer)
                object : VertexConsumer by delegate {
                    override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer =
                        delegate.addVertex(pose, x, y, z)

                    override fun setNormal(x: Float, y: Float, z: Float): VertexConsumer =
                        delegate.setNormal(pose, x, y, z)
                }
            }
            runCatching {
                fluidRenderer.tesselate(levelView, pos, fluidOutput, voxel.state, fluidState)
            }.onFailure { RENDER_LOGGER.warn("fluid tesselate failed for {}", voxel.state, it) }
            poseStack.popPose()
        }

        // 告示牌、箱子这类方块的几何体在方块实体渲染器里，方块模型本身是空的
        renderBlockEntities(poseStack, preview)

        renderedPreview = preview
        renderedYaw = state.yaw
        renderedPitch = state.pitch
        renderedWidth = boxWidth.toInt()
        renderedHeight = boxHeight.toInt()
        renderedEpoch = DocsCaches.epoch
    }

    /**
     * 方块实体（告示牌文字、箱子、床…）走 [net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher]
     * 的提交式 API：造一个临时方块实体、灌上结构里存的数据，取渲染状态交给同一个提交队列，
     * 最后和实体一样一次 renderAllFeatures 刷出去。任何一步失败就跳过，坏一个不能带崩整页文档。
     */
    private fun renderBlockEntities(poseStack: PoseStack, preview: StructurePreview) {
        val minecraft = Minecraft.getInstance()
        val level = minecraft.level ?: return
        val dispatcher = minecraft.blockEntityRenderDispatcher
        val features = ownFeatureDispatcher(minecraft)
        val collector = features.submitNodeStorage
        dispatcher.prepare(Vec3.ZERO)
        minecraft.gameRenderer.lighting.setupFor(Lighting.Entry.ENTITY_IN_UI)
        val camera = CameraRenderState()
        for ((voxel, renderState) in blockEntityStates(preview, level, dispatcher)) {
            // 方块实体状态里的光照是从真实世界那个坐标取的，文档里经常是 0（全黑），
            // 和方块模型一样统一压成满亮。
            renderState.lightCoords = 15728880

            poseStack.pushPose()
            poseStack.translate(voxel.x.toFloat(), voxel.y.toFloat(), voxel.z.toFloat())
            try {
                dispatcher.submit(renderState, poseStack, collector, camera)
            } catch (t: Throwable) {
                RENDER_LOGGER.warn("block entity submit failed for {}", renderState.blockEntityType, t)
            }
            poseStack.popPose()
        }
        features.renderAllFeatures()
    }

    /** 造好的方块实体缓存起来：换角度重画时不必每次重新读 NBT/新建方块实体。 */
    private fun blockEntities(
        preview: StructurePreview,
        level: net.minecraft.world.level.Level,
    ): List<Pair<StructureVoxel, BlockEntity>> {
        if (cachedEntitiesPreview === preview && cachedEntitiesLevel === level && cachedEntitiesEpoch == DocsCaches.epoch) {
            return cachedEntities
        }
        val created = ArrayList<Pair<StructureVoxel, BlockEntity>>()
        for (voxel in preview.voxels) {
            if (!voxel.state.hasBlockEntity()) continue
            val pos = BlockPos(voxel.x, voxel.y, voxel.z)
            val blockEntity = runCatching { createBlockEntity(voxel, pos, level) }.getOrNull() ?: continue
            blockEntity.setLevel(level)
            created += voxel to blockEntity
        }
        cachedEntitiesPreview = preview
        cachedEntitiesLevel = level
        cachedEntitiesEpoch = DocsCaches.epoch
        cachedEntities = created
        return created
    }

    /**
     * 提取好的方块实体渲染状态。构造方块实体只做一次，提取状态也缓存起来：
     * 结构没变（同一个 preview、同一 epoch）时换视角重渲不用再逐个体方块实体走一遍提取。
     */
    private fun blockEntityStates(
        preview: StructurePreview,
        level: net.minecraft.world.level.Level,
        dispatcher: BlockEntityRenderDispatcher,
    ): List<Pair<StructureVoxel, BlockEntityRenderState>> {
        if (cachedEntitiesPreview === preview && cachedEntitiesLevel === level && cachedStatesEpoch == DocsCaches.epoch) {
            return cachedStates
        }
        dispatcher.prepare(Vec3.ZERO)
        val states = ArrayList<Pair<StructureVoxel, BlockEntityRenderState>>()
        for ((voxel, blockEntity) in blockEntities(preview, level)) {
            val state = runCatching {
                dispatcher.tryExtractRenderState<BlockEntity, BlockEntityRenderState>(blockEntity, 0f, null, null)
            }.getOrNull() ?: continue
            states += voxel to state
        }
        cachedStatesEpoch = DocsCaches.epoch
        cachedStates = states
        return states
    }

    /**
     * 方块实体要往某个提交队列里塞节点，但原版没把 GUI/PiP 用的那个队列开放出来。
     * 之前图省事借了全局的 [net.minecraft.client.renderer.GameRenderer] 的 dispatcher，
     * 等于在别人的队列里插队再把队列刷掉：同一帧里别的 PiP（背包人偶预览等）的节点
     * 可能被我们提前刷进结构纹理。这里自己建一个，队列和缓冲区都归我们，互不干扰。
     * 缓冲区直接用 PiP 基类给的那个 bufferSource，基类随后会 endBatch() 刷出去。
     */
    private fun ownFeatureDispatcher(minecraft: Minecraft): FeatureRenderDispatcher {
        cachedFeatureDispatcher?.let { return it }
        val dispatcher = FeatureRenderDispatcher(
            SubmitNodeStorage(),
            minecraft.modelManager,
            bufferSource,
            minecraft.atlasManager,
            OutlineBufferSource(),
            MultiBufferSource.immediate(ByteBufferBuilder(1536)),
            minecraft.font,
            minecraft.gameRenderer.gameRenderState,
        )
        cachedFeatureDispatcher = dispatcher
        return dispatcher
    }

    override fun close() {
        cachedFeatureDispatcher?.close()
        cachedFeatureDispatcher = null
        // 这些缓存都挂着具体结构的引用，渲染器被回收时一起松掉。
        cachedLevelView = null
        cachedLevelViewPreview = null
        cachedBlockRenderer = null
        cachedFluidRenderer = null
        boundsPreview = null
        boundsCenter = null
        cachedPreview = null
        cachedProjection = null
        cachedEntitiesPreview = null
        cachedEntitiesLevel = null
        cachedEntities = emptyList()
        cachedStatesEpoch = -1
        cachedStates = emptyList()
        super.close()
    }


    /** 结构预览里的方块/流体都用「移动方块」那套 render type：不绑定区块偏移，直接按顶点画。 */
    private fun movingBuffer(layer: ChunkSectionLayer): VertexConsumer = bufferSource.getBuffer(
        when (layer) {
            ChunkSectionLayer.SOLID -> RenderTypes.solidMovingBlock()
            ChunkSectionLayer.CUTOUT -> RenderTypes.cutoutMovingBlock()
            ChunkSectionLayer.TRANSLUCENT -> RenderTypes.translucentMovingBlock()
        },
    )

    private fun createBlockEntity(
        voxel: StructureVoxel,
        pos: BlockPos,
        level: net.minecraft.world.level.Level
    ): BlockEntity? {
        val nbt = voxel.nbt
        // 结构里存了数据（含 id）就直接反序列化，告示牌文字这类内容才画得出来
        if (nbt != null && nbt.contains("id")) {
            BlockEntity.loadStatic(pos, voxel.state, nbt, level.registryAccess())?.let { return it }
        }
        return (voxel.state.block as? EntityBlock)?.newBlockEntity(pos, voxel.state)
    }

    /**
     * 给方块模型渲染器用的「假世界」：只认识这个结构里的方块，别的都是空气。
     *
     * 原版渲染器靠它查邻居做面剔除和 AO、查方块实体、算明暗；方块实体和光照这里不需要，
     * 光照直接给满亮（GUI 预览要的是白底下的清晰模型，不是洞穴里的黑块）。
     */
    private class StructureLevelView(preview: StructurePreview) : BlockAndTintGetter {
        private val states: Map<BlockPos, BlockState> = buildMap {
            for (voxel in preview.voxels) {
                put(BlockPos(voxel.x, voxel.y, voxel.z), voxel.state)
            }
        }

        private val sizeY = preview.sizeY

        override fun getBlockEntity(pos: BlockPos): BlockEntity? = null

        override fun getBlockState(pos: BlockPos): BlockState = states[pos] ?: Blocks.AIR.defaultBlockState()

        override fun getFluidState(pos: BlockPos): FluidState = getBlockState(pos).fluidState

        override fun getLightEngine(): LevelLightEngine = LevelLightEngine.EMPTY

        override fun cardinalLighting(): CardinalLighting = CardinalLighting.DEFAULT

        override fun getBlockTint(pos: BlockPos, color: ColorResolver): Int = when (color) {
            // 草、树叶、水这些在原版里按生物群系取色；预览里没有群系，用原版默认色，
            // 否则 colorInWorld 会从假世界里拿到 -1，草方块会显示成没染色的灰绿。
            BiomeColors.GRASS_COLOR_RESOLVER -> GrassColor.getDefaultColor()
            BiomeColors.FOLIAGE_COLOR_RESOLVER -> FoliageColor.FOLIAGE_DEFAULT
            BiomeColors.DRY_FOLIAGE_COLOR_RESOLVER -> DryFoliageColor.FOLIAGE_DRY_DEFAULT
            BiomeColors.WATER_COLOR_RESOLVER -> 0xFF3F76E4.toInt()
            else -> -1
        }

        override fun getHeight(): Int = sizeY

        override fun getMinY(): Int = 0

        override fun getBrightness(layer: LightLayer, pos: BlockPos): Int = 15

        override fun getRawBrightness(pos: BlockPos, darkening: Int): Int = 15
    }

    /** 一次投影：旋转基 + 所有 quad 顶点投影后的包围盒。yaw/pitch 变了才重算。 */
    private class Projection(
        val basis: Matrix4f,
        val modelCenter: Vector3f,
        val spanX: Float,
        val spanY: Float,
        val centerX: Float,
        val centerY: Float,
    )

    private fun levelView(preview: StructurePreview): StructureLevelView {
        val cached = cachedLevelView
        if (cached != null && cachedLevelViewPreview === preview && cachedLevelViewEpoch == DocsCaches.epoch) {
            return cached
        }
        val created = StructureLevelView(preview)
        cachedLevelViewPreview = preview
        cachedLevelView = created
        cachedLevelViewEpoch = DocsCaches.epoch
        return created
    }

    private fun blockRenderer(minecraft: Minecraft): ModelBlockRenderer {
        val cached = cachedBlockRenderer
        if (cached != null && cachedBlockRendererEpoch == DocsCaches.epoch) return cached
        val created = ModelBlockRenderer(
            minecraft.options.ambientOcclusion().get(),
            true,
            minecraft.blockColors,
        )
        cachedBlockRenderer = created
        cachedBlockRendererEpoch = DocsCaches.epoch
        return created
    }

    private fun fluidRenderer(minecraft: Minecraft): FluidRenderer {
        val cached = cachedFluidRenderer
        if (cached != null && cachedFluidRendererEpoch == DocsCaches.epoch) return cached
        val created = FluidRenderer(minecraft.modelManager.fluidStateModelSet)
        cachedFluidRenderer = created
        cachedFluidRendererEpoch = DocsCaches.epoch
        return created
    }

    /** 模型空间包围盒中心；同一份结构只算一次，转视角时不再重扫顶点。 */
    private fun modelCenter(preview: StructurePreview): Vector3f {
        val cached = boundsCenter
        if (cached != null && boundsPreview === preview) return cached

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        forEachVertex(preview) { x, y, z ->
            minX = min(minX, x)
            minY = min(minY, y)
            minZ = min(minZ, z)
            maxX = max(maxX, x)
            maxY = max(maxY, y)
            maxZ = max(maxZ, z)
        }
        val center = Vector3f((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
        boundsPreview = preview
        boundsCenter = center
        return center
    }

    private fun projection(preview: StructurePreview, yaw: Float, pitch: Float): Projection {
        val cached = cachedProjection
        if (cached != null && cachedPreview === preview && cachedYaw == yaw && cachedPitch == pitch) {
            return cached
        }

        // 模型空间 +x 东、+y 上、+z 南；PiP 相机空间 +x 右、+y 下、+z 远离观察者。
        // 先绕 Y 偏航（转盘），再整体绕 X 翻 180°+俯仰：翻 180° 把 y 立起来、+z 翻向观察者，
        // 叠上 pitch 就是俯视。顺序不能反——先 pitch 后 yaw 会让画面里的"上"倾斜。
        val yawRad = Math.toRadians(yaw.toDouble()).toFloat()
        val pitchRad = Math.toRadians(pitch.toDouble()).toFloat()
        val basis = Matrix4f()
            .rotateX(Math.PI.toFloat() + pitchRad)
            .rotateY(yawRad)

        val modelCenter = modelCenter(preview)

        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        val point = Vector3f()
        forEachVertex(preview) { x, y, z ->
            point.set(x, y, z).sub(modelCenter)
            basis.transformPosition(point)
            minX = min(minX, point.x)
            maxX = max(maxX, point.x)
            minY = min(minY, point.y)
            maxY = max(maxY, point.y)
        }

        val projection = Projection(
            basis = basis,
            modelCenter = modelCenter,
            spanX = (maxX - minX).coerceAtLeast(1e-4f),
            spanY = (maxY - minY).coerceAtLeast(1e-4f),
            centerX = (minX + maxX) * 0.5f,
            centerY = (minY + maxY) * 0.5f,
        )
        cachedPreview = preview
        cachedYaw = yaw
        cachedPitch = pitch
        cachedProjection = projection
        return projection
    }

    /**
     * 逐个顶点喂给 [action]，不把顶点存下来。
     *
     * 结构可能有上万个方块、几十万个顶点，为算包围盒先建一张顶点表会瞬时吃掉几十 MB；
     * 这里直接遍历两趟（先算模型空间包围盒中心，再投影求投影包围盒），内存是常数。
     */
    private inline fun forEachVertex(preview: StructurePreview, action: (Float, Float, Float) -> Unit) {
        val models = Minecraft.getInstance().modelManager.blockStateModelSet
        for (voxel in preview.voxels) {
            var found = false
            parts.clear()
            models.get(voxel.state).collectParts(BlockAndTintGetter.EMPTY, BlockPos.ZERO, voxel.state, random, parts)
            for (part in parts) {
                for (direction in DIRECTIONS) {
                    for (bakedQuad in part.getQuads(direction)) {
                        for (vertex in 0 until 4) {
                            val pos = bakedQuad.position(vertex)
                            action(pos.x() + voxel.x, pos.y() + voxel.y, pos.z() + voxel.z)
                            found = true
                        }
                    }
                }
            }
            // 箱子、告示牌这类几何全在方块实体里，方块模型只有 particle 占位、没有 quad。
            // 不补一个方块体积的话包围盒会是 0，pxPerBlock 会算成天文数字，模型直接被甩出画面。
            if (!found) {
                for (cornerX in 0..1) {
                    for (cornerY in 0..1) {
                        for (cornerZ in 0..1) {
                            action(
                                (voxel.x + cornerX).toFloat(),
                                (voxel.y + cornerY).toFloat(),
                                (voxel.z + cornerZ).toFloat(),
                            )
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val MARGIN = 0.92f
        val DIRECTIONS: Array<Direction?> = arrayOf<Direction?>(null) + Direction.entries.toTypedArray()
    }
}

/** 把文档坐标（当前 pose 下）换算成屏幕坐标。 */
internal fun screenX(graphics: net.minecraft.client.gui.GuiGraphicsExtractor, x: Int, y: Int): Int {
    val pose = graphics.pose()
    return (pose.m00 * x + pose.m10 * y + pose.m20).roundToInt()
}

internal fun screenY(graphics: net.minecraft.client.gui.GuiGraphicsExtractor, x: Int, y: Int): Int {
    val pose = graphics.pose()
    return (pose.m01 * x + pose.m11 * y + pose.m21).roundToInt()
}
