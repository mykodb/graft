package cn.mykodb.graft.computer.module

import cn.mykodb.graft.computer.wireless.WirelessMode
import net.minecraft.world.item.Item

/**
 * 硬件模块：装进计算机的槽位，给机器增加一种能力。
 *
 * capability 取值：cpu / terminal / audio / drive / net
 */
class ModuleItem(
    val capability: String,
    properties: Properties,
    /** CPU 专用：每次唤醒的墙钟预算（ms）。 */
    val cpuBudgetMs: Int = 0,
    /** CPU 专用：单次唤醒的指令上限。 */
    val cpuInstructions: Int = 0,
    /** 这个模块每 tick 的耗电（FE/t）。 */
    val fePerTick: Double = 0.0,
    /**
     * 无线模式（net 模块专用）。
     *
     * 卡本身不带距离状态：可调卡只声明"我能调到哪一档"，
     * 具体开多远由脚本 `wireless.open(apId, distance)` 在会话里给。
     */
    val wirelessMode: WirelessMode = WirelessMode.NONE,
) : Item(properties)
