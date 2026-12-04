package cn.mykodb.graft.computer.wireless

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 无线数值规范：距离只接受 16×2^N，电费按覆盖面积（距离²）走。
 *
 * 这是全模组唯一的换算处，所以这些断言就是"数值不会再漂"的保证。
 */
class WirelessSpecTest {

    @Test
    fun `距离只接受 16 的两倍档`() {
        listOf(16, 32, 64, 128).forEach { assertTrue(WirelessSpec.isValidDistance(it), "$it 应该合法") }
        listOf(0, -16, 8, 24, 48, 96, 144, 256).forEach {
            assertFalse(WirelessSpec.isValidDistance(it), "$it 不该合法")
        }
    }

    @Test
    fun `上限是 128 方块`() {
        assertEquals(128, WirelessSpec.MAX_DISTANCE)
        assertFalse(WirelessSpec.isValidDistance(256), "超过上限的档位要拒绝")
    }

    @Test
    fun `活跃费率按覆盖面积翻`() {
        assertEquals(0.5, WirelessSpec.costPerTick(16), 1e-9)
        assertEquals(2.0, WirelessSpec.costPerTick(32), 1e-9)
        assertEquals(8.0, WirelessSpec.costPerTick(64), 1e-9)
        assertEquals(32.0, WirelessSpec.costPerTick(128), 1e-9)
    }

    @Test
    fun `非法距离按上下限夹住`() {
        assertEquals(WirelessSpec.costPerTick(16), WirelessSpec.costPerTick(1), 1e-9)
        assertEquals(WirelessSpec.costPerTick(128), WirelessSpec.costPerTick(4096), 1e-9)
    }

    @Test
    fun `待机比最低档活跃便宜`() {
        assertTrue(WirelessSpec.STANDBY < WirelessSpec.costPerTick(16))
        assertTrue(WirelessSpec.STANDBY > 0.0, "待机不能是 0，否则插着卡完全免费")
    }

    @Test
    fun `唯心卡固定价且高于可调卡上限`() {
        assertTrue(WirelessSpec.UNBOUNDED_COST > WirelessSpec.costPerTick(WirelessSpec.MAX_DISTANCE))
    }
}
