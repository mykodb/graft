package cn.mykodb.graft.computer.wireless

import net.minecraft.network.FriendlyByteBuf

/**
 * AP 界面的一份状态：服务端组好，随开界面 / 每次变更一起下发。
 *
 * 策略开关都放在这里而不是 ContainerData：界面动作本来就一次往返一张单，
 * 一把推整份状态最省事，也不会有"槽位数量两边对不上"的坑。
 */
data class WirelessApView(
    val autoApprove: Boolean,
    val allowRead: Boolean,
    val allowWrite: Boolean,
    val allowStorage: Boolean,
    val maxClients: Int,
    val clients: Int,
    /** 当前玩家能不能改策略/批准（public 且无主，或就是主人）。 */
    val canConfigure: Boolean,
    val pending: List<Entry>,
) {

    /** 一条待批准请求。 */
    data class Entry(val client: String, val payload: String, val age: Long)

    fun write(buffer: FriendlyByteBuf) {
        buffer.writeBoolean(autoApprove)
        buffer.writeBoolean(allowRead)
        buffer.writeBoolean(allowWrite)
        buffer.writeBoolean(allowStorage)
        buffer.writeVarInt(maxClients)
        buffer.writeVarInt(clients)
        buffer.writeBoolean(canConfigure)
        buffer.writeVarInt(pending.size)
        for (entry in pending) {
            buffer.writeUtf(entry.client)
            buffer.writeUtf(entry.payload)
            buffer.writeVarLong(entry.age.coerceAtLeast(0L))
        }
    }

    companion object {
        fun read(buffer: FriendlyByteBuf): WirelessApView {
            val autoApprove = buffer.readBoolean()
            val allowRead = buffer.readBoolean()
            val allowWrite = buffer.readBoolean()
            val allowStorage = buffer.readBoolean()
            val maxClients = buffer.readVarInt()
            val clients = buffer.readVarInt()
            val canConfigure = buffer.readBoolean()
            val count = buffer.readVarInt()
            val pending = ArrayList<Entry>(count)
            repeat(count) {
                pending += Entry(buffer.readUtf(), buffer.readUtf(), buffer.readVarLong())
            }
            return WirelessApView(
                autoApprove, allowRead, allowWrite, allowStorage,
                maxClients, clients, canConfigure, pending,
            )
        }
    }
}