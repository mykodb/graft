package cn.mykodb.graft.registry

import cn.mykodb.graft.Graft
import cn.mykodb.graft.computer.ComputerBlock
import cn.mykodb.graft.computer.ComputerSpec
import cn.mykodb.graft.computer.battery.BatteryBlock
import cn.mykodb.graft.computer.cable.CableBlock
import cn.mykodb.graft.computer.device.LampBlock
import cn.mykodb.graft.computer.rtg.RtgBlock
import net.minecraft.world.level.block.SoundType
import net.minecraft.world.level.block.state.BlockBehaviour
import net.neoforged.neoforge.registries.DeferredBlock
import net.neoforged.neoforge.registries.DeferredRegister

object ModBlocks {
    val BLOCKS: DeferredRegister.Blocks = DeferredRegister.createBlocks(Graft.MOD_ID)

    /**
     * 可编程计算机：吃 FE、跑 Lua、右键开终端。
     *
     * 机型（终端尺寸等）在 [ComputerSpec] 里声明；要做新机型就再注册一个
     * `ComputerBlock(properties, ComputerSpec.WIDE)`，不用改终端和协议。
     */
    val COMPUTER: DeferredBlock<ComputerBlock> = BLOCKS.registerBlock("computer") { properties ->
        ComputerBlock(
            properties
                .strength(3.5f)
                .requiresCorrectToolForDrops()
                .sound(SoundType.METAL),
            ComputerSpec.STANDARD,
        )
    }

    /** 同位素电池：恒定 3 FE/t，拆掉掉核心。 */
    val RTG: DeferredBlock<RtgBlock> = BLOCKS.registerBlock("rtg") { properties ->
        RtgBlock(
            properties
                .strength(4.0f)
                .requiresCorrectToolForDrops()
                .sound(SoundType.METAL)
                .lightLevel { 7 },
        )
    }

    /** 可控灯：脚本用 device("lamp@x,y,z"):on() 开关。 */
    /** 无线 AP：把所在网络暴露到空中。 */
    val WIRELESS_AP: DeferredBlock<cn.mykodb.graft.computer.wireless.WirelessApBlock> =
        BLOCKS.registerBlock("wireless_ap") { properties ->
            cn.mykodb.graft.computer.wireless.WirelessApBlock(
                properties.strength(2.0f).sound(SoundType.METAL),
            )
        }

    /** 维度中继器：成对连接两个维度的网络。 */
    val DIMENSION_RELAY: DeferredBlock<cn.mykodb.graft.computer.relay.DimensionRelayBlock> =
        BLOCKS.registerBlock("dimension_relay") { properties ->
            cn.mykodb.graft.computer.relay.DimensionRelayBlock(
                properties.strength(3.0f).sound(SoundType.METAL),
            )
        }

    val DRIVE_BANK: DeferredBlock<cn.mykodb.graft.computer.drive.DriveBankBlock> = BLOCKS.registerBlock("drive_bank") { properties ->
        cn.mykodb.graft.computer.drive.DriveBankBlock(properties)
    }

    val LAMP: DeferredBlock<LampBlock> = BLOCKS.registerBlock("lamp") { properties ->
        LampBlock(
            properties
                .strength(0.6f)
                .sound(SoundType.GLASS)
                .lightLevel { state -> if (state.getValue(LampBlock.LIT)) 15 else 0 },
        )
    }

    /** 可拆分总线：一个方块里可叠加 power / data 通道。 */
    val CABLE: DeferredBlock<CableBlock> = BLOCKS.registerBlock("cable") { properties ->
        CableBlock(
            properties
                .strength(1.0f)
                .sound(SoundType.STONE),
            // 注意：不能加 noOcclusion()。
            // 方块状态的遮挡形状在构造时一次性算好，canOcclude=false 时永远是空形状，
            // 伪装成完整方块时邻居就不会剔除内面。
        )
    }

    /** 电池组：FE 储能。 */
    val BATTERY: DeferredBlock<BatteryBlock> = BLOCKS.registerBlock("battery") { properties ->
        BatteryBlock(
            properties
                .strength(3.0f)
                .sound(SoundType.METAL),
        )
    }
}
