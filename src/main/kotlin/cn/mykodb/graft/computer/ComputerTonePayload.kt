package cn.mykodb.graft.computer

import cn.mykodb.graft.Graft
import net.minecraft.core.BlockPos
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

/**
 * 服务端 → 客户端：实时合成一个音（不走音频文件）。
 *
 * 波形、频率、时长都是参数，客户端用 OpenAL 现算 PCM 播放；
 * 这样 MIDI 之类的序列只要拆成一串 tone 即可。
 */
data class ComputerTonePayload(
    val pos: BlockPos,
    /** 频率 Hz（0 = 静音/休止）。 */
    val freq: Float,
    /** 时长毫秒。 */
    val millis: Int,
    /** 0..1。 */
    val volume: Float,
    /** 0 = 正弦，1 = 方波，2 = 三角。 */
    val wave: Int = 0,
) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE = CustomPacketPayload.Type<ComputerTonePayload>(
            Identifier.fromNamespaceAndPath(Graft.MOD_ID, "computer_tone"),
        )

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, ComputerTonePayload> =
            StreamCodec.of(
                { buffer, value ->
                    BlockPos.STREAM_CODEC.encode(buffer, value.pos)
                    ByteBufCodecs.FLOAT.encode(buffer, value.freq)
                    ByteBufCodecs.VAR_INT.encode(buffer, value.millis)
                    ByteBufCodecs.FLOAT.encode(buffer, value.volume)
                    ByteBufCodecs.VAR_INT.encode(buffer, value.wave)
                },
                { buffer ->
                    ComputerTonePayload(
                        pos = BlockPos.STREAM_CODEC.decode(buffer),
                        freq = ByteBufCodecs.FLOAT.decode(buffer),
                        millis = ByteBufCodecs.VAR_INT.decode(buffer),
                        volume = ByteBufCodecs.FLOAT.decode(buffer),
                        wave = ByteBufCodecs.VAR_INT.decode(buffer),
                    )
                },
            )
    }
}
