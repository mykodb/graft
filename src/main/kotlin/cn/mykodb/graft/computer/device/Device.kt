package cn.mykodb.graft.computer.device

import net.minecraft.core.BlockPos
import net.minecraft.core.GlobalPos
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.Level
import java.util.concurrent.ConcurrentHashMap

/** 每 tick 交给脚本的设备快照，脚本只读它。 */
data class DeviceSnapshot(
    val devices: List<DeviceView> = emptyList(),
    val energy: Int = 0,
    val capacity: Int = 0,
)

data class DeviceView(
    val id: String,
    val type: String,
    val state: Map<String, Any>,
)

/** 可控设备：方块实体实现它，脚本通过扁平 API 操作。 */
interface Device {
    val deviceId: String
    val deviceType: String

    fun snapshot(): Map<String, Any>

    /** 返回是否接受这次写入。 */
    fun apply(key: String, value: Any): Boolean

    /** 归属（T0 权限）；默认公开且无主。 */
    val ownership: cn.mykodb.graft.computer.perm.Ownership
        get() = cn.mykodb.graft.computer.perm.Ownership.PUBLIC

    /** 带操作者身份的写入：无权限直接拒绝。 */
    fun applyAs(key: String, value: Any, actor: java.util.UUID?): Boolean {
        if (!ownership.canWrite(actor)) return false
        return apply(key, value)
    }
}

/**
 * 设备登记表（只在服务器线程读写）。
 *
 * M1 先用"位置 → 设备"的简单表；脚本侧按 id 查找，写入排回主线程执行。
 */
object DeviceRegistry {

    private val byPos = ConcurrentHashMap<GlobalPos, Device>()
    private val byId = ConcurrentHashMap<String, Device>()

    fun register(dimension: ResourceKey<Level>, pos: BlockPos, device: Device) {
        byPos[GlobalPos.of(dimension, pos)] = device
        byId[device.deviceId] = device
    }

    fun unregister(dimension: ResourceKey<Level>, pos: BlockPos) {
        byPos.remove(GlobalPos.of(dimension, pos))?.let { byId.remove(it.deviceId) }
    }

    fun byId(id: String): Device? = byId[id]

    /**
     * 同维度、以 [center] 为圆心 [range] 格内的设备（[range] <= 0 = 不限距离）。
     *
     * 无线 AP 的发现只走这里：AP 自己没有"范围"，范围由客户端决定。
     * 只在服务端线程调用。
     */
    fun near(dimension: ResourceKey<Level>, center: BlockPos, range: Int = 0): List<Device> =
        nearWithPos(dimension, center, range).map { it.second }

    /** 同 [near]，但同时给出方块位置（无线按距离过滤要用）。只在服务端线程调用。 */
    fun nearWithPos(
        dimension: ResourceKey<Level>,
        center: BlockPos,
        range: Int = 0,
    ): List<Pair<GlobalPos, Device>> {
        val limit = if (range <= 0) Double.MAX_VALUE else range.toDouble() * range
        return byPos.entries
            .filter { (key, _) -> key.dimension() == dimension && key.pos().distSqr(center) <= limit }
            .map { it.key to it.value }
    }

    /**
     * 指定端点上的设备快照（由线缆网络给出）。
     * 外置设备必须在线缆网络上，贴身但没连线也不可见。
     */
    fun snapshotOn(machines: Collection<GlobalPos>): List<DeviceView> =
        machines.mapNotNull { byPos[it] }
            .map { DeviceView(it.deviceId, it.deviceType, it.snapshot()) }
            .sortedBy { it.id }
}
