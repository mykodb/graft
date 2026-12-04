package cn.mykodb.graft.computer.drive

import cn.mykodb.graft.computer.device.Device
import cn.mykodb.graft.computer.device.DeviceIds
import cn.mykodb.graft.computer.device.DeviceRegistry
import cn.mykodb.graft.registry.ModBlockEntities
import net.minecraft.core.BlockPos
import net.minecraft.world.SimpleContainer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput

/**
 * 硬盘库方块实体：8 个硬盘槽，作为网络设备暴露。
 *
 * 电脑通过 device 拿到它，再用 `fs.mount("drivebank@hash#0", "/mnt/bank")` 挂一块盘。
 */
class DriveBankBlockEntity(pos: BlockPos, state: BlockState) :
    BlockEntity(ModBlockEntities.DRIVE_BANK.get(), pos, state), Device, cn.mykodb.graft.computer.perm.Owned, cn.mykodb.graft.computer.perm.OwnershipHolder {

    val drives = SimpleContainer(SLOTS)

    override val deviceId: String
        get() = DeviceIds.of("drivebank", deviceUuid)

    /** 设备身份：随机 UUID，放置时生成并持久化（坐标会动，不能当种子）。 */
    private var deviceUuid: java.util.UUID = java.util.UUID.randomUUID()

    override val deviceType: String get() = "drivebank"

    override var ownership: cn.mykodb.graft.computer.perm.Ownership =
        cn.mykodb.graft.computer.perm.Ownership.PUBLIC

    override fun ownership(): cn.mykodb.graft.computer.perm.Ownership = ownership

    override fun applyOwnership(next: cn.mykodb.graft.computer.perm.Ownership) {
        ownership = next
        setChanged()
    }

    override fun snapshot(): Map<String, Any> {
        val list = ArrayList<Map<String, Any>>(SLOTS)
        for (slot in 0 until SLOTS) {
            val stack = drives.getItem(slot)
            val item = stack.item as? DriveItem
            val id = item?.driveId(stack)
            val usage = id?.let { DriveRepository.usage(it, item.tier(stack) ?: DriveTier.K16) }
            list.add(
                mapOf(
                    "slot" to slot,
                    "formatted" to (id != null),
                    "used" to (usage?.usedBytes ?: 0),
                    "capacity" to (usage?.capacityBytes ?: 0),
                    "files" to (usage?.files ?: 0),
                ),
            )
        }
        return mapOf("drives" to list)
    }

    override fun apply(key: String, value: Any): Boolean = false

    /** 给网络盘用的文件系统提供者（未格式化的盘返回 null）。 */
    fun providerFor(slot: Int): FsProvider? {
        if (slot !in 0 until SLOTS) return null
        val stack = drives.getItem(slot)
        val item = stack.item as? DriveItem ?: return null
        val id = item.driveId(stack) ?: return null
        return LocalDriveProvider(id, item.tier(stack) ?: DriveTier.K16)
    }

    override fun setLevel(level: net.minecraft.world.level.Level) {
        super.setLevel(level)
        if (!level.isClientSide) {
            DeviceRegistry.register(level.dimension(), blockPos, this)
        }
    }

    override fun setRemoved() {
        level?.let { lvl ->
            DeviceRegistry.unregister(lvl.dimension(), blockPos)
        }
        super.setRemoved()
    }

    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        output.putString("device_uuid", deviceUuid.toString())
        cn.mykodb.graft.computer.perm.OwnershipNbt.write(output, ownership)
        val list = output.list("drives", ItemStack.CODEC)
        for (item in drives.items) if (!item.isEmpty) list.add(item)
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        deviceUuid = input.getStringOr("device_uuid", "").takeIf { it.isNotBlank() }
            ?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
            ?: java.util.UUID.randomUUID()
        ownership = cn.mykodb.graft.computer.perm.OwnershipNbt.read(input)
        var index = 0
        for (item in input.listOrEmpty("drives", ItemStack.CODEC)) {
            if (index >= SLOTS) break
            drives.setItem(index++, item.copy())
        }
    }

    companion object {
        const val SLOTS = 8
    }
}
