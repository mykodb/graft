package cn.mykodb.graft.computer

import cn.mykodb.graft.Graft
import net.minecraft.core.BlockPos
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

/**
 * 服务端 → 客户端：一整段音符序列，由客户端按自己的音频时钟调度。
 *
 * 一次下发，避免逐音符走 tick（20Hz）带来的节奏量化误差。
 */
data class ComputerSequencePayload(
    val pos: BlockPos,
    /**
     * 每条：[startMs, lengthMs, freqHz, wave, volPct, env]。
     * freqHz=0 表示休止；volPct 0..100；env 0=无包络 1=打击 2=拨弦 3=铺底 4=持续。
     */
    val notes: List<IntArray>,
    val volume: Float,
    /** 原版/模组音效事件：[startMs, volPct, pitchPct, id]。 */
    val cues: List<Array<Any>> = emptyList(),
) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        const val MAX_NOTES = 4096

        val TYPE = CustomPacketPayload.Type<ComputerSequencePayload>(
            Identifier.fromNamespaceAndPath(Graft.MOD_ID, "computer_sequence"),
        )

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, ComputerSequencePayload> =
            StreamCodec.of(
                { buffer, value ->
                    BlockPos.STREAM_CODEC.encode(buffer, value.pos)
                    ByteBufCodecs.FLOAT.encode(buffer, value.volume)
                    ByteBufCodecs.VAR_INT.encode(buffer, value.notes.size)
                    for (note in value.notes) {
                        ByteBufCodecs.VAR_INT.encode(buffer, note[0])
                        ByteBufCodecs.VAR_INT.encode(buffer, note[1])
                        ByteBufCodecs.VAR_INT.encode(buffer, note[2])
                        ByteBufCodecs.VAR_INT.encode(buffer, note[3])
                        ByteBufCodecs.VAR_INT.encode(buffer, note[4])
                        ByteBufCodecs.VAR_INT.encode(buffer, note[5])
                    }
                    ByteBufCodecs.VAR_INT.encode(buffer, value.cues.size)
                    for (cue in value.cues) {
                        ByteBufCodecs.VAR_INT.encode(buffer, cue[0] as Int)
                        ByteBufCodecs.VAR_INT.encode(buffer, cue[1] as Int)
                        ByteBufCodecs.VAR_INT.encode(buffer, cue[2] as Int)
                        ByteBufCodecs.STRING_UTF8.encode(buffer, cue[3] as String)
                    }
                },
                { buffer ->
                    val pos = BlockPos.STREAM_CODEC.decode(buffer)
                    val volume = ByteBufCodecs.FLOAT.decode(buffer)
                    val count = ByteBufCodecs.VAR_INT.decode(buffer).coerceIn(0, MAX_NOTES)
                    val notes = ArrayList<IntArray>(count)
                    repeat(count) {
                        notes.add(
                            intArrayOf(
                                ByteBufCodecs.VAR_INT.decode(buffer),
                                ByteBufCodecs.VAR_INT.decode(buffer),
                                ByteBufCodecs.VAR_INT.decode(buffer),
                                ByteBufCodecs.VAR_INT.decode(buffer),
                                ByteBufCodecs.VAR_INT.decode(buffer),
                                ByteBufCodecs.VAR_INT.decode(buffer),
                            ),
                        )
                    }
                    val cueCount = ByteBufCodecs.VAR_INT.decode(buffer).coerceIn(0, MAX_NOTES)
                    val cues = ArrayList<Array<Any>>(cueCount)
                    repeat(cueCount) {
                        cues.add(
                            arrayOf(
                                ByteBufCodecs.VAR_INT.decode(buffer),
                                ByteBufCodecs.VAR_INT.decode(buffer),
                                ByteBufCodecs.VAR_INT.decode(buffer),
                                ByteBufCodecs.STRING_UTF8.decode(buffer),
                            ),
                        )
                    }
                    ComputerSequencePayload(pos, notes, volume, cues)
                },
            )
    }
}
