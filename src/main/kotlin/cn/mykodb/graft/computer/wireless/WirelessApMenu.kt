package cn.mykodb.graft.computer.wireless

import cn.mykodb.graft.computer.perm.OwnershipMenu
import cn.mykodb.graft.registry.ModMenus
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.neoforged.neoforge.network.PacketDistributor
import java.util.UUID

/**
 * 无线 AP 配置界面。
 *
 * 没有槽位：只有一排策略开关和"待批准"列表，全部靠 [WirelessApView] 下发 +
 * [WirelessApActionPayload] 回传。服务端每次变更后主动推一份新状态，
 * 所以多个玩家同时开着界面也能保持一致。
 */
class WirelessApMenu(
    windowId: Int,
    /** 服务端才有；客户端从包里读 [view]。 */
    private val ap: WirelessApBlockEntity?,
    view: WirelessApView,
    actor: UUID? = null,
) : OwnershipMenu(ModMenus.WIRELESS_AP.get(), windowId, ap, actor) {

    var view: WirelessApView = view
        private set

    init {
        if (ap != null) OPEN.add(this)
    }

    /** 服务端：执行一个界面动作。 */
    fun applyAction(action: String, client: String): Boolean {
        val ap = ap ?: return false
        if (!canConfigure(ap)) return false
        val target = runCatching { UUID.fromString(client) }.getOrNull()
        val handled = when (action) {
            WirelessApActionPayload.ACTION_AUTO_APPROVE -> {
                ap.setAutoApprove(!ap.autoApprove)
                true
            }
            WirelessApActionPayload.ACTION_ALLOW_READ -> {
                ap.setPolicy(!ap.allowRead, ap.allowWrite, ap.allowStorage)
                true
            }
            WirelessApActionPayload.ACTION_ALLOW_WRITE -> {
                ap.setPolicy(ap.allowRead, !ap.allowWrite, ap.allowStorage)
                true
            }
            WirelessApActionPayload.ACTION_ALLOW_STORAGE -> {
                ap.setPolicy(ap.allowRead, ap.allowWrite, !ap.allowStorage)
                true
            }
            WirelessApActionPayload.ACTION_MAX_CLIENTS -> {
                ap.setMaxClients(nextCapacity(ap.maxClients))
                true
            }
            WirelessApActionPayload.ACTION_APPROVE -> target != null && ap.approve(target)
            WirelessApActionPayload.ACTION_DENY -> {
                if (target != null) ap.deny(target)
                target != null
            }
            WirelessApActionPayload.ACTION_KICK -> {
                if (target != null) ap.kick(target)
                target != null
            }
            WirelessApActionPayload.ACTION_APPROVE_ALL -> {
                val ids = ap.pendingIds()
                ids.forEach { ap.approve(it) }
                ids.isNotEmpty()
            }
            WirelessApActionPayload.ACTION_DENY_ALL -> {
                val ids = ap.pendingIds()
                ids.forEach { ap.deny(it) }
                ids.isNotEmpty()
            }
            else -> false
        }
        // 一次动作后统一推新状态，不靠客户端自己猜
        if (handled) broadcast(ap) else refresh(ap)
        return handled
    }

    fun update(next: WirelessApView) {
        view = next
    }

    override fun stillValid(player: Player): Boolean =
        if (player.level().isClientSide) true else ap != null && !ap.isRemoved && ap.level != null

    override fun quickMoveStack(player: Player, index: Int): ItemStack = ItemStack.EMPTY

    override fun removed(player: Player) {
        OPEN.remove(this)
        super.removed(player)
    }

    private fun canConfigure(ap: WirelessApBlockEntity): Boolean {
        val own = ap.ownership
        return own.owner == null || own.owner == actor
    }

    companion object {
        const val WIDTH = 176
        const val HEIGHT = 166

        /** 开着界面的菜单（服务端线程读写）。 */
        private val OPEN: MutableSet<WirelessApMenu> =
            java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

        /** 有没有人正开着这个 AP 的界面。 */
        fun isWatching(ap: WirelessApBlockEntity): Boolean = OPEN.any { it.ap === ap }

        /** 状态变了：刷新所有开着该 AP 界面的玩家。 */
        fun broadcast(ap: WirelessApBlockEntity) {
            val server = ap.level?.server ?: return
            for (menu in OPEN.toList()) {
                if (menu.ap !== ap) continue
                val player = menu.actor?.let { server.playerList.getPlayer(it) }
                if (player !is ServerPlayer) continue
                val next = ap.viewFor(menu.actor)
                menu.view = next
                PacketDistributor.sendToPlayer(player, WirelessApSyncPayload(menu.containerId, next))
            }
        }

        /** 只刷新（不改状态时用，比如动作被拒绝也要让界面回到真实值）。 */
        fun refresh(ap: WirelessApBlockEntity) = broadcast(ap)

        private fun nextCapacity(current: Int): Int {
            val steps = listOf(1, 2, 4, 8, 16, 32, 64)
            return steps.firstOrNull { it > current } ?: steps.first()
        }
    }
}
