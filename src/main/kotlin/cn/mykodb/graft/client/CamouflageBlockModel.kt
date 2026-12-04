package cn.mykodb.graft.client

import cn.mykodb.graft.computer.cable.CableModelData
import com.mojang.serialization.MapCodec
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.block.BlockAndTintGetter
import net.minecraft.client.renderer.block.dispatch.BlockStateModel
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.client.resources.model.ModelBaker
import net.minecraft.client.resources.model.sprite.Material
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.RandomSource
import net.minecraft.world.level.block.state.BlockState
import net.neoforged.neoforge.client.model.block.CustomUnbakedBlockStateModel

/**
 * 线缆的伪装模型：从方块实体的 ModelData 取伪装状态，
 * 直接把目标方块已烘焙的模型"借"过来，进入区块网格，参与面剔除/遮挡。
 *
 * 没有伪装时不输出任何几何，线缆由 BER 画。
 */
class CamouflageBlockModel : BlockStateModel {

    @Deprecated("Neo: use collectParts(BlockAndTintGetter, BlockPos, BlockState, RandomSource, List)")
    override fun collectParts(random: RandomSource, output: MutableList<BlockStateModelPart>) = Unit

    @Deprecated("Neo: use particleMaterial(BlockAndTintGetter, BlockPos, BlockState)")
    override fun particleMaterial(): Material.Baked = FALLBACK_PARTICLE

    override fun particleMaterial(
        level: BlockAndTintGetter,
        pos: BlockPos,
        state: BlockState,
    ): Material.Baked {
        val camouflage = level.getModelData(pos).get(CableModelData.CAMOUFLAGE)
            ?: return FALLBACK_PARTICLE
        return Minecraft.getInstance().modelManager.blockStateModelSet
            .get(camouflage)
            .particleMaterial(level, pos, camouflage)
    }

    @Deprecated("Neo: use materialFlags(BlockAndTintGetter, BlockPos, BlockState)")
    override fun materialFlags(): Int = 0

    override fun collectParts(
        level: BlockAndTintGetter,
        pos: BlockPos,
        state: BlockState,
        random: RandomSource,
        output: MutableList<BlockStateModelPart>,
    ) {
        val camouflage = level.getModelData(pos).get(CableModelData.CAMOUFLAGE) ?: return
        val modelSet = Minecraft.getInstance().modelManager.blockStateModelSet
        val parts = ArrayList<BlockStateModelPart>()
        modelSet.get(camouflage).collectParts(level, pos, camouflage, random, parts)
        // 自己按"伪装方块的形状"做一次面剔除：
        // 区块网格用的是线缆的形状（不是完整方块），不会剔除被遮住的面。
        parts.forEach { part -> output.add(CulledPart(part, level, pos, camouflage)) }
    }

    override fun materialFlags(level: BlockAndTintGetter, pos: BlockPos, state: BlockState): Int {
        val camouflage = level.getModelData(pos).get(CableModelData.CAMOUFLAGE) ?: return 0
        return Minecraft.getInstance().modelManager.blockStateModelSet
            .get(camouflage)
            .materialFlags(level, pos, camouflage)
    }

    override fun hasMaterialFlag(
        level: BlockAndTintGetter,
        pos: BlockPos,
        state: BlockState,
        flag: Int,
    ): Boolean {
        val camouflage = level.getModelData(pos).get(CableModelData.CAMOUFLAGE) ?: return false
        return Minecraft.getInstance().modelManager.blockStateModelSet
            .get(camouflage)
            .hasMaterialFlag(level, pos, camouflage, flag)
    }

    private companion object {
        /** 烘焙阶段图集还没初始化，用一个 1×1 的占位精灵；真正的粒子材质走带上下文的版本。 */
        val FALLBACK_PARTICLE: Material.Baked = run {
            val image = com.mojang.blaze3d.platform.NativeImage(1, 1, false)
            val contents = net.minecraft.client.renderer.texture.SpriteContents(
                net.minecraft.resources.Identifier.fromNamespaceAndPath("graft", "camo_dummy"),
                net.minecraft.client.resources.metadata.animation.FrameSize(1, 1),
                image,
            )
            Material.Baked(DummySprite(contents), false)
        }
    }
}

/** 按伪装方块自身形状剔除被邻居遮挡的面。 */
private class CulledPart(
    private val inner: BlockStateModelPart,
    level: BlockAndTintGetter,
    pos: BlockPos,
    state: BlockState,
) : BlockStateModelPart {

    private val hidden: Map<Direction, Boolean> = Direction.entries.associateWith { side ->
        val neighborPos = pos.relative(side)
        val neighborCamo = level.getModelData(neighborPos).get(CableModelData.CAMOUFLAGE)
        if (neighborCamo != null) {
            // 相邻伪装：实心 → 剔除；同种伪装（玻璃/树叶这类）→ 像原版一样互相剔除
            (neighborCamo.isSolidRender() && neighborCamo.canOcclude()) || neighborCamo == state
        } else {
            val neighbor = level.getBlockState(neighborPos)
            neighbor.isSolidRender() && neighbor.canOcclude()
        }
    }

    override fun getQuads(direction: Direction?): List<net.minecraft.client.resources.model.geometry.BakedQuad> {
        if (direction != null) {
            return if (hidden[direction] == true) emptyList() else inner.getQuads(direction)
        }
        // 无剔除方向的四边形：按面朝各自判断
        val all = inner.getQuads(null)
        if (all.isEmpty()) return all
        return all.filterNot { quad -> hidden[quad.direction()] == true }
    }

    override fun useAmbientOcclusion(): Boolean = inner.useAmbientOcclusion()

    override fun particleMaterial(): Material.Baked = inner.particleMaterial()

    override fun materialFlags(): Int = inner.materialFlags()
}

private class DummySprite(contents: net.minecraft.client.renderer.texture.SpriteContents) :
    net.minecraft.client.renderer.texture.TextureAtlasSprite(
        net.minecraft.resources.Identifier.withDefaultNamespace("blocks"),
        contents,
        1, 1, 0, 0, 0,
    )

/** 自定义模型类型 `graft:camouflage`，不带参数。 */
class CamouflageUnbaked : CustomUnbakedBlockStateModel {

    override fun codec(): MapCodec<out CustomUnbakedBlockStateModel> = CODEC

    override fun bake(baker: ModelBaker): BlockStateModel = CamouflageBlockModel()

    override fun resolveDependencies(resolver: net.minecraft.client.resources.model.ResolvableModel.Resolver) = Unit

    companion object {
        @JvmField
        val CODEC: MapCodec<CamouflageUnbaked> = MapCodec.unit(CamouflageUnbaked())
    }
}
