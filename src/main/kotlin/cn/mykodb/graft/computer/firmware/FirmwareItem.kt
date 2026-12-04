package cn.mykodb.graft.computer.firmware

import cn.mykodb.graft.registry.ModDataComponents
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack

/**
 * 固件物品：里面装着 [FirmwareContent]（只读）。
 *
 * 只读的意思是：玩家不能编辑它，只能**烧录**出一块新的（见烧录台）。
 */
class FirmwareItem(properties: Properties) : Item(properties) {

    companion object {
        /** 从物品读固件内容；没有/损坏 → null。 */
        fun content(stack: ItemStack): FirmwareContent? =
            stack.get(ModDataComponents.FIRMWARE.get())?.let { FirmwareContent.decode(it) }

        /** 把固件内容写进物品（烧录产物 / 测试用）。 */
        fun write(stack: ItemStack, content: FirmwareContent) {
            stack.set(ModDataComponents.FIRMWARE.get(), content.encode())
        }

        fun of(content: FirmwareContent): ItemStack {
            val stack = ItemStack(cn.mykodb.graft.registry.ModItems.FIRMWARE.get())
            write(stack, content)
            return stack
        }

        /** 物品 → ROM 视图；不是固件/内容损坏 → null（**没有固件就开不了机**）。 */
        fun viewOf(stack: ItemStack): FirmwareView? {
            if (stack.item !is FirmwareItem) return null
            val content = content(stack) ?: return null
            return FirmwareView(content)
        }

        /** 出厂固件：把模组自带的 ROM 程序全打进去（创造栏/测试用）。 */
        fun defaultRom(): ItemStack = of(
            FirmwareContent(
                FirmwareRom.names.map { name ->
                    FirmwareContent.Entry.Builtin(name, "graft:" + name.removeSuffix(".lua"))
                },
            ),
        )
    }
}
