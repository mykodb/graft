package cn.mykodb.graft.docs.search

import cn.mykodb.graft.docs.DocsSource
import cn.mykodb.graft.docs.model.DocBlock
import cn.mykodb.graft.docs.model.DocSpan
import cn.mykodb.graft.docs.parse.MarkdownParser
import net.minecraft.resources.Identifier

/**
 * 全库搜索。
 *
 * 索引按「小节」切：一个标题到下一个标题之间的正文算一节。
 * 这样命中之后不光知道是哪篇文档，还能直接滚到对应标题，
 * 不用再去猜命中的那一行在排版后的 y 是多少。
 */
object DocSearch {

    data class Hit(
        val doc: Identifier,
        val docTitle: String,
        /** 命中所在小节的标题，null 表示在文档开头、第一个标题之前。 */
        val section: String?,
        /** 用来展示的那一行，已经按命中位置裁过前后文。 */
        val snippet: String,
        /** 查询串在 [snippet] 里的起点，用来画高亮；-1 表示命中的是标题。 */
        val highlightStart: Int,
    )

    private data class Section(
        val doc: Identifier,
        val docTitle: String,
        val heading: String?,
        val text: String,
    )

    private var sections: List<Section> = emptyList()
    private var built = false

    /** 资源重载后调用，下次搜索时重建索引。 */
    fun invalidate() {
        built = false
        sections = emptyList()
    }

    fun search(query: String, limit: Int = 40): List<Hit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        build()
        val needle = q.lowercase()
        val hits = mutableListOf<Hit>()
        for (section in sections) {
            if (hits.size >= limit) break
            val heading = section.heading
            val textMatch = section.text.lowercase().indexOf(needle)
            val headingMatch = heading?.lowercase()?.contains(needle) == true
            if (!headingMatch && textMatch < 0) continue
            hits += when {
                textMatch >= 0 -> {
                    val snippet = window(section.text, textMatch, q.length)
                    Hit(section.doc, section.docTitle, heading, snippet.first, snippet.second)
                }

                else -> Hit(section.doc, section.docTitle, heading, section.text.take(60), -1)
            }
        }
        return hits
    }

    /** 以命中点为中心取一段前后文，尽量从词/句边界开始。 */
    private fun window(text: String, matchStart: Int, matchLength: Int): Pair<String, Int> {
        val before = 18
        val after = 42
        var start = (matchStart - before).coerceAtLeast(0)
        if (start > 0) start = text.lastIndexOf(' ', matchStart).takeIf { it >= 0 && it > start - 8 } ?: start
        val end = (matchStart + matchLength + after).coerceAtMost(text.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < text.length) "…" else ""
        val body = text.substring(start, end).replace('\n', ' ')
        return prefix + body + suffix to (matchStart - start + prefix.length)
    }

    private fun build() {
        if (built) return
        built = true
        val result = mutableListOf<Section>()
        DocsSource.all().filter { it.searchable }.forEach { entry ->
            val document = DocsSource.document(entry.id) ?: return@forEach
            var heading: String? = null
            var buffer = StringBuilder()

            fun flush() {
                val text = buffer.toString().trim()
                if (text.isNotEmpty() || heading != null) {
                    result += Section(entry.id, entry.title, heading, text)
                }
                buffer = StringBuilder()
            }

            document.blocks.forEach { block ->
                when (block) {
                    is DocBlock.Heading -> {
                        flush()
                        heading = MarkdownParser.plainText(block.spans)
                    }

                    else -> {
                        val text = blockText(block)
                        if (text.isNotEmpty()) {
                            if (buffer.isNotEmpty()) buffer.append(' ')
                            buffer.append(text)
                        }
                    }
                }
            }
            flush()
        }
        sections = result
    }

    private fun blockText(block: DocBlock): String = when (block) {
        is DocBlock.Paragraph -> spansText(block.spans)
        is DocBlock.ListBlock -> block.items.joinToString(" ") { spansText(it.spans) }
        is DocBlock.CodeBlock -> block.lines.joinToString(" ")
        is DocBlock.Table -> buildString {
            block.headers.forEach { cell ->
                append(spansText(cell))
                append(' ')
            }
            block.rows.forEach { row ->
                append(row.joinToString(" ") { cell -> spansText(cell) })
                append(' ')
            }
        }

        is DocBlock.Quote -> block.blocks.joinToString(" ") { blockText(it) }
        is DocBlock.Image -> block.alt
        is DocBlock.EmbedBlock -> block.embed.attr("id") ?: ""
        DocBlock.ThematicBreak, is DocBlock.Heading -> ""
    }

    private fun spansText(spans: List<DocSpan>): String = MarkdownParser.plainText(spans)
}
