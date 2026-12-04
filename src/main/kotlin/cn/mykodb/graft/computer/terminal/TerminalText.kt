package cn.mykodb.graft.computer.terminal

/** 终端显示宽度：ASCII 1 列，CJK 等全角 2 列。 */
object TerminalText {

    fun isWide(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x1100..0x115F) ||
            (code in 0x2E80..0xA4CF) ||
            (code in 0xAC00..0xD7A3) ||
            (code in 0xF900..0xFAFF) ||
            (code in 0xFE30..0xFE4F) ||
            (code in 0xFF00..0xFF60) ||
            (code in 0xFFE0..0xFFE6)
    }

    fun width(s: String): Int = s.sumOf { if (isWide(it)) 2 else 1 }

    fun takeWidth(s: String, max: Int): String {
        val out = StringBuilder()
        var used = 0
        for (ch in s) {
            val w = if (isWide(ch)) 2 else 1
            if (used + w > max) break
            out.append(ch)
            used += w
        }
        return out.toString()
    }
}
