package cn.mykodb.graft.computer.drive

import com.mojang.serialization.MapCodec
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState

/** 硬盘库：8 个硬盘槽，电脑通过网络访问里面的盘。 */
class DriveBankBlock(properties: Properties) : Block(properties), EntityBlock, cn.mykodb.graft.computer.Configurable {

    /** 螺丝刀：打开硬盘库界面。 */
    override fun openConfig(
        player: net.minecraft.server.level.ServerPlayer,
        level: net.minecraft.world.level.Level,
        pos: BlockPos,
    ): Boolean {
        val be = level.getBlockEntity(pos) as? DriveBankBlockEntity ?: return false
        if (!be.ownership.canOpen(player.uuid)) return false
        player.openMenu(
            object : net.minecraft.world.MenuProvider {
                override fun getDisplayName() = net.minecraft.network.chat.Component.translatable("graft.drive_bank")
                override fun createMenu(
                    containerId: Int,
                    inventory: net.minecraft.world.entity.player.Inventory,
                    p: net.minecraft.world.entity.player.Player,
                ) = DriveBankMenu(containerId, be.drives, inventory, be, player.uuid)
            },
        )
        return true
    }

    override fun codec(): MapCodec<out Block> = simpleCodec(::DriveBankBlock)

    override fun setPlacedBy(
        level: net.minecraft.world.level.Level,
        pos: BlockPos,
        state: BlockState,
        placer: net.minecraft.world.entity.LivingEntity?,
        stack: net.minecraft.world.item.ItemStack,
    ) {
        super.setPlacedBy(level, pos, state, placer, stack)
        if (level.isClientSide) return
        val be = level.getBlockEntity(pos) as? DriveBankBlockEntity ?: return
        val fromItem = stack.get(cn.mykodb.graft.registry.ModDataComponents.OWNERSHIP.get())
        be.ownership = fromItem ?: cn.mykodb.graft.computer.perm.Ownership(
            (placer as? net.minecraft.world.entity.player.Player)?.uuid,
            true,
        )
    }

    override fun newBlockEntity(pos: BlockPos, state: BlockState): BlockEntity =
        DriveBankBlockEntity(pos, state)

}
