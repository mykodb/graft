package cn.mykodb.graft.computer.device

import cn.mykodb.graft.registry.ModBlockEntities
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState

/** 可控灯：脚本能开关，方块状态跟着变（发光等级由状态决定）。 */
class LampBlockEntity(pos: BlockPos, state: BlockState) :
    BlockEntity(ModBlockEntities.LAMP.get(), pos, state), Device, cn.mykodb.graft.computer.perm.Owned, cn.mykodb.graft.computer.perm.OwnershipHolder {

    override val deviceId: String get() = DeviceIds.of("lamp", deviceUuid)
    /** 设备身份：随机 UUID，放置时生成并持久化（坐标会动，不能当种子）。 */
    private var deviceUuid: java.util.UUID = java.util.UUID.randomUUID()

    override val deviceType: String get() = "lamp"

    override var ownership: cn.mykodb.graft.computer.perm.Ownership =
        cn.mykodb.graft.computer.perm.Ownership.PUBLIC

    override fun ownership(): cn.mykodb.graft.computer.perm.Ownership = ownership

    override fun applyOwnership(next: cn.mykodb.graft.computer.perm.Ownership) {
        ownership = next
        setChanged()
    }

    var isOn: Boolean = blockState.getValue(LampBlock.LIT)
        private set

    override fun snapshot(): Map<String, Any> = mapOf("on" to isOn)

    override fun apply(key: String, value: Any): Boolean {
        if (key != "on" || value !is Boolean) return false
        val level = level ?: return false
        isOn = value
        level.setBlock(blockPos, blockState.setValue(LampBlock.LIT, value), 3)
        setChanged()
        return true
    }

    override fun saveAdditional(output: net.minecraft.world.level.storage.ValueOutput) {
        super.saveAdditional(output)
        output.putString("device_uuid", deviceUuid.toString())
        cn.mykodb.graft.computer.perm.OwnershipNbt.write(output, ownership)
    }

    override fun loadAdditional(input: net.minecraft.world.level.storage.ValueInput) {
        super.loadAdditional(input)
        deviceUuid = input.getStringOr("device_uuid", "").takeIf { it.isNotBlank() }
            ?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
            ?: java.util.UUID.randomUUID()
        ownership = cn.mykodb.graft.computer.perm.OwnershipNbt.read(input)
    }

    override fun setLevel(level: net.minecraft.world.level.Level) {
        super.setLevel(level)
        if (!level.isClientSide) DeviceRegistry.register(level.dimension(), blockPos, this)
    }

    override fun setRemoved() {
        level?.let { DeviceRegistry.unregister(it.dimension(), blockPos) }
        super.setRemoved()
    }
}
