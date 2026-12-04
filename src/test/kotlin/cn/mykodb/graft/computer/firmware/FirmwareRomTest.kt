package cn.mykodb.graft.computer.firmware

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 固件 ROM：随模组发行的只读程序，以及 `/rom` 的路径规则。
 */
class FirmwareRomTest {

    @Test
    fun `ROM 里至少有引导脚本`() {
        assertTrue("init.lua" in FirmwareRom.names, "ROM 必须有 init.lua")
        assertNotNull(FirmwareRom.read("init.lua"))
        assertNull(FirmwareRom.read("nope.lua"))
        assertFalse(FirmwareRom.contains("nope.lua"))
    }

    @Test
    fun `ROM 里的每个程序都能编译`() {
        val globals = org.luaj.vm2.Globals()
        org.luaj.vm2.compiler.LuaC.install(globals)
        for (name in FirmwareRom.names) {
            val text = FirmwareRom.read(name) ?: error("$name 读不出来")
            runCatching { globals.load(text, name) }
                .onFailure { error("ROM 程序 $name 有语法错误：${it.message}") }
        }
    }

    @Test
    fun `rom 路径规则`() {
        assertTrue(RomPaths.isRom("/rom"))
        assertTrue(RomPaths.isRom("/rom/init.lua"))
        assertTrue(RomPaths.isRom("rom/gsh.lua"), "不带前导斜杠也算")
        assertFalse(RomPaths.isRom("/init.lua"))
        assertFalse(RomPaths.isRom("/romx/a.lua"), "前缀必须整段匹配")
        assertEquals("init.lua", RomPaths.relative("/rom/init.lua"))
        assertEquals("", RomPaths.relative("/rom"))
        assertNull(RomPaths.relative("/romx"))
    }
}
