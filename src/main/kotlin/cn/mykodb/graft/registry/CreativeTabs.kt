package cn.mykodb.graft.registry

import cn.mykodb.graft.Graft
import cn.mykodb.graft.computer.drive.DriveItem
import cn.mykodb.graft.computer.cable.CableLane
import cn.mykodb.graft.computer.drive.DriveTier
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.world.item.CreativeModeTab
import net.minecraft.world.item.CreativeModeTabs
import net.neoforged.neoforge.registries.DeferredHolder
import net.neoforged.neoforge.registries.DeferredRegister

object CreativeTabs {
    val CREATIVE_MODE_TABS: DeferredRegister<CreativeModeTab> =
        DeferredRegister.create(Registries.CREATIVE_MODE_TAB, Graft.MOD_ID)

    val GRAFT_TAB: DeferredHolder<CreativeModeTab, CreativeModeTab> =
        CREATIVE_MODE_TABS.register("graft") { ->
            CreativeModeTab.builder()
                .title(Component.translatable("itemGroup.graft"))
                .withTabsBefore(CreativeModeTabs.COMBAT)
                .icon { ModItems.SCRATCH_CARD.toStack() }
                .displayItems { _, output ->
                    // 按物品注册表展示物品
                    // ITEMS.entries.forEach { output.accept(it.get().defaultInstance) }
                    output.accept(ModItems.COMPUTER)
                    output.accept(ModItems.RTG)
                    output.accept(ModItems.LAMP)
                    output.accept(ModItems.BATTERY)
                    CableLane.entries.forEach { lane -> output.accept(ModItems.cableItem(lane)) }
                    output.accept(ModItems.WRENCH)
                    output.accept(ModItems.CABLE_PLACER)
                    DriveTier.entries.forEach { output.accept(DriveItem.create(it)) }
                    output.accept(ModItems.SCRATCH_CARD)
                    output.accept(ModItems.SCREWDRIVER)
                    output.accept(ModItems.DRIVE_BANK)
                    output.accept(ModItems.DIMENSION_RELAY)
                    output.accept(ModItems.WIRELESS_AP)
                    output.accept(ModItems.LINK_CARD)
                    output.accept(ModItems.CPU_U1)
                    output.accept(ModItems.CPU_U2)
                    output.accept(ModItems.CPU_U3)
                    output.accept(ModItems.RAM)
                    output.accept(ModItems.TERMINAL)
                    output.accept(ModItems.AUDIO)
                    output.accept(ModItems.NET)
                    output.accept(ModItems.NET_UNBOUNDED)
                    output.accept(cn.mykodb.graft.computer.firmware.FirmwareItem.defaultRom())
                }.build()
        }
}
