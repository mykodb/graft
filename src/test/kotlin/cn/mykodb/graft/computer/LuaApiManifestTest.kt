package cn.mykodb.graft.computer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 接口清单扫描：冻结的程序在**加载期**就该把"引用了不存在的接口"报出来。
 */
class LuaApiManifestTest {

    @Test
    fun `存在的接口不报错`() {
        val src = """
            local lamps = sys.device.all("lamp")
            sys.power.energy()
            fs.write("a.lua", "x")
            term.write("hi")
            event.on("tick", function() end)
            local a, b = sys.wireless.find(32)
        """.trimIndent()
        assertEquals(emptyList<String>(), LuaApiManifest.scan(src))
    }

    @Test
    fun `被删或改名的接口会被抓出来`() {
        val src = """
            sys.device.foo()
            fs.readd("x")
            event.onn("tick", function() end)
            sys.wireless.list()
        """.trimIndent()
        assertEquals(listOf("sys.device.foo", "fs.readd", "event.onn"), LuaApiManifest.scan(src))
    }

    @Test
    fun `字符串和注释里的内容不算引用`() {
        val src = """
            -- sys.device.nope() 只是注释
            --[[
              fs.nope2()
            ]]
            print("sys.device.nope3() 只是字符串")
            local s = 'fs.nope4'
            print([[term.nope5 长字符串]])
            sys.device.list()
        """.trimIndent()
        assertEquals(emptyList<String>(), LuaApiManifest.scan(src))
    }

    @Test
    fun `二级成员也检查`() {
        // sys.has 是叶子函数，挂在它下面的名字一定是错的
        assertEquals(listOf("sys.has.foo"), LuaApiManifest.scan("sys.has.foo()"))
        assertNull(LuaApiManifest.firstProblem("sys.event.on('tick', fn)"))
    }

    @Test
    fun `内置 lua 示例全部只引用现有接口`() {
        // 这些是随模组发行的示例/演示/库，必须跟当前接口一致
        val files = listOf(
            "data/graft/graft/examples/sound_demo.lua",
        )
        val problems = files.mapNotNull { path ->
            val text = javaClass.classLoader.getResourceAsStream(path)?.bufferedReader()?.use { it.readText() }
                ?: return@mapNotNull "$path: 资源缺失"
            LuaApiManifest.scan(text).takeIf { it.isNotEmpty() }?.let { "$path: $it" }
        }
        assertTrue(problems.isEmpty(), "内置示例引用了不存在的接口：$problems")
    }
}
