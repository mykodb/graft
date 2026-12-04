package cn.mykodb.graft.computer.battery

import cn.mykodb.graft.registry.ModBlockEntities
import cn.mykodb.graft.computer.device.FaceEnergyHandler
import cn.mykodb.graft.computer.device.FaceMode
import cn.mykodb.graft.computer.device.FaceModes
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput
import net.neoforged.neoforge.transfer.energy.SimpleEnergyHandler

/** 电池组：FE 储能块，可被线缆充放电。 */
class BatteryBlockEntity(pos: BlockPos, state: BlockState) :
    BlockEntity(ModBlockEntities.BATTERY.get(), pos, state) {

    val energy = SimpleEnergyHandler(CAPACITY, MAX_IO, MAX_IO)

    /** 六面方向配置：默认全部双向。 */
    private var faceModes: Int = FaceModes.ALL_BOTH

    fun mode(direction: Direction): FaceMode = FaceModes.get(faceModes, direction)

    fun cycle(direction: Direction): FaceMode {
        val next = mode(direction).next()
        faceModes = FaceModes.set(faceModes, direction, next)
        setChanged()
        // 某个面关掉/打开会改变"是不是端点"，让线缆缓存失效
        (level as? net.minecraft.server.level.ServerLevel)?.let { lvl ->
            cn.mykodb.graft.computer.cable.CableNetworks.invalidateAround(lvl, blockPos)
        }
        return next
    }

    fun handlerFor(direction: Direction): FaceEnergyHandler? {
        if (mode(direction) == FaceMode.DISABLED) return null
        return FaceEnergyHandler(energy) { mode(direction) }
    }

    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        energy.serialize(output)
        output.putInt("face_modes", faceModes)
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        energy.deserialize(input)
        faceModes = input.getIntOr("face_modes", FaceModes.ALL_BOTH)
    }

    companion object {
        const val CAPACITY = 1_000_000
        const val MAX_IO = 1_000
    }

    override fun setLevel(level: net.minecraft.world.level.Level) {
        super.setLevel(level)
        if (level is net.minecraft.server.level.ServerLevel) {
            cn.mykodb.graft.computer.cable.CableNetworks.invalidateAround(level, blockPos)
        }
    }

    override fun setRemoved() {
        (level as? net.minecraft.server.level.ServerLevel)?.let { lvl ->
            cn.mykodb.graft.computer.cable.CableNetworks.invalidateAround(lvl, blockPos)
        }
        super.setRemoved()
    }
}
