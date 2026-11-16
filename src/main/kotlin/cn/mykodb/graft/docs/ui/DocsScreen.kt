package cn.mykodb.graft.docs.ui

import cn.mykodb.graft.docs.DocsCaches
import cn.mykodb.graft.docs.DocsSource
import cn.mykodb.graft.docs.layout.DocLayout
import cn.mykodb.graft.docs.layout.DocLayoutEngine
import cn.mykodb.graft.docs.layout.DocTheme
import cn.mykodb.graft.docs.layout.LaidContainer
import cn.mykodb.graft.docs.search.DocSearch
import com.mojang.blaze3d.platform.cursor.CursorTypes
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.ConfirmLinkScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import java.net.URI

/**
 * 文档阅读界面：左边文档列表 + 当前文档目录，中间是正文。
 *
 * 只用普通 [Screen]：内容自己排版、自己滚动，不需要容器菜单。
 * 正文用 scissor 裁一块视口，再把整块排版结果按滚动量平移后提交，
 * 屏幕外的行直接跳过，不会每帧提交上千个文字元素。
 */
class DocsScreen : Screen(Component.translatable("graft.docs.title")) {


    internal val state = DocsState()
    internal val client get() = minecraft
    private val input = DocsInput(this)

    /** 正文一行大概放多少个汉字，改这个数就能调宽窄。 */
    private val CHARS_PER_LINE = 34
    private val CHARS_PER_LINE_SAMPLE = "中文字"

    override fun init() {
        super.init()
        if (state.documents.isEmpty()) refreshDocuments()
        if (state.currentId == null) {
            state.currentId = state.documents.firstOrNull { it.id.path.endsWith("/index.md") }?.id
                ?: state.documents.firstOrNull()?.id
        }
        computeGeometry()
        val id = state.currentId ?: return
        if (state.document?.path != id.path) openDocument(id, recordHistory = false) else refreshLayout()
    }

    private fun computeGeometry() {
        val pad = 16
        val gap = 18
        state.navWidth = (width * 0.26f).toInt().coerceIn(94, 150)
        // 正文宽度按「一行大概多少个汉字」来定，超出的宽度留白，整块再水平居中
        val charWidth = font.width(CHARS_PER_LINE_SAMPLE).coerceAtLeast(1) / CHARS_PER_LINE_SAMPLE.length
        val wanted = (charWidth * CHARS_PER_LINE).coerceAtLeast(120)
        val available = (width - pad * 2 - state.navWidth - gap).coerceAtLeast(80)
        state.contentWidth = minOf(available, wanted)
        val pageWidth = state.navWidth + gap + state.contentWidth
        state.navX = ((width - pageWidth) / 2).coerceAtLeast(pad)
        state.contentX = state.navX + state.navWidth + gap
        state.contentY = 20
        state.contentHeight = (height - state.contentY - pad - 14).coerceAtLeast(60)
    }

    internal fun openDocument(id: Identifier, recordHistory: Boolean = true, restoreScroll: Int? = null) {
        val loaded = DocsSource.document(id)
        if (loaded == null) {
            refreshDocuments()
            return
        }
        if (recordHistory) {
            val previous = state.currentId
            if (previous != null && previous != id) {
                state.history.addLast(HistoryEntry(previous, state.scroll))
                while (state.history.size > HISTORY_LIMIT) state.history.removeFirst()
            }
        }
        state.currentId = id
        state.document = loaded
        state.scroll = 0
        refreshLayout()
        if (restoreScroll != null) state.scroll = restoreScroll.coerceIn(0, state.maxScroll)
    }

    /** 按当前作用域挑出要显示在导航里的文档。 */
    internal fun refreshDocuments() {
        val all = DocsSource.list()
        state.documents = if (state.rootPath.isEmpty()) all else all.filter { it.path.startsWith("$state.rootPath/") }
        if (state.documents.isEmpty() && state.rootPath.isNotEmpty()) {
            state.rootPath = ""
            state.documents = all
        }
    }

    private fun refreshLayout() {
        val doc = state.document ?: run {
            state.layout = null
            return
        }
        val laid = DocLayoutEngine.layout(doc, font, state.contentWidth)
        state.layout = laid
        state.maxScroll = (laid.height - state.contentHeight).coerceAtLeast(0)
        state.scroll = state.scroll.coerceIn(0, state.maxScroll)
        state.containerScroll.clear()
        state.tocScroll = 0
        buildLinkHits(laid)
        buildNav(laid)
    }

    private fun buildLinkHits(laid: DocLayout) {
        val hits = mutableListOf<LinkHit>()
        laid.lines.forEach { line ->
            line.runs.forEach { run ->
                val target = run.link ?: return@forEach
                val (display, missing) = describeLink(target)
                hits += LinkHit(
                    x0 = state.contentX + run.x,
                    y0 = line.y,
                    x1 = state.contentX + run.x + run.width,
                    y1 = line.y + line.height,
                    target = target,
                    display = display,
                    missing = missing,
                    container = line.container,
                )
            }
        }
        state.linkHits = hits
    }

    /** 悬停提示文案；规则在 [DocsLinks.describe]。 */
    private fun describeLink(target: String): Pair<String, Boolean> =
        DocsLinks.describe(target, state.currentId)

    internal fun buildNav(laid: DocLayout) {
        val result = DocsNav.build(
            documents = state.documents,
            collapsedDirs = state.collapsedDirs,
            currentId = state.currentId,
            currentTitle = state.document?.title,
            rootPath = state.rootPath,
            toc = laid.toc,
            navTop = 10,
            navBottom = height - 26,
            navScrollIn = state.navScroll,
            tocScrollIn = state.tocScroll,
            lineHeight = font.lineHeight,
        )
        state.navItems = result.items
        state.navLayout = result.layout
        state.navScroll = result.navScroll
        state.tocScroll = result.tocScroll
    }

    /** 鼠标落在导航哪一项上。 */
    internal fun navItemAt(mouseX: Int, mouseY: Int): NavItem? {
        val layout = state.navLayout ?: return null
        return DocsNav.itemAt(
            items = state.navItems,
            layout = layout,
            mouseX = mouseX,
            mouseY = mouseY,
            navX = state.navX,
            navWidth = state.navWidth,
            lineHeight = font.lineHeight,
            navScroll = state.navScroll,
            tocScroll = state.tocScroll,
        )
    }

    override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        graphics.fill(0, 0, width, height, DocTheme.BACKGROUND)
        graphics.fill(state.navX - 8, 10, state.navX + state.navWidth, height - 10, DocTheme.PANEL)
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        if (state.documents.isEmpty()) {
            graphics.centeredText(
                font,
                Component.translatable("graft.docs.empty"),
                width / 2,
                height / 2 - 10,
                DocTheme.MUTED,
            )
            return
        }
        drawNav(graphics, mouseX, mouseY)
        val laid = state.layout
        if (laid != null) {
            val pane = DocsContentPane(
                graphics = graphics,
                font = font,
                layout = laid,
                area = ContentArea(state.contentX, state.contentY, state.contentWidth, state.contentHeight),
                scroll = state.scroll,
                containerScroll = state.containerScroll,
                links = state.linkHits,
                copyFlashUntil = state.copyFlashUntil,
                lastCopiedText = state.lastCopiedText,
                screenWidth = width,
            )
            pane.draw(mouseX, mouseY)
            state.copyButtons = pane.copyBoxes
            if (pane.pointingHand) graphics.requestCursor(CursorTypes.POINTING_HAND)
        }
        drawScrollbar(graphics)
        val hint = when {
            state.searchMode -> Component.translatable("graft.docs.search.hint")
            state.history.isEmpty() -> Component.translatable("graft.docs.hint")
            else -> Component.translatable("graft.docs.hint_back")
        }
        graphics.text(font, hint, state.navX, height - 12, DocTheme.MUTED, false)
    }

    private fun drawNav(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        if (state.searchMode) {
            graphics.enableScissor(state.navX - 8, 10, state.navX + state.navWidth, height - 26)
            drawSearch(graphics, mouseX, mouseY)
            graphics.disableScissor()
            return
        }
        val layout = state.navLayout ?: return
        DocsNavPainter(
            graphics = graphics,
            font = font,
            navX = state.navX,
            navWidth = state.navWidth,
            items = state.navItems,
            currentId = state.currentId,
            mouseX = mouseX,
            mouseY = mouseY,
            columnBottom = height - 26,
        ).draw(layout, state.navScroll, state.tocScroll)
    }

    /** 搜索面板：标题、输入框、命中列表。结果按「文档 + 小节」展示，Enter 直接滚过去。 */
    private fun drawSearch(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        val painter = DocsSearchPainter(
            graphics = graphics,
            font = font,
            navX = state.navX,
            navWidth = state.navWidth,
            query = state.searchQuery,
            hits = state.searchHits,
            selected = state.searchSelected,
            mouseX = mouseX,
            mouseY = mouseY,
            bottom = height - 26,
            nowMillis = System.currentTimeMillis(),
        )
        painter.draw()
        state.searchHitRects = painter.hitRects
    }

    internal fun pageThumbHeight(): Int {
        val full = state.contentHeight + state.maxScroll
        if (full <= 0) return state.contentHeight
        return (state.contentHeight * state.contentHeight / full).coerceAtLeast(12)
    }

    internal fun pageThumbY(): Int {
        if (state.maxScroll <= 0) return state.contentY
        return state.contentY + ((state.contentHeight - pageThumbHeight()) * state.scroll / state.maxScroll)
    }

    private fun drawScrollbar(graphics: GuiGraphicsExtractor) {
        if (state.maxScroll <= 0) return
        val trackX = state.contentX + state.contentWidth + 4
        graphics.fill(trackX, state.contentY, trackX + 2, state.contentY + state.contentHeight, 0x30FFFFFF)
        val thumbHeight = pageThumbHeight()
        val thumbY = pageThumbY()
        graphics.fill(trackX - 2, thumbY, trackX + 4, thumbY + thumbHeight, DocTheme.ACCENT)
    }

    /** 容器横向滚动条的纵向位置（文档坐标）。 */
    internal fun containerBarY(box: LaidContainer): Int {
        val barY = box.y1 - 3
        val maxVisible = state.scroll + state.contentHeight - 3
        return barY.coerceAtMost(maxVisible)
    }

    internal fun containerThumbWidth(box: LaidContainer): Int {
        val trackWidth = (box.x1 - box.x0).coerceAtLeast(1)
        return (trackWidth * trackWidth / box.contentWidth).coerceAtLeast(16)
    }

    internal fun containerThumbX(box: LaidContainer, index: Int): Int {
        val trackWidth = (box.x1 - box.x0).coerceAtLeast(1)
        val thumbWidth = containerThumbWidth(box)
        val maxShift = box.maxScrollX.toFloat()
        val shift = state.containerScroll[index] ?: 0f
        val position = if (maxShift <= 0f) 0f else (shift / maxShift).coerceIn(0f, 1f)
        return box.x0 + ((trackWidth - thumbWidth) * position).toInt()
    }


    /** 打开搜索前所在的文档与滚动位置，用于「清空查询就取消预览」。 */

    internal fun openSearch() {
        if (!state.searchMode) {
            state.searchOriginDoc = state.currentId
            state.searchOriginScroll = state.scroll
        }
        state.searchMode = true
        state.searchQuery = ""
        state.searchHits = emptyList()
        state.searchSelected = 0
        state.searchHitRects = emptyList()
    }

    /**
     * 取消预览：回到打开搜索之前的那篇文档和滚动位置。
     *
     * 默认保留原点 —— 清空查询后还会继续输入，得能反复撤销预览；
     * [clearOrigin] 只在真正关闭搜索面板时传 true。
     */
    internal fun cancelSearchPreview(clearOrigin: Boolean = false) {
        val doc = state.searchOriginDoc
        if (doc != null) openDocument(doc, recordHistory = false, restoreScroll = state.searchOriginScroll)
        if (clearOrigin) state.searchOriginDoc = null
    }

    internal fun runSearch() {
        if (state.searchQuery.isEmpty()) {
            state.searchHits = emptyList()
            state.searchSelected = 0
            cancelSearchPreview()
            return
        }
        state.searchHits = DocSearch.search(state.searchQuery)
        state.searchSelected = 0
        // 搜出结果就先把第一条预览出来，不用等按上下键
        state.searchHits.firstOrNull()?.let { applySearch(it, close = false) }
    }

    /** 跳到命中的小节：先开文档，再按标题在目录里找到那一行的高度。 */
    internal fun applySearch(hit: DocSearch.Hit, close: Boolean = true) {
        if (close) {
            state.searchMode = false
            // 确认时才记历史，而且记的是「打开搜索前」的位置，不是预览过程中的中间页，
            // 这样按 Backspace 能稳定回到开始搜索的地方。
            val origin = state.searchOriginDoc
            val originScroll = state.searchOriginScroll
            state.searchOriginDoc = null
            if (origin != null && origin != hit.doc) state.history.addLast(HistoryEntry(origin, originScroll))
        }
        // 预览不算跳转，别往 state.history 里塞
        openDocument(hit.doc, recordHistory = false)
        val section = hit.section
        if (section == null) {
            state.scroll = 0
        } else {
            scrollToAnchor(section)
        }
    }

    /** 搜索面板里上下移动：选中项一变就把正文跳过去，面板保持打开。 */
    internal fun moveSearchSelection(delta: Int) {
        if (state.searchHits.isEmpty()) return
        state.searchSelected = (state.searchSelected + delta).coerceIn(0, state.searchHits.size - 1)
        applySearch(state.searchHits[state.searchSelected], close = false)
    }

    /** 在已搜到的命中里前后跳，跳完搜出的列表还留着，可以继续按 Enter。 */
    internal fun follow(target: String) {
        if (DocsLinks.isExternal(target)) {
            runCatching { URI.create(target) }.getOrNull()?.let { uri ->
                ConfirmLinkScreen.confirmLinkNow(this, uri, false)
            }
            return
        }
        val pathPart = DocsLinks.pathOf(target)
        val anchor = DocsLinks.anchorOf(target)

        if (pathPart.isEmpty()) {
            anchor?.let { scrollToAnchor(it) }
            return
        }
        val id = DocsLinks.resolve(pathPart, state.currentId) ?: return
        if (!DocsSource.contains(id)) return
        openDocument(id)
        anchor?.let { scrollToAnchor(it) }
    }

    private fun resolve(target: String): Identifier? = DocsLinks.resolve(target, state.currentId)

    private fun normalize(path: String): String = DocsLinks.normalize(path)

    private fun scrollToAnchor(anchor: String) {
        val laid = state.layout ?: return
        state.scroll = DocsLinks.anchorY(anchor, laid.toc)?.coerceIn(0, state.maxScroll) ?: return
    }

    internal fun inside(x: Double, y: Double, left: Int, top: Int, w: Int, h: Int): Boolean =
        x >= left && x <= left + w && y >= top && y <= top + h

    override fun isPauseScreen(): Boolean = false

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean =
        input.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
            ?: super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)

    override fun mouseDragged(event: MouseButtonEvent, dragX: Double, dragY: Double): Boolean =
        input.mouseDragged(event, dragX, dragY) ?: super.mouseDragged(event, dragX, dragY)

    override fun mouseReleased(event: MouseButtonEvent): Boolean =
        input.mouseReleased(event) ?: super.mouseReleased(event)

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean =
        input.mouseClicked(event, doubleClick) ?: super.mouseClicked(event, doubleClick)

    override fun keyPressed(event: KeyEvent): Boolean =
        input.keyPressed(event) ?: super.keyPressed(event)

    override fun charTyped(event: CharacterEvent): Boolean =
        input.charTyped(event) ?: super.charTyped(event)

    override fun removed() {
        // 图片纹理和各种预览缓存都跟界面一起走，别留到下次打开。
        DocsCaches.releaseTransient()
        super.removed()
    }

    companion object {
        /** 返回栈最多记这么多步，再往前的早就不看了。 */
        private const val HISTORY_LIMIT = 64

        /**
         * 打开阅读器。每次打开都重新扫描资源，开发期 F3+T 之后立即可见。
         * [path] 非空时直接翻到指定文档（相对 `assets/graft/docs/` 的路径）。
         */
        fun open(path: String? = null) {
            DocsCaches.invalidateAll()
            DocsSource.reload()
            val screen = DocsScreen()
            Minecraft.getInstance().setScreen(screen)
            path?.let { screen.openDocument(Identifier.fromNamespaceAndPath("graft", it)) }
        }
    }
}
