package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.drive.DriveUsage
import cn.mykodb.graft.computer.drive.FsProvider
import cn.mykodb.graft.computer.drive.Mount
import cn.mykodb.graft.computer.drive.MountedSource
import cn.mykodb.graft.computer.drive.ScriptSource
import cn.mykodb.graft.computer.drive.WriteResult
import cn.mykodb.graft.computer.scheduler.LuaScheduler
import cn.mykodb.graft.computer.scheduler.SchedulerConfig
import cn.mykodb.graft.computer.scheduler.SlotState
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.util.UUID

class LuaComputerTaskTest {

    private class FakeSource(private val files: Map<String, String>) : ScriptSource {
        override fun read(path: String): String? = files[path]

        override fun list(): List<String> = files.keys.toList()
    }

    private fun awaitSettled(scheduler: LuaScheduler, timeoutMs: Long = 3000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (scheduler.stats().none { it.state == SlotState.RUNNING }) return
            Thread.sleep(5)
        }
        fail<Unit>("调度器在 ${timeoutMs}ms 内没有稳定下来")
    }

    @Test
    fun `调度器驱动任务 boot 与 tick 事件`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 50, globalMsPerTick = 100)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask(
                "test",
                FakeSource(
                    mapOf(
                        "init.lua" to """
                            print("boot")
                            sys.event.on("tick", function() print("tick") end)
                        """.trimIndent(),
                    ),
                ),
            ).apply {
                // 固件引导用 fs.read 读 /init.lua（配置），所以测试机要有 drive 能力
                capabilities = setOf("drive")
                // 没有固件就开不了机：测试机装出厂固件
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)

            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)

            scheduler.post(id, "frame")
            scheduler.onServerTick()
            awaitSettled(scheduler)

            val output = task.outputText()
            assertTrue(output.contains("boot"), "缺少 boot 输出：$output")
            assertTrue(output.contains("tick"), "缺少 tick 输出：$output")
        }
    }

    @Test
    fun `死循环脚本不会拖住 tick 线程`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 2, globalMsPerTick = 8)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("loop", FakeSource(mapOf("init.lua" to "while true do end")))
                .apply {
                    capabilities = setOf("drive")
                    firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
                }
            scheduler.register(id, task)
            scheduler.post(id, "boot")

            val started = System.nanoTime()
            scheduler.onServerTick()
            val tickMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(tickMs < 40, "onServerTick 被脚本拖住了 ${tickMs}ms")

            awaitSettled(scheduler, 3000)
            assertTrue(task.outputText().contains("budget"), "应记录超时：${task.outputText()}")
        }
    }

    @Test
    fun `真机固件完整开机应落到 gsh 提示符（无盘）`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 2000, globalMsPerTick = 4000)).use { scheduler ->
            val id = UUID.randomUUID()
            // 没有盘：source 是空的（对应玩家截图里的 "drive unformatted"）
            val task = LuaComputerTask("boot-nodisk", FakeSource(emptyMap())).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            // 之后每轮喂 frame，让 resumeProgram 续上 run(gsh) 拉起的子程序
            repeat(10) {
                scheduler.post(id, "frame")
                scheduler.onServerTick()
                awaitSettled(scheduler)
            }
            val out = task.outputText()
            assertTrue(out.contains("gsh>"), "开机后应出现 gsh 提示符，实际输出=\n$out")
        }
    }

    @Test
    fun `真机固件开机后 ls 不应报 attempt to call nil`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 2000, globalMsPerTick = 4000)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("boot-ls", FakeSource(emptyMap())).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            repeat(3) {
                scheduler.post(id, "frame")
                scheduler.onServerTick()
                awaitSettled(scheduler)
            }

            // 敲 "ls" + 回车（按键在 runOnce 里被消费，命令进 pending 等下一帧）
            task.feedShell("ls")
            scheduler.post(id, "frame")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            repeat(2) {
                scheduler.post(id, "frame")
                scheduler.onServerTick()
                awaitSettled(scheduler)
            }

            val out = task.outputText()
            assertFalse(out.contains("attempt to call nil"), "ls 不应报 attempt to call nil，实际输出=\n$out")
        }
    }

    @Test
    fun `真机固件开机后 edit 不应报 cannot yield`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 2000, globalMsPerTick = 4000)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("boot-edit", FakeSource(emptyMap())).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            repeat(3) {
                scheduler.post(id, "frame")
                scheduler.onServerTick()
                awaitSettled(scheduler)
            }

            task.feedShell("edit e.txt")
            repeat(3) {
                scheduler.post(id, "frame")
                scheduler.onServerTick()
                awaitSettled(scheduler)
            }

            val out = task.outputText()
            assertFalse(out.contains("cannot yield"), "edit 不应报 cannot yield，实际输出=\n$out")
            assertFalse(out.contains("attempt to call nil"), "edit 不应报 attempt to call nil，实际输出=\n$out")
        }
    }

    @Test
    fun `真机固件在最低预算下 edit 也不应报 time budget`() {
        // cpu_u1 只有 1ms/50k 指令，而加载 edit.lua 要 5~17ms：
        // 命令是在 gsh 的 tick 回调里同步跑的，必须走前台预算，否则必然超时。
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 1, globalMsPerTick = 4)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("budget-edit", FakeSource(emptyMap())).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                cpuBudgetMs = 1
                cpuInstructionLimit = 100_000
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            repeat(4) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            task.feedShell("edit a.txt")
            repeat(6) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            val out = task.outputText()
            assertFalse(out.contains("time budget"), "1ms 预算下 edit 也不该超时，实际输出=\n$out")
            assertTrue(out.contains("Ctrl+S"), "编辑器应当已经打开并画出状态栏，实际输出=\n$out")
        }
    }

    @Test
    fun `编辑中文不应报 bad argument`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 2000, globalMsPerTick = 4000)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("probe-edit", FakeSource(mapOf("a.txt" to "hello\n"))).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            task.feedShell("edit a.txt")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            // 走真实字节通道：中文、emoji（代理对）、控制字节、方向键
            for (chunk in listOf(
                cn.mykodb.graft.computer.terminal.TerminalInput.key(0, 0x4E2D, false),
                cn.mykodb.graft.computer.terminal.TerminalInput.key(0, 0x1F600, false),
                cn.mykodb.graft.computer.terminal.TerminalInput.key(0, 'a'.code, false),
            )) {
                task.feedInput(chunk)
                repeat(2) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }
            }

            val out = task.outputText()
            assertFalse(out.contains("bad argument"), "编辑中文不该报 bad argument，实际=\n$out")
            // 中文按 UTF-8 写进去了（终端渲染会带样式令牌，这里只看原始码点）
            assertTrue(out.contains("\u4e2d"), "中文应当出现在编辑器里，实际=\n$out")
        }
    }

    /** 编辑器里回车：新行内容要落在下一行，不能把整屏往上顶。 */
    @Test
    fun `编辑器里回车不应把内容顶出屏幕`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 2000, globalMsPerTick = 4000)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("probe-enter", FakeSource(mapOf("a.txt" to "hello\nworld\n"))).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            task.feedShell("edit a.txt")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            // 先把光标移到行尾（End），再回车
            task.feedInput("\u001b[F")
            repeat(2) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }
            task.feedInput("\r")
            repeat(2) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }
            task.feedInput("abc")
            repeat(2) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            val out = task.outputText()
            val rows = out.split("\n")
            val header = rows.indexOfFirst { it.contains("hello") }
            assertTrue(header >= 0, "hello 应仍在屏幕上，实际=\n$out")
            assertTrue(
                rows.drop(header + 1).take(2).any { it.contains("abc") },
                "回车后输入的 abc 应紧跟在下一行附近，实际=\n$out",
            )
        }
    }

    /**
     * 光标叠字回归：敲完 sadAb 后光标应停在 b **之后**（第 5 列，0 基），
     * 而不是叠在 b 上（第 4 列）。根因是 edit.lua 的 col（0 起字节偏移）
     * 传给 col_of_byte（1 起位置）时少 +1，导致行尾光标定位到最后一个字上。
     */
    @Test
    fun `编辑器行尾光标应落在最后一个字之后`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 2000, globalMsPerTick = 4000)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("probe-cursor", FakeSource(mapOf("a.txt" to ""))).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            task.feedShell("edit a.txt")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            // 逐键慢喂 + flush，确保每键都派发并渲染
            for (ch in "sadAb") {
                task.feedInput(ch.toString())
                repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }
                task.outputText()
            }
            val v = task.terminalView(-1)
            // sadAb 占 5 列（0..4），光标应在第 5 列（b 之后），不是第 4 列（b 上）
            org.junit.jupiter.api.Assertions.assertEquals(
                5, v.cursorCol,
                "敲完 sadAb 光标应落在 b 之后（col=5），实际=${v.cursorCol}，row=${v.cursorRow}",
            )
        }
    }

    /**
     * 退格回归：col 是 0 起字节偏移，光标前那个字符的末字节在 1 起下标 col 处。
     * 曾经写成 `local from = col - 1`，只剩一个字符时 from 变成 0 →
     * `line:sub(1, -1)` 返回整行，看着就是「最后一个字符删不掉」；
     * 多字符时又会一次删掉两个字符。
     */
    @Test
    fun `编辑器退格一次应只删一个字符`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 2000, globalMsPerTick = 4000)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("probe-backspace", FakeSource(mapOf("a.txt" to "ab"))).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            task.feedShell("edit a.txt")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            // End：光标到行尾（col=2）
            task.feedInput("\u001b[F")
            repeat(2) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            // 退格一次，应只删掉末尾的 b
            task.feedInput("\u007f")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }
            task.outputText() // 等终端写入线程把这帧刷进网格，避免读到上一帧
            assertEquals("a", bodyFirstRow(task), "退格一次应只删掉 b，实际首行不是 a")

            // 再退格一次，最后一个字符必须能删掉（回归点）
            task.feedInput("\u007f")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }
            task.outputText()
            assertEquals("", bodyFirstRow(task), "只剩一个字符时退格应能删掉它，实际首行仍非空")
        }
    }

    @Test
    fun `开机同一次唤醒里按下的键不应超预算`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 1, globalMsPerTick = 1)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("probe-boot-key", FakeSource(emptyMap())).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            scheduler.post(id, "boot")
            // 玩家一开屏就敲键：输入与开机落在同一次唤醒
            task.feedInput("a")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            task.outputText()
            assertFalse(
                task.outputText().contains("time budget"),
                "开机同拍按键不应超预算：${task.outputText()}",
            )
        }
    }

    @Test
    fun `编辑器退出回 shell 后第一次敲键不应超预算`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 2, globalMsPerTick = 8)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("probe-exit-key", FakeSource(mapOf("a.txt" to ""))).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            task.feedShell("edit a.txt")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            task.feedInput("ab")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            // Ctrl+S 保存
            task.feedInput("\u0013")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            // Ctrl+D 退出编辑器
            task.feedInput("\u0004")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }

            // 回到 shell 后敲的第一个字符
            task.feedInput("x")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }
            val out = task.outputText()
            assertFalse(out.contains("time budget"), "退出编辑器后首键不应超预算：$out")
            assertTrue(out.contains("gsh> x"), "退出编辑器后提示符与回声应恢复：$out")

            // 先把 "x" 提交掉，再跑一条命令：命令结束后提示符必须重新画出来
            task.feedInput("\r")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }
            task.feedShell("help")
            repeat(3) { scheduler.post(id, "frame"); scheduler.onServerTick(); awaitSettled(scheduler) }
            val rows = task.outputText().lines().map { stripStyleTokens(it).trimEnd() }.filter { it.isNotEmpty() }
            assertTrue(rows.last().endsWith("gsh>"), "命令结束后应重新画出提示符：${rows.takeLast(3)}")
        }
    }

    /** 取正文第一行的可见文本（去掉 § 样式令牌）。 */
    private fun bodyFirstRow(task: LuaComputerTask): String =
        task.terminalView(-1).output.lines().firstOrNull().orEmpty()
            .let { stripStyleTokens(it) }
            .trimEnd()

    /** §7 这类颜色、§!- 背景、§r 复位都是 2~3 字符令牌，逐个跳过。 */
    private fun stripStyleTokens(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] == '\u00a7' && i + 1 < s.length) {
                i += when {
                    s[i + 1] == '!' -> 3
                    s[i + 1] == '#' -> 8
                    else -> 2
                }
            } else {
                sb.append(s[i])
                i++
            }
        }
        return sb.toString()
    }

    /** 内存里的假盘：挂载表更新后立刻能读到里面的文件。 */
    private class FakeProvider(private val files: MutableMap<String, String>) : FsProvider {
        override val alive: Boolean get() = true

        override fun list(relative: String): List<String> {
            val prefix = relative.trim('/').let { if (it.isEmpty()) "" else "$it/" }
            return files.keys
                .filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix) }
                .filter { it.isNotEmpty() }
                .map { if (it.contains('/')) it.substringBefore('/') + "/" else it }
                .distinct()
                .sorted()
        }

        override fun read(relative: String): String? = files[relative.trim('/')]

        override fun write(relative: String, content: String): WriteResult {
            files[relative.trim('/')] = content
            return WriteResult.OK
        }

        override fun delete(relative: String): Boolean = files.remove(relative.trim('/')) != null

        override fun usage(): DriveUsage = DriveUsage(files.size, files.values.sumOf { it.length }, 1_000_000)
    }

    @Test
    fun `新盘格式化后挂载表原地更新，运行中的程序不用重启就能看到`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 50, globalMsPerTick = 100)).use { scheduler ->
            val id = UUID.randomUUID()
            val files = mutableMapOf<String, String>()
            val source = MountedSource(emptyList())
            val task = LuaComputerTask("test", source).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            fun pump(times: Int = 3) {
                repeat(times) {
                    scheduler.post(id, "frame")
                    scheduler.onServerTick()
                    awaitSettled(scheduler)
                }
            }

            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            // 固件里的 run("/rom/gsh.lua") 是 spawn 出来的子程序，要靠 frame 续上
            pump(10)
            assertTrue(task.outputText().contains("gsh>"), "开机应落到 shell：${task.outputText()}")

            // 在 REPL 里留一个全局变量：中途要是重启过，变量就没了
            task.feedShell("lua"); pump()
            task.feedShell("marker = 424242"); pump()
            task.feedShell("exit()"); pump()

            // 第一次写入才格式化：这一刻盘才真正挂到 "/" 上（以前这里会换来源→重启）
            files["hello.txt"] = "hello from disk"
            source.update(listOf(Mount("/", FakeProvider(files))))
            pump()

            task.feedShell("cat /hello.txt"); pump()
            assertTrue(task.outputText().contains("hello from disk"), "挂载后应立即读到盘里的文件：${task.outputText()}")

            task.feedShell("lua"); pump()
            task.feedShell("print(marker + 1)"); pump()
            task.feedShell("exit()"); pump()
            assertTrue(
                stripStyleTokens(task.outputText()).contains("424243"),
                "挂载表更新不应重启正在运行的程序（全局变量要还在）：${task.outputText()}",
            )
        }
    }

    @Test
    fun `ls 能看见目录，cd 能进目录且 pwd 正确`() {
        val files = mutableMapOf("a.txt" to "A", "dir/b.txt" to "B", "dir/sub/c.txt" to "C")
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 50, globalMsPerTick = 100)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("test", MountedSource(listOf(Mount("/", FakeProvider(files))))).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            fun pump(times: Int = 3) {
                repeat(times) {
                    scheduler.post(id, "frame")
                    scheduler.onServerTick()
                    awaitSettled(scheduler)
                }
            }
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            pump(10)

            fun rows(): List<String> = stripStyleTokens(task.outputText())
                .lines().map { it.trimEnd() }.filter { it.isNotEmpty() }

            task.feedShell("ls")
            pump()
            assertTrue(
                rows().any { it.trim() == "a.txt  dir/  rom/" },
                "根目录应同时列出文件和目录（目录带 /）：${rows().takeLast(3)}",
            )

            // 以前 cwd 会被拼两次（dir/dir/），进目录后 ls 是空的
            task.feedShell("cd dir")
            pump()
            task.feedShell("ls")
            pump()
            assertTrue(
                rows().any { it.contains("b.txt") && it.contains("sub/") },
                "进目录后 ls 应列出该目录的内容：${rows().takeLast(3)}",
            )

            task.feedShell("pwd")
            pump()
            assertTrue(rows().any { it.trim() == "dir" }, "pwd 应显示当前目录：${rows().takeLast(3)}")

            task.feedShell("cd ..")
            pump()
            task.feedShell("pwd")
            pump()
            assertTrue(rows().takeLast(2).any { it.trim() == "/" }, "cd .. 应回到根：${rows().takeLast(3)}")

            task.feedShell("cd dir/sub")
            pump()
            task.feedShell("pwd")
            pump()
            assertTrue(rows().any { it.trim() == "dir/sub" }, "应能直接 cd 进二级目录：${rows().takeLast(3)}")
        }
    }

    @Test
    fun `根目录 ls 应看得见 rom，能 cd 进去并列固件`() {
        val files = mutableMapOf("a.txt" to "A")
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 50, globalMsPerTick = 100)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("test", MountedSource(listOf(Mount("/", FakeProvider(files))))).apply {
                capabilities = setOf("terminal", "drive")
                hasTerminal = true
                firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            }
            scheduler.register(id, task)
            fun pump(times: Int = 3) {
                repeat(times) {
                    scheduler.post(id, "frame")
                    scheduler.onServerTick()
                    awaitSettled(scheduler)
                }
            }
            scheduler.post(id, "boot")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            pump(10)

            fun rows(): List<String> = stripStyleTokens(task.outputText())
                .lines().map { it.trimEnd() }.filter { it.isNotEmpty() }

            task.feedShell("ls")
            pump()
            assertTrue(rows().any { it.trim() == "a.txt  rom/" }, "盘根应把 rom 当目录列出来：${rows().takeLast(3)}")

            task.feedShell("cd rom")
            pump()
            task.feedShell("ls")
            pump()
            assertTrue(
                rows().any { it.contains("gsh.lua") && it.contains("edit.lua") },
                "cd rom 后应列出固件文件：${rows().takeLast(3)}",
            )

            task.feedShell("cat init.lua")
            pump()
            assertTrue(rows().any { it.contains("/rom/gsh.lua") }, "在 /rom 里 cat 相对路径应读到固件：${rows().takeLast(3)}")
            assertFalse(rows().any { it.startsWith("cat: no such file") }, "不应报找不到文件：${rows().takeLast(3)}")

            task.feedShell("cd ..")
            pump()
            task.feedShell("pwd")
            pump()
            assertTrue(rows().takeLast(2).any { it.trim() == "/" }, "cd .. 应回到根：${rows().takeLast(3)}")
        }
    }
}
