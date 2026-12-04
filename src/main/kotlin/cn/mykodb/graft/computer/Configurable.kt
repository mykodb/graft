package cn.mykodb.graft.computer

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block

/**
 * 可以被螺丝刀配置的方块。
 *
 * 方块自己决定"有没有配置界面、长什么样"；螺丝刀只负责请求：
 *  - 返回 true  → 已经打开了界面
 *  - 返回 false → 这个方块没有配置界面，螺丝刀什么都不做
 */
interface Configurable {

    /**
     * 用螺丝刀打开配置界面。
     *
     * @return 是否真的打开了界面（false = 不支持/条件不满足，调用方不产生交互）
     */
    fun openConfig(player: ServerPlayer, level: Level, pos: BlockPos): Boolean
}

/** 便捷判断：方块是否支持螺丝刀配置。 */
fun Block.isConfigurable(): Boolean = this is Configurable
