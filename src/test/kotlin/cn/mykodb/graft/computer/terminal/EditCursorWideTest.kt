package cn.mykodb.graft.computer.terminal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EditCursorWideTest {
    /** 光标应能停在最后一个宽字符之后（行尾）。 */
    @Test
    fun `行尾光标落在最后一个宽字符之后`() {
        val t = AnsiTerminal(20, 5)
        t.write("\u001b[2J")
        t.write("中文")           // 占 4 列 → cursorCol 为 4
        assertEquals(4, t.cursorCol)
        // edit 的 setCursor 传显示列 +1，即 5
        t.write("\u001b[1;5H")
        assertEquals(4, t.cursorCol, "光标应落在 中文 之后（第 5 列，0 基 4）")
    }

    /** 行写满时 setCursor 到最后一列不能越界。 */
    @Test
    fun `行满时光标夹在最后一列`() {
        val t = AnsiTerminal(6, 3)
        t.write("中文x")          // 2+2+1 = 5 列，剩 1 列
        t.write("\u001b[1;20H")   // 越界请求
        assertEquals(5, t.cursorCol, "CUP 列号越界应夹到 cols-1")
    }
}
