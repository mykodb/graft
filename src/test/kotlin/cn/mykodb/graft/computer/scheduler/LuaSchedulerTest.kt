package cn.mykodb.graft.computer.scheduler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LuaSchedulerTest {

    private class TestTask(
        override val name: String,
        private val body: (List<Any>, Long, AtomicBoolean) -> RunOutcome = { _, _, _ -> RunOutcome.COMPLETED },
    ) : ScheduledTask {
        val seen = CopyOnWriteArrayList<Any>()
        val runs = AtomicInteger()

        override fun runOnce(events: List<Any>, deadlineNanos: Long, abort: AtomicBoolean): RunOutcome {
            runs.incrementAndGet()
            seen.addAll(events)
            return body(events, deadlineNanos, abort)
        }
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
    fun `事件按投递顺序交给任务`() {
        LuaScheduler(SchedulerConfig(poolSize = 1)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = TestTask("ordered")
            scheduler.register(id, task)
            scheduler.post(id, "a")
            scheduler.post(id, "b")
            scheduler.post(id, "c")

            scheduler.onServerTick()
            awaitSettled(scheduler)

            assertEquals(listOf("a", "b", "c"), task.seen)
            assertEquals(1, task.runs.get())
        }
    }

    @Test
    fun `onServerTick 不阻塞世界线程`() {
        LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 50)).use { scheduler ->
            val id = UUID.randomUUID()
            val task = TestTask("slow") { _, _, _ ->
                Thread.sleep(120)
                RunOutcome.COMPLETED
            }
            scheduler.register(id, task)
            scheduler.post(id, "x")

            val started = System.nanoTime()
            scheduler.onServerTick()
            val tickMs = (System.nanoTime() - started) / 1_000_000

            assertTrue(tickMs < 40, "onServerTick 应该立刻返回，实际阻塞了 ${tickMs}ms")
            awaitSettled(scheduler, 2000)
            assertEquals(1, task.runs.get())
        }
    }

    @Test
    fun `超预算会进入冷却且冷却期内不重跑`() {
        LuaScheduler(
            SchedulerConfig(poolSize = 1, perComputerMs = 100, globalMsPerTick = 100, cooldownTicks = 1),
        ).use { scheduler ->
            val id = UUID.randomUUID()
            val task = TestTask("hot") { _, _, _ -> RunOutcome.BUDGET_EXCEEDED }
            scheduler.register(id, task)
            scheduler.post(id, "x")

            scheduler.onServerTick()
            awaitSettled(scheduler)
            assertEquals(1, task.runs.get())
            assertEquals(SlotState.COOLING, scheduler.stateOf(id))

            // 冷却期内再投事件也不应执行
            scheduler.post(id, "y")
            scheduler.onServerTick()
            awaitSettled(scheduler)
            assertEquals(1, task.runs.get(), "冷却期内不应重跑")

            // 冷却结束，恢复执行
            scheduler.onServerTick()
            awaitSettled(scheduler)
            assertEquals(2, task.runs.get())
        }
    }

    @Test
    fun `全局预算限制每 tick 的启动数量`() {
        LuaScheduler(
            SchedulerConfig(poolSize = 1, perComputerMs = 2, globalMsPerTick = 2, cooldownTicks = 0),
        ).use { scheduler ->
            val ids = List(3) { UUID.randomUUID() }
            val tasks = ids.map { TestTask("t") }
            ids.forEachIndexed { i, id -> scheduler.register(id, tasks[i]) }

            repeat(3) {
                ids.forEach { scheduler.post(it, "x") }
                scheduler.onServerTick()
                awaitSettled(scheduler)
            }

            // 每次只启动一台，三 tick 后应各跑一次（CFS 按累计运行时间挑人）
            tasks.forEach { assertEquals(1, it.runs.get(), "每台都应轮到一次") }
        }
    }

    @Test
    fun `硬超时会置 abort 位并进入故障态`() {
        LuaScheduler(
            SchedulerConfig(
                poolSize = 1,
                perComputerMs = 10_000,
                globalMsPerTick = 10_000,
                hardTimeoutMs = 100,
                watchdogIntervalMs = 20,
                cooldownTicks = 0,
            ),
        ).use { scheduler ->
            val id = UUID.randomUUID()
            val task = object : ScheduledTask {
                override val name = "spin"

                override fun runOnce(events: List<Any>, deadlineNanos: Long, abort: AtomicBoolean): RunOutcome {
                    val end = System.nanoTime() + 2_000_000_000L
                    while (!abort.get() && System.nanoTime() < end) {
                        Thread.onSpinWait()
                    }
                    return if (abort.get()) RunOutcome.ABORTED else RunOutcome.COMPLETED
                }
            }
            scheduler.register(id, task)
            scheduler.post(id, "x")
            scheduler.onServerTick()

            awaitSettled(scheduler, 3000)
            assertEquals(SlotState.FAULT, scheduler.stateOf(id))
            assertTrue(scheduler.stats().first().aborts >= 1)
        }
    }

    @Test
    fun `任务可以把世界操作排回主线程`() {
        LuaScheduler(SchedulerConfig(poolSize = 1)).use { scheduler ->
            val id = UUID.randomUUID()
            val applied = AtomicInteger()
            val task = TestTask("commands") { _, _, _ ->
                scheduler.queueCommand { applied.incrementAndGet() }
                RunOutcome.COMPLETED
            }
            scheduler.register(id, task)
            scheduler.post(id, "x")
            scheduler.onServerTick()
            awaitSettled(scheduler)

            val commands = scheduler.drainCommands()
            assertEquals(1, commands.size)
            commands.forEach { it() }
            assertEquals(1, applied.get())
        }
    }
}