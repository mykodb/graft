package cn.mykodb.graft.gametest

import cn.mykodb.graft.Graft
import cn.mykodb.graft.computer.cable.CableBlockEntity
import cn.mykodb.graft.computer.cable.CableLane
import cn.mykodb.graft.computer.cable.CableNetworks
import cn.mykodb.graft.computer.ComputerBlockEntity
import cn.mykodb.graft.computer.device.DeviceRegistry
import cn.mykodb.graft.computer.device.LampBlockEntity
import cn.mykodb.graft.computer.wireless.WirelessAccess
import cn.mykodb.graft.computer.wireless.WirelessApBlockEntity
import cn.mykodb.graft.computer.wireless.WirelessMode
import cn.mykodb.graft.computer.wireless.WirelessSpec
import cn.mykodb.graft.registry.ModItems
import cn.mykodb.graft.registry.ModBlocks
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.Holder
import net.minecraft.core.registries.Registries
import net.minecraft.gametest.framework.FunctionGameTestInstance
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.gametest.framework.TestData
import net.minecraft.gametest.framework.TestEnvironmentDefinition
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.Level
import net.neoforged.neoforge.event.RegisterGameTestsEvent
import net.neoforged.neoforge.registries.DeferredRegister
import java.util.UUID
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * 无头游戏内测试（`./gradlew --offline runGameTestServer`）。
 *
 * 这些用例在真实服务端世界里跑：方块实体注册、维度判断、tick、存档这些
 * "必须有世界才能验"的东西走这里；纯逻辑仍放 `src/test`（JUnit）。
 *
 * MC 26.1 的 gametest 是数据驱动的，没有 `@GameTest` 注解了。
 *
 * **为什么要用 [FunctionGameTestInstance]**：`test_instance` 是网络同步注册表，
 * 服务端打包每个用例时要用 `test_instance_type` 注册表里的 codec 把它序列化。
 * 自定义 `GameTestInstance` 子类没法给这个内置注册表加 codec（`MapCodec.unit` 是
 * 未注册的 Direct holder），会在客户端连不上时 `Failed to serialize` 卡死。
 * `function` 是内置注册好的 codec 类型，所以把用例体注册成 `test_function` 条目、
 * 用 [FunctionGameTestInstance] 包一层就既能跑又能同步。
 */
object GraftGameTests {

    /** 每个用例体注册成 `test_function` 里的一个条目；键由用例名推到。 */
    private val funcs: DeferredRegister<Consumer<GameTestHelper>> =
        DeferredRegister.create(Registries.TEST_FUNCTION, Graft.MOD_ID)

    /** 在模组构造期挂到 mod 总线。 */
    fun attach(modEventBus: net.neoforged.bus.api.IEventBus) {
        funcs.register(modEventBus)

        // 每个注册都被包成 Supplier lambda，避免 Kotlin 在 Supplier / Function 两个重载间歧义。
        funcs.register("ap_registers", Supplier { Consumer(::apRegisters) })
        funcs.register("ap_grant_after_approve", Supplier { Consumer(::apGrantAfterApprove) })
        funcs.register("ap_remote_device_e2e", Supplier { Consumer(::apRemoteDeviceEndToEnd) })
        funcs.register("ap_remote_needs_cable", Supplier { Consumer(::apRemoteNeedsCable) })
        funcs.register("wireless_distance_gate", Supplier { Consumer(::wirelessDistanceGate) })
        funcs.register("wireless_session_lifecycle", Supplier { Consumer(::wirelessSessionLifecycle) })
        funcs.register("mount_requires_net", Supplier { Consumer(::mountRequiresNet) })
        funcs.register("mount_over_wireless", Supplier { Consumer(::mountOverWireless) })
        funcs.register("boot_smoke", Supplier { Consumer(::bootSmoke) })
        funcs.register("firmware_boots_custom", Supplier { Consumer(::firmwareBootsCustom) })
        funcs.register("no_firmware_no_boot", Supplier { Consumer(::noFirmwareNoBoot) })
        funcs.register("loot_firmware_in_chests", Supplier { Consumer(::lootFirmwareInChests) })
        funcs.register("module_slots_survive_reload", Supplier { Consumer(::moduleSlotsSurviveReload) })
        funcs.register("drivebank_slots_survive_reload", Supplier { Consumer(::driveBankSlotsSurviveReload) })

        modEventBus.addListener<RegisterGameTestsEvent> { event -> register(event) }
    }

    private fun fnKey(name: String): ResourceKey<Consumer<GameTestHelper>> =
        ResourceKey.create(Registries.TEST_FUNCTION, Identifier.fromNamespaceAndPath(Graft.MOD_ID, name))

    private fun register(event: RegisterGameTestsEvent) {
        // 无环境（不做天气/时间等预设）；用例自己摆方块
        val env = event.registerEnvironment(
            Identifier.fromNamespaceAndPath(Graft.MOD_ID, "plain"),
            TestEnvironmentDefinition.AllOf(listOf()),
        )

        fun test(name: String) {
            val data = TestData<Holder<TestEnvironmentDefinition<*>>>(
                env,
                Identifier.withDefaultNamespace("empty"),
                200,   // maxTicks
                1,     // setupTicks
                true,  // required：挂了就让整轮失败
            )
            event.registerTest(
                Identifier.fromNamespaceAndPath(Graft.MOD_ID, name),
                FunctionGameTestInstance(fnKey(name), data),
            )
        }

        test("ap_registers")
        test("ap_grant_after_approve")
        test("ap_remote_device_e2e")
        test("ap_remote_needs_cable")
        test("wireless_distance_gate")
        test("wireless_session_lifecycle")
        test("mount_requires_net")
        test("mount_over_wireless")
        test("boot_smoke")
        test("firmware_boots_custom")
        test("no_firmware_no_boot")
        test("loot_firmware_in_chests")
        test("module_slots_survive_reload")
        test("drivebank_slots_survive_reload")
    }

    // ------------------------------------------------------------ 用例

    /**
     * 放下 AP 方块 → 登记成设备、默认公开、快照字段齐全。
     *
     * 顺带守住"设备地址由 UUID 决定"，这是脚本拿句柄的前提。
     */
    private fun apRegisters(helper: GameTestHelper) {
        val level = helper.level
        val pos = helper.absolutePos(BlockPos(0, 5, 0))
        level.setBlockAndUpdate(pos, ModBlocks.WIRELESS_AP.get().defaultBlockState())

        val ap = level.getBlockEntity(pos) as? WirelessApBlockEntity
            ?: throw IllegalStateException("放下 AP 之后没有方块实体")
        helper.assertTrue(DeviceRegistry.byId(ap.deviceId) === ap, "AP 必须登记进 DeviceRegistry")
        helper.assertTrue(ap.deviceId.startsWith("ap@"), "设备地址应形如 ap@<hash>，实际 ${ap.deviceId}")

        val state = ap.snapshot()
        helper.assertTrue(state["allowRead"] == true, "默认允许读")
        helper.assertTrue(state["maxClients"] == 8, "默认容量 8，实际 ${state["maxClients"]}")
        helper.assertTrue(ap.ownership.isPublic, "新放的 AP 默认公开")
        helper.succeed()
    }

    /**
     * 请求 → 待批准 → 批准 → 授权生效，且不跨维度、改策略立刻生效。
     *
     * 这是"无线批准后访问设备"的核心判定，之前只能进游戏手点。
     */
    private fun apGrantAfterApprove(helper: GameTestHelper) {
        val level = helper.level
        val pos = helper.absolutePos(BlockPos(0, 5, 0))
        level.setBlockAndUpdate(pos, ModBlocks.WIRELESS_AP.get().defaultBlockState())
        val ap = level.getBlockEntity(pos) as? WirelessApBlockEntity
            ?: throw IllegalStateException("放下 AP 之后没有方块实体")

        val client = UUID.randomUUID()
        val stranger = UUID.randomUUID()

        helper.assertTrue(ap.request(client, "secret", level.gameTime) == "pending", "首次请求应该挂起")
        helper.assertTrue(ap.pendingList().size == 1, "待批准列表应有 1 条")
        helper.assertTrue(
            WirelessAccess.grant(ap.deviceId, client, level.dimension(), ap.blockPos, 128) == null,
            "批准前不该有授权",
        )

        helper.assertTrue(ap.approve(client), "批准应该成功")
        val grant = WirelessAccess.grant(ap.deviceId, client, level.dimension(), ap.blockPos, 128)
            ?: throw IllegalStateException("批准后应该拿到授权")
        helper.assertTrue(grant.read && grant.write && !grant.storage, "默认读/写开、存储关")

        helper.assertTrue(
            WirelessAccess.grant(ap.deviceId, stranger, level.dimension(), ap.blockPos, 128) == null,
            "没批准的客户端不该有授权",
        )
        helper.assertTrue(
            WirelessAccess.grant(ap.deviceId, client, Level.NETHER, ap.blockPos, 128) == null,
            "无线不跨维度",
        )

        ap.setPolicy(read = false, write = false, storage = true)
        val locked = WirelessAccess.grant(ap.deviceId, client, level.dimension(), ap.blockPos, 128)
            ?: throw IllegalStateException("改策略后授权不该消失")
        helper.assertTrue(!locked.read && !locked.write && locked.storage, "策略改了授权要跟着变")

        val late = UUID.randomUUID()
        ap.request(late, "", level.gameTime)
        ap.expirePending(level.gameTime + WirelessApBlockEntity.PENDING_TTL_TICKS + 1)
        helper.assertTrue(ap.pendingList().isEmpty(), "过期的请求要被清掉")
        helper.succeed()
    }

    /**
     * 端到端：AP 批准后，从 AP 所在网络里拿到灯并真的把它点亮。
     *
     * 串起来的链路：线缆网络派生 → AP 设备快照刷新（每 5 tick）→ 授权 → 设备写入。
     * 这段以前只能进游戏手动接线、手动点批准来验。
     */
    private fun apRemoteDeviceEndToEnd(helper: GameTestHelper) {
        val level = helper.level
        val apPos = helper.absolutePos(BlockPos(0, 5, 0))
        val cablePos = apPos.east()
        val lampPos = cablePos.east()

        level.setBlockAndUpdate(apPos, ModBlocks.WIRELESS_AP.get().defaultBlockState())
        level.setBlockAndUpdate(cablePos, ModBlocks.CABLE.get().defaultBlockState())
        level.setBlockAndUpdate(lampPos, ModBlocks.LAMP.get().defaultBlockState())

        // 手工接一根 DATA 线：两端各长一条臂（AP —— 线缆 —— 灯）
        val cable = level.getBlockEntity(cablePos) as? CableBlockEntity
            ?: throw IllegalStateException("线缆方块实体没建起来")
        cable.addLane(CableLane.DATA)
        cable.setArm(CableLane.DATA, Direction.WEST, true)
        cable.setArm(CableLane.DATA, Direction.EAST, true)
        CableNetworks.invalidateAround(level, apPos)
        CableNetworks.invalidateAround(level, lampPos)

        val ap = level.getBlockEntity(apPos) as? WirelessApBlockEntity
            ?: throw IllegalStateException("AP 方块实体没建起来")
        val lamp = level.getBlockEntity(lampPos) as? LampBlockEntity
            ?: throw IllegalStateException("灯方块实体没建起来")

        val client = UUID.randomUUID()
        helper.assertTrue(ap.request(client, "pw", level.gameTime) == "pending", "请求应该进待批准")
        helper.assertTrue(ap.approve(client), "批准应该成功")

        // 网络重组、AP 快照刷新都要吃 tick：一直轮询到成功为止（超时由 maxTicks 兜底）
        helper.succeedWhen {
            val visible = WirelessAccess.devices(ap.deviceId)
            helper.assertTrue(visible.any { it.id == lamp.deviceId }, "AP 网络上应该看到灯，实际 ${visible.map { it.id }}")

            val grant = WirelessAccess.grant(ap.deviceId, client, level.dimension(), ap.blockPos, 128)
                ?: throw IllegalStateException("批准后应该有授权")
            helper.assertTrue(grant.write, "默认策略应该允许写")

            helper.assertTrue(lamp.applyAs("on", true, null), "有写权限应该能开灯")
            helper.assertTrue(lamp.isOn, "灯应该真的亮了")
        }
    }

    /**
     * 反向对照：AP 和灯之间**没有**接线时，批准了也看不到灯。
     *
     * 没有这一条，上面那个 e2e 有可能是因为"设备列表本来就有东西"而假通过。
     */
    private fun apRemoteNeedsCable(helper: GameTestHelper) {
        val level = helper.level
        val apPos = helper.absolutePos(BlockPos(0, 5, 0))
        val lampPos = apPos.east()   // 紧挨着，但不接线

        level.setBlockAndUpdate(apPos, ModBlocks.WIRELESS_AP.get().defaultBlockState())
        level.setBlockAndUpdate(lampPos, ModBlocks.LAMP.get().defaultBlockState())

        val ap = level.getBlockEntity(apPos) as? WirelessApBlockEntity
            ?: throw IllegalStateException("AP 方块实体没建起来")
        val lamp = level.getBlockEntity(lampPos) as? LampBlockEntity
            ?: throw IllegalStateException("灯方块实体没建起来")

        val client = UUID.randomUUID()
        ap.request(client, "pw", level.gameTime)
        ap.approve(client)

        // 手动推进 AP 自己的刷新（每 5 tick 一次），免得依赖测试时钟
        repeat(6) { ap.serverTick() }
        val visible = WirelessAccess.devices(ap.deviceId)
        helper.assertTrue(
            visible.none { it.id == lamp.deviceId },
            "没接线不该看到灯，实际 ${visible.map { it.id }}",
        )
        helper.succeed()
    }

    /**
     * 距离闸门：会话声明的距离决定能不能连上一个 AP。
     *
     * 64 格那档连不上 80 格外的 AP，128 格那档才行；边界按 <=（正好 64 格算通）。
     */
    private fun wirelessDistanceGate(helper: GameTestHelper) {
        val level = helper.level
        val origin = helper.absolutePos(BlockPos(0, 5, 0))
        val nearPos = origin.east(64)      // 正好 64 格
        val farPos = origin.east(80)       // 超出 64

        level.setBlockAndUpdate(origin, ModBlocks.WIRELESS_AP.get().defaultBlockState())
        level.setBlockAndUpdate(nearPos, ModBlocks.WIRELESS_AP.get().defaultBlockState())
        level.setBlockAndUpdate(farPos, ModBlocks.WIRELESS_AP.get().defaultBlockState())

        val originAp = assertBlockEntity<WirelessApBlockEntity>(level, origin)
        val nearAp = assertBlockEntity<WirelessApBlockEntity>(level, nearPos)
        val farAp = assertBlockEntity<WirelessApBlockEntity>(level, farPos)

        val client = UUID.randomUUID()
        listOf(originAp, nearAp, farAp).forEach { ap ->
            ap.request(client, "pw", level.gameTime)
            ap.approve(client)
        }

        val dim = level.dimension()
        helper.assertTrue(WirelessAccess.grant(nearAp.deviceId, client, dim, origin, 64) != null, "正好 64 格应该连得上")
        helper.assertTrue(WirelessAccess.grant(farAp.deviceId, client, dim, origin, 64) == null, "80 格超出 64 档，不该连上")
        helper.assertTrue(WirelessAccess.grant(farAp.deviceId, client, dim, origin, 128) != null, "128 档应该够得着 80 格")
        helper.assertTrue(WirelessAccess.grant(farAp.deviceId, client, dim, origin, 0) != null, "0 = 不限距离（唯心卡）")

        // 非法距离不是 AP 的问题，但服务端仍按边界夹住，不能因为传错值就无限远
        helper.assertTrue(WirelessAccess.within(origin, origin.east(64), 64), "边界必须含等号")
        helper.assertTrue(!WirelessAccess.within(origin, origin.east(65), 64), "65 格必须拒绝")
        helper.succeed()
    }

    /**
     * 会话生命周期：待机 → 开会话（活跃价）→ 关会话 → 待机；没批准/非法距离都要报原因。
     *
     * 电费本身由 `wirelessCostPerTick()` 表达，真正扣电走的是原有的电量结算路径。
     */
    private fun wirelessSessionLifecycle(helper: GameTestHelper) {
        val level = helper.level
        val apPos = helper.absolutePos(BlockPos(0, 5, 0))
        val pcPos = helper.absolutePos(BlockPos(0, 5, 4))
        level.setBlockAndUpdate(apPos, ModBlocks.WIRELESS_AP.get().defaultBlockState())
        level.setBlockAndUpdate(pcPos, ModBlocks.COMPUTER.get().defaultBlockState())

        val ap = assertBlockEntity<WirelessApBlockEntity>(level, apPos)
        val pc = assertBlockEntity<ComputerBlockEntity>(level, pcPos)

        // 空机器：没网卡 → 不耗电也不可能开会话
        helper.assertTrue(pc.wirelessMode() == WirelessMode.NONE, "没插网卡应该是 NONE")
        helper.assertTrue(pc.wirelessCostPerTick() == 0.0, "没网卡不耗无线")
        helper.assertTrue(pc.openWireless(ap.deviceId, 64) == "no card", "没网卡开会话要报 no card")

        // 插科学卡：待机价，未批准不能开会话
        pc.modules.setItem(4, net.minecraft.world.item.ItemStack(ModItems.NET.get()))
        helper.assertTrue(pc.wirelessMode() == WirelessMode.TUNABLE, "科学卡应该是 TUNABLE")
        helper.assertTrue(pc.wirelessCostPerTick() == WirelessSpec.STANDBY, "没会话时按待机价")
        helper.assertTrue(pc.openWireless(ap.deviceId, 64) == "not connected", "没批准不能开会话")
        helper.assertTrue(pc.openWireless(ap.deviceId, 50) == "bad distance", "非倍率档位要拒绝")

        // 批准 + 合法距离
        ap.approve(pc.wirelessClientId())
        helper.assertTrue(pc.openWireless(ap.deviceId, 64) == "ok", "批准后开会话应该成功")
        helper.assertTrue(pc.wirelessCostPerTick() == WirelessSpec.costPerTick(64), "开着会话按 64 档活跃价")
        pc.closeWireless()
        helper.assertTrue(pc.wirelessCostPerTick() == WirelessSpec.STANDBY, "关掉会话回待机")

        // 唯心卡：不看距离，固定高位费率
        pc.modules.setItem(4, net.minecraft.world.item.ItemStack(ModItems.NET_UNBOUNDED.get()))
        helper.assertTrue(pc.wirelessMode() == WirelessMode.UNBOUNDED, "唯心卡应该是 UNBOUNDED")
        helper.assertTrue(pc.wirelessCostPerTick() == WirelessSpec.UNBOUNDED_COST, "唯心卡固定价")
        helper.assertTrue(pc.openWireless(ap.deviceId, 4096) == "ok", "唯心卡不受距离档位限制")
        helper.succeed()
    }

    /** 取方块实体，取不到就立刻失败（不写一堆 as?）。 */
    private inline fun <reified T : net.minecraft.world.level.block.entity.BlockEntity> assertBlockEntity(
        level: Level,
        pos: BlockPos,
    ): T = level.getBlockEntity(pos) as? T
        ?: throw IllegalStateException("${pos} 处没有 ${T::class.simpleName}")

    /**
     * 网络盘必须"通过网络访问"：没网卡不认，网卡有了但没接线也不认。
     *
     * 以前 `fs.mount` 只查归属，句柄猜对了就能挂别人网络上的盘。
     */
    private fun mountRequiresNet(helper: GameTestHelper) {
        val level = helper.level
        val pcPos = helper.absolutePos(BlockPos(0, 5, 0))
        val cablePos = pcPos.east()
        val bankPos = cablePos.east()

        level.setBlockAndUpdate(pcPos, ModBlocks.COMPUTER.get().defaultBlockState())
        level.setBlockAndUpdate(cablePos, ModBlocks.CABLE.get().defaultBlockState())
        level.setBlockAndUpdate(bankPos, ModBlocks.DRIVE_BANK.get().defaultBlockState())

        val pc = assertBlockEntity<ComputerBlockEntity>(level, pcPos)
        val bank = assertBlockEntity<cn.mykodb.graft.computer.drive.DriveBankBlockEntity>(level, bankPos)
        val handle = "${bank.deviceId}#0"

        // 1) 没网卡：看不到网络，也挂不了
        helper.assertTrue(pc.mountScript(handle, "/mnt/x") == "no net", "没网卡应该返回 no net")

        // 2) 插上科学网卡，但线缆还没接上（没有臂）：够不着
        pc.modules.setItem(4, net.minecraft.world.item.ItemStack(ModItems.NET.get()))
        helper.assertTrue(pc.mountScript(handle, "/mnt/x") == "not reachable", "没接线应该返回 not reachable")

        // 3) 接一根 DATA 线：电脑 —— 线缆 —— 硬盘库
        val cable = assertBlockEntity<CableBlockEntity>(level, cablePos)
        cable.addLane(CableLane.DATA)
        cable.setArm(CableLane.DATA, Direction.WEST, true)
        cable.setArm(CableLane.DATA, Direction.EAST, true)
        CableNetworks.invalidateAround(level, pcPos)
        CableNetworks.invalidateAround(level, bankPos)

        helper.succeedWhen {
            val result = pc.mountScript(handle, "/mnt/x")
            helper.assertTrue(result == null, "接线之后应该挂得上，实际 $result")
        }
    }

    /**
     * 无线也能挂网络盘：电脑一根线都没接，只要开着到 AP 的会话，就够得着 AP 网络里的硬盘库。
     *
     * 会话一关就立刻变回 `not reachable`——"通过网络访问"两条路都要认。
     */
    private fun mountOverWireless(helper: GameTestHelper) {
        val level = helper.level
        val pcPos = helper.absolutePos(BlockPos(0, 5, 0))
        val apPos = pcPos.east(8)          // 8 格：在 16 档以内，且电脑和 AP 之间**没有线缆**
        val cablePos = apPos.east()
        val bankPos = cablePos.east()

        level.setBlockAndUpdate(pcPos, ModBlocks.COMPUTER.get().defaultBlockState())
        level.setBlockAndUpdate(apPos, ModBlocks.WIRELESS_AP.get().defaultBlockState())
        level.setBlockAndUpdate(cablePos, ModBlocks.CABLE.get().defaultBlockState())
        level.setBlockAndUpdate(bankPos, ModBlocks.DRIVE_BANK.get().defaultBlockState())

        val cable = assertBlockEntity<CableBlockEntity>(level, cablePos)
        cable.addLane(CableLane.DATA)
        cable.setArm(CableLane.DATA, Direction.WEST, true)   // 朝 AP
        cable.setArm(CableLane.DATA, Direction.EAST, true)   // 朝硬盘库
        CableNetworks.invalidateAround(level, apPos)
        CableNetworks.invalidateAround(level, bankPos)

        val pc = assertBlockEntity<ComputerBlockEntity>(level, pcPos)
        val ap = assertBlockEntity<WirelessApBlockEntity>(level, apPos)
        val bank = assertBlockEntity<cn.mykodb.graft.computer.drive.DriveBankBlockEntity>(level, bankPos)

        pc.modules.setItem(4, net.minecraft.world.item.ItemStack(ModItems.NET.get()))
        ap.approve(pc.wirelessClientId())
        helper.assertTrue(pc.openWireless(ap.deviceId, 16) == "ok", "8 格在 16 档以内，应该连得上")

        helper.succeedWhen {
            val result = pc.mountScript("${bank.deviceId}#0", "/mnt/wifi")
            helper.assertTrue(result == null, "无线会话内应该能挂上 AP 网络里的盘，实际 $result")
        }

        // 关掉会话：新的挂载立刻失效（已经挂上的不动，属于会话内授权）
        pc.closeWireless()
        helper.assertTrue(
            pc.mountScript("${bank.deviceId}#1", "/mnt/after") == "not reachable",
            "关掉会话之后不该还能认出这个盘",
        )
        helper.succeed()
    }

    /**
     * 开机冒烟：放一台完整的机器，让它跑几 tick，确认固件引导没把它弄成 error。
     *
     * 覆盖 `/rom/init.lua` 能加载、配置缺失不致命、引导结束后能回退到内置 shell。
     */
    private fun bootSmoke(helper: GameTestHelper) {
        val level = helper.level
        val pos = helper.absolutePos(BlockPos(0, 5, 0))
        level.setBlockAndUpdate(pos, ModBlocks.COMPUTER.get().defaultBlockState())
        val pc = assertBlockEntity<ComputerBlockEntity>(level, pos)

        // 一颗能开机的最小配置：CPU + RAM（终端可选，这里也装上，保证能进 shell）
        pc.modules.setItem(0, net.minecraft.world.item.ItemStack(ModItems.CPU_U1.get()))
        pc.modules.setItem(1, net.minecraft.world.item.ItemStack(ModItems.RAM.get()))
        pc.modules.setItem(2, net.minecraft.world.item.ItemStack(ModItems.TERMINAL.get()))
        // 没有固件就开不了机：出厂固件
        pc.modules.setItem(
            ComputerBlockEntity.FIRMWARE_SLOT,
            cn.mykodb.graft.computer.firmware.FirmwareItem.defaultRom(),
        )
        pc.setPower(50_000)

        helper.succeedWhen {
            helper.assertTrue(pc.status != "error", "开机后不该是 error 状态：${pc.status}")
            helper.assertTrue(
                !pc.outputText().contains("[firmware]"),
                "固件引导报错了：${pc.outputText()}",
            )
            helper.assertTrue(
                !pc.outputText().contains("[api] unknown api"),
                "固件脚本引用了不存在的接口：${pc.outputText()}",
            )
        }
    }

    /**
     * 没有固件 = 开不了机：机器停在 error，屏幕上明确写原因。
     */
    private fun noFirmwareNoBoot(helper: GameTestHelper) {
        val level = helper.level
        val pos = helper.absolutePos(BlockPos(0, 5, 0))
        level.setBlockAndUpdate(pos, ModBlocks.COMPUTER.get().defaultBlockState())
        val pc = assertBlockEntity<ComputerBlockEntity>(level, pos)
        pc.modules.setItem(0, net.minecraft.world.item.ItemStack(ModItems.CPU_U1.get()))
        pc.modules.setItem(1, net.minecraft.world.item.ItemStack(ModItems.RAM.get()))
        pc.modules.setItem(2, net.minecraft.world.item.ItemStack(ModItems.TERMINAL.get()))
        pc.setPower(50_000)
        pc.reboot()

        helper.succeedWhen {
            helper.assertTrue(pc.status == "error", "没固件应该停在 error，实际 ${pc.status}")
            helper.assertTrue(
                pc.outputText().contains("no firmware"),
                "应该提示 no firmware，实际：${pc.outputText()}",
            )
        }
    }

    /**
     * 固件物品真的决定 `/rom`：塞一块"自带 init.lua"的固件，开机就跑它。
     */
    private fun firmwareBootsCustom(helper: GameTestHelper) {
        val repo = cn.mykodb.graft.computer.firmware.FirmwareRepository.active
            ?: throw IllegalStateException("固件仓库没初始化")
        val blob = repo.put("print('CUSTOM-FW-BOOT')\n") ?: throw IllegalStateException("存不进仓库")
        val content = cn.mykodb.graft.computer.firmware.FirmwareContent()
            .with(cn.mykodb.graft.computer.firmware.FirmwareContent.Entry.Literal("init.lua", blob))

        val level = helper.level
        val pos = helper.absolutePos(BlockPos(0, 5, 0))
        level.setBlockAndUpdate(pos, ModBlocks.COMPUTER.get().defaultBlockState())
        val pc = assertBlockEntity<ComputerBlockEntity>(level, pos)
        pc.modules.setItem(0, net.minecraft.world.item.ItemStack(ModItems.CPU_U1.get()))
        pc.modules.setItem(1, net.minecraft.world.item.ItemStack(ModItems.RAM.get()))
        pc.modules.setItem(2, net.minecraft.world.item.ItemStack(ModItems.TERMINAL.get()))
        pc.modules.setItem(
            ComputerBlockEntity.FIRMWARE_SLOT,
            cn.mykodb.graft.computer.firmware.FirmwareItem.of(content),
        )
        pc.setPower(50_000)
        pc.reboot()

        helper.succeedWhen {
            helper.assertTrue(
                pc.outputText().contains("CUSTOM-FW-BOOT"),
                "应该跑固件里的 init.lua，实际输出：${pc.outputText()}",
            )
        }
    }

    /**
     * 战利品：宝箱表能滚出固件，且 neoforge:add_table 修饰器真的挂到了原版宝箱上。
     */
    private fun lootFirmwareInChests(helper: GameTestHelper) {
        val level = helper.level
        val server = level.server
        val pos = helper.absolutePos(BlockPos(0, 5, 0))

        fun roll(tableId: String): List<net.minecraft.world.item.ItemStack> {
            val key = net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.LOOT_TABLE,
                net.minecraft.resources.Identifier.parse(tableId),
            )
            val table = server.reloadableRegistries().getLootTable(key)
            val params = net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                .withParameter(
                    net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN,
                    net.minecraft.world.phys.Vec3.atCenterOf(pos),
                )
                .create(net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.CHEST)
            return table.getRandomItems(params)
        }

        fun firmwareOf(items: List<net.minecraft.world.item.ItemStack>): cn.mykodb.graft.computer.firmware.FirmwareContent? =
            items.firstOrNull { it.item is cn.mykodb.graft.computer.firmware.FirmwareItem }
                ?.let { cn.mykodb.graft.computer.firmware.FirmwareItem.content(it) }

        // 1) 两张宝箱表：必定出固件，内容符合预期
        val basic = firmwareOf(roll("graft:chests/firmware_basic"))
            ?: throw IllegalStateException("graft:chests/firmware_basic 没滚出固件")
        helper.assertTrue(basic.entry("gsh.lua") == null, "基础固件不该带 gsh")
        val standard = firmwareOf(roll("graft:chests/firmware_standard"))
            ?: throw IllegalStateException("graft:chests/firmware_standard 没滚出固件")
        helper.assertTrue(standard.entry("gsh.lua") != null, "标准固件应该有 gsh")
        helper.assertTrue(standard.entry("edit.lua") != null, "标准固件应该有 edit")

        // 2) 原版宝箱：修饰器生效（概率 30%，滚 200 次几乎必出）
        var found = false
        repeat(200) {
            if (!found && firmwareOf(roll("minecraft:chests/simple_dungeon")) != null) found = true
        }
        helper.assertTrue(found, "simple_dungeon 滚 200 次都没固件，修饰器没生效")
        helper.succeed()
    }
    /**
     * 存档往返：模块/硬盘/固件必须回到原槽位。
     * 旧实现在存盘时跳过空槽、读档时按顺序回填，中间有空槽就会整体错位
     * （装了几个模块 + 硬盘在 5 号、固件在 6 号，重启后硬盘跑到 4 号）。
     */
    private fun moduleSlotsSurviveReload(helper: GameTestHelper) {
        val level = helper.level
        val registries = level.registryAccess()
        val pos = helper.absolutePos(BlockPos(0, 5, 0))
        level.setBlockAndUpdate(pos, ModBlocks.COMPUTER.get().defaultBlockState())
        val pc = assertBlockEntity<ComputerBlockEntity>(level, pos)

        // 只在 0/1 装模块，2–4 留空，5 号硬盘、6 号固件——正好制造中间空档
        pc.modules.setItem(0, net.minecraft.world.item.ItemStack(ModItems.CPU_U1.get()))
        pc.modules.setItem(1, net.minecraft.world.item.ItemStack(ModItems.RAM.get()))
        pc.modules.setItem(
            cn.mykodb.graft.computer.ComputerBlockEntity.DRIVE_SLOT,
            net.minecraft.world.item.ItemStack(ModItems.DRIVE.get()),
        )
        pc.modules.setItem(
            cn.mykodb.graft.computer.ComputerBlockEntity.FIRMWARE_SLOT,
            net.minecraft.world.item.ItemStack(ModItems.FIRMWARE.get()),
        )

        val tag = pc.saveWithFullMetadata(registries)

        // 换个干净方块实体读回
        level.setBlockAndUpdate(pos, ModBlocks.COMPUTER.get().defaultBlockState())
        val reloaded = assertBlockEntity<ComputerBlockEntity>(level, pos)
        reloaded.loadWithComponents(
            net.minecraft.world.level.storage.TagValueInput.create(
                net.minecraft.util.ProblemReporter.DISCARDING, registries, tag,
            ),
        )

        helper.assertTrue(
            reloaded.modules.getItem(0).item === ModItems.CPU_U1.get(),
            "槽 0 应是 CPU，实际 ${reloaded.modules.getItem(0)}",
        )
        helper.assertTrue(
            reloaded.modules.getItem(1).item === ModItems.RAM.get(),
            "槽 1 应是 RAM，实际 ${reloaded.modules.getItem(1)}",
        )
        for (empty in 2..4) {
            helper.assertTrue(
                reloaded.modules.getItem(empty).isEmpty,
                "槽 $empty 应该还是空的，实际 ${reloaded.modules.getItem(empty)}",
            )
        }
        helper.assertTrue(
            reloaded.modules.getItem(ComputerBlockEntity.DRIVE_SLOT).item is cn.mykodb.graft.computer.drive.DriveItem,
            "硬盘应该还在 ${ComputerBlockEntity.DRIVE_SLOT} 号槽，实际 ${reloaded.modules.getItem(ComputerBlockEntity.DRIVE_SLOT)}",
        )
        helper.assertTrue(
            reloaded.modules.getItem(ComputerBlockEntity.FIRMWARE_SLOT).item is cn.mykodb.graft.computer.firmware.FirmwareItem,
            "固件应该还在 ${ComputerBlockEntity.FIRMWARE_SLOT} 号槽，实际 ${reloaded.modules.getItem(ComputerBlockEntity.FIRMWARE_SLOT)}",
        )
        helper.succeed()
    }
    /**
     * 硬盘库同样要按槽位号存档：8 个槽，只在 0/3/7 放盘、中间留空，
     * 存档往返后必须还在 0/3/7（旧实现会把盘压到 0/1/2）。
     */
    private fun driveBankSlotsSurviveReload(helper: GameTestHelper) {
        val level = helper.level
        val registries = level.registryAccess()
        val pos = helper.absolutePos(BlockPos(4, 5, 0))
        level.setBlockAndUpdate(pos, ModBlocks.DRIVE_BANK.get().defaultBlockState())
        val bank = assertBlockEntity<cn.mykodb.graft.computer.drive.DriveBankBlockEntity>(level, pos)

        val used = listOf(0, 3, 7)
        for (slot in used) {
            bank.drives.setItem(slot, net.minecraft.world.item.ItemStack(ModItems.DRIVE.get()))
        }

        val tag = bank.saveWithFullMetadata(registries)

        level.setBlockAndUpdate(pos, ModBlocks.DRIVE_BANK.get().defaultBlockState())
        val reloaded = assertBlockEntity<cn.mykodb.graft.computer.drive.DriveBankBlockEntity>(level, pos)
        reloaded.loadWithComponents(
            net.minecraft.world.level.storage.TagValueInput.create(
                net.minecraft.util.ProblemReporter.DISCARDING, registries, tag,
            ),
        )

        for (slot in 0 until cn.mykodb.graft.computer.drive.DriveBankBlockEntity.SLOTS) {
            val stack = reloaded.drives.getItem(slot)
            if (slot in used) {
                helper.assertTrue(
                    stack.item is cn.mykodb.graft.computer.drive.DriveItem,
                    "槽 $slot 的盘没了，实际 $stack",
                )
            } else {
                helper.assertTrue(stack.isEmpty, "槽 $slot 应该是空的，实际 $stack")
            }
        }
        helper.succeed()
    }
}
