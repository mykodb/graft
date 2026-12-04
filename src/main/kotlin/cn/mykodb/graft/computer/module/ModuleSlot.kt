package cn.mykodb.graft.computer.module

import net.minecraft.world.Container
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** 带类型约束的槽位：只接受满足 [accepts] 的物品。 */
class ModuleSlot(
    container: Container,
    index: Int,
    x: Int,
    y: Int,
    private val accepts: (ItemStack) -> Boolean,
) : Slot(container, index, x, y) {

    override fun mayPlace(stack: ItemStack): Boolean = accepts(stack)

    override fun getMaxStackSize(): Int = 1

    /** 1.21+ 实际插入时用的是带 ItemStack 的版本。 */
    override fun getMaxStackSize(stack: ItemStack): Int = 1

    companion object {
        /** 只接受某一类模块。 */
        fun module(capability: String): (ItemStack) -> Boolean = { stack ->
            (stack.item as? ModuleItem)?.capability == capability
        }

        /** 只接受固件物品。 */
        val firmware: (ItemStack) -> Boolean = { stack ->
            stack.item is cn.mykodb.graft.computer.firmware.FirmwareItem
        }

        /** 只接受硬盘物品。 */
        val drive: (ItemStack) -> Boolean = { stack ->
            stack.item is cn.mykodb.graft.computer.drive.DriveItem
        }
    }
}
