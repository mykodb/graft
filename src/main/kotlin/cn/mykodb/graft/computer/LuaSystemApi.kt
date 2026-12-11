package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.device.DeviceRegistry
import cn.mykodb.graft.computer.device.DeviceSnapshot
import cn.mykodb.graft.computer.device.DeviceView
import cn.mykodb.graft.computer.wireless.WirelessGrant
import org.luaj.vm2.Globals
import org.luaj.vm2.LuaError
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.lib.VarArgFunction

/**
 * 脚本侧的"系统调用"包：
 *
 *   `sys`                     -> 全局表，直接用
 *   `dofile(path)`            -> 在当前环境执行一个文件（配置 / 装库），原生语义：失败抛错
 *
 * 读走快照，写排回服务器线程。
 */
class LuaSystemApi(
    private val snapshot: () -> DeviceSnapshot,
    private val queue: (() -> Unit) -> Unit,
    private val onHandler: (String, LuaValue, LuaValue?) -> Unit,
    private val offHandler: (String, LuaValue?) -> Unit = { _, _ -> },
    private val offHandlerAnywhere: (LuaValue) -> Unit = {},
    private val exitHandler: (Int) -> Unit = {},
    private val listFiles: () -> List<String> = { emptyList() },
    private val listPath: (String) -> List<String> = { listFiles() },
    private val readFile: (String) -> String? = { null },
    private val currentCwd: () -> String = { "" },
    private val changeCwd: (String) -> String? = { null },
    private val runFile: (String, LuaValue?) -> Pair<Int?, String?> = { _,_ -> null to "not found" },
    /**
     * 宿主支持"子程序"时安装：返回 null = 可以启动，返回字符串 = 预检失败原因。
     * 安装后 `run()` 会挂起父程序，等子程序结束再把退出码塞回来。
     *
     * 用 provider 而不是直接存函数：宿主的 spawner 是在 [LuaSandbox] 创建**之后**才赋值的
     * （沙箱要先构造才能传给 onHandler 等回调），构造时取值会把 null 冻住。
     */
    private val spawnerProvider: () -> ((String, LuaValue?) -> String?)? = { null },
    /** 宿主是否正跑在事件回调里（那里不能 yield）。默认 false = 老行为。 */
    private val inEventCallback: () -> Boolean = { false },
    private val dofileFile: (String) -> Pair<org.luaj.vm2.LuaValue?, String?> = { _ -> null to "no such file" },
    private val writeFile: (String, String) -> cn.mykodb.graft.computer.drive.WriteResult =
        { _, _ -> cn.mykodb.graft.computer.drive.WriteResult.NO_DRIVE },
    private val driveUsage: () -> cn.mykodb.graft.computer.drive.DriveUsage? = { null },
    private val actorOwner: () -> java.util.UUID? = { null },
    private val wirelessFind: (Int) -> List<Map<String, Any>> = { emptyList() },
    private val wirelessOpen: (String, Int) -> String = { _, _ -> "no net" },
    private val wirelessClose: () -> Unit = {},
    private val wirelessRequest: (String, String) -> String = { _, _ -> "no net" },
    private val wirelessStatus: (String) -> String = { "unknown" },
    private val wirelessGrant: () -> WirelessGrant? = { null },
    private val wirelessDevices: () -> List<DeviceView> = { emptyList() },
    private val wirelessDevice: (String) -> DeviceView? = { null },
    private val wirelessCost: (Int) -> Double = { 0.0 },
    private val apRequests: (String) -> List<Map<String, Any>> = { emptyList() },
    private val apAction: (String, String, String) -> Boolean = { _, _, _ -> false },
    private val relayDevices: (String) -> List<cn.mykodb.graft.computer.device.DeviceView> = { emptyList() },
    private val relayDevice: (String, String) -> cn.mykodb.graft.computer.device.DeviceView? = { _, _ -> null },
    private val mountFs: (String, String) -> String? = { _, _ -> "unsupported" },
    private val umountFs: (String) -> Boolean = { false },
    private val writeRaw: (String) -> Unit = {},
    private val onPlaySound: (String, Float, Float) -> Unit = { _, _, _ -> },
    private val onPlayTone: (Float, Int, Float, Int) -> Unit = { _, _, _, _ -> },
    private val onSequence: (List<IntArray>, Float, List<Array<Any>>) -> Unit = { _, _, _ -> },
    private val onSetVolume: (Float) -> Unit = {},
    private val capabilities: () -> Set<String> = { emptySet() },
    /** 终端尺寸（每次现取：程序运行中可能被改分辨率）。 */
    private val terminalSize: () -> Pair<Int, Int> = { 80 to 24 },
    /** CC 语义的 `term.getCursorPos()`：返回 1 基的 (x, y)。宿主在终端锁内读，避免拿到写入一半的状态。 */
    private val cursorPosition: () -> Pair<Int, Int> = { 1 to 1 },
) {

    fun install(globals: Globals) {
        val root = LuaValue.tableOf()
        root.set("device", deviceModule())
        root.set("cwd", fn { LuaValue.valueOf(currentCwd()) })
        root.set("cd", fn { args ->
            val err = changeCwd(args.arg1().checkjstring())
            if (err == null) LuaValue.TRUE
            else LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf(err))
        })
        // 无线（会话制）：
        //   find(距离)          一次性扫描，按该距离收费，不建会话
        //   open(apId, 距离)    建会话（需要该 AP 已批准），会话开着就按活跃费率扣电
        //   close()             结束会话，回待机
        //   list() / device(id) 走当前会话
        //   cost(距离)          该距离的 FE/t，脚本自己算账
        //   request/status      申请接入与批准状态（长期关系，与距离无关）
        root.set("wireless", LuaValue.tableOf().also { wireless ->
            wireless.set("find", fn { args ->
                val array = LuaValue.tableOf()
                if ("net" !in capabilities()) {
                    return@fn LuaValue.varargsOf(array, LuaValue.valueOf("no net"))
                }
                val distance = args.arg(1).optint(0)
                wirelessFind(distance).forEachIndexed { index, entry ->
                    val row = LuaValue.tableOf()
                    entry.forEach { (k, v) ->
                        row.set(k, when (v) {
                            is Boolean -> LuaValue.valueOf(v)
                            is Int -> LuaValue.valueOf(v)
                            is Long -> LuaValue.valueOf(v.toDouble())
                            is Number -> LuaValue.valueOf(v.toDouble())
                            else -> LuaValue.valueOf(v.toString())
                        })
                    }
                    array.set(index + 1, row)
                }
                array
            })
            wireless.set("open", fn { args ->
                if ("net" !in capabilities()) {
                    return@fn LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf("no net"))
                }
                val result = wirelessOpen(args.arg(1).checkjstring(), args.arg(2).optint(0))
                if (result == "ok") LuaValue.TRUE else LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf(result))
            })
            wireless.set("close", fn {
                wirelessClose()
                LuaValue.TRUE
            })
            wireless.set("list", fn {
                if ("net" !in capabilities()) {
                    return@fn LuaValue.varargsOf(LuaValue.NIL, LuaValue.valueOf("no net"))
                }
                val grant = wirelessGrant()
                    ?: return@fn LuaValue.varargsOf(LuaValue.NIL, LuaValue.valueOf("no session"))
                if (!grant.read && !grant.write) {
                    return@fn LuaValue.varargsOf(LuaValue.NIL, LuaValue.valueOf("no permission"))
                }
                val array = LuaValue.tableOf()
                wirelessDevices().forEachIndexed { index, view -> array.set(index + 1, viewTable(view, grant)) }
                array
            })
            wireless.set("device", fn { args ->
                if ("net" !in capabilities()) {
                    return@fn LuaValue.varargsOf(LuaValue.NIL, LuaValue.valueOf("no net"))
                }
                val grant = wirelessGrant()
                    ?: return@fn LuaValue.varargsOf(LuaValue.NIL, LuaValue.valueOf("no session"))
                if (!grant.read && !grant.write) {
                    return@fn LuaValue.varargsOf(LuaValue.NIL, LuaValue.valueOf("no permission"))
                }
                wirelessDevice(args.arg(1).checkjstring())?.let { viewTable(it, grant) }
                    ?: LuaValue.varargsOf(LuaValue.NIL, LuaValue.valueOf("not found"))
            })
            wireless.set("cost", fn { args ->
                LuaValue.valueOf(wirelessCost(args.arg(1).optint(0)))
            })
            wireless.set("request", fn { args ->
                LuaValue.valueOf(
                    wirelessRequest(
                        args.arg(1).checkjstring(),
                        if (args.narg() >= 2) args.arg(2).tojstring() else "",
                    ),
                )
            })
            wireless.set("status", fn { args ->
                LuaValue.valueOf(wirelessStatus(args.arg(1).checkjstring()))
            })
        })
        root.set("power", powerModule())

        root.set("sound", soundModule())
        root.set("has", fn { args ->
            org.luaj.vm2.LuaValue.valueOf(args.arg(1).checkjstring() in capabilities())
        })
        root.set("caps", fn {
            val array = org.luaj.vm2.LuaValue.tableOf()
            capabilities().forEachIndexed { index, cap -> array.set(index + 1, org.luaj.vm2.LuaValue.valueOf(cap)) }
            array
        })
        // 每 interval 个服务器 tick 触发一次；返回句柄（可 event.off(h)）
        fun registerEvery(interval: Int, handler: org.luaj.vm2.LuaValue): org.luaj.vm2.LuaValue {
            if (interval <= 0) throw org.luaj.vm2.LuaError("everyTicks expects a positive tick count")
            if (!handler.isfunction()) throw org.luaj.vm2.LuaError("everyTicks expects a function")
            val wrapper = object : org.luaj.vm2.lib.VarArgFunction() {
                override fun invoke(v: org.luaj.vm2.Varargs): org.luaj.vm2.Varargs {
                    // 宿主传的是事件对象 { tick = n }；兼容直接传数字
                    val arg = v.arg1()
                    val tick = if (arg.isnumber()) arg.toint() else arg.get("tick").toint()
                    if (interval == 1 || tick % interval == 0) {
                        val ev = org.luaj.vm2.LuaValue.tableOf()
                        ev.set("handle", this)
                        ev.set("count", org.luaj.vm2.LuaValue.valueOf(tick / interval))
                        val r = handler.invoke(org.luaj.vm2.LuaValue.varargsOf(arrayOf<org.luaj.vm2.LuaValue>(ev)))
                        if (r.arg1().isboolean() && !r.arg1().toboolean()) offHandler("frame", this)
                    }
                    return org.luaj.vm2.LuaValue.NIL
                }
            }
            onHandler("frame", wrapper, handler)
            return wrapper
        }

        // on(name, fn)：输入事件按名字；"tick"/"frame" 是 every 的别名（保持老写法可用）
        // on(name, extra..., fn)：最后一个是回调，中间是该事件自己的额外参数
        //   on("tick", fn)       每 tick
        //   on("tick", 20, fn)   每 20 tick（额外参数 = 间隔）
        val register = fn { args ->
            val event = args.arg(1).checkjstring()
            val handler = args.arg(args.narg())
            if (!handler.isfunction()) throw org.luaj.vm2.LuaError("on expects a function")
            // 中间的额外参数（按事件解释，数量由事件决定）
            val extras = ArrayList<org.luaj.vm2.LuaValue>(args.narg())
            for (i in 2 until args.narg()) extras.add(args.arg(i))
            when (event) {
                "tick", "frame" -> {
                    val interval = extras.firstOrNull { it.isnumber() }?.toint() ?: 1
                    registerEvery(interval.coerceAtLeast(1), handler)
                }
                else -> onHandler(event, handler, null)
            }
            org.luaj.vm2.LuaValue.NONE
        }
        // off()：三种写法
        //   off(h)         → 按句柄退订（everyTicks 返回的处理器）
        //   off(name)      → 清空该事件
        //   off(name, fn)  → 精确退订
        val unregister = fn { args ->
            val first = args.arg1()
            if (first.isfunction() && args.narg() == 1) {
                offHandlerAnywhere(first)
                return@fn LuaValue.NIL
            }
            val event = first.checkjstring()
            val target = if (args.narg() >= 2 && args.arg(2).isfunction()) args.arg(2) else null
            val resolved = when (event) {
                "tick", "frame" -> "frame"
                else -> event
            }
            if (target == null) offHandler(resolved, null) else offHandler(resolved, target)
            LuaValue.NIL
        }
        // 事件统一走 event.*；扁平的 on/off 已删除（会和全局命名空间混淆）
        // exit([code])：结束当前程序，退出码 0..255（缺省 0）
        globals.set("exit", fn { args ->
            val code = if (args.narg() >= 1 && args.arg1().isnumber()) args.arg1().toint().coerceIn(0, 255) else 0
            exitHandler(code)
            LuaValue.NIL
        })

        // 命名空间写法：event.on("line", fn)
        val eventTable = LuaValue.tableOf()
        eventTable.set("on", register)
        eventTable.set("off", unregister)
        globals.set("event", eventTable)
        // sys.event 和全局 event 是同一张表（on/off、tick 间隔都齐全）
        root.set("event", eventTable)
        // sys 就是 API 根表，直接用（原生 Lua 没有"导入系统包"这回事，所以没有 import）
        globals.set("sys", root)

        // 文件与入口：玩家脚本用
        val fs = LuaValue.tableOf()
        fs.set("list", fn { args ->
            val array = LuaValue.tableOf()
            if ("drive" in capabilities()) {
                val names = if (args.narg() >= 1 && args.arg(1).isstring()) {
                    listPath(args.arg(1).tojstring())
                } else {
                    listFiles()
                }
                names.forEachIndexed { index, name -> array.set(index + 1, name) }
            }
            array
        })
        fs.set("read", fn { args ->
            if ("drive" !in capabilities()) LuaValue.NIL
            else readFile(args.arg1().checkjstring())?.let { LuaValue.valueOf(it) } ?: LuaValue.NIL
        })
        fs.set("write", fn { args ->
            if ("drive" !in capabilities()) {
                LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf("no drive"))
            } else {
                val result = writeFile(args.arg1().checkjstring(), args.arg(2).checkjstring())
                if (result == cn.mykodb.graft.computer.drive.WriteResult.OK) {
                    LuaValue.TRUE
                } else {
                    LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf(result.reason()))
                }
            }
        })
        // 硬盘容量：files / used / capacity / free（字节）
        fs.set("usage", fn {
            if ("drive" !in capabilities()) LuaValue.NIL
            else driveUsage()?.let { usage ->
                val table = LuaValue.tableOf()
                table.set("files", usage.files)
                table.set("used", usage.usedBytes)
                table.set("capacity", usage.capacityBytes)
                table
            } ?: LuaValue.NIL
        })
        // 挂载网络盘：fs.mount("drivebank@abc#0", "/mnt/bank")
        fs.set("mount", fn { args ->
            val handle = args.arg(1).checkjstring()
            val path = args.arg(2).checkjstring()
            val error = mountFs(handle, path)
            if (error == null) LuaValue.TRUE
            else LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf(error))
        })
        fs.set("umount", fn { args ->
            LuaValue.valueOf(umountFs(args.arg(1).checkjstring()))
        })
        globals.set("fs", fs)
        // 终端：名字/语义对齐 CC:T 的 term API（1 基坐标、颜色用位掩码、getSize 返回 w,h），
        // 保留 mouse/alternate 两个 graft 扩展，以及旧的 setCursor/size 别名。
        val term = LuaValue.tableOf()
        val NO_TERMINAL = LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf("no terminal"))
        var textColor = COLOR_WHITE
        var backgroundColor = COLOR_BLACK

        fun parseColor(value: LuaValue): Int {
            if (!value.isnumber()) throw LuaError("Colour out of range")
            val raw = value.toint()
            if (raw < 1 || raw > 0xFFFF || java.lang.Integer.bitCount(raw) != 1) {
                throw LuaError("Colour out of range")
            }
            return raw
        }

        term.set("write", fn { args ->
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            val text = when {
                args.arg1().isstring() || args.arg1().isnumber() -> args.arg1().tojstring()
                else -> throw LuaError(
                    "bad argument #1 to 'write' (string expected, got ${args.arg1().typename()})",
                )
            }
            writeRaw(text)
            LuaValue.NIL
        })
        term.set("clear", fn {
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            writeRaw("\u001b[2J\u001b[H")
            LuaValue.NIL
        })
        term.set("clearLine", fn {
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            writeRaw("\u001b[2K")
            LuaValue.NIL
        })
        val setCursorPos = fn { args ->
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            val x = args.arg(1).checkint()
            val y = args.arg(2).checkint()
            val (w, h) = terminalSize()
            if (x !in 1..w || y !in 1..h) throw LuaError("Position out of range")
            writeRaw("\u001b[$y;${x}H")
            LuaValue.NIL
        }
        term.set("setCursorPos", setCursorPos)
        // 旧名字，保留给已有脚本
        term.set("setCursor", setCursorPos)
        term.set("getCursorPos", fn {
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            val (x, y) = cursorPosition()
            LuaValue.varargsOf(LuaValue.valueOf(x), LuaValue.valueOf(y))
        })
        term.set("getSize", fn {
            val (w, h) = terminalSize()
            LuaValue.varargsOf(LuaValue.valueOf(w), LuaValue.valueOf(h))
        })
        // 旧接口：返回 { width, height }
        term.set("size", fn {
            val (w, h) = terminalSize()
            val size = LuaValue.tableOf()
            size.set("width", w)
            size.set("height", h)
            size
        })
        term.set("setTextColor", fn { args ->
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            textColor = parseColor(args.arg(1))
            writeRaw(sgrAnsi(textColor, background = false))
            LuaValue.NIL
        })
        term.set("getTextColor", fn { LuaValue.valueOf(textColor) })
        term.set("setBackgroundColor", fn { args ->
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            backgroundColor = parseColor(args.arg(1))
            writeRaw(sgrAnsi(backgroundColor, background = true))
            LuaValue.NIL
        })
        term.set("getBackgroundColor", fn { LuaValue.valueOf(backgroundColor) })
        term.set("isColor", fn { LuaValue.TRUE })
        term.set("scroll", fn { args ->
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            val lines = args.arg(1).checkint()
            when {
                lines > 0 -> writeRaw("\u001b[${lines}S")
                lines < 0 -> writeRaw("\u001b[${-lines}T")
            }
            LuaValue.NIL
        })
        term.set("blit", fn { args ->
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            val text = args.arg(1).checkjstring()
            val fg = args.arg(2).checkjstring()
            val bg = args.arg(3).checkjstring()
            val cells = text.codePoints().toArray()
            val fgCells = fg.codePoints().toArray()
            val bgCells = bg.codePoints().toArray()
            if (fgCells.size != cells.size || bgCells.size != cells.size) {
                throw LuaError("Arguments must be the same length")
            }
            val out = StringBuilder(cells.size * 24)
            for (i in cells.indices) {
                out.append(sgrAnsi(blitColor(fgCells[i]), background = false))
                out.append(sgrAnsi(blitColor(bgCells[i]), background = true))
                out.appendCodePoint(cells[i])
            }
            writeRaw(out.toString())
            LuaValue.NIL
        })
        term.set("native", fn { term })
        term.set("current", fn { term })
        // 鼠标上报开关：本质就是写 xterm 的私有模式序列
        term.set("mouse", fn { args ->
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            writeRaw(
                if (args.arg1().toboolean()) {
                    "\u001b[?1000h\u001b[?1006h"
                } else {
                    "\u001b[?1000l\u001b[?1002l\u001b[?1003l\u001b[?1006l"
                },
            )
            LuaValue.NIL
        })
        term.set("alternate", fn { args ->
            if ("terminal" !in capabilities()) return@fn NO_TERMINAL
            writeRaw(if (args.arg1().toboolean()) "\u001b[?1049h" else "\u001b[?1049l")
            LuaValue.NIL
        })
        globals.set("term", term)
        globals.set("colors", colorsModule())

        // run(path, args?)：启动一个程序，返回 (退出码, 错误)。0 = 正常；失败返回 nil, 原因。
        // args（可选表）注入子程序的全局 `arg`。宿主装了 spawner 时：
        // 挂起父程序 → 子程序跑完 → 宿主把 (ok, code, err) 恢复进来。
        globals.set("run", fn { args ->
            val path = args.arg1().checkjstring()
            val argValue = if (args.narg() >= 2) args.arg(2) else null
            val spawner = spawnerProvider()
            // yield 只能在程序协程里做。事件回调（key/tick/click）是宿主直接 invoke 的
            // Lua 函数，从栈上看不出一条可恢复的协程——`coroutine.running()` 在这里不可靠
            // （LuaJ 主线程也返回 thread）。所以由宿主明确告知“我在分发事件”，那种上下文
            // 退回阻塞式 runFile：对调用方语义一模一样（拿到退出码/错误），只是这段时间
            // 不让出 CPU（预算仍由宿主那张 deadline 兜着）。
            if (spawner != null && !inEventCallback()) {
                val pre = spawner(path, argValue)
                if (pre != null) {
                    LuaValue.varargsOf(LuaValue.NIL, LuaValue.valueOf(pre))
                } else {
                    val resumed = coroutineYield(globals, LuaValue.valueOf("spawn"), LuaValue.valueOf(path), argValue ?: LuaValue.NIL)
                    if (resumed.arg1().toboolean()) {
                        LuaValue.varargsOf(resumed.arg(2), LuaValue.NIL)
                    } else {
                        LuaValue.varargsOf(LuaValue.NIL, resumed.arg(3))
                    }
                }
            } else {
                val (code, error) = runFile(path, argValue)
                if (error == null) LuaValue.varargsOf(LuaValue.valueOf(code ?: 0), LuaValue.NIL)
                else LuaValue.varargsOf(LuaValue.NIL, LuaValue.valueOf(error))
            }
        })

        // dofile(path)：原生语义——在当前环境里执行，失败直接抛错（用 pcall 接）。
        globals.set("dofile", fn { args ->
            val (value, error) = dofileFile(args.arg1().checkjstring())
            if (error != null) throw LuaError(error)
            value ?: LuaValue.NIL
        })
    }

    /** `coroutine.yield(...)`：只在程序协程里可用（sleep/spawn 都走它）。 */
    private fun coroutineYield(globals: Globals, vararg values: LuaValue): Varargs =
        globals.get("coroutine").get("yield").invoke(LuaValue.varargsOf(arrayOf(*values)))

    // sound 模块：play = 原版/模组音效（服务端播放），tone = 实时合成（客户端 OpenAL）
    private fun soundModule(): LuaTable {
        val table = LuaValue.tableOf()
        if ("audio" !in capabilities()) {
            // 没有扬声器能力：API 存在但什么都不做（脚本不用 try/catch）
            val noAudio = LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf("no audio"))
            listOf("play", "tone", "sequence", "volume").forEach { name ->
                table.set(name, fn { noAudio })
            }
            return table
        }
        table.set("play", fn { args ->
            val id = args.arg(1).checkjstring()
            val volume = args.arg(2).optdouble(1.0).toFloat()
            val pitch = args.arg(3).optdouble(1.0).toFloat()
            onPlaySound(id, volume, pitch)
            LuaValue.NONE
        })
        table.set("tone", fn { args ->
            val freq = args.arg(1).optdouble(440.0).toFloat()
            val millis = if (args.arg(2).isnumber()) args.arg(2).toint() else 100
            val volume = args.arg(3).optdouble(0.5).toFloat()
            val wave = if (args.arg(4).isnumber()) args.arg(4).toint() else 0
            onPlayTone(freq, millis, volume, wave)
            LuaValue.NONE
        })
        // sequence({ {note=60, start=0.0, len=0.5, vol=0.8}, ... })
        // 音量由每条的 vol 和 sys.sound.volume() 控制，序列本身不带音量
        table.set("sequence", fn { args ->
            val list = args.arg(1)
            if (!list.istable()) throw org.luaj.vm2.LuaError("sequence expects a table")
            val volume = 1f
            val notes = ArrayList<IntArray>()
            val cues = ArrayList<Array<Any>>()
            var i = 1
            while (true) {
                val entry = list.get(i)
                if (entry.isnil()) break
                // 频率是基础；没给 freq 时才用 MIDI 音高换算
                val freq = if (entry.get("freq").isnumber()) {
                    entry.get("freq").tofloat()
                } else {
                    midiToFreq(entry.get("note").optint(0))
                }
                val start = (entry.get("start").optdouble(0.0) * 1000.0).toInt().coerceAtLeast(0)
                // 带 sound 字段 = 原版/模组音效事件
                val soundId = entry.get("sound").optjstring("")
                if (soundId.isNotEmpty()) {
                    val vol = (entry.get("vol").optdouble(1.0) * 100.0).toInt().coerceIn(0, 100)
                    val pitch = (entry.get("pitch").optdouble(1.0) * 100.0).toInt().coerceIn(1, 400)
                    cues.add(arrayOf(start, vol, pitch, soundId))
                    i++
                    continue
                }
                val len = (entry.get("len").optdouble(0.25) * 1000.0).toInt().coerceAtLeast(1)
                val wave = entry.get("wave").optint(0)   // 默认正弦
                val vol = (entry.get("vol").optdouble(1.0) * 100.0).toInt().coerceIn(0, 100)
                val env = envCode(entry.get("env"))
                notes.add(intArrayOf(start, len, freq.toInt(), wave, vol, env))
                i++
                if (notes.size >= 4096) break
            }
            if (notes.isNotEmpty() || cues.isNotEmpty()) onSequence(notes, volume, cues)
            org.luaj.vm2.LuaValue.NONE
        })
        // volume(0..2)：整机音量倍率（统一调所有声音）
        table.set("volume", fn { args ->
            onSetVolume(args.arg(1).optdouble(1.0).toFloat())
            org.luaj.vm2.LuaValue.NONE
        })
        return table
    }

    /** 包络预设：名字或数字。 */
    private fun envCode(value: org.luaj.vm2.LuaValue): Int {
        if (value.isnumber()) return value.toint()
        return when (value.optjstring("")) {
            "perc", "打击" -> 1
            "pluck", "拨弦" -> 2
            "pad", "铺底" -> 3
            "organ", "持续" -> 4
            else -> 0
        }
    }

    /** MIDI 音高 → 频率（69 = A4 = 440Hz）。 */
    private fun midiToFreq(midi: Int): Float =
        if (midi <= 0) 0f else (440.0 * Math.pow(2.0, (midi - 69) / 12.0)).toFloat()


    // ------------------------------------------------------------ 模块

    private fun deviceModule(): LuaTable {
        val table = LuaValue.tableOf()

        // 没有网络能力（net 模块）：查询和控制都静默
        if ("net" !in capabilities()) {
            val noNet = LuaValue.valueOf("no net")
            table.set("list", fn { LuaValue.varargsOf(LuaValue.tableOf(), noNet) })
            table.set("get", fn { LuaValue.varargsOf(LuaValue.NIL, noNet) })
            table.set("all", fn { LuaValue.varargsOf(LuaValue.tableOf(), noNet) })
            table.set("categories", fn { LuaValue.varargsOf(LuaValue.tableOf(), noNet) })
            return table
        }

        table.set("list", fn { devicesArray() })
        table.set("get", fn { handle(it.arg1().checkjstring()) })

        // 按类别分组：categories() 列出类型，all(type) 取该类型全部设备
        table.set("categories", fn {
            val seen = LinkedHashSet<String>()
            snapshot().devices.forEach { seen.add(it.type) }
            val array = LuaValue.tableOf()
            seen.forEachIndexed { index, type -> array.set(index + 1, LuaValue.valueOf(type)) }
            array
        })
        table.set("all", fn { args ->
            val type = args.arg1().checkjstring()
            val array = LuaValue.tableOf()
            var index = 0
            snapshot().devices.forEach { device ->
                if (device.type == type) array.set(++index, viewTable(device))
            }
            array
        })
        return table
    }

    private fun powerModule(): LuaTable {
        val table = LuaValue.tableOf()
        table.set("energy", fn { LuaValue.valueOf(snapshot().energy) })
        table.set("capacity", fn { LuaValue.valueOf(snapshot().capacity) })
        return table
    }

    private fun eventModule(): LuaTable {
        val table = LuaValue.tableOf()
        table.set("on", fn { args ->
            val event = args.arg(1).checkjstring()
            val handler = args.arg(2)
            if (!handler.isfunction()) throw LuaError("sys.event.on expects a function")
            onHandler(event, handler, null)
            LuaValue.NONE
        })
        return table
    }


    // ------------------------------------------------------------ 设备

    private fun devicesArray(): LuaValue {
        val array = LuaValue.tableOf()
        snapshot().devices.forEachIndexed { index, device ->
            val entry = LuaValue.tableOf()
            entry.set("id", device.id)
            entry.set("type", device.type)
            array.set(index + 1, entry)
        }
        return array
    }

    private fun handle(id: String): LuaValue {
        val view = snapshot().devices.firstOrNull { it.id == id } ?: return LuaValue.NIL
        return viewTable(view)
    }

    /** 远端写权限被 AP 关掉时的统一回复；本地设备返回 null（继续走归属判断）。 */
    private fun deniedWrite(grant: WirelessGrant?): Varargs? =
        if (grant != null && !grant.write) {
            LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf("no permission"))
        } else {
            null
        }

    /**
     * 设备的脚本视图（get / all / 无线远端共用）。
     *
     * [grant] 不为 null = 这是经 AP 批准拿到的远端设备：读/写/存储要再过一遍 AP 的能力开关；
     * 本地设备（grant = null）只看设备自身归属。
     */
    private fun viewTable(view: DeviceView, grant: WirelessGrant? = null): LuaValue {
        val id = view.id
        val table = LuaValue.tableOf()
        table.set("id", id)
        table.set("type", view.type)
        table.set("state", fn {
            if (grant != null && !grant.read) LuaValue.NIL else stateTable(view.state)
        })
        table.set("set", fn { args ->
            deniedWrite(grant)?.let { return@fn it }
            val key = args.arg(1).checkjstring()
            val value = toKotlin(args.arg(2))
            val device = DeviceRegistry.byId(id)
            if (device != null && !device.ownership.canWrite(actorOwner())) {
                return@fn LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf("no permission"))
            }
            queue { device?.apply(key, value) }
            LuaValue.TRUE
        })
        table.set("on", fn {
            deniedWrite(grant)?.let { return@fn it }
            val device = DeviceRegistry.byId(id)
            if (device != null && !device.ownership.canWrite(actorOwner())) {
                return@fn LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf("no permission"))
            }
            queue { device?.apply("on", true) }
            LuaValue.TRUE
        })
        table.set("off", fn {
            deniedWrite(grant)?.let { return@fn it }
            val device = DeviceRegistry.byId(id)
            if (device != null && !device.ownership.canWrite(actorOwner())) {
                return@fn LuaValue.varargsOf(LuaValue.FALSE, LuaValue.valueOf("no permission"))
            }
            queue { device?.apply("on", false) }
            LuaValue.TRUE
        })

        // 无线 AP：脚本自己决定批准谁（密码/无条件都行）
        // 只有本机所在网络的 AP 能管；经无线拿到的远端视图不给这些口子（不然能链式跳网）
        if (view.type == "ap" && grant == null) {
            table.set("requests", fn {
                val array = LuaValue.tableOf()
                apRequests(id).forEachIndexed { index, entry ->
                    val row = LuaValue.tableOf()
                    row.set("client", LuaValue.valueOf(entry["client"].toString()))
                    row.set("payload", LuaValue.valueOf(entry["payload"]?.toString() ?: ""))
                    row.set("age", LuaValue.valueOf((entry["age"] as? Number)?.toDouble() ?: 0.0))
                    array.set(index + 1, row)
                }
                array
            })
            listOf("approve", "deny", "kick").forEach { action ->
                table.set(action, fn { args ->
                    LuaValue.valueOf(apAction(id, action, args.arg(1).checkjstring()))
                })
            }
        }

        // 维度中继器：跨维度查看/访问对端网络（同上，远端视图不给）
        if (view.type == "relay" && grant == null) {
            table.set("list", fn {
                val array = LuaValue.tableOf()
                relayDevices(id).forEachIndexed { index, remote -> array.set(index + 1, viewTable(remote)) }
                array
            })
            table.set("device", fn { args ->
                relayDevice(id, args.arg(1).checkjstring())?.let { viewTable(it) } ?: LuaValue.NIL
            })
        }

        // 硬盘库：get(slot) 返回可挂载的句柄 "drivebank@hash#slot"
        if (view.type == "drivebank") {
            table.set("get", fn { args ->
                if (grant != null && !grant.storage) {
                    return@fn LuaValue.varargsOf(LuaValue.NIL, LuaValue.valueOf("no permission"))
                }
                LuaValue.valueOf("$id#${args.arg(1).checkint()}")
            })
            table.set("list", fn {
                val drives = view.state["drives"] as? List<*> ?: return@fn LuaValue.tableOf()
                val array = LuaValue.tableOf()
                drives.forEachIndexed { index, entry ->
                    val map = entry as? Map<*, *> ?: return@forEachIndexed
                    val row = LuaValue.tableOf()
                    map.forEach { (k, v) ->
                        row.set(k.toString(), when (v) {
                            is Boolean -> LuaValue.valueOf(v)
                            is Int -> LuaValue.valueOf(v)
                            else -> LuaValue.valueOf(v.toString())
                        })
                    }
                    array.set(index + 1, row)
                }
                array
            })
        }
        return table
    }

    private fun stateTable(state: Map<String, Any>): LuaTable {
        val table = LuaValue.tableOf()
        state.forEach { (key, value) ->
            table.set(key, when (value) {
                is Boolean -> LuaValue.valueOf(value)
                is Int -> LuaValue.valueOf(value)
                is Long -> LuaValue.valueOf(value.toDouble())
                is Double -> LuaValue.valueOf(value)
                is Float -> LuaValue.valueOf(value.toDouble())
                else -> LuaValue.valueOf(value.toString())
            })
        }
        return table
    }

    private fun toKotlin(value: LuaValue): Any = when {
        value.isboolean() -> value.toboolean()
        value.isint() -> value.toint()
        value.isnumber() -> value.todouble()
        else -> value.tojstring()
    }

    private fun fn(body: (Varargs) -> Varargs): LuaValue = object : VarArgFunction() {
        override fun invoke(args: Varargs): Varargs = body(args)
    }

    /** CC 语义的 `colors` 表：16 个位掩码常量 + combine/subtract/toBlit/fromBlit。 */
    private fun colorsModule(): LuaTable {
        val table = LuaValue.tableOf()
        TERM_COLORS.keys.forEach { bit -> table.set(colorName(bit), LuaValue.valueOf(bit)) }
        table.set("combine", fn { args ->
            var bits = 0
            for (i in 1..args.narg()) bits = bits or args.arg(i).checkint()
            LuaValue.valueOf(bits)
        })
        table.set("subtract", fn { args ->
            var bits = args.arg1().checkint()
            for (i in 2..args.narg()) bits = bits and args.arg(i).checkint().inv()
            LuaValue.valueOf(bits)
        })
        table.set("toBlit", fn { args ->
            val index = TERM_COLORS.keys.indexOf(args.arg1().checkint())
            if (index < 0) throw LuaError("Colour out of range")
            LuaValue.valueOf(BLIT_ORDER[index].toString())
        })
        table.set("fromBlit", fn { args ->
            LuaValue.valueOf(blitColor(args.arg1().checkjstring().codePointAt(0)))
        })
        return table
    }

    private fun colorName(bit: Int): String = when (bit) {
        COLOR_WHITE -> "white"
        2 -> "orange"
        4 -> "magenta"
        8 -> "lightBlue"
        16 -> "yellow"
        32 -> "lime"
        64 -> "pink"
        128 -> "gray"
        256 -> "lightGray"
        512 -> "cyan"
        1024 -> "purple"
        2048 -> "blue"
        4096 -> "brown"
        8192 -> "green"
        16384 -> "red"
        else -> "black"
    }

    /** CC 颜色位掩码 → 24 位真彩 SGR；AnsiTerminal 支持 38;2 / 48;2。 */
    private fun sgrAnsi(colorBit: Int, background: Boolean): String {
        val rgb = TERM_COLORS[colorBit] ?: 0xFFFFFF
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return "\u001b[${if (background) 48 else 38};2;$r;$g;${b}m"
    }

    /** blit 参数里的字符是 0-15 的 paint 索引（0 = white … f = black）。 */
    private fun blitColor(codePoint: Int): Int {
        val index = BLIT_ORDER.indexOf(codePoint.toChar().lowercaseChar())
        if (index < 0) throw LuaError("Colour out of range")
        return 1 shl index
    }

    private companion object {
        const val COLOR_WHITE = 1
        const val COLOR_BLACK = 32768
        const val BLIT_ORDER = "0123456789abcdef"

        /** CC:T 的 16 色（bit → RGB），用于输出真彩 SGR。 */
        val TERM_COLORS: Map<Int, Int> = linkedMapOf(
            1 to 0xF0F0F0,
            2 to 0xF2B233,
            4 to 0xE57FD8,
            8 to 0x99B2F2,
            16 to 0xDEDE6C,
            32 to 0x7FCC19,
            64 to 0xF2B2CC,
            128 to 0x4C4C4C,
            256 to 0x999999,
            512 to 0x4C99B2,
            1024 to 0xB266E5,
            2048 to 0x3366CC,
            4096 to 0x7F664C,
            8192 to 0x57A64E,
            16384 to 0xCC4C4C,
            32768 to 0x111111,
        )
    }
}
