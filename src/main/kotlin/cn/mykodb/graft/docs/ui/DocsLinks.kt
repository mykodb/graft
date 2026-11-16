package cn.mykodb.graft.docs.ui

import cn.mykodb.graft.docs.DocsLang
import cn.mykodb.graft.docs.DocsSource
import cn.mykodb.graft.docs.layout.TocEntry
import net.minecraft.resources.Identifier

/**
 * 文档链接的纯函数部分：解析、归一化、悬停文案、锚点定位。
 *
 * 这里刻意不碰界面状态，只吃参数吐结果，`DocsScreen` 负责把结果落到滚动位置或
 * 打开新文档。抽出来的好处是这几条规则可以被单独读、单独改，不用在 1200 行的
 * 界面类里翻。
 */
internal object DocsLinks {

    /** 外部网址（交给原版确认框）。 */
    fun isExternal(target: String): Boolean =
        target.startsWith("http://") || target.startsWith("https://")

    /** 链接里的路径部分（去掉 `#锚点`）。 */
    fun pathOf(target: String): String = target.substringBefore('#')

    /** 链接里的锚点部分（没有就 null）。 */
    fun anchorOf(target: String): String? =
        if (target.contains('#')) target.substringAfter('#') else null

    /**
     * 归一化路径：去掉空段和 `.`，处理 `..`。
     *
     * 返回的是相对资源根（`docs/`）的路径，不带命名空间。
     */
    fun normalize(path: String): String {
        val parts = ArrayDeque<String>()
        path.split('/').forEach { segment ->
            when (segment) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(segment)
            }
        }
        return parts.joinToString("/")
    }

    /**
     * 把链接解析成文档 id。
     *
     * 以 `docs/` 开头的是资源根路径，其余相对**当前文档所在目录**；
     * 当前文档未知时返回 null。
     */
    fun resolve(target: String, currentId: Identifier?): Identifier? {
        if (target.startsWith(DocsSource.ROOT + "/")) {
            return Identifier.fromNamespaceAndPath("graft", normalize(target))
        }
        val current = currentId ?: return null
        val dir = current.path.substringBeforeLast('/', "")
        val combined = if (dir.isEmpty()) target else "$dir/$target"
        return Identifier.fromNamespaceAndPath("graft", normalize(combined))
    }

    /**
     * 链接悬停提示里要显示什么：只给**文档标题**，不带路径和文件名；
     * 同文档锚点显示 `本页 · 锚点`；外链原样；解析失败时退回原始写法并标记 missing。
     */
    fun describe(target: String, currentId: Identifier?): Pair<String, Boolean> {
        if (isExternal(target)) return target to false
        val pathPart = pathOf(target)
        val anchor = anchorOf(target)
        if (pathPart.isEmpty()) {
            return (if (anchor.isNullOrEmpty()) target else DocsLang.s("graft.docs.link.this_page", anchor)) to false
        }
        val id = resolve(pathPart, currentId) ?: return target to true
        val title = DocsSource.titleOf(id) ?: return target to true
        return (if (anchor.isNullOrEmpty()) title else "$title · $anchor") to false
    }

    /**
     * 锚点对应的目标滚动位置（文档内 y 往上留 8 像素），找不到返回 null。
     *
     * 返回的是未裁剪的坐标，调用方再按 `maxScroll` 夹一下。
     */
    fun anchorY(anchor: String, toc: List<TocEntry>): Int? {
        val entry = toc.firstOrNull { entry ->
            entry.title.equals(anchor, ignoreCase = true) ||
                    entry.title.replace(" ", "-").equals(anchor, ignoreCase = true)
        } ?: return null
        return (entry.y - 8).coerceAtLeast(0)
    }
}
