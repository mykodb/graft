package cn.mykodb.graft.client

import cn.mykodb.graft.computer.cable.CableBlockEntity
import cn.mykodb.graft.computer.cable.CableGeometry
import cn.mykodb.graft.computer.cable.CableLane
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState
import net.minecraft.client.renderer.feature.ModelFeatureRenderer
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3

/** 线缆的渲染状态：通道列表 + 每条通道的方向位。 */
class CableRenderState : BlockEntityRenderState() {
    var lanes: List<CableLane> = emptyList()
    var arms: IntArray = IntArray(CableLane.entries.size)

}

/**
 * 线缆渲染：多个通道并排、整组居中；每条通道按自己的臂位画彩色方管。
 *
 * 用 `debugQuads` 的纯色管线，不需要贴图，也不用为组合状态烘焙模型。
 */
class CableRenderer(
    @Suppress("UNUSED_PARAMETER") context: BlockEntityRendererProvider.Context,
) : BlockEntityRenderer<CableBlockEntity, CableRenderState> {

    override fun createRenderState(): CableRenderState = CableRenderState()

    override fun shouldRender(blockEntity: CableBlockEntity, cameraPosition: Vec3): Boolean =
        // 有伪装时由区块网格画目标方块，BER 不再画线缆内部。
        blockEntity.camouflageState() == null && super.shouldRender(blockEntity, cameraPosition)

    override fun extractRenderState(
        blockEntity: CableBlockEntity,
        state: CableRenderState,
        partialTicks: Float,
        cameraPosition: Vec3,
        breakProgress: ModelFeatureRenderer.CrumblingOverlay?,
    ) {
        BlockEntityRenderState.extractBase(blockEntity, state, breakProgress)
        val lanes = blockEntity.laneList()
        // 旧数据/刚放置时可能还没有通道位：按电力通道兜底，至少能看见。
        state.lanes = if (lanes.isEmpty()) listOf(CableLane.POWER) else lanes
        state.arms = IntArray(CableLane.entries.size) { blockEntity.armsOf(CableLane.entries[it]) }
    }

    override fun submit(
        state: CableRenderState,
        poseStack: PoseStack,
        submitNodeCollector: SubmitNodeCollector,
        camera: CameraRenderState,
    ) {
        val lanes = state.lanes
        // 先画臂，再画中心交织块：hub 会把臂在中心交叉的部分盖住。
        for (lane in lanes) {
            val type = renderTypeOf(lane)
            for (direction in Direction.entries) {
                if (state.arms[lane.ordinal] and (1 shl direction.ordinal) == 0) continue
                submitBox(submitNodeCollector, poseStack, type, CableGeometry.arm(lane, direction), FULL_BRIGHT)
            }
        }
        // 暂时不做结：所有通道都画自己的核心，交叉处直接可见，后续再处理。
        for (lane in lanes) {
            submitBox(submitNodeCollector, poseStack, renderTypeOf(lane), CableGeometry.core(lane), FULL_BRIGHT)
        }
    }

    private val FULL_BRIGHT = 0xF000F0

    private fun renderTypeOf(lane: CableLane): RenderType = when (lane) {
        CableLane.POWER -> RenderTypes.entityCutout(Identifier.withDefaultNamespace("textures/block/red_concrete.png"))
        CableLane.DATA -> RenderTypes.entityCutout(Identifier.withDefaultNamespace("textures/block/blue_concrete.png"))
        CableLane.AE -> RenderTypes.entityCutout(Identifier.withDefaultNamespace("textures/block/cyan_concrete.png"))
        CableLane.WHITE -> RenderTypes.entityCutout(Identifier.withDefaultNamespace("textures/block/white_concrete.png"))
    }

    private fun submitBox(
        collector: SubmitNodeCollector,
        poseStack: PoseStack,
        renderType: RenderType,
        box: CableGeometry.Box,
        light: Int,
    ) {
        val x0 = box.x0 / 16f
        val y0 = box.y0 / 16f
        val z0 = box.z0 / 16f
        val x1 = box.x1 / 16f
        val y1 = box.y1 / 16f
        val z1 = box.z1 / 16f
        collector.submitCustomGeometry(poseStack, renderType) { pose, buffer ->
            quad(pose, buffer, light, 0f, -1f, 0f, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0)
            quad(pose, buffer, light, 0f, 1f, 0f, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1)
            quad(pose, buffer, light, 0f, 0f, -1f, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0)
            quad(pose, buffer, light, 0f, 0f, 1f, x1, y0, z1, x0, y0, z1, x0, y1, z1, x1, y1, z1)
            quad(pose, buffer, light, -1f, 0f, 0f, x0, y0, z1, x0, y0, z0, x0, y1, z0, x0, y1, z1)
            quad(pose, buffer, light, 1f, 0f, 0f, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0)
        }
    }

    @Suppress("LongParameterList")
    private fun quad(
        pose: PoseStack.Pose,
        buffer: VertexConsumer,
        light: Int,
        nx: Float, ny: Float, nz: Float,
        x0: Float, y0: Float, z0: Float,
        x1: Float, y1: Float, z1: Float,
        x2: Float, y2: Float, z2: Float,
        x3: Float, y3: Float, z3: Float,
    ) {
        val overlay = OverlayTexture.NO_OVERLAY
        buffer.addVertex(pose, x0, y0, z0).setColor(0xFFFFFFFF.toInt()).setUv(0f, 0f).setOverlay(overlay).setLight(light).setNormal(pose, nx, ny, nz)
        buffer.addVertex(pose, x1, y1, z1).setColor(0xFFFFFFFF.toInt()).setUv(0f, 1f).setOverlay(overlay).setLight(light).setNormal(pose, nx, ny, nz)
        buffer.addVertex(pose, x2, y2, z2).setColor(0xFFFFFFFF.toInt()).setUv(1f, 1f).setOverlay(overlay).setLight(light).setNormal(pose, nx, ny, nz)
        buffer.addVertex(pose, x3, y3, z3).setColor(0xFFFFFFFF.toInt()).setUv(1f, 0f).setOverlay(overlay).setLight(light).setNormal(pose, nx, ny, nz)
    }
}
