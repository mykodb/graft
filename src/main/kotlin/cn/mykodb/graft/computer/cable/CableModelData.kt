package cn.mykodb.graft.computer.cable

import net.minecraft.world.level.block.state.BlockState
import net.neoforged.neoforge.model.data.ModelProperty

/** 线缆方块实体向烘焙模型暴露的伪装状态。 */
object CableModelData {
    val CAMOUFLAGE: ModelProperty<BlockState> = ModelProperty()
}
