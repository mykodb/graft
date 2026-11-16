package cn.mykodb.graft.docs.ui

import cn.mykodb.graft.docs.layout.DocTheme
import cn.mykodb.graft.docs.search.DocSearch
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier

/** 搜索命中行在屏幕上的矩形（点击时用来判断点中哪一条）。 */
internal data class NavHit(
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
    val doc: Identifier?,
    val tocY: Int,
    /** 搜索结果的原始命中，点击时直接用它的 section 找标题。 */
    val hit: DocSearch.Hit? = null,
    /** 目录行，点击折叠/展开。 */
    val dirPath: String? = null,
)

/**
 * 左栏的搜索面板：标题、输入框（带闪烁光标）、命中列表。
 *
 * 每帧现建一个，吃进界面状态，吐回命中行的矩形；点击后怎么跳由界面决定。
 */
internal class DocsSearchPainter(
    private val graphics: GuiGraphicsExtractor,
    private val font: Font,
    private val navX: Int,
    private val navWidth: Int,
    private val query: String,
    private val hits: List<DocSearch.Hit>,
    private val selected: Int,
    private val mouseX: Int,
    private val mouseY: Int,
    private val bottom: Int,
    private val nowMillis: Long,
) {
    val hitRects = ArrayList<NavHit>()

    fun draw() {
        val fieldTop = 30
        graphics.text(
            font,
            Component.translatable("graft.docs.search.title"),
            navX,
            18,
            DocTheme.ACCENT,
            false,
        )
        graphics.fill(navX - 4, fieldTop - 3, navX + navWidth - 4, fieldTop + 12, 0x24FFFFFF)
        val empty = query.isEmpty()
        val placeholder = Component.translatable("graft.docs.search.placeholder")
        val shown = if (empty) placeholder.string else query
        val room = (navWidth - 10).coerceAtLeast(20)
        val size = font.plainSubstrByWidth(shown, room)
        // 输入过长时显示尾部，光标始终跟在最后一个可见字符后面
        val visible = if (size.length < shown.length) shown.takeLast(size.length) else size
        graphics.text(font, visible, navX, fieldTop, if (empty) DocTheme.MUTED else DocTheme.HEADING, false)
        if (!empty && (nowMillis / 500) % 2 == 0L) {
            val caret = navX + font.width(visible) + 1
            graphics.fill(caret, fieldTop - 1, caret + 1, fieldTop + font.lineHeight, DocTheme.ACCENT)
        }

        var y = fieldTop + 20
        when {
            empty -> {
                graphics.text(
                    font,
                    Component.translatable("graft.docs.search.empty_hint"),
                    navX,
                    y,
                    DocTheme.MUTED,
                    false
                )
            }

            hits.isEmpty() -> {
                graphics.text(font, Component.translatable("graft.docs.search.empty"), navX, y, DocTheme.MUTED, false)
            }

            else -> {
                val rowHeight = 24
                val perPage = ((bottom - y) / rowHeight).coerceAtLeast(1)
                val start = (selected - perPage + 1).coerceAtLeast(0)
                hits.drop(start).take(perPage).forEachIndexed { offset, hit ->
                    val index = start + offset
                    val isSelected = index == selected
                    val hovered = mouseX >= navX - 4 && mouseX <= navX + navWidth - 4 &&
                            mouseY >= y - 1 && mouseY <= y + rowHeight - 2
                    if (isSelected || hovered) {
                        graphics.fill(
                            navX - 4,
                            y - 1,
                            navX + navWidth - 4,
                            y + rowHeight - 2,
                            if (isSelected) DocTheme.SELECTED else 0x14FFFFFF,
                        )
                    }
                    val title = font.plainSubstrByWidth(hit.docTitle, (navWidth - 8).coerceAtLeast(20))
                    graphics.text(font, title, navX, y, DocTheme.MUTED, false)
                    drawSnippet(hit, navX, y + 11, (navWidth - 8).coerceAtLeast(20))
                    hitRects += NavHit(
                        x0 = navX - 4,
                        y0 = y - 1,
                        x1 = navX + navWidth - 4,
                        y1 = y + rowHeight - 2,
                        doc = hit.doc,
                        tocY = 0,
                        hit = hit,
                    )
                    y += rowHeight
                }
            }
        }
    }

    /** 画一行摘要，命中的那段用强调色，其余用正文色。 */
    private fun drawSnippet(hit: DocSearch.Hit, x: Int, y: Int, room: Int) {
        val text = font.plainSubstrByWidth(hit.snippet, room)
        val start = hit.highlightStart
        val length = query.length
        if (start < 0 || start >= text.length || length <= 0) {
            graphics.text(font, text, x, y, DocTheme.TEXT, false)
            return
        }
        val end = (start + length).coerceAtMost(text.length)
        val before = text.substring(0, start)
        val match = text.substring(start, end)
        val after = text.substring(end)
        var cursor = x
        if (before.isNotEmpty()) {
            graphics.text(font, before, cursor, y, DocTheme.TEXT, false)
            cursor += font.width(before)
        }
        if (match.isNotEmpty()) {
            graphics.text(font, match, cursor, y, DocTheme.ACCENT, false)
            cursor += font.width(match)
        }
        if (after.isNotEmpty()) {
            graphics.text(font, after, cursor, y, DocTheme.TEXT, false)
        }
    }
}
