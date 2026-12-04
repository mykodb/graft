package cn.mykodb.graft.network

import cn.mykodb.graft.client.CablePlacerScreen
import cn.mykodb.graft.client.ComputerScreen
import cn.mykodb.graft.computer.cable.CableBlockEntity
import cn.mykodb.graft.computer.cable.CablePlacerItem
import cn.mykodb.graft.computer.cable.CableRequestPayload
import cn.mykodb.graft.computer.cable.CableSyncCache
import cn.mykodb.graft.computer.cable.OpenPlacerScreenPayload
import cn.mykodb.graft.computer.cable.PlacerConfigPayload
import cn.mykodb.graft.computer.cable.CableSyncPayload
import cn.mykodb.graft.computer.ComputerBlockEntity
import cn.mykodb.graft.computer.ComputerClipboardPayload
import cn.mykodb.graft.computer.ComputerClipboardReplyPayload
import cn.mykodb.graft.computer.ComputerInputPayload
import cn.mykodb.graft.computer.ComputerTerminalPayload
import cn.mykodb.graft.computer.ComputerTerminalRequestPayload
import cn.mykodb.graft.computer.terminal.TerminalRequest
import cn.mykodb.graft.computer.drive.DriveRepository
import cn.mykodb.graft.computer.drive.WriteResult
import cn.mykodb.graft.scratch.ScratchCardClaimPayload
import cn.mykodb.graft.registry.ModDataComponents
import cn.mykodb.graft.scratch.ScratchCardMenu
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.block.Block
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.client.network.ClientPacketDistributor
import net.neoforged.neoforge.network.PacketDistributor
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent
import net.neoforged.neoforge.network.handling.IPayloadContext
import org.slf4j.LoggerFactory

/** 模组自定义网络包注册。 */
object ModPayloads {

    private val LOGGER = LoggerFactory.getLogger("graft-computer")

    fun register(event: RegisterPayloadHandlersEvent) {
        val registrar = event.registrar("1")

        registrar.playToServer(
            CableRequestPayload.TYPE,
            CableRequestPayload.STREAM_CODEC,
        ) { payload, context -> onCableRequest(payload, context) }

        registrar.playToClient(
            OpenPlacerScreenPayload.TYPE,
            OpenPlacerScreenPayload.STREAM_CODEC,
        ) { payload, context -> onOpenPlacer(payload, context) }

        // 终端只有这一条输入通道：客户端把按键/鼠标/粘贴都编码成字节发过来
        registrar.playToServer(
            ComputerInputPayload.TYPE,
            ComputerInputPayload.STREAM_CODEC,
        ) { payload, context -> onComputerInput(payload, context) }


        registrar.playToServer(
            PlacerConfigPayload.TYPE,
            PlacerConfigPayload.STREAM_CODEC,
        ) { payload, context -> onPlacerConfig(payload, context) }

        registrar.playToClient(
            cn.mykodb.graft.computer.ComputerSequencePayload.TYPE,
            cn.mykodb.graft.computer.ComputerSequencePayload.STREAM_CODEC,
        ) { payload, context -> onSequence(payload, context) }

        registrar.playToClient(
            cn.mykodb.graft.computer.ComputerTonePayload.TYPE,
            cn.mykodb.graft.computer.ComputerTonePayload.STREAM_CODEC,
        ) { payload, context -> onTone(payload, context) }

        registrar.playToClient(
            CableSyncPayload.TYPE,
            CableSyncPayload.STREAM_CODEC,
        ) { payload, context -> onCableSync(payload, context) }

        registrar.playToClient(
            ComputerTerminalPayload.TYPE,
            ComputerTerminalPayload.STREAM_CODEC,
        ) { payload, context -> onComputerTerminal(payload, context) }



        registrar.playToClient(
            ComputerClipboardPayload.TYPE,
            ComputerClipboardPayload.STREAM_CODEC,
        ) { payload, context -> onClipboard(payload, context) }

        registrar.playToServer(
            ComputerClipboardReplyPayload.TYPE,
            ComputerClipboardReplyPayload.STREAM_CODEC,
        ) { payload, context -> onClipboardReply(payload, context) }

        registrar.playToServer(
            ComputerTerminalRequestPayload.TYPE,
            ComputerTerminalRequestPayload.STREAM_CODEC,
        ) { payload, context -> onTerminalRequest(payload, context) }



        registrar.playToServer(
            ScratchCardClaimPayload.TYPE,
            ScratchCardClaimPayload.STREAM_CODEC,
        ) { payload, context -> onClaim(payload, context) }

        // 无线 AP 界面：动作回传 + 状态下发
        registrar.playToServer(
            cn.mykodb.graft.computer.wireless.WirelessApActionPayload.TYPE,
            cn.mykodb.graft.computer.wireless.WirelessApActionPayload.STREAM_CODEC,
        ) { payload, context -> onApAction(payload, context) }

        registrar.playToClient(
            cn.mykodb.graft.computer.wireless.WirelessApSyncPayload.TYPE,
            cn.mykodb.graft.computer.wireless.WirelessApSyncPayload.STREAM_CODEC,
        ) { payload, context -> onApSync(payload, context) }
    }

    // ---------------------------------------------------------------- 客户端

    private fun onOpenPlacer(payload: OpenPlacerScreenPayload, context: IPayloadContext) {
        context.enqueueWork {
            Minecraft.getInstance().setScreen(CablePlacerScreen(payload.lanes, payload.path))
        }
    }

    private fun onComputerInput(payload: ComputerInputPayload, context: IPayloadContext) {
        context.enqueueWork {
            val player = context.player()
            val be = computerAt(player, payload.pos) ?: return@enqueueWork
            be.noteActiveOperator(player.uuid)
            be.feedInput(payload.bytes.take(MAX_INPUT_CHARS))
        }
    }

    private fun onPlacerConfig(payload: PlacerConfigPayload, context: IPayloadContext) {
        context.enqueueWork {
            val player = context.player() as? ServerPlayer ?: return@enqueueWork
            val stack = player.mainHandItem
            if (stack.item is CablePlacerItem) {
                stack.set(ModDataComponents.PLACER_LANES, payload.lanes)
                stack.set(ModDataComponents.PLACER_PATH, payload.path)
            }
        }
    }

    private fun onCableRequest(payload: CableRequestPayload, context: IPayloadContext) {
        context.enqueueWork {
            val player = context.player() as? ServerPlayer ?: return@enqueueWork
            val be = player.level().getBlockEntity(payload.pos) as? CableBlockEntity ?: return@enqueueWork
            val state = be.camouflageState()
            val camouflage = if (state != null) Block.BLOCK_STATE_REGISTRY.getId(state) else 0
            PacketDistributor.sendToPlayer(
                player,
                CableSyncPayload(be.blockPos, be.lanesMask(), be.armsCopy(), camouflage),
            )
        }
    }

    private fun onCableSync(payload: CableSyncPayload, context: IPayloadContext) {
        context.enqueueWork {
            val level = Minecraft.getInstance().level ?: return@enqueueWork
            val be = level.getBlockEntity(payload.pos) as? CableBlockEntity
            if (be != null) {
                be.applySync(payload.lanes, payload.arms, payload.camouflageId)
                Minecraft.getInstance().levelRenderer.setSectionDirtyWithNeighbors(
                    payload.pos.x shr 4, payload.pos.y shr 4, payload.pos.z shr 4,
                )
            } else {
                CableSyncCache.put(payload)
            }
        }
    }

    private fun onSequence(payload: cn.mykodb.graft.computer.ComputerSequencePayload, context: IPayloadContext) {
        context.enqueueWork {
            val pos = payload.pos
            cn.mykodb.graft.client.ToneSequencer.play(
                pos.x + 0.5, pos.y + 0.5, pos.z + 0.5,
                payload.notes, payload.volume, payload.cues,
            )
        }
    }

    private fun onTone(payload: cn.mykodb.graft.computer.ComputerTonePayload, context: IPayloadContext) {
        context.enqueueWork {
            val pos = payload.pos
            cn.mykodb.graft.client.ToneSynth.play(
                pos.x + 0.5, pos.y + 0.5, pos.z + 0.5,
                payload.freq, payload.millis, payload.volume, payload.wave,
            )
        }
    }

    private fun onComputerTerminal(payload: ComputerTerminalPayload, context: IPayloadContext) {
        context.enqueueWork {
            val current = Minecraft.getInstance().screen
            if (current is ComputerScreen && current.matches(payload.pos)) {
                current.update(payload)
            } else if (!payload.open) {
                // 轮询响应：界面已经关了就别再打开（只有玩家主动打开才带 open=true）
                return@enqueueWork
            } else {
                val view = payload.view
                Minecraft.getInstance().setScreen(
                    ComputerScreen(
                        payload.pos, payload.entry, view.output, parseFiles(payload.files),
                        payload.power, payload.capacity, payload.status, payload.editor,
                        view.cursorRow, view.cursorCol, view.cursorVisible, view.cols, view.rows,
                        view.enabled,
                    ),
                )
            }
        }
    }

    /** 服务端要求写/读剪贴板：客户端照做，查询结果再回传。 */
    private fun onClipboard(payload: ComputerClipboardPayload, context: IPayloadContext) {
        context.enqueueWork {
            val handler = Minecraft.getInstance().keyboardHandler
            when (payload.mode) {
                0 -> handler.setClipboard(payload.text)
                1 -> ClientPacketDistributor.sendToServer(
                    ComputerClipboardReplyPayload(payload.pos, handler.clipboard.take(MAX_INPUT_CHARS)),
                )
            }
        }
    }

    /** 客户端回传的剪贴板内容 → 交给终端按 OSC 52 回给程序。 */
    private fun onClipboardReply(payload: ComputerClipboardReplyPayload, context: IPayloadContext) {
        context.enqueueWork {
            val player = context.player()
            val be = computerAt(player, payload.pos) ?: return@enqueueWork
            be.feedClipboardReply(payload.text)
        }
    }

    private fun parseFiles(joined: String): List<String> = joined.split('\n').filter { it.isNotBlank() }

    /** 单包输入上限，防止客户端塞超大文本。 */
    private const val MAX_INPUT_CHARS = 8192

    // ---------------------------------------------------------------- 服务端

    private val lastRefresh = java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>()

    private fun onTerminalRequest(payload: ComputerTerminalRequestPayload, context: IPayloadContext) {
        context.enqueueWork {
            val player = context.player()
            // 动作类请求（终止/重启/关机）不走刷新限流
            if (payload.request.action != TerminalRequest.ACTION_VIEW) {
                val target = computerAt(player, payload.pos) ?: return@enqueueWork
                when (payload.request.action) {
                    TerminalRequest.ACTION_TERMINATE -> target.terminateProgram()
                    TerminalRequest.ACTION_REBOOT -> target.reboot()
                    TerminalRequest.ACTION_SHUTDOWN -> target.shutdown()
                    TerminalRequest.ACTION_LEAVE -> target.clearViewer()
                }
                return@enqueueWork
            }
            // 简易限流：同一玩家 40ms 内只处理一次，防止刷包（约 25Hz，保持输入跟手）
            val now = System.currentTimeMillis()
            val last = lastRefresh[player.uuid] ?: 0L
            if (now - last < 40L) return@enqueueWork
            lastRefresh[player.uuid] = now

            val be = computerAt(player, payload.pos) ?: return@enqueueWork
            if (player is ServerPlayer) {
                be.setViewer(player.uuid)
                PacketDistributor.sendToPlayer(player, be.terminalPayload(payload.request.topLine))
            }
        }
    }





    private fun computerAt(player: Player, pos: BlockPos): ComputerBlockEntity? {
        if (player.distanceToSqr(Vec3.atCenterOf(pos)) > 64.0) return null
        return player.level().getBlockEntity(pos) as? ComputerBlockEntity
    }


    // ---------------------------------------------------------------- 刮刮乐

    /** 客户端刮开达到阈值后请求发奖。 */
    private fun onClaim(payload: ScratchCardClaimPayload, context: IPayloadContext) {
        context.enqueueWork {
            val player = context.player()
            val menu = player.containerMenu
            if (menu is ScratchCardMenu && menu.containerId == payload.containerId) {
                menu.claim(player)
            }
        }
    }

    // ---------------------------------------------------------------- 无线 AP

    /** 界面上的一个动作（策略开关 / 批准 / 拒绝 / 踢人）。 */
    private fun onApAction(
        payload: cn.mykodb.graft.computer.wireless.WirelessApActionPayload,
        context: IPayloadContext,
    ) {
        context.enqueueWork {
            val player = context.player()
            val menu = player.containerMenu
            if (menu is cn.mykodb.graft.computer.wireless.WirelessApMenu &&
                menu.containerId == payload.containerId
            ) {
                menu.applyAction(payload.action, payload.client)
            }
        }
    }

    /** 服务端推来的新状态：只刷新同一扇窗。 */
    private fun onApSync(
        payload: cn.mykodb.graft.computer.wireless.WirelessApSyncPayload,
        context: IPayloadContext,
    ) {
        context.enqueueWork {
            val screen = Minecraft.getInstance().screen
            if (screen is cn.mykodb.graft.client.WirelessApScreen && screen.containerId() == payload.containerId) {
                screen.update(payload.view)
            }
        }
    }
}