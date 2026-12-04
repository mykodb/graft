package cn.mykodb.graft.computer.module

import cn.mykodb.graft.computer.ComputerBlockEntity
import cn.mykodb.graft.registry.ModMenus
import net.minecraft.world.Container
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.Slot
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.ItemStack

/** 计算机装配界面：5 个模块槽 + 玩家背包。 */
class ComputerModulesMenu(
    windowId: Int,
    val container: Container,
    inventory: Inventory,
    holder: cn.mykodb.graft.computer.perm.OwnershipHolder? = null,
    actor: java.util.UUID? = null,
) : cn.mykodb.graft.computer.perm.OwnershipMenu(
    ModMenus.COMPUTER_MODULES.get(),
    windowId,
    holder,
    actor,
) {

    init {
        // 每个槽限定类型：前五个是模块，最后一个放硬盘
        TYPES.forEachIndexed { index, type ->
            addSlot(ModuleSlot(container, index, SLOT_X + index * 18, SLOT_Y, ModuleSlot.module(type)))
        }
        addSlot(ModuleSlot(container, DRIVE_SLOT, SLOT_X + TYPES.size * 18, SLOT_Y, ModuleSlot.drive))
        addSlot(ModuleSlot(container, FIRMWARE_SLOT, SLOT_X + (TYPES.size + 1) * 18, SLOT_Y, ModuleSlot.firmware))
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

    /**
     * 快速转移（Shift+点击）：
     *  - 装配槽 → 背包
     *  - 背包 → 匹配类型的装配槽（模块按类别，硬盘槽只收硬盘）
     *  - 背包里的东西匹配不到装配槽时不动
     */
    override fun quickMoveStack(player: Player, index: Int): ItemStack {
        val slot = slots.getOrNull(index) ?: return ItemStack.EMPTY
        if (!slot.hasItem()) return ItemStack.EMPTY
        val stack = slot.item
        val original = stack.copy()

        if (index < SLOTS) {
            // 装配槽 → 背包：先主背包（左上→右下），再快捷栏
            if (!moveItemStackTo(stack, SLOTS, slots.size - 9, false) &&
                !moveItemStackTo(stack, slots.size - 9, slots.size, false)
            ) {
                return ItemStack.EMPTY
            }
        } else {
            // 背包 → 依次填满能收它的装配槽（每槽按上限，通常 1 个）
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
            // 匹配不到任何装配槽：什么都不做（不做背包内部换位）
            if (!placed) return ItemStack.EMPTY
        }

        if (stack.isEmpty) slot.setByPlayer(ItemStack.EMPTY) else slot.setChanged()
        return original
    }

    companion object {
        const val SLOTS = ComputerBlockEntity.MODULE_SLOTS

        /** 槽位顺序与允许的模块类别。 */
        val TYPES = listOf("cpu", "ram", "terminal", "audio", "net")

        /** 硬盘槽位置。 */
        const val DRIVE_SLOT = 5

        /** 固件槽位置（最后一格）。 */
        const val FIRMWARE_SLOT = 6
        /** 标准容器尺寸（和原版箱子一致），标签交给父类定位。 */
        const val WIDTH = 176
        const val HEIGHT = 166
        /** 装配槽整排居中：7 格 × 18 = 126，(176 - 126) / 2 = 25。 */
        const val SLOT_X = 25
        /** 标题(6..15) 与背包标签(72) 之间垂直居中。 */
        const val SLOT_Y = 38
        const val INV_Y = 84
    }
}
