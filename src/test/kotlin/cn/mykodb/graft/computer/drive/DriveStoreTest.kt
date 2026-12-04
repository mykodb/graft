package cn.mykodb.graft.computer.drive

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class DriveStoreTest {

    @TempDir
    lateinit var tempDir: Path

    private fun store() = DriveStore(tempDir.resolve("graft/drives"))

    private fun newDrive(store: DriveStore, tier: DriveTier = DriveTier.K16): UUID {
        val id = UUID.randomUUID()
        store.create(id)
        return id
    }

    @Test
    fun `写入后能读回并计入前置占用`() {
        val store = store()
        val id = newDrive(store)

        assertEquals(WriteResult.OK, store.write(id, DriveTier.K16, "main.lua", "print('hi')"))
        assertEquals("print('hi')", store.read(id, "main.lua"))
        assertEquals(listOf("main.lua"), store.files(id))

        val usage = store.usage(id, DriveTier.K16)!!
        assertEquals(1, usage.files)
        assertEquals("print('hi')".toByteArray().size + DriveTier.K16.upfrontBytes, usage.usedBytes)
        assertEquals(DriveTier.K16.bytes, usage.capacityBytes)
    }

    @Test
    fun `超过容量会拒绝写入`() {
        val store = store()
        val id = newDrive(store)

        assertNull(store.read(id, "missing.lua"))
        assertEquals(WriteResult.OK, store.write(id, DriveTier.K16, "big.lua", "x".repeat(16_000)))
        assertEquals(WriteResult.DISK_FULL, store.write(id, DriveTier.K16, "more.lua", "y".repeat(1_000)))
        assertEquals(16_000, store.read(id, "big.lua")!!.length)
    }

    @Test
    fun `文件数上限是 63`() {
        val store = store()
        val id = newDrive(store, DriveTier.K64)

        for (i in 0 until 63) {
            assertEquals(WriteResult.OK, store.write(id, DriveTier.K16, "f$i.lua", "-- $i"))
        }
        assertEquals(WriteResult.TOO_MANY_FILES, store.write(id, DriveTier.K16, "overflow.lua", "-- no"))
    }

    @Test
    fun `拒绝路径穿越与非法路径`() {
        val store = store()
        val id = newDrive(store)

        assertEquals(WriteResult.BAD_PATH, store.write(id, DriveTier.K16, "../evil.lua", "x"))
        assertEquals(WriteResult.BAD_PATH, store.write(id, DriveTier.K16, "/etc/passwd.lua", "x"))
        assertEquals(WriteResult.BAD_PATH, store.write(id, DriveTier.K16, "a/../../b.lua", "x"))
        assertEquals(WriteResult.BAD_PATH, store.write(id, DriveTier.K16, "noext", "x"))
        assertNull(store.read(id, "../meta.json"))
    }

    @Test
    fun `格式化清空内容`() {
        val store = store()
        val id = newDrive(store)
        store.write(id, DriveTier.K16, "main.lua", "print(1)")
        store.write(id, DriveTier.K16, "lib/util.lua", "return {}")

        assertTrue(store.format(id))
        assertTrue(store.files(id).isEmpty())
    }

    @Test
    fun `删除文件后占用回落`() {
        val store = store()
        val id = newDrive(store)
        store.write(id, DriveTier.K16, "main.lua", "x".repeat(1000))
        val before = store.usage(id, DriveTier.K16)!!.usedBytes

        assertTrue(store.delete(id, "main.lua"))
        assertEquals(0, store.usage(id, DriveTier.K16)!!.files)
        assertTrue(before > store.usage(id, DriveTier.K16)!!.usedBytes)
        assertFalse(store.delete(id, "main.lua"))
    }

    @Test
    fun `空盘不占前置配额，写入后才计费`() {
        val store = store()
        val id = newDrive(store, DriveTier.M1)

        assertEquals(0, store.usage(id, DriveTier.K16)!!.usedBytes)
        assertEquals(8_192, DriveTier.M1.upfrontBytes)
        assertEquals(WriteResult.OK, store.write(id, DriveTier.K16, "main.lua", "print(1)"))
        assertEquals(DriveTier.K16.upfrontBytes + "print(1)".toByteArray().size, store.usage(id, DriveTier.K16)!!.usedBytes)
    }
}
