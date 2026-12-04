package cn.mykodb.graft.computer.module

import cn.mykodb.graft.computer.ComputerBlockEntity
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionResult
import net.minecraft.world.MenuProvider
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.Item
import net.minecraft.world.item.context.UseOnContext

/**
 * 螺丝刀：右键计算机 → 打开装配界面（装/卸硬件模块）。
 */
class ScrewdriverItem(properties: Properties) : Item(properties) {

    override fun useOn(context: UseOnContext): InteractionResult {
        val level = context.level
        val player = context.player
        if (player !is ServerPlayer) return InteractionResult.PASS
        // 只有潜行右键才是"改配置"；普通右键不做事（避免误触）
        if (!player.isShiftKeyDown) return InteractionResult.PASS
        // 螺丝刀只负责"请求"：方块自己决定有没有配置界面
        val block = level.getBlockState(context.clickedPos).block as? cn.mykodb.graft.computer.Configurable
            ?: return InteractionResult.PASS
        return if (block.openConfig(player, level, context.clickedPos)) {
            InteractionResult.CONSUME
        } else {
            InteractionResult.PASS
        }
    }
}
