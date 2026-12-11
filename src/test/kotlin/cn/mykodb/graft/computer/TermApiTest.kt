package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.drive.ScriptSource
import cn.mykodb.graft.computer.scheduler.LuaScheduler
import cn.mykodb.graft.computer.scheduler.SchedulerConfig
import cn.mykodb.graft.computer.scheduler.SlotState
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * CC 语义的 `term` API：坐标 1 基、`getSize()` 返回 w,h、颜色用位掩码、越界报错。
 */
class TermApiTest {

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
        org.junit.jupiter.api.Assertions.fail<Unit>("调度器在 ${timeoutMs}ms 内没有稳定下来")
    }

    private fun runScript(script: String): String {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 2000, globalMsPerTick = 4000)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = LuaComputerTask("term-api", FakeSource(mapOf("prog.lua" to script))).apply {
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
            // 自定义程序放进盘里，用 shell 的 run 命令执行
            task.feedShell("run prog.lua")
            pump(6)
            repeat(1) {
                scheduler.post(id, "frame")
                scheduler.onServerTick()
                awaitSettled(scheduler)
            }
            return task.terminalView(-1).output
        }
    }

    @Test
    fun `term 与 CC 一致的坐标与尺寸`() {
        val out = runScript(
            """
            term.clear()
            term.setCursorPos(3, 2)
            term.setTextColor(colors.red)
            term.write("X")
            term.setBackgroundColor(colors.blue)
            term.write("Y")
            local w, h = term.getSize()
            local x, y = term.getCursorPos()
            print(w .. "x" .. h .. " " .. x .. "," .. y)
            """.trimIndent(),
        )
        assertTrue(out.contains("80x24 5,2"), "getSize/getCursorPos 应为 80x24 5,2，实际=\n$out")
        assertTrue(out.contains("X") && out.contains("Y"), "应写入 X/Y，实际=\n$out")
    }

    @Test
    fun `颜色越界与坐标越界都报错`() {
        val out = runScript(
            """
            local ok1, err1 = pcall(function() term.setTextColor(0) end)
            print(tostring(ok1), tostring(err1))
            local ok2, err2 = pcall(function() term.setCursorPos(999, 1) end)
            print(tostring(ok2), tostring(err2))
            """.trimIndent(),
        )
        assertTrue(out.contains("Colour out of range"), "颜色越界应报错，实际=\n$out")
        assertTrue(out.contains("Position out of range"), "坐标越界应报错，实际=\n$out")
    }
}
