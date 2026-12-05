package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.drive.DriveItem
import com.mojang.serialization.MapCodec
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityTicker
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.neoforged.neoforge.network.PacketDistributor

/**
 * 计算机方块。
 *
 * 交互：右键开终端；手持硬盘右键插入（旧盘自动还给玩家）；潜行右键拔盘。
 * ticker 只在服务端跑，客户端永远不执行脚本。
 */
class ComputerBlock(
    properties: Properties,
    /** 机型定义：开发者构造方块时填尺寸。 */
    val spec: ComputerSpec = ComputerSpec.STANDARD,
) : Block(properties), EntityBlock, Configurable {

    /** 螺丝刀：打开装配界面（方块自己提供）。 */
    override fun openConfig(player: net.minecraft.server.level.ServerPlayer, level: Level, pos: BlockPos): Boolean {
        val be = level.getBlockEntity(pos) as? ComputerBlockEntity ?: return false
        // 私有设备只有主人能开（否则可以把模块/硬盘拿走）
        if (!be.ownership.canOpen(player.uuid)) return false
        val provider = object : net.minecraft.world.MenuProvider {
            override fun getDisplayName(): net.minecraft.network.chat.Component =
                net.minecraft.network.chat.Component.translatable("graft.computer.modules")

            override fun createMenu(
                containerId: Int,
                inventory: net.minecraft.world.entity.player.Inventory,
                p: net.minecraft.world.entity.player.Player,
            ): net.minecraft.world.inventory.AbstractContainerMenu =
                cn.mykodb.graft.computer.module.ComputerModulesMenu(
                    containerId, be.modules, inventory, be.ownershipHolder(), player.uuid,
                )
        }
        player.openMenu(provider)
        return true
    }

    // 方块本身没有可序列化的状态，型号由代码注册决定
    override fun codec(): MapCodec<out Block> = MapCodec.unit(this)

    /** 移除时兜底：getDrops 没走到（比如模组直接设空气）→ 掉完整的方块物品。 */
    override fun affectNeighborsAfterRemoval(
        state: BlockState,
        level: net.minecraft.server.level.ServerLevel,
        pos: BlockPos,
        movedByPiston: Boolean,
    ) {
        (level.getBlockEntity(pos) as? ComputerBlockEntity)?.let { be ->
            if (be.modules.items.any { !it.isEmpty }) {
                popResource(level, pos, stackWithModules(be))
            }
        }
        super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston)
    }

    /** 把模块编码成方块物品（CUSTOM_DATA 里存 ItemStack 列表 + 槽位号）。 */
    fun stackWithModules(be: ComputerBlockEntity): ItemStack {
        val stack = ItemStack(asItem())
        val tag = net.minecraft.nbt.CompoundTag()
        val list = net.minecraft.nbt.ListTag()
        val slots = net.minecraft.nbt.ListTag()
        for (index in 0 until ComputerBlockEntity.MODULE_SLOTS) {
            val module = be.modules.getItem(index)
            if (module.isEmpty) continue
            net.minecraft.world.item.ItemStack.CODEC
                .encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, module)
                .result()
                .orElse(null)
                ?.let {
                    list.addAndUnwrap(it)
                    slots.add(net.minecraft.nbt.IntTag.valueOf(index))
                }
        }
        tag.put("modules", list)
        tag.put("module_slots", slots)
        stack.set(
            net.minecraft.core.component.DataComponents.CUSTOM_DATA,
            net.minecraft.world.item.component.CustomData.of(tag),
        )
        return stack
    }

    /** 拆方块：配件随方块物品走（像潜影盒），不散落。 */
    override fun getDrops(
        state: BlockState,
        params: net.minecraft.world.level.storage.loot.LootParams.Builder,
    ): List<ItemStack> {
        val be = params.getOptionalParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.BLOCK_ENTITY)
            as? ComputerBlockEntity
        if (be != null) {
            val stack = stackWithModules(be)
            be.modules.clearContent()   // 已进物品，防止移除时再掉一份
            return listOf(stack)
        }
        return listOf(ItemStack(asItem()))
    }

    /** 放置时把方块物品里的配件装回去。 */
    override fun setPlacedBy(
        level: Level,
        pos: BlockPos,
        state: BlockState,
        placer: net.minecraft.world.entity.LivingEntity?,
        stack: ItemStack,
    ) {
        super.setPlacedBy(level, pos, state, placer, stack)
        if (level.isClientSide) return
        val be = level.getBlockEntity(pos) as? ComputerBlockEntity ?: return
        // 归属：物品里有就沿用（拆了再放不丢），否则记放置者
        val fromItem = stack.get(cn.mykodb.graft.registry.ModDataComponents.OWNERSHIP.get())
        be.ownership = fromItem ?: cn.mykodb.graft.computer.perm.Ownership(
            (placer as? net.minecraft.world.entity.player.Player)?.uuid,
            true,
        )
        val tag = stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA)?.copyTag() ?: return
        val list = tag.getListOrEmpty("modules")
        if (list.isEmpty) return
        // 新格式带 slot 号：按真实槽位放回；旧物品没有则按顺序（兼容拆了再放的旧物品）。
        val slotList = tag.getListOrEmpty("module_slots")
        for (index in 0 until minOf(list.size, ComputerBlockEntity.MODULE_SLOTS)) {
            net.minecraft.world.item.ItemStack.CODEC
                .parse(net.minecraft.nbt.NbtOps.INSTANCE, list.getCompoundOrEmpty(index))
                .result()
                .orElse(null)
                ?.let { item ->
                    val slot = slotList.getIntOr(index, index).takeIf { it in 0 until ComputerBlockEntity.MODULE_SLOTS }
                        ?: index
                    be.modules.setItem(slot, item)
                }
        }
        be.setChanged()
    }

    override fun newBlockEntity(pos: BlockPos, state: BlockState): BlockEntity =
        ComputerBlockEntity(pos, state)

    override fun <T : BlockEntity> getTicker(
        level: Level,
        blockState: BlockState,
        type: BlockEntityType<T>,
    ): BlockEntityTicker<T>? {
        if (level.isClientSide) return null
        return BlockEntityTicker { lvl, _, _, be ->
            if (!lvl.isClientSide && be is ComputerBlockEntity) be.serverTick()
        }
    }

    /** 右键：开终端。 */
    public override fun useWithoutItem(
        state: BlockState,
        level: Level,
        pos: BlockPos,
        player: Player,
        hitResult: BlockHitResult,
    ): InteractionResult {
        if (level.isClientSide) return InteractionResult.SUCCESS
        val be = level.getBlockEntity(pos) as? ComputerBlockEntity ?: return InteractionResult.PASS

        if (player is ServerPlayer) {
            // 先同步一次模块状态：装好终端后第一次打开就是完整面板，不会先闪成细条
            be.refreshModulesNow()
            PacketDistributor.sendToPlayer(player, be.terminalPayload(open = true))
        }
        return InteractionResult.CONSUME
    }
}