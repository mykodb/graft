package cn.mykodb.graft.computer.cable

import cn.mykodb.graft.registry.ModBlocks
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.Item
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState

/**
 * 线缆物品：放置、延伸、合并、接机器都在这里判定。
 *
 * 连接是**手动**的，机器不会自动连；规则：
 *  - 点节点且该通道已存在：从点击面延伸。相邻格是节点/机器 → 只开臂，**不消耗**；
 *    相邻格是空气 → 放一个新节点（**消耗** 1 个）并两边开臂；其它方块 → 不延伸。
 *  - 点节点但该通道不存在：把通道合并进这个节点（消耗 1 个）。
 *  - 点机器：只有该机器支持这条通道才在相邻格放节点（消耗）并开臂。
 */
class CableItem(
    private val lane: CableLane,
    properties: Properties,
) : Item(properties) {

    override fun useOn(context: UseOnContext): InteractionResult {
        val level = context.level
        if (level.isClientSide) return InteractionResult.SUCCESS

        val clicked = context.clickedPos
        val face = context.clickedFace
        val clickedState = level.getBlockState(clicked)
        val clickedCable = level.getBlockEntity(clicked) as? CableBlockEntity

        if (clickedState.block is CableBlock && clickedCable != null) {
            if (!clickedCable.hasLane(lane)) {
                clickedCable.addLane(lane)
                consume(context)
                return InteractionResult.CONSUME
            }
            return extendFrom(context, clickedCable, clicked, face)
        }

        // 点的是机器：只接受支持这条通道的机器。
        if (CablePort.supports(level, clicked, lane, face)) {
            return attachToMachine(context, clicked, face)
        }
        // 不支持的机器和普通方块一样：只放一个不连接的初始节点，不开臂。
        return placeInitial(context, clicked.relative(face))
    }

    /** 从节点的某个面延伸。 */
    private fun extendFrom(
        context: UseOnContext,
        node: CableBlockEntity,
        nodePos: BlockPos,
        face: Direction,
    ): InteractionResult {
        val level: Level = context.level
        val target = nodePos.relative(face)
        val targetState = level.getBlockState(target)

        if (targetState.block is CableBlock) {
            val other = level.getBlockEntity(target) as? CableBlockEntity ?: return InteractionResult.FAIL
            val added = !other.hasLane(lane)
            other.addLane(lane)
            other.setArm(lane, face.opposite, true)
            node.setArm(lane, face, true)
            if (added) consume(context) // 邻居节点原本没有这条通道：合并需要消耗
            return InteractionResult.CONSUME
        }

        if (CablePort.supports(level, target, lane, face.opposite)) {
            node.setArm(lane, face, true)
            return InteractionResult.CONSUME // 接机器：不消耗
        }

        if (!targetState.canBeReplaced()) return InteractionResult.FAIL

        // 放新节点：消耗 1 个线缆。
        level.setBlock(target, ModBlocks.CABLE.get().defaultBlockState(), 3)
        val fresh = level.getBlockEntity(target) as? CableBlockEntity ?: return InteractionResult.FAIL
        fresh.addLane(lane)
        fresh.setArm(lane, face.opposite, true)
        node.setArm(lane, face, true)
        consume(context)
        return InteractionResult.CONSUME
    }

    /** 初始节点：放在相邻空气格，不连任何方向（消耗 1 个）。 */
    private fun placeInitial(context: UseOnContext, target: BlockPos): InteractionResult {
        val level: Level = context.level
        val targetState = level.getBlockState(target)
        // 目标格已有节点：把这条通道合并进去（不同线缆共用一个方块）。
        if (targetState.block is CableBlock) {
            val node = level.getBlockEntity(target) as? CableBlockEntity ?: return InteractionResult.FAIL
            if (node.hasLane(lane)) return InteractionResult.FAIL
            node.addLane(lane)
            consume(context)
            return InteractionResult.CONSUME
        }
        if (!targetState.canBeReplaced()) return InteractionResult.FAIL
        level.setBlock(target, ModBlocks.CABLE.get().defaultBlockState(), 3)
        val node = level.getBlockEntity(target) as? CableBlockEntity ?: return InteractionResult.FAIL
        node.addLane(lane)
        consume(context)
        return InteractionResult.CONSUME
    }

    /** 用线缆点机器：在机器相邻格放节点（或复用已有节点）并开臂。 */
    private fun attachToMachine(context: UseOnContext, machinePos: BlockPos, face: Direction): InteractionResult {
        val level: Level = context.level
        val target = machinePos.relative(face)
        val targetState = level.getBlockState(target)

        if (targetState.block is CableBlock) {
            val node = level.getBlockEntity(target) as? CableBlockEntity ?: return InteractionResult.FAIL
            val added = !node.hasLane(lane)
            node.addLane(lane)
            node.setArm(lane, face.opposite, true)
            if (added) consume(context)
            return InteractionResult.CONSUME
        }

        if (!targetState.canBeReplaced()) return InteractionResult.FAIL

        level.setBlock(target, ModBlocks.CABLE.get().defaultBlockState(), 3)
        val node = level.getBlockEntity(target) as? CableBlockEntity ?: return InteractionResult.FAIL
        node.addLane(lane)
        node.setArm(lane, face.opposite, true)
        consume(context)
        return InteractionResult.CONSUME
    }

    private fun consume(context: UseOnContext) {
        val player = context.player ?: return
        if (!player.hasInfiniteMaterials()) context.itemInHand.shrink(1)
    }
}
