package cn.mykodb.graft.computer.cable

import net.minecraft.core.Direction
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.Item
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.phys.Vec3

/**
 * 扳手：切换节点某根臂的连接状态。
 *
 *  - 命中某根臂 → 切断它（自己和邻居反向的臂）；
 *  - 命中核心/面，且该方向没有臂 → 如果对面是同通道节点或支持的端口，则**连上**。
 *
 * 方向不看"点击的面"，优先按命中点落在哪根臂的几何里判断。
 */
class WrenchItem(properties: Properties) : Item(properties) {

    override fun useOn(context: UseOnContext): InteractionResult {
        val level = context.level
        if (level.isClientSide) return InteractionResult.SUCCESS

        val pos = context.clickedPos
        // 电池/计算机：右键循环该面的方向配置。
        val machineState = level.getBlockState(pos)
        val configurable = when {
            machineState.block is cn.mykodb.graft.computer.battery.BatteryBlock ->
                level.getBlockEntity(pos) as? cn.mykodb.graft.computer.battery.BatteryBlockEntity
            machineState.block is cn.mykodb.graft.computer.ComputerBlock ->
                level.getBlockEntity(pos) as? cn.mykodb.graft.computer.ComputerBlockEntity
            else -> null
        }
        if (configurable != null) {
            if (!level.isClientSide) {
                val next = when (configurable) {
                    is cn.mykodb.graft.computer.battery.BatteryBlockEntity -> configurable.cycle(context.clickedFace)
                    is cn.mykodb.graft.computer.ComputerBlockEntity -> configurable.cycle(context.clickedFace)
                    else -> null
                }
                if (next != null) {
                    level.invalidateCapabilities(pos)
                    context.player?.sendSystemMessage(
                        net.minecraft.network.chat.Component.translatable(
                            "graft.face.set",
                            context.clickedFace.name.lowercase(),
                            net.minecraft.network.chat.Component.translatable(next.labelKey),
                        ),
                    )
                }
            }
            return InteractionResult.CONSUME
        }

        // RTG：右键旋转输出面。
        val state = level.getBlockState(pos)
        if (state.block is net.minecraft.world.level.block.Block &&
            state.block is cn.mykodb.graft.computer.rtg.RtgBlock
        ) {
            if (!level.isClientSide) {
                val current = state.getValue(cn.mykodb.graft.computer.rtg.RtgBlock.FACING)
                val next = net.minecraft.core.Direction.entries[(current.ordinal + 1) % 6]
                level.setBlock(pos, state.setValue(cn.mykodb.graft.computer.rtg.RtgBlock.FACING, next), 3)
                level.invalidateCapabilities(pos)
            }
            return InteractionResult.CONSUME
        }

        val node = level.getBlockEntity(pos) as? CableBlockEntity ?: return InteractionResult.PASS
        val hit = context.clickLocation
        val local = Vec3(hit.x - pos.x, hit.y - pos.y, hit.z - pos.z)

        // 1) 先看是否命中某根已有的臂
        var armLane: CableLane? = null
        var armDirection: Direction? = null
        var bestDistance = Double.MAX_VALUE
        for (lane in node.laneList()) {
            for (direction in Direction.entries) {
                if (!node.hasArm(lane, direction)) continue
                val box = CableBlock.shapeOf(CableGeometry.arm(lane, direction)).bounds().inflate(0.03)
                if (!box.contains(local)) continue
                val cx = (box.minX + box.maxX) / 2.0
                val cy = (box.minY + box.maxY) / 2.0
                val cz = (box.minZ + box.maxZ) / 2.0
                val distance = (cx - local.x) * (cx - local.x) +
                    (cy - local.y) * (cy - local.y) +
                    (cz - local.z) * (cz - local.z)
                if (distance < bestDistance) {
                    bestDistance = distance
                    armLane = lane
                    armDirection = direction
                }
            }
        }

        if (armLane != null && armDirection != null) {
            node.setArm(armLane, armDirection, false)
            (level.getBlockEntity(pos.relative(armDirection)) as? CableBlockEntity)
                ?.setArm(armLane, armDirection.opposite, false)
            return InteractionResult.CONSUME
        }

        // 2) 没命中臂：用点击面 + 最近通道，尝试连接
        val lane = CableBlock.laneAt(level, pos, hit) ?: return InteractionResult.PASS
        val face = context.clickedFace
        if (!node.hasLane(lane)) return InteractionResult.PASS
        if (node.hasArm(lane, face)) {
            node.setArm(lane, face, false)
            (level.getBlockEntity(pos.relative(face)) as? CableBlockEntity)
                ?.setArm(lane, face.opposite, false)
            return InteractionResult.CONSUME
        }

        val neighborPos = pos.relative(face)
        val neighbor = level.getBlockEntity(neighborPos) as? CableBlockEntity
        if (neighbor != null && neighbor.hasLane(lane)) {
            node.setArm(lane, face, true)
            neighbor.setArm(lane, face.opposite, true)
            return InteractionResult.CONSUME
        }
        if (CablePort.supports(level, neighborPos, lane, face.opposite)) {
            node.setArm(lane, face, true)
            return InteractionResult.CONSUME
        }
        return InteractionResult.PASS
    }
}
