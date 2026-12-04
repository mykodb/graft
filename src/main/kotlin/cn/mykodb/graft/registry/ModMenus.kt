package cn.mykodb.graft.registry

import cn.mykodb.graft.Graft
import cn.mykodb.graft.scratch.ScratchCardMenu
import cn.mykodb.graft.scratch.ScratchCardView
import net.minecraft.core.registries.Registries
import net.minecraft.world.inventory.MenuType
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension
import net.neoforged.neoforge.registries.DeferredHolder
import net.neoforged.neoforge.registries.DeferredRegister
import java.util.function.Supplier

object ModMenus {
    val MENUS = DeferredRegister.create(Registries.MENU, Graft.MOD_ID)

    val COMPUTER_MODULES: DeferredHolder<MenuType<*>, MenuType<cn.mykodb.graft.computer.module.ComputerModulesMenu>> =
        MENUS.register("computer_modules", Supplier {
            IMenuTypeExtension.create { windowId, inventory, _: net.minecraft.network.RegistryFriendlyByteBuf? ->
                cn.mykodb.graft.computer.module.ComputerModulesMenu(
                    windowId,
                    net.minecraft.world.SimpleContainer(cn.mykodb.graft.computer.module.ComputerModulesMenu.SLOTS),
                    inventory,
                )
            }
        })

    val DRIVE_BANK: DeferredHolder<MenuType<*>, MenuType<cn.mykodb.graft.computer.drive.DriveBankMenu>> =
        MENUS.register("drive_bank", Supplier {
            IMenuTypeExtension.create { windowId, inventory, _: net.minecraft.network.RegistryFriendlyByteBuf? ->
                cn.mykodb.graft.computer.drive.DriveBankMenu(
                    windowId,
                    net.minecraft.world.SimpleContainer(cn.mykodb.graft.computer.drive.DriveBankMenu.SLOTS),
                    inventory,
                )
            }
        })

    val SCRATCH_CARD: DeferredHolder<MenuType<*>, MenuType<ScratchCardMenu>> =
        MENUS.register("scratch_card", Supplier {
            IMenuTypeExtension.create { windowId, _, data ->
                ScratchCardMenu(windowId, ScratchCardView.read(data))
            }
        })

    val WIRELESS_AP: DeferredHolder<MenuType<*>, MenuType<cn.mykodb.graft.computer.wireless.WirelessApMenu>> =
        MENUS.register("wireless_ap", Supplier {
            IMenuTypeExtension.create { windowId, _, data ->
                // 服务端实例由方块自己开（带方块实体）；这里的只用于客户端还原界面
                cn.mykodb.graft.computer.wireless.WirelessApMenu(
                    windowId,
                    null,
                    cn.mykodb.graft.computer.wireless.WirelessApView.read(data),
                )
            }
        })

}
