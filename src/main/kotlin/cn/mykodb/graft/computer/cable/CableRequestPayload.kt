package cn.mykodb.graft.computer.cable

import net.minecraft.core.BlockPos
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

/** 客户端向服务端请求某一格线缆的权威数据。 */
data class CableRequestPayload(val pos: BlockPos) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<CableRequestPayload> =
            CustomPacketPayload.Type(Identifier.fromNamespaceAndPath("graft", "cable_request"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, CableRequestPayload> = StreamCodec.composite(
            BlockPos.STREAM_CODEC, CableRequestPayload::pos,
            ::CableRequestPayload,
        )
    }
}
