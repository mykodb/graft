package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.device.DeviceSnapshot
import cn.mykodb.graft.computer.device.DeviceView

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.luaj.vm2.LuaValue

class LuaSandboxTest {

    private fun sandbox(): Pair<LuaSandbox, MutableList<String>> {
        val lines = mutableListOf<String>()
        lateinit var box: LuaSandbox
        val api = LuaSystemApi(
            snapshot = { DeviceSnapshot() },
            queue = { it() },
            onHandler = { event, handler, _ -> box.registerHandler(event, handler) },
        )
        box = LuaSandbox(sink = { lines.add(it) }, installApi = api::install)
        return box to lines
    }

    @Test
    fun `print 写进输出，log 包已移除`() {
        val (box, lines) = sandbox()
        assertNull(box.run("print('hello')\nprint('boot ok')"))
        assertEquals(listOf("hello", "boot ok"), lines)
        // log 模块已经拿掉（输出统一走 print / term.write），旧写法必须报错而不是静默
        assertNotNull(box.run("import('system.log').write('x')"))
    }

    @Test
    fun `死循环会被指令预算掐断`() {
        val (box, _) = sandbox()
        val started = System.nanoTime()
        val error = box.run("while true do end")
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertNotNull(error, "无限循环必须报错而不是挂住主线程")
        assertTrue(error!!.contains("instruction budget"), "错误信息应说明预算超限：$error")
        assertTrue(elapsedMs < 2_000, "预算生效必须在毫秒级，实际 ${elapsedMs}ms")
    }

    @Test
    fun `标准库可用但不含文件与 Java 入口`() {
        val (box, _) = sandbox()
        assertNull(
            box.run(
                """
                local t = {}
                for i = 1, 4 do t[i] = i * i end
                print(string.format('%d-%s', t[3], 'ok'))
                print(math.floor(3.7))
                """.trimIndent(),
            ),
        )
        assertNull(box.run("print(type(io), type(os), type(luajava), type(require))"))
    }

    @Test
    fun `脚本碰不到文件与 Java`() {
        val (box, _) = sandbox()
        assertNull(box.run("print(tostring(io) .. tostring(os) .. tostring(luajava) .. tostring(require))"))
        assertNotNull(box.run("local f = io.open('/etc/passwd'); f:close()"))
    }

    @Test
    fun `tick 是内置的让出函数，定时靠事件订阅`() {
        val (box, _) = sandbox()
        // 全局 tick(n) 是给程序协程用的 yield 辅助函数（sleep 的精确版）
        assertTrue(box.has("tick"))
        assertNotNull(box.run("tick(1)"), "主线程里没有协程，tick() 应该报错而不是静默")

        // 定时任务走事件：on("tick") 等价于 on("frame")
        val (box2, lines) = sandbox()
        assertNull(box2.run("event.on('tick', function(e) print('t' .. e.count) end)"))
        assertTrue(box2.hasHandler("frame"))
        assertNull(box2.dispatch("frame", LuaValue.valueOf(1)))
        assertEquals(listOf("t1"), lines)
    }

    @Test
    fun `墙钟预算会打断死循环`() {
        val (box, _) = sandbox()
        val started = System.nanoTime()
        val error = box.run(
            script = "while true do end",
            limit = 100_000_000,
            deadlineNanos = System.nanoTime() + 5_000_000L,
        )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertNotNull(error, "超时应该报错")
        assertTrue(error!!.contains("time budget"), "错误应说明是墙钟预算：$error")
        assertTrue(elapsedMs < 1_000, "墙钟预算要在毫秒级生效，实际 ${elapsedMs}ms")
    }

    @Test
    fun `事件会分发给 system event on 注册的处理器`() {
        val (box, lines) = sandbox()
        assertNull(box.run("sys.event.on('tick', function() print('tick!') end)"))
        // on("tick") 是 on("frame") 的别名：宿主投递的是 frame
        // frame 事件带一个 { tick = n } 的事件表
        val event = LuaValue.tableOf()
        event.set("tick", LuaValue.valueOf(7.0))
        assertNull(box.dispatch("frame", LuaValue.varargsOf(arrayOf<LuaValue>(event))))
        assertEquals(listOf("tick!"), lines)
        assertNull(box.dispatch("unknown"))
    }

    @Test
    fun `退出码：return n 与 exit(code) 都能记下来`() {
        // main chunk 的 return n 当作退出码
        val (box, _) = sandbox()
        box.pushProgramScope()
        assertNull(box.startProgram("return 7", 0))
        assertEquals(7, box.lastProgramCode)

        // exit(code) 记在当前帧上，清作用域时带出来
        val (box2, _) = sandbox()
        box2.pushProgramScope()
        box2.setExitCode(3)
        assertEquals(3, box2.clearProgramScope())

        // 没有退出码时是 null（和 0 区分开）
        val (box3, _) = sandbox()
        box3.pushProgramScope()
        assertNull(box3.clearProgramScope())
    }

    @Test
    fun `每个程序的全局变量互不可见`() {
        val (box, lines) = sandbox()

        box.pushProgramScope()
        assertNull(box.startProgram("x = 42\nleak = function() return 1 end", 0))
        box.clearProgramScope()

        box.pushProgramScope()
        assertNull(box.startProgram("print(tostring(x), tostring(leak))", 0))
        box.clearProgramScope()

        assertEquals(listOf("nil\tnil"), lines, "上一个程序的全局变量不该泄漏过来")
    }

    @Test
    fun `程序环境里仍然能用 sys 和标准库`() {
        val (box, lines) = sandbox()
        box.pushProgramScope()
        assertNull(box.startProgram("print(type(sys.device.list), string.format('%d', 7))", 0))
        box.clearProgramScope()
        assertEquals(listOf("function\t7"), lines)
    }

    @Test
    fun `require 从硬盘来源解析模块并缓存`() {
        val files = mapOf(
            "lib/util.lua" to "return { double = function(x) return x * 2 end }",
        )
        val lines = mutableListOf<String>()
        val box = LuaSandbox(sink = { lines.add(it) }, moduleLoader = { files[it] })

        assertNull(
            box.run(
                """
                local u = require("lib/util")
                print(u.double(21))
                """.trimIndent(),
            ),
        )
        assertEquals(listOf("42"), lines)

        // 第二次 require 命中 package.loaded，不重复执行
        assertNull(box.run("require('lib/util'); print('cached')"))
        assertEquals(listOf("42", "cached"), lines)
    }

    @Test
    fun `没有硬盘来源时 require 不存在`() {
        val (box, _) = sandbox()
        assertNull(box.run("print(type(require))"))
    }

    @Test
    fun `sys 包按能力划分并且模块都在`() {
        val snapshot = DeviceSnapshot(
            devices = listOf(DeviceView("lamp@0,0,0", "lamp", mapOf("on" to false))),
            energy = 500,
            capacity = 1000,
        )
        val queued = mutableListOf<() -> Unit>()
        val lines = mutableListOf<String>()
        val api = LuaSystemApi(
            snapshot = { snapshot },
            queue = { queued.add(it) },
            onHandler = { _, _, _ -> },
            capabilities = { setOf("net") },
        )
        val box = LuaSandbox(sink = { lines.add(it) }, installApi = api::install)

        assertNull(
            box.run(
                """
                local dev = sys.device
                local power = sys.power
                print(power.energy(), power.capacity())
                local lamp = dev.get("lamp@0,0,0")
                print(lamp:state().on)
                lamp:on()
                print(dev.list()[1].type)
                """.trimIndent(),
            ),
        )

        assertEquals(listOf("500\t1000", "false", "lamp"), lines)
        assertEquals(1, queued.size)
    }

    @Test
    fun `未知包会报错`() {
        val (box, _) = sandbox()
        assertNotNull(box.run("import('system.nope')"))
    }
}
