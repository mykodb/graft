package cn.mykodb.graft.computer.wireless

import cn.mykodb.graft.computer.device.DeviceRegistry
import cn.mykodb.graft.computer.device.DeviceView
import net.minecraft.core.BlockPos
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.Level
import java.util.UUID

/**
 * AP 授予一次无线会话的权限。
 *
 * 只有被 AP 批准过的客户端才有；读/写/存储三档来自 AP 的策略开关，
 * 脚本侧的每一次远端操作都先过这里，再叠设备自己的归属判断。
 */
data class WirelessGrant(
    val apId: String,
    val read: Boolean,
    val write: Boolean,
    val storage: Boolean,
)

/**
 * 无线访问：发现 AP + 通过批准后访问 AP 所在网络的设备。
 *
 * 与中继器（[cn.mykodb.graft.computer.relay.RemoteAccess]）的区别：
 *  - 中继器跨维度、点对点配对；
 *  - 无线只在本维度内、按客户端可见范围发现，批准后绑定长期关系。
 *
 * 服务端内直接查方块实体（同一进程），不发包；AP 的设备快照由它自己刷新。
 */
object WirelessAccess {

    /** 同维度可见的 AP（服务端线程）。[range] <= 0 = 不限距离（网卡档位后续再收窄）。 */
    fun aps(dimension: ResourceKey<Level>, center: BlockPos, range: Int = 0): List<DeviceView> =
        DeviceRegistry.near(dimension, center, range)
            .filter { it.deviceType == "ap" }
            .map { DeviceView(it.deviceId, it.deviceType, it.snapshot()) }
            .sortedBy { it.id }

    /**
     * 客户端在某个 AP 上的授权；未批准 / 跨维度 / 超出本次会话距离 / AP 已拆 → null。
     *
     * @param client 客户端计算机的设备 UUID（AP 记录的也是它）
     * @param dimension 客户端所在维度：无线不跨维度（规则 3）
     * @param origin 客户端计算机所在位置（距离起点）
     * @param distance 本次会话声明的距离；**<= 0 表示不限距离**（唯心卡）
     */
    fun grant(
        apId: String,
        client: UUID,
        dimension: ResourceKey<Level>?,
        origin: BlockPos,
        distance: Int,
    ): WirelessGrant? {
        val ap = DeviceRegistry.byId(apId) as? WirelessApBlockEntity ?: return null
        if (dimension == null || ap.level?.dimension() != dimension) return null
        if (!within(ap.blockPos, origin, distance)) return null
        if (!ap.isAllowed(client)) return null
        return WirelessGrant(apId, ap.allowRead, ap.allowWrite, ap.allowStorage)
    }

    /** 距离判定：[distance] <= 0 = 不限（唯心卡），否则按欧氏距离。 */
    fun within(center: BlockPos, origin: BlockPos, distance: Int): Boolean =
        distance <= 0 || center.distSqr(origin) <= distance.toDouble() * distance

    /** AP 所在网络的设备（不含 AP 自己）。服务端线程刷新过，可跨线程读。 */
    fun devices(apId: String): List<DeviceView> =
        (DeviceRegistry.byId(apId) as? WirelessApBlockEntity)?.networkDevices
            ?.filter { it.id != apId }
            ?: emptyList()

    /** AP 所在网络里指定 id 的设备。 */
    fun device(apId: String, deviceId: String): DeviceView? =
        devices(apId).firstOrNull { it.id == deviceId }
}