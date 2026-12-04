package cn.mykodb.graft.computer.wireless

import cn.mykodb.graft.Graft
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

/** 服务端 → 客户端：AP 状态变了，刷新开着的界面。 */
data class WirelessApSyncPayload(
    val containerId: Int,
    val view: WirelessApView,
) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<WirelessApSyncPayload> =
            CustomPacketPayload.Type(Identifier.fromNamespaceAndPath(Graft.MOD_ID, "ap_sync"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, WirelessApSyncPayload> =
            StreamCodec.composite(
                ByteBufCodecs.VAR_INT,
                WirelessApSyncPayload::containerId,
                StreamCodec.of(
                    { buffer, view -> view.write(buffer) },
                    { buffer -> WirelessApView.read(buffer) },
                ),
                WirelessApSyncPayload::view,
                ::WirelessApSyncPayload,
            )
    }
}