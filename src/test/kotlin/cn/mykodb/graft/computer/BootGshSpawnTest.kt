package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.device.DeviceSnapshot
import cn.mykodb.graft.computer.drive.WriteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.luaj.vm2.LuaValue

/**
 * 真机开机路径：`LuaComputerTask.boot()` 用 `box.run(romBoot)` 跑 `/rom/init.lua`，
 * 而 init.lua 里 `return run("/rom/gsh.lua")`。
 *
 * 真机的 [LuaSandbox] **设置了 spawner / spawnSource**（见 LuaComputerTask.ensureSandbox），
 * 于是 `run()` 走协程 yield 分支。但 `box.run()` 是同步 invoke，不在协程里——
 * 这里要钉住这个组合到底能不能把 gsh 拉起来。
 */
class BootGshSpawnTest {

    private class Host {
        val term = StringBuilder()
        lateinit var box: LuaSandbox

        fun rom(name: String): String =
            javaClass.getResourceAsStream("/data/graft/graft/firmware/$name")
                ?.bufferedReader()?.use { it.readText() }
                ?: error("固件资源缺失: $name")

        /** 和真机 readScript 一样：/rom/ 走固件，其它走盘（这里盘是空的）。 */
        fun script(path: String): String? = when (path.trimStart('/')) {
            "rom/init.lua" -> rom("init.lua")
            "rom/gsh.lua" -> rom("gsh.lua")
            "rom/edit.lua" -> rom("edit.lua")
            else -> null
        }

        val api = { globals: org.luaj.vm2.Globals ->
            val api = LuaSystemApi(
                snapshot = { DeviceSnapshot() },
                queue = { it() },
                onHandler = { event, handler, _ -> box.registerHandler(event, handler) },
                offHandler = { event, fn -> if (fn == null) box.clearHandlers(event) else box.removeHandler(event, fn) },
                offHandlerAnywhere = { fn -> box.removeHandlerAnywhere(fn) },
                exitHandler = { code -> box.setExitCode(code) },
                listFiles = { listOf("rom/") },
                listPath = { p -> if (p.trimStart('/').startsWith("rom")) listOf("init.lua", "gsh.lua", "edit.lua") else emptyList() },
                readFile = { p -> script(p) },
                currentCwd = { "" },
                changeCwd = { "no such directory" },
                // 真机 runFile：同步跑（spawner 为 null 时的分支才用它）
                runFile = { p, a ->
                    val text = script(p) ?: return@LuaSystemApi (null to "no such file: $p")
                    box.pushProgramScope()
                    if (a != null) box.injectArg(a)
                    val err = box.run(text, deadlineNanos = Long.MAX_VALUE)
                    if (err != null) {
                        box.clearProgramScope()
                        null to err
                    } else {
                        (box.lastProgramCode ?: 0) to null
                    }
                },
                writeFile = { _, _ -> WriteResult.OK },
                writeRaw = { text -> term.append(text) },
                capabilities = { setOf("terminal", "drive") },
                cols = 80,
                rows = 24,
            )
            api.install(globals)
        }

        /** 完全照抄 LuaComputerTask.ensureSandbox 的三项 spawn 设置。 */
        fun makeWithSpawner(): LuaSandbox {
            val box = LuaSandbox(sink = {}, installApi = api)
            box.spawner = { path, _ ->
                if (script(path) == null) "no such file: $path" else null
            }
            box.spawnSource = { path -> script(path) }
            return box
        }

        fun makeWithoutSpawner(): LuaSandbox = LuaSandbox(sink = {}, installApi = api)
    }

    @Test
    fun `真机设置 spawner 后 boot 能拉起 gsh`() {
        val host = Host()
        host.box = host.makeWithSpawner()
        val box = host.box

        box.pushProgramScope()
        val error = box.run(host.rom("init.lua"), deadlineNanos = Long.MAX_VALUE)

        assertEquals(null, error, "boot 跑 /rom/init.lua 不该报错，实际: $error")
        assertTrue(
            box.programScopeHandlerCount() > 0,
            "gsh 应该注册了 key handler（接管输入）；实际 handler 数=${box.programScopeHandlerCount()}，终端内容=「${host.term}」",
        )
        assertTrue(host.term.toString().contains("gsh> "), "屏幕上应出现 gsh 提示符，实际: 「${host.term}」")
    }

    @Test
    fun `没有 spawner 时 boot 也走同步路径（对照组）`() {
        val host = Host()
        host.box = host.makeWithoutSpawner()
        val box = host.box

        box.pushProgramScope()
        val error = box.run(host.rom("init.lua"), deadlineNanos = Long.MAX_VALUE)

        assertEquals(null, error, "对照组不该报错，实际: $error")
        assertTrue(box.programScopeHandlerCount() > 0, "对照组 gsh 应接管输入")
        assertTrue(host.term.toString().contains("gsh> "), "对照组应有 gsh 提示符")
    }
}
