package cn.mykodb.graft.computer.firmware

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * 固件仓库：内容寻址、去重、缺失即"内容损坏"、不做 GC。
 */
class FirmwareRepositoryTest {

    @TempDir
    lateinit var dir: Path

    private fun repo(): FirmwareRepository = FirmwareRepository(dir).also { it.init() }

    @Test
    fun `存进去能原样读出来，哈希稳定`() {
        val repo = repo()
        val src = "print('hello')\n"
        val hash = repo.put(src)
        assertNotNull(hash)
        assertEquals(32, hash!!.length, "哈希是 32 位 hex")
        assertEquals(src, repo.read(hash))
        assertEquals(hash, repo.put(src), "同样内容应得到同一个哈希")
    }

    @Test
    fun `相同内容只存一份`() {
        val repo = repo()
        repo.put("a = 1")
        repo.put("a = 1")
        repo.put("a = 2")
        assertEquals(2, repo.count())
    }

    @Test
    fun `缺失的 blob 返回 null（调用方按损坏处理）`() {
        val repo = repo()
        assertNull(repo.read("0000000000000000000000000000dead"))
    }

    @Test
    fun `超过单条上限拒绝`() {
        val repo = repo()
        val big = "x".repeat(FirmwareRepository.MAX_BLOB_BYTES + 1)
        assertNull(repo.put(big))
    }

    @Test
    fun `固件内容能编码解码，同名覆盖`() {
        val content = FirmwareContent()
            .with(FirmwareContent.Entry.Builtin("gsh.lua", "graft:gsh"))
            .with(FirmwareContent.Entry.Literal("mysh.lua", "abcdef0123456789"))
            .with(FirmwareContent.Entry.Literal("mysh.lua", "fedcba9876543210"))

        assertEquals(2, content.entries.size, "同名条目应被覆盖")
        val encoded = content.encode()
        val decoded = FirmwareContent.decode(encoded)
        assertNotNull(decoded)
        assertEquals(content, decoded)
        assertTrue(encoded.startsWith("GRAFT-FW 1"))
    }

    @Test
    fun `坏数据解码返回 null`() {
        assertNull(FirmwareContent.decode("BROKEN"))
        assertNull(FirmwareContent.decode("GRAFT-FW 99\n"))
    }
}
