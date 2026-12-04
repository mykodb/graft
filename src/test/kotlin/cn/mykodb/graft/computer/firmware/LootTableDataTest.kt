package cn.mykodb.graft.computer.firmware

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 战利品表的静态校验：JSON 能解析、引用的固件内容合法、引用的 ROM 程序真的存在。
 *
 * 这些文件是数据包，写错了只会在服务端日志里刷错误——用测试挡在构建期。
 */
class LootTableDataTest {

    private fun read(path: String): String =
        javaClass.classLoader.getResourceAsStream(path)?.bufferedReader()?.use { it.readText() }
            ?: error("资源缺失：$path")

    /** 校验一张宝箱表：必须是 chest 表、roll 出带内容的固件、ROM 引用真实存在。 */
    private fun checkChestTable(path: String, expectShell: Boolean) {
        val json = JsonParser.parseString(read(path)).asJsonObject
        assertEquals("minecraft:chest", json.get("type").asString, path)

        val entry = json.getAsJsonArray("pools").first().asJsonObject
            .getAsJsonArray("entries").first().asJsonObject
        assertEquals("graft:firmware", entry.get("name").asString, path)

        val fn = entry.getAsJsonArray("functions").first().asJsonObject
        assertEquals("minecraft:set_components", fn.get("function").asString, path)
        val encoded = fn.getAsJsonObject("components").get("graft:firmware").asString

        val content = FirmwareContent.decode(encoded) ?: error("$path 固件内容解码失败")
        assertNotNull(content.entry("init.lua"), "$path 必须有 init.lua")
        if (expectShell) {
            assertNotNull(content.entry("gsh.lua"), "$path 应该有 gsh.lua")
            assertNotNull(content.entry("edit.lua"), "$path 应该有 edit.lua")
        } else {
            assertTrue(content.entry("gsh.lua") == null, "$path 不该有 gsh.lua")
        }
        for (item in content.entries) {
            if (item is FirmwareContent.Entry.Builtin) {
                assertNotNull(FirmwareRom.readById(item.id), "$path 引用了不存在的 ROM 程序：${item.id}")
            }
        }
    }

    @Test
    fun `基础固件表`() = checkChestTable("data/graft/loot_table/chests/firmware_basic.json", expectShell = false)

    @Test
    fun `标准固件表`() = checkChestTable("data/graft/loot_table/chests/firmware_standard.json", expectShell = true)

    @Test
    fun `战利品修饰器按稀有度挂到宝箱`() {
        data class Mod(val file: String, val chance: Double, val tables: List<String>, val table: String)

        val mods = listOf(
            Mod("firmware_common.json", 0.08, listOf("minecraft:chests/simple_dungeon", "minecraft:chests/abandoned_mineshaft"), "graft:chests/firmware_basic"),
            Mod("firmware_uncommon.json", 0.12, listOf("minecraft:chests/pillager_outpost", "minecraft:chests/village/village_toolsmith"), "graft:chests/firmware_standard"),
            // 府邸与图书馆同级（稀有）；远古城市单独更稀有
            Mod("firmware_rare.json", 0.15, listOf("minecraft:chests/stronghold_library", "minecraft:chests/woodland_mansion"), "graft:chests/firmware_standard"),
            Mod("firmware_ancient.json", 0.15, listOf("minecraft:chests/ancient_city"), "graft:chests/firmware_standard"),
        )

        for (mod in mods) {
            val json = JsonParser.parseString(read("data/graft/loot_modifiers/${mod.file}")).asJsonObject
            assertEquals("neoforge:add_table", json.get("type").asString, mod.file)
            assertEquals(mod.table, json.get("table").asString, mod.file)

            val conditions = json.getAsJsonArray("conditions")
            val chance = conditions.first { it.asJsonObject.get("condition").asString == "minecraft:random_chance" }
                .asJsonObject.get("chance").asDouble
            assertEquals(mod.chance, chance, 1e-9, "${mod.file} 概率不对")

            val terms = conditions.first { it.asJsonObject.get("condition").asString == "minecraft:any_of" }
                .asJsonObject.getAsJsonArray("terms")
            val ids = terms.map { it.asJsonObject.get("loot_table_id").asString }.toSet()
            assertEquals(mod.tables.toSet(), ids, "${mod.file} 挂的箱子不对")
            terms.forEach {
                assertEquals("neoforge:loot_table_id", it.asJsonObject.get("condition").asString)
            }
        }
    }
}
