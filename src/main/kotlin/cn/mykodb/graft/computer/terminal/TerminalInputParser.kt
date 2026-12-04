package cn.mykodb.graft.computer.terminal

/**
 * 终端输入解码：把客户端送来的字节流还原成"按键 / 鼠标"事件。
 *
 * 和 [TerminalInput] 互为逆运算；PTY 宿主直接把字节写给子进程、不需要它，
 * Lua 宿主、固件 shell、编辑器用它把字节还原成结构化事件。
 */
object TerminalInputParser {

    fun parse(
        text: String,
        onKey: (key: Int, codepoint: Int, ctrl: Boolean) -> Unit,
        onMouse: (x: Int, y: Int, button: Int, action: Int) -> Unit,
    ) {
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\u001b') {
                i = parseEscape(text, i, onKey, onMouse)
                continue
            }
            when (ch) {
                '\r', '\n' -> onKey(KEY_ENTER, 0, false)
                '\t' -> onKey(KEY_TAB, 0, false)
                '\u007f', '\b' -> onKey(KEY_BACKSPACE, 0, false)
                else -> {
                    val code = ch.code
                    if (code in 1..26) {
                        onKey(64 + code, 0, true) // Ctrl+A..Z
                    } else if (code >= 32) {
                        val cp = text.codePointAt(i)
                        onKey(0, cp, false)
                        i += Character.charCount(cp)
                        continue
                    }
                }
            }
            i++
        }
    }

    private fun parseEscape(
        text: String,
        start: Int,
        onKey: (Int, Int, Boolean) -> Unit,
        onMouse: (Int, Int, Int, Int) -> Unit,
    ): Int {
        if (start + 1 >= text.length) {
            onKey(KEY_ESCAPE, 0, false)
            return start + 1
        }
        val next = text[start + 1]
        if (next == 'O' && start + 2 < text.length) {
            // SS3：应用模式下的方向键/Home/End
            when (text[start + 2]) {
                'A' -> onKey(KEY_UP, 0, false)
                'B' -> onKey(KEY_DOWN, 0, false)
                'C' -> onKey(KEY_RIGHT, 0, false)
                'D' -> onKey(KEY_LEFT, 0, false)
                'H' -> onKey(KEY_HOME, 0, false)
                'F' -> onKey(KEY_END, 0, false)
            }
            return start + 3
        }
        if (next != '[') return start + 2

        var i = start + 2
        val params = StringBuilder()
        while (i < text.length) {
            val c = text[i]
            if (c in '0'..'9' || c == ';' || c == '<' || c == '?' || c == '=') {
                params.append(c)
                i++
                continue
            }
            // 到这里 c 是 final
            when (c) {
                'A' -> onKey(KEY_UP, 0, false)
                'B' -> onKey(KEY_DOWN, 0, false)
                'C' -> onKey(KEY_RIGHT, 0, false)
                'D' -> onKey(KEY_LEFT, 0, false)
                'H' -> onKey(KEY_HOME, 0, false)
                'F' -> onKey(KEY_END, 0, false)
                'M' -> {
                    if (params.startsWith("<")) {
                        parseSgrMouse(params.toString(), c, onMouse)
                        return i + 1
                    }
                    // X10：ESC [ M 后面跟 3 个字节（cb, cx, cy，各 +32）
                    if (i + 3 < text.length) {
                        val cb = text[i + 1].code - 32
                        val cx = text[i + 2].code - 32
                        val cy = text[i + 3].code - 32
                        onMouse(cx, cy, x10Button(cb), x10Action(cb))
                        return i + 4
                    }
                    return i + 1
                }
                'm' -> {
                    if (params.startsWith("<")) parseSgrMouse(params.toString(), c, onMouse)
                    return i + 1
                }
                '~' -> when (params.toString().substringBefore(';').toIntOrNull() ?: 0) {
                    1, 7 -> onKey(KEY_HOME, 0, false)
                    2 -> onKey(KEY_INSERT, 0, false)
                    3 -> onKey(KEY_DELETE, 0, false)
                    4, 8 -> onKey(KEY_END, 0, false)
                    5 -> onKey(KEY_PAGE_UP, 0, false)
                    6 -> onKey(KEY_PAGE_DOWN, 0, false)
                    200 -> return parseBracketedPaste(text, i + 1, onKey)
                }
            }
            return i + 1
        }
        return i
    }

    /** SGR 鼠标：`<b;x;yM`（按下/拖动）或 `m`（抬起）。 */
    private fun parseSgrMouse(params: String, final: Char, onMouse: (Int, Int, Int, Int) -> Unit) {
        val body = params.removePrefix("<")
        val parts = body.split(';')
        if (parts.size < 3) return
        val raw = parts[0].toIntOrNull() ?: return
        val x = parts[1].toIntOrNull() ?: return
        val y = parts[2].toIntOrNull() ?: return
        val action = when {
            (raw and 64) != 0 -> 3          // 滚轮
            final == 'm' -> 1               // 抬起
            (raw and 32) != 0 -> 2          // 拖动
            else -> 0                       // 按下
        }
        onMouse(x, y, sgrButton(raw), action)
    }

    /** SGR 的按钮位：低 2 位是键，bit6 是滚轮，bit5 是拖动。 */
    private fun sgrButton(raw: Int): Int {
        val low = raw and 0x03
        return when {
            (raw and 64) != 0 -> 64 + (low and 0x01)
            low == 0 -> 0
            low == 1 -> 2
            low == 2 -> 1
            else -> low
        }
    }

    private fun x10Button(code: Int): Int {
        val low = code and 0x03
        return when {
            (code and 64) != 0 -> 64 + (low and 0x01)
            low == 0 -> 0
            low == 1 -> 2
            low == 2 -> 1
            else -> low
        }
    }

    private fun x10Action(code: Int): Int = when {
        (code and 64) != 0 -> 3
        (code and 32) != 0 -> 2
        else -> 0
    }

    /** bracketed paste：`ESC[200~` 之后到 `ESC[201~` 之间的文本按字符喂进去。 */
    private fun parseBracketedPaste(
        text: String,
        from: Int,
        onKey: (Int, Int, Boolean) -> Unit,
    ): Int {
        val end = text.indexOf("\u001b[201~", from)
        val content = if (end < 0) text.substring(from) else text.substring(from, end)
        var i = 0
        while (i < content.length) {
            val ch = content[i]
            if (ch == '\r' || ch == '\n') {
                onKey(KEY_ENTER, 0, false)
                i++
                continue
            }
            val cp = content.codePointAt(i)
            onKey(0, cp, false)
            i += Character.charCount(cp)
        }
        return if (end < 0) text.length else end + 6
    }

    const val KEY_ESCAPE = 256
    const val KEY_ENTER = 257
    const val KEY_TAB = 258
    const val KEY_BACKSPACE = 259
    const val KEY_INSERT = 260
    const val KEY_DELETE = 261
    const val KEY_RIGHT = 262
    const val KEY_LEFT = 263
    const val KEY_DOWN = 264
    const val KEY_UP = 265
    const val KEY_PAGE_UP = 266
    const val KEY_PAGE_DOWN = 267
    const val KEY_HOME = 268
    const val KEY_END = 269
}
