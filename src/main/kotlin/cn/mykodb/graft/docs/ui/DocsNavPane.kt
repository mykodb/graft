package cn.mykodb.graft.docs.ui

import cn.mykodb.graft.docs.DocsSource
import cn.mykodb.graft.docs.layout.DocTheme
import cn.mykodb.graft.docs.layout.TocEntry
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier

/** 「当前文档不在可见树里」那一行的伪目录名，靠它把这类行画成灰色问号。 */
internal const val HIDDEN_ROW = "\u0000hidden"

/** 左栏的一项：文档列表项或本页目录项。 */
internal data class NavItem(
    val y: Int,
    val label: String,
    val doc: Identifier?,
    val tocY: Int,
    val level: Int,
    val dirPath: String? = null,
    val indent: Int = 0,
    /** 0 = 文档列表，1 = 本页目录。 */
    val section: Int = 0,
)

/** 目录树展开后的一行（目录行或文档行）。 */
internal data class NavRow(val label: String, val doc: Identifier?, val dirPath: String?, val depth: Int)

private class DirNode(val name: String, val path: String) {
    val dirs = LinkedHashMap<String, DirNode>()
    val docs = ArrayList<DocsSource.Entry>()
}

/** 左栏几何：两段各自的上下边界、标题位置、内容总高、目录段是否显示。 */
internal data class NavLayout(
    val docsHeaderY: Int,
    val tocHeaderY: Int,
    val docsTop: Int,
    val docsBottom: Int,
    val tocTop: Int,
    val tocBottom: Int,
    val docsContentHeight: Int,
    val tocContentHeight: Int,
    val tocVisible: Boolean,
)

/** [DocsNav.build] 的结果：条目、几何，以及夹紧后的两个滚动量。 */
internal data class NavBuildResult(
    val items: List<NavItem>,
    val layout: NavLayout,
    val navScroll: Int,
    val tocScroll: Int,
)

/**
 * 左栏的数据部分：把文档列表摊平成树行、拼出两段导航的条目与几何。
 *
 * 不碰绘制，也不持有状态；折叠状态、滚动量都由界面传进来再带出去。
 */
internal object DocsNav {

    /** 把文档按路径摊平成目录树行，目录在前、文档在后，各自按名字排序。 */
    fun rows(documents: List<DocsSource.Entry>, collapsedDirs: Set<String>): List<NavRow> {
        val tree = DirNode("", "")
        documents.forEach { entry ->
            val parts = entry.path.split('/')
            var node = tree
            for (index in 0 until parts.size - 1) {
                val part = parts[index]
                val childPath = if (node.path.isEmpty()) part else "${node.path}/$part"
                node = node.dirs.getOrPut(part) { DirNode(part, childPath) }
            }
            node.docs += entry
        }
        val rows = ArrayList<NavRow>()
        fun walk(node: DirNode, depth: Int) {
            node.dirs.values.sortedBy { it.name }.forEach { dir ->
                val collapsed = dir.path in collapsedDirs
                rows += NavRow((if (collapsed) "+ " else "- ") + dir.name, null, dir.path, depth)
                if (!collapsed) walk(dir, depth + 1)
            }
            node.docs.sortedBy { it.path }.forEach { entry ->
                rows += NavRow(entry.title, entry.id, null, depth)
            }
        }
        walk(tree, 0)
        return rows
    }

    /**
     * 生成两段导航的条目与几何。
     *
     * [navTop]/[navBottom] 是左栏整列的上下边界，中间按对半分给「文档列表」和
     * 「本页目录」两段。
     */
    fun build(
        documents: List<DocsSource.Entry>,
        collapsedDirs: Set<String>,
        currentId: Identifier?,
        currentTitle: String?,
        rootPath: String,
        toc: List<TocEntry>,
        navTop: Int,
        navBottom: Int,
        navScrollIn: Int,
        tocScrollIn: Int,
        lineHeight: Int,
    ): NavBuildResult {
        val docsHeaderY = 16
        // 上下各占一半：上面是文档列表，下面是本页目录，各自滚动
        val split = (navTop + 30 + navBottom) / 2
        val tocHeaderY = split
        val docsTop = 30
        val docsBottom = split - 4
        val tocTop = split + 12
        val tocBottom = navBottom

        val items = ArrayList<NavItem>()
        var y = 0
        if (rootPath.isNotEmpty()) {
            items += NavItem(y, "\u2190 全部文档", null, -1, 0, dirPath = "", section = 0)
            y += 12
        }
        // 当前这篇要是不在可见列表里（比如是隐藏目录里的），只在最上面留一个问号，
        // 不暴露它到底在哪一层目录
        val notInTree = currentId != null && documents.none { it.id == currentId }
        if (notInTree) {
            items += NavItem(y, "? " + (currentTitle ?: ""), null, 0, 0, dirPath = HIDDEN_ROW, section = 0)
            y += 12
        }
        for (row in rows(documents, collapsedDirs)) {
            items += NavItem(
                y = y,
                label = row.label,
                doc = row.doc,
                tocY = 0,
                level = 0,
                dirPath = row.dirPath,
                indent = row.depth * 8,
                section = 0,
            )
            y += 12
        }
        val docsContentHeight = y

        val tocItems = toc.filter { it.level > 1 }
        val tocVisible = tocItems.isNotEmpty()
        var ty = 0
        tocItems.forEach { entry ->
            items += NavItem(
                ty,
                entry.title,
                null,
                entry.y,
                entry.level,
                indent = (entry.level - 1).coerceIn(0, 5) * 6,
                section = 1
            )
            ty += 11
        }
        val tocContentHeight = ty

        var navScroll = navScrollIn.coerceIn(0, (docsContentHeight - (docsBottom - docsTop)).coerceAtLeast(0))
        val tocScroll = tocScrollIn.coerceIn(0, (tocContentHeight - (tocBottom - tocTop)).coerceAtLeast(0))

        val layout = NavLayout(
            docsHeaderY = docsHeaderY,
            tocHeaderY = tocHeaderY,
            docsTop = docsTop,
            docsBottom = docsBottom,
            tocTop = tocTop,
            tocBottom = tocBottom,
            docsContentHeight = docsContentHeight,
            tocContentHeight = tocContentHeight,
            tocVisible = tocVisible,
        )
        navScroll = ensureVisible(items, currentId, layout, navScroll, lineHeight)
        return NavBuildResult(items, layout, navScroll, tocScroll)
    }

    /** 切文档后把选中项滚进视野，免得目录变长以后看不见自己在哪。 */
    private fun ensureVisible(
        items: List<NavItem>,
        currentId: Identifier?,
        layout: NavLayout,
        navScrollIn: Int,
        lineHeight: Int,
    ): Int {
        val item = items.firstOrNull { it.section == 0 && it.doc != null && it.doc == currentId } ?: return navScrollIn
        val viewHeight = (layout.docsBottom - layout.docsTop).coerceAtLeast(1)
        val top = item.y - navScrollIn
        val bottom = top + lineHeight + 2
        var navScroll = navScrollIn
        when {
            top < 0 -> navScroll += top
            bottom > viewHeight -> navScroll += bottom - viewHeight
        }
        return navScroll.coerceIn(0, (layout.docsContentHeight - viewHeight).coerceAtLeast(0))
    }

    /** 鼠标落在导航哪一项上；按各自分区和滚动量换算。 */
    fun itemAt(
        items: List<NavItem>,
        layout: NavLayout,
        mouseX: Int,
        mouseY: Int,
        navX: Int,
        navWidth: Int,
        lineHeight: Int,
        navScroll: Int,
        tocScroll: Int,
    ): NavItem? {
        if (mouseX < navX - 4 || mouseX > navX + navWidth) return null
        return items.firstOrNull { item ->
            val (top, bottom, offset) = when (item.section) {
                0 -> Triple(layout.docsTop, layout.docsBottom, navScroll)
                else -> Triple(layout.tocTop, layout.tocBottom, tocScroll)
            }
            if (mouseY < top || mouseY > bottom) return@firstOrNull false
            val itemTop = top + item.y - offset
            mouseY >= itemTop - 1 && mouseY <= itemTop + lineHeight + 1
        }
    }
}

/**
 * 左栏的绘制：两段导航各自裁剪、各自滚动，各自带一条细滚动条。
 *
 * 每帧现建一个，吃进界面状态，自己不持有跨帧状态。
 */
internal class DocsNavPainter(
    private val graphics: GuiGraphicsExtractor,
    private val font: Font,
    private val navX: Int,
    private val navWidth: Int,
    private val items: List<NavItem>,
    private val currentId: Identifier?,
    private val mouseX: Int,
    private val mouseY: Int,
    private val columnBottom: Int,
) {
    fun draw(layout: NavLayout, navScroll: Int, tocScroll: Int) {
        graphics.enableScissor(navX - 8, 10, navX + navWidth, columnBottom)
        drawSection(
            section = 0,
            top = layout.docsTop,
            bottom = layout.docsBottom,
            offset = navScroll,
            headerY = layout.docsHeaderY,
            header = Component.translatable("graft.docs.nav.documents"),
            contentHeight = layout.docsContentHeight,
        )
        if (layout.tocVisible) {
            drawSection(
                section = 1,
                top = layout.tocTop,
                bottom = layout.tocBottom,
                offset = tocScroll,
                headerY = layout.tocHeaderY,
                header = Component.translatable("graft.docs.nav.toc"),
                contentHeight = layout.tocContentHeight,
            )
        }
        graphics.disableScissor()
    }

    /** 画一段导航；每段有自己的裁剪区和滚动量。 */
    private fun drawSection(
        section: Int,
        top: Int,
        bottom: Int,
        offset: Int,
        headerY: Int,
        header: Component,
        contentHeight: Int,
    ) {
        graphics.text(font, header, navX, headerY, DocTheme.ACCENT, false)
        val height = bottom - top
        if (height <= 0) return
        val insideColumn = mouseX >= navX - 4 && mouseX <= navX + navWidth - 4
        graphics.enableScissor(navX - 8, top, navX + navWidth, bottom)
        items.forEach { item ->
            if (item.section != section) return@forEach
            // 屏幕坐标只在这里算一次，绘制和命中都用它，避免两套坐标系对不上
            val screenY = top + item.y - offset
            if (screenY + font.lineHeight < top - 2 || screenY > bottom + 2) return@forEach
            val selected = item.doc != null && item.doc == currentId
            val hovered = insideColumn && mouseY >= screenY - 1 && mouseY <= screenY + font.lineHeight + 1
            if (selected || hovered) {
                graphics.fill(
                    navX - 4,
                    screenY - 1,
                    navX + navWidth - 4,
                    screenY + font.lineHeight + 1,
                    if (selected) DocTheme.SELECTED else 0x14FFFFFF,
                )
            }
            val available = (navWidth - item.indent - 8).coerceAtLeast(24)
            val label = font.plainSubstrByWidth(item.label, available)
            val color = when {
                selected -> DocTheme.HEADING
                item.dirPath == HIDDEN_ROW -> DocTheme.MUTED
                item.dirPath != null -> DocTheme.ACCENT
                item.doc != null -> DocTheme.MUTED
                else -> DocTheme.TEXT
            }
            graphics.text(font, label, navX + item.indent, screenY, color, false)
        }
        graphics.disableScissor()

        // 内容超出时在右侧画一条很细的滚动提示
        if (contentHeight > height) {
            val barX = navX + navWidth - 6
            val thumb = (height * height / contentHeight).coerceAtLeast(12)
            val travel = height - thumb
            val maxOffset = (contentHeight - height).coerceAtLeast(1)
            val thumbY = top + (travel * offset / maxOffset)
            graphics.fill(barX, top, barX + 2, bottom, 0x14FFFFFF)
            graphics.fill(barX, thumbY, barX + 2, thumbY + thumb, 0x60FFFFFF)
        }
    }
}
