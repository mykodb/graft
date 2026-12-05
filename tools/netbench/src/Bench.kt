import cn.mykodb.graft.computer.cable.EnergyDistributor

/**
 * FE 分发基准：对比"每 tick 全扫"（无优化）与 [EnergyDistributor]（五层优化）。
 * 纯 JVM，不需要 Minecraft。
 */
private class FakeEndpoint(override val capacity: Long) : EnergyDistributor.Endpoint {
    var amount = 0L
    override fun stored(): Long = amount
    override fun push(amount: Int, ctx: Any?): Int {
        val room = capacity - this.amount
        if (room <= 0) return 0
        val got = minOf(amount.toLong(), room).toInt()
        this.amount += got
        return got
    }
}

/** 无优化的基线：每次 insert 都全量扫一遍。 */
private fun naiveInsert(endpoints: List<FakeEndpoint>, amount: Int): Int {
    var remaining = amount
    for (e in endpoints) {
        if (remaining <= 0) break
        remaining -= e.push(remaining, null)
    }
    return amount - remaining
}

private fun runScenario(label: String, n: Int, fill: Double, insertsPerTick: Int, ticks: Int = 200) {
    fun fresh(): List<FakeEndpoint> = List(n) { FakeEndpoint(1000) }.onEach { it.amount = (1000 * fill).toLong() }

    // 基线
    run {
        val eps = fresh()
        val t0 = System.nanoTime()
        var moved = 0L
        for (tick in 0 until ticks) {
            for (i in 0 until insertsPerTick) moved += naiveInsert(eps, 5000)
        }
        val ns = (System.nanoTime() - t0).toDouble()
        println("%-28s 基线 %8.1f µs/tick  %s".format(label, ns / ticks / 1000.0, "moved=$moved"))
    }

    // 优化版
    run {
        val eps = fresh()
        val d = EnergyDistributor().apply { setEndpoints(eps) }
        val t0 = System.nanoTime()
        var moved = 0L
        for (tick in 0 until ticks) {
            for (i in 0 until insertsPerTick) moved += d.insert(5000, tick.toLong())
        }
        val ns = (System.nanoTime() - t0).toDouble()
        println("%-28s 优化 %8.1f µs/tick  %s".format("", ns / ticks / 1000.0, "moved=$moved"))
    }
}

private fun check(name: String, ok: Boolean) {
    println("${if (ok) "✓" else "✗"} $name")
    if (!ok) kotlin.system.exitProcess(1)
}

fun main() {
    // ---- 正确性 ----
    run {
        val eps = List(3) { FakeEndpoint(100) }
        val d = EnergyDistributor().apply { setEndpoints(eps) }
        val got = d.insert(250, 0)
        check("基本分发 250", got == 250)
        check("端点不超容量", eps.all { it.amount <= 100 })
    }
    run {
        val eps = List(4) { FakeEndpoint(100).apply { amount = 100 } }
        val d = EnergyDistributor().apply { setEndpoints(eps) }
        check("全满返回 0", d.insert(1000, 0) == 0)
        eps[0].amount = 0
        check("未到重验时间仍为 0", d.insert(1000, 1) == 0)
        check("20 tick 后重验恢复", d.insert(1000, 21) == 100)
    }
    run {
        val eps = List(2) { FakeEndpoint(1000) }
        val d = EnergyDistributor().apply { setEndpoints(eps) }
        val a = d.insert(300, 5)
        val b = d.insert(300, 5)     // 同 tick：用余量表
        check("同 tick 两次插入", a == 300 && b == 300)
    }

    println()
    println("场景（容量 1000/端点，插入量 5000，200 tick）")
    for (n in listOf(10, 100, 1000)) {
        for (fill in listOf(0.0, 0.5, 0.9)) {
            for (k in listOf(1, 10)) {
                runScenario("N=$n fill=${(fill * 100).toInt()}% ins=$k/tick", n, fill, k)
            }
        }
    }
}
