package cn.mykodb.graft.computer.relay

import cn.mykodb.graft.registry.ModDataComponents
import net.minecraft.core.BlockPos
import net.minecraft.core.GlobalPos
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.level.Level

/**
 * 链路卡：给两个维度中继器配对。
 *
 * 第一次右键记录一侧，第二次右键另一侧完成配对（双向写入）。
 */
class LinkCardItem(properties: Properties) : Item(properties) {

    override fun useOn(context: UseOnContext): InteractionResult {
        val level = context.level
        val serverPlayer = context.player as? ServerPlayer ?: return InteractionResult.PASS
        val relay = level.getBlockEntity(context.clickedPos) as? DimensionRelayBlockEntity
            ?: return InteractionResult.PASS
        if (level.isClientSide) return InteractionResult.SUCCESS

        val stack = context.itemInHand
        val savedText = stack.get(ModDataComponents.LINK_TARGET)
        val saved = savedText?.let { parse(it) }

        if (saved == null) {
            // 第一侧：记录
            val here = GlobalPos.of(level.dimension(), context.clickedPos)
            stack.set(ModDataComponents.LINK_TARGET, format(here))
            relay.unlink()
            message(serverPlayer, "已记录：${context.clickedPos.toShortString()}，去另一侧配对")
            return InteractionResult.CONSUME
        }

        if (saved.dimension() == level.dimension() && saved.pos() == context.clickedPos) {
            message(serverPlayer, "这是同一台中继器，去另一侧再点")
            return InteractionResult.CONSUME
        }

        // 第二侧：完成配对
        val server = level.server ?: return InteractionResult.PASS
        val otherLevel = server.getLevel(saved.dimension())
        val otherRelay = otherLevel?.getBlockEntity(saved.pos()) as? DimensionRelayBlockEntity
        if (otherRelay == null) {
            message(serverPlayer, "对端中继器不存在（或区块未加载）")
            return InteractionResult.CONSUME
        }

        val here = GlobalPos.of(level.dimension(), context.clickedPos)
        relay.linkTo(saved)
        otherRelay.linkTo(here)
        stack.remove(ModDataComponents.LINK_TARGET)
        message(serverPlayer, "配对完成：${saved.dimension().identifier()} ↔ ${level.dimension().identifier()}")
        return InteractionResult.CONSUME
    }

    private fun message(player: ServerPlayer, text: String) {
        player.sendSystemMessage(Component.literal(text))
    }

    private fun format(pos: GlobalPos): String =
        "${pos.dimension().identifier()}|${pos.pos().x},${pos.pos().y},${pos.pos().z}"

    private fun parse(text: String): GlobalPos? = runCatching {
        val (dim, coord) = text.split("|", limit = 2)
        val (x, y, z) = coord.split(",").map { it.toInt() }
        GlobalPos.of(
            ResourceKey.create(Registries.DIMENSION, Identifier.parse(dim)),
            BlockPos(x, y, z),
        )
    }.getOrNull()
}
