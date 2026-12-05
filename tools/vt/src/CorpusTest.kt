package vt

import cn.mykodb.graft.computer.terminal.AnsiTerminal
import java.io.File

/**
 * 真实会话回归：corpus 目录下的 .raw 是抓下来的字节流，渲染结果存在同名 .screen。
 *
 * - 首次运行或带 --update：重新生成基线
 * - 平时：逐字比对，任何变化都会报出来
 * 文件名里的 `_100x30` 指定尺寸，默认 80x24。
 */
fun main(args: Array<String>) {
    val update = args.contains("--update")
    val dir = File(args.firstOrNull { !it.startsWith("--") } ?: "corpus")
    if (!dir.isDirectory) {
        println("没有 corpus 目录：${dir.absolutePath}")
        return
    }
    var pass = 0
    var fail = 0
    dir.listFiles { f -> f.name.endsWith(".raw") }?.sortedBy { it.name }?.forEach { raw ->
        val match = Regex("_(\\d+)x(\\d+)").find(raw.nameWithoutExtension)
        val cols = match?.groupValues?.get(1)?.toIntOrNull() ?: 80
        val rows = match?.groupValues?.get(2)?.toIntOrNull() ?: 24

        val terminal = AnsiTerminal(cols, rows)
        terminal.write(raw.readText())
        val got = terminal.render(terminal.topLine)

        val screen = File(dir, raw.nameWithoutExtension + ".screen")
        when {
            update || !screen.exists() -> {
                screen.writeText(got)
                pass++
                println("  ~ ${raw.name} 基线已生成（${cols}x$rows）")
            }
            screen.readText() == got -> {
                pass++
                println("  ✓ ${raw.name}")
            }
            else -> {
                fail++
                println("  ✗ ${raw.name} 渲染结果变了（确认无误后跑 --update）")
            }
        }
    }
    println()
    println("样本通过 $pass，失败 $fail")
    if (fail > 0) kotlin.system.exitProcess(1)
}
