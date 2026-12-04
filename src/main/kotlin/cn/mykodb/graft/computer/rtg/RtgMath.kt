package cn.mykodb.graft.computer.rtg

import kotlin.math.pow

/**
 * RTG 的纯计算部分：年龄与衰减。
 *
 * 年龄以 `gameTime`（long tick）为时钟：
 *   年龄 = pre_age_ticks + max(0, now - installed_at)
 *
 * `installed_at` 未设置（-1）或大于当前时间（世界回档/结构来自别的世界）时，
 * 只计 `pre_age_ticks`，避免出现负年龄。
 */
object RtgMath {

    const val FULL_OUTPUT = 5.0
    const val HALF_LIFE_YEARS = 87.7
    const val TICKS_PER_YEAR: Long = 365L * 24_000L
    const val UNSET = -1L

    fun ageTicks(preAgeTicks: Long, installedAt: Long, now: Long): Long {
        if (installedAt == UNSET || installedAt > now) return preAgeTicks.coerceAtLeast(0L)
        return (preAgeTicks + (now - installedAt)).coerceAtLeast(0L)
    }

    fun ratioAt(ageTicks: Long): Double =
        0.5.pow(ageTicks.toDouble() / TICKS_PER_YEAR / HALF_LIFE_YEARS)

    fun outputAt(ageTicks: Long): Double = FULL_OUTPUT * ratioAt(ageTicks)

    fun percentAt(ageTicks: Long): Double = ratioAt(ageTicks) * 100.0

    fun yearsAt(ageTicks: Long): Double = ageTicks.toDouble() / TICKS_PER_YEAR
}
