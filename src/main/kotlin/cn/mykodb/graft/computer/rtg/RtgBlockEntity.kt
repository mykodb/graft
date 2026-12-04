package cn.mykodb.graft.computer.rtg

import cn.mykodb.graft.registry.ModBlockEntities
import net.minecraft.core.Direction
import net.neoforged.neoforge.capabilities.Capabilities
import net.neoforged.neoforge.transfer.transaction.Transaction
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput
import net.neoforged.neoforge.transfer.energy.SimpleEnergyHandler

/**
 * 同位素温差电池（RTG）。
 *
 * 年龄以 `gameTime` 为时钟：
 *   年龄 = pre_age_ticks + (gameTime - installed_at)
 * 所以服务器重启、区块卸载都不会丢时长；结构里的初始年龄由 `pre_age_ticks` 决定，
 * `installed_at` 永远在放置后的第一次 tick 才写入，不随结构走。
 */
class RtgBlockEntity(pos: BlockPos, state: BlockState) :
    BlockEntity(ModBlockEntities.RTG.get(), pos, state) {

    /** RTG 不是电池：对外能力只用于"能被识别为 POWER 端口"，容量恒为 0。 */
    val energy = SimpleEnergyHandler(0)

    private var installedAt: Long = UNSET
    private var preAgeTicks: Long = 0
    /** 导出结构/复制时置位：只带年龄快照，不带绝对时间锚。 */
    private var exporting: Boolean = false
    private var cachedRatio: Double = 1.0

    fun serverTick() {
        val level = level ?: return
        val now = level.gameTime
        if (installedAt == UNSET || installedAt > now) installedAt = now
        if (now % RATIO_INTERVAL == 0L) cachedRatio = ratioAt(ageTicksAt(now))

        // 没有缓冲：每 tick 按当前功率四舍五入，直接推给相邻线缆。
        val output = Math.round(FULL_OUTPUT * cachedRatio).toInt()
        if (output > 0) pushToCables(output)
    }

    /**
     * 主动把这一 tick 的 FE 推给所有相邻的 FE 能力方块。
     *
     * 连接按能力来，不限制在模型正面：线缆会把电继续分给网络，机器直接收下。
     * 多个邻居按顺序分这 tick 的输出，推不出去就浪费（RTG 不存电）。
     */
    private fun pushToCables(amount: Int) {
        val level = level ?: return
        val state = level.getBlockState(blockPos)
        if (state.block !is RtgBlock) return
        val face = state.getValue(RtgBlock.FACING)
        val neighborPos = blockPos.relative(face)
        val handler = level.getCapability(Capabilities.Energy.BLOCK, neighborPos, face.opposite)
            ?: return
        Transaction.openRoot().use { transaction ->
            val moved = handler.insert(amount, transaction)
            if (moved <= 0) return@use
            transaction.commit()
        }
    }

    /** 当前年龄（tick）。未安装时只算 pre_age。 */
    fun ageTicks(): Long {
        val level = level ?: return preAgeTicks
        return ageTicksAt(level.gameTime)
    }

    private fun ageTicksAt(now: Long): Long = RtgMath.ageTicks(preAgeTicks, installedAt, now)

    fun ageYears(): Double = RtgMath.yearsAt(ageTicks())

    fun percent(): Double = RtgMath.percentAt(ageTicks())

    fun outputPerTick(): Double = RtgMath.outputAt(ageTicks())

    fun ageTicksRaw(): Long = ageTicks()

    /** 作者/结构处理器用：把年龄设成"已运行 years 年"，从现在开始继续计时。 */
    fun setAgeYears(years: Long) {
        preAgeTicks = years.coerceAtLeast(0L) * RtgMath.TICKS_PER_YEAR
        installedAt = UNSET
        cachedRatio = RtgMath.ratioAt(preAgeTicks)
        setChanged()
    }

    /** 装上"带年龄的 RTG"：从这里继续老。 */
    fun adoptAge(ageTicks: Long) {
        preAgeTicks = ageTicks.coerceAtLeast(0L)
        installedAt = UNSET
        cachedRatio = RtgMath.ratioAt(preAgeTicks)
        setChanged()
    }

    private fun ratioAt(ageTicks: Long): Double = RtgMath.ratioAt(ageTicks)


    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        // 区块存档：带上时间锚，未加载的时间也计入年龄。
        output.putLong("pre_age_ticks", ageTicks())
        output.putLong("installed_at", if (exporting) UNSET else installedAt)
    }

    /** 结构方块/复制走的路径：只存年龄快照，避免把某个世界的 gameTime 带出去。 */
    override fun saveWithId(output: ValueOutput) {
        exporting = true
        try {
            super.saveWithId(output)
        } finally {
            exporting = false
        }
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        preAgeTicks = input.getLongOr("pre_age_ticks", 0L)
        installedAt = input.getLongOr("installed_at", RtgMath.UNSET)
        cachedRatio = RtgMath.ratioAt(preAgeTicks)
    }

    companion object {
        const val FULL_OUTPUT = RtgMath.FULL_OUTPUT
        const val HALF_LIFE_YEARS = RtgMath.HALF_LIFE_YEARS
        const val TICKS_PER_YEAR = RtgMath.TICKS_PER_YEAR
        const val FULL_OUTPUT_MILLI = 5_000L


        const val RATIO_INTERVAL = 20L
        const val UNSET = RtgMath.UNSET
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
