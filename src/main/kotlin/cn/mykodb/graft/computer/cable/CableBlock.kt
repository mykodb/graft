package cn.mykodb.graft.computer.cable

import cn.mykodb.graft.registry.ModBlocks
import cn.mykodb.graft.registry.ModItems
import com.mojang.serialization.MapCodec
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.BooleanOp
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import java.util.concurrent.ConcurrentHashMap

/**
 * 总线方块：一个方块里叠加多条通道（power / data …）。
 *
 * 方块本身没有状态；通道、臂与外形全部由 [CableBlockEntity] 决定，
 * 渲染/碰撞共用 [CableGeometry]。
 *
 * 破坏走原版挖掘时间；挖完只移除"对准的那一条通道"，其余通道重新放回去。
 */
class CableBlock(properties: Properties) : Block(properties), EntityBlock {

    init {
        registerDefaultState(stateDefinition.any().setValue(OCCLUDING, false))
    }

    override fun codec(): MapCodec<out Block> = simpleCodec(::CableBlock)

    override fun createBlockStateDefinition(builder: net.minecraft.world.level.block.state.StateDefinition.Builder<Block, BlockState>) {
        builder.add(OCCLUDING)
    }

    /**
     * 伪装是"实心不透明完整方块"时，对邻居表现为完整方块（否则邻居的内面不会剔除）。
     * 透明/非完整伪装（玻璃、树叶…）保持线缆本身的遮挡，不冒充实心块。
     */
    override fun getOcclusionShape(state: BlockState): VoxelShape =
        if (state.getValue(OCCLUDING)) Shapes.block()
        else super.getOcclusionShape(state)

    override fun newBlockEntity(pos: BlockPos, state: BlockState): BlockEntity = CableBlockEntity(pos, state)

    private data class PendingBreak(
        val lanes: Int,
        val arms: IntArray,
        val aimed: CableLane?,
        val camouflageRemoval: Boolean,
        val camouflage: net.minecraft.world.level.block.state.BlockState?,
        val creative: Boolean,
    )

    /** 原版挖掉之前，记下这格的状态：有伪装先记"移除伪装"，否则记瞄准的通道。 */
    override fun playerWillDestroy(level: Level, pos: BlockPos, state: BlockState, player: Player): BlockState {
        if (!level.isClientSide) {
            val cable = level.getBlockEntity(pos) as? CableBlockEntity
            if (cable != null) {
                val lanes = cable.laneList().fold(0) { acc, lane -> acc or (1 shl lane.ordinal) }
                val arms = IntArray(CableLane.entries.size) { cable.armsOf(CableLane.entries[it]) }
                val creative = player.hasInfiniteMaterials()
                val camouflage = cable.camouflageState()
                if (camouflage != null) {
                    PENDING[pos.immutable()] = PendingBreak(lanes, arms, null, true, camouflage, creative)
                } else {
                    val hit = player.pick(6.0, 1.0f, false) as? net.minecraft.world.phys.BlockHitResult
                    val point = if (hit != null && hit.blockPos == pos) hit.location else Vec3.atCenterOf(pos)
                    laneAt(level, pos, point)?.let { aimed ->
                        PENDING[pos.immutable()] = PendingBreak(lanes, arms, aimed, false, null, creative)
                    }
                }
            }
        }
        return super.playerWillDestroy(level, pos, state, player)
    }

    /** 整块消失（爆炸、命令、拆到空）时，把邻居朝这边的臂清掉。 */
    override fun affectNeighborsAfterRemoval(
        state: BlockState,
        level: net.minecraft.server.level.ServerLevel,
        pos: BlockPos,
        movedByPiston: Boolean,
    ) {
        val pending = PENDING.remove(pos.immutable())
        // 这格会被原样放回（移除伪装 / 还有别的通道）→ 不能清邻居的臂
        val willRestore = pending != null &&
            (pending.camouflageRemoval || pending.aimed == null || pending.lanes != 0)
        if (!willRestore) {
            for (direction in Direction.entries) {
                val neighborPos = pos.relative(direction)
                if (level.getBlockState(neighborPos).block is CableBlock) {
                    (level.getBlockEntity(neighborPos) as? CableBlockEntity)?.clearArmsToward(direction.opposite)
                }
            }
        }
        if (pending != null) {
            if (pending.camouflageRemoval) {
                // 移除伪装：保留全部通道/臂，只把伪装清掉后放回。
                if (!pending.creative) {
                    val item = pending.camouflage?.block?.asItem()
                    if (item != null && item != net.minecraft.world.item.Items.AIR) {
                        popResource(level, pos, ItemStack(item))
                    }
                }
                level.server.execute { restoreAll(level, pos.immutable(), pending) }
            } else {
                val aimed = pending.aimed
                if (aimed != null && !pending.creative) {
                    popResource(level, pos, ItemStack(ModItems.cableItem(aimed).get()))
                }
                val remaining = if (aimed == null) 0 else pending.lanes and (1 shl aimed.ordinal).inv()
                if (remaining != 0) {
                    level.server.execute { restore(level, pos.immutable(), pending) }
                } else {
                    val air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState()
                    val packet = net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket(pos.immutable(), air)
                    for (player in level.players()) {
                        if (player.distanceToSqr(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) < 64.0 * 64.0) {
                            player.connection.send(packet)
                        }
                    }
                }
            }
        }
        super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston)
    }

    /** 移除伪装后把整格线缆原样放回（不碰通道/臂）。 */
    private fun restoreAll(
        level: net.minecraft.server.level.ServerLevel,
        pos: BlockPos,
        pending: PendingBreak,
    ) {
        if (!level.getBlockState(pos).isAir) return
        level.setBlock(pos, defaultBlockState(), 3)
        val cable = level.getBlockEntity(pos) as? CableBlockEntity ?: return
        cable.restoreData(pending.lanes, pending.arms.copyOf())
        // 恢复后强制重组，避免旧网络的分裂修复和这里抢归属
        cn.mykodb.graft.computer.cable.CableNetworks.schedule {
            cn.mykodb.graft.computer.cable.CableNetworks.reflow(level, pos)
        }
        for (lane in CableLane.entries) {
            if (pending.lanes and (1 shl lane.ordinal) == 0) continue
            val mask = pending.arms[lane.ordinal]
            for (direction in Direction.entries) {
                if (mask and (1 shl direction.ordinal) == 0) continue
                (level.getBlockEntity(pos.relative(direction)) as? CableBlockEntity)
                    ?.setArm(lane, direction.opposite, true)
            }
        }
    }

    /** 拆掉一条通道后，用剩下的有臂通道把它放回去（创造/生存共用）。 */
    private fun restore(
        level: net.minecraft.server.level.ServerLevel,
        pos: BlockPos,
        pending: PendingBreak,
    ) {
        val aimed = pending.aimed ?: return
        val remaining = pending.lanes and (1 shl aimed.ordinal).inv()
        if (remaining == 0) return
        val connected = CableLane.entries.filter {
            remaining and (1 shl it.ordinal) != 0 && pending.arms[it.ordinal] != 0
        }
        if (connected.isEmpty()) return
        if (!level.getBlockState(pos).isAir) return
        level.setBlock(pos, defaultBlockState(), 3)
        val cable = level.getBlockEntity(pos) as? CableBlockEntity ?: return
        var lanesMask = 0
        val arms = IntArray(CableLane.entries.size)
        for (lane in connected) {
            lanesMask = lanesMask or (1 shl lane.ordinal)
            arms[lane.ordinal] = pending.arms[lane.ordinal]
        }
        cable.restoreData(lanesMask, arms)
        cn.mykodb.graft.computer.cable.CableNetworks.schedule {
            cn.mykodb.graft.computer.cable.CableNetworks.reflow(level, pos)
        }
        for (lane in connected) {
            val mask = pending.arms[lane.ordinal]
            for (direction in Direction.entries) {
                if (mask and (1 shl direction.ordinal) == 0) continue
                (level.getBlockEntity(pos.relative(direction)) as? CableBlockEntity)
                    ?.setArm(lane, direction.opposite, true)
            }
        }
    }

    override fun getShape(
        state: BlockState,
        level: BlockGetter,
        pos: BlockPos,
        context: CollisionContext,
    ): VoxelShape {
        val cable = (level as? Level)?.getBlockEntity(pos) as? CableBlockEntity ?: return CORE
        cable.camouflageState()?.let { camouflage ->
            return camouflage.getShape(level, pos, context)
        }
        val lanes = cable.laneList()
        if (lanes.isEmpty()) return CORE
        var shape: VoxelShape = Shapes.empty()
        for (lane in lanes) {
            shape = Shapes.joinUnoptimized(shape, shapeOf(CableGeometry.core(lane)), BooleanOp.OR)
            for (direction in Direction.entries) {
                if (cable.hasArm(lane, direction)) {
                    shape = Shapes.joinUnoptimized(shape, shapeOf(CableGeometry.arm(lane, direction)), BooleanOp.OR)
                }
            }
        }
        return shape
    }

    companion object {
        /** 伪装是否为"实心不透明完整方块"（决定要不要冒充实心块）。 */
        val OCCLUDING: net.minecraft.world.level.block.state.properties.BooleanProperty =
            net.minecraft.world.level.block.state.properties.BooleanProperty.create("occluding")
        private val PENDING = ConcurrentHashMap<BlockPos, PendingBreak>()

        private val CORE: VoxelShape = Shapes.box(0.375, 0.375, 0.375, 0.625, 0.625, 0.625)

        fun shapeOf(box: CableGeometry.Box): VoxelShape = Shapes.box(
            box.x0 / 16.0, box.y0 / 16.0, box.z0 / 16.0,
            box.x1 / 16.0, box.y1 / 16.0, box.z1 / 16.0,
        )

        /** 某条通道在方块内的形状（核心 + 该通道自己的臂）。 */
        fun laneShape(lane: CableLane, cable: CableBlockEntity): VoxelShape {
            var shape = shapeOf(CableGeometry.core(lane))
            for (direction in Direction.entries) {
                if (cable.hasArm(lane, direction)) {
                    shape = Shapes.joinUnoptimized(shape, shapeOf(CableGeometry.arm(lane, direction)), BooleanOp.OR)
                }
            }
            return shape
        }

        /** 根据命中点找最近的那条通道。 */
        fun laneAt(level: Level, pos: BlockPos, hit: Vec3): CableLane? {
            val cable = level.getBlockEntity(pos) as? CableBlockEntity ?: return null
            val local = Vec3(hit.x - pos.x, hit.y - pos.y, hit.z - pos.z)
            // 先找"命中点落在形状内"的通道；多个都命中时取核心最近的那条。
            var containing: CableLane? = null
            var containingDistance = Double.MAX_VALUE
            for (lane in cable.laneList()) {
                if (!laneShape(lane, cable).bounds().inflate(0.01).contains(local)) continue
                val core = CableGeometry.core(lane)
                val cx = (core.x0 + core.x1) / 32.0
                val cy = (core.y0 + core.y1) / 32.0
                val cz = (core.z0 + core.z1) / 32.0
                val dx = cx - local.x
                val dy = cy - local.y
                val dz = cz - local.z
                val distance = dx * dx + dy * dy + dz * dz
                if (distance < containingDistance) {
                    containingDistance = distance
                    containing = lane
                }
            }
            if (containing != null) return containing
            var best: CableLane? = null
            var bestDistance = Double.MAX_VALUE
            for (lane in cable.laneList()) {
                val distance = distanceToBox(laneShape(lane, cable).bounds(), local)
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = lane
                }
            }
            return best
        }

        private fun distanceToBox(box: AABB, point: Vec3): Double {
            val dx = maxOf(box.minX - point.x, 0.0, point.x - box.maxX)
            val dy = maxOf(box.minY - point.y, 0.0, point.y - box.maxY)
            val dz = maxOf(box.minZ - point.z, 0.0, point.z - box.maxZ)
            return dx * dx + dy * dy + dz * dz
        }
    }
}
