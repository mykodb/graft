package cn.mykodb.graft.computer.cable

import net.minecraft.core.Direction

/**
 * 线缆的几何：每条通道有固定槽位，且在 **x/y/z 三个轴上都错开**。
 *
 * 只在两个轴错开是不够的：两条通道若在延伸方向上共用另外两个坐标，臂会在靠面的一段重叠。
 * 三个轴都错开后，无论往哪个方向延伸，不同通道的臂都不会相交（Ender IO conduit 的做法）。
 *
 * 两条通道的小立方各占一个对角，整组仍居中。
 */
object CableGeometry {

    const val SIZE = 3f
    const val GAP = 1f

    /** 每条通道的固定左下前角（像素）。 */
    fun origin(lane: CableLane): Triple<Float, Float, Float> = when (lane) {
        // 三个槽位两两在至少两个轴上错开，任何方向的臂都不会相交。
        CableLane.POWER -> Triple(4.5f, 4.5f, 8.5f)
        CableLane.DATA -> Triple(4.5f, 8.5f, 4.5f)
        CableLane.AE -> Triple(8.5f, 4.5f, 4.5f)
        CableLane.WHITE -> Triple(8.5f, 8.5f, 8.5f)
    }

    data class Box(val x0: Float, val y0: Float, val z0: Float, val x1: Float, val y1: Float, val z1: Float)

    /** 通道核心：3×3×3 的小立方。 */
    fun core(lane: CableLane): Box {
        val (x, y, z) = origin(lane)
        return Box(x, y, z, x + SIZE, y + SIZE, z + SIZE)
    }

    /**
     * 拐弯/分叉时的结：一个中性色方块，正好盖住四条线的范围（4..12，8×8×8），
     * 不参与分色，也不做得更大。
     */
    fun hubBox(): Box = Box(4f, 4f, 4f, 12f, 12f, 12f)

    /** 这格是不是"直通"（没有拐弯/分叉）：方向集合为空、单个，或一对正反。 */
    fun isStraight(arms: IntArray): Boolean {
        var union = 0
        for (mask in arms) union = union or mask
        val directions = net.minecraft.core.Direction.entries.filter { union and (1 shl it.ordinal) != 0 }
        return when (directions.size) {
            0, 1 -> true
            2 -> directions[0] == directions[1].opposite
            else -> false
        }
    }

    /** 从核心面延伸到方块面的臂。 */
    fun arm(lane: CableLane, direction: Direction): Box {
        val (x, y, z) = origin(lane)
        val x0 = x
        val x1 = x + SIZE
        val y0 = y
        val y1 = y + SIZE
        val z0 = z
        val z1 = z + SIZE
        return when (direction) {
            Direction.SOUTH -> Box(x0, y0, z1, x1, y1, 16f)
            Direction.NORTH -> Box(x0, y0, 0f, x1, y1, z0)
            Direction.EAST -> Box(x1, y0, z0, 16f, y1, z1)
            Direction.WEST -> Box(0f, y0, z0, x0, y1, z1)
            Direction.UP -> Box(x0, y1, z0, x1, 16f, z1)
            Direction.DOWN -> Box(x0, 0f, z0, x1, y0, z1)
        }
    }
}
