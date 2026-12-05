package cn.mykodb.graft.computer.terminal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * 折行与换行的列语义。
 *
 * 真实终端里 LF 只下移、不动列；但脚本（比如 gsh 的 `ls`、`cat`）几乎只写 `\n`。
 * 如果一行恰好折到右边界，下一段就会从中间列开始，错位一路累积
 * （表现为提示符越来越靠右、日志被劈成两半）。这里锁住"LF 一律回到行首"。
 */
class AnsiTerminalWrapTest {

    private companion object {
        /**
         * 样式令牌：`§!` 开头是背景（`§!-` 默认 / `§!r` 调色板 / `§!#rrggbb`），
         * `§` 直接跟字母是前景（`§r` 默认 / `§a` 调色板），`§#rrggbb` 是真彩，
         * `§l`/`§g..§m` 是文字属性，`§e`+`§L<url>§:` 是链接。
         */
        val STYLE = Regex(
            "\u00a7!-(?![-r])|\u00a7!#[0-9a-f]{6}|\u00a7![ra-z0-9]{1,2}|\u00a7#[0-9a-f]{6}|\u00a7[Le:]|\u00a7[a-zA-Z]",
        )
    }

    /** 去掉 render 输出的 §色/§!底/§l 属性/§e 链接等样式令牌，只留正文。 */
    private fun stripStyle(line: String): String = STYLE.replace(line, "")

    /** 渲染出的每一行（保留行内空白，尾部补齐的空格去掉）。 */
    private fun rows(t: AnsiTerminal): List<String> =
        t.render().lines().map { stripStyle(it).trimEnd(' ') }

    @Test
    fun `行内折行后换行应从行首继续`() {
        val t = AnsiTerminal(cols = 26, rows = 6)
        t.write("gsh> ")
        for (name in listOf("readme.md", "config.lua", "main.lua")) t.write("$name  ")
        t.write("\n")
        t.write("gsh> next")

        val lines = rows(t)
        assertEquals("gsh> readme.md  config.lua", lines[0])
        assertEquals("  main.lua", lines[1], "折行后的续行不该吃掉提示符的列")
        assertEquals("gsh> next", lines[2], "换行后提示符必须回到第 0 列")
    }

    @Test
    fun `超长单行被拆开后每段都从第零列开始`() {
        val t = AnsiTerminal(cols = 20, rows = 6)
        val message = "gsh: /rom/gsh.lua:45 script exceeded time budget"
        t.write(message + "\n")
        t.write("gsh> ")

        // 去掉尾空格再拼（段尾的补齐空格不是文本内容）
        val raw = t.render().lines().map { stripStyle(it) }
        val rebuilt = raw.take(3).map { it.trimEnd(' ') }.joinToString("")
        assertEquals(message, rebuilt, "折行只是视觉换行，拼回去应等于原文本")
        assertEquals("gsh>", rows(t)[3], "最后一段的下一行应是干净的提示符")
    }
}