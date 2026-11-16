package cn.mykodb.graft.docs.embed

import cn.mykodb.graft.docs.layout.DocTheme
import cn.mykodb.graft.docs.model.Embed
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * 嵌入元素的绘制上下文。坐标是文档内容坐标，绘制时外层还压着文档的 pose 平移，
 * 渲染器只管按这里的坐标画。
 */
data class EmbedBox(
    val graphics: GuiGraphicsExtractor,
    val embed: Embed,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val font: Font,
    /** 行内嵌入：宽度只有一格，报错时画红框问号，不塞长文案。 */
    val inline: Boolean = false,
)

/** 块级嵌入：独占一行，自己决定占多高。 */
interface BlockEmbed {
    fun measure(embed: Embed, width: Int, font: Font): Int

    fun render(box: EmbedBox)
}

/** 行内嵌入：当一个大号的字排进段落里。 */
interface InlineEmbed {
    fun width(embed: Embed, font: Font): Int

    /** 绘制高度，排版时用它把内容在行内垂直居中。 */
    fun height(embed: Embed, font: Font): Int = 16

    /** 排版阶段预检：返回非空表示这个嵌入画不出来，段落尾部要把它列出来。 */
    fun errorOf(embed: Embed, font: Font): String? = null

    fun render(box: EmbedBox)
}

/**
 * 嵌入元素登记表。
 *
 * 解析层靠 [isKnown] 决定 `<tag ...>` 是嵌入还是普通文字，排版层靠 [blockHeight] /
 * [inlineWidth] 占位，屏幕靠 `render*` 画出来。没登记的标签一律当普通文字，
 * 不会把正文吞掉。
 */
object DocEmbeds {
    private const val ERROR_HEIGHT = 18

    private val blocks = LinkedHashMap<String, BlockEmbed>()
    private val inlines = LinkedHashMap<String, InlineEmbed>()
    private var defaultsRegistered = false

    private fun ensureDefaults() {
        if (defaultsRegistered) return
        defaultsRegistered = true
        blocks["item"] = ItemBlockEmbed
        blocks["recipe"] = RecipeBlockEmbed
        blocks["structure"] = StructureBlockEmbed
        blocks["entity"] = EntityBlockEmbed
        blocks["block"] = SingleBlockEmbed
        blocks["fluid"] = FluidBlockEmbed
        inlines["item"] = ItemInlineEmbed
        inlines["fluid"] = FluidInlineEmbed
    }

    fun register(type: String, block: BlockEmbed? = null, inline: InlineEmbed? = null) {
        ensureDefaults()
        if (block != null) blocks[type] = block
        if (inline != null) inlines[type] = inline
    }

    fun isKnown(type: String): Boolean {
        ensureDefaults()
        return blocks.containsKey(type) || inlines.containsKey(type)
    }

    fun blockHeight(embed: Embed, width: Int, font: Font): Int {
        ensureDefaults()
        return blocks[embed.type]?.measure(embed, width, font) ?: ERROR_HEIGHT
    }

    fun renderBlock(box: EmbedBox) {
        ensureDefaults()
        val renderer = blocks[box.embed.type]
        if (renderer == null) {
            renderError(box, "不支持的块：${box.embed.type}")
            return
        }
        renderer.render(box)
    }

    fun inlineWidth(embed: Embed, font: Font): Int {
        ensureDefaults()
        return inlines[embed.type]?.width(embed, font) ?: ERROR_HEIGHT
    }

    fun inlineHeight(embed: Embed, font: Font): Int {
        ensureDefaults()
        return inlines[embed.type]?.height(embed, font) ?: ERROR_HEIGHT
    }

    fun renderInline(box: EmbedBox) {
        ensureDefaults()
        val renderer = inlines[box.embed.type]
        if (renderer == null) {
            renderError(box, "不支持的行内元素：${box.embed.type}")
            return
        }
        renderer.render(box)
    }

    /** 出错也要看得见：红框 + 一行说明，绝不静默吞掉。 */
    private fun drawInlineBadge(box: EmbedBox) {
        val g = box.graphics
        val size = minOf(box.width, box.height)
        val x0 = box.x + (box.width - size) / 2
        val y0 = box.y + (box.height - size) / 2
        g.fill(x0, y0, x0 + size, y0 + size, DocTheme.ERROR_BG)
        g.fill(x0, y0, x0 + size, y0 + 1, DocTheme.ERROR)
        g.fill(x0, y0 + size - 1, x0 + size, y0 + size, DocTheme.ERROR)
        g.fill(x0, y0, x0 + 1, y0 + size, DocTheme.ERROR)
        g.fill(x0 + size - 1, y0, x0 + size, y0 + size, DocTheme.ERROR)
        val mark = net.minecraft.network.chat.Component.literal("?")
        g.centeredText(box.font, mark, x0 + size / 2, y0 + (size - box.font.lineHeight) / 2, DocTheme.ERROR_TEXT)
    }

    /** 排版阶段问一下这个行内嵌入能不能画，返回错误说明或 null。 */
    fun inlineError(embed: Embed, font: Font): String? {
        ensureDefaults()
        return inlines[embed.type]?.errorOf(embed, font)
    }

    fun renderError(box: EmbedBox, message: String) {
        val g = box.graphics
        // 行内塞不下说明：画一个红框加问号，具体原因走悬停提示框
        if (box.inline) {
            drawInlineBadge(box)
            return
        }
        g.fill(box.x, box.y, box.x + box.width, box.y + box.height, DocTheme.ERROR_BG)
        g.fill(box.x, box.y, box.x + box.width, box.y + 1, DocTheme.ERROR)
        g.fill(box.x, box.y + box.height - 1, box.x + box.width, box.y + box.height, DocTheme.ERROR)
        g.fill(box.x, box.y, box.x + 1, box.y + box.height, DocTheme.ERROR)
        g.fill(box.x + box.width - 1, box.y, box.x + box.width, box.y + box.height, DocTheme.ERROR)
        val textY = box.y + (box.height - box.font.lineHeight) / 2
        // 说明文字可能很长（比如带 id 的错误），按框宽截断，别画到框外。
        val usable = (box.width - 8).coerceAtLeast(16)
        val shown = if (box.font.width(message) <= usable) {
            message
        } else {
            box.font.plainSubstrByWidth(message, usable - box.font.width("…")) + "…"
        }
        g.text(box.font, shown, box.x + 4, textY, DocTheme.ERROR_TEXT, false)
    }
}
