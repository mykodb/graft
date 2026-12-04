package cn.mykodb.graft.registry

import cn.mykodb.graft.Graft
import com.mojang.serialization.Codec
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.core.component.DataComponentType
import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.neoforged.neoforge.registries.DeferredHolder
import net.neoforged.neoforge.registries.DeferredRegister

object ModDataComponents {
    val COMPONENTS: DeferredRegister.DataComponents =
        DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, Graft.MOD_ID)

    /** 卡片使用的变体 id（`graft:scratch_card_variant` 注册表条目）。 */
    val CARD_VARIANT: DeferredHolder<DataComponentType<*>, DataComponentType<Identifier>> =
        COMPONENTS.registerComponentType("card_variant") { builder ->
            builder
                .persistent(Identifier.CODEC)
                .networkSynchronized(Identifier.STREAM_CODEC)
        }

    /** 方块归属：owner 的玩家 UUID + 是否公开（T0 权限）。 */
    val OWNERSHIP: DeferredHolder<DataComponentType<*>, DataComponentType<cn.mykodb.graft.computer.perm.Ownership>> =
        COMPONENTS.registerComponentType("ownership") { builder ->
            builder
                .persistent(cn.mykodb.graft.computer.perm.Ownership.CODEC)
                .networkSynchronized(cn.mykodb.graft.computer.perm.Ownership.STREAM_CODEC)
        }

    /** 链路卡记住的中继器位置（`维度|x,y,z`）。 */
    val LINK_TARGET: DeferredHolder<DataComponentType<*>, DataComponentType<String>> =
        COMPONENTS.registerComponentType("link_target") { builder ->
            builder
                .persistent(Codec.STRING)
                .networkSynchronized(ByteBufCodecs.STRING_UTF8)
        }

    /** 硬盘的实例身份：数据按它存在 `<存档>/graft/drives/<uuid>/`。 */
    val DRIVE_UUID: DeferredHolder<DataComponentType<*>, DataComponentType<String>> =
        COMPONENTS.registerComponentType("drive_uuid") { builder ->
            builder
                .persistent(Codec.STRING)
                .networkSynchronized(ByteBufCodecs.STRING_UTF8)
        }

    /** 固件内容（`FirmwareContent.encode()` 的行格式）；换固件 = 换这个组件。 */
    val FIRMWARE: DeferredHolder<DataComponentType<*>, DataComponentType<String>> =
        COMPONENTS.registerComponentType("firmware") { builder ->
            builder
                .persistent(Codec.STRING)
                .networkSynchronized(ByteBufCodecs.STRING_UTF8)
        }

    /** 硬盘档位（`K16` / `K64` …），对应 [cn.mykodb.graft.computer.drive.DriveTier]。 */
    val DRIVE_TIER: DeferredHolder<DataComponentType<*>, DataComponentType<String>> =
        COMPONENTS.registerComponentType("drive_tier") { builder ->
            builder
                .persistent(Codec.STRING)
                .networkSynchronized(ByteBufCodecs.STRING_UTF8)
        }

    /** RTG 物品的"已运行 tick 数"，用来让拆装不重置年龄。 */
    val RTG_AGE_TICKS: DeferredHolder<DataComponentType<*>, DataComponentType<Long>> =
        COMPONENTS.registerComponentType("rtg_age_ticks") { builder ->
            builder
                .persistent(Codec.LONG)
                .networkSynchronized(ByteBufCodecs.VAR_LONG)
        }

    /** 铺线工具：选中的通道位掩码。 */
    val PLACER_LANES: DeferredHolder<DataComponentType<*>, DataComponentType<Int>> =
        COMPONENTS.registerComponentType("placer_lanes") { builder ->
            builder.persistent(Codec.INT).networkSynchronized(ByteBufCodecs.VAR_INT)
        }

    /** 铺线工具：路径模式（0=L 形，1=直线）。 */
    val PLACER_PATH: DeferredHolder<DataComponentType<*>, DataComponentType<Int>> =
        COMPONENTS.registerComponentType("placer_path") { builder ->
            builder.persistent(Codec.INT).networkSynchronized(ByteBufCodecs.VAR_INT)
        }

    /** 玩家给盘起的标签。 */
    val DRIVE_LABEL: DeferredHolder<DataComponentType<*>, DataComponentType<String>> =
        COMPONENTS.registerComponentType("drive_label") { builder ->
            builder
                .persistent(Codec.STRING)
                .networkSynchronized(ByteBufCodecs.STRING_UTF8)
        }
}
