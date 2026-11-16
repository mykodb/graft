package cn.mykodb.graft.docs.ui

import cn.mykodb.graft.docs.embed.DocEmbeds
import cn.mykodb.graft.docs.embed.EmbedBox
import cn.mykodb.graft.docs.image.DocImages
import cn.mykodb.graft.docs.layout.DocLayout
import cn.mykodb.graft.docs.layout.DocTheme
import cn.mykodb.graft.docs.layout.LaidContainer
import cn.mykodb.graft.docs.layout.LaidLine
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier

private val CHECKMARK = Identifier.fromNamespaceAndPath("minecraft", "icon/checkmark")

/** 链接命中框（文档内容坐标，命中判定时再加滚动量）。 */
internal data class LinkHit(
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
    val target: String,
    /** 悬停提示里显示的文字：解析后的文档标题或外链地址。 */
    val display: String,
    /** 解析后找不到目标文档（或路径写坏）时为 true，提示用错误配色。 */
    val missing: Boolean = false,
    /** 属于哪个块级容器，命中时要把容器的横向滚动量减掉。 */
    val container: Int? = null,
)

/** 代码块右上角的复制按钮（屏幕坐标）。 */
internal data class CopyButton(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val text: String)

/** 正文视口矩形。 */
internal data class ContentArea(val x: Int, val y: Int, val width: Int, val height: Int)

/**
 * 正文视口：背景矩形、图片、块级嵌入、行与行内嵌入、代码块/表格容器、复制按钮、
 * 链接悬停与提示框。
 *
 * 每帧现建一个，吃进界面状态、吐回需要让界面知道的东西（复制按钮位置、悬停文案、
 * 是否该显示手型光标），自己不持有跨帧状态。
 */
internal class DocsContentPane(
    private val graphics: GuiGraphicsExtractor,
    private val font: Font,
    private val layout: DocLayout,
    private val area: ContentArea,
    private val scroll: Int,
    private val containerScroll: Map<Int, Float>,
    private val links: List<LinkHit>,
    private val copyFlashUntil: Long,
    private val lastCopiedText: String?,
    private val screenWidth: Int,
) {
    val copyBoxes = ArrayList<CopyButton>()
    var hoverError: String? = null
        private set
    var hoverLink: String? = null
        private set
    var hoverLinkMissing = false
        private set
    var pointingHand = false
        private set

    fun draw(mouseX: Int, mouseY: Int) {
        val laid = layout
        val outerX0 = area.x
        val outerY0 = area.y
        val outerX1 = area.x + area.width
        val outerY1 = area.y + area.height
        graphics.enableScissor(outerX0, outerY0, outerX1, outerY1)
        graphics.pose().pushMatrix()
        graphics.pose().translate(area.x.toFloat(), (area.y - scroll).toFloat())

        laid.pageRects.forEach { rect ->
            if (rect.y1 < scroll || rect.y0 > scroll + area.height) return@forEach
            graphics.fill(rect.x0, rect.y0, rect.x1, rect.y1, rect.color)
        }
        // 图片在正文层，跟着一起滚；纹理第一次绘制时才建
        laid.images.forEach { img ->
            if (img.y + img.height < scroll || img.y > scroll + area.height) return@forEach
            val texture = DocImages.texture(img.id)
            if (texture != null) {
                graphics.blit(texture, img.x, img.y, img.x + img.width, img.y + img.height, 0f, 1f, 0f, 1f)
            } else {
                graphics.fill(img.x, img.y, img.x + img.width, img.y + img.height, DocTheme.IMAGE_PLACEHOLDER)
            }
        }
        // 块级嵌入元素：坐标系已经在 pose 里，直接按文档坐标画
        laid.embeds.forEach { item ->
            if (item.y + item.height < scroll || item.y > scroll + area.height) return@forEach
            DocEmbeds.renderBlock(
                EmbedBox(graphics, item.embed, item.x, item.y, item.width, item.height, font),
            )
        }
        hoverError = null
        hoverLink = null
        hoverLinkMissing = false
        forEachVisibleLine(laid.pageLines) { line ->
            checkEmbedHover(line, mouseX, mouseY)
            drawLineRuns(graphics, line)
        }

        // 块级容器（代码块、表格）：各自裁剪、各自横向滚动。
        // scissor 是栈且会和上一层求交，所以必须成对 push/pop。
        laid.containers.forEachIndexed { index, box ->
            val viewportTop = box.y0 - scroll
            val viewportBottom = box.y1 - scroll
            if (viewportTop > area.height || viewportBottom < 0) return@forEachIndexed
            val offsetX = containerScroll[index] ?: 0f
            graphics.enableScissor(box.x0, box.y0, box.x1, box.y1)
            graphics.pose().pushMatrix()
            graphics.pose().translate(-offsetX, 0f)
            laid.containerRects[index].forEach { rect ->
                graphics.fill(rect.x0, rect.y0, rect.x1, rect.y1, rect.color)
            }
            forEachVisibleLine(laid.containerLines[index]) { line -> drawLineRuns(graphics, line) }
            graphics.pose().popMatrix()
            graphics.disableScissor()
            if (box.maxScrollX > 0) drawContainerBar(graphics, box, index)
        }

        // 代码块右上角的复制按钮：不跟横向滚动，单独在外层坐标画
        val buttons = ArrayList<CopyButton>()
        laid.containers.forEachIndexed { index, box ->
            val text = box.copyText ?: return@forEachIndexed
            if (box.y1 - scroll < 0 || box.y0 - scroll > area.height) return@forEachIndexed
            // 只在鼠标进到这块代码里时才显示按钮，平时不挡文字
            val inside = mouseX >= area.x && mouseX <= area.x + area.width &&
                    mouseY >= area.y - scroll + box.y0 && mouseY <= area.y - scroll + box.y1
            if (!inside) return@forEachIndexed
            val bx1 = box.x1 - 2
            val bx0 = bx1 - 14
            val by0 = box.y0 + 3
            val by1 = by0 + 14
            val hovered = mouseX >= area.x + bx0 && mouseX <= area.x + bx1 &&
                    mouseY >= area.y - scroll + by0 && mouseY <= area.y - scroll + by1
            graphics.fill(bx0, by0, bx1, by1, if (hovered) 0x40FFFFFF else 0x24FFFFFF)
            // 刚复制完的这一刻，按钮原地换成对勾，闪完自动变回图标
            val copied = copyFlashUntil > System.currentTimeMillis() && lastCopiedText == text
            if (copied) {
                val size = 10
                graphics.blitSprite(
                    RenderPipelines.GUI_TEXTURED,
                    CHECKMARK,
                    bx0 + (bx1 - bx0 - size) / 2,
                    by0 + (by1 - by0 - size) / 2,
                    size,
                    size,
                )
            } else {
                // 两个叠起来的方块就是复制图标
                graphics.fill(bx0 + 3, by0 + 4, bx0 + 10, by0 + 11, DocTheme.MUTED)
                graphics.fill(bx0 + 5, by0 + 2, bx0 + 12, by0 + 9, DocTheme.TEXT)
            }
            buttons += CopyButton(
                area.x + bx0,
                area.y - scroll + by0,
                area.x + bx1,
                area.y - scroll + by1,
                text,
            )
        }
        copyBoxes.clear()
        copyBoxes += buttons

        graphics.pose().popMatrix()
        graphics.disableScissor()

        // 指针停在链接上时给原版的手型光标（收藏家能做的只有这个，阴影是它写死的）
        val hoveredHit = links.firstOrNull { hit ->
            val scrolled = hit.container?.let { containerScroll[it]?.toInt() ?: 0 } ?: 0
            mouseX + scrolled >= hit.x0 && mouseX + scrolled <= hit.x1 &&
                    mouseY - area.y + scroll >= hit.y0 && mouseY - area.y + scroll <= hit.y1
        }
        val overCopy = copyBoxes.any { mouseX >= it.x0 && mouseX <= it.x1 && mouseY >= it.y0 && mouseY <= it.y1 }
        pointingHand = hoveredHit != null || overCopy
        hoverLink = hoveredHit?.display
        hoverLinkMissing = hoveredHit?.missing == true
        hoverError?.let { message -> drawTooltip(graphics, mouseX, mouseY, message) }
        hoverLink?.let { text -> drawTooltip(graphics, mouseX, mouseY, text, error = hoverLinkMissing) }
    }

    /** 行内嵌入画不出来时，鼠标停上去弹一个说明；正文里只留红框问号。 */
    private fun checkEmbedHover(line: LaidLine, mouseX: Int, mouseY: Int) {
        if (hoverError != null) return
        line.runs.forEach { run ->
            val embed = run.embed ?: return@forEach
            val height = DocEmbeds.inlineHeight(embed, font)
            val x0 = area.x + run.x
            val y0 = area.y - scroll + line.y - (height - font.lineHeight) / 2
            if (mouseX >= x0 && mouseX <= x0 + run.width && mouseY >= y0 && mouseY <= y0 + height) {
                hoverError = DocEmbeds.inlineError(embed, font)
            }
        }
    }

    private fun drawTooltip(
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        text: String,
        error: Boolean = true
    ) {
        val border = if (error) DocTheme.ERROR else DocTheme.ACCENT
        val textColor = if (error) DocTheme.ERROR_TEXT else DocTheme.TEXT
        val pad = 4
        val boxWidth = font.width(text) + pad * 2
        val boxHeight = font.lineHeight + pad * 2
        var x = mouseX + 10
        var y = mouseY - boxHeight - 6
        if (x + boxWidth > screenWidth - 4) x = screenWidth - boxWidth - 4
        if (y < 4) y = mouseY + 12
        graphics.fill(x, y, x + boxWidth, y + boxHeight, 0xF011141A.toInt())
        graphics.fill(x, y, x + boxWidth, y + 1, border)
        graphics.fill(x, y + boxHeight - 1, x + boxWidth, y + boxHeight, border)
        graphics.fill(x, y, x + 1, y + boxHeight, border)
        graphics.fill(x + boxWidth - 1, y, x + boxWidth, y + boxHeight, border)
        graphics.text(font, text, x + pad, y + pad, textColor, false)
    }

    /** 行按 y 排好序，二分出第一行可见的，再顺着画到视口底部为止。 */
    private inline fun forEachVisibleLine(lines: List<LaidLine>, action: (LaidLine) -> Unit) {
        if (lines.isEmpty()) return
        var low = 0
        var high = lines.size - 1
        var start = lines.size
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].y + lines[mid].height >= scroll) {
                start = mid
                high = mid - 1
            } else {
                low = mid + 1
            }
        }
        var index = start
        while (index < lines.size) {
            val line = lines[index]
            if (line.y - scroll > area.height) break
            action(line)
            index++
        }
    }

    private fun drawLineRuns(graphics: GuiGraphicsExtractor, line: LaidLine) {
        val top = line.y - scroll
        if (top + line.height < 0 || top > area.height) return
        line.runs.forEach { run ->
            val embed = run.embed
            if (embed != null) {
                val height = DocEmbeds.inlineHeight(embed, font)
                DocEmbeds.renderInline(
                    EmbedBox(
                        graphics = graphics,
                        embed = embed,
                        x = run.x,
                        y = line.y - (height - font.lineHeight) / 2,
                        width = run.width,
                        height = height,
                        font = font,
                        inline = true,
                    ),
                )
                return@forEach
            }
            val dy = if (run.scale < 1f) (font.lineHeight - font.lineHeight * run.scale) / 2f else 0f
            if (run.code) {
                graphics.fill(
                    run.x - 2,
                    line.y,
                    run.x + run.width + 2,
                    line.y + font.lineHeight,
                    DocTheme.INLINE_CODE_BG,
                )
            }
            if (run.scale == 1f) {
                // 关掉阴影：原版控件默认带阴影，正文里不需要
                graphics.text(font, run.text, run.x, line.y, 0xFFFFFFFF.toInt(), false)
            } else {
                graphics.pose().pushMatrix()
                graphics.pose().translate(run.x.toFloat(), line.y + dy)
                graphics.pose().scale(run.scale, run.scale)
                graphics.text(font, run.text, 0, 0, 0xFFFFFFFF.toInt(), false)
                graphics.pose().popMatrix()
            }
        }
    }

    /** 容器内容比可用宽度宽时，在容器底部画一条横向滚动条。 */
    private fun drawContainerBar(graphics: GuiGraphicsExtractor, box: LaidContainer, index: Int) {
        val maxVisibleY = scroll + area.height - 3
        val barY = (box.y1 - 3).coerceAtMost(maxVisibleY)
        if (barY < box.y0) return
        graphics.fill(box.x0, barY, box.x1, barY + 2, 0x24FFFFFF)
        val trackWidth = box.x1 - box.x0
        val thumbWidth = (trackWidth * trackWidth / box.contentWidth).coerceAtLeast(16)
        val maxShift = box.maxScrollX.toFloat()
        val shift = containerScroll[index] ?: 0f
        val position = if (maxShift <= 0f) 0f else (shift / maxShift).coerceIn(0f, 1f)
        val thumbX = box.x0 + ((trackWidth - thumbWidth) * position).toInt()
        graphics.fill(thumbX, barY, thumbX + thumbWidth, barY + 2, DocTheme.ACCENT)
    }

}
