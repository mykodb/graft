package cn.mykodb.graft.docs.model

/**
 * 内联样式。
 *
 * [link] 非空表示这段文字可点击，值是 Markdown 里的原始目标（可能是相对路径、锚点或网址）。
 */
data class SpanStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val strike: Boolean = false,
    val link: String? = null,
)

/** 一段同一样式的文字。排版层会把它拆成行内的 run。 */
data class DocSpan(
    val text: String,
    val style: SpanStyle = SpanStyle(),
    /** 非空表示这一格不是文字，而是一个行内嵌入元素，比如 `<item id="..."/>`。 */
    val embed: Embed? = null,
)

/**
 * 文档里的嵌入元素：标签名 + 属性。
 *
 * 语法用的是 Markdown 本来就允许的内联 HTML，形如 `<item id="minecraft:diamond"/>`，
 * 但只认登记过的标签名，属性只认 `key="value"` 和裸 key（当开关）。
 */
data class Embed(val type: String, val attrs: Map<String, String> = emptyMap()) {
    fun attr(name: String): String? = attrs[name]
}

/** 列表项。[depth] 从 0 开始，用来做嵌套缩进；[marker] 是原始符号（- 或 1.）。 */
data class ListItem(
    val depth: Int,
    val marker: String,
    val spans: List<DocSpan>,
)

/**
 * 文档块。
 *
 * 只保留渲染真正需要的结构，不跟任何 Markdown 库的节点类型绑定，
 * 以后换解析器不用动 UI 代码。
 */
sealed interface DocBlock {
    data class Heading(val level: Int, val spans: List<DocSpan>) : DocBlock

    data class Paragraph(val spans: List<DocSpan>) : DocBlock

    data class CodeBlock(val language: String, val lines: List<String>) : DocBlock

    data class ListBlock(
        val ordered: Boolean,
        val start: Int,
        val items: List<ListItem>,
    ) : DocBlock

    data class Quote(val blocks: List<DocBlock>) : DocBlock

    /** 独占一行的嵌入元素，高度由渲染器给。 */
    data class EmbedBlock(val embed: Embed) : DocBlock

    /** 独占一行（或一段）的图片。[src] 是文档里的原始写法，[alt] 是方括号里的说明。 */
    data class Image(val alt: String, val src: String) : DocBlock

    /**
     * 表格。每个格子是一组内联 span，允许粗体、链接这些。
     * [aligns] 与表头列数一一对应，来自分隔行的冒号。
     */
    data class Table(
        val headers: List<List<DocSpan>>,
        val aligns: List<ColumnAlign>,
        val rows: List<List<List<DocSpan>>>,
    ) : DocBlock

    data object ThematicBreak : DocBlock
}

/** 表格列对齐。 */
enum class ColumnAlign { LEFT, CENTER, RIGHT }

/** 一篇解析完成的文档。[path] 是资源路径（形如 docs/guide.md），用来解析相对链接。 */
data class DocDocument(
    val title: String,
    val path: String,
    val blocks: List<DocBlock>,
)
