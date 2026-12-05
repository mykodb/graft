package cn.mykodb.graft.computer.terminal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * 光标列对齐回归：服务端 AnsiTerminal 的 cursorCol 必须等于
 * 客户端 drawLine 按渲染串数出来的显示列（含宽字符 §W、样式令牌）。
 *
 * 用户报「光标输入位置在 A 后面，但显示在 A 前面」——本测试锁住
 * 「行尾光标 = 最后一个字之后那一格」的契约，防止渲染/计数再次错位。
 */
class CursorAlignmentTest {
    /** 复刻 TerminalPanel.drawLine 的 visible 计数与光标落点。 */
    private fun clientCursor(row: String, cursorCol: Int): Pair<Int, Int> {
        var visible = 0; var i = 0; var cursorAt = -1
        while (i < row.length) {
            val c = row[i]
            if (c == '\u00a7' && i + 1 < row.length) {
                val code = row[i + 1]
                if (code == 'W' && i + 2 < row.length) { if (visible == cursorCol) cursorAt = visible; visible += 2; i += 3; continue }
                if (code == '!') { i += if (i + 8 < row.length && row[i + 2] == '#') 9 else if (i + 2 < row.length) 3 else 2; continue }
                if (code == '#' && i + 7 < row.length) { i += 8; continue }
                if (code == 'L') { val e = row.indexOf("\u00a7:", i + 2); i = if (e < 0) row.length else e + 2; continue }
                i += 2; continue
            }
            if (visible == cursorCol) cursorAt = visible
            visible++; i++
        }
        if (visible == cursorCol) cursorAt = visible
        return visible to cursorAt
    }

    private fun typeLine(text: String): AnsiTerminal {
        val t = AnsiTerminal(80, 24)
        t.write("\u001b[2J\u001b[H")
        t.write("gsh> ")
        var line = ""
        for (ch in text) {
            line += ch
            t.write("\r\u001b[K")
            t.write("gsh> " + line)
        }
        return t
    }

    @Test
    fun `ASCII 行尾光标落在最后一个字之后`() {
        val t = typeLine("ssdssa")
        val row = t.render().split("\n")[t.cursorRow]
        val (_, cur) = clientCursor(row, t.cursorCol)
        assertEquals(t.cursorCol, cur, "光标应画在 col=${t.cursorCol}（最后一个 a 之后）")
        assertEquals(11, t.cursorCol)
    }

    @Test
    fun `宽字符行尾光标落在最后一个字之后`() {
        val t = typeLine("中文abc")
        val row = t.render().split("\n")[t.cursorRow]
        val (_, cur) = clientCursor(row, t.cursorCol)
        assertEquals(t.cursorCol, cur, "宽字符混排光标应对齐")
    }

    @Test
    fun `光标在宽字符中间时落在该字左缘`() {
        val t = AnsiTerminal(80, 24)
        t.write("\u001b[2J\u001b[H")
        t.write("gsh> 中文")
        // 光标退到 中 和 文 之间（col 7 = gsh>5 + 中2）
        t.write("\u001b[1;8H")
        val row = t.render().split("\n")[t.cursorRow]
        val (_, cur) = clientCursor(row, t.cursorCol)
        assertEquals(t.cursorCol, cur)
    }
}
