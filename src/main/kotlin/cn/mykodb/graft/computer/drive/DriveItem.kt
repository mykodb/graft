package cn.mykodb.graft.computer.drive

import cn.mykodb.graft.registry.ModDataComponents
import cn.mykodb.graft.registry.ModItems
import net.minecraft.network.chat.Component
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import java.util.UUID

/**
 * 可拆卸硬盘。物品本身只带 `uuid / 档位 / 标签` 三个组件；
 * 内容在服务端的 [DriveStore] 里，客户端永远拿不到源码。
 */
class DriveItem(properties: Properties) : Item(properties) {

    fun tier(stack: ItemStack): DriveTier? =
        stack.get(ModDataComponents.DRIVE_TIER)?.let { name ->
            DriveTier.entries.firstOrNull { it.name == name }
        }

    fun driveId(stack: ItemStack): UUID? =
        stack.get(ModDataComponents.DRIVE_UUID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    fun label(stack: ItemStack): String = stack.get(ModDataComponents.DRIVE_LABEL).orEmpty()

    /** 悬浮提示里显示 UUID，方便区分盘/调试。 */
    override fun appendHoverText(
        stack: ItemStack,
        context: TooltipContext,
        display: net.minecraft.world.item.component.TooltipDisplay,
        tooltip: java.util.function.Consumer<Component>,
        flag: net.minecraft.world.item.TooltipFlag,
    ) {
        val id = driveId(stack)
        if (id != null) {
            tooltip.accept(Component.literal("UUID: $id"))
        }
        super.appendHoverText(stack, context, display, tooltip, flag)
    }

    override fun getName(stack: ItemStack): Component {
        val tier = tier(stack) ?: return super.getName(stack)
        val label = label(stack)
        val suffix = if (label.isBlank()) "" else " · $label"
        return Component.literal("Drive ${tier.name}$suffix")
    }

    companion object {
        /** 创建硬盘物品：**默认不带 UUID**（未初始化，第一次写入时才分配）。 */
        fun create(
            tier: DriveTier,
            driveId: UUID? = null,
            label: String = "",
        ): ItemStack {
            val stack = ItemStack(ModItems.DRIVE.get())
            driveId?.let { stack.set(ModDataComponents.DRIVE_UUID, it.toString()) }
            stack.set(ModDataComponents.DRIVE_TIER, tier.name)
            if (label.isNotBlank()) stack.set(ModDataComponents.DRIVE_LABEL, label)
            return stack
        }
    }
}