package cn.mykodb.graft.computer

import cn.mykodb.graft.Graft
import cn.mykodb.graft.computer.terminal.TerminalRequest
import cn.mykodb.graft.computer.terminal.TerminalView
import net.minecraft.core.BlockPos
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

private inline fun <reified T : CustomPacketPayload> type(path: String): CustomPacketPayload.Type<T> =
    CustomPacketPayload.Type(Identifier.fromNamespaceAndPath(Graft.MOD_ID, path))

/** 服务端 -> 客户端：终端视图 + 计算机自己的状态（电量/文件/脚本信息）。 */
data class ComputerTerminalPayload(
    val pos: BlockPos,
    /** 开机入口文件名。 */
    val entry: String,
    /** 换行分隔的文件列表。 */
    val files: String,
    /** 当前电量与容量（FE）。 */
    val power: Int,
    val capacity: Int,
    val status: String,
    val editor: Boolean,
    /** 终端那一屏：抽离终端后这一段会独立成自己的包。 */
    val view: TerminalView,
    /** true = 玩家主动打开界面（客户端据此新建界面）；false = 轮询响应（界面不在就丢弃）。 */
    val open: Boolean = false,
) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE = type<ComputerTerminalPayload>("computer_terminal")

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, ComputerTerminalPayload> =
            StreamCodec.of(
                { buffer, value ->
                    BlockPos.STREAM_CODEC.encode(buffer, value.pos)
                    ByteBufCodecs.STRING_UTF8.encode(buffer, value.entry)
                    ByteBufCodecs.STRING_UTF8.encode(buffer, value.files)
                    ByteBufCodecs.VAR_INT.encode(buffer, value.power)
                    ByteBufCodecs.VAR_INT.encode(buffer, value.capacity)
                    ByteBufCodecs.STRING_UTF8.encode(buffer, value.status)
                    ByteBufCodecs.BOOL.encode(buffer, value.editor)
                    ByteBufCodecs.BOOL.encode(buffer, value.open)
                    encodeView(buffer, value.view)
                },
                { buffer ->
                    ComputerTerminalPayload(
                        pos = BlockPos.STREAM_CODEC.decode(buffer),
                        entry = ByteBufCodecs.STRING_UTF8.decode(buffer),
                        files = ByteBufCodecs.STRING_UTF8.decode(buffer),
                        power = ByteBufCodecs.VAR_INT.decode(buffer),
                        capacity = ByteBufCodecs.VAR_INT.decode(buffer),
                        status = ByteBufCodecs.STRING_UTF8.decode(buffer),
                        editor = ByteBufCodecs.BOOL.decode(buffer),
                        open = ByteBufCodecs.BOOL.decode(buffer),
                        view = decodeView(buffer),
                    )
                },
            )

        private fun encodeView(buffer: RegistryFriendlyByteBuf, view: TerminalView) {
            ByteBufCodecs.BOOL.encode(buffer, view.enabled)
            ByteBufCodecs.STRING_UTF8.encode(buffer, view.output)
            ByteBufCodecs.VAR_INT.encode(buffer, view.mode)
            ByteBufCodecs.BOOL.encode(buffer, view.replay)
            ByteBufCodecs.VAR_INT.encode(buffer, view.topLine)
            ByteBufCodecs.VAR_INT.encode(buffer, view.maxTop)
            ByteBufCodecs.VAR_INT.encode(buffer, view.minTop)
            ByteBufCodecs.VAR_INT.encode(buffer, view.cursorRow)
            ByteBufCodecs.VAR_INT.encode(buffer, view.cursorCol)
            ByteBufCodecs.BOOL.encode(buffer, view.cursorVisible)
            ByteBufCodecs.VAR_INT.encode(buffer, view.cursorShape)
            ByteBufCodecs.STRING_UTF8.encode(buffer, view.title)
            ByteBufCodecs.STRING_UTF8.encode(buffer, view.prompts)
            ByteBufCodecs.STRING_UTF8.encode(buffer, view.session)
            ByteBufCodecs.STRING_UTF8.encode(buffer, view.sessionCwd)
            ByteBufCodecs.VAR_INT.encode(buffer, view.cols)
            ByteBufCodecs.VAR_INT.encode(buffer, view.rows)
            ByteBufCodecs.BOOL.encode(buffer, view.mouse)
            ByteBufCodecs.BOOL.encode(buffer, view.mouseSgr)
            ByteBufCodecs.BOOL.encode(buffer, view.bracketedPaste)
            ByteBufCodecs.BOOL.encode(buffer, view.foregroundProgram)
        }

        private fun decodeView(buffer: RegistryFriendlyByteBuf): TerminalView = TerminalView(
            enabled = ByteBufCodecs.BOOL.decode(buffer),
            output = ByteBufCodecs.STRING_UTF8.decode(buffer),
            mode = ByteBufCodecs.VAR_INT.decode(buffer),
            replay = ByteBufCodecs.BOOL.decode(buffer),
            topLine = ByteBufCodecs.VAR_INT.decode(buffer),
            maxTop = ByteBufCodecs.VAR_INT.decode(buffer),
            minTop = ByteBufCodecs.VAR_INT.decode(buffer),
            cursorRow = ByteBufCodecs.VAR_INT.decode(buffer),
            cursorCol = ByteBufCodecs.VAR_INT.decode(buffer),
            cursorVisible = ByteBufCodecs.BOOL.decode(buffer),
            cursorShape = ByteBufCodecs.VAR_INT.decode(buffer),
            title = ByteBufCodecs.STRING_UTF8.decode(buffer),
            prompts = ByteBufCodecs.STRING_UTF8.decode(buffer),
            session = ByteBufCodecs.STRING_UTF8.decode(buffer),
            sessionCwd = ByteBufCodecs.STRING_UTF8.decode(buffer),
            cols = ByteBufCodecs.VAR_INT.decode(buffer),
            rows = ByteBufCodecs.VAR_INT.decode(buffer),
            mouse = ByteBufCodecs.BOOL.decode(buffer),
            mouseSgr = ByteBufCodecs.BOOL.decode(buffer),
            bracketedPaste = ByteBufCodecs.BOOL.decode(buffer),
            foregroundProgram = ByteBufCodecs.BOOL.decode(buffer),
        )
    }
}

/** 客户端 -> 服务端：请求刷新（谁在看 → pos；看哪一屏 → [TerminalRequest]）。 */
data class ComputerTerminalRequestPayload(
    val pos: BlockPos,
    val request: TerminalRequest = TerminalRequest(),
) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE = type<ComputerTerminalRequestPayload>("computer_terminal_request")

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, ComputerTerminalRequestPayload> =
            StreamCodec.of(
                { buffer, value ->
                    BlockPos.STREAM_CODEC.encode(buffer, value.pos)
                    ByteBufCodecs.VAR_INT.encode(buffer, value.request.topLine)
                    ByteBufCodecs.BOOL.encode(buffer, value.request.replay)
                    ByteBufCodecs.VAR_INT.encode(buffer, value.request.action)
                },
                { buffer ->
                    ComputerTerminalRequestPayload(
                        pos = BlockPos.STREAM_CODEC.decode(buffer),
                        request = TerminalRequest(
                            topLine = ByteBufCodecs.VAR_INT.decode(buffer),
                            replay = ByteBufCodecs.BOOL.decode(buffer),
                            action = ByteBufCodecs.VAR_INT.decode(buffer),
                        ),
                    )
                },
            )
    }
}

/** 服务端 -> 客户端：剪贴板操作（mode 0 = 写入，1 = 查询当前内容）。 */
data class ComputerClipboardPayload(
    val pos: BlockPos,
    val mode: Int,
    val text: String,
) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE = type<ComputerClipboardPayload>("computer_clipboard")

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, ComputerClipboardPayload> =
            StreamCodec.composite(
                BlockPos.STREAM_CODEC, ComputerClipboardPayload::pos,
                ByteBufCodecs.VAR_INT, ComputerClipboardPayload::mode,
                ByteBufCodecs.STRING_UTF8, ComputerClipboardPayload::text,
                ::ComputerClipboardPayload,
            )
    }
}

/** 客户端 -> 服务端：剪贴板查询结果（OSC 52 查询的回复）。 */
data class ComputerClipboardReplyPayload(
    val pos: BlockPos,
    val text: String,
) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE = type<ComputerClipboardReplyPayload>("computer_clipboard_reply")

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, ComputerClipboardReplyPayload> =
            StreamCodec.composite(
                BlockPos.STREAM_CODEC, ComputerClipboardReplyPayload::pos,
                ByteBufCodecs.STRING_UTF8, ComputerClipboardReplyPayload::text,
                ::ComputerClipboardReplyPayload,
            )
    }
}

/** 客户端 -> 服务端：终端的原始输入字节（键盘/鼠标/粘贴都在里面）。 */
data class ComputerInputPayload(
    val pos: BlockPos,
    val bytes: String,
) : CustomPacketPayload {

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE = type<ComputerInputPayload>("computer_input")

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, ComputerInputPayload> =
            StreamCodec.composite(
                BlockPos.STREAM_CODEC, ComputerInputPayload::pos,
                ByteBufCodecs.STRING_UTF8, ComputerInputPayload::bytes,
                ::ComputerInputPayload,
            )
    }
}
