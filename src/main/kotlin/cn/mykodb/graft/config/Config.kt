package cn.mykodb.graft.config

import cn.mykodb.graft.computer.scheduler.SchedulerConfig
import net.neoforged.neoforge.common.ModConfigSpec

/** 模组配置（COMMON）。 */
object Config {

    private val BUILDER = ModConfigSpec.Builder()

    /** Lua 工作线程数：并行跑几台计算机。 */
    val schedulerPoolSize: ModConfigSpec.IntValue = BUILDER
        .comment(
            "Lua 工作线程数（同时跑几台计算机的脚本）。",
            "1 = 串行（保守）；2-4 = 多台并行，大服建议按核数的一半。",
        )
        .defineInRange("scheduler.poolSize", 2, 1, 8)

    /** 每 tick 全服 Lua 预算。 */
    val schedulerGlobalMs: ModConfigSpec.IntValue = BUILDER
        .comment(
            "每 tick 全服 Lua 总预算（毫秒）。",
            "太小会导致机器轮不上（响应变慢），太大可能拖 tick；建议不超过 tick 的 1/3。",
        )
        .defineInRange("scheduler.globalMsPerTick", 12, 2, 40)

    /** 单台计算机每次唤醒的预算。 */
    val schedulerPerComputerMs: ModConfigSpec.IntValue = BUILDER
        .comment("单台计算机每次唤醒的墙钟预算（毫秒）。")
        .defineInRange("scheduler.perComputerMs", 2, 1, 8)

    /** 超预算后的冷却 tick。 */
    val schedulerCooldownTicks: ModConfigSpec.IntValue = BUILDER
        .comment("某台计算机超预算后冷却几个 tick，避免霸占 worker。")
        .defineInRange("scheduler.cooldownTicks", 1, 0, 20)

    /** 硬超时：不让出就杀 VM。 */
    val schedulerHardTimeoutMs: ModConfigSpec.IntValue = BUILDER
        .comment("硬超时（毫秒）：程序长时间不让出，超过就终止它的 VM。")
        .defineInRange("scheduler.hardTimeoutMs", 7000, 1000, 60000)

    // ---------------------------------------------------------------- 电量

    /** 模块耗电倍率（整合包平衡用）。 */
    val powerModuleCostMultiplier: ModConfigSpec.DoubleValue = BUILDER
        .comment(
            "模块耗电倍率：实际耗电 = 模块基准值 × 该倍率。",
            "1.0 = 默认；0.5 = 电脑耗电减半；2.0 = 翻倍。",
        )
        .defineInRange("power.moduleCostMultiplier", 1.0, 0.0, 100.0)

    /** 硬盘空闲耗电倍率。 */
    val powerDriveIdleMultiplier: ModConfigSpec.DoubleValue = BUILDER
        .comment("硬盘空闲耗电倍率（同上，只作用于硬盘）。")
        .defineInRange("power.driveIdleMultiplier", 1.0, 0.0, 100.0)

    /** 计算机内部缓冲上限。 */
    val powerComputerCapacity: ModConfigSpec.IntValue = BUILDER
        .comment("计算机内部电量缓冲上限（FE）。")
        .defineInRange("power.computerCapacity", 100_000, 1_000, 10_000_000)

    /** 每 tick 最多从相邻方块拉多少 FE。 */
    val powerMaxPullPerTick: ModConfigSpec.IntValue = BUILDER
        .comment("每 tick 最多从相邻方块拉多少 FE。")
        .defineInRange("power.maxPullPerTick", 1_000, 1, 1_000_000)

    // 终端快捷键（客户端读取）：格式 "ctrl+t"、"shift+f1"、"alt+enter"
    val keyTerminate = BUILDER
        .comment("终止当前程序")
        .define("keys.terminate", "ctrl+t")

    val keyReboot = BUILDER
        .comment("重启计算机")
        .define("keys.reboot", "ctrl+r")

    val keyShutdown = BUILDER
        .comment("关机")
        .define("keys.shutdown", "ctrl+s")

    val keyClose = BUILDER
        .comment("关闭界面（程序继续运行）")
        .define("keys.close", "ctrl+w")

    val SPEC: ModConfigSpec = BUILDER.build()

    /** 从配置读出调度器参数（配置没加载时回落到默认值）。 */
    fun schedulerConfig(): SchedulerConfig = SchedulerConfig(
        poolSize = schedulerPoolSize.get(),
        perComputerMs = schedulerPerComputerMs.get(),
        globalMsPerTick = schedulerGlobalMs.get(),
        cooldownTicks = schedulerCooldownTicks.get(),
        hardTimeoutMs = schedulerHardTimeoutMs.get().toLong(),
    )
}
