package cn.mykodb.graft.computer.battery

import com.mojang.serialization.MapCodec
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState

/** 电池组方块。 */
class BatteryBlock(properties: Properties) : Block(properties), EntityBlock {

    override fun codec(): MapCodec<out Block> = simpleCodec(::BatteryBlock)

    override fun newBlockEntity(pos: BlockPos, state: BlockState): BlockEntity =
        BatteryBlockEntity(pos, state)
}
