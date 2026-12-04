package cn.mykodb.graft.computer.wireless

import cn.mykodb.graft.computer.Configurable
import com.mojang.serialization.MapCodec
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.MenuProvider
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState

/**
 * 无线接入点（AP）：把所在网络暴露给空中的客户端。
 *
 * 自身没有范围概念——范围由客户端（网卡档位）决定。
 * 螺丝刀潜行右键打开配置界面（策略 + 待批准请求）。
 */
class WirelessApBlock(properties: Properties) : Block(properties), EntityBlock, Configurable {

    override fun codec(): MapCodec<out Block> = simpleCodec(::WirelessApBlock)

    override fun newBlockEntity(pos: BlockPos, state: BlockState): BlockEntity =
        WirelessApBlockEntity(pos, state)

    /** 螺丝刀：打开 AP 配置界面。 */
    override fun openConfig(player: ServerPlayer, level: Level, pos: BlockPos): Boolean {
        val be = level.getBlockEntity(pos) as? WirelessApBlockEntity ?: return false
        if (!be.ownership.canOpen(player.uuid)) return false
        val provider = object : MenuProvider {
            override fun getDisplayName(): Component = Component.translatable("graft.wireless_ap")

            override fun createMenu(
                containerId: Int,
                inventory: Inventory,
                p: Player,
            ): AbstractContainerMenu = WirelessApMenu(containerId, be, be.viewFor(player.uuid), player.uuid)

            override fun writeClientSideData(menu: AbstractContainerMenu, buffer: net.minecraft.network.RegistryFriendlyByteBuf) {
                (menu as? WirelessApMenu)?.view?.write(buffer)
            }
        }
        player.openMenu(provider)
        return true
    }

    override fun setPlacedBy(
        level: Level,
        pos: BlockPos,
        state: BlockState,
        placer: LivingEntity?,
        stack: ItemStack,
    ) {
        super.setPlacedBy(level, pos, state, placer, stack)
        if (level.isClientSide) return
        val be = level.getBlockEntity(pos) as? WirelessApBlockEntity ?: return
        val fromItem = stack.get(cn.mykodb.graft.registry.ModDataComponents.OWNERSHIP.get())
        be.applyOwnership(
            fromItem ?: cn.mykodb.graft.computer.perm.Ownership(
                (placer as? Player)?.uuid,
                true,
            ),
        )
    }

    override fun <T : BlockEntity> getTicker(
        level: Level,
        state: BlockState,
        type: net.minecraft.world.level.block.entity.BlockEntityType<T>,
    ): net.minecraft.world.level.block.entity.BlockEntityTicker<T>? =
        if (level.isClientSide) null else { _, _, _, be ->
            (be as? WirelessApBlockEntity)?.serverTick()
        }
}