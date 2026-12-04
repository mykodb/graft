package cn.mykodb.graft.computer.wireless

import cn.mykodb.graft.computer.device.DeviceIds
import cn.mykodb.graft.computer.perm.Ownership
import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * 无线相关的纯逻辑（不加载 Minecraft 注册表、不需要世界）。
 *
 * 世界里的行为（方块实体、批准流程）靠 apiprobe 和 GameTest 覆盖；
 * 这里守的是"地址、归属、界面下发格式"这类最容易悄悄写错的东西。
 */
class WirelessLogicTest {

    // ------------------------------------------------------------ 设备地址

    @Test
    fun `设备地址由 UUID 决定且稳定`() {
        val uuid = UUID.fromString("6f1a3c2e-1111-4222-8333-444455556666")
        val a = DeviceIds.of("lamp", uuid)
        val b = DeviceIds.of("lamp", UUID.fromString("6f1a3c2e-1111-4222-8333-444455556666"))
        assertEquals(a, b, "同一 UUID 必须得到同一地址（存档重进不能变）")
        assertTrue(a.startsWith("lamp@"))
        val hash = a.substringAfter('@')
        assertTrue(hash.length in 1..13, "base36 编码最多 13 字符，实际 $hash")
        assertFalse(hash.contains('-'), "不能出现符号：$hash")
    }

    @Test
    fun `不同类型或不同 UUID 的地址不同`() {
        val uuid = UUID.randomUUID()
        val other = UUID.randomUUID()
        assertNotEquals(DeviceIds.of("lamp", uuid), DeviceIds.of("ap", uuid))
        assertNotEquals(DeviceIds.of("lamp", uuid), DeviceIds.of("lamp", other))
    }

    // ------------------------------------------------------------ 归属

    @Test
    fun `公开设备谁都能开，私有设备只有主人能开`() {
        val owner = UUID.randomUUID()
        val stranger = UUID.randomUUID()

        val public = Ownership(owner, isPublic = true)
        assertTrue(public.canOpen(stranger), "公开设备别人也能打开配置界面")
        assertTrue(public.canWrite(stranger), "公开设备别人也能写")

        val private = Ownership(owner, isPublic = false)
        assertTrue(private.canOpen(owner))
        assertFalse(private.canOpen(stranger))
        assertFalse(private.canWrite(stranger))
    }

    @Test
    fun `切换公开私有只翻转标记，不动主人`() {
        val owner = UUID.randomUUID()
        val flipped = Ownership(owner, isPublic = true).toggled()
        assertFalse(flipped.isPublic)
        assertEquals(owner, flipped.owner)
        assertTrue(Ownership.PUBLIC.canOpen(UUID.randomUUID()), "无主设备默认公开")
    }

    // ------------------------------------------------------------ 界面下发

    @Test
    fun `AP 界面状态能原样往返`() {
        val view = WirelessApView(
            autoApprove = true,
            allowRead = false,
            allowWrite = true,
            allowStorage = true,
            maxClients = 16,
            clients = 3,
            canConfigure = false,
            pending = listOf(
                WirelessApView.Entry("11111111-1111-1111-1111-111111111111", "secret", 40),
                WirelessApView.Entry("22222222-2222-2222-2222-222222222222", "", 0),
            ),
        )
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        view.write(buffer)
        assertEquals(view, WirelessApView.read(buffer))
        assertEquals(0, buffer.readableBytes(), "写完应该正好读完，不能有多余字节")
        buffer.release()
    }

    @Test
    fun `空的待批准列表也能往返`() {
        val view = WirelessApView(
            autoApprove = false, allowRead = true, allowWrite = true, allowStorage = false,
            maxClients = 8, clients = 0, canConfigure = true, pending = emptyList(),
        )
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        view.write(buffer)
        assertEquals(view, WirelessApView.read(buffer))
        buffer.release()
    }
}
