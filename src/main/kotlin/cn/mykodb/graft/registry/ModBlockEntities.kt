package cn.mykodb.graft.registry

import cn.mykodb.graft.Graft
import cn.mykodb.graft.computer.ComputerBlockEntity
import cn.mykodb.graft.computer.battery.BatteryBlockEntity
import cn.mykodb.graft.computer.cable.CableBlockEntity
import cn.mykodb.graft.computer.device.LampBlockEntity
import cn.mykodb.graft.computer.rtg.RtgBlockEntity
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import net.neoforged.neoforge.registries.DeferredHolder
import net.neoforged.neoforge.registries.DeferredRegister
import java.util.function.Supplier

object ModBlockEntities {
    val TYPES: DeferredRegister<BlockEntityType<*>> =
        DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, Graft.MOD_ID)

    val COMPUTER: DeferredHolder<BlockEntityType<*>, BlockEntityType<ComputerBlockEntity>> =
        TYPES.register(
            "computer",
            Supplier {
                BlockEntityType(
                    object : BlockEntityType.BlockEntitySupplier<ComputerBlockEntity> {
                        override fun create(pos: BlockPos, state: BlockState): ComputerBlockEntity =
                            ComputerBlockEntity(pos, state)
                    },
                    ModBlocks.COMPUTER.get(),
                )
            },
        )

    val RTG: DeferredHolder<BlockEntityType<*>, BlockEntityType<RtgBlockEntity>> =
        TYPES.register(
            "rtg",
            Supplier {
                BlockEntityType(
                    object : BlockEntityType.BlockEntitySupplier<RtgBlockEntity> {
                        override fun create(pos: BlockPos, state: BlockState): RtgBlockEntity =
                            RtgBlockEntity(pos, state)
                    },
                    ModBlocks.RTG.get(),
                )
            },
        )

    val WIRELESS_AP: DeferredHolder<BlockEntityType<*>, BlockEntityType<cn.mykodb.graft.computer.wireless.WirelessApBlockEntity>> =
        TYPES.register(
            "wireless_ap",
            Supplier {
                BlockEntityType(
                    object : BlockEntityType.BlockEntitySupplier<cn.mykodb.graft.computer.wireless.WirelessApBlockEntity> {
                        override fun create(pos: BlockPos, state: BlockState) =
                            cn.mykodb.graft.computer.wireless.WirelessApBlockEntity(pos, state)
                    },
                    ModBlocks.WIRELESS_AP.get(),
                )
            },
        )

    val DIMENSION_RELAY: DeferredHolder<BlockEntityType<*>, BlockEntityType<cn.mykodb.graft.computer.relay.DimensionRelayBlockEntity>> =
        TYPES.register(
            "dimension_relay",
            Supplier {
                BlockEntityType(
                    object : BlockEntityType.BlockEntitySupplier<cn.mykodb.graft.computer.relay.DimensionRelayBlockEntity> {
                        override fun create(pos: BlockPos, state: BlockState) =
                            cn.mykodb.graft.computer.relay.DimensionRelayBlockEntity(pos, state)
                    },
                    ModBlocks.DIMENSION_RELAY.get(),
                )
            },
        )

    val DRIVE_BANK: DeferredHolder<BlockEntityType<*>, BlockEntityType<cn.mykodb.graft.computer.drive.DriveBankBlockEntity>> =
        TYPES.register(
            "drive_bank",
            Supplier {
                BlockEntityType(
                    object : BlockEntityType.BlockEntitySupplier<cn.mykodb.graft.computer.drive.DriveBankBlockEntity> {
                        override fun create(pos: BlockPos, state: BlockState) =
                            cn.mykodb.graft.computer.drive.DriveBankBlockEntity(pos, state)
                    },
                    ModBlocks.DRIVE_BANK.get(),
                )
            },
        )

    val LAMP: DeferredHolder<BlockEntityType<*>, BlockEntityType<LampBlockEntity>> =
        TYPES.register(
            "lamp",
            Supplier {
                BlockEntityType(
                    object : BlockEntityType.BlockEntitySupplier<LampBlockEntity> {
                        override fun create(pos: BlockPos, state: BlockState): LampBlockEntity =
                            LampBlockEntity(pos, state)
                    },
                    ModBlocks.LAMP.get(),
                )
            },
        )

    val CABLE: DeferredHolder<BlockEntityType<*>, BlockEntityType<CableBlockEntity>> =
        TYPES.register(
            "cable",
            Supplier {
                BlockEntityType(
                    object : BlockEntityType.BlockEntitySupplier<CableBlockEntity> {
                        override fun create(pos: BlockPos, state: BlockState): CableBlockEntity =
                            CableBlockEntity(pos, state)
                    },
                    ModBlocks.CABLE.get(),
                )
            },
        )

    val BATTERY: DeferredHolder<BlockEntityType<*>, BlockEntityType<BatteryBlockEntity>> =
        TYPES.register(
            "battery",
            Supplier {
                BlockEntityType(
                    object : BlockEntityType.BlockEntitySupplier<BatteryBlockEntity> {
                        override fun create(pos: BlockPos, state: BlockState): BatteryBlockEntity =
                            BatteryBlockEntity(pos, state)
                    },
                    ModBlocks.BATTERY.get(),
                )
            },
        )
}
