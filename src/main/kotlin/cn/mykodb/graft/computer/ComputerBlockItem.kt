package cn.mykodb.graft.computer

import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.NbtOps
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.Containers
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block

/**
 * 计算机方块物品。
 *
 * 方块形态被破坏时永远是"完整的计算机"（配件在物品里）；
 * 只有物品形态被销毁（岩浆、火、仙人掌）时，配件才爆出来。
 */
class ComputerBlockItem(block: Block, properties: Properties) : BlockItem(block, properties) {

    override fun onDestroyed(item: ItemEntity) {
        val level = item.level()
        val tag = item.item.get(DataComponents.CUSTOM_DATA)
        if (level is ServerLevel && tag != null) {
            val list = tag.copyTag().getListOrEmpty("modules")
            for (index in 0 until list.size) {
                ItemStack.CODEC
                    .parse(NbtOps.INSTANCE, list.getCompoundOrEmpty(index))
                    .result()
                    .orElse(null)
                    ?.let { module -> Containers.dropItemStack(level, item.x, item.y, item.z, module) }
            }
            // 清掉，避免重复触发
            item.item.remove(DataComponents.CUSTOM_DATA)
        }
        super.onDestroyed(item)
    }
}
