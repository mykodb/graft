package cn.mykodb.graft.computer.cable

/**
 * 能量分发核心：**不依赖 Minecraft**，便于基准测试和单元测试。
 *
 * 叠了四层优化：
 *  ① 满端点固定重验（跨 tick 不重复摸）
 *  ② 每 tick 一张余量表（同 tick 多输入源只算一次）
 *  ③ 游标 + 提前退出（够了就停）
 *  ④ 全满短路（anySpace=false 直接返回）
 */
class EnergyDistributor {

    /** 一个可接收能量的端点（ctx 是宿主透传的事务上下文，纯逻辑不关心）。 */
    interface Endpoint {
        val capacity: Long
        fun stored(): Long
        fun push(amount: Int, ctx: Any?): Int
    }

    private var endpoints: List<Endpoint> = emptyList()
    private var full = BooleanArray(0)
    private var nextCheck = LongArray(0)
    private var headroom = LongArray(0)
    private var headroomTick = -1L
    private var anySpace = false
    private var cursor = 0

    /** 满端点多少 tick 后重验。 */
    var revalidateTicks: Long = 20L

    /** 端点集合变化（网络版本变了）时调用。 */
    fun setEndpoints(list: List<Endpoint>) {
        endpoints = list
        val size = list.size
        if (full.size != size) {
            full = BooleanArray(size)
            nextCheck = LongArray(size)
            headroom = LongArray(size)
        } else {
            full.fill(false)
            nextCheck.fill(0L)
        }
        headroomTick = -1L
        anySpace = false
        cursor = 0
    }

    /** 往网络里分发 amount，返回实际接收量。 */
    fun insert(amount: Int, now: Long, ctx: Any? = null): Int {
        if (amount <= 0) return 0
        val size = endpoints.size
        if (size == 0) return 0
        if (headroomTick != now) build(now)
        if (!anySpace) return 0

        var remaining = amount
        var index = cursor
        var scanned = 0
        while (remaining > 0 && scanned < size) {
            val room = headroom[index]
            if (room > 0) {
                val want = minOf(remaining.toLong(), room).toInt()
                val got = endpoints[index].push(want, ctx)
                if (got > 0) {
                    headroom[index] = (room - got).coerceAtLeast(0)
                    remaining -= got
                } else {
                    headroom[index] = 0   // 实际拒收：本 tick 不再试
                }
            }
            index++
            if (index >= size) index = 0
            scanned++
        }
        cursor = index
        return amount - remaining
    }

    /** 每 tick 一次：算余量表；满的端点走固定重验。 */
    private fun build(now: Long) {
        val list = endpoints
        val size = list.size
        if (headroom.size != size) headroom = LongArray(size)
        var any = false
        for (i in 0 until size) {
            if (full[i] && now < nextCheck[i]) {
                headroom[i] = 0
                continue
            }
            val endpoint = list[i]
            val stored = endpoint.stored()
            val room = (endpoint.capacity - stored).coerceAtLeast(0)
            headroom[i] = room
            if (room > 0) {
                full[i] = false
                any = true
            } else {
                full[i] = true
                nextCheck[i] = now + revalidateTicks
            }
        }
        anySpace = any
        headroomTick = now
    }
}
