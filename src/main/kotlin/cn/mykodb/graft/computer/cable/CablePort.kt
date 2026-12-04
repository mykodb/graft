package cn.mykodb.graft.computer.cable

import cn.mykodb.graft.computer.ComputerBlockEntity
import cn.mykodb.graft.computer.device.Device
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.neoforged.neoforge.capabilities.Capabilities

/**
 * 哪些方块能接线缆、能接哪条通道。
 *
 * 机器不会自动连接，必须用线缆点它的面，才会在相邻格放节点并开臂。
 */
object CablePort {

    /** [side] 是机器朝线缆的那一面；ENERGY 能力按面查询，避免接到没有 FE 的面。 */
    fun supports(level: Level, pos: BlockPos, lane: CableLane, side: net.minecraft.core.Direction?): Boolean =
        when (lane) {
            // 严格按面查询：机器没在这个面暴露能力，就不能接线。
            CableLane.POWER -> level.getCapability(Capabilities.Energy.BLOCK, pos, side) != null
            CableLane.DATA -> level.getBlockEntity(pos) is Device || level.getBlockEntity(pos) is ComputerBlockEntity
            CableLane.AE, CableLane.WHITE -> false
        }
}
