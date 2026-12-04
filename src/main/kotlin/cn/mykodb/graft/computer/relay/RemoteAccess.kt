package cn.mykodb.graft.computer.relay

import cn.mykodb.graft.computer.cable.CableNetworks
import cn.mykodb.graft.computer.device.DeviceRegistry
import cn.mykodb.graft.computer.device.DeviceView
import net.minecraft.core.GlobalPos

/**
 * 经维度中继器访问对端网络。
 *
 * 服务器内直接查方块实体（同一进程），不需要发包；链路状态每次重新判定。
 */
object RemoteAccess {

    /** 本侧中继器缓存的对端设备（服务端线程刷新，脚本线程安全读取）。 */
    fun devices(relayId: String): List<DeviceView> =
        (DeviceRegistry.byId(relayId) as? DimensionRelayBlockEntity)?.peerDevices ?: emptyList()

    /** 现算一份对端设备（**只能在服务端线程调用**）。 */
    fun computeDevices(relayId: String): List<DeviceView> {
        val peer = peerOf(relayId) ?: return emptyList()
        return DeviceRegistry.snapshotOn(CableNetworks.peersOf(peer))
    }

    /** 对端网络里指定 id 的设备。 */
    fun device(relayId: String, deviceId: String): DeviceView? =
        devices(relayId).firstOrNull { it.id == deviceId }

    /** 链路是否还活着（对端中继器存在）。 */
    fun alive(relayId: String): Boolean = peerOf(relayId) != null

    private fun peerOf(relayId: String): GlobalPos? {
        val relay = DeviceRegistry.byId(relayId) as? DimensionRelayBlockEntity ?: return null
        val peer = relay.peer ?: return null
        val server = relay.level?.server ?: return null
        val targetLevel = server.getLevel(peer.dimension()) ?: return null
        if (targetLevel.getBlockEntity(peer.pos()) !is DimensionRelayBlockEntity) return null
        return peer
    }
}
