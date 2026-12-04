package cn.mykodb.graft.computer.device

import com.mojang.serialization.MapCodec
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.block.state.properties.BooleanProperty

/** 可控灯：`lit` 决定亮度，脚本通过设备 id 开关。 */
class LampBlock(properties: Properties) : Block(properties), EntityBlock {

    init {
        registerDefaultState(stateDefinition.any().setValue(LIT, false))
    }

    override fun codec(): MapCodec<out Block> = simpleCodec(::LampBlock)

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        builder.add(LIT)
    }

    override fun setPlacedBy(
        level: net.minecraft.world.level.Level,
        pos: BlockPos,
        state: BlockState,
        placer: net.minecraft.world.entity.LivingEntity?,
        stack: net.minecraft.world.item.ItemStack,
    ) {
        super.setPlacedBy(level, pos, state, placer, stack)
        if (level.isClientSide) return
        val be = level.getBlockEntity(pos) as? LampBlockEntity ?: return
        val fromItem = stack.get(cn.mykodb.graft.registry.ModDataComponents.OWNERSHIP.get())
        be.ownership = fromItem ?: cn.mykodb.graft.computer.perm.Ownership(
            (placer as? net.minecraft.world.entity.player.Player)?.uuid,
            true,
        )
    }

    override fun newBlockEntity(pos: BlockPos, state: BlockState): BlockEntity = LampBlockEntity(pos, state)

    companion object {
        val LIT: BooleanProperty = BlockStateProperties.LIT
    }
}
