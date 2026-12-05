package cn.mykodb.graft.computer.scheduler

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 一次执行的结局。 */
enum class RunOutcome {
    /** 没有事件可处理。 */
    IDLE,

    /** 正常跑完（或主动让出）。 */
    COMPLETED,

    /** 达到墙钟预算，挂起到下一 tick（表现是"变慢"，不报错）。 */
    BUDGET_EXCEEDED,

    /** 主动 sleep / 等待，挂起。 */
    YIELDED,

    /** 脚本出错。 */
    ERROR,

    /** 被看门狗标记后拒绝继续（硬超时）。 */
    ABORTED,
}

/** 槽位状态。 */
enum class SlotState { IDLE, READY, RUNNING, COOLING, FAULT }

/** 排队给世界线程执行的操作（开门、改电路……）。 */
typealias WorldCommand = () -> Unit

/**
 * 调度器执行的最小单元。
 *
 * 实现方（Lua 计算机）必须在 [runOnce] 里自己检查 [deadlineNanos] 与 [abort]，
 * 调度器不负责打断一个不配合的任务——那是 LuaJ 指令钩子的活。
 */
interface ScheduledTask {
    val name: String

    /**
     * @param events 本次从收件箱取出的批次，顺序与投递顺序一致
     * @param deadlineNanos 墙钟截止时间（System.nanoTime 基准）
     * @param abort 置位表示硬超时，必须尽快返回 [RunOutcome.ABORTED]
     */
    fun runOnce(events: List<Any>, deadlineNanos: Long, abort: AtomicBoolean): RunOutcome

    /** 被硬超时中止后的回调（清理 VM 等）。 */
    fun onAbort() {}

    /** 任务被注销时调用：释放外部资源（子进程、会话等）。 */
    fun dispose() {}

    /** 这台机器每次唤醒的预算（ms）；<=0 表示用调度器默认值。 */
    fun budgetMs(): Int = -1
}

/** 调度器参数，之后映射到模组配置。 */
data class SchedulerConfig(
    /** 工作线程数；默认 1（single），大服可调成 2–4。 */
    val poolSize: Int = 1,
    /** 单台计算机每次唤醒的墙钟预算。 */
    val perComputerMs: Int = 2,
    /** 全服每 tick 合计预算（用"启动数 × 单机预算"来近似）。 */
    val globalMsPerTick: Int = 8,
    /** 不让出就杀 VM 的硬超时。 */
    val hardTimeoutMs: Long = 7000,
    /** 超预算后冷却多少个 tick。 */
    val cooldownTicks: Int = 1,
    /** 看门狗检查间隔。 */
    val watchdogIntervalMs: Long = 500,
)

/** 供 `/graft runtime stats` 用。 */
data class ComputerStats(
    val id: UUID,
    val name: String,
    val state: SlotState,
    val runs: Long,
    val budgetHits: Long,
    val aborts: Long,
    val virtualRuntimeMs: Long,
    val lastOutcome: RunOutcome,
)

/**
 * Lua 执行调度器。
 *
 * 设计要点：
 * - 世界线程只调 [onServerTick]：挑槽位、发租约、提交到工作线程，然后立刻返回；
 * - 工作线程只执行 [ScheduledTask.runOnce]，不能碰世界；
 * - 公平性用 CFS 式"累计虚拟运行时间"，谁跑得少谁先跑；
 * - 超预算标记"过热"，冷却若干 tick（抄 CC 的冷却制，比硬切平滑）；
 * - 硬超时由独立看门狗置 abort 位，任务自己检查后退出。
 */
class LuaScheduler(private val config: SchedulerConfig = SchedulerConfig()) : AutoCloseable {

    private class Slot(val id: UUID, val task: ScheduledTask) {
        val inbox = ConcurrentLinkedQueue<Any>()
        val lease = AtomicBoolean(false)
        val abort = AtomicBoolean(false)

        @Volatile var state: SlotState = SlotState.IDLE
        @Volatile var virtualRuntimeNanos: Long = 0
        @Volatile var hotUntilTick: Long = 0
        @Volatile var runningSince: Long = 0
        @Volatile var lastOutcome: RunOutcome = RunOutcome.IDLE
        @Volatile var runs: Long = 0
        @Volatile var budgetHits: Long = 0
        @Volatile var aborts: Long = 0
    }

    private val slots = ConcurrentHashMap<UUID, Slot>()
    private val commands = ConcurrentLinkedQueue<WorldCommand>()
    private val active = AtomicInteger(0)
    private val workerCounter = AtomicInteger(0)

    @Volatile private var tick: Long = 0

    private val executor = Executors.newFixedThreadPool(config.poolSize) { runnable ->
        Thread(runnable, "graft-lua-worker-${workerCounter.incrementAndGet()}").apply { isDaemon = true }
    }

    private val watchdog: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "graft-lua-watchdog").apply { isDaemon = true }
    }

    init {
        watchdog.scheduleAtFixedRate(
            { checkWatchdog() },
            config.watchdogIntervalMs,
            config.watchdogIntervalMs,
            TimeUnit.MILLISECONDS,
        )
    }

    // ---------------------------------------------------------------- 对外 API

    fun register(id: UUID, task: ScheduledTask) {
        slots[id] = Slot(id, task)
    }

    fun unregister(id: UUID) {
        slots.remove(id)?.let { slot ->
            slot.abort.set(true)
            slot.state = SlotState.FAULT
            runCatching { slot.task.dispose() }
        }
    }

    /** 世界线程投递事件（必须线程安全）。 */
    fun post(id: UUID, event: Any) {
        slots[id]?.inbox?.add(event)
    }

    /** 工作线程把世界操作排进来；世界线程在 tick 末尾取走执行。 */
    fun queueCommand(command: WorldCommand) {
        commands.add(command)
    }

    fun drainCommands(): List<WorldCommand> {
        val out = ArrayList<WorldCommand>()
        while (true) {
            val c = commands.poll() ?: break
            out.add(c)
        }
        return out
    }

    fun stats(): List<ComputerStats> = slots.values.map { slot ->
        ComputerStats(
            id = slot.id,
            name = slot.task.name,
            state = slot.state,
            runs = slot.runs,
            budgetHits = slot.budgetHits,
            aborts = slot.aborts,
            virtualRuntimeMs = TimeUnit.NANOSECONDS.toMillis(slot.virtualRuntimeNanos),
            lastOutcome = slot.lastOutcome,
        )
    }

    fun stateOf(id: UUID): SlotState? = slots[id]?.state

    /** 世界线程每 tick 调一次；只派活，不等待。 */
    fun onServerTick() {
        val currentTick = ++tick
        var usedMs = 0

        val ready = slots.values
            .filter { slot ->
                slot.inbox.isNotEmpty() &&
                    (slot.state == SlotState.READY ||
                        slot.state == SlotState.IDLE ||
                        slot.state == SlotState.COOLING)
            }
            .sortedBy { it.virtualRuntimeNanos }

        for (slot in ready) {
            if (slot.hotUntilTick > currentTick) {
                slot.state = SlotState.COOLING
                continue
            }
            // 按各机器自己的预算记账（CPU 档位不同，不能再用固定值近似）
            val budget = slot.task.budgetMs().takeIf { it > 0 } ?: config.perComputerMs
            // 本 tick 还没派过活时至少放行一台：不然 perComputerMs > globalMsPerTick
            // 的配置会让所有机器永远轮不上（调参一改小就全线卡死）
            if (usedMs > 0 && usedMs + budget > config.globalMsPerTick) break
            if (active.get() >= config.poolSize) break
            if (!slot.lease.compareAndSet(false, true)) continue

            slot.state = SlotState.RUNNING
            slot.abort.set(false)
            slot.runningSince = System.nanoTime()
            active.incrementAndGet()
            // 本轮最多能借到的全局额度：会计总额度可能小于单机预算（台数一多就会被摊薄），
            // 不能让单台机器因为并列的邻居把墙钟预算砍到 1~2ms——那样任何脚本都跑不完。
            val capMs = (config.globalMsPerTick - usedMs).coerceAtLeast(budget)
            usedMs += capMs

            val batch = drainInbox(slot)
            executor.execute { runSlot(slot, batch, budget, capMs) }
        }
    }

    // ---------------------------------------------------------------- 内部实现

    private fun drainInbox(slot: Slot): List<Any> {
        val batch = ArrayList<Any>()
        while (true) {
            val event = slot.inbox.poll() ?: break
            batch.add(event)
        }
        return batch
    }

    private fun runSlot(slot: Slot, events: List<Any>, budgetMs: Int, capMs: Int) {
        val startedAt = System.nanoTime()
        val deadline = startedAt + TimeUnit.MILLISECONDS.toNanos(capMs.toLong())

        val outcome = try {
            slot.task.runOnce(events, deadline, slot.abort)
        } catch (t: Throwable) {
            slot.lastOutcome = RunOutcome.ERROR
            RunOutcome.ERROR
        }

        val elapsed = System.nanoTime() - startedAt
        slot.virtualRuntimeNanos += elapsed
        slot.runs++
        slot.runningSince = 0
        slot.lastOutcome = outcome

        if (outcome == RunOutcome.ABORTED) {
            slot.aborts++
            slot.task.onAbort()
        }

        slot.lease.set(false)
        active.decrementAndGet()

        slot.state = when (outcome) {
            RunOutcome.BUDGET_EXCEEDED -> {
                slot.budgetHits++
                // 冷却 N 个 tick：当前 tick 记为 T，T+1..T+N 跳过，T+N+1 恢复。
                slot.hotUntilTick = tick + config.cooldownTicks + 1
                SlotState.COOLING
            }
            RunOutcome.ABORTED -> SlotState.FAULT
            RunOutcome.YIELDED -> if (slot.inbox.isEmpty()) SlotState.IDLE else SlotState.READY
            else -> if (slot.inbox.isEmpty()) SlotState.IDLE else SlotState.READY
        }
    }

    private fun checkWatchdog() {
        val now = System.nanoTime()
        val timeout = TimeUnit.MILLISECONDS.toNanos(config.hardTimeoutMs)
        for (slot in slots.values) {
            val since = slot.runningSince
            if (since != 0L && now - since > timeout && slot.abort.compareAndSet(false, true)) {
                // 任务会在下一次检查 abort 时退出；若它完全不检查，就只能靠 VM 侧配合。
            }
        }
    }

    fun enqueuedCommands(): Int = commands.size

    override fun close() {
        watchdog.shutdownNow()
        executor.shutdownNow()
        executor.awaitTermination(2, TimeUnit.SECONDS)
    }
}
