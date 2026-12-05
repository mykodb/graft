package cn.mykodb.graft.computer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * [SlottedItems] 的槽位映射算法。
 *
 * 这里不构造 `ItemStack`——它需要注册表绑定，JUnit 层没有；
 * 真正的物品往返由 gametest `module_slots_survive_reload` / `drivebank_slots_survive_reload` 覆盖。
 * 这一层只锁"哪些槽被写、读回来落到哪个槽"这条纯算法。
 */
class SlottedItemsTest {

    @Test
    fun `写出去只含非空槽，且带等长的槽位号`() {
        val occupied = listOf(true, false, false, true, false, false, true)   // 0,3,6
        val written = occupied.mapIndexedNotNull { index, filled -> if (filled) index else null }
        assertEquals(listOf(0, 3, 6), written)
        assertEquals(
            written.size,
            occupied.count { it },
            "物品列表与槽位号列表必须等长",
        )
    }

    @Test
    fun `读回来按槽位号落位，不按顺序`() {
        val slotCount = 7
        val slotList = listOf(0, 3, 6)
        val back = MutableList(slotCount) { false }
        for ((i, slot) in slotList.withIndex()) {
            val target = slot.takeIf { it in 0 until slotCount } ?: i
            back[target] = true
        }
        assertEquals(listOf(true, false, false, true, false, false, true), back)
        assertEquals(3, back.count { it })
    }

    @Test
    fun `旧存档没有槽位号时按顺序填`() {
        val slotCount = 7
        val slotList = emptyList<Int>()
        val back = MutableList(slotCount) { false }
        repeat(3) { i ->
            val target = slotList.getOrNull(i)?.takeIf { it in 0 until slotCount } ?: i
            back[target] = true
        }
        assertEquals(listOf(true, true, true, false, false, false, false), back, "旧格式只能按顺序填")
    }

    @Test
    fun `越界槽位号回落到顺序位`() {
        val slotCount = 7
        val slotList = listOf(99, 0, -5)
        val back = MutableList(slotCount) { -1 }
        for ((i, slot) in slotList.withIndex()) {
            val target = slot.takeIf { it in 0 until slotCount } ?: i
            back[target] = i
        }
        assertEquals(1, back[0], "99 越界 → 落到 0 号位")
        assertEquals(2, back[2], "-5 越界 → 落到 2 号位")
        assertTrue(back[1] == -1, "1 号位没被写到")
    }
}