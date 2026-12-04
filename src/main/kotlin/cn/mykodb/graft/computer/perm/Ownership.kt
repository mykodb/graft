package cn.mykodb.graft.computer.perm

import com.mojang.serialization.Codec
import com.mojang.serialization.codecs.RecordCodecBuilder
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.world.item.ItemStack
import java.util.Optional
import java.util.UUID

/**
 * 方块归属（T0 权限）：谁放的、是否公开。
 *
 * - 默认开放：`owner = 放置者`，`isPublic = true`
 * - 私有：只有 owner 的电脑能写
 * - 随物品走：放置时写进方块实体，拆除时写回物品
 */
data class Ownership(
    val owner: UUID? = null,
    val isPublic: Boolean = true,
) {

    /** 能否被 [actor] 打开配置界面（含拿取槽位内容）：公开，或就是主人。 */
    fun canOpen(actor: UUID?): Boolean = isPublic || (owner != null && owner == actor)

    /** 能否被 [actor] 写：公开，或操作者就是主人。 */
    fun canWrite(actor: UUID?): Boolean = isPublic || (owner != null && owner == actor)

    fun withOwner(uuid: UUID?): Ownership = copy(owner = uuid)

    fun toggled(): Ownership = copy(isPublic = !isPublic)

    companion object {
        val PUBLIC = Ownership(null, true)

        // 懒建：静态初始化不该把 DFU 拖进来（纯权限判断要能在 JUnit 里跑）
        val CODEC: Codec<Ownership> by lazy {
            RecordCodecBuilder.create { instance ->
                instance.group(
                    Codec.STRING.optionalFieldOf("owner").forGetter { o -> Optional.ofNullable(o.owner?.toString()) },
                    Codec.BOOL.optionalFieldOf("public", true).forGetter(Ownership::isPublic),
                ).apply(instance) { owner, isPublic ->
                    Ownership(owner.orElse(null)?.let { runCatching { UUID.fromString(it) }.getOrNull() }, isPublic)
                }
            }
        }

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, Ownership> by lazy {
            StreamCodec.composite(
                ByteBufCodecs.optional(ByteBufCodecs.STRING_UTF8),
                { o: Ownership -> Optional.ofNullable(o.owner?.toString()) },
                ByteBufCodecs.BOOL,
                Ownership::isPublic,
            ) { owner, isPublic ->
                Ownership(owner.orElse(null)?.let { runCatching { UUID.fromString(it) }.getOrNull() }, isPublic)
            }
        }

        fun of(stack: ItemStack): Ownership =
            stack.get(cn.mykodb.graft.registry.ModDataComponents.OWNERSHIP.get()) ?: PUBLIC
    }
}
