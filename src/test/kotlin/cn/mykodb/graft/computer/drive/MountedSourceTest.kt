package cn.mykodb.graft.computer.drive

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * 挂载文件系统 + shell cwd 的一致性测试。
 *
 * 核心不变量：shell 的 `cwd`（相对路径）必须和 `fs` 的挂载树（绝对路径）是
 * 同一个文件系统——`cd` 进挂载点、在挂载点里跑相对路径，都要能命中那条盘。
 */
class MountedSourceTest {

    /** 内存里的 FsProvider：记录的是相对挂载点的路径。 */
    private class Mem(live: Map<String, String>) : FsProvider {
        val files = live.toMutableMap()
        override val alive: Boolean = true
        override fun list(relative: String): List<String> {
            val prefix = if (relative.isEmpty()) "" else relative.trim('/') + "/"
            return files.keys.mapNotNull { file ->
                val trimmed = file.trimStart('/')
                if (!trimmed.startsWith(prefix)) null
                else {
                    val rest = trimmed.removePrefix(prefix)
                    if (rest.isEmpty()) null
                    else if (rest.contains('/')) rest.substringBefore('/') + "/" else rest
                }
            }.distinct().sorted()
        }
        override fun read(relative: String): String? = files[relative]
        override fun write(relative: String, content: String): WriteResult {
            files[relative] = content
            return WriteResult.OK
        }
        override fun delete(relative: String): Boolean = files.remove(relative) != null
        override fun usage(): DriveUsage? = DriveUsage(0, files.values.sumOf { it.length }, Int.MAX_VALUE)
    }

    // 系统盘挂 /，一个网盘挂 /mnt/bank
    private fun mounted(
        root: Mem = Mem(mapOf("init.lua" to "boot", "lib/util.lua" to "util")),
        bank: Mem = Mem(mapOf("prog.lua" to "bankprog")),
    ): MountedSource = MountedSource(
        listOf(
            Mount("/", root),
            Mount("/mnt/bank", bank),
        ),
    )

    @Test
    fun `绝对路径按最长前缀落到正确的挂载点`() {
        val fs = mounted()
        assertEquals("boot", fs.read("/init.lua"))
        assertEquals("bankprog", fs.read("/mnt/bank/prog.lua"))
        assertNull(fs.read("/mnt/bank/init.lua"), "不同盘不该互相串")
    }

    @Test
    fun `相对路径从挂载根解析`() {
        val fs = mounted()
        // MountedSource 约定：相对路径按根处理
        assertEquals("util", fs.read("lib/util.lua"))
        assertNull(fs.read("prog.lua"), "相对路径默认落在系统盘，不落在挂载点")
    }

    @Test
    fun `根目录并集列出系统盘内容与各挂载点目录`() {
        val fs = mounted()
        // 目录统一带 / 后缀；根 = 系统盘文件 + 各挂载点目录名
        assertEquals(listOf("init.lua", "lib/", "mnt/"), fs.list("/"))
        // 中间挂载点层级只看其下挂载点
        assertEquals(listOf("bank/"), fs.list("/mnt"))
        assertEquals(listOf("prog.lua"), fs.list("/mnt/bank"))
    }

    @Test
    fun `支持 点和点点 规范化`() {
        val fs = mounted()
        // 挂载树的 normalize 处理 `..` / `.`
        assertEquals("util", fs.read("/lib/../lib/util.lua"))
        assertEquals("util", fs.read("/./lib/util.lua"))
    }
}