package cn.mykodb.graft.computer.terminal

/**
 * 终端输入编码：把宿主拿到的"按键/鼠标/粘贴"翻译成程序能读的字节流。
 *
 * 这是终端的通用能力，和 Lua 无关：PTY 宿主把它写进子进程 stdin，
 * 将来的其它宿主（真进程、别的语言沙箱）也用同一份编码，保证语义一致。
 */
object TerminalInput {

    /** 特殊键的序列（GLFW 码 → 终端字节）。 */
    private val KEY_SEQUENCES: Map<Int, String> = mapOf(
        257 to "\r",          // Enter
        335 to "\r",          // KP Enter
        258 to "\t",          // Tab
        259 to "\u007f",      // Backspace
        261 to "\u001b[3~",   // Delete
        265 to "\u001b[A",    // Up
        264 to "\u001b[B",    // Down
        262 to "\u001b[C",    // Right
        263 to "\u001b[D",    // Left
        268 to "\u001b[H",    // Home
        269 to "\u001b[F",    // End
        266 to "\u001b[5~",   // Page Up
        267 to "\u001b[6~",   // Page Down
    )

    /**
     * 一次按键 → 字节。优先用码点（真字符），没有就按 GLFW 键码查表；
     * Ctrl+字母按终端惯例转成控制字符（Ctrl+C = 0x03）。
     */
    fun key(key: Int, codepoint: Int, ctrl: Boolean): String {
        if (ctrl) {
            val code = when {
                codepoint in 'a'.code..'z'.code -> codepoint - 96
                key in 65..90 -> key - 64
                else -> 0
            }
            if (code in 1..26) return code.toChar().toString()
        }
        if (codepoint >= 32) return String(Character.toChars(codepoint))
        return KEY_SEQUENCES[key] ?: ""
    }

    /**
     * 鼠标事件 → 字节。
     * 程序开了 SGR（?1006）就用 `ESC[<b;x;yM/m`；否则退回 X10（只能表达按下/滚轮）。
     * 坐标 1 起算。
     */
    fun mouse(x: Int, y: Int, button: Int, action: Int, sgr: Boolean): String {
        val b = when (button) {
            1 -> 2      // 右键
            2 -> 1      // 中键
            64 -> 64    // 滚轮上
            65 -> 65    // 滚轮下
            else -> 0   // 左键
        }
        if (sgr) {
            val drag = if (action == 2) 32 else 0
            val suffix = if (action == 1) 'm' else 'M'
            return "\u001b[<${b + drag};$x;$y$suffix"
        }
        val code = 32 + (if (action == 2) b + 32 else b)
        return "\u001b[M" + code.toChar() +
            (32 + x).coerceIn(32, 255).toChar() +
            (32 + y).coerceIn(32, 255).toChar()
    }

    /** 粘贴文本 → 字节：换行统一成 \r（终端里的 Enter）。 */
    fun paste(text: String): String = text.replace("\r\n", "\n").replace("\n", "\r")
}
