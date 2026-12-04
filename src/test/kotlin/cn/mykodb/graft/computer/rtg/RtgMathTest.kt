package cn.mykodb.graft.computer.rtg

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RtgMathTest {

    private fun years(y: Double): Long = (y * RtgMath.TICKS_PER_YEAR).toLong()

    @Test
    fun `新机器是 5 FE per tick`() {
        assertEquals(5.0, RtgMath.outputAt(0L), 1e-9)
    }

    @Test
    fun `一个半衰期后正好一半`() {
        assertEquals(2.5, RtgMath.outputAt(years(RtgMath.HALF_LIFE_YEARS)), 1e-6)
    }

    @Test
    fun `两百年后约 1_03 FE per tick`() {
        assertEquals(1.03, RtgMath.outputAt(years(200.0)), 0.01)
        assertEquals(20.6, RtgMath.percentAt(years(200.0)), 0.2)
    }

    @Test
    fun `未安装或时间倒退只计已运行年龄`() {
        val pre = years(50.0)
        assertEquals(pre, RtgMath.ageTicks(pre, RtgMath.UNSET, 999_999L))
        assertEquals(pre, RtgMath.ageTicks(pre, 5_000L, 1_000L))
    }

    @Test
    fun `区块未加载的时间会被补上`() {
        val pre = years(1.0)
        val installedAt = 1_000L
        val now = installedAt + years(10.0)
        val age = RtgMath.ageTicks(pre, installedAt, now)
        assertEquals(11.0, RtgMath.yearsAt(age), 1e-6)
    }

    @Test
    fun `极大年龄不会抛异常`() {
        val ratio = RtgMath.ratioAt(Long.MAX_VALUE / 2)
        assertTrue(ratio >= 0.0)
        assertTrue(ratio < 1e-300)
        assertEquals(0.0, RtgMath.outputAt(Long.MAX_VALUE / 2), 1e-12)
    }
}
