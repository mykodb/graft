package cn.mykodb.graft.computer.cable

import net.minecraft.server.level.ServerLevel
import net.neoforged.neoforge.capabilities.Capabilities
import net.neoforged.neoforge.transfer.energy.EnergyHandler
import net.neoforged.neoforge.transfer.transaction.TransactionContext

/**
 * 线缆的 FE 能力：**单向汇流排**。
 *
 * - 只接收外部推入（insert），不提供抽取（extract 恒为 0）；
 * - 不存电（amount / capacity 都是 0）；
 * - 分发给端点的逻辑在 [EnergyDistributor]（纯逻辑，可基准测试）。
 */
class CableEnergyHandler(private val node: CableBlockEntity) : EnergyHandler {

    override fun getAmountAsLong(): Long = 0

    override fun getCapacityAsLong(): Long = 0

    override fun insert(amount: Int, transaction: TransactionContext): Int {
        if (amount <= 0) return 0
        val network = network() ?: return 0
        val distributor = distributorOf(network) ?: return 0
        val now = (node.level as? ServerLevel)?.gameTime ?: 0L
        return distributor.insert(amount, now, transaction)
    }

    /** 线缆不提供抽取：能量只能由外部"推"进来，再分发给端点。 */
    override fun extract(amount: Int, transaction: TransactionContext): Int = 0

    private fun network(): CableNetworks.Network? {
        val level = node.level as? ServerLevel ?: return null
        return CableNetworks.networkOf(level, node.blockPos, CableLane.POWER)
    }

    /** 端点缓存：网络版本一致就复用分发器。 */
    private fun distributorOf(network: CableNetworks.Network): EnergyDistributor? {
        val level = node.level as? ServerLevel ?: return null
        network.energyCache?.let { if (network.energyCacheVersion == network.version) return it }

        val networkEndpoints = CableNetworks.endpoints(network)
        val endpoints = ArrayList<EnergyDistributor.Endpoint>(networkEndpoints.size)
        for (endpoint in networkEndpoints) {
            val pos = endpoint.machine.pos()
            if (!level.isLoaded(pos)) continue
            val handler = runCatching {
                level.getCapability(Capabilities.Energy.BLOCK, pos, endpoint.face)
            }.getOrNull() ?: continue
            if (runCatching { handler.getCapacityAsLong() }.getOrDefault(0) <= 0) continue
            endpoints.add(HandlerEndpoint(handler))
        }
        val distributor = network.energyCache ?: EnergyDistributor()
        distributor.setEndpoints(endpoints)
        network.energyCache = distributor
        network.energyCacheVersion = network.version
        return distributor
    }

    /** MC EnergyHandler → 纯逻辑端点。 */
    private class HandlerEndpoint(private val handler: EnergyHandler) : EnergyDistributor.Endpoint {
        override val capacity: Long
            get() = runCatching { handler.getCapacityAsLong() }.getOrDefault(0)

        override fun stored(): Long =
            runCatching { handler.getAmountAsLong() }.getOrDefault(capacity)

        override fun push(amount: Int, ctx: Any?): Int =
            runCatching {
                handler.insert(amount, ctx as? TransactionContext ?: return@runCatching 0)
            }.getOrDefault(0)
    }
}
