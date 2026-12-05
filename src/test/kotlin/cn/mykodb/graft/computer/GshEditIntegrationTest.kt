package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.device.DeviceSnapshot
import cn.mykodb.graft.computer.drive.WriteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.luaj.vm2.LuaValue

/**
 * gsh → edit 的整链路：真实的 gsh.lua / edit.lua 从固件 ROM 加载，
 * 用 in-memory 盘 + 捕获终端跑，验证交互编辑与保存真的写盘。
 *
 * runFile 复刻 LuaComputerTask 的真实实现（blocking path——真机 `run()` 默认走它），
 * 事件投递用 box.dispatch("key", …)。
 */
class GshEditIntegrationTest {

    private class Host {
        val disk = mutableMapOf<String, String>()
        val term = StringBuilder()
        var cwd = ""
        lateinit var box: LuaSandbox

        fun rom(name: String): String {
            val text = javaClass.getResourceAsStream("/data/graft/graft/firmware/$name")
                ?.bufferedReader()?.use { it.readText() }
                ?: error("固件资源缺失: /data/graft/graft/firmware/$name")
            return text
        }

        fun sourceFor(path: String): String? {
            val p = path.trimStart('/')
            return when {
                p == "rom/gsh.lua" -> rom("gsh.lua")
                p == "rom/edit.lua" -> rom("edit.lua")
                p == "rom/init.lua" -> rom("init.lua")
                else -> disk[p]
            }
        }

        private fun keyName(code: Int): String {
            return when (code) {
                257 -> "enter"; 335 -> "kp_enter"; 258 -> "tab"; 259 -> "backspace"
                261 -> "delete"; 263 -> "left"; 262 -> "right"; 265 -> "up"; 264 -> "down"
                268 -> "home"; 269 -> "end"
                in 65..90 -> ('a' + (code - 65)).toString()
                in 48..57 -> (code - 48).toString()
                else -> "#$code"
            }
        }

        fun key(code: Int, codepoint: Int = 0, ctrl: Boolean = false): LuaValue {
            val t = LuaValue.tableOf()
            t.set("name", LuaValue.valueOf(keyName(code)))
            t.set("key", LuaValue.valueOf(code))
            t.set("codepoint", LuaValue.valueOf(codepoint))
            t.set("ctrl", LuaValue.valueOf(ctrl))
            t.set("shift", LuaValue.FALSE)
            t.set("alt", LuaValue.FALSE)
            return t
        }

        /** 服务器 tick 计数：gsh 的待执行队列靠 tick 回调消费。 */
        var frame = 0L

        /** 投一帧（等价于 LuaComputerTask 每 tick 派发的 "frame" 事件）。 */
        fun tick(box: LuaSandbox) {
            frame++
            val ev = LuaValue.tableOf()
            ev.set("tick", LuaValue.valueOf(frame.toDouble()))
            box.dispatch("frame", LuaValue.varargsOf(arrayOf<LuaValue>(ev)), deadlineNanos = Long.MAX_VALUE)
            if (box.programAlive()) box.resumeProgram(frame, deadlineNanos = Long.MAX_VALUE)
        }

        /** 回车并让命令真正跑起来（命令是排进 tick 队列执行的）。 */
        fun enter(box: LuaSandbox) {
            box.dispatch("key", key(257), deadlineNanos = Long.MAX_VALUE)
            tick(box)
        }

        // 逐字敲一行（字母走 codepoint）+ 回车
        fun type(box: LuaSandbox, text: String) {
            for (ch in text) {
                if (ch == ' ') box.dispatch("key", key(32, 32), deadlineNanos = Long.MAX_VALUE)
                else box.dispatch("key", key(0, ch.code), deadlineNanos = Long.MAX_VALUE)
            }
            enter(box)
        }

        fun runFile(path: String, argValue: LuaValue?): Pair<Int?, String?> {
            val text = sourceFor(path) ?: return null to "no such file: $path"
            if (LuaApiManifest.firstProblem(text) != null) {
                return null to "unknown api: ${LuaApiManifest.firstProblem(text)} ($path)"
            }
            box.pushProgramScope()
            if (argValue != null) box.injectArg(argValue)
            box.lastProgramCode = null
            val error = box.run(text, deadlineNanos = Long.MAX_VALUE)
            if (error != null) {
                box.clearProgramScope()
                return null to error
            }
            val code = box.lastProgramCode ?: 0
            if (box.programScopeHandlerCount() == 0) box.clearProgramScope()
            return code to null
        }

        val api = { globals: org.luaj.vm2.Globals ->
            val api = LuaSystemApi(
                snapshot = { DeviceSnapshot() },
                queue = { it() },
                onHandler = { event, handler, _ -> box.registerHandler(event, handler) },
                offHandler = { event, fn -> if (fn == null) box.clearHandlers(event) else box.removeHandler(event, fn) },
                offHandlerAnywhere = { fn -> box.removeHandlerAnywhere(fn) },
                exitHandler = { code -> box.setExitCode(code) },
                listFiles = { disk.keys.toList().sorted() },
                listPath = { p ->
                    val ptrim = p.trimStart('/')
                    if (ptrim == "rom" || ptrim.startsWith("rom/")) {
                        listOf("init.lua", "gsh.lua", "edit.lua").filter { "rom/$it".startsWith(ptrim) }
                    } else {
                        disk.keys.filter { it == ptrim || it.startsWith(ptrim + "/") }.toList().sorted()
                    }
                },
                readFile = { p ->
                    val ptrim = p.trimStart('/')
                    if (ptrim == "rom/init.lua") rom("init.lua")
                    else if (ptrim == "rom/gsh.lua") rom("gsh.lua")
                    else if (ptrim == "rom/edit.lua") rom("edit.lua")
                    else disk[ptrim]
                },
                currentCwd = { cwd },
                changeCwd = { next -> if (next.trim('/').isEmpty()) { cwd = ""; null } else "no such directory: $next" },
                runFile = { p, a -> runFile(p, a) },
                writeFile = { p, content -> disk[p.trimStart('/')] = content; WriteResult.OK },
                writeRaw = { text -> term.append(text) },
                capabilities = { setOf("terminal", "drive") },
                cols = 80,
                rows = 24,
            )
            api.install(globals)
        }
    }

    @Test
    fun `gsh 编辑并保存文件真的写进盘`() {
        val host = Host()
        host.box = LuaSandbox(sink = {}, installApi = host.api)
        val box = host.box

        // 开机：跑 init.lua → run("/rom/gsh.lua")（走 runFile / blocking path）
        box.pushProgramScope()
        host.runFile("/rom/init.lua", null)
        assertTrue(box.programScopeHandlerCount() > 0, "gsh 应该注册 key handler 接管输入")

        // `edit note.txt`
        host.type(box, "edit note.txt")

        // edit.lua 接管；敲两行内容
        host.typePure(box, "hello world")
        host.enter(box)   // 回车换行
        host.typePure(box, "second")

        // Ctrl+S 保存
        box.dispatch("key", host.key(83, ctrl = true), deadlineNanos = Long.MAX_VALUE)
        // Ctrl+D 退出
        box.dispatch("key", host.key(68, ctrl = true), deadlineNanos = Long.MAX_VALUE)

        assertEquals(
            listOf("hello world", "second"),
            host.disk["note.txt"]?.split("\n"),
            "编辑内容应写入盘上的 note.txt",
        )
    }

    @Test
    fun `gsh lua REPL 交互求值并退回 shell`() {
        val host = Host()
        host.box = LuaSandbox(sink = {}, installApi = host.api)
        val box = host.box

        box.pushProgramScope()
        host.runFile("/rom/init.lua", null)
        assertTrue(box.programScopeHandlerCount() > 0, "gsh 应该注册 key handler 接管输入")

        // 进入 lua REPL
        host.type(box, "lua")
        // 表达式：1 + 2 应打印 3
        host.type(box, "1 + 2")
        assertTrue(host.term.contains("3"), "表达式 1+2 应打印 3，实际输出:\n${host.term}")

        // 语句（无返回值，不打印）后再设个全局变量，验证 REPL 能赋值
        host.type(box, "answer = 42")
        host.type(box, "answer * 2")
        assertTrue(host.term.contains("84"), "answer*2 应打印 84，实际输出:\n${host.term}")

        // 错误只在 REPL 里显示，不崩 gsh
        host.type(box, "nil + 1")

        // 多行：for 循环写不完应续行（..> ），补上行再算
        host.type(box, "for i=1,3 do")
        host.type(box, "  term.write(i)")
        host.type(box, "end")
        host.type(box, "123 + 1")
        assertTrue(host.term.contains("124"), "多行 for 后 123+1 应打印 124，实际输出:\n${host.term}")

        // exit() 退回 gsh 提示符
        host.type(box, "exit()")
        assertTrue(host.term.endsWith("gsh> "), "exit() 后应回到 gsh 提示符，实际以...结尾:\n${host.term.takeLast(60)}")
    }

    /** 逐字符敲一串（字母走 codepoint），不回车。 */
    private fun Host.typePure(box: LuaSandbox, text: String) {
        for (ch in text) {
            if (ch == ' ') box.dispatch("key", key(32, 32), deadlineNanos = Long.MAX_VALUE)
            else box.dispatch("key", key(0, ch.code), deadlineNanos = Long.MAX_VALUE)
        }
    }
}