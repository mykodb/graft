package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.scheduler.ComputerStats
import cn.mykodb.graft.computer.scheduler.LuaScheduler
import cn.mykodb.graft.computer.scheduler.ScheduledTask
import java.util.UUID

/**
 * 全服唯一的脚本运行时入口。
 *
 * 世界线程只在这里做三件事：注册/注销计算机、投递事件、每 tick 驱动一次调度器并执行命令。
 * 真正的 Lua 执行在 [LuaScheduler] 的 worker 线程里。
 */
object ComputerService {

    /** 延迟创建：等配置加载完再读参数；配置没加载时用默认值。 */
    val scheduler: LuaScheduler by lazy {
        val config = runCatching { cn.mykodb.graft.config.Config.schedulerConfig() }
            .getOrElse { cn.mykodb.graft.computer.scheduler.SchedulerConfig() }
        LuaScheduler(config)
    }

    fun register(id: UUID, task: ScheduledTask) = scheduler.register(id, task)

    fun unregister(id: UUID) = scheduler.unregister(id)

    fun post(id: UUID, event: Any) = scheduler.post(id, event)

    /** 由 ServerTickEvent.Post 调用。 */
    fun tick() {
        scheduler.onServerTick()
        for (command in scheduler.drainCommands()) {
            runCatching { command() }
        }
    }

    fun stats(): List<ComputerStats> = scheduler.stats()
}