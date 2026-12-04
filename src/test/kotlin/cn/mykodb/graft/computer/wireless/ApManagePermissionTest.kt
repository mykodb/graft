package cn.mykodb.graft.computer.wireless

import cn.mykodb.graft.computer.LuaSandbox
import cn.mykodb.graft.computer.LuaSystemApi
import cn.mykodb.graft.computer.device.DeviceSnapshot
import cn.mykodb.graft.computer.device.DeviceView
import cn.mykodb.graft.computer.perm.Ownership
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.luaj.vm2.LuaValue

/**
 * AP 管理权限（approve/deny/kick）：
 *  - LuaSystemApi 的脚本面只暴露"本机网络（grant==null）"的 AP 管理口子，
 *    无线拿到的远端视图不给（否则能链式跳网）——这层是"对外限制"的结构边界。
 *  - 真正的归属门在宿主 onApAction 里，判定与 Ownership.canWrite 完全一致：
 *    私有=仅主人，公开=内网共享操作者。
 */
class ApManagePermissionTest {

    private val apId = "ap@owner"
    private val actor = java.util.UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val stranger = java.util.UUID.fromString("22222222-2222-2222-2222-222222222222")

    /** 搭一个带 AP 本地视图的沙箱，记录 apAction 调用。 */
    private fun sandbox(
        apView: DeviceView,
        granted: WirelessGrant?,
    ): Triple<LuaSandbox, MutableList<String>, MutableList<String>> {
        val lines = mutableListOf<String>()
        val spy = mutableListOf<String>()
        lateinit var box: LuaSandbox
        val api = LuaSystemApi(
            snapshot = { DeviceSnapshot(devices = listOf(apView)) },
            queue = { it() },
            onHandler = { _, _, _ -> },
            capabilities = { setOf("net") },
            wirelessGrant = { granted },
            wirelessDevices = { if (granted != null) listOf(apView) else emptyList() },
            wirelessDevice = { id -> if (granted != null && id == apView.id) apView else null },
            apRequests = { listOf(mapOf("client" to "none", "payload" to "x", "age" to 0)) },
            apAction = { id, action, client -> spy.add("$id::$action::$client"); true },
        )
        box = LuaSandbox(sink = { lines.add(it) }, installApi = api::install)
        return Triple(box, lines, spy)
    }

    @Test
    fun `本机 AP 视图开放 approve deny kick 并路由到宿主 apAction`() {
        val apView = DeviceView(apId, "ap", mapOf("open" to true))
        val (box, _, spy) = sandbox(apView, granted = null)

        val err = box.run("""
            local aps = sys.device.all("ap")
            assert(#aps >= 1, "本机应看到 AP")
            local ap = aps[1]
            assert(ap.approve ~= nil, "本地 AP 视图应有 approve")
            assert(ap.deny ~= nil, "本地 AP 视图应有 deny")
            assert(ap.kick ~= nil, "本地 AP 视图应有 kick")
            ap.approve("clientX")
        """.trimIndent())

        assertNull(err, "本地 AP 管理脚本应无错误，实际：$err")
        assertEquals(1, spy.size, "approve 应路由到宿主 apAction")
        assertEquals("$apId::approve::clientX", spy.first())
    }

    @Test
    fun `无线远端 AP 视图不开放管理口子（对外限制）`() {
        val apView = DeviceView(apId, "ap", mapOf("open" to true))
        val (box, _, spy) = sandbox(apView, granted = WirelessGrant(apId, read = true, write = true, storage = true))

        // 无线会话下 wirelness.device(id) 拿的是远端视图；批准口子被 grant==null 挡住
        val err = box.run("""
            local ap = sys.wireless.device("$apId")
            assert(ap ~= nil, "无线会话语境应能看到 AP")
            assert(ap.approve == nil, "远端 AP 视图不得暴露 approve")
            assert(ap.deny == nil, "远端 AP 视图不得暴露 deny")
            assert(ap.kick == nil, "远端 AP 视图不得暴露 kick")
        """.trimIndent())

        assertNull(err, "远端视图断言应通过，实际：$err")
        assertTrue(spy.isEmpty(), "远端视图绝不该触发 apAction")
    }

    @Test
    fun `AP 管理归属门与 Ownership canWrite 语义一致`() {
        // host onApAction 里正是 `ap.ownership.canWrite(currentActor())`。
        // 落地语义：私有=仅主人，公开=内网共享操作者。
        val publicAp = Ownership(actor, isPublic = true)
        val privateAp = Ownership(actor, isPublic = false)

        assertTrue(publicAp.canWrite(stranger), "公开 AP 应对同网陌生操作者放行管理")
        assertTrue(publicAp.canWrite(actor), "公开 AP 主人当然能管")
        assertTrue(publicAp.canWrite(null), "公开 AP 对无操作者放行")

        assertTrue(privateAp.canWrite(actor), "私有 AP 主人能管")
        assertFalse(privateAp.canWrite(stranger), "私有 AP 陌生操作者不得管理")
        assertFalse(privateAp.canWrite(null), "私有 AP 无人操作场景不得管理")
    }
}