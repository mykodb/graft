package cn.mykodb.graft.computer.cable

import cn.mykodb.graft.registry.ModBlockEntities
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.GlobalPos
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput

/**
 * 总线方块实体：每条通道独立记录"哪些面有臂"。
 *
 * 连接是手动的（由 [CableItem] 在延伸时写入），所以不会因为邻居是线缆就自动分叉。
 * 方块状态只保留"有哪些通道"（用于核心模型/碰撞），方向全在这里。
 */
class CableBlockEntity(pos: BlockPos, state: BlockState) :
    BlockEntity(ModBlockEntities.CABLE.get(), pos, state) {

    /** 通道位：bit = CableLane.ordinal。 */
    private var lanes: Int = 0

    /** 每条通道的方向位：bit = Direction.ordinal。 */
    private val arms: IntArray = IntArray(CableLane.entries.size)

    /** 整块伪装：不为 null 时客户端只画这个方块，隐藏线缆几何。 */
    private var camouflage: net.minecraft.world.level.block.state.BlockState? = null

    /** 旧数据迁移后需要补一次同步包。 */
    private var needsSync = false

    fun hasLane(lane: CableLane): Boolean = (lanes and bit(lane)) != 0

    fun laneList(): List<CableLane> = CableLane.entries.filter { hasLane(it) }

    fun addLane(lane: CableLane) {
        if (hasLane(lane)) return
        lanes = lanes or bit(lane)
        setChanged()
        sync()
        scheduleRebuild()
        CableNetworks.schedule { syncOccludingFlag() }
    }

    fun removeLane(lane: CableLane) {
        if (!hasLane(lane)) return
        arms[lane.ordinal] = 0
        lanes = lanes and bit(lane).inv()
        setChanged()
        sync()

        scheduleRebuild()
    }

    fun hasArm(lane: CableLane, direction: Direction): Boolean =
        (arms[lane.ordinal] and dirBit(direction)) != 0

    fun setArm(lane: CableLane, direction: Direction, value: Boolean) {
        val old = arms[lane.ordinal]
        arms[lane.ordinal] = if (value) old or dirBit(direction) else old and dirBit(direction).inv()
        if (old != arms[lane.ordinal]) {
            setChanged()
            sync()
            scheduleArmChange(lane, direction, value)
        }
    }



    /** 邻居消失时清掉朝向它的所有臂。 */
    fun clearArmsToward(direction: Direction) {
        val mask = dirBit(direction).inv()
        for (i in arms.indices) {
            if (arms[i] and dirBit(direction) != 0) {
                arms[i] = arms[i] and mask
                setChanged()
                sync()
                scheduleArmChange(CableLane.entries[i], direction, false)
            }
        }
    }



    fun armsOf(lane: CableLane): Int = arms[lane.ordinal]

    fun camouflageState(): net.minecraft.world.level.block.state.BlockState? = camouflage

    fun setCamouflage(state: net.minecraft.world.level.block.state.BlockState?) {
        camouflage = state
        syncOccludingFlag()
        setChanged()
        requestModelDataUpdate()
        sync()
    }

    override fun getModelData(): net.neoforged.neoforge.model.data.ModelData =
        camouflage?.let { net.neoforged.neoforge.model.data.ModelData.of(CableModelData.CAMOUFLAGE, it) }
            ?: net.neoforged.neoforge.model.data.ModelData.EMPTY

    fun lanesMask(): Int = lanes

    fun armsCopy(): IntArray = arms.copyOf()

    /** 服务端恢复用：一次性写入并只发一个同步包。 */
    fun restoreData(newLanes: Int, newArms: IntArray) {
        lanes = newLanes
        newArms.copyInto(arms, endIndex = minOf(newArms.size, arms.size))
        setChanged()
        sync()
        scheduleRebuild()
        CableNetworks.schedule { syncOccludingFlag() }
    }

    /** 客户端用：直接把服务端数据写进来，不再回发。 */
    fun applySync(newLanes: Int, newArms: IntArray, camouflageId: Int) {
        lanes = newLanes
        newArms.copyInto(arms, endIndex = minOf(newArms.size, arms.size))
        camouflage = if (camouflageId == 0) null else net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.byId(camouflageId)
        requestModelDataUpdate()
        syncOccludingFlag()
    }

    override fun setLevel(level: net.minecraft.world.level.Level) {
        super.setLevel(level)
        if (level.isClientSide) {
            CableSyncCache.take(blockPos)?.let { applySync(it.lanes, it.arms, it.camouflageId) }
            // 向服务端要一次权威数据，避免客户端从旧存档加载后与服务端不一致。
            net.neoforged.neoforge.client.network.ClientPacketDistributor.sendToServer(CableRequestPayload(blockPos))
        } else {
            scheduleRebuild()
            if (needsSync) {
                needsSync = false
                sync()
            }
        }
    }

    private fun sync() {
        val level = level ?: return
        if (level.isClientSide) return
        val camouflageId = camouflage?.let { net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.getId(it) } ?: 0
        // 只改 BE 数据（不变方块状态）：直接下发专用包，客户端据此刷新渲染/碰撞。
        val serverLevel = level as? net.minecraft.server.level.ServerLevel ?: return
        net.neoforged.neoforge.network.PacketDistributor.sendToPlayersNear(
            serverLevel,
            null,
            blockPos.x + 0.5, blockPos.y + 0.5, blockPos.z + 0.5,
            64.0,
            CableSyncPayload(blockPos, lanes, arms.copyOf(), camouflageId),
        )
    }

    override fun setRemoved() {
        val serverLevel = level as? net.minecraft.server.level.ServerLevel
        if (serverLevel != null) {
            val pos = blockPos.immutable()
            CableNetworks.schedule { CableNetworks.removeNode(serverLevel, pos) }
        }
        super.setRemoved()
    }

    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        output.putInt("lanes", lanes)
        output.storeNullable("camouflage", net.minecraft.world.level.block.state.BlockState.CODEC, camouflage)
        for (lane in CableLane.entries) {
            output.putInt("arms_${lane.key}", arms[lane.ordinal])
        }
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        camouflage = input.read("camouflage", net.minecraft.world.level.block.state.BlockState.CODEC).orElse(null)
        // 读档后把 occluding 方块状态补上，否则邻居的内面不会剔除
        CableNetworks.schedule { syncOccludingFlag() }
        lanes = input.getIntOr("lanes", 0)
        // 旧版本的线缆没有方块实体数据：默认给一条电力通道，至少能看见并重新连线。
        if (lanes == 0) {
            lanes = bit(CableLane.POWER)
            needsSync = true
        }
        for (lane in CableLane.entries) {
            arms[lane.ordinal] = input.getIntOr("arms_${lane.key}", 0)
        }
        scheduleRebuild()
    }

    /** 把"伪装是否实心"同步到方块状态（邻居的网格靠它剔除内面）。 */
    fun syncOccludingFlag() {
        val lvl = level ?: return
        val current = lvl.getBlockState(blockPos)
        if (current.block !is CableBlock) return
        val occluding = camouflage?.let { it.isSolidRender() && it.canOcclude() } ?: false
        val next = current.setValue(CableBlock.OCCLUDING, occluding)
        if (next != current) {
            lvl.setBlock(blockPos, next, 3)
            lvl.sendBlockUpdated(blockPos, current, next, 3)
        }
    }

    private fun scheduleRebuild() {
        val serverLevel = level as? net.minecraft.server.level.ServerLevel ?: return
        val pos = blockPos.immutable()
        CableNetworks.schedule {
            if (serverLevel.getBlockEntity(pos) === this) {
                CableNetworks.rebuild(serverLevel, pos)
            }
        }
    }

    private fun scheduleArmChange(lane: CableLane, direction: Direction, value: Boolean) {
        val serverLevel = level as? net.minecraft.server.level.ServerLevel ?: return
        val pos = blockPos.immutable()
        CableNetworks.schedule {
            if (serverLevel.getBlockEntity(pos) === this) {
                CableNetworks.armChanged(serverLevel, pos, lane, direction, value)
            }
        }
    }

    companion object {
        fun bit(lane: CableLane): Int = 1 shl lane.ordinal

        fun dirBit(direction: Direction): Int = 1 shl direction.ordinal
    }
}
