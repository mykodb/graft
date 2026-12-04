package cn.mykodb.graft.computer.firmware

/**
 * 固件 ROM：随模组发行的只读程序（`data/graft/graft/firmware/` 下的 .lua）。
 *
 * 以后固件会变成"物品 + 仓库"（见 docs/architecture.md S4），那时 ROM 由固件物品提供；
 * 现在先固定读模组自带的这一份，够把 `/rom` 的语义与引导流程跑通。
 */
object FirmwareRom {

    private const val ROOT = "data/graft/graft/firmware/"
    private const val MANIFEST = "${ROOT}manifest.txt"

    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** ROM 里的程序名（按 manifest 顺序）。 */
    val names: List<String> by lazy {
        readRaw(MANIFEST)
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && !it.startsWith("#") }
            ?.toList()
            ?: emptyList()
    }

    /** 读 ROM 里的程序；不存在返回 null。 */
    fun read(name: String): String? {
        if (name !in names) return null
        return cache.computeIfAbsent(name) { readRaw(ROOT + it) ?: "" }.ifEmpty { null }
    }

    /** 名字是否在 ROM 里（即使内容为空也算存在）。 */
    fun contains(name: String): Boolean = name in names

    /** 按固件条目 id 读：`graft:gsh` → `gsh.lua`。 */
    fun readById(id: String): String? {
        val stem = id.substringAfter(':', id)
        return read(if (stem.endsWith(".lua")) stem else "$stem.lua")
    }

    private fun readRaw(path: String): String? = javaClass.classLoader
        .getResourceAsStream(path)
        ?.bufferedReader()
        ?.use { it.readText() }
}

/** `/rom` 的路径规则（纯函数，方便单测）。 */
object RomPaths {

    const val PREFIX = "rom"

    /** `/rom` 或 `/rom/…` → true。 */
    fun isRom(path: String): Boolean {
        val p = normalize(path)
        return p == PREFIX || p.startsWith("$PREFIX/")
    }

    /** `/rom/gsh.lua` → `gsh.lua`；不是 ROM 路径 → null。 */
    fun relative(path: String): String? {
        val p = normalize(path)
        return when {
            !isRom(p) -> null
            p == PREFIX -> ""
            else -> p.removePrefix("$PREFIX/")
        }
    }

    private fun normalize(path: String): String = path.trim().trim('/').replace(Regex("/+"), "/")
}