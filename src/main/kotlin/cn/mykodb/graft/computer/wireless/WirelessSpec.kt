package cn.mykodb.graft.computer.wireless

/**
 * 无线范围的数值规范（全模组唯一出处）。
 *
 * - 距离只能是 `16 × 2^N` 方块（1、2、4、8 区块半径），有上限；
 * - 电费按**覆盖面积**算，所以距离翻倍 = 电费 ×4；
 * - 待机很便宜，开会话才贵。
 *
 * 这些数字都不写死在物品上：物品只声明"能不能调 / 有没有上限"，
 * 距离由脚本调用时给（会话参数），范围与费率都从这里算。
 */
object WirelessSpec {

    /** 距离基准：16 方块 = 1 区块半径。 */
    const val BASE = 16

    /** 待机耗电（FE/t）：插着卡、开机、没有会话。 */
    const val STANDBY = 0.2

    /** 活跃费率系数：`cost = ACTIVE_BASE × (distance / BASE)²`。 */
    const val ACTIVE_BASE = 0.5

    /** 唯心卡（无界）的固定活跃费率（FE/t）。 */
    const val UNBOUNDED_COST = 64.0

    /** 可调卡的距离上限（16 × 2^3 = 128 方块 = 8 区块半径）。 */
    const val MAX_DISTANCE = 128

    /**
     * 距离是否合法：必须是 `BASE × 2^N`，且不超过 [MAX_DISTANCE]。
     *
     * 只接受倍率档位（16/32/64/128），不做"任意整数距离"，
     * 这样"耗电跟着距离走"的曲线只有四个取值，玩家能算得清。
     */
    fun isValidDistance(distance: Int): Boolean {
        if (distance < BASE || distance > MAX_DISTANCE) return false
        if (distance % BASE != 0) return false
        val steps = distance / BASE
        return steps and (steps - 1) == 0
    }

    /** 某个距离的活跃费率（FE/t）。非法距离按上限算，避免调用方自己兜底。 */
    fun costPerTick(distance: Int): Double {
        val d = distance.coerceIn(BASE, MAX_DISTANCE)
        val steps = (d / BASE).toDouble()
        return ACTIVE_BASE * steps * steps
    }
}

/** 一张网卡的无线工作模式。 */
enum class WirelessMode {
    /** 不是网卡。 */
    NONE,

    /** 科学卡：距离要在 [WirelessSpec] 的档位里挑，按距离收费。 */
    TUNABLE,

    /** 唯心卡：不看距离，按固定高位费率收费。 */
    UNBOUNDED,
}

/**
 * 一次无线会话：脚本 `wireless.open(apId, distance)` 时建立，`close()` 时结束。
 *
 * **不持久化**——关机、重启、拆卡、拆方块都会清掉；也不占方块 NBT。
 * 一直开着就一直按活跃费率扣电，没有"超时自动回收"（那是脚本自己的事）。
 */
data class WirelessSession(val apId: String, val distance: Int)