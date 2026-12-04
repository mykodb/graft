package cn.mykodb.graft.computer.firmware

import java.nio.file.Files
import java.nio.file.Path

/**
 * 一块固件的内容描述（存进固件物品的组件里）。
 *
 * 条目有两种：
 *  - `builtin`：出厂片段，只存 id，源码在模组 jar 里（随模组更新）；
 *  - `literal`：玩家代码，存 blob 引用（源码在 [FirmwareRepository] 里）。
 *
 * 所有条目都带 `name`（`/rom/<name>` 就是它的路径），重名 = 覆盖。
 * 序列化用极简的行格式，不引入额外依赖：
 *
 * ```
 * GRAFT-FW 1
 * E builtin gsh.lua graft:gsh
 * E literal mysh.lua 9f2c...
 * ```
 */
data class FirmwareContent(
    val entries: List<Entry> = emptyList(),
) {

    sealed interface Entry {
        val name: String

        /** 出厂片段：`id` 形如 `graft:gsh`。 */
        data class Builtin(override val name: String, val id: String) : Entry

        /** 玩家代码：`blob` 是内容哈希（见 [FirmwareRepository]）。 */
        data class Literal(override val name: String, val blob: String) : Entry
    }

    /** 按名字索引（重名覆盖由 [with] 保证）。 */
    fun entry(name: String): Entry? = entries.firstOrNull { it.name == name }

    /** 加入一个条目；同名条目被**覆盖**（架构规格 §五）。 */
    fun with(entry: Entry): FirmwareContent =
        copy(entries = entries.filterNot { it.name == entry.name } + entry)

    fun without(name: String): FirmwareContent = copy(entries = entries.filterNot { it.name == name })

    fun encode(): String = buildString {
        append("GRAFT-FW ").append(FORMAT).append('\n')
        for (e in entries) {
            when (e) {
                is Entry.Builtin -> append("E builtin ").append(e.name).append(' ').append(e.id).append('\n')
                is Entry.Literal -> append("E literal ").append(e.name).append(' ').append(e.blob).append('\n')
            }
        }
    }

    companion object {
        const val FORMAT = 1

        /** 解析失败返回 null（物品损坏时不要让机器崩）。 */
        fun decode(text: String): FirmwareContent? {
            val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.isEmpty()) return FirmwareContent()
            val head = lines.first().split(' ')
            if (head.size != 2 || head[0] != "GRAFT-FW" || head[1].toIntOrNull() != FORMAT) return null
            val entries = ArrayList<Entry>()
            for (line in lines.drop(1)) {
                val parts = line.split(' ')
                if (parts.size != 4 || parts[0] != "E") return null
                val name = parts[2]
                entries += when (parts[1]) {
                    "builtin" -> Entry.Builtin(name, parts[3])
                    "literal" -> Entry.Literal(name, parts[3])
                    else -> return null
                }
            }
            return FirmwareContent(entries)
        }
    }
}

/**
 * 全服固件仓库：`<存档>/graft/firmware/<hash>.lua`。
 *
 * - 按**内容寻址**：相同源码只存一份（天然去重、克隆零成本）；
 * - **不做垃圾回收**（架构规格 §五：孤儿 blob 不处理）；
 * - 不做总量上限（用户决定），但单条 blob 有上限防手滑。
 */
class FirmwareRepository(private val root: Path) {

    fun init() {
        Files.createDirectories(root)
    }

    companion object CompanionHolder {
        /** 全服共享的那一份（ServerStarted 时初始化）；纯测试可以直接 new。 */
        @Volatile
        var active: FirmwareRepository? = null
            private set

        /** 由模组在服务端启动时调：`<存档>/graft/firmware/`。 */
        fun initActive(server: net.minecraft.server.MinecraftServer) {
            val root = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("graft/firmware")
            active = FirmwareRepository(root).also { it.init() }
        }

        /** 单条源码上限（超过就是手滑/攻击）。 */
        const val MAX_BLOB_BYTES = 8 * 1024

        /** 128 位截断 SHA-256，32 个 hex 字符。 */
        fun hash(source: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(source.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.substring(0, 32)
        }
    }

    /** 存一段源码，返回它的内容哈希（已存在则直接复用）。 */
    fun put(source: String): String? {
        if (source.isEmpty()) return null
        if (source.toByteArray(Charsets.UTF_8).size > MAX_BLOB_BYTES) return null
        val hash = hash(source)
        val file = fileOf(hash)
        if (!Files.exists(file)) {
            val tmp = Files.createTempFile(root, "fw", ".tmp")
            Files.writeString(tmp, source, Charsets.UTF_8)
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        return hash
    }

    /** 读回源码；blob 不在（跨存档/被删）返回 null——调用方按"内容损坏"处理。 */
    fun read(hash: String): String? {
        val file = fileOf(hash)
        if (!Files.isRegularFile(file)) return null
        return runCatching { Files.readString(file, Charsets.UTF_8) }.getOrNull()
    }

    fun exists(hash: String): Boolean = Files.isRegularFile(fileOf(hash))

    /** 仓库里有多少份 blob（诊断用）。 */
    fun count(): Int = runCatching {
        Files.list(root).use { stream -> stream.filter { it.fileName.toString().endsWith(".lua") }.count().toInt() }
    }.getOrDefault(0)

    private fun fileOf(hash: String): Path = root.resolve("$hash.lua")
}