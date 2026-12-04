package cn.mykodb.graft.computer.drive

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.UUID

class DriveStoreRealPathTest {
    @Test
    fun `真实存档路径下写入 main lua`() {
        val root = Path.of("run/saves/docpreview3/graft/drives")
        if (!root.toFile().isDirectory) return
        val store = DriveStore(root)
        val ids = root.toFile().listFiles()?.filter { it.isDirectory }?.map { UUID.fromString(it.name) } ?: emptyList()
        for (id in ids) {
            val result = store.write(id, DriveTier.K16, "main.lua", "print('diag')")
            println("drive=$id result=$result diag=${store.diagnose(id, "main.lua")}")
            assertEquals(WriteResult.OK, result, "write failed for $id")
        }
    }
}
