package vt

import cn.mykodb.graft.computer.terminal.AnsiTerminal

/**
 * 终端规范测试：把 terminal/README.md 里的规则逐条变成断言。
 * 跑法：tools/vt/run.sh
 */

private var passed = 0
private var failed = 0

private fun ok(name: String, cond: Boolean, detail: () -> String = { "" }) {
    if (cond) {
        passed++
        println("  ✓ $name")
    } else {
        failed++
        println("  ✗ $name ${detail()}")
    }
}

private fun eq(name: String, expected: Any?, actual: Any?) =
    ok(name, expected == actual) { "期望 [$expected] 实际 [$actual]" }

private fun term(cols: Int = 40, rows: Int = 5, bytes: String): AnsiTerminal =
    AnsiTerminal(cols, rows).also { it.write(bytes) }

/** 原始渲染行（带 § 编码） */
private fun rawLine(t: AnsiTerminal, row: Int = 0): String =
    t.render(t.topLine).split("\n")[row]

/** 把 § 编码替换成 ^，便于断言包含关系 */
private fun coded(t: AnsiTerminal, row: Int = 0): String =
    rawLine(t, row).replace("\u00a7", "^").trimEnd()

/** 只保留可见文字 */
private fun plainLine(t: AnsiTerminal, row: Int = 0): String = plain(rawLine(t, row)).trimEnd()

/** 只保留可见文字（去掉 § 编码） */
private fun plain(s: String): String {
    val sb = StringBuilder()
    var i = 0
    while (i < s.length) {
        if (s[i] == '\u00a7' && i + 1 < s.length) {
            when (s[i + 1]) {
                '!' -> i += if (i + 8 < s.length && s[i + 2] == '#') 9 else 3
                '#' -> i += if (i + 7 < s.length) 8 else 2
                'W' -> { if (i + 2 < s.length) sb.append(s[i + 2]); i += 3 }
                'L' -> { val e = s.indexOf("\u00a7:", i + 2); i = if (e < 0) s.length else e + 2 }
                else -> i += 2
            }
        } else {
            sb.append(s[i])
            i++
        }
    }
    return sb.toString()
}

fun main() {
    println("== 控制字符 ==")
    run {
        val t = term(bytes = "AB\r\nCD")
        eq("CRLF 归零列", "CD", plainLine(t, 1))
    }
    run {
        val t = term(bytes = "AB\nCD")
        eq("LF 只下移、不复位列", "  CD", plainLine(t, 1))
    }
    run {
        val t = term(bytes = "AB\rCD")
        eq("CR 回列首", "CD", plainLine(t, 0))
    }

    println("== 光标与擦除 ==")
    run {
        val t = term(bytes = "\u001b[2;3HX")
        eq("CUP 1 起算", "  X", plainLine(t, 1))
    }
    run {
        val t = term(bytes = "ABC\u001b[1;2H\u001b[2XZ")
        eq("ECH 擦除但不动光标", "AZ", plainLine(t, 0))
    }
    run {
        val t = term(bytes = "ABCDE\u001b[1;2H\u001b[2@")
        eq("ICH 插入空格", "A  BCDE", plainLine(t, 0))
    }
    run {
        val t = term(bytes = "ABCDE\u001b[1;2H\u001b[2P")
        eq("DCH 删除字符", "ADE", plainLine(t, 0))
    }

    println("== 制表位 ==")
    run {
        val t = term(bytes = "a\tb")
        eq("默认 8 列", "a       b", plainLine(t, 0))
    }
    run {
        val t = term(bytes = "\u001b[1;3H\u001bH\u001b[1;1H\tX")
        eq("HTS 自定制表位", "  X", plainLine(t, 0))
    }

    println("== 颜色 ==")
    run {
        val t = term(bytes = "\u001b[31mR")
        ok("30-37 走暗色调色板", coded(t).contains("^4"))
    }
    run {
        val t = term(bytes = "\u001b[91mR")
        ok("90-97 走亮色调色板", coded(t).contains("^c"))
    }
    run {
        val t = term(bytes = "\u001b[38;5;196mX")
        ok("256 色 cube 转真彩", coded(t).contains("^#ff0000"))
    }
    run {
        val t = term(bytes = "\u001b[38;2;1;2;3mX")
        ok("真彩直存 RGB", coded(t).contains("^#010203"))
    }
    run {
        val t = term(bytes = "\u001b]4;1;rgb:ff/00/00\u0007\u001b[31mX")
        ok("OSC 4 调色板覆盖后按真彩画", coded(t).contains("^#ff0000"))
    }
    run {
        val t = term(bytes = "\u001b[41mX\u001b[0mY")
        ok("SGR 0 同时复位背景", coded(t).contains("^!4") && coded(t).contains("^!-"))
    }

    println("== 属性 ==")
    run {
        val t = term(bytes = "\u001b[1mB")
        ok("粗体", coded(t).contains("^l^g"))
    }
    run {
        val t = term(bytes = "\u001b[4mU")
        ok("下划线", coded(t).contains("^l^i"))
    }
    run {
        val t = term(bytes = "\u001b[3mI")
        ok("斜体", coded(t).contains("^l^n"))
    }
    run {
        val t = term(bytes = "\u001b[5mK")
        ok("闪烁", coded(t).contains("^l^m"))
    }
    run {
        val t = term(bytes = "\u001b[8mH")
        ok("隐藏", coded(t).contains("^l^k"))
    }
    run {
        val t = term(bytes = "\u001b[2mD")
        ok("变暗", coded(t).contains("^l^h"))
    }
    run {
        val t = term(bytes = "\u001b[3mA\u001b[mB")
        ok("裸 \\e[m 也复位斜体", !coded(t).substringAfter("A", "").contains("^n"))
    }
    run {
        val t = term(bytes = "\u001b[1;4;9mA\u001b[mB")
        val tail = coded(t).substringAfter("A")
        ok("裸 \\e[m 复位粗体/下划线/删除线", !tail.contains("^g") && !tail.contains("^i") && !tail.contains("^j"))
    }

    println("== 行编辑与滚动 ==")
    run {
        val t = term(cols = 10, rows = 5, bytes = "AAAA\r\nBBBB\r\nCCCC\r\nDDDD\r\nEEEE\u001b[1;1H\u001b[2;4r\u001b[S")
        eq("DECSTBM 区内上滚：顶行保留", "AAAA", plainLine(t, 0))
        eq("DECSTBM 区内上滚：区内内容上移", "CCCC", plainLine(t, 1))
    }
    run {
        val t = term(cols = 10, rows = 5, bytes = "A\r\nB\r\nC\r\nD\r\nE\u001b[2;1H\u001b[L")
        eq("IL 插入空行", "", plainLine(t, 1))
        eq("IL 后续行下移", "B", plainLine(t, 2))
    }
    run {
        val t = term(cols = 10, rows = 5, bytes = "A\r\nB\r\nC\r\nD\r\nE\u001b[2;1H\u001b[M")
        eq("DL 删除行", "C", plainLine(t, 1))
    }
    run {
        val t = term(bytes = "x\u001b[3b")
        eq("REP 重复", "xxxx", plainLine(t, 0))
    }
    run {
        val t = term(bytes = "ABCDE\u001b[1;1H\u001b[4hXY")
        eq("IRM 插入模式", "XYABCDE", plainLine(t, 0))
    }
    run {
        val t = term(cols = 10, rows = 3, bytes = "\u001b[?7l1234567890AB")
        eq("DECAWM 关闭后末列覆盖", "123456789B", plainLine(t, 0))
    }

    println("== 字符集与宽字符 ==")
    run {
        val t = term(bytes = "\u001b(0lqk\u001b(BX")
        eq("DEC 画线字符集", "┌─┐X", plainLine(t, 0))
    }
    run {
        val t = term(bytes = "中")
        ok("CJK 宽字符编码", coded(t).contains("^W中"))
        eq("CJK 可见文字", "中", plainLine(t, 0))
    }

    println("== 复位与模式 ==")
    run {
        val t = term(bytes = "\u001b[41mX\u001b[1;1H\u001bc")
        eq("RIS 清屏", "", plainLine(t, 0))
    }
    run {
        val t = term(bytes = "\u001b[?2004h")
        ok("?2004 括号粘贴", t.bracketedPasteEnabled)
    }
    run {
        val t = term(bytes = "\u001b[2 q")
        eq("DECSCUSR 光标形状", 2, t.cursorShape)
    }

    println("== 查询应答 ==")
    run {
        val replies = ArrayList<String>()
        val t = AnsiTerminal(80, 24)
        t.onReply = { replies.add(it.replace("\u001b", "ESC")) }
        t.write("\u001b[3;5H\u001b[6n\u001b[c")
        eq("DSR 6n", "ESC[3;5R", replies.getOrNull(0))
        eq("DA", "ESC[?1;2c", replies.getOrNull(1))
    }

    println("== OSC ==")
    run {
        val t = term(bytes = "\u001b]0;标题\u0007")
        eq("OSC 0 标题", "标题", t.title)
    }
    run {
        val t = term(bytes = "\u001b]8;;https://x\u0007L\u001b]8;;\u0007")
        ok("OSC 8 链接编码", coded(t).contains("^Lhttps://x^:"))
    }
    run {
        val t = term(bytes = "\u001b]133;A\u0007prompt$ ")
        ok("OSC 133 命令起点", t.promptMarks().isNotEmpty())
    }
    run {
        val t = term(bytes = "\u001b]3008;user=u1;hostname=h1;cwd=/tmp\u0007")
        eq("OSC 3008 用户", "u1", t.sessionUser)
        eq("OSC 3008 主机", "h1", t.sessionHost)
        eq("OSC 3008 目录", "/tmp", t.sessionCwd)
    }
    run {
        val got = ArrayList<String>()
        val t = AnsiTerminal(40, 5)
        t.onClipboardWrite = { got.add(it) }
        t.write("\u001b]52;c;" + java.util.Base64.getEncoder().encodeToString("hi".toByteArray()) + "\u0007")
        eq("OSC 52 写剪贴板", listOf("hi"), got)
    }

    println("== 分块输入 ==")
    run {
        val bytes = "\u001b[1m粗体\u001b[0m \u001b[38;2;1;2;3m真彩\u001b[0m \u001b[2;3Ha\u001b[K"
        val whole = AnsiTerminal(20, 5).also { it.write(bytes) }.render(0)
        var same = true
        for (chunk in listOf(1, 2, 3, 7, 13)) {
            val t = AnsiTerminal(20, 5)
            var i = 0
            while (i < bytes.length) {
                t.write(bytes.substring(i, minOf(bytes.length, i + chunk)))
                i += chunk
            }
            if (t.render(0) != whole) same = false
        }
        ok("按 1/2/3/7/13 字符分块结果一致", same)
    }

    println()
    println("通过 $passed，失败 $failed")
    if (failed > 0) kotlin.system.exitProcess(1)
}
