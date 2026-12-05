package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.device.DeviceRegistry
import cn.mykodb.graft.computer.device.DeviceSnapshot
import cn.mykodb.graft.computer.terminal.TerminalSize
import cn.mykodb.graft.computer.drive.DriveItem
import cn.mykodb.graft.computer.drive.DriveRepository
import cn.mykodb.graft.computer.drive.DriveScriptSource
import cn.mykodb.graft.computer.drive.DriveTier
import cn.mykodb.graft.computer.drive.EmptyScriptSource
import cn.mykodb.graft.registry.ModBlockEntities
import cn.mykodb.graft.computer.device.FaceEnergyHandler
import cn.mykodb.graft.computer.module.ModuleItem
import cn.mykodb.graft.computer.wireless.WirelessAccess
import cn.mykodb.graft.computer.wireless.WirelessMode
import cn.mykodb.graft.computer.wireless.WirelessSession
import cn.mykodb.graft.computer.wireless.WirelessSpec
import cn.mykodb.graft.computer.device.FaceMode
import cn.mykodb.graft.computer.device.FaceModes
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput
import net.neoforged.neoforge.capabilities.Capabilities
import net.neoforged.neoforge.transfer.energy.SimpleEnergyHandler
import net.neoforged.neoforge.transfer.transaction.Transaction
import java.util.UUID

/**
 * 计算机方块实体。
 *
 * 它只负责：**电**、**盘位**、**注册/注销**、**投递事件**；脚本由调度器在 worker 线程执行。
 *
 * 盘位：
 *  - 可拆卸盘（`removable_drive` + 档位），右键插、潜行右键拔，拔走即带走系统；
 *  - 出厂即空盘（不再随镜像预置内容）。
 */
class ComputerBlockEntity(pos: BlockPos, state: BlockState) :
    BlockEntity(ModBlockEntities.COMPUTER.get(), pos, state),
    cn.mykodb.graft.computer.perm.OwnershipHolder {

    /** 只收电、不对外放电。 */
    val energy = SimpleEnergyHandler(CAPACITY, MAX_INPUT, 0)

    private val deviceId: UUID = UUID.randomUUID()
    private val task = LuaComputerTask("computer@${pos.x},${pos.y},${pos.z}", EmptyScriptSource).apply {
        onWriteFile = { path, content -> writeToDrive(path, content) }
        onDriveUsage = { driveUsage() }
        onWirelessFind = { distance ->
            // 缓存里是"同维度所有 AP"（服务端线程刷），这里按本次调用声明的距离过滤
            val limit = effectiveDistance(distance)
            visibleAps
                .filter { (_, pos) -> cn.mykodb.graft.computer.wireless.WirelessAccess.within(pos, blockPos, limit) }
                .map { (view, _) ->
                    val row = LinkedHashMap<String, Any>()
                    row["id"] = view.id
                    // 只摊平标量：嵌套表（待批准列表）不往脚本里塞，否则 Lua 侧拿到的是 toString
                    view.state.forEach { (key, value) -> if (value is Boolean || value is Number) row[key] = value }
                    row["distance"] = distance
                    row
                }
        }
        onWirelessOpen = { apId, distance -> openWireless(apId, distance) }
        onWirelessClose = { closeWireless() }
        onWirelessGrant = { sessionGrant() }
        onWirelessDevices = { sessionDevices() }
        onWirelessDevice = { id -> sessionDevice(id) }
        onWirelessCost = { distance -> wirelessCostAt(distance) }
        onWirelessRequest = { apId, password ->
            if ("net" !in capabilities()) {
                "no net"
            } else {
                val ap = cn.mykodb.graft.computer.device.DeviceRegistry.byId(apId)
                    as? cn.mykodb.graft.computer.wireless.WirelessApBlockEntity
                if (ap == null) {
                    "not found"
                } else if (ap.level?.dimension() != level?.dimension()) {
                    // 无线只在本维度内（网络不跨维度）
                    "refused"
                } else if (!ap.ownership.canOpen(currentActor()) && !ap.ownership.isPublic) {
                    "refused"
                } else {
                    ap.request(deviceUuid, password, level?.gameTime ?: 0L)
                }
            }
        }
        onWirelessStatus = { apId ->
            val ap = cn.mykodb.graft.computer.device.DeviceRegistry.byId(apId)
                as? cn.mykodb.graft.computer.wireless.WirelessApBlockEntity
            when {
                ap == null -> "not found"
                ap.isAllowed(deviceUuid) -> "connected"
                else -> "disconnected"
            }
        }
        onApRequests = { apId ->
            (cn.mykodb.graft.computer.device.DeviceRegistry.byId(apId)
                as? cn.mykodb.graft.computer.wireless.WirelessApBlockEntity)?.pendingList() ?: emptyList()
        }
        onApAction = { apId, action, clientText ->
            val ap = cn.mykodb.graft.computer.device.DeviceRegistry.byId(apId)
                as? cn.mykodb.graft.computer.wireless.WirelessApBlockEntity
            val client = runCatching { java.util.UUID.fromString(clientText) }.getOrNull()
            if (ap == null || client == null) {
                false
            } else {
                // 权限主体能打开 AP（私有仅主人；公开内网共享）才能管理
                if (!ap.ownership.canWrite(currentActor())) {
                    false
                } else {
                    when (action) {
                        "approve" -> ap.approve(client)
                        "deny" -> { ap.deny(client); true }
                        "kick" -> { ap.kick(client); true }
                        else -> false
                    }
                }
            }
        }
        onRelayDevices = { relayId ->
            val relay = cn.mykodb.graft.computer.device.DeviceRegistry.byId(relayId)
                as? cn.mykodb.graft.computer.relay.DimensionRelayBlockEntity
            if (relay != null && relay.ownership.canOpen(currentActor())) {
                cn.mykodb.graft.computer.relay.RemoteAccess.devices(relayId)
            } else {
                emptyList()
            }
        }
        onRelayDevice = { relayId, deviceId ->
            val relay = cn.mykodb.graft.computer.device.DeviceRegistry.byId(relayId)
                as? cn.mykodb.graft.computer.relay.DimensionRelayBlockEntity
            if (relay != null && relay.ownership.canOpen(currentActor())) {
                cn.mykodb.graft.computer.relay.RemoteAccess.device(relayId, deviceId)
            } else {
                null
            }
        }
        onMountFs = { handle, path -> mountScript(handle, path) }
        onUmountFs = { path -> umountScript(path) }
        queueCommand = { command -> ComputerService.scheduler.queueCommand(command) }
    }

    init {
        task.onSoundPlay = { id, volume, pitch ->
            val lvl = level
            val key = net.minecraft.resources.Identifier.tryParse(id)
            if (lvl != null && key != null) {
                net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.get(key).ifPresent { holder ->
                    lvl.playSound(
                        null, blockPos,
                        holder.value(),
                        net.minecraft.sounds.SoundSource.BLOCKS,
                        volume, pitch,
                    )
                }
            }
        }
        task.onTone = { freq, millis, volume, wave ->
            val lvl = level
            if (lvl is net.minecraft.server.level.ServerLevel) {
                net.neoforged.neoforge.network.PacketDistributor.sendToPlayersNear(
                    lvl, null,
                    blockPos.x + 0.5, blockPos.y + 0.5, blockPos.z + 0.5,
                    24.0,
                    cn.mykodb.graft.computer.ComputerTonePayload(blockPos, freq, millis, volume, wave),
                )
            }
        }
        task.onSequence = { notes, volume, cues ->
            val lvl = level
            if (lvl is net.minecraft.server.level.ServerLevel) {
                net.neoforged.neoforge.network.PacketDistributor.sendToPlayersNear(
                    lvl, null,
                    blockPos.x + 0.5, blockPos.y + 0.5, blockPos.z + 0.5,
                    24.0,
                    cn.mykodb.graft.computer.ComputerSequencePayload(blockPos, notes, volume, cues),
                )
            }
        }
        task.onClipboardSet = { text ->
            // 解析可能跑在终端线程上，发网络包必须回主线程（关服时 execute 会抛，忽略）
            runCatching { level?.server?.execute { viewer()?.let { player ->
                net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(
                    player,
                    ComputerClipboardPayload(blockPos, 0, text.take(CLIPBOARD_LIMIT)),
                )
            } } }
        }
        task.onClipboardRead = {
            runCatching { level?.server?.execute { viewer()?.let { player ->
                net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(
                    player,
                    ComputerClipboardPayload(blockPos, 1, ""),
                )
            } } }
        }
    }



    /** 终端尺寸：由机器档位决定，默认 80×24。 */
    var terminalSize: TerminalSize = TerminalSize.STANDARD
        private set
    /** 出厂镜像 id。出厂镜像机制已移除（出厂即空盘），保留字段只为兼容旧档。 */
    private var image: String? = null

    private var registered = false
    private var initialized = false
    private var tickTimer = 0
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

    private var powerDebt = 0.0
    private var lastActiveDrive: String? = null

    /** 上次注入给脚本宿主的固件内容（变了才换 ROM）。 */
    private var lastFirmwareKey: String = ""


    var status: String = "idle"
        private set

    /** 槽里的硬盘物品（没有则为空栈）。 */
    fun driveStack(): net.minecraft.world.item.ItemStack = modules.getItem(DRIVE_SLOT)

    /** 固件槽里的物品（没有则为空栈）。 */
    fun firmwareStack(): net.minecraft.world.item.ItemStack = modules.getItem(FIRMWARE_SLOT)

    fun driveStackAt(slot: Int): net.minecraft.world.item.ItemStack = modules.getItem(slot)

    /** 单盘：挂在根。 */
    fun mountPath(slot: Int): String = "/"

    /** 脚本动态挂载的网络盘。 */
    private val scriptMounts = java.util.concurrent.CopyOnWriteArrayList<cn.mykodb.graft.computer.drive.Mount>()

    /** 挂载网络盘：handle = "drivebank@hash#slot"。 */
    fun mountScript(handle: String, path: String): String? {
        if (!path.startsWith("/") || path == "/") return "bad path"
        // 网络盘是"通过网络访问"：没网卡什么都看不到，更别说挂载
        if ("net" !in capabilities()) return "no net"
        val normalized = path.trimEnd('/').ifEmpty { "/" }
        if (scriptMounts.any { it.path == normalized }) return "already mounted"
        val parts = handle.split("#")
        if (parts.size != 2) return "bad handle"
        val slot = parts[1].toIntOrNull() ?: return "bad handle"
        val bankId = parts[0]
        // 挂载要过硬盘库的归属：句柄能猜出来，但没权限不给挂（否则等于白拿别人的存储）
        val bank = cn.mykodb.graft.computer.device.DeviceRegistry.byId(bankId)
            as? cn.mykodb.graft.computer.drive.DriveBankBlockEntity
            ?: return "not found"
        // 还得真的"够得着"：同一条线缆网络，或者当前无线会话所在网络
        if (!reachable(bankId)) return "not reachable"
        if (!bank.ownership.canWrite(currentActor())) return "no permission"
        scriptMounts += cn.mykodb.graft.computer.drive.Mount(
            path = normalized,
            provider = cn.mykodb.graft.computer.drive.NetworkDriveProvider(bankId, slot) { id, s ->
                (cn.mykodb.graft.computer.device.DeviceRegistry.byId(id)
                    as? cn.mykodb.graft.computer.drive.DriveBankBlockEntity)?.providerFor(s)
            },
        )
        return null
    }

    fun umountScript(path: String): Boolean {
        val normalized = path.trimEnd('/').ifEmpty { "/" }
        return scriptMounts.removeIf { it.path == normalized }
    }

    /** 当前挂载表：本地盘（已格式化）+ 脚本挂载的网络盘。 */
    fun mounts(): List<cn.mykodb.graft.computer.drive.Mount> = localMounts() + scriptMounts

    private fun localMounts(): List<cn.mykodb.graft.computer.drive.Mount> = listOf(DRIVE_SLOT).mapNotNull { slot ->
        val stack = driveStackAt(slot)
        val item = stack.item as? cn.mykodb.graft.computer.drive.DriveItem ?: return@mapNotNull null
        val id = item.driveId(stack) ?: return@mapNotNull null
        cn.mykodb.graft.computer.drive.Mount(
            path = mountPath(slot),
            provider = cn.mykodb.graft.computer.drive.LocalDriveProvider(
                id,
                item.tier(stack) ?: activeTier(),
            ),
        )
    }

    /** 路径 → (硬盘槽, 盘内相对路径)。取最长挂载前缀。 */
    fun resolvePath(path: String): Pair<Int, String>? {
        val norm = if (path.startsWith("/")) path else "/$path"
        val slots = listOf(DRIVE_SLOT)
            .filter { driveStackAt(it).item is cn.mykodb.graft.computer.drive.DriveItem }
        val match = slots.maxByOrNull { mountPath(it).length } ?: return null
        val base = mountPath(match)
        val relative = if (base == "/") norm.removePrefix("/") else norm.removePrefix(base).removePrefix("/")
        return match to relative
    }

    /** 给某块盘分配 UUID（第一次写时调用）。 */
    private fun formatDrive(slot: Int): UUID? {
        val stack = driveStackAt(slot)
        val item = stack.item as? cn.mykodb.graft.computer.drive.DriveItem ?: return null
        item.driveId(stack)?.let { return it }
        val fresh = UUID.randomUUID()
        stack.set(cn.mykodb.graft.registry.ModDataComponents.DRIVE_UUID, fresh.toString())
        cn.mykodb.graft.computer.drive.DriveRepository.ensure(fresh, item.tier(stack) ?: activeTier(), image)
        setChanged()
        return fresh
    }

    private fun driveItem(): cn.mykodb.graft.computer.drive.DriveItem? =
        driveStack().item as? cn.mykodb.graft.computer.drive.DriveItem

    /** 已格式化的盘；没分配 UUID 的盘返回 null（不写文件就一直是空的）。 */
    fun activeDrive(): UUID? {
        val item = driveItem() ?: return null
        return item.driveId(driveStack())
    }

    /**
     * 第一次写文件时才"格式化"这块盘：分配 UUID 并建立存储。
     * 放进槽位、插着不动都不会分配。
     */
    fun ensureDriveForWrite(): UUID? {
        val item = driveItem() ?: return null
        val stack = driveStack()
        val existing = item.driveId(stack)
        if (existing != null) return existing
        val fresh = UUID.randomUUID()
        stack.set(cn.mykodb.graft.registry.ModDataComponents.DRIVE_UUID, fresh.toString())
        cn.mykodb.graft.computer.drive.DriveRepository.ensure(fresh, activeTier(), image)
        setChanged()
        return fresh
    }

    /** 脚本写文件：按挂载路径找盘，第一次写会格式化；返回具体原因供脚本调试。 */
    fun writeToDrive(path: String, content: String): cn.mykodb.graft.computer.drive.WriteResult {
        val (slot, relative) = resolvePath(path)
            ?: return cn.mykodb.graft.computer.drive.WriteResult.NO_DRIVE
        val stack = driveStackAt(slot)
        val item = stack.item as? cn.mykodb.graft.computer.drive.DriveItem
            ?: return cn.mykodb.graft.computer.drive.WriteResult.NO_DRIVE
        val id = item.driveId(stack) ?: formatDrive(slot)
            ?: return cn.mykodb.graft.computer.drive.WriteResult.NO_DRIVE
        val store = cn.mykodb.graft.computer.drive.DriveRepository.store()
            ?: return cn.mykodb.graft.computer.drive.WriteResult.NO_DRIVE
        return store.write(id, item.tier(stack) ?: activeTier(), relative, content)
    }

    fun hasRemovableDrive(): Boolean = driveItem() != null

    fun activeTier(): DriveTier = driveItem()?.tier(driveStack()) ?: DriveTier.K16

    fun outputText(): String = task.outputText()

    /** 测试/客户端用：按行注入输入（每个字符拆成按键 + 回车），进任务输入队列。 */
    fun feedShell(line: String) = task.feedShell(line)

    /** 测试/客户端用：注入单个按键（key 码 + codepoint + ctrl）。 */
    fun feedKey(key: Int, codepoint: Int = 0, ctrl: Boolean = false) =
        task.feedKey(key, codepoint, ctrl, false, false)

    /** 测试/客户端用：重启。 */
    fun feedReboot() = task.reboot()

    fun programFiles(): List<String> = task.programFiles()

    fun driveUsage(): cn.mykodb.graft.computer.drive.DriveUsage? =
        activeDrive()?.let { DriveRepository.usage(it, activeTier()) }

    fun power(): Long = energy.getAmountAsLong()

    fun setPower(amount: Int) {
        energy.set(amount)
        setChanged()
    }

    private fun consume(amount: Int): Boolean {
        val stored = energy.getAmountAsLong()
        if (stored < amount) return false
        energy.set((stored - amount).toInt())
        return true
    }

    private fun ensureDrives() {
        if (initialized) return
        if (DriveRepository.store() == null) return

        activeDrive()?.let { id -> DriveRepository.ensure(id, activeTier()) }
        initialized = true
    }

    /** 由方块的 ticker 每 tick 调一次（只会在服务端）。 */
    private var sizeApplied = false

    /** 上次发出的画面签名：没变就不再发包，省带宽和序列化。 */
    private var lastViewSignature: Int = 0

    /**
     * 无线会话（脚本线程写、服务器线程读）。
     *
     * 不持久化：关机 / 重启 / 拆卡 / 拆方块都会清掉。没有超时回收——
     * 开着就一直按活跃费率扣电，什么时候关是脚本自己的事。
     */
    @Volatile
    private var wifiSession: cn.mykodb.graft.computer.wireless.WirelessSession? = null

    /** 无线可见的 AP 快照（服务端线程刷新，脚本线程只读），带位置用于按距离过滤。 */
    @Volatile
    private var visibleAps: List<Pair<cn.mykodb.graft.computer.device.DeviceView, net.minecraft.core.BlockPos>> =
        emptyList()

    /** 画面有没有变化；变了就更新签名并返回 true。 */
    fun viewChanged(payload: ComputerTerminalPayload): Boolean {
        val view = payload.view
        var h = if (view.enabled) 1 else 0
        h = 31 * h + view.output.hashCode()
        h = 31 * h + view.topLine
        h = 31 * h + view.cursorRow
        h = 31 * h + view.cursorCol
        h = 31 * h + (if (view.cursorVisible) 1 else 0)
        h = 31 * h + view.cursorShape
        // 电量按百分比量化：充放电的微小抖动不该触发重发包
        h = 31 * h + (payload.power * 100 / payload.capacity.coerceAtLeast(1))
        h = 31 * h + payload.status.hashCode()
        h = 31 * h + (if (payload.editor) 1 else 0)
        h = 31 * h + view.title.hashCode()
        h = 31 * h + view.session.hashCode()
        h = 31 * h + view.sessionCwd.hashCode()
        h = 31 * h + view.prompts.hashCode()
        if (h == lastViewSignature) return false
        lastViewSignature = h
        return true
    }

    /** 最近一次请求终端画面的玩家（剪贴板要发给它）。 */
    private var viewerId: UUID? = null

    fun setViewer(id: UUID) {
        viewerId = id
        noteActiveOperator(id)
    }

    /** 最近一次活跃操作者（登录/输入终端），决定了权限归到谁头上。 */
    private var activeOperator: UUID? = null
    private var activeOperatorExpireAt = Long.MIN_VALUE

    /** 玩家在终端上活跃（打开界面、发输入）。超时后回退到方块主人。 */
    fun noteActiveOperator(id: UUID) {
        activeOperator = id
        activeOperatorExpireAt = (level?.gameTime ?: 0L) + ACTIVE_OPERATOR_TTL_TICKS
    }

    /** 当前权限主体：有活跃操作者且在时效内用它，否则归方块主人。 */
    private fun currentActor(): UUID? =
        if ((level?.gameTime ?: 0L) < activeOperatorExpireAt) activeOperator else ownership.owner

    /** 玩家关界面：不再给他推画面。 */
    fun clearViewer() {
        viewerId = null
    }

    private fun viewer(): net.minecraft.server.level.ServerPlayer? =
        viewerId?.let { level?.server?.playerList?.getPlayer(it) }

    /** 客户端把剪贴板内容回传过来。 */
    fun feedClipboardReply(text: String) {
        task.clipboardReply(text)
    }

    /** 设备身份：随机 UUID，放置时生成并持久化（坐标会动，不能当种子）。 */
    private var deviceUuid: java.util.UUID = java.util.UUID.randomUUID()

    /** 归属：谁放的、是否公开（T0 权限）。 */
    var ownership: cn.mykodb.graft.computer.perm.Ownership = cn.mykodb.graft.computer.perm.Ownership.PUBLIC
        set(value) { field = value; setChanged() }

    fun ownershipHolder(): cn.mykodb.graft.computer.perm.OwnershipHolder = this

    override fun ownership(): cn.mykodb.graft.computer.perm.Ownership = ownership

    override fun applyOwnership(next: cn.mykodb.graft.computer.perm.Ownership) {
        ownership = next
    }

    /** 作为操作者身份：这台电脑的 owner。 */
    fun ownerUuid(): UUID? = ownership.owner

    /** 机箱规格（首次 tick 从方块读取）。 */
    private var spec: cn.mykodb.graft.computer.ComputerSpec? = null

    /** 硬件模块槽（装配界面读写）。 */
    val modules = net.minecraft.world.SimpleContainer(MODULE_SLOTS)

    /** 上一次同步过的能力（每 tick 比较，变了才应用）。 */
    private var lastCapabilities: Set<String> = emptySet()

    /** 已装模块提供的能力。 */
    fun moduleCapabilities(): Set<String> =
        modules.items.mapNotNull { (it.item as? cn.mykodb.graft.computer.module.ModuleItem)?.capability }.toSet()

    /** 当前能力 = 机箱自带 ∪ 已装模块。 */
    fun capabilities(): Set<String> {
        val base = (spec?.capabilities ?: emptySet()) + moduleCapabilities()
        // 存储能力来自插进去的硬盘，而不是模块
        return if (driveItem() != null) base + "drive" else base
    }

    /**
     * 设备是不是"够得着"：同一条线缆网络里的设备，或当前无线会话所在网络的设备。
     *
     * 这是"通过网络访问"的唯一判定口——句柄/地址可以猜，但没连在网络上的设备不认。
     */
    fun reachable(deviceId: String): Boolean {
        val lvl = level as? net.minecraft.server.level.ServerLevel ?: return false
        val self = net.minecraft.core.GlobalPos.of(lvl.dimension(), blockPos)
        val onCable = cn.mykodb.graft.computer.device.DeviceRegistry
            .snapshotOn(cn.mykodb.graft.computer.cable.CableNetworks.peersOf(self))
            .any { it.id == deviceId }
        if (onCable) return true
        val session = wifiSession ?: return false
        return sessionGrant() != null &&
            cn.mykodb.graft.computer.wireless.WirelessAccess.device(session.apId, deviceId) != null
    }

    // ---------------------------------------------------------------- 无线（会话制）

    /** 装着的网卡（没有则为 null）。 */
    private fun netCard(): ModuleItem? = modules.items.firstNotNullOfOrNull { item ->
        (item.item as? ModuleItem)?.takeIf { it.wirelessMode != WirelessMode.NONE }
    }

    /** 这台电脑在无线侧的身份（AP 批准/踢人记的就是这个 UUID）。 */
    fun wirelessClientId(): UUID = deviceUuid

    /** 当前网卡的工作模式。 */
    fun wirelessMode(): WirelessMode = netCard()?.wirelessMode ?: WirelessMode.NONE

    /** 把 API 传进来的距离翻译成"校验用距离"：唯心卡 <=0 表示不限。 */
    private fun effectiveDistance(distance: Int): Int =
        if (wirelessMode() == WirelessMode.UNBOUNDED) 0 else distance

    /** 按档位算的活跃费率（唯心卡固定价）。 */
    fun wirelessCostAt(distance: Int): Double = when (wirelessMode()) {
        WirelessMode.NONE -> 0.0
        WirelessMode.UNBOUNDED -> WirelessSpec.UNBOUNDED_COST
        WirelessMode.TUNABLE -> WirelessSpec.costPerTick(distance)
    }

    /** 当前这一 tick 的无线开销：待机 / 会话活跃 / 唯心固定 / 没卡。 */
    fun wirelessCostPerTick(): Double = when (wirelessMode()) {
        WirelessMode.NONE -> 0.0
        WirelessMode.UNBOUNDED -> WirelessSpec.UNBOUNDED_COST
        WirelessMode.TUNABLE -> wifiSession?.let { WirelessSpec.costPerTick(it.distance) } ?: WirelessSpec.STANDBY
    }

    /** 脚本：建立无线会话。返回 "ok" 或失败原因。 */
    fun openWireless(apId: String, distance: Int): String {
        val mode = wirelessMode()
        if (mode == WirelessMode.NONE) return "no card"
        val effective = when (mode) {
            WirelessMode.TUNABLE -> {
                if (!WirelessSpec.isValidDistance(distance)) return "bad distance"
                distance
            }
            else -> 0
        }
        // 距离、维度、AP 批准，三样都过才算连上
        WirelessAccess.grant(apId, deviceUuid, level?.dimension(), blockPos, effective)
            ?: return "not connected"
        wifiSession = WirelessSession(apId, effective)
        return "ok"
    }

    /** 脚本：结束会话，立刻回待机。 */
    fun closeWireless() {
        wifiSession = null
    }

    /** 当前会话的授权（无会话 / 已失效 → null）。 */
    fun sessionGrant(): cn.mykodb.graft.computer.wireless.WirelessGrant? {
        if (wirelessMode() == WirelessMode.NONE) return null
        val session = wifiSession ?: return null
        return WirelessAccess.grant(session.apId, deviceUuid, level?.dimension(), blockPos, session.distance)
    }

    private fun sessionDevices(): List<cn.mykodb.graft.computer.device.DeviceView> {
        val session = wifiSession ?: return emptyList()
        if (sessionGrant() == null) return emptyList()
        return WirelessAccess.devices(session.apId)
    }

    private fun sessionDevice(id: String): cn.mykodb.graft.computer.device.DeviceView? =
        sessionDevices().firstOrNull { it.id == id }

    /** 假模块按 capability 计数。 */
    private fun hasModule(capability: String): Boolean =
        modules.items.any { (it.item as? cn.mykodb.graft.computer.module.ModuleItem)?.capability == capability }

    /** 开机条件：必须有 CPU 和 RAM。 */
    private fun bootBlockReason(): String? = when {
        !hasModule("cpu") -> "no_cpu"
        !hasModule("ram") -> "no_ram"
        else -> null
    }

    /** 已装模块的总耗电（FE/t）：空壳 0 度。 */
    fun modulePowerCost(): Double = modules.items.sumOf { item ->
        ((item.item as? cn.mykodb.graft.computer.module.ModuleItem)?.fePerTick ?: 0.0)
    }

    /** 已装的 CPU 模块（没有则为 null）。 */
    private fun cpuModule(): cn.mykodb.graft.computer.module.ModuleItem? =
        modules.items.firstNotNullOfOrNull { item ->
            (item.item as? cn.mykodb.graft.computer.module.ModuleItem)?.takeIf { it.capability == "cpu" }
        }

    /** 立刻按当前槽位刷新能力（打开界面前调用，避免首帧状态过期导致的闪烁）。 */
    fun refreshModulesNow() {
        val caps = capabilities()
        lastCapabilities = caps
        applyCapabilities(caps)
        task.bootBlockReason = bootBlockReason()
    }

    /** 模块变化后同步给任务。 */
    private fun applyCapabilities(caps: Set<String>) {
        val caps = capabilities()
        task.capabilities = caps
        task.hasTerminal = "terminal" in caps
        task.audioEnabled = "audio" in caps
        task.driveEnabled = "drive" in caps
    }

    fun serverTick() {
        val level = level ?: return
        if (level.isClientSide) return

        // 机型声明的尺寸优先（方块定义里的 spec），只做一次
        if (!sizeApplied) {
            sizeApplied = true
            (blockState.block as? ComputerBlock)?.let {
                spec = it.spec
                applyTerminalSize(it.spec.size)
                task.clipboardAllowed = it.spec.allowClipboard
                task.renderMode = it.spec.renderMode
                task.volumeScale = (it.spec.volume / 100f).coerceIn(0f, 2f)
                lastCapabilities = capabilities()
                applyCapabilities(lastCapabilities)
            }
        }

        pullPower(level)
        ensureDrives()

        task.bootBlockReason = bootBlockReason()
        // 模块容器每 tick 比较一次（5 个槽，成本可忽略）；变了才同步
        val cpu = cpuModule()
        task.cpuBudgetMs = cpu?.cpuBudgetMs?.takeIf { it > 0 } ?: 2
        task.cpuInstructionLimit = cpu?.cpuInstructions?.takeIf { it > 0 } ?: 100_000

        val caps = capabilities()
        if (caps != lastCapabilities) {
            lastCapabilities = caps
            applyCapabilities(caps)
        }
        // 固件槽：内容变了才换 ROM
        val firmwareView = cn.mykodb.graft.computer.firmware.FirmwareItem.viewOf(firmwareStack())
        val firmwareKey = firmwareView?.content?.encode() ?: ""
        if (firmwareKey != lastFirmwareKey) {
            lastFirmwareKey = firmwareKey
            task.firmware = firmwareView
        }

        val mounted = mounts()
        val anyDrive = driveStackAt(DRIVE_SLOT).item is cn.mykodb.graft.computer.drive.DriveItem
        task.storageAvailable = anyDrive
        task.driveUnformatted = anyDrive && mounted.isEmpty()

        // 挂载表变化：换脚本来源（多盘挂载成统一的路径树）
        val mountKey = mounted.joinToString("|") { it.path }
        if (mounted.isEmpty()) {
            if (mountKey != lastActiveDrive || task.hasSource()) {
                task.setSource(EmptyScriptSource)
                lastActiveDrive = mountKey
            }
        } else if (mountKey != lastActiveDrive) {
            task.setSource(
                cn.mykodb.graft.computer.drive.MountedSource(mounted),
            )
            lastActiveDrive = mountKey
        }

        // 耗电 = 基础 + 硬盘空闲功耗
        // 耗电完全由配件叠加：空壳 0，模块各自带 FE/t，硬盘按档位空闲耗电
        val moduleMult = runCatching { cn.mykodb.graft.config.Config.powerModuleCostMultiplier.get() }.getOrDefault(1.0)
        val idleMult = runCatching { cn.mykodb.graft.config.Config.powerDriveIdleMultiplier.get() }.getOrDefault(1.0)
        val idle = if (driveItem() != null) activeTier().idleFePerTick.toDouble() * idleMult else 0.0
        val cost = modulePowerCost() * moduleMult + idle + wirelessCostPerTick()
        // 只有开机运行才耗电；关机 / 空壳不耗
        if (task.isRunning() && cost > 0.0) {
            powerDebt = (powerDebt + cost).coerceAtMost(100.0)
            val need = powerDebt.toInt()
            if (need > 0) {
                if (!consume(need)) {
                    stop("no power")
                    return
                }
                powerDebt -= need
            }
        }

        if (!registered) {
            ComputerService.register(deviceId, task)
            ComputerService.post(deviceId, "boot")
            registered = true
            tickTimer = 0
        }

        task.currentTick = level?.gameTime ?: 0L
        // 操作者身份：活跃终端玩家（无操作回退方块主人），供交互段用。
        task.actorOwner = currentActor()
        // 机器主人身份：常驻/后台程序以此为准，不随终端操作者变。
        task.ownerActor = ownership.owner
        // 每 tick 刷新脚本可见的设备快照（8 格内）
        val lvl = level
        val self = net.minecraft.core.GlobalPos.of(level.dimension(), blockPos)
        val peerDevices = DeviceRegistry.snapshotOn(
            cn.mykodb.graft.computer.cable.CableNetworks.peersOf(self),
        )
        // 同网的其他电脑也作为节点出现（以太网式发现）
        val peerComputers = if (lvl is net.minecraft.server.level.ServerLevel) {
            cn.mykodb.graft.computer.cable.CableNetworks.peersOf(self).mapNotNull { peer ->
                if (peer == self) null
                else (lvl.getBlockEntity(peer.pos()) as? ComputerBlockEntity)?.nodeView()
            }
        } else {
            emptyList()
        }
        task.deviceSnapshot = DeviceSnapshot(
            devices = peerDevices + peerComputers,
            energy = energy.getAmountAsLong().toInt(),
            capacity = CAPACITY,
        )

        // 无线发现：同维度所有 AP（不按距离截断，距离是每次调用的事），每 5 tick 刷一次
        if (tickTimer % 5 == 0) {
            visibleAps = cn.mykodb.graft.computer.device.DeviceRegistry
                .nearWithPos(level.dimension(), blockPos, 0)
                .filter { (_, device) -> device.deviceType == "ap" }
                .map { (pos, device) ->
                    cn.mykodb.graft.computer.device.DeviceView(
                        device.deviceId, device.deviceType, device.snapshot(),
                    ) to pos.pos()
                }
                .sortedBy { it.first.id }
        }
        // 网卡被拔掉：会话立刻失效（不记账、也不许再用）
        if (wirelessMode() == cn.mykodb.graft.computer.wireless.WirelessMode.NONE) {
            wifiSession = null
        }

        tickTimer++
        // 快的这条：订阅了 frame 才投递，20Hz（每个服务器 tick 一次）
        if (task.wantsFrame()) {
            ComputerService.post(deviceId, "frame")
        }
        status = task.status
    }

    /** 从相邻方块"抽"电：RTG 这类只暴露 extract 的被动电源靠这里进账。 */
    private fun pullPower(level: net.minecraft.world.level.Level) {
        val capacity = runCatching { cn.mykodb.graft.config.Config.powerComputerCapacity.get() }.getOrDefault(CAPACITY)
        val maxPull = runCatching { cn.mykodb.graft.config.Config.powerMaxPullPerTick.get() }.getOrDefault(MAX_PULL_PER_TICK)
        val stored = energy.getAmountAsLong()
        if (stored >= capacity) return
        var missing = (capacity - stored).coerceAtMost(maxPull.toLong()).toInt()

        for (direction in Direction.entries) {
            if (missing <= 0) break
            val handler = level.getCapability(
                Capabilities.Energy.BLOCK,
                blockPos.relative(direction),
                direction.opposite,
            ) ?: continue
            Transaction.openRoot().use { transaction ->
                val got = handler.extract(missing, transaction)
                if (got > 0) {
                    energy.set((energy.getAmountAsLong() + got).toInt())
                    missing -= got
                    transaction.commit()
                }
            }
        }
    }

    private fun stop(reason: String) {
        if (registered) {
            ComputerService.unregister(deviceId)
            registered = false
        }
        status = reason
    }

    /** 拔盘：把槽里的硬盘交给玩家，槽位清空。 */
    fun ejectDrive(player: Player?) {
        val stack = driveStack()
        if (stack.isEmpty) return
        modules.setItem(DRIVE_SLOT, ItemStack.EMPTY)
        initialized = false
        lastActiveDrive = null
        setChanged()
        player?.inventory?.placeItemBackInInventory(stack)
    }

    /** 盘内容被外部改动（命令/编辑器）后调用：下一批事件重新 boot。 */
    fun reloadProgram() {
        val drive = activeDrive() ?: return
        task.setSource(DriveScriptSource(drive, activeTier()))
        lastActiveDrive = drive.toString()
        status = "reload"
        setChanged()
    }

    /** 终端输入字节：按键/鼠标/粘贴都从这里进来，由任务交给前台程序。 */
    /** 作为网络节点暴露给同网的其它电脑（只读）。 */
    fun nodeView(): cn.mykodb.graft.computer.device.DeviceView =
        cn.mykodb.graft.computer.device.DeviceView(
            id = cn.mykodb.graft.computer.device.DeviceIds.of("computer", deviceUuid),
            type = "computer",
            state = mapOf(
                "status" to status,
                "power" to energy.getAmountAsLong(),
                "capacity" to CAPACITY,
                "entry" to task.bootEntry(),
            ),
        )

    fun terminateProgram() = task.terminateProgram()

    fun reboot() {
        // 没有单独的电源键：重启兼作"开机/刷新"——
        // 缺 CPU/RAM 时也能按，按完会显示缺什么。
        wifiSession = null
        task.reboot()
        // 重启后没有事件就不会被唤醒，主动投一次 boot
        ComputerService.post(deviceId, "boot")
    }

    fun shutdown() {
        wifiSession = null
        task.shutdown()
    }

    fun feedInput(bytes: String) {
        task.feedInput(bytes)
        ComputerService.post(deviceId, "input")
    }

    /** topLine < 0 表示贴底；返回终端视图 + 计算机状态。 */
    fun terminalPayload(
        topLine: Int = -1,
        replay: Boolean = false,
        open: Boolean = false,
    ): ComputerTerminalPayload = ComputerTerminalPayload(
        pos = blockPos,
        entry = task.bootEntry(),
        files = programFiles().joinToString("\n"),
        power = energy.getAmountAsLong().toInt(),
        capacity = CAPACITY,
        status = status,
        editor = task.editorActive,
        view = task.terminalView(topLine, replay),
        open = open,
    )

    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        output.putString("device_uuid", deviceUuid.toString())
        val list = output.list("modules", net.minecraft.world.item.ItemStack.CODEC)
        // 空槽（air）不能写进 ItemStack 列表，跳过；但要同时记住槽位号，
        // 否则读档时按顺序回填会让模块整体错位（硬盘/固件跑到别的槽）。
        val slots = output.list("module_slots", com.mojang.serialization.Codec.INT)
        modules.items.forEachIndexed { index, item ->
            if (!item.isEmpty) {
                list.add(item)
                slots.add(index)
            }
        }
        output.putInt("face_modes", faceModes)
        cn.mykodb.graft.computer.perm.OwnershipNbt.write(output, ownership)
        image?.let { output.putString("image", it) }
        output.putInt("energy", energy.getAmountAsLong().toInt())
        output.putInt("term_cols", terminalSize.cols)
        output.putInt("term_rows", terminalSize.rows)
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        deviceUuid = input.getStringOr("device_uuid", "").takeIf { it.isNotBlank() }
            ?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
            ?: java.util.UUID.randomUUID()
        // 新格式：module_slots 记录每个物品的真实槽位号，按槽位精确回填。
        // 旧存档没有 module_slots，退回"按顺序填"（旧存档本身已错位，无法恢复，但不会更糟）。
        val slotList = input.listOrEmpty("module_slots", com.mojang.serialization.Codec.INT).toList()
        var index = 0
        for (item in input.listOrEmpty("modules", net.minecraft.world.item.ItemStack.CODEC)) {
            if (index >= MODULE_SLOTS) break
            val target = slotList.getOrNull(index)?.takeIf { it in 0 until MODULE_SLOTS } ?: index
            modules.setItem(target, item.copy())
            index++
        }
        faceModes = input.getIntOr("face_modes", FaceModes.ALL_BOTH)
        ownership = cn.mykodb.graft.computer.perm.OwnershipNbt.read(input)
        // 出厂镜像已移除，旧的 image 标签若存在仅作兼容读取，不会再用它初始化
        image = input.getStringOr("image", "") .takeIf { it.isNotBlank() }
        energy.set(input.getIntOr("energy", 0))
        applyTerminalSize(
            TerminalSize(
                input.getIntOr("term_cols", TerminalSize.STANDARD.cols),
                input.getIntOr("term_rows", TerminalSize.STANDARD.rows),
            ),
        )

        initialized = false
        lastActiveDrive = null
    }

    /** 宿主设置尺寸（机器档位调用）：夹到合法范围后重建终端网格。 */
    fun applyTerminalSize(size: TerminalSize) {
        val clamped = size.clamped()
        if (clamped == terminalSize) return
        terminalSize = clamped
        task.resize(clamped.cols, clamped.rows)
        setChanged()
    }

    override fun setLevel(level: net.minecraft.world.level.Level) {
        super.setLevel(level)
        if (level is net.minecraft.server.level.ServerLevel) {
            cn.mykodb.graft.computer.cable.CableNetworks.invalidateAround(level, blockPos)
        }
    }

    override fun setRemoved() {
        stop("removed")
        // 拆掉后这台电脑不再是端点：让相邻线缆的网络缓存失效
        (level as? net.minecraft.server.level.ServerLevel)?.let { lvl ->
            cn.mykodb.graft.computer.cable.CableNetworks.invalidateAround(lvl, blockPos)
        }
        super.setRemoved()
    }

    companion object {
        const val CLIPBOARD_LIMIT = 32 * 1024

        /** 硬件模块槽位数量。 */
        const val MODULE_SLOTS = 7

        /** 硬盘槽：挂在 "/"。 */
        const val DRIVE_SLOT = 5

        /** 固件槽：装固件物品，决定 /rom。 */
        const val FIRMWARE_SLOT = 6

        const val CAPACITY = 100_000
        const val MAX_INPUT = 20_000
        const val COST_TICK = 2.0
        const val TICK_INTERVAL_TICKS = 20
        const val MAX_PULL_PER_TICK = 200

        /** 终端活跃操作者身份的保有时长（tick），逾期回退到方块主人。约 3 分钟。 */
        const val ACTIVE_OPERATOR_TTL_TICKS = 20L * 60 * 3
        const val DEVICE_RADIUS = 8
        val EMBEDDED_TIER: DriveTier = DriveTier.K16
    }
}
