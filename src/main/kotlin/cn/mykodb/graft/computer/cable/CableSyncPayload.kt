package cn.mykodb.graft.computer.cable

import net.minecraft.core.BlockPos
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

/** 服务端直接下发线缆通道/臂数据，客户端据此刷新渲染与碰撞。 */
data class CableSyncPayload(
    val pos: BlockPos,
    val lanes: Int,
    val arms: IntArray,
    val camouflageId: Int,
) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<CableSyncPayload> =
            CustomPacketPayload.Type(Identifier.fromNamespaceAndPath("graft", "cable_sync"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, CableSyncPayload> =
            StreamCodec.of(
                { buffer, payload ->
                    buffer.writeBlockPos(payload.pos)
                    buffer.writeVarInt(payload.lanes)
                    payload.arms.forEach { buffer.writeVarInt(it) }
                    buffer.writeVarInt(payload.camouflageId)
                },
                { buffer ->
                    val pos = buffer.readBlockPos()
                    val lanes = buffer.readVarInt()
                    val arms = IntArray(CableLane.entries.size) { buffer.readVarInt() }
                    val camouflageId = buffer.readVarInt()
                    CableSyncPayload(pos, lanes, arms, camouflageId)
                },
            )
    }
}
