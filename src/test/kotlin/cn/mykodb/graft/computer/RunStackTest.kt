package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.device.DeviceSnapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.luaj.vm2.LuaValue

/**
 * 返回栈：`run()` 挂起父程序、子程序结束后弹栈恢复，并把退出码交还。
 */
class RunStackTest {

    private fun newBox(files: Map<String, String>, lines: MutableList<String>): LuaSandbox {
        lateinit var box: LuaSandbox
        val api = LuaSystemApi(
            snapshot = { DeviceSnapshot() },
            queue = { it() },
            onHandler = { _, _, _ -> },
            capabilities = { setOf("drive") },
            spawnerProvider = { { path, _: org.luaj.vm2.LuaValue? -> if (files.containsKey(path)) null else "no such file: $path" } },
            exitHandler = { code -> box.setExitCode(code) },
        )
        box = LuaSandbox(sink = { lines.add(it) }, installApi = api::install)
        box.spawner = { path, _ -> if (files.containsKey(path)) null else "no such file: $path" }
        box.spawnSource = { path -> files[path] }
        return box
    }

    private fun runToEnd(box: LuaSandbox, frames: Int = 20) {
        repeat(frames) {
            if (!box.programAlive()) return
            box.resumeProgram(1)
        }
    }

    @Test
    fun `子程序结束后父程序拿到退出码`() {
        val lines = mutableListOf<String>()
        val box = newBox(
            mapOf(
                "main.lua" to """
                    print("parent-start")
                    local code = run("child.lua")
                    print("child-code=" .. tostring(code))
                    print("parent-end")
                """.trimIndent(),
                "child.lua" to """
                    print("child-run")
                    exit(3)
                """.trimIndent(),
            ),
            lines,
        )
        box.pushProgramScope()
        assertNull(box.startProgram(boxSource(box, "main.lua"), 1))
        runToEnd(box)

        assertEquals(
            listOf("parent-start", "child-run", "child-code=3", "parent-end"),
            lines,
        )
    }

    @Test
    fun `子程序不存在时 run 返回错误`() {
        val lines = mutableListOf<String>()
        val box = newBox(
            mapOf(
                "main.lua" to """
                    local code, err = run("missing.lua")
                    print(tostring(code) .. "|" .. tostring(err))
                """.trimIndent(),
            ),
            lines,
        )
        box.pushProgramScope()
        assertNull(box.startProgram(boxSource(box, "main.lua"), 1))
        runToEnd(box)
        assertEquals(listOf("nil|no such file: missing.lua"), lines)
    }

    @Test
    fun `子程序通过 run 的第二个参数拿到 arg 表`() {
        val lines = mutableListOf<String>()
        val box = newBox(
            mapOf(
                "main.lua" to """
                    local code = run("echo.lua", {"hello", "world"})
                    print("code=" .. tostring(code))
                """.trimIndent(),
                "echo.lua" to """
                    print("n=" .. #arg)
                    print("first=" .. arg[1])
                    exit(0)
                """.trimIndent(),
            ),
            lines,
        )
        box.pushProgramScope()
        assertNull(box.startProgram(boxSource(box, "main.lua"), 1))
        runToEnd(box)
        assertEquals(listOf("n=2", "first=hello", "code=0"), lines)
    }

    @Test
    fun `不带 args 的子程序 arg 为 nil`() {
        val lines = mutableListOf<String>()
        val box = newBox(
            mapOf(
                "main.lua" to "run('probe.lua')",
                "probe.lua" to "print(tostring(arg))",
            ),
            lines,
        )
        box.pushProgramScope()
        assertNull(box.startProgram(boxSource(box, "main.lua"), 1))
        runToEnd(box)
        assertEquals(listOf("nil"), lines)
    }

    /**
     * 前台程序退出回收：父程序（shell）注册 key + fg_exit，子程序（前台）注册 key。
     * 子程序自撤 key handler 后，宿主做"清空 scope/还屏/通知 fg_exit"那一套回收，
     * 父程序应收到 fg_exit 并可重画提示符。
     */
    @Test
    fun `前台程序退出后父程序收到 fg_exit 并保留自身 handler`() {
        val lines = mutableListOf<String>()
        lateinit var box: LuaSandbox
        val api = LuaSystemApi(
            snapshot = { DeviceSnapshot() },
            queue = { it() },
            onHandler = { e, h, _ -> box.registerHandler(e, h) },
            offHandler = { e, fn -> if (fn == null) box.clearHandlers(e) else box.removeHandler(e, fn) },
            exitHandler = { c -> box.setExitCode(c) },
            capabilities = { setOf("drive") },
        )
        box = LuaSandbox(sink = { lines.add(it) }, installApi = api::install)

        // 父程序（shell）：注册 key + fg_exit
        box.pushProgramScope()
        box.run(
            """
            event.on("key", function(e) print("shell-key") end)
            event.on("fg_exit", function() print("SHELL-FG-EXIT") end)
            """.trimIndent(),
        )
        assertEquals(2, box.programScopeHandlerCount())
        val shellDepth = box.scopeDepth()

        // 子程序（前台）：注册 key；再自撤（模拟 edit Ctrl+D 的 event.off）
        box.pushProgramScope()
        box.run(
            """
            local f = function(e) print("child-key") end
            event.on("key", f)
            event.off("key", f)
            """.trimIndent(),
        )
        // 子 scope 现在 0 个 handler，宿主回收它：
        assertEquals(0, box.programScopeHandlerCount())
        box.clearProgramScope()   // L571 的 clearProgramScope
        assertEquals(shellDepth, box.scopeDepth(), "回收后应回到父 scope 深度")

        // 宿主再通知 fg_exit：父程序的 fg_exit handler 应被调用
        val err = box.dispatchProgram("fg_exit", LuaValue.NONE)
        assertEquals(null, err)
        // 父程序自身的 key handler 还在（shell 没死）
        assertEquals(2, box.programScopeHandlerCount(), "shell 自己的 handler 应保留")
    }

    private fun boxSource(box: LuaSandbox, path: String): String =
        box.spawnSource!!.invoke(path)!!
}
