package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.device.DeviceSnapshot
import cn.mykodb.graft.computer.drive.ScriptSource
import cn.mykodb.graft.computer.scheduler.RunOutcome
import cn.mykodb.graft.computer.scheduler.ScheduledTask
import cn.mykodb.gterm.terminal.AnsiTerminal

import cn.mykodb.graft.computer.firmware.FirmwareView
import cn.mykodb.graft.computer.firmware.RomPaths
import cn.mykodb.gterm.terminal.TerminalInputParser
import cn.mykodb.gterm.terminal.TerminalSize
import cn.mykodb.gterm.terminal.TerminalWriter
import cn.mykodb.gterm.terminal.TerminalView
import cn.mykodb.gterm.terminal.TerminalText
import net.neoforged.neoforge.server.ServerLifecycleHooks
import org.luaj.vm2.LuaValue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 一台计算机的脚本任务：被 [cn.mykodb.graft.computer.scheduler.LuaScheduler] 调度，
 * 在 worker 线程上执行，绝不碰世界对象。
 *
 * 程序从一块硬盘（[ScriptSource]）加载；事件约定为字符串（`boot` / `tick` / `sensor` …），
 * 分发给脚本用 `graft.on(event, fn)` 注册的处理器。
 */
class LuaComputerTask(
    override val name: String,
    initialSource: ScriptSource,
) : ScheduledTask {

    @Volatile
    private var source: ScriptSource = initialSource

    @Volatile
    private var booted = false

    @Volatile
    var status: String = "idle"
        private set

    /** 待写回程序的应答（DSR/DA 等）。 */
    private val pendingReplies = java.util.concurrent.ConcurrentLinkedQueue<String>()

    /** 丢弃排队中的终端查询应答；在终端锁之外调用。 */
    private fun drainReplies() {
        // 应答源（本地 PTY 桥）已移除；纯 Lua 程序不消费应答，直接丢弃
        pendingReplies.clear()
    }

    private val terminal = AnsiTerminal().apply {
        // 查询应答（DSR/DA/尺寸）先入队，在锁外清掉——没有消费者（本地 PTY 桥已移除）。
        onReply = { text -> pendingReplies.add(text) }
        onClipboardWrite = { text -> if (clipboardAllowed) onClipboardSet?.invoke(text) }
        onClipboardQuery = { if (clipboardAllowed) onClipboardRead?.invoke() }
    }

    /** 解析跑在独立线程；主线程只入队。 */
    private val parseErrors = java.util.concurrent.atomic.AtomicInteger()

    private val writer = TerminalWriter(terminal, "graft-term-$name").apply {
        afterSlice = { drainReplies() }
        // 解析异常不静默：前几次打到终端上，方便定位
        onError = { t ->
            if (parseErrors.getAndIncrement() < 3) {
                append("[term] ${t.message ?: t::class.simpleName ?: "parse error"}")
            }
        }
    }

    val cursorRow: Int get() = terminal.cursorRow
    val cursorCol: Int get() = terminal.cursorCol
    val cursorVisible: Boolean get() = terminal.cursorVisible
    val terminalCols: Int get() = terminal.cols
    val terminalRows: Int get() = terminal.rows

    /** 已停机：回车重新开机。 */
    @Volatile
    private var halted = false

    val isHalted: Boolean get() = halted

    private data class KeyInput(
        val key: Int,
        val codepoint: Int,
        val ctrl: Boolean,
        val shift: Boolean,
        val alt: Boolean,
    )

    private class EditorState(
        val path: String,
        val lines: MutableList<String>,
        var row: Int = 0,
        var col: Int = 0,
        var dirty: Boolean = false,
    )

    private var editor: EditorState? = null

    /** 编辑器视口（点击定位用）：顶部行号 + 横向平移列数。 */
    private var editorViewTop = 0
    private var editorViewLeft = 0
    private val keyQueue = ConcurrentLinkedQueue<KeyInput>()

    @Volatile
    var editorActive: Boolean = false
        private set

    /** 重启：丢掉沙箱和终端状态，下一批事件重新 boot。 */
    fun reboot() {
        booted = false
        sandbox = null
        editorActive = false
        editor = null
        writer.withLock { terminal.reset() }
        shellInputReset()
        halted = false
        // 重启兼作开机键：允许重新显示"缺 CPU/缺内存"
        blockReported = false
    }

    private fun shellInputReset() {
        keyQueue.clear()
    }

    fun feedKey(key: Int, codepoint: Int, ctrl: Boolean, shift: Boolean, alt: Boolean) {
        keyQueue.add(KeyInput(key, codepoint, ctrl, shift, alt))
    }

    /** 兼容旧的行输入：拆成按键投递。 */
    fun feedShell(line: String) {
        line.forEach { ch -> keyQueue.add(KeyInput(0, ch.code, false, false, false)) }
        keyQueue.add(KeyInput(KEY_ENTER, 0, false, false, false))
    }

    @Volatile
    private var sandbox: LuaSandbox? = null

    /** 服务器线程每 tick 写入，worker 只读。 */
    @Volatile
    var deviceSnapshot: DeviceSnapshot = DeviceSnapshot()

    /** 写操作排回服务器线程；由 ComputerService 提供。 */
    @Volatile
    var queueCommand: ((() -> Unit) -> Unit)? = null

    /** 换盘/换镜像后调用：下一批事件重新 boot。 */
    /** 是否已经开机并保持运行（关机/未开机为 false）。 */
    fun isRunning(): Boolean = booted && !halted

    /** 当前是否有真实的脚本来源（空来源 = 没有存储）。 */
    fun setSource(newSource: ScriptSource) {
        source = newSource
        booted = false
        sandbox = null
        status = "reload"
    }

    fun outputText(): String {
        writer.flush()
        return writer.withLock { terminal.render().lines().dropLastWhile { it.isBlank() }.joinToString("\n") }
    }

    /** 取一屏终端视图；requestedTop < 0 表示贴底（跟随最新输出）。 */
    /**
     * 终端是否生效：false 时不解析输出、不渲染、不接收输入（关机/无头机器）。
     * 关掉时解析线程没有数据可做，会按空闲策略自动退出。
     */
    /** 播放原版/模组音效（由实体注入，带位置）。 */
    var onSoundPlay: ((String, Float, Float) -> Unit)? = null

    /** 实时合成提示音（由实体注入）。 */
    var onTone: ((Float, Int, Float, Int) -> Unit)? = null

    /** 音符序列（由实体注入）。 */
    var onSequence: ((List<IntArray>, Float, List<Array<Any>>) -> Unit)? = null

    /** 写文件钩子：计算机用它实现"第一次写文件才格式化硬盘"；返回 null 表示回落到脚本来源。 */
    var onWriteFile: ((String, String) -> cn.mykodb.graft.computer.drive.WriteResult?)? = null

    /** 硬盘用量（计算机注入）。 */
    var onDriveUsage: (() -> cn.mykodb.graft.computer.drive.DriveUsage?)? = null

    /** 交互操作者身份（活跃终端玩家的 UUID，无操作时回退方块主人），用于设备权限校验。 */
    @Volatile
    var actorOwner: java.util.UUID? = null

    /**
     * 机器主人的身份（始终是方块 owner，不随终端操作者变）。
     * 常驻/后台程序（frame、everyTicks、非输入事件）以它为权限主体。
     */
    @Volatile
    var ownerActor: java.util.UUID? = null

    /** 当前是否处于"交互执行段"（玩家敲的终端输入/按键/鼠标）。 */
    @Volatile
    private var interactiveDispatch = false

    /** 跨维度访问（经中继器）。 */
    /** 扫 AP：[半径] → 可见列表（只过滤缓存：不收费、不建会话，半径随意）。 */
    var onWirelessFind: ((Int) -> List<Map<String, Any>>)? = null
    /** 建会话：apId、距离 → "ok" / 失败原因。 */
    var onWirelessOpen: ((String, Int) -> String)? = null
    var onWirelessClose: (() -> Unit)? = null
    var onWirelessRequest: ((String, String) -> String)? = null
    var onWirelessStatus: ((String) -> String)? = null
    /** 当前会话的授权（无会话 = null）与 AP 网络设备列表。 */
    var onWirelessGrant: (() -> cn.mykodb.graft.computer.wireless.WirelessGrant?)? = null
    var onWirelessDevices: (() -> List<cn.mykodb.graft.computer.device.DeviceView>)? = null
    var onWirelessDevice: ((String) -> cn.mykodb.graft.computer.device.DeviceView?)? = null
    /** 某个距离的费率（FE/t），脚本自己算账用。 */
    var onWirelessCost: ((Int) -> Double)? = null

    var onApRequests: ((String) -> List<Map<String, Any>>)? = null
    var onApAction: ((String, String, String) -> Boolean)? = null

    var onRelayDevices: ((String) -> List<cn.mykodb.graft.computer.device.DeviceView>)? = null
    var onRelayDevice: ((String, String) -> cn.mykodb.graft.computer.device.DeviceView?)? = null

    /** 挂载/卸载网络盘（计算机注入）。 */
    var onMountFs: ((String, String) -> String?)? = null
    var onUmountFs: ((String) -> Boolean)? = null

    /** 本 tick 已经触发过的 tone 数量（防脚本刷包）。 */
    private var tonesThisTick = 0

    /** 服务器当前 tick（由实体每 tick 刷新）。 */
    @Volatile
    var currentTick: Long = 0L

    /** 开机时的 tick，用来算 clock()。 */
    @Volatile
    private var bootTick: Long = 0L

    /** 整机音量缩放（0..2），脚本音量再乘它。 */
    @Volatile
    var volumeScale: Float = 1f

    /** 非空表示不能开机（no_cpu / no_ram），只显示原因。 */
    @Volatile
    var bootBlockReason: String? = null

    /** 开机受阻的原因是否已经显示过（模块补上后要清零）。 */
    private var blockReported = false

    /** CPU 档位：每次唤醒的墙钟预算（ms）。 */
    @Volatile
    var cpuBudgetMs: Int = 2

    /** CPU 档位：单次唤醒的指令上限。 */
    @Volatile
    var cpuInstructionLimit: Int = 100_000

    override fun budgetMs(): Int = cpuBudgetMs

    /** 这台机器具备的能力（terminal / audio / drive / net / cpu）。 */
    @Volatile
    var capabilities: Set<String> = setOf("terminal", "audio", "drive")

    fun hasCapability(name: String): Boolean = name in capabilities

    /** 有没有扬声器能力。 */
    @Volatile
    var audioEnabled: Boolean = true

    /** 有没有硬盘能力。 */
    @Volatile
    var driveEnabled: Boolean = true

    /** 槽里有没有硬盘（插着未格式化的盘也算）。 */
    @Volatile
    var storageAvailable: Boolean = true

    /** 盘插着但还没格式化（没有 UUID）。 */
    @Volatile
    var driveUnformatted: Boolean = false

    /** 这台机器有没有终端（无头机器为 false）。 */
    @Volatile
    var hasTerminal: Boolean = true

    /** 终端此刻是否生效：有终端且没关机。 */
    private fun terminalActive(): Boolean = hasTerminal

    /** 渲染模式：0 服务端解析，1 客户端解析（只转发原始字节）。 */
    @Volatile
    var renderMode: Int = MODE_SERVER

    /** 客户端解析模式下缓存的原始字节（环形，最多 256K）。 */
    private val rawRing = StringBuilder()
    private var rawSent = 0

    /** 输出入口：服务端模式交给解析线程，客户端模式只进原始字节环。 */
    private fun feedTerminal(text: String) {
        if (text.isEmpty() || !terminalActive()) return
        if (renderMode == MODE_CLIENT) {
            synchronized(rawRing) {
                rawRing.append(text)
                if (rawRing.length > RAW_RING_LIMIT) {
                    val drop = rawRing.length - RAW_RING_LIMIT
                    rawRing.delete(0, drop)
                    rawSent = (rawSent - drop).coerceAtLeast(0)
                }
            }
            return
        }
        writer.write(text)
    }

    /** 客户端解析模式：取出这次要发的原始字节。 */
    private fun drainRaw(replay: Boolean): Pair<String, Boolean> {
        synchronized(rawRing) {
            if (replay) {
                rawSent = rawRing.length
                // 环形缓冲可能从半截开始，先复位属性+清屏，避免首帧残留/串色
                return ("\u001b[0m\u001b[2J\u001b[H" + rawRing.toString()) to true
            }
            if (rawSent >= rawRing.length) return "" to false
            val part = rawRing.substring(rawSent)
            rawSent = rawRing.length
            return part to false
        }
    }

    /** 上一帧视图：解析积压时先返回它，避免把"半帧"推给客户端。 */
    private var lastView: TerminalView? = null
    private var busySince: Long = 0L

    fun terminalView(requestedTop: Int, replay: Boolean = false): TerminalView {
        if (!hasTerminal) {
            val blank = writer.withLock {
                TerminalView(
                    output = "",
                    topLine = 0,
                    maxTop = 0,
                    minTop = 0,
                    cursorRow = 0,
                    cursorCol = 0,
                    cursorVisible = false,
                    cols = terminal.cols,
                    rows = terminal.rows,
                    enabled = false,
                    mouse = false,
                    mouseSgr = false,
                    foregroundProgram = false,
                )
            }
            lastView = blank
            return blank
        }
        if (renderMode == MODE_CLIENT) {
            val (bytes, isReplay) = drainRaw(replay)
            val view = writer.withLock {
                TerminalView(
                    mode = MODE_CLIENT,
                    replay = isReplay,
                    output = bytes,
                    topLine = 0,
                    maxTop = 0,
                    minTop = 0,
                    cursorRow = 0,
                    cursorCol = 0,
                    cursorVisible = false,
                    cols = terminal.cols,
                    rows = terminal.rows,
                    mouse = acceptsMouse,
                    mouseSgr = mouseSgr,
                    bracketedPaste = terminal.bracketedPasteEnabled,
                    foregroundProgram = sandbox?.hasProgramScope() == true,
                )
            }
            lastView = view
            return view
        }
        // 帧粘滞：队列里还有没解析完的字节时，先返回上一帧（最多粘滞 150ms，防止连续流冻死）
        if (writer.busy()) {
            if (busySince == 0L) busySince = System.nanoTime()
            val cached = lastView
            if (cached != null && System.nanoTime() - busySince < VIEW_HOLD_NANOS) return cached
        } else {
            busySince = 0L
        }
        val view = writer.withLock {
            val maxTop = terminal.topLine
            val minTop = terminal.minTop
            val top = if (requestedTop < 0) maxTop else requestedTop.coerceIn(minTop, maxTop)
            val text = terminal.render(top).lines().dropLastWhile { it.isBlank() }.joinToString("\n")
            TerminalView(
                output = text,
                topLine = top,
                maxTop = maxTop,
                minTop = minTop,
                cursorRow = terminal.cursorRow,
                cursorCol = terminal.cursorCol,
                cursorVisible = terminal.cursorVisible && !halted && top >= maxTop,
                cursorShape = terminal.cursorShape,
                title = terminal.title,
                prompts = terminal.promptMarks().takeLast(100).joinToString(","),
                session = if (terminal.sessionUser.isEmpty() && terminal.sessionHost.isEmpty()) "" else
                    terminal.sessionUser + "@" + terminal.sessionHost,
                sessionCwd = terminal.sessionCwd,
                cols = terminal.cols,
                rows = terminal.rows,
                mouse = acceptsMouse,
                mouseSgr = mouseSgr,
                bracketedPaste = terminal.bracketedPasteEnabled,
                foregroundProgram = sandbox?.hasProgramScope() == true || terminal.isAltScreen,
            )
        }
        lastView = view
        return view
    }

    /** 程序注册了 on("click") 才把鼠标事件给它。 */
    /** 鼠标开关完全由终端模式决定（程序发 ?1000/?1002/?1003 才算开）。 */
    val acceptsMouse: Boolean get() = terminal.mouseReporting

    /** 超过 X10 能表达的范围就强制 SGR，否则右侧点击坐标会失准。 */
    val mouseSgr: Boolean get() = terminal.mouseSgr || terminal.cols > TerminalSize.X10_MAX_COLS

    /** frame 计数（每服务器 tick +1），给 event.every 过滤用。 */
    private var frameCount = 0L

    /** 程序有没有订阅 20Hz 的 frame 事件（没订阅就不投递，避免白唤醒）。 */
    fun wantsFrame(): Boolean {
        val box = sandbox ?: return false
        return box.programAlive() || box.hasHandler("frame") || box.hasProgramHandler("frame")
    }

    /** 会话/机型是否允许剪贴板（OSC 52）。 */
    var clipboardAllowed: Boolean = true

    /** 宿主接的剪贴板回调：写、读。 */
    var onClipboardSet: ((String) -> Unit)? = null
    var onClipboardRead: (() -> Unit)? = null

    /** 客户端把剪贴板内容送回来。 */
    fun clipboardReply(text: String) {
        terminal.supplyClipboard(text)
    }

    /** 宿主（机器档位）改尺寸。 */
    fun resize(cols: Int, rows: Int) {
        writer.withLock { terminal.resize(cols, rows) }
    }

    private data class MouseInput(val x: Int, val y: Int, val button: Int, val action: Int)

    private val mouseQueue = ConcurrentLinkedQueue<MouseInput>()
    private val inputQueue = ConcurrentLinkedQueue<String>()

    /** 终端输入字节（键盘/鼠标/粘贴），交给前台消费者解析。 */
    fun feedInput(bytes: String) {
        // 没有终端的机器不接受输入（关机时仍要能按 Enter 重启）
        if (!hasTerminal) return
        inputQueue.add(bytes)
    }


    fun bootEntry(): String = source.entry()

    fun programFiles(): List<String> = source.list()

    /** 当前固件（由计算机在固件槽变化时注入）；null = 没装固件，开不了机。 */
    @Volatile
    var firmware: FirmwareView? = null

    /** 本次唤醒的墙钟截止时间：嵌套的 dofile/run 也得受它约束，否则能被死循环拖死。 */
    @Volatile
    private var activeDeadlineNanos: Long = Long.MAX_VALUE

    /** 本次唤醒为前台程序放宽到的截止时间；MIN_VALUE = 还没放宽过。 */
    private var foregroundLimitNanos: Long = Long.MIN_VALUE

    /**
     * 有待补发的 `fg_exit`：宿主直接终止前台程序（`terminateProgram`）时作用域是我们自己弹的，
     * 弹栈循环不会再触发。若下面还有父作用域（shell），要在工作线程上补一次通知，
     * 否则 shell 会一直以为自己还在前台程序里，命令执行完不再画提示符。
     * 不在这里直接派发是因为 `terminateProgram` 也会被服务端线程调用（界面的"终止"按钮）。
     */
    @Volatile
    private var foregroundExitPending = false

    /** 本次唤醒是否已经给交互输入放宽过截止时间。 */
    private var interactiveFloorUsed = false

    /**
     * 前台程序加载预算：玩家敲命令启动的 `run`/`dofile` 走阻塞式执行（事件回调里没法 yield），
     * 而每 tick 的常规预算只有 cpuBudgetMs（1~4ms）。实测加载 edit.lua 要 5~17ms
     * （编译 348 行 + 主块执行 + 首屏渲染），用常规预算必然 "script exceeded time budget"。
     * 这里把本次唤醒的截止时间一次性放宽；真正的失控仍由指令上限（cpuInstructionLimit）兜底。
     */
    private fun foregroundDeadline(): Long {
        if (foregroundLimitNanos == Long.MIN_VALUE) {
            // 同一次唤醒里嵌套的 run/dofile 共用这一个上限：否则 `while true do run(...) end`
            // 每转一圈都把截止时间往后推一次，等于给死循环续命（只剩硬超时能拦）。
            foregroundLimitNanos = System.nanoTime() + FOREGROUND_BUDGET_NANOS
        }
        activeDeadlineNanos = maxOf(activeDeadlineNanos, foregroundLimitNanos)
        return activeDeadlineNanos
    }

    /**
     * 交互预算地板：按键和输入是玩家直接操作，不该因为本次唤醒的预算已被别的工作吃光就报超时
     * （典型现象：开机后第一次敲键、首次执行某条命令时 JIT 预热变慢）。
     * 一次唤醒最多放宽一次，真正的失控仍由指令上限（cpuInstructionLimit）兜底。
     */
    private fun interactiveDeadline(): Long {
        if (!interactiveFloorUsed) {
            interactiveFloorUsed = true
            activeDeadlineNanos = maxOf(activeDeadlineNanos, System.nanoTime() + INTERACTIVE_FLOOR_NANOS)
        }
        return activeDeadlineNanos
    }

    /** shell 的当前工作目录（盘内相对路径，无前导斜杠；"" = 盘根）。 */
    @Volatile
    var cwd: String = ""

    override fun runOnce(events: List<Any>, deadlineNanos: Long, abort: AtomicBoolean): RunOutcome {
        if (abort.get()) return RunOutcome.ABORTED
        activeDeadlineNanos = deadlineNanos
        foregroundLimitNanos = Long.MIN_VALUE
        interactiveFloorUsed = false
        try {
            return runOnceInner(events, deadlineNanos, abort)
        } finally {
            activeDeadlineNanos = Long.MAX_VALUE
        }
    }

    private fun runOnceInner(events: List<Any>, deadlineNanos: Long, abort: AtomicBoolean): RunOutcome {
        tonesThisTick = 0          // 每次唤醒算一个 tick
        // 兜底：上次唤醒若在交互段意外退出（abort/异常）没复位，这次一律回到常驻段，
        // 防止 interactiveDispatch 卡在 true 让后台程序被当成交互身份执行。
        interactiveDispatch = false
        // CPU 档位变了就同步给沙箱（指令上限）
        sandbox?.let { if (it.defaultLimit != cpuInstructionLimit) it.defaultLimit = cpuInstructionLimit }

        // 缺 CPU/RAM：不开机，只在屏幕上说明一次
        val block = bootBlockReason
        if (block != null) {
            // 注意：不能置 booted，否则装好模块后也不会再开机
            if (!blockReported) {
                blockReported = true
                status = block
                writer.withLock { terminal.reset() }
                append(
                    when (block) {
                        "no_cpu" -> "[system] no CPU module"
                        "no_ram" -> "[system] no RAM module"
                        else -> "[system] $block"
                    },
                )
            }
            return RunOutcome.COMPLETED
        } else if (blockReported) {
            // 模块补齐了：允许重新开机
            blockReported = false
            status = "boot"
        }

        // 回调全被 off 掉、程序作用域还挂着：没人能唤醒它了，直接收尾
        // 典型的"前台程序退出"：run() 启动的子程序（如 edit）Ctrl+D 后自撤 handler，
        // 最内层 scope 空转 → 弹出；若下面还有父 scope（shell），通知它 `fg_exit` 以便重画提示符。
        sandbox?.let { box ->
            var popped = false
            while (box.hasProgramScope() && box.programScopeHandlerCount() == 0 && box.scopeDepth() > 1) {
                box.clearProgramScope()
                releaseProgramScreen()
                popped = true
            }
            if (foregroundExitPending) {
                // terminateProgram 自己弹掉了前台作用域：等价于上面弹掉了一层
                foregroundExitPending = false
                popped = true
            }
            if (popped && box.hasProgramScope() && box.programScopeHandlerCount() > 0) {
                // 还有父 scope（比如 gsh 根 shell）→ 通知它前台程序已退出
                box.dispatchProgram(
                    "fg_exit", LuaValue.NONE,
                    deadlineNanos = activeDeadlineNanos, abort = abort,
                )
            } else if (box.hasProgramScope() && box.programScopeHandlerCount() == 0) {
                // 只剩根程序且它也没 handler：彻底没人了
                box.clearProgramScope()
                releaseProgramScreen()
                if (status == "running") status = "idle"
            }
        }

        // 把输入字节交给前台消费者
        // 前台是编辑器就直接消费字节（它自己解析），程序则按它注册的能力走
        // 这段是玩家敲的输入：权限主体用操作者（actorOwner）。
        interactiveDispatch = true
        while (true) {
            val chunk = inputQueue.poll() ?: break
            handleChunk(chunk, interactiveDeadline(), abort)
        }
        interactiveDispatch = false

        if (!booted) {
            boot(deadlineNanos, abort)
            if (abort.get()) return RunOutcome.ABORTED
        }

        val box = sandbox
        var outcome = RunOutcome.COMPLETED

        // 按键与鼠标：玩家在终端上的操作，权限主体用操作者。
        interactiveDispatch = true
        while (true) {
            val key = keyQueue.poll() ?: break
            if (halted) {
                if (key.key == KEY_ENTER || key.key == KEY_KP_ENTER) {
                    reboot()
                    boot(deadlineNanos, abort)
                }
                continue
            }
            when {
                editorActive -> applyEditorKey(key)
                box != null && (box.hasHandler("key") || box.hasProgramHandler("key")) -> {
                    val keyDeadline = interactiveDeadline()
                    val error = if (box.hasProgramScope() && box.hasProgramHandler("key")) {
                        box.dispatchProgram("key", keyArgs(key), deadlineNanos = keyDeadline, abort = abort)
                    } else {
                        dispatchKey(box, key, keyDeadline, abort)
                    }
                    if (error != null) append("[lua] $error")
                }
            }
        }

        // 鼠标：先给编辑器定位光标，剩下的交给程序的 on("click")。
        while (true) {
            val mouse = mouseQueue.poll() ?: break
            if (abort.get()) {
                interactiveDispatch = false
                return RunOutcome.ABORTED
            }
            if (mouse.action == ACTION_PRESS) {
                if (editorActive) {
                    moveEditorCursorTo(mouse.y, mouse.x)
                    continue
                }
            }
            if (box == null || !box.hasHandler("click")) continue
            val table = LuaValue.tableOf()
            table.set("x", LuaValue.valueOf(mouse.x))
            table.set("y", LuaValue.valueOf(mouse.y))
            table.set("button", LuaValue.valueOf(mouse.button))
            table.set("action", LuaValue.valueOf(mouse.action))
            val error = box.dispatch(
                "click",
                LuaValue.varargsOf(arrayOf<LuaValue>(table)),
                deadlineNanos = activeDeadlineNanos,
                abort = abort,
            )
            if (error != null) append("[lua] $error")
        }
        // 交互段结束：frame/everyTicks/事件这些常驻程序以机器主人身份执行。
        interactiveDispatch = false

        if (box != null) {
            for (event in events) {
                val type = event as? String ?: continue
                if (abort.get()) return RunOutcome.ABORTED

                val frame = if (type == "frame") ++frameCount else 0L
                val error = box.dispatch(
                    event = type,
                    args = if (type == "frame") {
                        LuaValue.varargsOf(
                            arrayOf<LuaValue>(eventTable("tick" to LuaValue.valueOf(frame.toDouble()))),
                        )
                    } else {
                        LuaValue.NONE
                    },
                    deadlineNanos = activeDeadlineNanos,
                    abort = abort,
                )
                if (type == "frame" && box.programAlive()) {
                    val programError = box.resumeProgram(frame, deadlineNanos = activeDeadlineNanos, abort = abort)
                    if (programError != null) append("[lua] $programError")
                    if (!box.programAlive() && box.programScopeHandlerCount() == 0) {
                        val code = box.lastProgramCode
                        box.clearProgramScope()
                        releaseProgramScreen()
                        if (code != null && code != 0) append("[exit $code]")
                    }
                }
                if (error != null) {
                    append("[lua] $error")
                    outcome = when {
                        error.contains("aborted") -> RunOutcome.ABORTED
                        error.contains("time budget") -> RunOutcome.BUDGET_EXCEEDED
                        else -> RunOutcome.ERROR
                    }
                    if (outcome == RunOutcome.ABORTED) break
                }
            }
        }

        // 终态（stopped / error）不要被收尾逻辑改掉：没固件就是没固件
        if (!editorActive && status != "stopped" && status != "error") {
            status = if (outcome == RunOutcome.COMPLETED) "running" else "error"
        }
        return outcome
    }

    override fun dispose() {
        writer.stop()
    }

    override fun onAbort() {
        status = "fault"
        append("[system] aborted by watchdog")
    }

    private fun boot(deadlineNanos: Long, abort: AtomicBoolean) {
        bootTick = currentTick
        if (!storageAvailable) {
            append("[system] no drive — storage unavailable")
        } else if (driveUnformatted) {
            append("[system] drive unformatted — first write creates it")
        }
        terminal.clear()
        val box = ensureSandbox()
        booted = true

        // 固件引导永远来自 ROM（/rom/init.lua），盘上的 init.lua 只是配置
        if (firmware == null) {
            append("[firmware] no firmware")
            status = "error"
            return
        }
        val romBoot = firmware!!.read(FirmwareView.BOOT)
        if (romBoot == null) {
            append("[firmware] /rom/init.lua missing or corrupted")
            status = "error"
            return
        }
        LuaApiManifest.firstProblem(romBoot)?.let {
            append("[api] unknown api: $it (/rom/init.lua)")
            status = "error"
            return
        }

        box.pushProgramScope()
        box.lastProgramCode = null
        // 新会话不该继承上一次会话的"前台程序退出"通知
        foregroundExitPending = false
        // 必须用 startProgram（协程）而不是 run（同步 invoke）：
        // /rom/init.lua 里的 `run("/rom/gsh.lua")` 走 spawner → coroutine.yield("spawn")，
        // 同步 invoke 接不住这个 yield，gsh 主体永远不会执行（屏幕空、标题"运行中"）。
        // 开机预算：固件（init.lua + gsh.lua）是一次性有界加载，实测 12~20ms，
        // 而每 tick 的常规预算只有 cpuBudgetMs（默认 2ms）。用常规预算开机必然
        // "script exceeded time budget"→ gsh 起不来（屏幕空、标题一直"运行中"）。
        // 这里给 boot 一条独立的宽预算，不挤占之后的运行时预算。
        val bootDeadline = maxOf(deadlineNanos, System.nanoTime() + BOOT_BUDGET_NANOS)
        // 嵌套的 dofile / runFile 也读 activeDeadlineNanos，开机期间一并放宽
        val savedDeadline = activeDeadlineNanos
        activeDeadlineNanos = bootDeadline
        val error = try {
            box.startProgram(romBoot, frameCount, deadlineNanos = bootDeadline, abort = abort)
        } finally {
            // 开机自己就吃掉了整段唤醒（实测 12~20ms，远超每 tick 的 1~4ms），而同一次
            // 唤醒里排队的按键/帧事件还在后面等着派发。若此时把截止时间退回原始值，
            // 那些事件一进来就是超时状态——表现就是"开屏敲的第一个键必报
            // gsh.lua:NNN script exceeded time budget"。
            // 这里保留开机截止（它本身有界：BOOT_BUDGET_NANOS），失控仍由指令上限兜底。
            activeDeadlineNanos = maxOf(bootDeadline, savedDeadline, foregroundLimitNanos)
        }
        if (error != null) {
            // 固件自身坏了：没有急救 shell，停下来等人处理
            append("[firmware] $error")
            status = "error"
            return
        }

        // 引导脚本自己接管了（注册了回调 / 拉起程序）：让它跑
        if (box.programAlive() || box.programScopeHandlerCount() > 0) {
            status = "running"
            return
        }
        box.clearProgramScope()

        // gsh 已搬成 Lua 程序（/rom/gsh.lua），KT shell 退役不再兜底。
        // 没有 gsh 的固件（基础档只有 init.lua）就是纯配置机：无人接管，保持静止。
        return
    }

    private fun openEditor(path: String) {
        if (!source.write(path, source.read(path).orEmpty()) && source.read(path) == null) {
            append("edit: cannot write: $path")
            append("> ")
            return
        }
        val text = source.read(path).orEmpty()
        val lines = ArrayList<String>()
        text.split('\n').forEach { lines.add(it) }
        if (lines.isEmpty()) lines.add("")
        editor = EditorState(path, lines)
        editorActive = true
        status = "edit"
        feedTerminal("\u001b[?1049h")
        renderEditor()
    }

    private fun closeEditor() {
        editorActive = false
        editor = null
        status = "shell"
        // 恢复进入编辑器前的主屏，再给 shell 一个新提示符。
        feedTerminal("\u001b[?1049l")
        append("> ")
    }

    private fun applyEditorKey(key: KeyInput) {
        val state = editor ?: return
        val line = state.lines[state.row]
        if (key.ctrl && key.key == KEY_S) {
            val ok = source.write(state.path, state.lines.joinToString("\n"))
            state.dirty = !ok
            status = if (ok) "saved" else "save failed"
            renderEditor()
            return
        }
        if (key.ctrl && key.key == KEY_D) {
            closeEditor()
            return
        }
        when (key.key) {
            KEY_ENTER, KEY_KP_ENTER -> {
                val head = line.substring(0, state.col)
                val tail = line.substring(state.col)
                state.lines[state.row] = head
                state.lines.add(state.row + 1, tail)
                state.row++
                state.col = 0
                state.dirty = true
            }
            KEY_BACKSPACE -> {
                if (state.col > 0) {
                    state.lines[state.row] = line.removeRange(state.col - 1, state.col)
                    state.col--
                    state.dirty = true
                } else if (state.row > 0) {
                    val previous = state.lines[state.row - 1]
                    state.col = previous.length
                    state.lines[state.row - 1] = previous + line
                    state.lines.removeAt(state.row)
                    state.row--
                    state.dirty = true
                }
            }
            KEY_DELETE -> {
                if (state.col < line.length) {
                    state.lines[state.row] = line.removeRange(state.col, state.col + 1)
                    state.dirty = true
                } else if (state.row + 1 < state.lines.size) {
                    state.lines[state.row] = line + state.lines[state.row + 1]
                    state.lines.removeAt(state.row + 1)
                    state.dirty = true
                }
            }
            KEY_LEFT -> if (state.col > 0) state.col--
            KEY_RIGHT -> if (state.col < line.length) state.col++
            KEY_UP -> if (state.row > 0) {
                state.row--
                state.col = state.col.coerceAtMost(state.lines[state.row].length)
            }
            KEY_DOWN -> if (state.row + 1 < state.lines.size) {
                state.row++
                state.col = state.col.coerceAtMost(state.lines[state.row].length)
            }
            KEY_HOME -> state.col = 0
            KEY_END -> state.col = line.length
            KEY_TAB -> {
                state.lines[state.row] = line.substring(0, state.col) + "    " + line.substring(state.col)
                state.col += 4
                state.dirty = true
            }
            else -> {
                if (key.codepoint > 0 && !key.ctrl) {
                    val text = String(Character.toChars(key.codepoint))
                    state.lines[state.row] = line.substring(0, state.col) + text + line.substring(state.col)
                    state.col += text.length
                    state.dirty = true
                }
            }
        }
        renderEditor()
    }

    private fun renderEditor() {
        val state = editor ?: return
        terminal.clear()
        val cols = terminal.cols
        val contentRows = (terminal.rows - 1).coerceAtLeast(1)
        val top = (state.row - contentRows + 1).coerceAtLeast(0)
        val bottom = (top + contentRows).coerceAtMost(state.lines.size)

        val cursorLine = state.lines[state.row]
        val cursorWidth = TerminalText.width(cursorLine.substring(0, state.col.coerceIn(0, cursorLine.length)))
        val leftWidth = (cursorWidth - (cols - 2)).coerceAtLeast(0)
        editorViewTop = top
        editorViewLeft = leftWidth

        var viewCol = 1
        for (index in top until bottom) {
            val raw = state.lines[index]
            var start = 0
            var skipped = 0
            while (start < raw.length && skipped < leftWidth) {
                skipped += TerminalText.width(raw[start].toString())
                start++
            }
            val out = StringBuilder()
            var used = 0
            var i = start
            while (i < raw.length) {
                val ch = raw[i]
                val w = if (TerminalText.isWide(ch)) 2 else 1
                if (used + w > cols) break
                out.append(ch)
                used += w
                i++
            }
            if (index == state.row) {
                val prefix = raw.substring(start, state.col.coerceIn(start, raw.length))
                viewCol = (TerminalText.width(prefix) + 1).coerceIn(1, cols)
            }
            feedTerminal(out.toString())
            feedTerminal("\r\n")
        }
        feedTerminal("\u001b[${terminal.rows};1H\u001b[K\u001b[90m")
        feedTerminal(TerminalText.takeWidth(" ${state.path}   Ctrl+S save   Ctrl+D exit", cols))
        feedTerminal("\u001b[0m")
        val viewRow = (state.row - top + 1).coerceIn(1, contentRows)
        feedTerminal("\u001b[$viewRow;${viewCol}H")
    }

    private fun ensureSandbox(): LuaSandbox {
        sandbox?.let { return it }
        lateinit var box: LuaSandbox
        val api = LuaSystemApi(
            snapshot = { deviceSnapshot },
            queue = { command -> queueCommand?.invoke(command) },
            onHandler = { event, handler, origin ->
                box.registerHandler(event, handler, origin)
                // 兼容：老程序只注册 on("click")、不自己发 ?1000h，这里替它发一次
                if (event == "click" && !terminal.mouseReporting) {
                    feedTerminal("\u001b[?1000h\u001b[?1006h")
                }
            },
            offHandler = { event, fn -> if (fn == null) box.clearHandlers(event) else box.removeHandler(event, fn) },
            offHandlerAnywhere = { fn -> box.removeHandlerAnywhere(fn) },
            exitHandler = { code ->
                // 只记退出码：作用域由沙箱在协程结束时弹（返回栈要求父帧保留）
                box.setExitCode(code)
            },
            listFiles = { source.list() + "rom/" },
            listPath = { path ->
                val disk = resolveDiskPath(path)
                when {
                    RomPaths.isRom(disk) -> romList(disk) ?: emptyList()
                    else -> {
                        val entries = source.list(disk)
                        // 盘根把 /rom 也当成一个目录列出来：shell 里 `ls` 才看得到它、进而 cd 进去
                        if (disk.isEmpty() && "rom/" !in entries) (entries + "rom/").sorted() else entries
                    }
                }
            },
            readFile = { path ->
                val disk = resolveDiskPath(path)
                if (RomPaths.isRom(disk)) readRom(disk) else source.read(disk)
            },
            currentCwd = { cwd },
            changeCwd = { next ->
                // 目标是盘根：直接进入，无需校验
                val target = if (next.trim() == "/") "" else normalizeCwdPath(next.trim())
                if (target.isEmpty()) {
                    cwd = ""
                    null
                } else if (target == RomPaths.PREFIX) {
                    // 固件目录：只读，但可以 cd 进去看
                    cwd = target
                    null
                } else {
                    // 目录是隐式的：能列出东西就算存在（空目录在这个模型里不存在）
                    val exists = source.list(target).isNotEmpty()
                    if (!exists) "no such directory: $next"
                    else {
                        cwd = target
                        null
                    }
                }
            },
            runFile = { path, argValue ->
                val text = readScript(path)
                if (text == null) {
                    null to "no such file: $path"
                } else if (LuaApiManifest.firstProblem(text) != null) {
                    null to "unknown api: ${LuaApiManifest.firstProblem(text)} ($path)"
                } else {
                    box.pushProgramScope()
                    if (argValue != null) box.injectArg(argValue)
                    box.lastProgramCode = null
                    // 可能是事件回调（gsh 的 tick 队列）里启动的前台程序：用前台预算
                    val error = box.run(text, cpuInstructionLimit, foregroundDeadline())
                    if (error != null) {
                        box.clearProgramScope()
                        releaseProgramScreen()
                        null to error
                    } else {
                        // 没在睡、也没注册回调 → 跑完即退，把退出码带回去
                        val code = box.lastProgramCode ?: 0
                        if (box.programScopeHandlerCount() == 0) box.clearProgramScope()
                        code to null
                    }
                }
            },
            dofileFile = { path ->
                val text = readScript(path)
                if (text == null) {
                    null to "no such file: $path"
                } else if (LuaApiManifest.firstProblem(text) != null) {
                    null to "unknown api: ${LuaApiManifest.firstProblem(text)} ($path)"
                } else {
                    // 原生 dofile：并进当前作用域（不 push 新作用域），定义的变量/handler 归调用者
                    box.eval(text, cpuInstructionLimit, foregroundDeadline())
                }
            },
            writeFile = { path, content ->
                // /rom 是固件区：只读
                if (RomPaths.isRom(path)) {
                    cn.mykodb.graft.computer.drive.WriteResult.READ_ONLY
                } else {
                // 宿主优先（计算机会在第一次写入时格式化硬盘）
                onWriteFile?.invoke(path, content)
                    ?: if (source.write(path, content)) {
                        cn.mykodb.graft.computer.drive.WriteResult.OK
                    } else {
                        cn.mykodb.graft.computer.drive.WriteResult.NO_DRIVE
                    }
                }
            },
            writeRaw = { text -> feedTerminal(text) },
            onPlaySound = { id, volume, pitch -> onSoundPlay?.invoke(id, volume * volumeScale, pitch) },
            onPlayTone = { freq, millis, volume, wave ->
                // 每 tick 最多 8 个，防 while true do tone() end 刷爆音频和网络
                if (tonesThisTick < MAX_TONES_PER_TICK) {
                    tonesThisTick++
                    onTone?.invoke(freq, millis, volume * volumeScale, wave)
                }
            },
            onSequence = { notes, volume, cues -> onSequence?.invoke(notes, volume * volumeScale, cues) },
            onSetVolume = { scale -> volumeScale = scale.coerceIn(0f, 2f) },
            driveUsage = { onDriveUsage?.invoke() },
            wirelessFind = { distance -> onWirelessFind?.invoke(distance) ?: emptyList() },
            wirelessOpen = { apId, distance -> onWirelessOpen?.invoke(apId, distance) ?: "no net" },
            wirelessClose = { onWirelessClose?.invoke() },
            wirelessRequest = { apId, password -> onWirelessRequest?.invoke(apId, password) ?: "no net" },
            wirelessStatus = { apId -> onWirelessStatus?.invoke(apId) ?: "unknown" },
            wirelessGrant = { onWirelessGrant?.invoke() },
            wirelessDevices = { onWirelessDevices?.invoke() ?: emptyList() },
            wirelessDevice = { id -> onWirelessDevice?.invoke(id) },
            wirelessCost = { distance -> onWirelessCost?.invoke(distance) ?: 0.0 },
            apRequests = { apId -> onApRequests?.invoke(apId) ?: emptyList() },
            apAction = { apId, action, client -> onApAction?.invoke(apId, action, client) ?: false },
            relayDevices = { relayId -> onRelayDevices?.invoke(relayId) ?: emptyList() },
            relayDevice = { relayId, deviceId -> onRelayDevice?.invoke(relayId, deviceId) },
            actorOwner = { if (interactiveDispatch) actorOwner else ownerActor },
            mountFs = { handle, path ->
                if (RomPaths.isRom(path)) "reserved path"
                else onMountFs?.invoke(handle, path) ?: "unsupported"
            },
            umountFs = { path -> onUmountFs?.invoke(path) ?: false },
            capabilities = { capabilities },
            // 延迟取：box.spawner 在 LuaSandbox 构造之后才赋值
            spawnerProvider = { box.spawner },
            // 事件回调里不能 yield：那种上下文 run() 退回阻塞式（沙箱在分发时会置标记）
            inEventCallback = { box.inEventCallback() },
            terminalSize = { terminal.cols to terminal.rows },
            // 先把排队中的字节解析完，再在锁内读光标：程序刚写完就查询也能拿到正确位置
            cursorPosition = {
                writer.flush(250)
                writer.withLock { (terminal.cursorCol + 1) to (terminal.cursorRow + 1) }
            },
        )
        box = LuaSandbox(::append, ::resolveModule, api::install)
        // 返回栈：脚本里的 run(child) 由沙箱挂起父程序、压栈、跑子程序
        box.spawner = { path, _ ->
            val text = readScript(path)
            if (text == null) {
                "no such file: $path"
            } else {
                LuaApiManifest.firstProblem(text)?.let { "unknown api: $it ($path)" }
            }
        }
        box.spawnSource = { path -> readScript(path) }
        // 开机以来经过的秒数（服务端 tick 算，不因 sleep 累加而漂移）
        box.clockSeconds = { (currentTick - bootTick).coerceAtLeast(0L) / 20.0 }
        sandbox = box
        return box
    }

    /** 清掉上一个会话留下的标题/会话信息（回到 shell 时用）。 */
    private fun resetSession() {
        writer.withLock { terminal.clearSession() }
    }

    /** 终止前台的一切（编辑器 / Lua 程序）。 */
    fun terminateProgram() {
        if (editorActive) {
            closeEditor()
            return
        }
        val box = sandbox
        if (box != null && box.hasProgramScope()) {
            box.stopProgram()
            box.clearProgramScope()
            releaseProgramScreen()
            append("")
            // 留给下一次唤醒补发 fg_exit（此处可能跑在服务端线程上，不能直接碰 Lua）
            foregroundExitPending = box.hasProgramScope()
            return
        }
    }

    /** 关机：停到 halted，按回车可重启。 */
    fun shutdown() {
        halt()
    }

    private fun halt() {
        if (halted) return          // 已经停了就别重复打印
        halted = true
        status = "stopped"
        writer.clear()                              // 关机：丢弃积压
        writer.withLock { terminal.reset() }         // 屏幕全黑
    }

    private fun runProgram(text: String): String? {
        val box = sandbox ?: return null
        // shell 启动的新程序：结束上一个前台作用域，并把它占着的屏幕状态还回来
        if (box.hasProgramScope()) {
            box.clearProgramScope()
            releaseProgramScreen()
        }
        box.pushProgramScope()
        val error = box.startProgram(text, frameCount)
        if (error != null) {
            box.clearProgramScope()
            releaseProgramScreen()
            return error
        }
        // 没在睡、也没注册回调 → 跑完即退
        if (!box.programAlive() && box.programScopeHandlerCount() == 0) {
            val code = box.lastProgramCode
            box.clearProgramScope()
            releaseProgramScreen()
            if (code != null && code != 0) append("[exit $code]")
        }
        return null
    }

    /**
     * 程序"租用"的终端状态归还：备用屏、光标、颜色属性。
     * 程序正常退出、出错、被换掉时都要调一次——不然下一个程序会继承一个留在备用屏、
     * 光标隐藏、鼠标被死程序占着的终端。
     */
    private fun releaseProgramScreen() {
        feedTerminal("\u001b[?1049l")
        feedTerminal("\u001b[?25h")
        feedTerminal("\u001b[0m")
    }

    /** key 事件对象：{ name, key, codepoint, ctrl, shift, alt }。 */
    private fun keyArgs(key: KeyInput): org.luaj.vm2.Varargs {
        val t = LuaValue.tableOf()
        t.set("name", LuaValue.valueOf(glfwKeyName(key.key)))
        t.set("key", LuaValue.valueOf(key.key))
        t.set("codepoint", LuaValue.valueOf(key.codepoint))
        t.set("ctrl", LuaValue.valueOf(key.ctrl))
        t.set("shift", LuaValue.valueOf(key.shift))
        t.set("alt", LuaValue.valueOf(key.alt))
        return LuaValue.varargsOf(arrayOf<LuaValue>(t))
    }

    /** 事件对象：{ k = v, ... }。 */
    private fun eventTable(vararg pairs: Pair<String, LuaValue>): LuaValue {
        val t = LuaValue.tableOf()
        for ((k, v) in pairs) t.set(k, v)
        return t
    }

    /** GLFW key code → 可读名字（"a"、"enter"、"f1"…），未知返回 "#<code>"。 */
    private fun glfwKeyName(code: Int): String = KEY_NAMES[code] ?: "#$code"

    private fun dispatchKey(box: LuaSandbox, key: KeyInput, deadlineNanos: Long, abort: AtomicBoolean): String? =
        box.dispatch("key", keyArgs(key), deadlineNanos = deadlineNanos, abort = abort)

    /** 读脚本：`/rom/…` 走固件 ROM，其它按相对/绝对路径解析到盘。 */
    private fun readScript(path: String): String? {
        // 先按 cwd 解析：在 /rom 里 `run gsh.lua` 也要能读到固件
        val disk = resolveDiskPath(path)
        return if (RomPaths.isRom(disk)) readRom(disk) else diskRead(path)
    }

    /**
     * 盘上的路径解析：`/…` 开头 = 绝对（去前导斜杠）；否则相对 `cwd`。
     * 统一交给 ScriptSource（挂载树本身是这套无前导斜杠约定）。
     */
    private fun diskRead(path: String): String? = source.read(resolveDiskPath(path))

    /** 返回盘内相对路径（无前导斜杠）：绝对路径去 `/`，相对路径拼上 cwd。 */
    private fun resolveDiskPath(path: String): String {
        val trimmed = path.trim()
        val absolute = when {
            RomPaths.isRom(trimmed) -> return trimmed // ROM 由调用方处理
            trimmed.startsWith("/") -> trimmed.trimStart('/')
            else -> {
                val base = cwd.trim('/')
                if (base.isEmpty()) trimmed else "$base/${trimmed.trimStart('/')}"
            }
        }
        return absolute.replace(Regex("/+"), "/")
    }

    /** 把 cd 的参数规范成盘内相对路径：支持 `..` 上跳、`.` 保持、`/` 回根。 */
    private fun normalizeCwdPath(next: String): String {
        fun norm(p: String): String {
            val parts = ArrayList<String>()
            for (seg in p.split('/')) {
                when (seg) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts.add(seg)
                }
            }
            return parts.joinToString("/")
        }
        return if (next.startsWith("/")) norm(next.trimStart('/')) else
            norm((if (cwd.isEmpty()) "" else "$cwd/") + next)
    }

    /** 读 ROM 里的一个程序；不是 ROM 路径或不存在 → null。 */
    private fun readRom(path: String): String? =
        RomPaths.relative(path)?.takeIf { it.isNotEmpty() }?.let { firmware?.read(it) }

    /** 列目录：`/rom` 交给固件，其它返回 null（调用方回落到盘）。 */
    private fun romList(path: String): List<String>? {
        val rel = RomPaths.relative(path) ?: return null
        return when {
            rel.isEmpty() -> firmware?.names() ?: emptyList()
            else -> emptyList()
        }
    }

    /** 模块解析：从当前盘或 /rom 读。随包发行的出厂镜像已移除，不再有内置库回退。 */
    private fun resolveModule(path: String): String? =
        readScript(path)

    /** 从 jar 里读示例/工具文件。 */
    private fun exampleResource(path: String): String? = javaClass.classLoader
        .getResourceAsStream(path)
        ?.bufferedReader()
        ?.use { it.readText() }

    /** 点到第 y 行第 x 列：把编辑器光标挪过去（全角按两列算，考虑横向平移）。 */
    private fun moveEditorCursorTo(y: Int, x: Int) {
        val state = editor ?: return
        val contentRows = (terminal.rows - 1).coerceAtLeast(1)
        if (y < 1 || y > contentRows) return
        val lineIndex = editorViewTop + (y - 1)
        if (lineIndex < 0 || lineIndex >= state.lines.size) return
        val line = state.lines[lineIndex]
        val target = x - 1 + editorViewLeft
        var index = 0
        var width = 0
        while (index < line.length && width < target) {
            width += TerminalText.width(line[index].toString())
            index++
        }
        state.row = lineIndex
        state.col = index
        renderEditor()
    }

    /**
     * 一包输入字节交给当前前台：优先级和按键分派保持一致
     * （编辑器 > 程序）。编辑器在这里自己解析字节，
     * 不再经过统一的 KeyInput 队列。
     */
    private fun handleChunk(chunk: String, deadlineNanos: Long, abort: AtomicBoolean) {
        val queueKey: (Int, Int, Boolean) -> Unit = { k, cp, ctrl ->
            keyQueue.add(KeyInput(k, cp, ctrl, false, false))
        }
        val queueMouse: (Int, Int, Int, Int) -> Unit = { x, y, b, a ->
            mouseQueue.add(MouseInput(x, y, b, a))
        }
        // 挂起状态下的按键（回车重启）仍走原来的队列逻辑
        if (halted) {
            TerminalInputParser.parse(chunk, queueKey, queueMouse)
            return
        }
        if (editorActive) {
            TerminalInputParser.parse(
                chunk,
                onKey = { k, cp, ctrl -> applyEditorKey(KeyInput(k, cp, ctrl, false, false)) },
                onMouse = queueMouse,
            )
            return
        }
        val box = sandbox
        if (box != null && box.hasHandler("input")) {
            val error = box.dispatch(
                "input",
                LuaValue.varargsOf(arrayOf<LuaValue>(eventTable("data" to LuaValue.valueOf(chunk)))),
                deadlineNanos = deadlineNanos,
                abort = abort,
            )
            if (error != null) append("[lua] $error")
            return
        }
        // Ctrl+D：结束前台 Lua 程序（raw input 程序自己处理字节，PTY 走子进程的 EOF）
        if (box != null && box.hasProgramScope() && chunk.contains('\u0004')) {
            terminateProgram()
            return
        }
        if (box != null && (box.hasHandler("key") || box.hasProgramHandler("key"))) {
            TerminalInputParser.parse(chunk, queueKey, queueMouse)
            return
        }
        TerminalInputParser.parse(chunk, queueKey, queueMouse)
    }

    private fun append(line: String) {
        // 允许多行（比如带调用栈的错误），每行都补 CRLF
        for (part in line.split('\n')) {
            feedTerminal(part)
            feedTerminal("\r\n")
        }
    }

    private companion object {

        /** 帧粘滞最长时间：超过就让客户端看到当前状态，避免连续输出时画面冻死。 */
        const val VIEW_HOLD_NANOS = 150_000_000L

        /** 开机（固件加载）的独立预算：固件是一次性有界加载，不受每 tick 的 2ms 限制。 */
        const val BOOT_BUDGET_NANOS = 500_000_000L

        /**
         * 前台程序（gsh 里 `edit`/`run` 启动的程序）的加载预算。
         * 它们从事件回调里同步执行，拿不到每 tick 的常规预算；实测 edit.lua 启动 5~17ms。
         * 上限只是兜底，真正的失控由指令上限拦截。
         */
        const val FOREGROUND_BUDGET_NANOS = 250_000_000L

        /** 交互预算地板：按键/输入至少还能用这么久。 */
        const val INTERACTIVE_FLOOR_NANOS = 2_000_000L

        /** 每 tick 最多合成音数量。 */
        const val MAX_TONES_PER_TICK = 8

        /**
         * 回车键的 GLFW 键码。
         *
         * 这些数字是 GLFW 的稳定 ABI，**故意不引用 `org.lwjgl.glfw.GLFW`**：
         * 专用服务端不带 LWJGL，静态初始化里碰到它会让整台机器的脚本宿主加载失败。
         */
        const val KEY_ENTER = 257

        // 其余用到的键码（同上：稳定 ABI，不加载 LWJGL）
                const val KEY_KP_ENTER = 335
        const val KEY_TAB = 258
        const val KEY_BACKSPACE = 259
        const val KEY_DELETE = 261
        const val KEY_LEFT = 263
        const val KEY_RIGHT = 262
        const val KEY_UP = 265
        const val KEY_DOWN = 264
        const val KEY_HOME = 268
        const val KEY_END = 269
        const val KEY_C = 67
        const val KEY_D = 68
        const val KEY_L = 76
        const val KEY_S = 83

        /** GLFW key code → 名字（同上，写死常量）。 */
        val KEY_NAMES: Map<Int, String> = buildMap {
            for (i in 0..25) put(65 + i, ('a' + i).toString())   // A..Z = 65..90
            for (i in 0..9) put(48 + i, i.toString())            // 0..9 = 48..57
            put(32, "space"); put(KEY_ENTER, "enter"); put(258, "tab"); put(259, "backspace")
            put(256, "escape"); put(261, "delete")
            put(263, "left"); put(262, "right"); put(265, "up"); put(264, "down")
            put(268, "home"); put(269, "end"); put(266, "pageup"); put(267, "pagedown")
            for (i in 1..12) put(289 + i, "f$i")                 // F1..F12 = 290..301
        }

        /** 服务端解析 / 客户端解析。 */
        const val MODE_SERVER = 0
        const val MODE_CLIENT = 1

        /** 客户端解析模式下缓存的原始字节上限。 */
        const val RAW_RING_LIMIT = 256 * 1024

        /** 鼠标动作码和客户端约定：0 按下 / 1 抬起 / 2 拖动 / 3 滚轮。 */
        const val ACTION_PRESS = 0
    }
}
