package cn.mykodb.graft.computer.perm

import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerData
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.inventory.SimpleContainerData
import java.util.UUID

/** 可读写归属的方块实体（菜单通过它改 public/private）。 */
interface OwnershipHolder {
    fun ownership(): Ownership
    fun applyOwnership(ownership: Ownership)
}

/**
 * 归属菜单基类：只提供"公开/私有"这一个开关。
 *
 * 其他设备菜单继承它，就能共用这个开关（数据槽 + 按钮点击）。
 */
abstract class OwnershipMenu(
    menuType: MenuType<*>,
    windowId: Int,
    private val holder: OwnershipHolder?,
    protected val actor: UUID?,
) : AbstractContainerMenu(menuType, windowId) {

    /** 数据槽：0 = 是否公开，1 = 当前玩家能否编辑（同步给客户端）。 */
    private val data: ContainerData = SimpleContainerData(2).apply {
        val current = holder?.ownership()
        set(0, if (current?.isPublic != false) 1 else 0)
        val editable = current == null || current.owner == null || current.owner == actor
        set(1, if (editable) 1 else 0)
    }

    init {
        addDataSlots(data)
    }

    /** 当前是否公开（同步给客户端）。 */
    fun isPublic(): Boolean = data.get(0) == 1

    /** 能不能改归属：客户端也用这个（读同步过来的数据槽）。 */
    fun canEdit(): Boolean = data.get(1) == 1

    override fun clickMenuButton(player: Player, id: Int): Boolean {
        if (id != BUTTON_TOGGLE_PUBLIC) return false
        val current = holder?.ownership() ?: return false
        if (!canEdit()) return false
        val next = current.toggled()
        holder.applyOwnership(next)
        data.set(0, if (next.isPublic) 1 else 0)
        broadcastChanges()
        return true
    }

    companion object {
        const val BUTTON_TOGGLE_PUBLIC = 0
    }
}
