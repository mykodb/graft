package cn.mykodb.graft.computer.relay

import com.mojang.serialization.MapCodec
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState

/**
 * 维度中继器：成对使用，把两个维度的网络"接通"。
 *
 * 网络本身永远不跨维度；跨维度访问必须经过这里。
 */
class DimensionRelayBlock(properties: Properties) : Block(properties), EntityBlock {

    override fun codec(): MapCodec<out Block> = simpleCodec(::DimensionRelayBlock)

    override fun newBlockEntity(pos: BlockPos, state: BlockState): BlockEntity =
        DimensionRelayBlockEntity(pos, state)

    override fun <T : BlockEntity> getTicker(
        level: net.minecraft.world.level.Level,
        state: BlockState,
        type: net.minecraft.world.level.block.entity.BlockEntityType<T>,
    ): net.minecraft.world.level.block.entity.BlockEntityTicker<T>? =
        if (level.isClientSide) null else { _, _, _, be ->
            (be as? DimensionRelayBlockEntity)?.serverTick()
        }
}
