package cn.mykodb.graft.docs

import cn.mykodb.graft.docs.model.DocDocument
import cn.mykodb.graft.docs.parse.MarkdownParser
import cn.mykodb.graft.docs.search.DocSearch
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier

/**
 * 文档数据源。
 *
 * 文档放在 `assets/graft/docs/` 下，属于「资源包」那半边，客户端才看得到；
 * 开发期改完 md 按 F3+T 重载资源，再打开界面就重新读一遍（重载由调用方触发 [reload]）。
 */
object DocsSource {
    const val ROOT = "docs"
    private const val SUFFIX = ".md"

    data class Entry(val id: Identifier, val path: String, val title: String) {
        /** 路径里任何一段以点开头就算隐藏：不进导航（子文件也跟着不显示），但链接仍然能打开。 */
        val hidden: Boolean get() = path.split('/').any { it.startsWith(".") }

        /**
         * 能不能被搜索到：只看文件名本身带不带点。
         * 放在 `.draft/` 这类隐藏目录里的普通 md 仍然可搜索，文件名以点开头的则不参与。
         */
        val searchable: Boolean get() = !path.substringAfterLast('/').startsWith(".")
    }

    private val entries = LinkedHashMap<Identifier, Entry>()

    /** 解析好的文档按 id 缓存；`null` 表示这篇读不出来。 */
    private val documents = HashMap<Identifier, DocDocument?>()
    private var loaded = false

    /** 扫描全部文档，顺便把每篇解析好放进缓存。 */
    fun reload(): List<Entry> {
        invalidate()
        val manager = Minecraft.getInstance().resourceManager
        val found = runCatching {
            manager.listResources(ROOT) { id -> id.path.endsWith(SUFFIX) }
        }.getOrDefault(emptyMap())

        found.forEach { (id, _) ->
            val text = readText(id) ?: return@forEach
            val document = MarkdownParser.parse(id.path, text)
            documents[id] = document
            entries[id] = Entry(id, id.path.removePrefix("$ROOT/"), document.title)
        }
        loaded = true
        return list()
    }

    /** 可见文档（隐藏目录里的不在内），按路径排序。 */
    fun list(): List<Entry> {
        if (!loaded) reload()
        return entries.values.filter { !it.hidden }.sortedBy { it.path }
    }

    /** 全部文档，包含隐藏目录里的，给链接解析用。 */
    fun all(): List<Entry> {
        if (!loaded) reload()
        return entries.values.sortedBy { it.path }
    }

    /** 文档标题（隐藏目录里的也算）；不存在返回 null。 */
    fun titleOf(id: Identifier): String? {
        if (!loaded) reload()
        return entries[id]?.title
    }

    /** 这个 id 是不是一篇存在的文档（隐藏的也算）。 */
    fun contains(id: Identifier): Boolean {
        if (!loaded) reload()
        return entries.containsKey(id)
    }

    /** 丢掉所有解析结果；下次 [list]/[document] 会重新扫描。 */
    fun invalidate() {
        DocSearch.invalidate()
        entries.clear()
        documents.clear()
        loaded = false
    }

    /** 读取并解析一篇文档；读不到返回 null。解析结果会缓存，翻页不重新解析。 */
    fun document(id: Identifier): DocDocument? {
        if (!loaded) reload()
        if (documents.containsKey(id)) return documents[id]
        val text = readText(id)
        val document = text?.let { MarkdownParser.parse(id.path, it) }
        documents[id] = document
        return document
    }

    private fun readText(id: Identifier): String? = runCatching {
        Minecraft.getInstance().resourceManager.getResource(id)
            .map { resource -> resource.openAsReader().use { it.readText() } }
            .orElse(null)
    }.getOrNull()
}
