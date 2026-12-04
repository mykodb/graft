package cn.mykodb.graft.computer.rtg

import cn.mykodb.graft.registry.ModDataComponents
import cn.mykodb.graft.registry.ModItems
import com.mojang.serialization.MapCodec
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.util.RandomSource
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityTicker
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.block.Mirror
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.block.state.properties.EnumProperty
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState

/**
 * 同位素电池方块：微光、冒着余热；信息走 Jade HUD 或 `/graft rtg info`，右键只用于装回核心。
 */
class RtgBlock(properties: Properties) : Block(properties), EntityBlock {

    override fun codec(): MapCodec<out Block> = simpleCodec(::RtgBlock)

    init {
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.UP))
    }

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        builder.add(FACING)
    }

    override fun getStateForPlacement(context: BlockPlaceContext): BlockState =
        defaultBlockState().setValue(FACING, context.nearestLookingDirection.opposite)

    override fun rotate(state: BlockState, rotation: Rotation): BlockState =
        state.setValue(FACING, rotation.rotate(state.getValue(FACING)))

    override fun mirror(state: BlockState, mirror: Mirror): BlockState =
        state.setValue(FACING, mirror.mirror(state.getValue(FACING)))

    override fun newBlockEntity(pos: BlockPos, state: BlockState): BlockEntity =
        RtgBlockEntity(pos, state)

    override fun <T : BlockEntity> getTicker(
        level: Level,
        blockState: BlockState,
        type: BlockEntityType<T>,
    ): BlockEntityTicker<T>? {
        if (level.isClientSide) return null
        return BlockEntityTicker { lvl, _, _, be ->
            if (!lvl.isClientSide && be is RtgBlockEntity) be.serverTick()
        }
    }

    override fun animateTick(state: BlockState, level: Level, pos: BlockPos, random: RandomSource) {
        val x = pos.x + 0.5
        val y = pos.y + 1.0
        val z = pos.z + 0.5
        if (random.nextInt(8) == 0) {
            level.addParticle(
                ParticleTypes.SMOKE,
                x + (random.nextDouble() - 0.5) * 0.4,
                y,
                z + (random.nextDouble() - 0.5) * 0.4,
                0.0, 0.01, 0.0,
            )
        }
        if (random.nextInt(50) == 0) {
            level.addParticle(
                ParticleTypes.ELECTRIC_SPARK,
                x + (random.nextDouble() - 0.5) * 0.6,
                y - 0.1,
                z + (random.nextDouble() - 0.5) * 0.6,
                0.0, 0.0, 0.0,
            )
        }
    }

    override fun playerDestroy(
        level: Level,
        player: Player,
        pos: BlockPos,
        state: BlockState,
        blockEntity: BlockEntity?,
        tool: ItemStack,
    ) {
        super.playerDestroy(level, player, pos, state, blockEntity, tool)
        val age = (blockEntity as? RtgBlockEntity)?.ageTicksRaw() ?: 0L
        val drop = ItemStack(ModItems.RTG.get())
        drop.set(ModDataComponents.RTG_AGE_TICKS, age)
        popResource(level, pos, drop)
    }

    companion object {
        val FACING: EnumProperty<Direction> = BlockStateProperties.FACING
    }
}
