package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.device.Device
import cn.mykodb.graft.computer.device.DeviceRegistry
import cn.mykodb.graft.computer.device.DeviceSnapshot
import cn.mykodb.graft.computer.device.DeviceView
import cn.mykodb.graft.computer.drive.ScriptSource
import cn.mykodb.graft.computer.perm.Ownership
import cn.mykodb.graft.computer.scheduler.LuaScheduler
import cn.mykodb.graft.computer.scheduler.SchedulerConfig
import cn.mykodb.graft.computer.scheduler.SlotState
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * β2 的归属主体分辨：同一台公开机，交互段（玩家输入的 input/key）用「操作者」身份，
 * 常驻段（frame / everyTicks / 事件）用「机器主人」身份。
 *
 * 场景：一台公开机的脚本，向"仅主人可写"的灯发写命令。
 *  - 程序在 frame（常驻）里写 → 身份是主人 → 私有设备放行；
 *  - 程序在 input 事件（玩家敲字触发）里写 → 身份是操作者（陌生人）→ 私有设备拒绝；
 *  - 但如果操作者恰好是主人本人 → 放行。
 */
class ActorResolutionTest {

    private val owner = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val stranger = UUID.fromString("00000000-0000-0000-0000-000000000002")

    private class FakeSource(private val files: Map<String, String>) : ScriptSource {
        override fun read(path: String): String? = files[path]
        override fun list(): List<String> = files.keys.toList()
    }

    /** 一台"仅主人可写"的灯。unit 测试里不做过"够得着"网络判定，只看归属。 */
    private class PrivateLamp(private val own: Ownership) : Device {
        override val deviceId: String = "lamp@private"
        override val deviceType: String = "lamp"
        override val ownership: Ownership = own
        override fun snapshot(): Map<String, Any> = mapOf("on" to false)
        override fun apply(key: String, value: Any): Boolean = true
    }

    private fun awaitSettled(scheduler: LuaScheduler, timeoutMs: Long = 3000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (scheduler.stats().none { it.state == SlotState.RUNNING }) return
            Thread.sleep(5)
        }
        fail<Unit>("调度器在 ${timeoutMs}ms 内没有稳定下来")
    }

    private fun bootTask(
        lamp: PrivateLamp,
        script: String,
    ): Triple<LuaScheduler, UUID, LuaComputerTask> {
        DeviceRegistry.register(Level.OVERWORLD, BlockPos.ZERO, lamp)
        val id = UUID.randomUUID()
        val task = LuaComputerTask(
            "actor-resolve",
            FakeSource(mapOf("init.lua" to script)),
        ).apply {
            capabilities = setOf("drive", "net")
            firmware = cn.mykodb.graft.computer.firmware.FirmwareView.default()
            deviceSnapshot = DeviceSnapshot(
                devices = listOf(DeviceView(lamp.deviceId, lamp.deviceType, lamp.snapshot())),
            )
        }
        val scheduler = LuaScheduler(SchedulerConfig(poolSize = 1, perComputerMs = 200, globalMsPerTick = 500))
        scheduler.register(id, task)
        scheduler.post(id, "boot")
        scheduler.onServerTick()
        awaitSettled(scheduler)
        return Triple(scheduler, id, task)
    }

    @Test
    fun `常驻 frame 用主人身份，写私人设备放行`() {
        val (scheduler, id, task) = bootTask(
            PrivateLamp(Ownership(owner, isPublic = false)),
            """
                sys.event.on("frame", function()
                  local lamp = sys.device.get("lamp@private")
                  if lamp == nil then print("FRAME no-device") return end
                  local ok = lamp.on()
                  print("FRAME " .. tostring(ok))
                end)
            """.trimIndent(),
        )
        // 常驻身份 = 机器主人；操作者身份刻意设为陌生人，验证 frame 用的是主人。
        task.actorOwner = stranger
        task.ownerActor = owner
        scheduler.post(id, "frame")
        scheduler.onServerTick()
        awaitSettled(scheduler)
        assertTrue(
            task.outputText().contains("FRAME true"),
            "常驻 frame 应放行主人私有设备：${task.outputText()}",
        )
        DeviceRegistry.unregister(Level.OVERWORLD, BlockPos.ZERO)
    }

    @Test
    fun `交互 input 用操作者身份，陌生人触发时写私人设备被拒`() {
        val (scheduler, id, task) = bootTask(
            PrivateLamp(Ownership(owner, isPublic = false)),
            """
                sys.event.on("input", function()
                  local lamp = sys.device.get("lamp@private")
                  if lamp == nil then print("INPUT no-device") return end
                  local ok = lamp.on()
                  print("INPUT " .. tostring(ok))
                end)
            """.trimIndent(),
        )
        task.actorOwner = stranger
        task.ownerActor = owner
        task.feedInput("hello")
        // 真实集成里 BE 的 feedInput 会顺便 post 一次唤醒；unit 测试里补齐这一步。
        scheduler.post(id, "input")
        scheduler.onServerTick()
        awaitSettled(scheduler)
        assertTrue(
            task.outputText().contains("INPUT false"),
            "交互段应拒绝操作者(陌生人)写主人私有设备：${task.outputText()}",
        )
        DeviceRegistry.unregister(Level.OVERWORLD, BlockPos.ZERO)
    }

    @Test
    fun `交互 input 且操作者=主人时写私人设备放行`() {
        val (scheduler, id, task) = bootTask(
            PrivateLamp(Ownership(owner, isPublic = false)),
            """
                sys.event.on("input", function()
                  local lamp = sys.device.get("lamp@private")
                  if lamp == nil then print("INPUT no-device") return end
                  local ok = lamp.on()
                  print("INPUT " .. tostring(ok))
                end)
            """.trimIndent(),
        )
        task.actorOwner = owner
        task.ownerActor = owner
        task.feedInput("hello")
        scheduler.post(id, "input")
        scheduler.onServerTick()
        awaitSettled(scheduler)
        assertTrue(
            task.outputText().contains("INPUT true"),
            "操作者=主人时写私人设备应放行：${task.outputText()}",
        )
        DeviceRegistry.unregister(Level.OVERWORLD, BlockPos.ZERO)
    }
}