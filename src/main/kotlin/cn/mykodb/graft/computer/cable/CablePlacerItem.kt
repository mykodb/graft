package cn.mykodb.graft.computer.cable

import cn.mykodb.graft.registry.ModBlocks
import cn.mykodb.graft.registry.ModDataComponents
import cn.mykodb.graft.registry.ModItems
import net.minecraft.ChatFormatting
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.level.Level
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 铺线工具：两点拉线。
 *
 * 右键选起点，再右键选终点，沿 6 向曼哈顿路径铺一条"全通道总线"：
 *  - 每格放节点（缺的通道补全）、相邻格两边开臂；
 *  - 每个新节点消耗 1 个 `graft:bus`；
 *  - 长度上限 64；潜行右键取消选点；
 *  - 路径上有不可替换的实心方块时整体失败，不半铺。
 */
class CablePlacerItem(properties: Properties) : Item(properties) {

    override fun use(level: Level, player: net.minecraft.world.entity.player.Player, hand: net.minecraft.world.InteractionHand): InteractionResult {
        if (!level.isClientSide && player is ServerPlayer) {
            val stack = player.getItemInHand(hand)
            val lanes = stack.get(ModDataComponents.PLACER_LANES) ?: 15
            val path = stack.get(ModDataComponents.PLACER_PATH) ?: 0
            net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player, OpenPlacerScreenPayload(lanes, path))
        }
        return InteractionResult.SUCCESS
    }

    override fun useOn(context: UseOnContext): InteractionResult {
        val level = context.level
        if (level.isClientSide) return InteractionResult.SUCCESS
        val player = context.player as? ServerPlayer ?: return InteractionResult.FAIL

        val clicked = context.clickedPos
        val target = if (level.getBlockState(clicked).block is CableBlock) clicked else clicked.relative(context.clickedFace)

        if (player.isShiftKeyDown) {
            STARTS.remove(player.uuid)
            player.sendSystemMessage(Component.translatable("graft.placer.cancelled"), false)
            return InteractionResult.CONSUME
        }

        val start = STARTS[player.uuid]
        if (start == null) {
            STARTS[player.uuid] = target
            player.sendSystemMessage(
                Component.translatable("graft.placer.start", target.x, target.y, target.z)
                    .withStyle(ChatFormatting.YELLOW),
                false,
            )
            return InteractionResult.CONSUME
        }

        STARTS.remove(player.uuid)
        val stack = context.itemInHand
        val mask = stack.get(ModDataComponents.PLACER_LANES) ?: 15
        val selected = CableLane.entries.filter { mask and (1 shl it.ordinal) != 0 }
        if (selected.isEmpty()) return InteractionResult.FAIL
        val pathMode = stack.get(ModDataComponents.PLACER_PATH) ?: 0
        return placeLine(level, player, start, target, selected, pathMode)
    }

    private fun placeLine(
        level: Level,
        player: ServerPlayer,
        start: BlockPos,
        end: BlockPos,
        selected: List<CableLane>,
        pathMode: Int,
    ): InteractionResult {
        if (start.distManhattan(end) > MAX_LENGTH) {
            player.sendSystemMessage(Component.translatable("graft.placer.too_long", MAX_LENGTH), false)
            return InteractionResult.FAIL
        }
        val path = when (pathMode) {
            1 -> straightPath(start, end) ?: run {
                player.sendSystemMessage(Component.translatable("graft.placer.not_straight"), false)
                return InteractionResult.FAIL
            }
            else -> path(start, end)
        }
        // 先验证：每格要么是线缆，要么可替换。
        for (pos in path) {
            val state = level.getBlockState(pos)
            if (state.block !is CableBlock && !state.canBeReplaced()) {
                player.sendSystemMessage(
                    Component.translatable("graft.placer.blocked", pos.x, pos.y, pos.z)
                        .withStyle(ChatFormatting.RED),
                    false,
                )
                return InteractionResult.FAIL
            }
        }
        val newNodes = path.count { level.getBlockState(it).block !is CableBlock }
        // 每个新节点需要四条通道各 1 个线缆物品。
        for (lane in selected) {
            val item = ModItems.cableItem(lane).get()
            val have = countItem(player, item)
            if (have < newNodes) {
                player.sendSystemMessage(
                    Component.translatable("graft.placer.no_cable", newNodes, Component.translatable("graft.lane.${lane.key}").string, have),
                    false,
                )
                return InteractionResult.FAIL
            }
        }

        for (index in path.indices) {
            val pos = path[index]
            var node = level.getBlockEntity(pos) as? CableBlockEntity
            if (node == null) {
                level.setBlock(pos, ModBlocks.CABLE.get().defaultBlockState(), 3)
                node = level.getBlockEntity(pos) as? CableBlockEntity ?: continue
                for (lane in selected) consumeItem(player, ModItems.cableItem(lane).get(), 1)
            }
            for (lane in selected) {
                node.addLane(lane)
                if (index > 0) {
                    val previous = path[index - 1]
                    // current 朝 previous 开臂，previous 朝 current 开臂（两侧相对）。
                    val towardPrevious = directionBetween(pos, previous) ?: continue
                    node.setArm(lane, towardPrevious, true)
                    (level.getBlockEntity(previous) as? CableBlockEntity)
                        ?.setArm(lane, towardPrevious.opposite, true)
                }
            }
        }
        player.sendSystemMessage(
            Component.translatable("graft.placer.done", path.size, newNodes).withStyle(ChatFormatting.GREEN),
            false,
        )
        return InteractionResult.CONSUME
    }

    /** 先 X，再 Z，再 Y 的 L 形路径。 */
    private fun path(start: BlockPos, end: BlockPos): List<BlockPos> {
        val result = ArrayList<BlockPos>()
        var current = start
        result.add(current)
        while (current.x != end.x) {
            current = current.offset(if (end.x > current.x) 1 else -1, 0, 0)
            result.add(current)
        }
        while (current.z != end.z) {
            current = current.offset(0, 0, if (end.z > current.z) 1 else -1)
            result.add(current)
        }
        while (current.y != end.y) {
            current = current.offset(0, if (end.y > current.y) 1 else -1, 0)
            result.add(current)
        }
        return result
    }

    private fun straightPath(start: BlockPos, end: BlockPos): List<BlockPos>? {
        val differing = listOf(start.x != end.x, start.y != end.y, start.z != end.z).count { it }
        if (differing > 1) return null
        return path(start, end)
    }

    private fun directionBetween(from: BlockPos, to: BlockPos): net.minecraft.core.Direction? = when {
        to.x > from.x -> net.minecraft.core.Direction.EAST
        to.x < from.x -> net.minecraft.core.Direction.WEST
        to.y > from.y -> net.minecraft.core.Direction.UP
        to.y < from.y -> net.minecraft.core.Direction.DOWN
        to.z > from.z -> net.minecraft.core.Direction.SOUTH
        to.z < from.z -> net.minecraft.core.Direction.NORTH
        else -> null
    }

    private fun countItem(player: ServerPlayer, item: net.minecraft.world.item.Item): Int {
        var total = 0
        for (slot in 0 until player.inventory.containerSize) {
            val stack = player.inventory.getItem(slot)
            if (stack.`is`(item)) total += stack.count
        }
        return total
    }

    private fun consumeItem(player: ServerPlayer, item: net.minecraft.world.item.Item, count: Int) {
        var left = count
        for (slot in 0 until player.inventory.containerSize) {
            if (left <= 0) return
            val stack = player.inventory.getItem(slot)
            if (!stack.`is`(item)) continue
            val taken = minOf(left, stack.count)
            stack.shrink(taken)
            left -= taken
        }
    }

    companion object {
        private const val MAX_LENGTH = 64
        private val STARTS = ConcurrentHashMap<UUID, BlockPos>()
    }
}
