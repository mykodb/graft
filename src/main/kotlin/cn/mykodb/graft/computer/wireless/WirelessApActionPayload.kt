package cn.mykodb.graft.computer.wireless

import cn.mykodb.graft.Graft
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

/**
 * 客户端 → 服务端：AP 界面上的一个动作。
 *
 * 策略开关和逐条请求共用一个包：[action] 决定做什么，[client] 只在
 * approve/deny/kick 时用（直接带 UUID，不按序号，避免请求过期后批错人）。
 */
data class WirelessApActionPayload(
    val containerId: Int,
    val action: String,
    val client: String = "",
) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        const val ACTION_AUTO_APPROVE = "auto"
        const val ACTION_ALLOW_READ = "read"
        const val ACTION_ALLOW_WRITE = "write"
        const val ACTION_ALLOW_STORAGE = "storage"
        const val ACTION_MAX_CLIENTS = "capacity"
        const val ACTION_APPROVE = "approve"
        const val ACTION_DENY = "deny"
        const val ACTION_KICK = "kick"
        const val ACTION_APPROVE_ALL = "approveAll"
        const val ACTION_DENY_ALL = "denyAll"

        val TYPE: CustomPacketPayload.Type<WirelessApActionPayload> =
            CustomPacketPayload.Type(Identifier.fromNamespaceAndPath(Graft.MOD_ID, "ap_action"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, WirelessApActionPayload> =
            StreamCodec.composite(
                ByteBufCodecs.VAR_INT,
                WirelessApActionPayload::containerId,
                ByteBufCodecs.STRING_UTF8,
                WirelessApActionPayload::action,
                ByteBufCodecs.STRING_UTF8,
                WirelessApActionPayload::client,
                ::WirelessApActionPayload,
            )
    }
}