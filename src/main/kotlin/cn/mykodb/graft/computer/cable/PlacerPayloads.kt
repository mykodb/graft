package cn.mykodb.graft.computer.cable

import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

/** 打开铺线工具设置界面（带当前配置）。 */
data class OpenPlacerScreenPayload(val lanes: Int, val path: Int) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<OpenPlacerScreenPayload> =
            CustomPacketPayload.Type(Identifier.fromNamespaceAndPath("graft", "open_placer_screen"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, OpenPlacerScreenPayload> =
            StreamCodec.composite(
                net.minecraft.network.codec.ByteBufCodecs.VAR_INT, OpenPlacerScreenPayload::lanes,
                net.minecraft.network.codec.ByteBufCodecs.VAR_INT, OpenPlacerScreenPayload::path,
                ::OpenPlacerScreenPayload,
            )
    }
}

/** 客户端保存铺线工具配置。 */
data class PlacerConfigPayload(val lanes: Int, val path: Int) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<PlacerConfigPayload> =
            CustomPacketPayload.Type(Identifier.fromNamespaceAndPath("graft", "placer_config"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, PlacerConfigPayload> =
            StreamCodec.composite(
                net.minecraft.network.codec.ByteBufCodecs.VAR_INT, PlacerConfigPayload::lanes,
                net.minecraft.network.codec.ByteBufCodecs.VAR_INT, PlacerConfigPayload::path,
                ::PlacerConfigPayload,
            )
    }
}
