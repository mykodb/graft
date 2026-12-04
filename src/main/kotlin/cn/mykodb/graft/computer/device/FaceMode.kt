package cn.mykodb.graft.computer.device

import net.minecraft.core.Direction
import net.neoforged.neoforge.transfer.energy.EnergyHandler
import net.neoforged.neoforge.transfer.transaction.TransactionContext

/** 机器每个面的能量方向。 */
enum class FaceMode(val labelKey: String) {
    DISABLED("graft.face.disabled"),
    INPUT("graft.face.input"),
    OUTPUT("graft.face.output"),
    BOTH("graft.face.both"),
    ;

    fun next(): FaceMode = entries[(ordinal + 1) % entries.size]
}

/** 按面根据模式放行 insert/extract 的能力包装。 */
class FaceEnergyHandler(
    private val delegate: EnergyHandler,
    private val mode: () -> FaceMode,
) : EnergyHandler {

    override fun getAmountAsLong(): Long = delegate.getAmountAsLong()

    override fun getCapacityAsLong(): Long = delegate.getCapacityAsLong()

    override fun insert(amount: Int, transaction: TransactionContext): Int {
        val m = mode()
        if (m != FaceMode.INPUT && m != FaceMode.BOTH) return 0
        return delegate.insert(amount, transaction)
    }

    override fun extract(amount: Int, transaction: TransactionContext): Int {
        val m = mode()
        if (m != FaceMode.OUTPUT && m != FaceMode.BOTH) return 0
        return delegate.extract(amount, transaction)
    }
}

/** 六面配置位（每面 2 bit）。 */
object FaceModes {

    const val ALL_BOTH = 0xFFF

    fun get(mask: Int, direction: Direction): FaceMode =
        FaceMode.entries[(mask shr (direction.ordinal * 2)) and 0b11]

    fun set(mask: Int, direction: Direction, mode: FaceMode): Int {
        val shift = direction.ordinal * 2
        return (mask and (0b11 shl shift).inv()) or (mode.ordinal shl shift)
    }
}
