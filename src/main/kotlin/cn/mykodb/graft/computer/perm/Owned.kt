package cn.mykodb.graft.computer.perm

import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput
import java.util.UUID

/** 有归属的方块实体：记录 owner 与是否公开。 */
interface Owned {
    var ownership: Ownership
}

/** 归属的 NBT 读写（各方块实体共用）。 */
object OwnershipNbt {

    fun write(output: ValueOutput, ownership: Ownership) {
        ownership.owner?.let { output.putString("owner", it.toString()) }
        output.putBoolean("public", ownership.isPublic)
    }

    fun read(input: ValueInput): Ownership {
        val raw = input.getStringOr("owner", "")
        val owner = if (raw.isBlank()) null else runCatching { UUID.fromString(raw) }.getOrNull()
        return Ownership(owner, input.getBooleanOr("public", true))
    }
}
