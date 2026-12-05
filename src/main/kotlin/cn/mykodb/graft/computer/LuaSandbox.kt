package cn.mykodb.graft.computer

import org.luaj.vm2.Globals
import org.luaj.vm2.LuaError
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaThread
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.compiler.LuaC
import org.luaj.vm2.lib.BaseLib
import org.luaj.vm2.lib.Bit32Lib
import org.luaj.vm2.lib.CoroutineLib
import org.luaj.vm2.lib.DebugLib
import org.luaj.vm2.lib.MathLib
import org.luaj.vm2.lib.StringLib
import org.luaj.vm2.lib.TableLib
import org.luaj.vm2.lib.TwoArgFunction
import org.luaj.vm2.lib.VarArgFunction
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 一块被裁剪过的 Lua 运行环境（LuaJ 3.0.1，Lua 5.2 语义）。
 *
 * 三条红线：
 *  - 只装 base / table / string / math / bit32，不装 io / os / package / require，
 *    更不装 LuaJ 自带的 `luajava`（那是 Java 反射入口，等于后门）；
 *  - `debug` 完整保留（Lua 层自省，摸不到 Java；钩子挂在 Globals 上，sethook 也换不掉）；`collectgarbage` 移除；
 *  - 报错时自动附调用栈（读 LuaJ 在 LuaError 上抓好的 traceback）；
 *  - 指令预算 + 墙钟预算双保险，死循环或赖着不走都会被掐断；
 *  - `print` 和 `log()` 写进宿主给的输出回调，不碰进程 stdout。
 *
 * 脚本可见的宿主 API 采用扁平全局：`log(text)` 与 `on(event, fn)`；
 * 事件由 [dispatch] 从宿主侧投递。
 */
class LuaSandbox(
    private val sink: (String) -> Unit,
    private val moduleLoader: ((String) -> String?)? = null,
    installApi: ((Globals) -> Unit)? = null,
) {

    private val budget = InstructionBudget()

    /** 默认指令上限（CPU 档位会改它）。 */
    @Volatile
    var defaultLimit: Int = InstructionBudget.DEFAULT_LIMIT

    /** 由宿主注入：开机以来经过的秒数。 */
    var clockSeconds: () -> Double = { 0.0 }
    private val handlers = HashMap<String, MutableList<LuaValue>>()

    /** 包装过的处理器（比如 everyTicks 的 wrapper）→ 脚本原始函数，用于精确退订。 */
    private val handlerOrigins = java.util.IdentityHashMap<LuaValue, LuaValue>()

    /** 程序的协程（支持 sleep）；null = 没有程序在跑。 */
    private var programThread: LuaThread? = null

    /** 到第几个 frame 该唤醒程序。 */
    private var wakeFrame: Long = Long.MAX_VALUE

    /** 宿主提供：子程序预检（null = 可以启动，字符串 = 失败原因）。 */
    var spawner: ((String, LuaValue?) -> String?)? = null

    /**
     * 宿主正在分发事件回调（key/tick/click…）的层数。
     * 回调是宿主直接 invoke 的 Lua 函数，不在程序协程里：这里调 `run()` 不能 yield，
     * 得退回阻塞式 `runFile`。真正在程序协程里跑的（boot 脚本、程序主体的 `run()`）
     * 这个值为 0，正常走返回栈。
     */
    private var dispatchDepth = 0

    /** 当前是否跑在宿主分发的事件回调里（这种上下文里不能 yield）。 */
    fun inEventCallback(): Boolean = dispatchDepth > 0

    /** 宿主提供：读子程序源码。 */
    var spawnSource: ((String) -> String?)? = null

    /** 被 `run()` 挂起的父程序（栈底是最外层的程序）。 */
    private val suspendedParents = ArrayDeque<LuaThread>()

    /** 强制结束程序（Ctrl+D / 宿主终止）。 */
    fun stopProgram() {
        programThread = null
        suspendedParents.clear()
        wakeFrame = Long.MAX_VALUE
    }

    /** 程序还活着吗（跑着或睡着）。 */
    fun programAlive(): Boolean = programThread != null

    /**
     * 启动程序：在协程里跑，遇到 sleep 就挂起。
     * @return 错误信息；成功返回 null
     */
    fun startProgram(
        script: String,
        frame: Long,
        limit: Int = defaultLimit,
        deadlineNanos: Long = Long.MAX_VALUE,
        abort: AtomicBoolean? = null,
    ): String? {
        val chunk = try {
            globals.load(script, "main", currentEnv())
        } catch (e: Exception) {
            return formatError(e)
        }
        val thread = LuaThread(globals, chunk)
        programThread = thread
        wakeFrame = frame
        return resumeProgram(frame, limit, deadlineNanos, abort)
    }

    /**
     * 每帧调用：到点就继续协程。
     *
     * 支持"返回栈"：程序里 `run(child)` 会 yield `"spawn"`，宿主先把父程序挂起、压栈，
     * 再把子程序跑起来；子程序结束后弹栈、恢复父程序，把 `(ok, code, err)` 塞回 yield。
     */
    fun resumeProgram(
        frame: Long,
        limit: Int = defaultLimit,
        deadlineNanos: Long = Long.MAX_VALUE,
        abort: AtomicBoolean? = null,
    ): String? {
        var pending: Varargs? = null
        while (true) {
            val thread = programThread ?: return null
            val result: Varargs = pending ?: run {
                if (frame < wakeFrame) return null
                budget.reset(limit, deadlineNanos, abort)
                try {
                    thread.resume(LuaValue.NONE)
                } catch (e: Exception) {
                    programThread = null
                    return formatError(e)
                }
            }
            pending = null

            if (!result.arg1().toboolean()) {
                // 出错：整个前台结束（连同挂起的父程序一起放弃）
                programThread = null
                suspendedParents.clear()
                val err = result.arg(2)
                return if (err.isstring()) err.tojstring() else formatError(LuaError(err.tojstring()))
            }

            if (thread.getStatus() == LuaThread.STATUS_NAMES[LuaThread.STATUS_SUSPENDED]) {
                when (val reason = result.arg(2).tojstring()) {
                    "tick" -> {
                        wakeFrame = frame + result.arg(3).toint().coerceAtLeast(1)
                        return null
                    }
                    "spawn" -> {
                        val path = result.arg(3).tojstring()
                        val argValue = if (result.narg() >= 4) result.arg(4) else null
                        val restore = startChild(thread, path, argValue, frame)
                        if (restore == null) continue          // 子程序已就绪，下一轮跑它
                        // 预检/装载失败：直接让父程序的 run() 返回错误
                        budget.reset(limit, deadlineNanos, abort)
                        pending = try {
                            thread.resume(restore)
                        } catch (e: Exception) {
                            programThread = null
                            return formatError(e)
                        }
                        programThread = thread
                        continue
                    }
                    else -> return null
                }
            }

            // 当前线程跑完了：main chunk 的 return n 也算退出码
            if (result.narg() >= 2 && result.arg(2).isnumber()) lastProgramCode = result.arg(2).toint()
            // 退作用域拿退出码，有父程序就恢复它。
            // 常驻程序（跑完但仍注册着事件的脚本）保留作用域：它们靠 handler 继续活着，
            // 不能因为 main chunk 返回就一并清掉（否则 tick/key 订阅当场失效）。
            val code = (if (programScopeHandlerCount() > 0) lastProgramCode else clearProgramScope())
                ?: lastProgramCode ?: 0
            lastProgramCode = code
            val parent = suspendedParents.removeLastOrNull()
            programThread = parent
            if (parent == null) return null
            wakeFrame = frame
            budget.reset(limit, deadlineNanos, abort)
            pending = try {
                parent.resume(LuaValue.varargsOf(LuaValue.TRUE, LuaValue.valueOf(code), LuaValue.NIL))
            } catch (e: Exception) {
                programThread = null
                return formatError(e)
            }
        }
    }

    /**
     * 启动子程序。
     * @return null = 子程序已就绪（父程序保持挂起）；否则返回给父程序中 `run()` 的恢复值
     */
    private fun startChild(parent: LuaThread, path: String, args: LuaValue?, frame: Long): Varargs? {
        if (suspendedParents.size >= MAX_SPAWN_DEPTH) {
            return LuaValue.varargsOf(
                LuaValue.FALSE, LuaValue.NIL, LuaValue.valueOf("too many nested programs"),
            )
        }
        spawner?.invoke(path, args)?.let { reason ->
            return LuaValue.varargsOf(LuaValue.FALSE, LuaValue.NIL, LuaValue.valueOf(reason))
        }
        val text = spawnSource?.invoke(path)
            ?: return LuaValue.varargsOf(LuaValue.FALSE, LuaValue.NIL, LuaValue.valueOf("no such file: $path"))
        // 先推进子程序作用域，再加载源码：子程序的 env 用它自己的（含 arg），不落回父程序。
        pushProgramScope()
        if (args != null) scopes.lastOrNull()?.env?.set("arg", args)
        val chunk = try {
            globals.load(text, path, currentEnv())
        } catch (e: Exception) {
            clearProgramScope()
            return LuaValue.varargsOf(LuaValue.FALSE, LuaValue.NIL, LuaValue.valueOf(formatError(e)))
        }
        lastProgramCode = null
        suspendedParents.addLast(parent)
        programThread = LuaThread(globals, chunk)
        wakeFrame = frame
        return null
    }

    private class ProgramFrame(val env: LuaTable) {
        val handlers = ArrayList<Pair<String, LuaValue>>()
        var exitCode: Int? = null
    }

    private val scopes = ArrayDeque<ProgramFrame>()

    /** 最近一次程序执行的退出码（exit(code) 或 main chunk 的 `return n`）。 */
    @Volatile
    var lastProgramCode: Int? = null

    fun pushProgramScope() {
        scopes.addLast(ProgramFrame(newEnv()))
    }

    /**
     * 新程序的环境：读回退到真全局，写落在自己身上；`_G` 指向自己。
     *
     * 必须是 [Globals] 的子类而不是普通表：LuaJ 的 `LuaClosure` 只有在
     * `env is Globals` 时才认这个环境（否则 `globals = null`），
     * 而指令/时间预算钩子依赖 `globals.debuglib`——用普通表会让**死循环失去预算保护**。
     */
    private class ProgramEnvironment(private val base: Globals) : Globals() {
        init {
            val mt = LuaValue.tableOf()
            mt.set("__index", base)
            setmetatable(mt)
            // 共享真全局那份预算钩子
            debuglib = base.debuglib
            set("_G", this)
        }

        override fun checkglobals(): Globals = this
    }

    private fun newEnv(): Globals = ProgramEnvironment(globals)

    /** 当前程序的 env；没有程序帧时用真全局（开机/调试路径）。 */
    private fun currentEnv(): LuaTable = scopes.lastOrNull()?.env ?: globals

    /** 给当前程序帧注入全局 `arg`（`run(path, args)` 用）。 */
    fun injectArg(argValue: LuaValue) {
        scopes.lastOrNull()?.env?.set("arg", argValue)
            ?: globals.set("arg", argValue)
    }

    /** 给当前程序帧记退出码（`exit(code)` 用）。 */
    fun setExitCode(code: Int) {
        scopes.lastOrNull()?.exitCode = code.coerceIn(0, 255)
    }

    fun hasProgramScope(): Boolean = scopes.isNotEmpty()

    /** 当前作用域栈深（含根程序）。前台程序退出判断用。 */
    fun scopeDepth(): Int = scopes.size

    fun hasProgramHandler(event: String): Boolean =
        scopes.lastOrNull()?.handlers?.any { it.first == event } == true

    /** 结束最内层程序作用域，移除它注册的 handler，返回它的退出码。 */
    fun clearProgramScope(): Int? {
        val frame = scopes.removeLastOrNull() ?: return null
        for ((event, handler) in frame.handlers) {
            handlers[event]?.remove(handler)
            if (handlers[event]?.isEmpty() == true) handlers.remove(event)
        }
        return frame.exitCode
    }

    fun programScopeHandlerCount(): Int = scopes.lastOrNull()?.handlers?.size ?: 0

    val globals: Globals = Globals().also { g ->
        // table/string 等标准库会往 package.loaded 里登记自己；给一个空壳就行。
        // 不装 PackageLib，所以没有 require / loadlib / 文件加载。
        val pkg = LuaValue.tableOf()
        pkg.set("loaded", LuaValue.tableOf())
        g.set("package", pkg)

        install(g, "base", BaseLib())
        g.set("_G", g)
        install(g, "table", TableLib())
        install(g, "string", StringLib())
        install(g, "math", MathLib())
        install(g, "bit32", Bit32Lib())
        install(g, "coroutine", CoroutineLib())
        install(g, "debug", budget)
        LuaC.install(g)

        g.set("dofile", LuaValue.NIL)
        g.set("loadfile", LuaValue.NIL)
        // 对脚本没用、只当 DoS 杠杆：GC 是自动的
        g.set("collectgarbage", LuaValue.NIL)
        // debug 完整保留（和 CC 一致）：只是 Lua 层自省，摸不到 Java；
        // 指令预算钩子挂在 Globals 上，脚本自己 sethook 也换不掉它。
        g.set("print", PrintFunction())

        // clock()：开机以来的秒数（服务端 tick 权威，不随 sleep 漂移）
        g.set("clock", VarArgFunction0 {
            LuaValue.valueOf(clockSeconds())
        })

        // sleep(秒)：让出 n 秒（1 秒 = 20 tick）。只能在程序协程里调用。
        g.set("sleep", VarArgFunction0 { args ->
            val seconds = args.arg(1).optdouble(0.05)
            val ticks = kotlin.math.round(seconds * 20.0).toInt().coerceAtLeast(1)
            g.get("coroutine").get("yield").invoke(
                LuaValue.valueOf("tick"),
                LuaValue.valueOf(ticks),
            )
        })

        // tick(n)：按 tick 让出（sleep 的精确版）。
        g.set("tick", VarArgFunction0 { args ->
            val ticks = args.arg(1).optint(1).coerceAtLeast(1)
            g.get("coroutine").get("yield").invoke(
                LuaValue.valueOf("tick"),
                LuaValue.valueOf(ticks),
            )
        })


        // 受限的 require：只从 moduleLoader（当前硬盘）解析，不碰文件系统。
        if (moduleLoader != null) g.set("require", RequireFunction())

        // 设备/电量这部分由调用方注入（扁平全局：devices/device/energy/capacity）。
        installApi?.invoke(g)
    }

    /** 跑一遍脚本；返回错误首行，成功返回 null。 */
    fun run(
        script: String,
        limit: Int = defaultLimit,
        deadlineNanos: Long = Long.MAX_VALUE,
        abort: AtomicBoolean? = null,
    ): String? {
        budget.reset(limit, deadlineNanos, abort)
        val chunk = try {
            globals.load(script, "main", currentEnv())
        } catch (e: Exception) {
            return formatError(e)
        }
        return try {
            val result = chunk.invoke(LuaValue.NONE)
            if (result.narg() > 0 && result.arg1().isnumber()) lastProgramCode = result.arg1().toint()
            null
        } catch (e: Exception) {
            formatError(e)
        }
    }

    /**
     * 在当前作用域里执行一段代码（对应脚本里的 `dofile(path)`）。
     *
     * 和 [run] 的区别：**不新开程序作用域**——里面注册的 handler 归调用者的作用域，
     * 定义的全局变量也留在当前环境里。返回（chunk 的返回值, 错误首行）。
     */
    fun eval(
        script: String,
        limit: Int = defaultLimit,
        deadlineNanos: Long = Long.MAX_VALUE,
        abort: AtomicBoolean? = null,
    ): Pair<LuaValue?, String?> {
        budget.reset(limit, deadlineNanos, abort)
        val chunk = try {
            // dofile：在当前程序的环境里执行（配置/装库的语义）
            globals.load(script, "include", currentEnv())
        } catch (e: Exception) {
            return null to formatError(e)
        }
        return try {
            val result = chunk.invoke(LuaValue.NONE)
            val value = if (result.narg() > 0) result.arg1() else null
            if (value != null && value.isnumber()) lastProgramCode = value.toint()
            value to null
        } catch (e: Exception) {
            null to formatError(e)
        }
    }

    /** 清掉某个事件的全部处理器。 */
    fun clearHandlers(event: String) {
        handlers.remove(event)
        for (frame in scopes) frame.handlers.removeAll { it.first == event }
    }

    /** 精确退订：按处理器本身或它包装的原始函数移除（everyTicks 的 wrapper 也能退）。 */
    fun removeHandler(event: String, fn: LuaValue) {
        handlers[event]?.removeAll { it === fn || handlerOrigins[it] === fn }
        if (handlers[event]?.isEmpty() == true) handlers.remove(event)
        for (frame in scopes) frame.handlers.removeAll { it.first == event && (it.second === fn || handlerOrigins[it.second] === fn) }
    }

    /** 按句柄退订：不关心挂在哪个事件上。 */
    fun removeHandlerAnywhere(fn: LuaValue) {
        val events = handlers.keys.toList()
        for (event in events) removeHandler(event, fn)
        for (frame in scopes) frame.handlers.removeAll { it.second === fn || handlerOrigins[it.second] === fn }
    }

    /** 调用脚本里定义的全局函数（如 `tick`）；没定义或成功返回 null。 */
    fun call(
        name: String,
        args: Varargs = LuaValue.NONE,
        limit: Int = defaultLimit,
        deadlineNanos: Long = Long.MAX_VALUE,
        abort: AtomicBoolean? = null,
    ): String? {
        val fn = globals.get(name)
        if (!fn.isfunction()) return null
        budget.reset(limit, deadlineNanos, abort)
        return invokeTracedVarargs(fn, args)
    }

    /** 只分发给当前程序作用域（前台程序独占输入）。 */
    fun dispatchProgram(
        event: String,
        args: Varargs = LuaValue.NONE,
        limit: Int = defaultLimit,
        deadlineNanos: Long = Long.MAX_VALUE,
        abort: AtomicBoolean? = null,
    ): String? {
        // 快照：处理器里调 exit() 会清 scope，不能在原列表上边遍历边删。
        val scope = scopes.lastOrNull()?.handlers?.toList() ?: return null
        dispatchDepth++
        try {
            for ((name, fn) in scope) {
                if (name != event) continue
                budget.reset(limit, deadlineNanos, abort)
                val error = invokeTracedVarargs(fn, args)
                if (error != null) return error
            }
        } finally {
            dispatchDepth--
        }
        return null
    }

    /**
     * 把事件分发给 `on(event, fn)` 注册的处理器。
     * 返回第一个错误的首行；没有处理器或全部成功返回 null。
     */
    fun dispatch(
        event: String,
        args: Varargs = LuaValue.NONE,
        limit: Int = defaultLimit,
        deadlineNanos: Long = Long.MAX_VALUE,
        abort: AtomicBoolean? = null,
    ): String? {
        // 快照：处理器里调 exit() 会从 handlers 里删自己。
        val list = handlers[event]?.toList() ?: return null
        dispatchDepth++
        try {
            for (fn in list) {
                budget.reset(limit, deadlineNanos, abort)
                val error = invokeTracedVarargs(fn, args)
                if (error != null) return error
            }
        } finally {
            dispatchDepth--
        }
        return null
    }

    fun hasHandler(event: String): Boolean = handlers.containsKey(event)

    /** 由 API 模块调用：登记事件处理器。 */
    fun registerHandler(event: String, handler: LuaValue, origin: LuaValue? = null) {
        handlers.getOrPut(event) { ArrayList() }.add(handler)
        scopes.lastOrNull()?.handlers?.add(event to handler)
        if (origin != null) handlerOrigins[handler] = origin
    }

    fun has(name: String): Boolean = globals.get(name).isfunction()

    private fun firstLine(message: String?): String =
        message?.lineSequence()?.firstOrNull()?.take(200) ?: "lua error"

    /** LuaJ 在每个错误上已经抓好了栈，直接反射读出来即可（无需脚本配合）。 */
    private val tracebackField: java.lang.reflect.Field? = runCatching {
        LuaError::class.java.getDeclaredField("traceback").apply { isAccessible = true }
    }.getOrNull()

    /** 调一个 Lua 函数并带调用栈；成功返回 null。 */
    private fun invokeTraced(fn: LuaValue, arg: LuaValue): String? = try {
        fn.call(arg)
        null
    } catch (e: Exception) {
        formatError(e)
    }

    /** 变参版本。 */
    private fun invokeTracedVarargs(fn: LuaValue, args: Varargs): String? = try {
        fn.invoke(args)
        null
    } catch (e: Exception) {
        formatError(e)
    }

    /** 首行做摘要，其余（栈）缩进，最多 12 行；Java 帧和重复的栈头去掉。 */
    private fun formatError(error: Throwable): String {
        val raw = when (error) {
            is LuaError -> runCatching { tracebackField?.get(error) as? String }.getOrNull() ?: error.message
            else -> error.toString()
        }
        val lines = raw?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toList()
            ?: return "lua error"
        if (lines.isEmpty()) return "lua error"
        val head = lines.first().take(200)
        val rest = lines.drop(1)
            .filter { !it.contains("[Java]") && it != "stack traceback:" }
            .take(11)
            .map { "  " + it }
        if (rest.isEmpty()) return head
        return head + "\n" + rest.joinToString("\n")
    }


    /** 简写：用 lambda 构造一个 Lua 函数。 */
    private class VarArgFunction0(private val body: (Varargs) -> Varargs) : org.luaj.vm2.lib.VarArgFunction() {
        override fun invoke(args: Varargs): Varargs = body(args)
    }

    private fun install(g: Globals, name: String, lib: TwoArgFunction) {
        lib.call(LuaValue.valueOf(name), g)
    }

    private inner class PrintFunction : VarArgFunction() {
        override fun invoke(args: Varargs): Varargs {
            if (args.narg() == 0) {
                sink("")
                return LuaValue.NONE
            }
            val text = StringBuilder()
            for (i in 1..args.narg()) {
                if (i > 1) text.append('\t')
                text.append(args.arg(i).tojstring())
            }
            sink(text.toString())
            return LuaValue.NONE
        }
    }

    /**
     * 受限 `require`：只解析当前硬盘里的模块，缓存进 `package.loaded`。
     * 查找顺序：`<name>.lua` → `lib/<name>.lua`。
     */
    private inner class RequireFunction : VarArgFunction() {
        override fun invoke(args: Varargs): Varargs {
            val name = args.arg1().checkjstring()
            val loaded = globals.get("package").get("loaded")
            val cached = loaded.get(name)
            if (!cached.isnil()) return cached

            val path = resolveModule(name) ?: throw LuaError("module not found: $name")
            val source = moduleLoader?.invoke(path)
                ?: throw LuaError("module not found: $name ($path)")
            LuaApiManifest.firstProblem(source)?.let {
                throw LuaError("unknown api: $it ($path)")
            }

            val result = globals.load(source, path).call()
            val value = if (result.isnil()) LuaValue.TRUE else result
            loaded.set(name, value)
            loaded.set(path, value)
            return value
        }

        private fun resolveModule(name: String): String? {
            val normalized = name.removeSuffix(".lua")
            if (normalized.isBlank() || normalized.contains("..") || normalized.startsWith("/")) return null
            val candidates = listOf("$normalized.lua", "lib/$normalized.lua")
            return candidates.firstOrNull { moduleLoader?.invoke(it) != null }
        }
    }

    /**
     * 双预算：指令条数兜底，墙钟是主约束。
     *
     * `DebugLib.onInstruction` 会被 VM 每条指令回调一次；每 32 条检查一次时间和 abort 标志，
     * 这样既能打断死循环，也能响应调度器的硬超时，成本可以忽略。
     */
    private class InstructionBudget : DebugLib() {
        private var used = 0
        private var limit = DEFAULT_LIMIT
        private var deadlineNanos = Long.MAX_VALUE
        private var abort: AtomicBoolean? = null

        fun reset(limit: Int, deadlineNanos: Long, abort: AtomicBoolean?) {
            this.used = 0
            this.limit = limit
            this.deadlineNanos = deadlineNanos
            this.abort = abort
        }

        override fun onInstruction(pc: Int, v: Varargs?, top: Int) {
            val n = ++used
            if (n > limit) throw LuaError("script exceeded instruction budget ($limit)")
            if ((n and 31) == 0) {
                if (abort?.get() == true) throw LuaError("script aborted")
                if (System.nanoTime() > deadlineNanos) throw LuaError("script exceeded time budget")
            }
        }

        companion object {
            const val DEFAULT_LIMIT = 100_000
        }
    }

    companion object {
        /** 允许的最深子程序嵌套（防止 `run("gsh")` 递归套娃）。 */
        const val MAX_SPAWN_DEPTH = 8
    }
}
