package cn.mykodb.graft.computer.drive

import cn.mykodb.graft.registry.ModMenus
import net.minecraft.world.Container
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** 硬盘库界面：8 个硬盘槽 + 玩家背包。 */
class DriveBankMenu(
    windowId: Int,
    val container: Container,
    inventory: Inventory,
    holder: cn.mykodb.graft.computer.perm.OwnershipHolder? = null,
    actor: java.util.UUID? = null,
) : cn.mykodb.graft.computer.perm.OwnershipMenu(
    ModMenus.DRIVE_BANK.get(),
    windowId,
    holder,
    actor,
) {

    init {
        for (i in 0 until SLOTS) {
            addSlot(object : Slot(container, i, SLOT_X + (i % 4) * 18, SLOT_Y + (i / 4) * 18) {
                override fun mayPlace(stack: ItemStack): Boolean = stack.item is DriveItem
                override fun getMaxStackSize(): Int = 1
                override fun getMaxStackSize(stack: ItemStack): Int = 1
            })
        }
        for (row in 0 until 3) {
            for (col in 0 until 9) {
                addSlot(Slot(inventory, 9 + row * 9 + col, 8 + col * 18, INV_Y + row * 18))
            }
        }
        for (col in 0 until 9) {
            addSlot(Slot(inventory, col, 8 + col * 18, INV_Y + 58))
        }
    }

    override fun stillValid(player: Player): Boolean = container.stillValid(player)

    override fun quickMoveStack(player: Player, index: Int): ItemStack {
        val slot = slots.getOrNull(index) ?: return ItemStack.EMPTY
        if (!slot.hasItem()) return ItemStack.EMPTY
        val stack = slot.item
        val original = stack.copy()
        if (index < SLOTS) {
            if (!moveItemStackTo(stack, SLOTS, SLOTS + 27, false) &&
                !moveItemStackTo(stack, SLOTS + 27, slots.size, false)
            ) return ItemStack.EMPTY
        } else {
            var placed = false
            for (i in 0 until SLOTS) {
                if (stack.isEmpty) break
                val target = slots[i]
                if (target.hasItem() || !target.mayPlace(stack)) continue
                val count = minOf(stack.count, target.getMaxStackSize(stack))
                target.setByPlayer(stack.copyWithCount(count))
                stack.shrink(count)
                placed = true
            }
            if (!placed) return ItemStack.EMPTY
        }
        if (stack.isEmpty) slot.setByPlayer(ItemStack.EMPTY) else slot.setChanged()
        return original
    }

    companion object {
        const val SLOTS = 8
        const val WIDTH = 176
        const val HEIGHT = 166
        /** 4 列居中：(176 - 4×18) / 2 = 52。 */
        const val SLOT_X = 52
        const val SLOT_Y = 26
        const val INV_Y = 84
    }
}
