package cn.mykodb.graft.computer.rtg

import cn.mykodb.graft.computer.ComputerText
import cn.mykodb.graft.registry.ModDataComponents
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.item.component.TooltipDisplay
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.level.block.Block
import java.util.function.Consumer

/**
 * RTG 的方块物品：带着"已运行年龄"。
 *
 * 拆下来的 RTG 不是一个新机器，放回去仍按原来的年龄衰减；年龄存在物品组件里，
 * 放置时写回方块实体。
 */
class RtgBlockItem(block: Block, properties: Properties) : BlockItem(block, properties) {

    override fun place(context: BlockPlaceContext): InteractionResult {
        val result = super.place(context)
        if (!context.level.isClientSide && result.consumesAction()) {
            val age = context.itemInHand.get(ModDataComponents.RTG_AGE_TICKS)
            val be = context.level.getBlockEntity(context.clickedPos) as? RtgBlockEntity
            if (age != null && be != null) be.adoptAge(age)
        }
        return result
    }

    override fun appendHoverText(
        itemStack: ItemStack,
        context: TooltipContext,
        display: TooltipDisplay,
        builder: Consumer<Component>,
        tooltipFlag: TooltipFlag,
    ) {
        val age = itemStack.get(ModDataComponents.RTG_AGE_TICKS) ?: 0L
        builder.accept(
            Component.translatable(
                "graft.rtg.tooltip.age",
                ComputerText.fmt1(RtgMath.percentAt(age)),
                ComputerText.fmt2(RtgMath.outputAt(age)),
                ComputerText.fmt1(RtgMath.yearsAt(age)),
            ).withStyle(ChatFormatting.GRAY),
        )

    }
}
