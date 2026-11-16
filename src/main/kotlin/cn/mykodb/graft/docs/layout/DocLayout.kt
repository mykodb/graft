package cn.mykodb.graft.docs.layout

import cn.mykodb.graft.docs.embed.DocEmbeds
import cn.mykodb.graft.docs.image.DocImages
import cn.mykodb.graft.docs.model.*
import cn.mykodb.graft.docs.parse.CodeLexer
import cn.mykodb.graft.docs.parse.CodeTokenKind
import cn.mykodb.graft.docs.parse.MarkdownParser
import net.minecraft.client.gui.Font
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import java.net.URI

/** 一行里的一段同色同装饰文字。[x] 是相对内容块左边的偏移。 */
data class LaidRun(
    val x: Int,
    val width: Int,
    val text: Component,
    val link: String?,
    /** 渲染缩放，标题用大于 1 的值放大字号；排版时已经按缩放算过宽度和行高。 */
    val scale: Float = 1f,
    /** 行内代码，绘制时在后面垫一层浅底。 */
    val code: Boolean = false,
    /** 行内嵌入元素（物品图标之类），非空时这段不是文字。 */
    val embed: Embed? = null,
)

data class LaidLine(
    val y: Int,
    val height: Int,
    val runs: List<LaidRun>,
    /** 属于哪个块级容器（代码块、表格），null 表示跟着正文一起滚。 */
    val container: Int? = null,
)

/** 背景色块（代码块、引用竖条、分隔线、表格网格）。 */
data class LaidRect(
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
    val color: Int,
    val container: Int? = null,
)

/** 一个块级嵌入元素，占位高度由渲染器给，绘制时再问它要内容。 */
data class LaidEmbed(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val embed: Embed,
)

/** 一张已经算好显示尺寸的图片。宽高按内容宽度等比缩过，不用再测量。 */
data class LaidImage(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val id: net.minecraft.resources.Identifier,
    val alt: String,
)

/**
 * 块级容器：代码块和表格。宽度固定为正文宽度，内容比它宽时容器自己横向滚动。
 * 容器在文档坐标里占 [y0] 到 [y1]，内部内容从 [x0] 开始排。
 */
data class LaidContainer(
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
    val contentWidth: Int,
    /** 代码块原文，用于右上角的复制按钮；其它容器是 null。 */
    val copyText: String? = null,
) {
    val maxScrollX: Int get() = (contentWidth - (x1 - x0)).coerceAtLeast(0)
}

/** 目录项。[y] 是标题所在高度，点目录就滚到这儿。 */
data class TocEntry(val level: Int, val title: String, val y: Int)

/**
 * 排版结果：只跟「文档 + 可用宽度 + 字体」有关，跟窗口位置无关。
 *
 * 屏幕只要负责把 lines / rects 按滚动量画出来，命中区直接拿 link 的文本位置算，
 * 不用在 UI 里重新测量文字。
 */
data class DocLayout(
    val lines: List<LaidLine>,
    val rects: List<LaidRect>,
    val toc: List<TocEntry>,
    val containers: List<LaidContainer>,
    val images: List<LaidImage>,
    val embeds: List<LaidEmbed>,
    val height: Int,
    val width: Int,
) {
    /** 跟着正文滚的行和色块（容器之外的）。 */
    val pageLines: List<LaidLine> = lines.filter { it.container == null }
    val pageRects: List<LaidRect> = rects.filter { it.container == null }

    /** 各容器自己的行和色块，按容器下标分桶，绘制时不用再筛。 */
    val containerLines: List<List<LaidLine>> = run {
        val buckets = List(containers.size) { ArrayList<LaidLine>() }
        lines.forEach { line -> line.container?.let { buckets.getOrNull(it)?.add(line) } }
        buckets
    }
    val containerRects: List<List<LaidRect>> = run {
        val buckets = List(containers.size) { ArrayList<LaidRect>() }
        rects.forEach { rect -> rect.container?.let { buckets.getOrNull(it)?.add(rect) } }
        buckets
    }
}

/**
 * 排版引擎：Markdown 模型 → 绝对定位的「行 + 色块」。
 *
 * 折行按字符走，中文逐字断行、西文按词断行，标签、链接都能跨行。
 * 整个工程里只有这里调 `Font.width`，UI 层不再测量文字。
 */
object DocLayoutEngine {
    fun layout(document: DocDocument, font: Font, maxWidth: Int): DocLayout =
        Builder(font, maxWidth.coerceAtLeast(80), docPath = document.path)
            .apply { document.blocks.forEach { block(it) } }
            .result()
}

private class Builder(
    private val font: Font,
    private val maxWidth: Int,
    /** 引用块里不放大标题，一律按正文排。 */
    private val plainHeadings: Boolean = false,
    /** 当前文档路径，图片相对路径要从它所在目录开始算。 */
    private val docPath: String = "",
) {
    private val lines = mutableListOf<LaidLine>()
    private val rects = mutableListOf<LaidRect>()
    private val toc = mutableListOf<TocEntry>()
    private val containers = mutableListOf<LaidContainer>()
    private val images = mutableListOf<LaidImage>()
    private val embeds = mutableListOf<LaidEmbed>()
    private var y = 0

    private val lineHeight = font.lineHeight + DocTheme.LINE_GAP

    fun result(): DocLayout = DocLayout(lines, rects, toc, containers, images, embeds, y, maxWidth)

    fun block(block: DocBlock) {
        when (block) {
            is DocBlock.Heading -> heading(block)
            is DocBlock.Paragraph -> paragraph(block)
            is DocBlock.CodeBlock -> codeBlock(block)
            is DocBlock.ListBlock -> listBlock(block)
            is DocBlock.Quote -> quote(block)
            is DocBlock.Table -> table(block)
            is DocBlock.Image -> image(block)
            is DocBlock.EmbedBlock -> embedBlock(block)
            DocBlock.ThematicBreak -> thematicBreak()
        }
    }

    private fun heading(block: DocBlock.Heading) {
        val scale = if (plainHeadings) 1f else DocTheme.headingScale(block.level)
        val before = (when (block.level) {
            1 -> 14
            2 -> 11
            else -> 8
        } * scale).toInt()
        val after = (when (block.level) {
            1 -> 7
            2 -> 6
            else -> 4
        } * scale).toInt()
        y += before
        val startY = y
        wrap(
            tokens = tokenize(block.spans),
            firstIndent = 0,
            contIndent = 0,
            color = if (plainHeadings) DocTheme.QUOTE_TEXT else DocTheme.headingColor(block.level),
            // 一至四级加粗，五、六级靠字号和颜色区分
            forceBold = !plainHeadings && block.level <= 4,
            scale = scale,
        )
        y += after
        val title = MarkdownParser.plainText(block.spans).trim()
        if (title.isNotEmpty()) toc += TocEntry(block.level, title, startY)
    }

    private fun paragraph(block: DocBlock.Paragraph) {
        wrap(tokenize(block.spans), 0, 0, DocTheme.TEXT) {
            y += 5
        }
    }

    private fun listBlock(block: DocBlock.ListBlock) {
        y += 2
        block.items.forEachIndexed { index, item ->
            val depthIndent = item.depth.coerceIn(0, 6) * DocTheme.LIST_INDENT
            val marker = if (block.ordered) "${block.start + index}." else "\u2022"
            val markerWidth = font.width(marker) + 4
            val prefix = LaidRun(
                x = depthIndent,
                width = markerWidth,
                text = Component.literal(marker).withStyle(Style.EMPTY.withColor(DocTheme.ACCENT)),
                link = null,
            )
            val indent = depthIndent + markerWidth
            wrap(tokenize(item.spans), indent, indent, DocTheme.TEXT, prefix = prefix)
        }
        y += 4
    }

    private fun codeBlock(block: DocBlock.CodeBlock) {
        y += 3
        val padding = DocTheme.CODE_PADDING
        val codeLineHeight = font.lineHeight + 2
        val sourceLines = block.lines.ifEmpty { listOf("") }
        val blockHeight = sourceLines.size * codeLineHeight + padding * 2
        // 长行不截断，内容多宽就多宽，由容器横向滚动
        val contentWidth = sourceLines.maxOf { font.width(it) } + padding * 2
        val id = containers.size
        // 底块不跟内容横滚，放在正文层画，位置固定
        rects += LaidRect(0, y, maxWidth, y + blockHeight, DocTheme.CODE_BG)
        var lineY = y + padding
        val lexer = CodeLexer(block.language)
        for (source in sourceLines) {
            val lineRuns = ArrayList<LaidRun>()
            var runX = padding
            for (token in lexer.tokenize(source)) {
                val color = when (token.kind) {
                    CodeTokenKind.KEYWORD -> DocTheme.CODE_KEYWORD
                    CodeTokenKind.STRING -> DocTheme.CODE_STRING
                    CodeTokenKind.COMMENT -> DocTheme.CODE_COMMENT
                    CodeTokenKind.NUMBER -> DocTheme.CODE_NUMBER
                    CodeTokenKind.CALL -> DocTheme.CODE_CALL
                    CodeTokenKind.KEY -> DocTheme.CODE_KEY
                    CodeTokenKind.TYPE -> DocTheme.CODE_FG
                    CodeTokenKind.PLAIN -> DocTheme.CODE_FG
                }
                val tokenWidth = font.width(token.text)
                lineRuns += LaidRun(
                    x = runX,
                    width = tokenWidth,
                    text = Component.literal(token.text).withStyle(Style.EMPTY.withColor(color)),
                    link = null,
                )
                runX += tokenWidth
            }
            lines += LaidLine(y = lineY, height = codeLineHeight, runs = lineRuns, container = id)
            lineY += codeLineHeight
        }
        containers += LaidContainer(0, y, maxWidth, y + blockHeight, contentWidth, block.lines.joinToString("\n"))
        y += blockHeight + 6
    }

    private fun quote(block: DocBlock.Quote) {
        y += 3
        val offsetY = y
        val nested = Builder(
            font,
            (maxWidth - DocTheme.QUOTE_INDENT).coerceAtLeast(16),
            plainHeadings = true,
            docPath = docPath,
        )
        block.blocks.forEach { nested.block(it) }
        val inner = nested.result()
        if (inner.height <= 0) return
        rects += LaidRect(0, offsetY, 2, offsetY + inner.height, DocTheme.QUOTE_BAR)
        val baseContainer = containers.size
        inner.lines.mapTo(lines) { line ->
            line.copy(
                y = line.y + offsetY,
                runs = line.runs.map { it.copy(x = it.x + DocTheme.QUOTE_INDENT) },
                container = line.container?.let { it + baseContainer },
            )
        }
        inner.rects.mapTo(rects) {
            it.copy(
                x0 = it.x0 + DocTheme.QUOTE_INDENT,
                x1 = it.x1 + DocTheme.QUOTE_INDENT,
                y0 = it.y0 + offsetY,
                y1 = it.y1 + offsetY,
                container = it.container?.let { c -> c + baseContainer },
            )
        }
        inner.containers.mapTo(containers) {
            it.copy(
                x0 = it.x0 + DocTheme.QUOTE_INDENT,
                x1 = it.x1 + DocTheme.QUOTE_INDENT,
                y0 = it.y0 + offsetY,
                y1 = it.y1 + offsetY,
            )
        }
        inner.embeds.mapTo(embeds) {
            it.copy(x = it.x + DocTheme.QUOTE_INDENT, y = it.y + offsetY)
        }
        inner.toc.mapTo(toc) { it.copy(y = it.y + offsetY) }
        y += inner.height + 4
    }


    /**
     * 表格：所有行一视同仁，不区分表头，靠网格线分隔。
     *
     * 每列按内容算宽度，格子统一加左右内边距；整张表比正文宽时不压缩，
     * 交给容器横向滚动。
     */
    private fun table(block: DocBlock.Table) {
        val rows = mutableListOf<List<List<DocSpan>>>()
        if (block.headers.isNotEmpty()) rows += block.headers
        rows += block.rows
        if (rows.isEmpty()) return
        val columns = rows.maxOf { it.size }
        if (columns == 0) return

        y += 5
        val pad = DocTheme.TABLE_CELL_PAD
        val content = IntArray(columns)
        rows.forEach { row ->
            for (c in 0 until columns) {
                val width = naturalWidth(row.getOrNull(c).orEmpty())
                if (width > content[c]) content[c] = width
            }
        }
        for (c in 0 until columns) content[c] = content[c].coerceAtLeast(1)

        val widths = IntArray(columns) { content[it] + pad * 2 }
        val total = widths.sum()
        val id = containers.size

        val tableTop = y
        rows.forEachIndexed { index, row ->
            emitRow(row, widths, content, block.aligns, id)
            if (index < rows.lastIndex) {
                rects += LaidRect(0, y, total, y + 1, DocTheme.TABLE_RULE, container = id)
            }
        }
        val tableBottom = y

        // 外框和列线：横线在顶部、底部，竖线按列累计位置画
        rects += LaidRect(0, tableTop, total, tableTop + 1, DocTheme.TABLE_RULE, container = id)
        rects += LaidRect(0, tableBottom, total, tableBottom + 1, DocTheme.TABLE_RULE, container = id)
        var x = 0
        for (c in 0..columns) {
            rects += LaidRect(x, tableTop, x + 1, tableBottom + 1, DocTheme.TABLE_RULE, container = id)
            if (c < columns) x += widths[c]
        }
        // 容器下沿多留 2 单位，否则表尾那根横线正好压在裁剪边界上会被切掉
        containers += LaidContainer(0, tableTop, maxWidth, tableBottom + 2, total)
        y = tableBottom + 7
    }

    private fun naturalWidth(spans: List<DocSpan>): Int = spans.sumOf { span ->
        val embed = span.embed
        if (embed != null) DocEmbeds.inlineWidth(embed, font) else measure(span.text, span.style, false)
    }

    /**
     * 画一整行表格：每个格子单独折行，行高取最高的那格，格子里的内容垂直居中，
     * 上下再各留一点内边距，避免文字贴住网格线。
     */
    private fun emitRow(
        cells: List<List<DocSpan>>,
        widths: IntArray,
        contentWidths: IntArray,
        aligns: List<ColumnAlign>,
        container: Int,
    ) {
        val pad = DocTheme.TABLE_CELL_PAD
        val rendered = ArrayList<List<LaidLine>>(widths.size)
        for (c in widths.indices) {
            val spans = cells.getOrNull(c).orEmpty()
            val cell = Builder(font, contentWidths[c])
            if (spans.isNotEmpty()) cell.wrap(tokenize(spans), 0, 0, DocTheme.TEXT)
            rendered += cell.result().lines
        }
        val maxLines = rendered.maxOfOrNull { it.size } ?: 0
        val contentHeight = maxLines * lineHeight
        val rowTop = y
        val padY = DocTheme.TABLE_CELL_PAD_Y
        var x = 0
        for (c in widths.indices) {
            val align = aligns.getOrElse(c) { ColumnAlign.LEFT }
            val cellLines = rendered[c]
            // 行高按最高的格子算，矮格子往下挪一半，视觉上就居中了
            val baseline = rowTop + padY + (contentHeight - cellLines.size * lineHeight) / 2 +
                    DocTheme.TABLE_TEXT_SHIFT
            cellLines.forEachIndexed { index, line ->
                val lineWidth = line.runs.lastOrNull()?.let { it.x + it.width } ?: 0
                val offset = when (align) {
                    ColumnAlign.CENTER -> (contentWidths[c] - lineWidth) / 2
                    ColumnAlign.RIGHT -> contentWidths[c] - lineWidth
                    ColumnAlign.LEFT -> 0
                }.coerceAtLeast(0)
                lines += LaidLine(
                    y = baseline + index * lineHeight,
                    height = line.height,
                    runs = line.runs.map { it.copy(x = it.x + x + pad + offset) },
                    container = container,
                )
            }
            x += widths[c]
        }
        y = rowTop + contentHeight + padY * 2
    }

    private fun image(block: DocBlock.Image) {
        y += 4
        val id = DocImages.resolve(docPath, block.src)
        val size = id?.let { DocImages.size(it) }
        if (id == null || size == null) {
            val note = DocSpan("图片未找到：" + block.src, SpanStyle(italic = true))
            wrap(tokenize(listOf(note)), 0, 0, DocTheme.MUTED)
            y += 6
            return
        }
        val (pixelWidth, pixelHeight) = size
        // 只缩小、不放大，避免小图被拉糊
        val scale = if (pixelWidth > maxWidth) maxWidth.toFloat() / pixelWidth else 1f
        val width = (pixelWidth * scale).toInt().coerceAtLeast(1)
        val height = (pixelHeight * scale).toInt().coerceAtLeast(1)
        val x = ((maxWidth - width) / 2).coerceAtLeast(0)
        images += LaidImage(x, y, width, height, id, block.alt)
        y += height + 6
    }

    /** 块级嵌入：高度问渲染器要，绘制留给屏幕层。 */
    private fun embedBlock(block: DocBlock.EmbedBlock) {
        val height = DocEmbeds.blockHeight(block.embed, maxWidth, font)
        y += 4
        embeds += LaidEmbed(0, y, maxWidth, height, block.embed)
        y += height + 6
    }

    private fun thematicBreak() {
        y += 8
        rects += LaidRect(0, y, maxWidth, y + 1, DocTheme.DIVIDER)
        y += 9
    }

    /**
     * 把一组 token 折成若干行。
     *
     * [firstIndent] 是首行文字起点，[contIndent] 是换行后的起点（列表续行要对齐文字）。
     */
    private fun wrap(
        tokens: List<DocSpan>,
        firstIndent: Int,
        contIndent: Int,
        color: Int,
        forceBold: Boolean = false,
        forceItalic: Boolean = false,
        prefix: LaidRun? = null,
        scale: Float = 1f,
        afterLastLine: (() -> Unit)? = null,
    ) {
        val scaledLineHeight = (font.lineHeight * scale).toInt() + DocTheme.LINE_GAP
        var lineTokens = mutableListOf<DocSpan>()
        var lineIndent = firstIndent
        var cursorX = firstIndent
        var pendingPrefix = prefix

        fun emit() {
            if (lineTokens.isEmpty() && pendingPrefix == null) return
            val runs = mutableListOf<LaidRun>()
            pendingPrefix?.let { runs += it }
            pendingPrefix = null
            var x = lineIndent
            var index = 0
            while (index < lineTokens.size) {
                val token = lineTokens[index]
                val embed = token.embed
                if (embed != null) {
                    val embedWidth = DocEmbeds.inlineWidth(embed, font)
                    runs += LaidRun(x = x, width = embedWidth, text = Component.empty(), link = null, embed = embed)
                    x += embedWidth
                    index++
                    continue
                }
                val style = token.style
                val builder = StringBuilder()
                var end = index
                while (end < lineTokens.size && lineTokens[end].style == style && lineTokens[end].embed == null) {
                    builder.append(lineTokens[end].text)
                    end++
                }
                val text = builder.toString()
                val spanScale = if (style.code) DocTheme.INLINE_CODE_SCALE else 1f
                val width = measureScaled(text, style, forceBold, scale, spanScale)
                runs += LaidRun(
                    x = x,
                    width = width,
                    text = runComponent(text, style, color, forceBold, forceItalic),
                    link = style.link,
                    scale = scale * spanScale,
                    code = style.code,
                )
                x += width
                index = end
            }
            lines += LaidLine(y, scaledLineHeight, runs)
            y += scaledLineHeight
        }

        for (raw in tokens) {
            val inlineEmbed = raw.embed
            if (inlineEmbed != null) {
                val embedWidth = DocEmbeds.inlineWidth(inlineEmbed, font)
                if (lineTokens.isNotEmpty() && cursorX + embedWidth > maxWidth) {
                    emit()
                    lineTokens = mutableListOf()
                    lineIndent = contIndent
                    cursorX = contIndent
                }
                lineTokens += raw
                cursorX += embedWidth
                continue
            }
            var text = raw.text
            if (text.isEmpty()) continue
            if (lineTokens.isEmpty() && text.isBlank()) continue
            val rawScale = if (raw.style.code) DocTheme.INLINE_CODE_SCALE else 1f
            var width = measureScaled(text, raw.style, forceBold, scale, rawScale)
            if (lineTokens.isNotEmpty() && cursorX + width > maxWidth) {
                emit()
                lineTokens = mutableListOf()
                lineIndent = contIndent
                cursorX = contIndent
            }
            // 单个 token 比整行还宽：按字符硬切
            while (cursorX + width > maxWidth && text.isNotEmpty()) {
                var take = 0
                var taken = 0
                while (take < text.length) {
                    val charWidth = measureScaled(text[take].toString(), raw.style, forceBold, scale, rawScale)
                    if (taken + charWidth > maxWidth - cursorX && take > 0) break
                    taken += charWidth
                    take++
                }
                if (take == 0) take = 1
                val head = text.substring(0, take)
                if (head.isNotBlank() || lineTokens.isNotEmpty()) {
                    lineTokens += DocSpan(head, raw.style)
                    cursorX += measureScaled(head, raw.style, forceBold, scale, rawScale)
                }
                emit()
                lineTokens = mutableListOf()
                lineIndent = contIndent
                cursorX = contIndent
                text = text.substring(take)
                width = measureScaled(text, raw.style, forceBold, scale, rawScale)
            }
            if (text.isNotEmpty()) {
                lineTokens += DocSpan(text, raw.style)
                cursorX += measureScaled(text, raw.style, forceBold, scale, rawScale)
            }
        }
        emit()
        afterLastLine?.invoke()
    }

    /** 中文按字断、西文按词断，空格留在词尾。 */
    private fun tokenize(spans: List<DocSpan>): List<DocSpan> {
        val out = mutableListOf<DocSpan>()
        for (span in spans) {
            if (span.embed != null) {
                out += span
                continue
            }
            val text = span.text
            val style = span.style
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (MarkdownParser.isCjk(c)) {
                    out += DocSpan(c.toString(), style)
                    i++
                    continue
                }
                var end = i
                while (end < text.length && !MarkdownParser.isCjk(text[end]) && text[end] != ' ') end++
                while (end < text.length && text[end] == ' ') end++
                out += DocSpan(text.substring(i, end), style)
                i = end
            }
        }
        return out
    }

    /** 按缩放测量宽度：标题放大、行内代码缩小都在这里一次性算掉。 */
    private fun measureScaled(text: String, style: SpanStyle, forceBold: Boolean, scale: Float, spanScale: Float): Int =
        (measure(text, style, forceBold) * scale * spanScale).toInt()

    private fun measure(text: String, style: SpanStyle, forceBold: Boolean): Int {
        val width = font.width(text)
        // MC 的粗体每个字多占一个像素
        return if (style.bold || forceBold) width + text.length else width
    }

    private fun runComponent(
        text: String,
        style: SpanStyle,
        color: Int,
        forceBold: Boolean,
        forceItalic: Boolean,
    ): Component {
        val resolvedColor = when {
            style.link != null -> DocTheme.LINK
            style.code -> DocTheme.INLINE_CODE_FG
            else -> color
        }
        var chatStyle = Style.EMPTY.withColor(resolvedColor)
        if (style.bold || forceBold) chatStyle = chatStyle.withBold(true)
        if (style.italic || forceItalic) chatStyle = chatStyle.withItalic(true)
        if (style.strike) chatStyle = chatStyle.withStrikethrough(true)
        if (style.link != null) chatStyle = chatStyle.withUnderlined(true)
        // 外部链接挂上和原版一样的点击事件，光标会变成手型；点击本身仍走界面的命中框。
        if (style.link != null && (style.link.startsWith("http://") || style.link.startsWith("https://"))) {
            runCatching { URI.create(style.link) }.getOrNull()?.let { uri ->
                chatStyle = chatStyle.withClickEvent(ClickEvent.OpenUrl(uri))
            }
        }
        return Component.literal(text).withStyle(chatStyle)
    }
}
