package cn.mykodb.graft.computer.relay

import cn.mykodb.graft.computer.device.Device
import cn.mykodb.graft.computer.device.DeviceIds
import cn.mykodb.graft.computer.device.DeviceRegistry
import cn.mykodb.graft.registry.ModBlockEntities
import net.minecraft.core.BlockPos
import net.minecraft.core.GlobalPos
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput

/**
 * 维度中继器方块实体：记录对端中继器的位置。
 *
 * 只做"链路登记"，不搬方块：电脑通过设备 API 询问对端状态，
 * 跨维度访问由调用方（脚本/设备）经过这里发起。
 */
class DimensionRelayBlockEntity(pos: BlockPos, state: BlockState) :
    BlockEntity(ModBlockEntities.DIMENSION_RELAY.get(), pos, state), Device {

    /** 对端中继器（跨维度时维度不同）。 */
    var peer: GlobalPos? = null
        private set

    override val deviceId: String
        get() = DeviceIds.of("relay", deviceUuid)

    /** 设备身份：随机 UUID，放置时生成并持久化（坐标会动，不能当种子）。 */
    private var deviceUuid: java.util.UUID = java.util.UUID.randomUUID()

    override val deviceType: String get() = "relay"

    fun linkTo(target: GlobalPos) {
        peer = target
        setChanged()
    }

    fun unlink() {
        peer = null
        setChanged()
    }

    /** 对端网络的设备快照（只在服务端线程刷新，脚本线程读这个）。 */
    @Volatile
    var peerDevices: List<cn.mykodb.graft.computer.device.DeviceView> = emptyList()
        private set

    @Volatile
    var peerAliveCache: Boolean = false
        private set

    private var refreshTimer = 0

    /** 服务端每 tick 调：低频刷新对端视图，避免脚本线程直接查世界。 */
    fun serverTick() {
        if (peer == null) {
            peerDevices = emptyList()
            peerAliveCache = false
            return
        }
        if (refreshTimer++ % 5 != 0) return
        val alive = peerAlive()
        peerAliveCache = alive
        peerDevices = if (alive) {
            runCatching { cn.mykodb.graft.computer.relay.RemoteAccess.computeDevices(deviceId) }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }

    /** 对端方块还在不在（每次访问重新判定，不缓存"已连接"）。 */
    fun peerAlive(): Boolean {
        val p = peer ?: return false
        val server = level?.server ?: return false
        val targetLevel = server.getLevel(p.dimension()) ?: return false
        return targetLevel.getBlockEntity(p.pos()) is DimensionRelayBlockEntity
    }

    override fun snapshot(): Map<String, Any> = mapOf(
        "linked" to (peer != null),
        "peerAlive" to peerAlive(),
        "peerDimension" to (peer?.dimension()?.identifier()?.toString() ?: ""),
        "peerX" to (peer?.pos()?.x ?: 0),
        "peerY" to (peer?.pos()?.y ?: 0),
        "peerZ" to (peer?.pos()?.z ?: 0),
    )

    override fun apply(key: String, value: Any): Boolean = false

    override fun setLevel(level: Level) {
        super.setLevel(level)
        if (!level.isClientSide) DeviceRegistry.register(level.dimension(), blockPos, this)
    }

    override fun setRemoved() {
        level?.let { DeviceRegistry.unregister(it.dimension(), blockPos) }
        super.setRemoved()
    }

    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        output.putString("device_uuid", deviceUuid.toString())
        peer?.let { p ->
            output.putString("peer_dim", p.dimension().identifier().toString())
            output.putInt("peer_x", p.pos().x)
            output.putInt("peer_y", p.pos().y)
            output.putInt("peer_z", p.pos().z)
        }
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        deviceUuid = input.getStringOr("device_uuid", "").takeIf { it.isNotBlank() }
            ?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
            ?: java.util.UUID.randomUUID()
        val dim = input.getStringOr("peer_dim", "")
        if (dim.isNotBlank()) {
            runCatching {
                val key = ResourceKey.create(
                    net.minecraft.core.registries.Registries.DIMENSION,
                    net.minecraft.resources.Identifier.parse(dim),
                )
                peer = GlobalPos.of(
                    key,
                    BlockPos(input.getIntOr("peer_x", 0), input.getIntOr("peer_y", 0), input.getIntOr("peer_z", 0)),
                )
            }
        }
    }
}
