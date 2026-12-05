import cn.mykodb.graft.computer.LuaSystemApi
import cn.mykodb.graft.computer.device.DeviceSnapshot
import cn.mykodb.graft.computer.device.DeviceView
import cn.mykodb.graft.computer.wireless.WirelessGrant
import org.luaj.vm2.lib.jse.JsePlatform

/**
 * 无游戏环境下的 sys.wireless 探针（会话制）。
 *
 * 把 LuaSystemApi 装进一个裸 LuaJ 环境，用假的 AP / 设备视图跑一遍：
 * 扫描、开会话、会话内取设备、三档权限、无会话/未批准/无网卡的返回形状。
 */
fun main() {
    var grant: WirelessGrant? = WirelessGrant("ap@a", read = true, write = true, storage = false)
    var sessionOpen = false
    var sessionAp: String? = null
    var sessionDistance = 0

    val devices = listOf(
        DeviceView("lamp@b", "lamp", mapOf("on" to false)),
        DeviceView("drivebank@c", "drivebank", mapOf("drives" to emptyList<Any>())),
    )

    fun run(script: String, nets: Boolean = true): String {
        val globals = JsePlatform.standardGlobals()
        val api = LuaSystemApi(
            snapshot = { DeviceSnapshot() },
            queue = { it() },
            onHandler = { _, _, _ -> },
            wirelessFind = { distance ->
                listOf(mapOf("id" to "ap@a", "connected" to (grant != null), "distance" to distance))
            },
            wirelessOpen = { apId, distance ->
                when {
                    !nets -> "no net"
                    apId != "ap@a" -> "not connected"
                    distance != 0 && !cn.mykodb.graft.computer.wireless.WirelessSpec.isValidDistance(distance) ->
                        "bad distance"
                    else -> {
                        sessionOpen = true
                        sessionAp = apId
                        sessionDistance = distance
                        "ok"
                    }
                }
            },
            wirelessClose = { sessionOpen = false; sessionAp = null },
            wirelessGrant = { if (sessionOpen && sessionAp == "ap@a") grant else null },
            wirelessDevices = { if (sessionOpen) devices else emptyList() },
            wirelessDevice = { id -> if (sessionOpen) devices.firstOrNull { it.id == id } else null },
            wirelessCost = { d -> cn.mykodb.graft.computer.wireless.WirelessSpec.costPerTick(d) },
            runFile = { path, _ ->
                when (path) {
                    "bad.lua" -> null to "boom"
                    "code3.lua" -> 3 to null
                    else -> 0 to null
                }
            },
            dofileFile = { path ->
                when (path) {
                    "ok.lua" -> org.luaj.vm2.LuaValue.valueOf(42) to null
                    else -> null to "no such file: $path"
                }
            },
            actorOwner = { java.util.UUID.randomUUID() },
            capabilities = { if (nets) setOf("net") else emptySet() },
        )
        api.install(globals)
        return globals.load(script).call().tojstring()
    }

    val checks = listOf<Triple<String, Boolean, String>>(
        Triple(
            "scan",
            true,
            """
            local w = sys.wireless
            local aps = w.find(64)
            return string.format("%d/%s/%s", #aps, tostring(aps[1].id), tostring(aps[1].distance))
            """.trimIndent(),
        ),
        Triple(
            "open+list",
            true,
            """
            local w = sys.wireless
            local ok = w.open("ap@a", 64)
            local list = w.list()
            return string.format("%s/%d/%s", tostring(ok), #list, tostring(list[1].id))
            """.trimIndent(),
        ),
        Triple(
            "no session",
            true,
            """
            local w = sys.wireless
            local list, why = w.list()
            return string.format("%s/%s", tostring(list), tostring(why))
            """.trimIndent(),
        ),
        Triple(
            "close",
            true,
            """
            local w = sys.wireless
            w.open("ap@a", 32)
            local closed = w.close()
            local list, why = w.list()
            return string.format("%s/%s/%s", tostring(closed), tostring(list), tostring(why))
            """.trimIndent(),
        ),
        Triple(
            "bad distance",
            true,
            """
            local w = sys.wireless
            local ok, why = w.open("ap@a", 50)
            return string.format("%s/%s", tostring(ok), tostring(why))
            """.trimIndent(),
        ),
        Triple(
            "sys global",
            true,
            """
            local energy = sys.power.energy()
            local hasImport = import ~= nil
            return string.format("%s/%s", tostring(energy), tostring(hasImport))
            """.trimIndent(),
        ),
        Triple(
            "dofile",
            true,
            """
            local ok = dofile("ok.lua")
            local caught, why = pcall(dofile, "nope.lua")
            return string.format("%s/%s/%s", tostring(ok), tostring(caught), tostring(why ~= nil))
            """.trimIndent(),
        ),
        Triple(
            "run codes",
            true,
            """
            local code = run("prog.lua")
            local code3 = run("code3.lua")
            local bad, why = run("bad.lua")
            return string.format("%s/%s/%s/%s", tostring(code), tostring(code3), tostring(bad), tostring(why))
            """.trimIndent(),
        ),
        Triple(
            "cost",
            true,
            """
            local w = sys.wireless
            return string.format("%s/%s", tostring(w.cost(32)), tostring(w.cost(128)))
            """.trimIndent(),
        ),
        Triple(
            "no net",
            false,
            """
            local w = sys.wireless
            local ok, why = w.open("ap@a", 32)
            return string.format("%s/%s", tostring(ok), tostring(why))
            """.trimIndent(),
        ),
        Triple(
            "write deny",
            true,
            """
            local w = sys.wireless
            w.open("ap@a", 32)
            local lamp = w.device("lamp@b")
            local ok, why = lamp.on()
            return string.format("%s/%s", tostring(ok), tostring(why))
            """.trimIndent(),
        ),
        Triple(
            "storage deny",
            true,
            """
            local w = sys.wireless
            w.open("ap@a", 32)
            local bank = w.device("drivebank@c")
            local h, why = bank.get(0)
            return string.format("%s/%s", tostring(h), tostring(why))
            """.trimIndent(),
        ),
    )

    var failed = 0
    for ((name, nets, script) in checks) {
        sessionOpen = false
        sessionAp = null
        grant = when (name) {
            "write deny" -> WirelessGrant("ap@a", read = true, write = false, storage = true)
            "storage deny" -> WirelessGrant("ap@a", read = true, write = true, storage = false)
            else -> WirelessGrant("ap@a", read = true, write = true, storage = false)
        }
        val result = runCatching { run(script, nets) }.getOrElse { "EXCEPTION: $it" }
        println("%-14s -> %s".format(name, result))
        if (result.startsWith("EXCEPTION")) failed++
    }
    println("failed=$failed")
}
