package cn.mykodb.graft.computer.drive

import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * 硬盘档位。参考 AE2 的 `nk = 1024 × n` 字节，但从 16k 起。
 *
 * 计量规则（和 AE2 同构）：
 *  - 每个文件先占 [upfrontBytes] 的配额，再算实际字节；
 *  - 文件数上限 [maxFiles]；
 *  - 已用 = Σ文件字节 + 文件数 × 前置占用。
 */
enum class DriveTier(
    val bytes: Int,
    val maxFiles: Int = 63,
    val idleFePerTick: Float,
) {
    K16(16_384, 63, 1.5f),
    K64(65_536, 63, 2.0f),
    K256(262_144, 63, 2.5f),
    K512(524_288, 63, 3.0f),
    M1(1_048_576, 63, 3.5f),
    ;

    /** 每个文件的前置占用 = 总字节 / 128（AE2 的"类型占用"）。 */
    val upfrontBytes: Int get() = bytes / 128
}

data class DriveUsage(
    val files: Int,
    val usedBytes: Int,
    val capacityBytes: Int,
)

enum class WriteResult {
    OK, NO_DRIVE, BAD_PATH, DISK_FULL, TOO_MANY_FILES, READ_ONLY;

    /** 给脚本/日志看的简短原因。 */
    fun reason(): String = when (this) {
        OK -> "ok"
        NO_DRIVE -> "no drive"
        BAD_PATH -> "bad path"
        DISK_FULL -> "disk full"
        TOO_MANY_FILES -> "too many files"
        READ_ONLY -> "read-only"
    }
}

/**
 * 硬盘内容仓库：`<存档>/graft/drives/<uuid>/`。
 *
 * 只存服务端。物品/方块只带 uuid，客户端永远拿不到源码。
 * 所有操作按 [synchronized] 串行，脚本线程与编辑器线程不会互相踩。
 */
class DriveStore(private val root: Path) {


    init {
        Files.createDirectories(root)
    }

    fun driveDir(uuid: UUID): Path = root.resolve(uuid.toString())

    fun exists(uuid: UUID): Boolean = Files.isDirectory(driveDir(uuid))

    @Synchronized
    fun create(uuid: UUID) {
        val dir = driveDir(uuid)
        Files.createDirectories(dir)
        cleanupLegacyMeta(uuid)
    }

    /** 列出所有普通文件的相对路径（排序），供 ls / 编辑器使用。 */
    @Synchronized
    fun files(uuid: UUID): List<String> {
        val dir = driveDir(uuid)
        if (!Files.isDirectory(dir)) return emptyList()
        val out = ArrayList<String>()
        collect(dir, dir, out)
        out.sort()
        return out
    }

    @Synchronized
    fun read(uuid: UUID, relative: String): String? {
        val file = resolveAny(driveDir(uuid), relative) ?: return null
        if (!Files.isRegularFile(file)) return null
        return runCatching { Files.readString(file) }.getOrNull()
    }

    @Synchronized
    fun write(uuid: UUID, tier: DriveTier, relative: String, content: String): WriteResult {
        val dir = driveDir(uuid)
        if (!Files.isDirectory(dir)) return WriteResult.NO_DRIVE
        val file = resolveAny(dir, relative) ?: return WriteResult.BAD_PATH

        val textBytes = content.toByteArray(Charsets.UTF_8).size
        val oldSize = if (Files.isRegularFile(file)) Files.size(file).toInt() else 0
        val oldFiles = files(uuid).size
        val isNew = !Files.isRegularFile(file)

        val newFiles = oldFiles + if (isNew) 1 else 0
        if (newFiles > tier.maxFiles) return WriteResult.TOO_MANY_FILES

        val usage = usage(uuid, tier) ?: return WriteResult.NO_DRIVE
        val newUsed = usage.usedBytes - oldSize + textBytes + if (isNew) tier.upfrontBytes else 0
        if (newUsed > tier.bytes) return WriteResult.DISK_FULL

        Files.createDirectories(file.parent)
        Files.writeString(file, content)
        return WriteResult.OK
    }

    @Synchronized
    fun delete(uuid: UUID, relative: String): Boolean {
        val file = resolveAny(driveDir(uuid), relative) ?: return false
        if (!Files.isRegularFile(file)) return false
        runCatching { Files.delete(file) }
        pruneEmptyParents(file.parent, driveDir(uuid))
        return true
    }

    /** 清空内容目录。 */
    @Synchronized
    fun format(uuid: UUID): Boolean {
        val dir = driveDir(uuid)
        if (!Files.isDirectory(dir)) return false
        Files.list(dir).use { stream ->
            stream.forEach { path ->
                runCatching {
                    if (Files.isDirectory(path)) path.toFile().deleteRecursively() else Files.delete(path)
                }
            }
        }
        return true
    }

    @Synchronized
    fun usage(uuid: UUID, tier: DriveTier): DriveUsage? {
        if (!Files.isDirectory(driveDir(uuid))) return null
        val files = files(uuid)
        var used = 0
        for (relative in files) {
            val file = resolve(driveDir(uuid), relative) ?: continue
            used += runCatching { Files.size(file).toInt() }.getOrDefault(0)
        }
        used += files.size * tier.upfrontBytes
        return DriveUsage(files = files.size, usedBytes = used, capacityBytes = tier.bytes)
    }

    fun deleteDrive(uuid: UUID): Boolean {
        val dir = driveDir(uuid)
        if (!Files.isDirectory(dir)) return false
        return runCatching { dir.toFile().deleteRecursively() }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- 内部

    private fun collect(base: Path, current: Path, out: MutableList<String>) {
        Files.list(current).use { stream ->
            stream.forEach { path ->
                if (Files.isDirectory(path)) {
                    collect(base, path, out)
                } else if (path.fileName.toString() != "meta.json" && !path.fileName.toString().startsWith(".")) {
                    out.add(base.relativize(path).toString().replace('\\', '/'))
                }
            }
        }
    }

    private fun resolve(driveDir: Path, raw: String): Path? {
        val relative = raw.trim().removePrefix("\uFEFF")
        if (relative.isBlank() || relative.length > 200) return null
        if (relative.startsWith("/") || relative.contains("..")) return null
        if (!SAFE_PATH.matches(relative)) return null
        val resolved = driveDir.resolve(relative).normalize()
        if (!resolved.startsWith(driveDir) || resolved == driveDir) return null
        return resolved
    }

    /**
     * 解析路径；对"纯文件名"（无目录、无点、无特殊字符）走直接拼接的兜底。
     * 兜底同样安全：正则禁止 `/` 与 `..`。
     */
    private fun resolveAny(driveDir: Path, raw: String): Path? {
        if (raw.trim().removePrefix("\uFEFF") == "meta.json") return null
        return resolve(driveDir, raw)
            ?: raw.trim().removePrefix("\uFEFF").takeIf { SIMPLE_NAME.matches(it) }
                ?.let { driveDir.resolve(it) }
    }

    /** 诊断用：返回路径被接受的每一步结果。 */
    fun diagnose(driveId: UUID, raw: String): String {
        val dir = driveDir(driveId)
        val relative = raw.trim().removePrefix("\uFEFF")
        return "raw-len=${raw.length} rel-len=${relative.length} regex=${SAFE_PATH.matches(relative)} " +
            "simple=${SIMPLE_NAME.matches(relative)} codes=${raw.map { it.code }} " +
            "dir-exists=${java.nio.file.Files.isDirectory(dir)} dir='$dir'"
    }

    private fun pruneEmptyParents(dir: Path, stopAt: Path) {
        var current: Path? = dir
        while (current != null && current != stopAt && current.startsWith(stopAt)) {
            val empty = Files.list(current).use { !it.findAny().isPresent }
            if (!empty) return
            runCatching { Files.delete(current) }
            current = current.parent
        }
    }

    private fun cleanupLegacyMeta(uuid: UUID) {
        runCatching { Files.deleteIfExists(driveDir(uuid).resolve("meta.json")) }
    }

    private companion object {
        private val SAFE_PATH = Regex("[A-Za-z0-9_\\-./]+\\.lua")
        private val SIMPLE_NAME = Regex("[A-Za-z0-9_\\-]+\\.[A-Za-z0-9]+")
    }
}
