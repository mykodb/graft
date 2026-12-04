package cn.mykodb.graft.registry

import cn.mykodb.graft.Graft
import cn.mykodb.graft.computer.cable.CablePlacerItem
import cn.mykodb.graft.computer.cable.CableItem
import cn.mykodb.graft.computer.cable.WrenchItem
import cn.mykodb.graft.computer.cable.CableLane
import cn.mykodb.graft.computer.drive.DriveItem
import cn.mykodb.graft.computer.rtg.RtgBlockItem
import net.minecraft.world.item.Item
import cn.mykodb.graft.scratch.ScratchCardItem
import net.minecraft.resources.Identifier
import net.neoforged.neoforge.registries.DeferredRegister

object ModItems {
    val ITEMS: DeferredRegister.Items = DeferredRegister.createItems(Graft.MOD_ID)

    val COMPUTER = ITEMS.registerItem("computer") { properties ->
        cn.mykodb.graft.computer.ComputerBlockItem(ModBlocks.COMPUTER.get(), properties)
    }

    /** RTG 的方块物品：带年龄，拆装不重置。 */
    val RTG = ITEMS.registerItem("rtg") { properties -> RtgBlockItem(ModBlocks.RTG.get(), properties) }

    val WIRELESS_AP = ITEMS.registerSimpleBlockItem(ModBlocks.WIRELESS_AP)
    val DIMENSION_RELAY = ITEMS.registerSimpleBlockItem(ModBlocks.DIMENSION_RELAY)
    val LINK_CARD = ITEMS.registerItem("link_card") { properties ->
        cn.mykodb.graft.computer.relay.LinkCardItem(properties.stacksTo(1))
    }
    val DRIVE_BANK = ITEMS.registerSimpleBlockItem(ModBlocks.DRIVE_BANK)
    val LAMP = ITEMS.registerSimpleBlockItem(ModBlocks.LAMP)
    val BATTERY = ITEMS.registerSimpleBlockItem(ModBlocks.BATTERY)

    private val CABLE_POWER = ITEMS.registerItem("cable_power") { properties ->
        CableItem(CableLane.POWER, properties)
    }
    private val CABLE_DATA = ITEMS.registerItem("cable_data") { properties ->
        CableItem(CableLane.DATA, properties)
    }
    private val CABLE_AE = ITEMS.registerItem("cable_ae") { properties ->
        CableItem(CableLane.AE, properties)
    }
    private val CABLE_WHITE = ITEMS.registerItem("cable_white") { properties ->
        CableItem(CableLane.WHITE, properties)
    }

    val WRENCH = ITEMS.registerItem("wrench") { properties -> WrenchItem(properties) }

    val SCREWDRIVER = ITEMS.registerItem("screwdriver") { properties ->
        cn.mykodb.graft.computer.module.ScrewdriverItem(properties)
    }

    /** CPU-1：1ms / 50k 指令。 */
    val CPU_U1 = ITEMS.registerItem("cpu_u1") { p ->
        cn.mykodb.graft.computer.module.ModuleItem("cpu", p, cpuBudgetMs = 1, cpuInstructions = 50_000, fePerTick = 1.0)
    }

    /** CPU-2：2ms / 100k 指令（标准）。 */
    val CPU_U2 = ITEMS.registerItem("cpu_u2") { p ->
        cn.mykodb.graft.computer.module.ModuleItem("cpu", p, cpuBudgetMs = 2, cpuInstructions = 100_000, fePerTick = 2.0)
    }

    /** CPU-3：4ms / 250k 指令。 */
    val CPU_U3 = ITEMS.registerItem("cpu_u3") { p ->
        cn.mykodb.graft.computer.module.ModuleItem("cpu", p, cpuBudgetMs = 4, cpuInstructions = 250_000, fePerTick = 4.0)
    }
    val TERMINAL = ITEMS.registerItem("terminal") { p ->
        cn.mykodb.graft.computer.module.ModuleItem("terminal", p, fePerTick = 1.0)
    }
    val AUDIO = ITEMS.registerItem("audio") { p ->
        cn.mykodb.graft.computer.module.ModuleItem("audio", p, fePerTick = 0.5)
    }
    val RAM = ITEMS.registerItem("ram") { p ->
        cn.mykodb.graft.computer.module.ModuleItem("ram", p, fePerTick = 0.5)
    }
    /** 网卡（科学卡）：距离由脚本按档位给定，待机 + 按距离计费。 */
    val NET = ITEMS.registerItem("net") { p ->
        cn.mykodb.graft.computer.module.ModuleItem(
            "net", p,
            wirelessMode = cn.mykodb.graft.computer.wireless.WirelessMode.TUNABLE,
        )
    }

    /** 网卡（唯心卡）：不看距离，固定高位费率；合成条件待定，暂时只在创造栏。 */
    val NET_UNBOUNDED = ITEMS.registerItem("net_unbounded") { p ->
        cn.mykodb.graft.computer.module.ModuleItem(
            "net", p,
            wirelessMode = cn.mykodb.graft.computer.wireless.WirelessMode.UNBOUNDED,
        )
    }

    /** 固件（只读）：装进机箱的固件槽，决定 /rom 里有什么。 */
    val FIRMWARE = ITEMS.registerItem("firmware") { p ->
        cn.mykodb.graft.computer.firmware.FirmwareItem(p)
    }

    /** 两点拉线工具。 */
    val CABLE_PLACER = ITEMS.registerItem("cable_placer") { properties -> CablePlacerItem(properties) }

    fun cableItem(lane: CableLane) = when (lane) {
        CableLane.POWER -> CABLE_POWER
        CableLane.DATA -> CABLE_DATA
        CableLane.AE -> CABLE_AE
        CableLane.WHITE -> CABLE_WHITE
    }

    /** 可拆卸硬盘：内容按 `drive_uuid` 存在服务端，物品只带档位与标签。 */
    val DRIVE = ITEMS.registerItem("drive") { properties -> DriveItem(properties) }

    /** 默认给一个 `common` 变体 */
    val SCRATCH_CARD = ITEMS.registerItem("scratch_card") { properties ->
        ScratchCardItem(
            properties.component(
                ModDataComponents.CARD_VARIANT,
                Identifier.fromNamespaceAndPath(Graft.MOD_ID, "common"),
            )
        )
    }

}
