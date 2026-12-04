package cn.mykodb.graft.computer.wireless

import cn.mykodb.graft.computer.device.Device
import cn.mykodb.graft.computer.device.DeviceIds
import cn.mykodb.graft.computer.device.DeviceRegistry
import cn.mykodb.graft.computer.device.DeviceView
import cn.mykodb.graft.computer.perm.Ownership
import cn.mykodb.graft.computer.perm.OwnershipHolder
import cn.mykodb.graft.computer.perm.OwnershipNbt
import cn.mykodb.graft.registry.ModBlockEntities
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput

/**
 * 无线 AP 方块实体。
 *
 * 数据：
 *  - 绑定客户端（设备 UUID）：批准过的长期关系
 *  - 待批准请求（设备 UUID → 请求 tick）：60 秒没人处理自动作废
 *  - 策略：自动批准、能力开关、容量
 *  - 对端设备快照（服务端线程刷新，脚本线程只读）
 */
class WirelessApBlockEntity(pos: BlockPos, state: BlockState) :
    BlockEntity(ModBlockEntities.WIRELESS_AP.get(), pos, state), Device, OwnershipHolder {

    /** 设备身份（随机 UUID，随方块持久化）。 */
    private var deviceUuid: java.util.UUID = java.util.UUID.randomUUID()

    override val deviceId: String get() = DeviceIds.of("ap", deviceUuid)
    override val deviceType: String get() = "ap"

    /** 归属：私有 AP 只有主人能批准/被接入。 */
    private var own: Ownership = Ownership.PUBLIC

    override val ownership: Ownership get() = own

    override fun ownership(): Ownership = own

    override fun applyOwnership(ownership: Ownership) = setOwnership(ownership)

    @Synchronized
    fun setOwnership(next: Ownership) {
        own = next
        setChanged()
    }

    /** 自动批准：开 = 任何请求直接通过。 */
    var autoApprove: Boolean = false
        private set

    /** 能力开关。 */
    var allowRead: Boolean = true
        private set
    var allowWrite: Boolean = true
        private set
    var allowStorage: Boolean = false
        private set

    /** 最大绑定数。 */
    var maxClients: Int = 8
        private set

    /** 已批准的客户端（设备 UUID）。脚本线程和界面线程都会碰，统一锁 this。 */
    private val clients: MutableSet<java.util.UUID> = LinkedHashSet()

    /** 待批准的请求：客户端 UUID → (密码, 请求 tick)。 */
    private val pending: MutableMap<java.util.UUID, PendingRequest> = LinkedHashMap()

    /** setChanged() 只能在服务端线程调：脚本线程只置脏标记，tick 里落一次。 */
    @Volatile
    private var dirty = false

    private fun markDirty() {
        dirty = true
    }

    /** 请求内容：客户端带来的负载（密码也放这里）、首次请求时间。 */
    data class PendingRequest(val payload: String, val tick: Long)

    /** 所在网络的设备快照（服务端线程刷新）。 */
    @Volatile
    var networkDevices: List<DeviceView> = emptyList()
        private set

    private var refreshTimer = 0

    @Synchronized
    fun setAutoApprove(value: Boolean) {
        autoApprove = value
        setChanged()
    }

    @Synchronized
    fun setPolicy(read: Boolean, write: Boolean, storage: Boolean) {
        allowRead = read
        allowWrite = write
        allowStorage = storage
        setChanged()
    }

    @Synchronized
    fun setMaxClients(value: Int) {
        maxClients = value.coerceIn(1, 64)
        setChanged()
    }

    /** 请求接入：返回 true=已批准，false=进了队列/被拒绝。 */
    @Synchronized
    fun request(client: java.util.UUID, payload: String, now: Long): String {
        val trimmed = payload.take(MAX_PAYLOAD)
        if (clients.contains(client)) return "connected"
        if (clients.size >= maxClients) return "full"
        if (autoApprove) {
            clients.add(client)
            markDirty()
            return "connected"
        }
        // 去重 + 最新优先：同一客户端只保留一条，重复请求挪到队尾（最新），时间和负载都更新
        val existing = pending.remove(client)
        // 队列满：移除最旧的一条，给新请求让位
        while (pending.size >= MAX_PENDING) {
            val oldest = pending.keys.firstOrNull() ?: break
            pending.remove(oldest)
        }
        pending[client] = PendingRequest(trimmed, now)
        markDirty()
        return "pending"
    }

    /** 给脚本看的请求列表：按到达顺序，最旧在前。 */
    @Synchronized
    fun pendingList(): List<Map<String, Any>> = pending.entries.map { (client, req) ->
        mapOf(
            "client" to client.toString(),
            "payload" to req.payload,
            "age" to ((level?.gameTime ?: 0L) - req.tick),
        )
    }

    @Synchronized
    fun approve(client: java.util.UUID): Boolean {
        if (clients.size >= maxClients) return false
        pending.remove(client)
        val added = clients.add(client)
        if (added) markDirty()
        return added
    }

    @Synchronized
    fun deny(client: java.util.UUID) {
        pending.remove(client)
        markDirty()
    }

    @Synchronized
    fun kick(client: java.util.UUID) {
        clients.remove(client)
        pending.remove(client)
        markDirty()
    }

    @Synchronized
    fun isAllowed(client: java.util.UUID): Boolean = clients.contains(client)

    /** 已连接数（界面/脚本只读）。 */
    @Synchronized
    fun clientCount(): Int = clients.size

    /** 待批准客户端的 UUID 列表（界面批量操作先取快照，再逐条批）。 */
    @Synchronized
    fun pendingIds(): List<java.util.UUID> = pending.keys.toList()

    /** 清理超时请求（60 秒 = 1200 tick）。 */
    @Synchronized
    fun expirePending(now: Long) {
        if (pending.isEmpty()) return
        val before = pending.size
        pending.entries.removeIf { now - it.value.tick > PENDING_TTL_TICKS }
        if (pending.size != before) markDirty()
    }

    @Synchronized
    override fun snapshot(): Map<String, Any> = mapOf(
        "autoApprove" to autoApprove,
        "requests" to pendingList(),
        "clients" to clientCount(),
        "maxClients" to maxClients,
        "pending" to pending.size,
        "allowRead" to allowRead,
        "allowWrite" to allowWrite,
        "allowStorage" to allowStorage,
        "dimension" to (level?.dimension()?.identifier()?.toString() ?: ""),
        "x" to blockPos.x,
        "y" to blockPos.y,
        "z" to blockPos.z,
    )

    override fun apply(key: String, value: Any): Boolean = false

    /** 给界面用的当前状态。 */
    @Synchronized
    fun viewFor(actor: java.util.UUID?): WirelessApView = WirelessApView(
        autoApprove = autoApprove,
        allowRead = allowRead,
        allowWrite = allowWrite,
        allowStorage = allowStorage,
        maxClients = maxClients,
        clients = clients.size,
        canConfigure = own.owner == null || own.owner == actor,
        pending = pending.map { (client, request) ->
            WirelessApView.Entry(
                client = client.toString(),
                payload = request.payload,
                age = (level?.gameTime ?: 0L) - request.tick,
            )
        },
    )

    /** 界面要显示的所有内容的指纹：变了才推包。 */
    @Synchronized
    private fun uiSignature(): Int {
        var h = 31 * autoApprove.hashCode() + allowRead.hashCode()
        h = 31 * h + own.hashCode()
        h = 31 * h + allowWrite.hashCode()
        h = 31 * h + allowStorage.hashCode()
        h = 31 * h + maxClients
        h = 31 * h + clients.size
        for ((client, request) in pending) {
            h = 31 * h + client.hashCode()
            h = 31 * h + request.payload.hashCode()
        }
        return h
    }

    private var lastUiSignature = 0

    fun serverTick() {
        val lvl = level ?: return
        if (dirty) {
            dirty = false
            setChanged()
        }
        expirePending(lvl.gameTime)
        // 有人开着界面：策略可能被脚本改、请求随时到，指纹变了就推一份新状态
        if (WirelessApMenu.isWatching(this)) {
            val signature = uiSignature()
            if (signature != lastUiSignature) {
                lastUiSignature = signature
                WirelessApMenu.broadcast(this)
            }
        }
        if (refreshTimer++ % 5 != 0) return
        networkDevices = runCatching {
            val self = net.minecraft.core.GlobalPos.of(lvl.dimension(), blockPos)
            DeviceRegistry.snapshotOn(
                cn.mykodb.graft.computer.cable.CableNetworks.peersOf(self),
            )
        }.getOrDefault(emptyList())
    }

    override fun setLevel(level: Level) {
        super.setLevel(level)
        if (!level.isClientSide) DeviceRegistry.register(level.dimension(), blockPos, this)
    }

    override fun setRemoved() {
        level?.let { DeviceRegistry.unregister(it.dimension(), blockPos) }
        super.setRemoved()
    }

    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        output.putString("device_uuid", deviceUuid.toString())
        OwnershipNbt.write(output, own)
        output.putBoolean("auto_approve", autoApprove)
        output.putBoolean("allow_read", allowRead)
        output.putBoolean("allow_write", allowWrite)
        output.putBoolean("allow_storage", allowStorage)
        output.putInt("max_clients", maxClients)
        val list = output.list("clients", com.mojang.serialization.Codec.STRING)
        val snapshotClients = synchronized(this) { clients.toList() }
        snapshotClients.forEach { list.add(it.toString()) }
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        deviceUuid = input.getStringOr("device_uuid", "").takeIf { it.isNotBlank() }
            ?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
            ?: java.util.UUID.randomUUID()
        own = OwnershipNbt.read(input)
        autoApprove = input.getBooleanOr("auto_approve", false)
        allowRead = input.getBooleanOr("allow_read", true)
        allowWrite = input.getBooleanOr("allow_write", true)
        allowStorage = input.getBooleanOr("allow_storage", false)
        maxClients = input.getIntOr("max_clients", 8)
        clients.clear()
        for (text in input.listOrEmpty("clients", com.mojang.serialization.Codec.STRING)) {
            runCatching { java.util.UUID.fromString(text) }.getOrNull()?.let { clients.add(it) }
        }
    }

    companion object {
        /** 待批准请求存活时间（tick）：60 秒。 */
        const val PENDING_TTL_TICKS = 1200L

        /** 请求负载最大长度（字符）。 */
        const val MAX_PAYLOAD = 256

        /** 队列上限：满了移除最旧的。 */
        const val MAX_PENDING = 32
    }
}
