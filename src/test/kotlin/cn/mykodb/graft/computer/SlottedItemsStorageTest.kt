package cn.mykodb.graft.computer

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 规范守卫：定长物品槽的存档必须走 [SlottedItems]。
 *
 * 背景：电脑模块槽曾经"存盘跳空槽、读档按顺序回填"，中间有空槽时后面的物品
 * 整体前移，玩家看到的是"重启后硬盘/固件跑到别的槽"。硬盘库后来写了同一个 bug。
 * 光修不够——新容器照抄旧写法会再犯，所以这里扫源码把它钉死。
 *
 * 只做文本扫描，不依赖编译产物。
 */
class SlottedItemsStorageTest {

    /**
     * 项目根。`runGameTestServer`/JUnit 的工作目录都在 `build/` 下，
     * 所以从工作目录往上找第一个真有 `src/main/kotlin` 的目录。
     */
    private val projectRoot: File = run {
        val start = File(System.getProperty("user.dir"))
        generateSequence(start) { it.parentFile }
            .firstOrNull { File(it, "src/main/kotlin").isDirectory }
            ?: generateSequence(start) { it.parentFile }
                .firstOrNull { File(it, "src").isDirectory }
            ?: start
    }

    private val sources = File(projectRoot, "src/main/kotlin")

    /** 所有 .kt 源码，排除工具自身（它就是被允许写这套 NBT 的地方）。 */
    private fun kotlinFiles(): List<File> =
        sources.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { !it.name.endsWith("SlottedItems.kt") }
            .toList()

    @Test
    fun `没有手写的跳空槽存档`() {
        assertTrue(sources.isDirectory, "找不到源码目录 ${sources.absolutePath}")

        // 典型错法：遍历容器、跳过 air、把剩下的塞进列表 / 写进 ValueOutput
        val offenders = mutableListOf<String>()
        for (file in kotlinFiles()) {
            val code = file.readText()
            val lines = code.lines()
            lines.forEachIndexed { index, line ->
                if (!line.contains("isEmpty")) return@forEachIndexed
                // 同一条语句里既有 isEmpty 判断、又在往物品列表里加
                val next = lines.getOrNull(index + 1).orEmpty()
                val stmt = line + " " + next
                if (line.contains(".isEmpty") &&
                    (stmt.contains("list.add(") || stmt.contains(".add(item)") || stmt.contains(".add(it)"))
                ) {
                    offenders.add("${file.path}:${index + 1}: ${line.trim()}")
                }
            }
        }
        assertTrue(
            offenders.isEmpty(),
            "定长槽存档请改用 SlottedItems.write/writeRaw，别手写“跳空槽再按顺序读”：\n" +
                offenders.joinToString("\n"),
        )
    }

    @Test
    fun `没有按顺序回填的读档`() {
        assertTrue(sources.isDirectory, "找不到源码目录 ${sources.absolutePath}")
        val offenders = mutableListOf<String>()
        for (file in kotlinFiles()) {
            val lines = file.readText().lines()
            lines.forEachIndexed { index, line ->
                // index++ 直接当槽位号喂给 setItem，是“顺序回填”的指纹
                if (line.contains("setItem(index++") || line.contains("setItem(_i++") ||
                    line.contains("setItem(i++, ")
                ) {
                    offenders.add("${file.path}:${index + 1}: ${line.trim()}")
                }
            }
        }
        assertTrue(
            offenders.isEmpty(),
            "定长槽读档请用 SlottedItems.load/readRaw，别按顺序回填：\n" + offenders.joinToString("\n"),
        )
    }

    @Test
    fun `已知容器都进了白名单式覆盖`() {
        // 记录必须用工具的两个容器；将来加新容器时把名字加在这里，
        // 上面的扫描会自动覆盖它。
        val mustUse = listOf(
            "src/main/kotlin/cn/mykodb/graft/computer/ComputerBlockEntity.kt" to "modules",
            "src/main/kotlin/cn/mykodb/graft/computer/drive/DriveBankBlockEntity.kt" to "drives",
        )
        for ((path, key) in mustUse) {
            val code = File(projectRoot, path).readText()
            assertTrue(
                code.contains("SlottedItems.write(") && code.contains("\"$key\""),
                "$path 的 $key 槽应该走 SlottedItems",
            )
        }
    }
}