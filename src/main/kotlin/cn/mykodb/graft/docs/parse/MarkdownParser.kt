package cn.mykodb.graft.docs.parse

import cn.mykodb.graft.docs.embed.DocEmbeds
import cn.mykodb.graft.docs.model.*

/**
 * 一个够用的 Markdown 解析器。
 *
 * 支持：标题、段落、围栏代码块、引用、有序/无序列表（含简单嵌套）、分隔线、表格、
 * 行内的粗体、斜体、行内代码、删除线、链接、图片（按链接渲染）、反斜杠转义。
 *
 * 不做：HTML、脚注、setext 标题、引用式链接。遇到不认识的行会当普通段落，
 * 宁可少解析也不要吞掉正文。
 */
object MarkdownParser {
    private val HEADING = Regex("""^\s{0,3}(#{1,6})\s+(.*?)\s*#*\s*$""")
    private val FENCE = Regex("""^\s*```\s*([^\s`]*)""")
    private val HR = Regex("""^\s{0,3}([-*_])(\s*\1){2,}\s*$""")
    private val QUOTE = Regex("""^\s{0,3}>\s?(.*)$""")
    private val LIST = Regex("""^(\s*)([-*+]|(\d{1,9})[.)])\s+(.*)$""")
    private val IMAGE_LINE = Regex("""^\s{0,3}!\[([^\]]*)\]\((\S+?)(?:\s+"[^"]*")?\)\s*$""")
    private val TAG_NAME = Regex("[A-Za-z][\\w-]*")
    private val ATTR = Regex("""([A-Za-z_][\w-]*)\s*(?:=\s*"([^"]*)")?""")
    private val TABLE_DIVIDER = Regex("""^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$""")

    /** 解析一篇文档。[path] 只用于记录来源和解析相对链接。 */
    fun parse(path: String, source: String): DocDocument {
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = parseBlocks(lines)
        val title = blocks.asSequence()
            .filterIsInstance<DocBlock.Heading>()
            .firstOrNull { it.level == 1 }
            ?.let { plainText(it.spans) }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: path.substringAfterLast('/').removeSuffix(".md")
        return DocDocument(title, path, blocks)
    }

    fun plainText(spans: List<DocSpan>): String = spans.joinToString("") { it.text }

    private fun parseBlocks(lines: List<String>): List<DocBlock> {
        val blocks = mutableListOf<DocBlock>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) {
                i++
                continue
            }

            val fence = FENCE.matchEntire(line)
            if (fence != null) {
                val language = fence.groupValues[1]
                val body = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    body += lines[i]
                    i++
                }
                if (i < lines.size) i++ // 收尾围栏
                blocks += DocBlock.CodeBlock(language, body)
                continue
            }

            // 表格：本行是表头、下一行必须是 |---|---| 分隔行，没有分隔行就不算表格。
            // 表头加粗是解析层写进内容样式的，排版层对所有行一视同仁
            if (looksLikeRow(line) && i + 1 < lines.size) {
                val next = lines[i + 1]
                if (TABLE_DIVIDER.matches(next)) {
                    val headers = splitRow(line)
                    if (headers.isNotEmpty()) {
                        val aligns = splitRow(next).map { cell ->
                            val trimmed = cell.trim()
                            when {
                                trimmed.startsWith(":") && trimmed.endsWith(":") -> ColumnAlign.CENTER
                                trimmed.endsWith(":") -> ColumnAlign.RIGHT
                                else -> ColumnAlign.LEFT
                            }
                        }
                        val columns = headers.size
                        i += 2
                        val rows = mutableListOf<List<List<DocSpan>>>()
                        while (i < lines.size) {
                            val row = lines[i]
                            if (row.isBlank() || !row.contains('|')) break
                            if (isBlockStart(row)) break
                            rows += normalizeCells(splitRow(row), columns).map { inline(it) }
                            i++
                        }
                        blocks += DocBlock.Table(
                            headers = boldCells(headers.map { inline(it) }),
                            aligns = aligns,
                            rows = rows,
                        )
                        continue
                    }
                }
            }

            val heading = HEADING.matchEntire(line)
            if (heading != null) {
                blocks += DocBlock.Heading(heading.groupValues[1].length, inline(heading.groupValues[2]))
                i++
                continue
            }

            if (HR.matches(line)) {
                blocks += DocBlock.ThematicBreak
                i++
                continue
            }

            // 整行只有一个嵌入标签：交给对应的渲染器，高度由它决定
            val embedBlock = parseEmbedBlock(line)
            if (embedBlock != null) {
                blocks += DocBlock.EmbedBlock(embedBlock)
                i++
                continue
            }

            // 整行只有一张图片：当成块级图片，交给排版层按图片自身宽高占位
            val image = IMAGE_LINE.matchEntire(line)
            if (image != null) {
                blocks += DocBlock.Image(image.groupValues[1].trim(), image.groupValues[2].trim())
                i++
                continue
            }

            if (QUOTE.matches(line)) {
                val inner = mutableListOf<String>()
                while (i < lines.size) {
                    val match = QUOTE.matchEntire(lines[i]) ?: break
                    inner += match.groupValues[1]
                    i++
                }
                blocks += DocBlock.Quote(parseBlocks(inner))
                continue
            }

            if (LIST.matches(line)) {
                val items = mutableListOf<ListItem>()
                var ordered = false
                var start = 1
                while (i < lines.size) {
                    val match = LIST.matchEntire(lines[i]) ?: break
                    val depth = match.groupValues[1].length / 2
                    val marker = match.groupValues[2]
                    val number = match.groupValues[3]
                    if (number.isNotEmpty()) {
                        ordered = true
                        if (items.isEmpty()) start = number.toIntOrNull() ?: 1
                    }
                    val parts = mutableListOf(match.groupValues[4])
                    i++
                    // 缩进的续行归到当前项
                    while (i < lines.size) {
                        val next = lines[i]
                        if (next.isBlank()) break
                        if (LIST.matches(next) || HEADING.matches(next) || FENCE.matches(next) ||
                            QUOTE.matches(next) || HR.matches(next) || isEmbedLine(next)
                        ) break
                        if (next.first().isWhitespace()) {
                            parts += next.trim()
                            i++
                        } else break
                    }
                    items += ListItem(depth, marker, inline(joinLines(parts)))
                }
                blocks += DocBlock.ListBlock(ordered, start, items)
                continue
            }

            // 段落：一直吃到空行或下一个块级标记
            val parts = mutableListOf<String>()
            while (i < lines.size) {
                val next = lines[i]
                if (next.isBlank()) break
                if (parts.isNotEmpty() && (HEADING.matches(next) || FENCE.matches(next) ||
                            QUOTE.matches(next) || LIST.matches(next) || HR.matches(next) || isEmbedLine(next))
                ) break
                parts += next.trim()
                i++
            }
            blocks += DocBlock.Paragraph(inline(joinLines(parts)))
        }
        return blocks
    }

    /** 行看起来像表格行：以 | 开头、至少两根竖线。 */
    private fun looksLikeRow(line: String): Boolean =
        line.trim().startsWith("|") && line.count { it == '|' } >= 2

    /** 会不会是别的块级结构，遇到就不再当表格行吃。 */
    private fun isBlockStart(line: String): Boolean =
        HEADING.matches(line) || FENCE.matches(line) || QUOTE.matches(line) ||
                LIST.matches(line) || HR.matches(line) || isEmbedLine(line)

    private fun isEmbedLine(line: String): Boolean = parseEmbedBlock(line) != null

    /** 整行只有一个登记过的标签才算块级，夹在文字里的按行内处理。 */
    private fun parseEmbedBlock(line: String): Embed? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("<") || !trimmed.endsWith(">")) return null
        return parseTag(trimmed, 0)?.takeIf { it.third == trimmed.length }?.let { Embed(it.first, it.second) }
    }

    /**
     * 解析 `<tag key="value" flag/>`。
     *
     * 返回标签名、属性、结束位置（'>' 之后）。标签名没登记过就返回 null，
     * 让调用方把这串字符原样当文字，避免把 `a < b` 这类内容误当成标签。
     */
    private fun parseTag(text: String, start: Int): Triple<String, Map<String, String>, Int>? {
        if (text.getOrNull(start) != '<') return null
        val end = findTagEnd(text, start + 1)
        if (end < 0) return null
        val inner = text.substring(start + 1, end)
        val name = TAG_NAME.matchAt(inner, 0) ?: return null
        if (!DocEmbeds.isKnown(name.value)) return null
        val attrs = LinkedHashMap<String, String>()
        var index = name.range.last + 1
        while (index < inner.length) {
            while (index < inner.length && inner[index].isWhitespace()) index++
            if (index >= inner.length) break
            if (inner[index] == '/') {
                index++; continue
            }
            val match = ATTR.matchAt(inner, index) ?: return null
            val key = match.groupValues[1]
            attrs[key] = if (match.value.contains('=')) match.groupValues[2] else ""
            index = match.range.last + 1
        }
        // 自闭合：<tag .../>；成对：<tag ...>标签文字</tag>，里面的文字当说明文字
        val selfClosing = inner.trimEnd().endsWith("/")
        if (!selfClosing) {
            val close = text.indexOf("</${name.value}>", end + 1)
            if (close >= 0) {
                val body = text.substring(end + 1, close).trim()
                if (body.isNotEmpty()) attrs["label"] = body
                return Triple(name.value, attrs, close + name.value.length + 3)
            }
        }
        return Triple(name.value, attrs, end + 1)
    }

    /** 表头加粗交给内容样式，排版层对所有行一视同仁。 */
    private fun boldCells(cells: List<List<DocSpan>>): List<List<DocSpan>> =
        cells.map { spans -> spans.map { span -> span.copy(style = span.style.copy(bold = true)) } }

    /** 按 | 拆一行，支持 \| 转义，去掉首尾竖线。 */
    private fun splitRow(line: String): List<String> {
        var text = line.trim()
        if (text.startsWith("|")) text = text.substring(1)
        if (text.endsWith("|")) text = text.dropLast(1)
        val cells = mutableListOf<String>()
        val buffer = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length && text[i + 1] == '|') {
                buffer.append("\\|")
                i += 2
                continue
            }
            if (c == '|') {
                cells += buffer.toString()
                buffer.clear()
                i++
                continue
            }
            buffer.append(c)
            i++
        }
        cells += buffer.toString()
        return cells.map { it.trim() }
    }

    /** 列数对齐：多了截掉，少了补空格子。 */
    private fun normalizeCells(raw: List<String>, columns: Int): List<String> {
        if (raw.size == columns) return raw
        if (raw.size > columns) return raw.subList(0, columns)
        return raw + List(columns - raw.size) { "" }
    }

    /** 段落内的软换行：中文之间直接接上，西文之间补一个空格。 */
    private fun joinLines(parts: List<String>): String {
        if (parts.isEmpty()) return ""
        val builder = StringBuilder(parts[0].trim())
        for (index in 1 until parts.size) {
            val chunk = parts[index].trim()
            if (chunk.isEmpty()) continue
            val prev = builder.lastOrNull() ?: ' '
            if (!isCjk(prev) && !isCjk(chunk.first())) builder.append(' ')
            builder.append(chunk)
        }
        return builder.toString()
    }

    private fun inline(text: String): List<DocSpan> {
        val out = mutableListOf<DocSpan>()
        inlineInto(text, SpanStyle(), out)
        return merge(out)
    }

    private fun inlineInto(text: String, base: SpanStyle, out: MutableList<DocSpan>) {
        val buffer = StringBuilder()

        fun flush() {
            if (buffer.isNotEmpty()) {
                out += DocSpan(buffer.toString(), base)
                buffer.setLength(0)
            }
        }

        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                buffer.append(text[i + 1])
                i += 2
                continue
            }
            if (c == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    flush()
                    out += DocSpan(text.substring(i + 1, end), base.copy(code = true))
                    i = end + 1
                    continue
                }
            }
            if (c == '<') {
                val tag = parseTag(text, i)
                if (tag != null) {
                    flush()
                    out += DocSpan("", base, Embed(tag.first, tag.second))
                    i = tag.third
                    continue
                }
                val end = text.indexOf('>', i + 1)
                if (end > i + 1) {
                    val url = text.substring(i + 1, end).trim()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        flush()
                        out += DocSpan(url, base.copy(link = url))
                        i = end + 1
                        continue
                    }
                }
            }
            if (text.startsWith("**", i) || text.startsWith("__", i)) {
                val marker = text.substring(i, i + 2)
                val end = text.indexOf(marker, i + 2)
                if (end > i + 2) {
                    flush()
                    inlineInto(text.substring(i + 2, end), base.copy(bold = true), out)
                    i = end + 2
                    continue
                }
            }
            if (text.startsWith("~~", i)) {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    flush()
                    inlineInto(text.substring(i + 2, end), base.copy(strike = true), out)
                    i = end + 2
                    continue
                }
            }
            if (c == '*' || c == '_') {
                val end = text.indexOf(c, i + 1)
                if (end > i + 1) {
                    flush()
                    inlineInto(text.substring(i + 1, end), base.copy(italic = true), out)
                    i = end + 1
                    continue
                }
            }
            if (c == '[' || (c == '!' && text.startsWith("![", i))) {
                val labelStart = if (c == '!') i + 2 else i + 1
                val labelEnd = text.indexOf(']', labelStart)
                if (labelEnd > labelStart && labelEnd + 1 < text.length && text[labelEnd + 1] == '(') {
                    val targetEnd = text.indexOf(')', labelEnd + 2)
                    if (targetEnd > labelEnd) {
                        val label = text.substring(labelStart, labelEnd)
                        val target = text.substring(labelEnd + 2, targetEnd).trim().substringBefore(' ')
                        flush()
                        if (c == '!') {
                            out += DocSpan(label.ifEmpty { target }, base.copy(italic = true, link = target))
                        } else {
                            inlineInto(label, base.copy(link = target), out)
                        }
                        i = targetEnd + 1
                        continue
                    }
                }
            }
            buffer.append(c)
            i++
        }
        flush()
    }

    private fun merge(spans: List<DocSpan>): List<DocSpan> {
        val out = mutableListOf<DocSpan>()
        for (span in spans) {
            // 行内嵌入没有文字，但不能被当成空 span 丢掉
            if (span.text.isEmpty() && span.embed == null) continue
            val last = out.lastOrNull()
            // 带嵌入的 span 不参与合并，否则会被并进相邻文字里丢掉
            if (last != null && last.embed == null && span.embed == null && last.style == span.style) {
                out[out.lastIndex] = last.copy(text = last.text + span.text)
            } else {
                out += span
            }
        }
        return out
    }

    /** 中文、日文、韩文、全角标点：排版时逐字断行，且软换行不补空格。 */
    fun isCjk(c: Char): Boolean = when (c) {
        in '\u4E00'..'\u9FFF', in '\u3400'..'\u4DBF', in '\u3040'..'\u30FF',
        in '\uAC00'..'\uD7AF', in '\u3000'..'\u303F', in '\uFF00'..'\uFFEF',
            -> true

        else -> false
    }
}

/** 找到标签的 `>`：跳过引号里的内容，属性值里出现 `>` 也不会被截断。 */
private fun findTagEnd(text: String, from: Int): Int {
    var quote: Char? = null
    var index = from
    while (index < text.length) {
        val char = text[index]
        when {
            quote != null -> if (char == quote) quote = null
            char == '"' || char == '\'' -> quote = char
            char == '>' -> return index
        }
        index++
    }
    return -1
}
