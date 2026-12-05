package cn.mykodb.graft.computer.drive

import java.util.UUID

/**
 * 挂载点：把一块盘挂到一个路径上。
 *
 * - 系统盘挂在 "/"
 * - 其余盘挂在 "/mnt/<名字>"
 */
data class Mount(
    val path: String,
    val provider: FsProvider,
)

/**
 * 多盘挂载文件系统：脚本看到的是一棵统一的路径树。
 *
 * 路径解析规则：
 *  - 绝对路径（以 / 开头）；相对路径按根处理
 *  - 取**最长匹配**的挂载点作为该路径所属的盘
 *  - "/" 下能看到各挂载点的目录名（mnt）
 */
class MountedSource(
    initialMounts: List<Mount>,
) : ScriptSource {

    /**
     * 当前挂载表。**原地替换**而不是重建整个来源：盘刚被格式化、网络盘挂上/卸载时，
     * 正在运行的程序不需要重启就能看到新的挂载结果。
     */
    @Volatile
    private var mounts: List<Mount> = initialMounts

    /** 换挂载表；已经拿到的程序对象继续用，路径解析立刻走新表。 */
    fun update(newMounts: List<Mount>) {
        mounts = newMounts
    }

    override fun entry(): String = "init.lua"

    override fun list(): List<String> = list("/")

    override fun list(path: String): List<String> {
        val norm = normalize(path)
        // 中间挂载点层级（如 /mnt）：只展示其下的挂载点目录名
        if (norm != "/" && mounts.none { it.path == norm }) {
            val children = mounts.mapNotNull { mount ->
                if (mount.path == "/" || !mount.path.startsWith("$norm/")) null
                else mount.path.removePrefix("$norm/").substringBefore('/') + "/"
            }.distinct().sorted()
            if (children.isNotEmpty()) return children
        }
        val (mount, relative) = mountFor(norm) ?: return emptyList()
        val own = mount.provider.list(relative)
        // 根目录额外合并各挂载点目录名，形成统一路径树
        if (norm == "/") {
            val dirs = mounts.mapNotNull { m ->
                if (m.path == "/") null else m.path.trim('/').substringBefore('/') + "/"
            }.distinct().toMutableSet()
            own.forEach { if (it.endsWith("/")) dirs.add(it) }
            return (dirs + own.filter { !it.endsWith("/") }).sorted()
        }
        return own
    }

    override fun read(path: String): String? {
        val (mount, relative) = mountFor(normalize(path)) ?: return null
        return mount.provider.read(relative)
    }

    override fun write(path: String, content: String): Boolean =
        writeResult(path, content) == WriteResult.OK

    fun writeResult(path: String, content: String): WriteResult {
        val (mount, relative) = mountFor(normalize(path)) ?: return WriteResult.NO_DRIVE
        return mount.provider.write(relative, content)
    }

    override fun delete(path: String): Boolean {
        val (mount, relative) = mountFor(normalize(path)) ?: return false
        return mount.provider.delete(relative)
    }

    fun usage(path: String = "/"): DriveUsage? {
        val (mount, _) = mountFor(normalize(path)) ?: return null
        return mount.provider.usage()
    }

    /** 找路径所属的挂载点（最长前缀）。 */
    fun mountFor(norm: String): Pair<Mount, String>? {
        val match = mounts
            .filter { norm == it.path || norm.startsWith(it.path.trimEnd('/') + "/") || it.path == "/" }
            .maxByOrNull { it.path.length }
            ?: return null
        val relative = if (match.path == "/") norm.removePrefix("/")
        else norm.removePrefix(match.path).removePrefix("/")
        return match to relative
    }

    private fun normalize(path: String): String {
        val trimmed = path.trim()
        var norm = if (trimmed.isEmpty()) "/" else if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        val parts = ArrayDeque<String>()
        for (part in norm.split('/')) {
            when (part) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(part)
            }
        }
        norm = "/" + parts.joinToString("/")
        return norm
    }
}
