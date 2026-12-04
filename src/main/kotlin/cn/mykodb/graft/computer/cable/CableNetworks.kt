package cn.mykodb.graft.computer.cable

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.GlobalPos
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.Level
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

/**
 * 增量线缆网络。
 *
 * 每个 (维度, 通道) 一个网络对象，维护成员与机器端点：
 *  - 放线/接线：合并两个网络（O(小侧)）；
 *  - 拆线：只在受影响网络内做一次局部 BFS，确认断开后分裂；
 *  - 区块卸载：节点直接移出网络，重新加载时按臂重新合并。
 *
 * 没有整网重建、没有全局失效。
 */
object CableNetworks {

    data class Endpoint(val machine: GlobalPos, val face: Direction?)

    class Network(val dimension: ResourceKey<Level>, val lane: CableLane) {
        val id: UUID = UUID.randomUUID()
        val members: MutableSet<BlockPos> = LinkedHashSet()

        /** 端点增删时 ++，用来让下游缓存（比如 FE 端点列表）失效。 */
        var version: Int = 0

        /** FE 分发器缓存（CableEnergyHandler 维护，端点变化时重建）。 */
        var energyCache: EnergyDistributor? = null

        var energyCacheVersion: Int = -1
    }

    private val byNode = HashMap<GlobalPos, Array<Network?>>()

    /** 区块 → 该区块里的节点（让区块级失效不用扫全表）。 */
    private val byChunk = HashMap<ChunkKey, MutableSet<GlobalPos>>()

    private data class ChunkKey(val dimension: ResourceKey<Level>, val x: Int, val z: Int)
    private val all: MutableSet<Network> =
        Collections.newSetFromMap(IdentityHashMap<Network, Boolean>())

    /** 生命周期里不能立刻访问邻居 BE：统一推迟到下一 tick 执行。 */
    private val pendingActions = ArrayDeque<() -> Unit>()

    /** 每 tick 处理延迟动作的时间预算（毫秒级）：够快就多做，慢就少做。 */
    private const val ACTION_BUDGET_NANOS = 2_000_000L

    /** 兜底：单 tick 最多处理这么多条，避免极端情况长时间占用。 */
    private const val MAX_ACTIONS_PER_TICK = 2048

    fun schedule(action: () -> Unit) {
        pendingActions.add(action)
    }

    /** 待修复的网络：拆线/卸载时只入队，tick 末统一分裂，避免每节点一次整网 BFS。 */
    private val pendingRepairs: MutableSet<Network> =
        Collections.newSetFromMap(IdentityHashMap<Network, Boolean>())

    private fun laneSlots(): Array<Network?> = arrayOfNulls(CableLane.entries.size)

    private fun key(level: Level, pos: BlockPos): GlobalPos = GlobalPos.of(level.dimension(), pos)

    fun networkOf(level: Level, pos: BlockPos, lane: CableLane): Network? =
        byNode[key(level, pos)]?.get(lane.ordinal)

    fun allNetworks(): Set<Network> = all.toSet()

    // ------------------------------------------------------------ 节点

    fun addNode(level: ServerLevel, pos: BlockPos, lanes: List<CableLane>) {
        val k = key(level, pos)
        byChunk.getOrPut(chunkKey(level, pos)) { HashSet() }.add(k)
        val slots = byNode.getOrPut(k) { laneSlots() }
        for (lane in lanes) {
            if (slots[lane.ordinal] != null) continue
            val network = Network(level.dimension(), lane)
            all.add(network)
            network.members.add(pos)
            slots[lane.ordinal] = network
        }
        // 把已有臂接上
        val be = level.getBlockEntity(pos) as? CableBlockEntity ?: return
        for (lane in lanes) {
            for (direction in Direction.entries) {
                if (be.hasArm(lane, direction)) connectNeighbor(level, pos, lane, direction)
            }
        }
    }

    fun removeNode(level: ServerLevel, pos: BlockPos) {
        val k = key(level, pos)
        val slots = byNode[k] ?: return
        for (lane in CableLane.entries) {
            val network = slots[lane.ordinal] ?: continue
            network.members.remove(pos)
            slots[lane.ordinal] = null
            if (network.members.isEmpty()) {
                all.remove(network)
            } else {
                pendingRepairs.add(network)
            }
        }
        byNode.remove(k)
        val chunk = chunkKey(level, pos)
        byChunk[chunk]?.let { set ->
            set.remove(k)
            if (set.isEmpty()) byChunk.remove(chunk)
        }
    }


    /** 节点数据整体变化（恢复/读档）后重建这一格的网络归属。 */
    fun rebuild(level: ServerLevel, pos: BlockPos) {
        removeNode(level, pos)
        val be = level.getBlockEntity(pos) as? CableBlockEntity ?: return
        addNode(level, pos, be.laneList())
    }

    // ------------------------------------------------------------ 臂变化

    /** 机器放置/拆除：让贴着它的线缆网络缓存失效（延后到下一 tick）。 */
    fun invalidateAround(level: ServerLevel, machinePos: BlockPos) {
        val pos = machinePos.immutable()
        schedule {
            for (direction in Direction.entries) {
                val cablePos = pos.relative(direction)
                if (level.getBlockEntity(cablePos) !is CableBlockEntity) continue
                for (lane in CableLane.entries) {
                    networkOf(level, cablePos, lane)?.let { it.version = it.version + 1 }
                }
            }
        }
    }

    fun armChanged(level: ServerLevel, pos: BlockPos, lane: CableLane, direction: Direction, connected: Boolean) {
        // 臂变了 → 端点集合可能变 → 缓存失效
        networkOf(level, pos, lane)?.let { it.version = it.version + 1 }
        val neighbor = pos.relative(direction)
        if (connected) {
            connectNeighbor(level, pos, lane, direction)
        } else {
            if (byNode[key(level, neighbor)]?.get(lane.ordinal) != null) {
                disconnect(level, pos, neighbor, lane)
            }
        }

    }

    private fun connectNeighbor(level: ServerLevel, pos: BlockPos, lane: CableLane, direction: Direction) {
        val neighbor = pos.relative(direction)
        if (!level.isLoaded(neighbor)) return
        val other = level.getBlockEntity(neighbor) as? CableBlockEntity ?: return
        if (!other.hasLane(lane) || !other.hasArm(lane, direction.opposite)) return
        val a = slot(level, pos, lane) ?: return
        val b = slot(level, neighbor, lane) ?: return
        if (a === b) return
        mergeInto(a, b)
    }

    private fun slot(level: Level, pos: BlockPos, lane: CableLane): Network? =
        byNode[key(level, pos)]?.get(lane.ordinal)

    private fun mergeInto(target: Network, source: Network) {
        if (target === source) return
        for (pos in source.members.toList()) {
            target.members.add(pos)
            val slots = byNode.getOrPut(key2(pos, target.dimension)) { laneSlots() }
            slots[target.lane.ordinal] = target
        }
        target.version++
        all.remove(source)
    }

    // GlobalPos key helper for merge (dimension only, no level object)
    private fun key2(pos: BlockPos, dimension: ResourceKey<Level>): GlobalPos = GlobalPos.of(dimension, pos)

    // ------------------------------------------------------------ 拆分

    private fun disconnect(level: ServerLevel, a: BlockPos, b: BlockPos, lane: CableLane) {
        val network = slot(level, a, lane) ?: return
        if (network !== slot(level, b, lane)) return
        pendingRepairs.add(network)
    }

    /** 每个服务器 tick 末处理一批待修复网络。 */
    /** 轮转游标：每 tick 挑一个网络重验端点，兜住没被显式失效的陈旧缓存。 */
    private var verifyCursor = 0

    fun tick(server: MinecraftServer) {
        // 时间预算而不是固定条数：进世界时能一次尽量做完，重负载时也不会拖 tick。
        val startedAt = System.nanoTime()
        var processed = 0
        while (pendingActions.isNotEmpty() && processed < MAX_ACTIONS_PER_TICK) {
            val action = pendingActions.removeFirst()
            runCatching { action() }
            processed++
            if (System.nanoTime() - startedAt >= ACTION_BUDGET_NANOS) break
        }
        // 兜底自愈：每 tick 让一个网络缓存失效，N 个网络 N tick 轮一遍。
        if (all.isNotEmpty()) {
            val list = all.toList()
            val network = list[verifyCursor % list.size]
            verifyCursor = (verifyCursor + 1) % maxOf(list.size, 1)
            network.version = network.version + 1
        }

        if (pendingRepairs.isEmpty()) return
        val batch = pendingRepairs.toList()
        pendingRepairs.clear()
        for (network in batch) {
            val level = server.getLevel(network.dimension) ?: continue
            if (network.members.isEmpty()) {
                all.remove(network)
            } else {
                repairNetwork(level, network)
            }
        }
    }

    /** 在受影响网络内重新做连通分量，必要时分裂。只在拆线时执行。 */
    private fun repairNetwork(level: ServerLevel, network: Network) {
        val oldMembers = LinkedHashSet(network.members)
        network.members.clear()
        network.version++
        if (oldMembers.isEmpty()) {
            all.remove(network)
            return
        }
        val seen = HashSet<BlockPos>()
        val components = ArrayList<Set<BlockPos>>()
        for (pos in oldMembers) {
            if (pos in seen) continue
            val component = bfsComponent(level, pos, network.lane, oldMembers)
            component.forEach { seen.add(it) }
            components.add(component)
        }
        val first = components.first()
        for (pos in first) {
            network.members.add(pos)
            byNode.getOrPut(key2(pos, network.dimension)) { laneSlots() }[network.lane.ordinal] = network
        }
        network.version++
        for (i in 1 until components.size) {
            val split = Network(network.dimension, network.lane)
            all.add(split)
            for (pos in components[i]) {
                split.members.add(pos)
                byNode.getOrPut(key2(pos, network.dimension)) { laneSlots() }[network.lane.ordinal] = split
            }
            split.version++
        }
    }

    private fun bfsComponent(
        level: ServerLevel,
        start: BlockPos,
        lane: CableLane,
        universe: Set<BlockPos>,
    ): Set<BlockPos> {
        val seen = HashSet<BlockPos>()
        val queue = ArrayDeque<BlockPos>()
        queue.add(start)
        while (queue.isNotEmpty()) {
            val pos = queue.removeFirst()
            if (!seen.add(pos)) continue
            val be = level.getBlockEntity(pos) as? CableBlockEntity ?: continue
            for (direction in Direction.entries) {
                if (!be.hasArm(lane, direction)) continue
                val neighbor = pos.relative(direction)
                if (neighbor !in universe || neighbor in seen) continue
                val other = level.getBlockEntity(neighbor) as? CableBlockEntity ?: continue
                if (!other.hasLane(lane) || !other.hasArm(lane, direction.opposite)) continue
                queue.add(neighbor)
            }
        }
        return seen
    }

    // ------------------------------------------------------------ 端点

    /**
     * 和这台机器在同一个 **DATA 网络** 上的其它端点（外置设备）。
     * 端点不再存储：从"机器旁边的线缆 → 那根线缆的网络 → 派生端点"得到。
     */
    fun peersOf(machine: GlobalPos): Set<GlobalPos> {
        val server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer() ?: return emptySet()
        val level = server.getLevel(machine.dimension()) ?: return emptySet()
        val result = HashSet<GlobalPos>()
        for (direction in Direction.entries) {
            val cablePos = machine.pos().relative(direction)
            val be = level.getBlockEntity(cablePos) as? CableBlockEntity ?: continue
            if (!be.hasArm(CableLane.DATA, direction.opposite)) continue
            val network = networkOf(level, cablePos, CableLane.DATA) ?: continue
            for (endpoint in endpoints(network)) {
                if (endpoint.machine != machine) result.add(endpoint.machine)
            }
        }
        return result
    }

    /**
     * 强制重组：从 [start] 按臂 BFS 收集真实连通分量，用一个新网络对象覆盖旧归属。
     * 用于"方块被拆又立刻放回"这类时序错乱（伪装移除、拆通道）。
     */
    fun reflow(level: ServerLevel, start: BlockPos) {
        val node = level.getBlockEntity(start) as? CableBlockEntity ?: return
        val dimension = level.dimension()
        for (lane in node.laneList()) {
            val component = collectComponent(level, start, lane)
            if (component.isEmpty()) continue
            // 先把这些位置从旧网络摘掉
            for (pos in component) {
                val slots = byNode.getOrPut(key2(pos, dimension)) { laneSlots() }
                slots[lane.ordinal]?.let { old ->
                    old.members.remove(pos)
                    if (old.members.isEmpty()) all.remove(old)
                }
                slots[lane.ordinal] = null
            }
            // 再建一个唯一的新网络
            val fresh = Network(dimension, lane)
            all.add(fresh)
            for (pos in component) {
                fresh.members.add(pos)
                byNode.getOrPut(key2(pos, dimension)) { laneSlots() }[lane.ordinal] = fresh
            }
            fresh.version++
        }
    }

    /** 按臂 BFS 收集连通分量（不信 byNode）。 */
    private fun collectComponent(level: ServerLevel, start: BlockPos, lane: CableLane): Set<BlockPos> {
        val seen = HashSet<BlockPos>()
        val queue = ArrayDeque<BlockPos>()
        queue.add(start)
        while (queue.isNotEmpty()) {
            val pos = queue.removeFirst()
            if (!seen.add(pos)) continue
            val be = level.getBlockEntity(pos) as? CableBlockEntity ?: continue
            if (!be.hasLane(lane)) continue
            for (direction in Direction.entries) {
                if (!be.hasArm(lane, direction)) continue
                val next = pos.relative(direction)
                if (seen.contains(next)) continue
                if (level.getBlockEntity(next) is CableBlockEntity) queue.add(next)
            }
        }
        return seen
    }

    /** 调试：某格所在各通道网络的成员/端点/版本。 */
    fun debugLines(level: ServerLevel, pos: BlockPos): List<String> {
        val out = ArrayList<String>()
        for (lane in CableLane.entries) {
            val network = networkOf(level, pos, lane) ?: continue
            val endpoints = endpoints(network)
            val endpointText = endpoints.take(6).joinToString(", ") { it.machine.pos().toShortString() }
            val more = if (endpoints.size > 6) " …(+${endpoints.size - 6})" else ""
            out += "${lane.key}: members=${network.members.size} endpoints=${endpoints.size} version=${network.version} [$endpointText$more]"
        }
        return out
    }

    /** 调试：全服网络统计。 */
    fun stats(): List<String> {
        val lanes = HashMap<String, Int>()
        var totalMembers = 0
        for (network in all) {
            lanes[network.lane.key] = (lanes[network.lane.key] ?: 0) + 1
            totalMembers += network.members.size
        }
        return buildList {
            add("networks=${all.size} members=$totalMembers")
            for ((lane, count) in lanes) add("  $lane: $count 个网络")
        }
    }

    /** 区块加载/卸载后，让该区块里节点的网络缓存失效（端点可能变了）。 */
    fun invalidateChunk(dimension: ResourceKey<Level>, chunkPos: net.minecraft.world.level.ChunkPos) {
        val nodes = byChunk[ChunkKey(dimension, chunkPos.x, chunkPos.z)] ?: return
        for (node in nodes.toList()) {
            for (network in byNode[node] ?: continue) {
                network?.let { it.version = it.version + 1 }
            }
        }
    }

    private fun chunkKey(level: Level, pos: BlockPos): ChunkKey {
        val dimension = (level as? ServerLevel)?.dimension() ?: Level.OVERWORLD
        return ChunkKey(dimension, pos.x shr 4, pos.z shr 4)
    }

    /** 端点 = 每根线缆的臂指向的、支持该通道的方块（按网络版本缓存）。 */
    private val endpointCache = IdentityHashMap<Network, EndpointCache>()

    private class EndpointCache(val version: Int, val list: List<Endpoint>)

    fun endpoints(network: Network): List<Endpoint> {
        val server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer() ?: return emptyList()
        val level = server.getLevel(network.dimension) ?: return emptyList()
        endpointCache[network]?.let { if (it.version == network.version) return it.list }

        val out = ArrayList<Endpoint>()
        for (pos in network.members) {
            val be = level.getBlockEntity(pos) as? CableBlockEntity ?: continue
            for (direction in Direction.entries) {
                if (!be.hasArm(network.lane, direction)) continue
                val machinePos = pos.relative(direction)
                if (!level.isLoaded(machinePos)) continue
                if (level.getBlockState(machinePos).block is CableBlock) continue
                if (!CablePort.supports(level, machinePos, network.lane, direction.opposite)) continue
                out.add(Endpoint(GlobalPos.of(network.dimension, machinePos), direction.opposite))
            }
        }
        val cache = EndpointCache(network.version, out)
        endpointCache[network] = cache
        return out
    }
}
