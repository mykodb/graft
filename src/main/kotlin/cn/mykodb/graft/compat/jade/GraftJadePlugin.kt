package cn.mykodb.graft.compat.jade

import cn.mykodb.graft.Graft
import cn.mykodb.graft.computer.ComputerBlock
import cn.mykodb.graft.computer.ComputerBlockEntity
import cn.mykodb.graft.computer.ComputerText
import cn.mykodb.graft.computer.battery.BatteryBlock
import cn.mykodb.graft.computer.battery.BatteryBlockEntity
import cn.mykodb.graft.computer.rtg.RtgBlock
import cn.mykodb.graft.computer.rtg.RtgBlockEntity
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import snownee.jade.api.BlockAccessor
import snownee.jade.api.IBlockComponentProvider
import snownee.jade.api.ITooltip
import snownee.jade.api.config.IPluginConfig
import snownee.jade.api.IWailaClientRegistration
import snownee.jade.api.IWailaPlugin
import snownee.jade.api.WailaPlugin

/**
 * Jade（玉）的可选集成：HUD 里显示 RTG 剩余寿命、计算机状态与电量。
 *
 * 只有装了 Jade 时这个类才会被加载；没装时完全没有引用，不会 NoClassDefFoundError。
 */
@WailaPlugin
class GraftJadePlugin : IWailaPlugin {

    override fun registerClient(registration: IWailaClientRegistration) {
        registration.registerBlockComponent(RtgProvider, RtgBlock::class.java)
        registration.registerBlockComponent(ComputerProvider, ComputerBlock::class.java)
    }
}

private object RtgProvider : IBlockComponentProvider {

    override fun getUid(): Identifier = Identifier.fromNamespaceAndPath(Graft.MOD_ID, "rtg")

    override fun appendTooltip(tooltip: ITooltip, accessor: BlockAccessor, config: IPluginConfig) {
        val rtg = accessor.blockEntity as? RtgBlockEntity ?: return
        tooltip.add(
            Component.translatable(
                "graft.rtg.tooltip.age",
                ComputerText.fmt1(rtg.percent()),
                ComputerText.fmt2(rtg.outputPerTick()),
                ComputerText.fmt1(rtg.ageYears()),
            ),
        )
    }
}

private object ComputerProvider : IBlockComponentProvider {

    override fun getUid(): Identifier = Identifier.fromNamespaceAndPath(Graft.MOD_ID, "computer")

    override fun appendTooltip(tooltip: ITooltip, accessor: BlockAccessor, config: IPluginConfig) {
        val computer = accessor.blockEntity as? ComputerBlockEntity ?: return
        tooltip.add(
            Component.translatable(
                "graft.computer.jade.line",
                ComputerText.status(computer.status),
            ),
        )
        val files = computer.programFiles()
        if (files.isNotEmpty()) {
            tooltip.add(Component.translatable("graft.computer.jade.drive", files.joinToString(", ")))
        }
    }
}
