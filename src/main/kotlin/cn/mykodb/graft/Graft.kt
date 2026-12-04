package cn.mykodb.graft

import cn.mykodb.graft.computer.ComputerCommands
import cn.mykodb.graft.computer.ComputerService
import cn.mykodb.graft.computer.drive.DriveRepository
import cn.mykodb.graft.config.Config
import cn.mykodb.graft.network.ModPayloads
import cn.mykodb.graft.registry.*
import cn.mykodb.graft.scratch.ScratchCardRegistries
import net.neoforged.bus.api.IEventBus
import net.neoforged.fml.ModContainer
import net.neoforged.fml.common.Mod
import net.neoforged.fml.config.ModConfig
import net.neoforged.neoforge.capabilities.Capabilities
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.RegisterCommandsEvent
import net.neoforged.neoforge.event.server.ServerStartedEvent
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent
import net.minecraft.world.item.BlockItem
import net.neoforged.neoforge.event.tick.ServerTickEvent
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent

@Mod(Graft.MOD_ID)
class Graft {
    constructor(modEventBus: IEventBus, modContainer: ModContainer) {
        ModBlocks.BLOCKS.register(modEventBus)
        ModDataComponents.COMPONENTS.register(modEventBus)
        ModItems.ITEMS.register(modEventBus)
        ModMenus.MENUS.register(modEventBus)
        CreativeTabs.CREATIVE_MODE_TABS.register(modEventBus)
        ModBlockEntities.TYPES.register(modEventBus)
        ScratchCardRegistries.register(modEventBus)
        // 无头游戏内测试（gametest 运行时才真的用上）
        cn.mykodb.graft.gametest.GraftGameTests.attach(modEventBus)
        modEventBus.addListener<RegisterPayloadHandlersEvent> { ModPayloads.register(it) }
        // FE 能源：计算机通过能力接口收电（26.1 用 EnergyHandler，不是旧的 IEnergyStorage）。
        modEventBus.addListener<RegisterCapabilitiesEvent> { event ->
            event.registerBlockEntity(Capabilities.Energy.BLOCK, ModBlockEntities.COMPUTER.get()) { be, side ->
                if (side == null) be.energy else be.handlerFor(side)
            }
            // RTG 只有正面（facing）暴露 FE 能力，其他面禁用。
            event.registerBlockEntity(Capabilities.Energy.BLOCK, ModBlockEntities.RTG.get()) { be, side ->
                val state = be.level?.getBlockState(be.blockPos) ?: be.blockState
                val facing = if (state.block is cn.mykodb.graft.computer.rtg.RtgBlock) {
                    state.getValue(cn.mykodb.graft.computer.rtg.RtgBlock.FACING)
                } else {
                    null
                }
                if (side != null && side == facing) be.energy else null
            }
            event.registerBlockEntity(Capabilities.Energy.BLOCK, ModBlockEntities.BATTERY.get()) { be, side ->
                if (side == null) be.energy else be.handlerFor(side)
            }
            // 线缆：FE 请求转发到同一网络的机器端点，线缆本身不存电。
            event.registerBlockEntity(Capabilities.Energy.BLOCK, ModBlockEntities.CABLE.get()) { be, _ ->
                cn.mykodb.graft.computer.cable.CableEnergyHandler(be)
            }
        }
        NeoForge.EVENT_BUS.addListener<RegisterCommandsEvent> { ComputerCommands.register(it) }
        // 每 tick 驱动一次 Lua 调度器，并在主线程执行脚本排队的操作。
        if (net.neoforged.fml.loading.FMLEnvironment.getDist() == net.neoforged.api.distmarker.Dist.CLIENT) {
            NeoForge.EVENT_BUS.addListener<net.neoforged.neoforge.client.event.ClientTickEvent.Post> {
                runCatching { cn.mykodb.graft.client.ToneSynth.tick() }
            }
        }
        // 区块加载/卸载：线缆端点可能变化，让相关网络的派生缓存失效
        NeoForge.EVENT_BUS.addListener<net.neoforged.neoforge.event.level.ChunkEvent.Load> { event ->
            val level = event.level
            if (level is net.minecraft.server.level.ServerLevel) {
                cn.mykodb.graft.computer.cable.CableNetworks.invalidateChunk(level.dimension(), event.chunk.pos)
            }
        }
        NeoForge.EVENT_BUS.addListener<net.neoforged.neoforge.event.level.ChunkEvent.Unload> { event ->
            val level = event.level
            if (level is net.minecraft.server.level.ServerLevel) {
                cn.mykodb.graft.computer.cable.CableNetworks.invalidateChunk(level.dimension(), event.chunk.pos)
            }
        }

        NeoForge.EVENT_BUS.addListener<ServerTickEvent.Post> { event ->
            ComputerService.tick()
            cn.mykodb.graft.computer.cable.CableNetworks.tick(event.server)
        }

        // 左键点带伪装的线缆：只移除伪装，不破坏方块（方块一直在，网络不会断）
        NeoForge.EVENT_BUS.addListener<net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.LeftClickBlock> { event ->
            if (event.action != net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.LeftClickBlock.Action.START) {
                return@addListener
            }
            val level = event.level
            val be = level.getBlockEntity(event.pos) as? cn.mykodb.graft.computer.cable.CableBlockEntity
                ?: return@addListener
            val camo = be.camouflageState() ?: return@addListener
            // 取消挖掘
            event.isCanceled = true
            if (level.isClientSide) return@addListener
            be.setCamouflage(null)
            val player = event.entity
            if (player != null && !player.hasInfiniteMaterials()) {
                val item = camo.block.asItem()
                if (item != net.minecraft.world.item.Items.AIR) {
                    player.inventory.placeItemBackInInventory(net.minecraft.world.item.ItemStack(item))
                }
            }
        }

        // 线缆伪装：不潜行 + 手持方块右键安装（潜行保留普通方块放置）。
        NeoForge.EVENT_BUS.addListener<PlayerInteractEvent.RightClickBlock> { event ->
            val level = event.level
            val be = level.getBlockEntity(event.pos)
                as? cn.mykodb.graft.computer.cable.CableBlockEntity ?: return@addListener
            val player = event.entity
            if (player.isShiftKeyDown) return@addListener
            val stack = event.itemStack
            if (stack.`is`(ModItems.WRENCH.get())) return@addListener
            val blockItem = stack.item as? BlockItem ?: return@addListener
            event.isCanceled = true
            if (level.isClientSide) return@addListener
            be.setCamouflage(blockItem.block.defaultBlockState())
            if (!player.hasInfiniteMaterials()) stack.shrink(1)
        }

        // 世界存档就绪后再初始化硬盘仓库：<存档>/graft/drives/
        NeoForge.EVENT_BUS.addListener<ServerStartedEvent> {
            DriveRepository.init(it.server)
            cn.mykodb.graft.computer.firmware.FirmwareRepository.initActive(it.server)
        }
        modContainer.registerConfig(ModConfig.Type.COMMON, Config.SPEC)
    }

    companion object {
        const val MOD_ID = "graft"
    }
}
