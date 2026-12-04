package cn.mykodb.graft.client.ui

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import org.lwjgl.glfw.GLFW

/**
 * 可嵌入的仿终端面板：多行文本、滚动、可选的输入行、鼠标选区。
 *
 * 设备 UI 只要给它位置/尺寸/字体，然后调用 [render] 与 [keyPressed] / [charTyped] 即可；
 * 鼠标坐标用 [cellAt] 换成终端行列，[beginSelection] / [extendSelection] 做拖拽选择。
 */
class TerminalPanel(
    var x: Int,
    var y: Int,
    var width: Int,
    var height: Int,
    private val font: Font,
    var inputEnabled: Boolean = false,
    var prompt: String = "> ",
    var onSubmit: ((String) -> Unit)? = null,
    private val lineHeight: Int = 10,
    private val padding: Int = 6,
    private val charWidth: Int = 6,
) {

    private val lines = ArrayList<String>()
    private val input = StringBuilder()
    private var scroll = 0
    var cursorRow: Int = 0
    var cursorCol: Int = 0
    var showCursor: Boolean = false

    /** 鼠标悬停位置（屏幕坐标），用来判断悬停在哪个链接上。 */
    private var hoverX: Int = -1
    private var hoverY: Int = -1

    /** 当前悬停的链接，没有就是 null。 */
    var hoveredLink: String? = null
        private set

    /** DECSCUSR 光标形状：0 默认(竖线) / 1-2 方块 / 3-4 下划线 / 5-6 竖线。 */
    var cursorShape: Int = 0
    /** 光标闪烁；终端本地行为。 */
    var blink: Boolean = true
    private var cursorVisibleNow: Boolean = false

    /** 选区锚点和当前位置；行/列都从 1 起算，-1 表示没有选区。 */
    private var selAnchorRow = -1
    private var selAnchorCol = -1
    private var selRow = -1
    private var selCol = -1

    /** 这一帧的选中区间（行尾空白已裁掉）。 */
    private val selRangesNow = ArrayList<IntArray>()

    val cols: Int get() = ((width - padding * 2) / charWidth.coerceAtLeast(1)).coerceAtLeast(1)
    val rows: Int get() = ((height - padding * 2) / lineHeight.coerceAtLeast(1)).coerceAtLeast(1)

    fun setText(text: String) {
        lines.clear()
        text.split('\n').forEach { lines.add(it) }
        trim()
        scroll = 0
    }

    fun append(line: String) {
        lines.add(line)
        trim()
    }

    private fun trim() {
        while (lines.size > MAX_LINES) lines.removeAt(0)
    }

    // ---------------------------------------------------------------- 选区

    fun hasSelection(): Boolean = selAnchorRow > 0 && selRow > 0

    /** 只是点了一下（没拖动）：锚点就是当前格。 */
    fun isPointSelection(): Boolean =
        hasSelection() && selAnchorRow == selRow && selAnchorCol == selCol

    fun clearSelection() {
        selAnchorRow = -1
        selAnchorCol = -1
        selRow = -1
        selCol = -1
    }

    fun beginSelection(row: Int, col: Int) {
        selAnchorRow = row
        selAnchorCol = col
        selRow = row
        selCol = col
    }

    fun extendSelection(row: Int, col: Int) {
        if (selAnchorRow < 0) beginSelection(row, col) else {
            selRow = row
            selCol = col
        }
    }

    /** 选中的文本：原样复制，空格和换行都保留（终端默认行为）。 */
    fun selectionText(): String {
        val out = StringBuilder()
        var first = true
        for (range in selectionRanges()) {
            val line = lines.getOrNull(range[0] - 1) ?: ""
            if (!first) out.append('\n')
            first = false
            out.append(slice(line, range[1], range[2]))
        }
        return out.toString()
    }


    /** 每行选中的列区间 [row, from, to]：按拖拽的起点/终点原样取，中间行整行。 */
    private fun selectionRanges(): List<IntArray> {
        val sel = normalizedSelection() ?: return emptyList()
        val out = ArrayList<IntArray>()
        for (row in sel[0]..sel[2]) {
            val from = if (row == sel[0]) sel[1] else 1
            val to = if (row == sel[2]) sel[3] else cols
            if (to >= from) out.add(intArrayOf(row, from, to))
        }
        return out
    }

    private fun normalizedSelection(): IntArray? {
        if (!hasSelection()) return null
        var r1 = selAnchorRow
        var c1 = selAnchorCol
        var r2 = selRow
        var c2 = selCol
        if (r1 > r2 || (r1 == r2 && c1 > c2)) {
            val t = r1; r1 = r2; r2 = t
            val u = c1; c1 = c2; c2 = u
        }
        return intArrayOf(r1, c1, r2, c2)
    }

    private fun inSelection(row: Int, col: Int): Boolean {
        for (range in selRangesNow) {
            if (range[0] == row && col >= range[1] && col <= range[2]) return true
        }
        return false
    }

    /** 把一个字符画成 (字符, 列宽)，跳过 § 颜色码。 */
    private fun glyphs(line: String): List<Pair<Char, Int>> {
        val out = ArrayList<Pair<Char, Int>>()
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (ch == '\u00a7' && i + 1 < line.length) {
                when (line[i + 1]) {
                    'W' -> {
                        if (i + 2 < line.length) {
                            out.add(line[i + 2] to 2)
                            i += 3
                        } else i += 2
                    }
                    '!' -> i += if (i + 8 < line.length && line[i + 2] == '#') 9 else if (i + 2 < line.length) 3 else 2
                    '#' -> i += if (i + 7 < line.length) 8 else 2
                    'L' -> {
                        val end = line.indexOf("\u00a7:", i + 2)
                        i = if (end < 0) line.length else end + 2
                    }
                    'e' -> i += 2
                    else -> i += 2
                }
                continue
            }
            out.add(ch to 1)
            i++
        }
        return out
    }

    /** 按显示列取一段文字（1 起算，含两端），同时返回实际占的列宽。 */
    private fun sliceWithWidth(line: String, from: Int, to: Int): Pair<String, Int> {
        val out = StringBuilder()
        var width = 0
        var col = 1
        for ((ch, w) in glyphs(line)) {
            if (col > to) break
            if (col >= from) {
                out.append(ch)
                width += w
            }
            col += w
        }
        return out.toString() to width
    }

    /** 按显示列取一段文字（1 起算，含两端）。 */
    private fun slice(line: String, from: Int, to: Int): String = sliceWithWidth(line, from, to).first

    /** 鼠标坐标换成终端行列（1 起算）；clamp=true 时越界也贴边。 */
    /** 某个像素位置是不是超链接（OSC 8），是就返回 URL。 */
    fun linkAt(mouseX: Int, mouseY: Int): String? {
        val cell = cellAt(mouseX, mouseY) ?: return null
        val rowIndex = cell[0] - 1
        val targetCol = cell[1]
        val line = lines.getOrNull(rowIndex) ?: return null
        var link: String? = null
        var visible = 0
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (ch == '\u00a7' && i + 1 < line.length) {
                when (val code = line[i + 1]) {
                    'e' -> { link = null; i += 2 }
                    'L' -> {
                        val end = line.indexOf("\u00a7:", i + 2)
                        link = if (end < 0) line.substring(i + 2) else line.substring(i + 2, end)
                        i = if (end < 0) line.length else end + 2
                    }
                    'W' -> {
                        if (i + 2 < line.length) { visible += 2; i += 3 } else i += 2
                    }
                    '!' -> i += if (i + 8 < line.length && line[i + 2] == '#') 9 else if (i + 2 < line.length) 3 else 2
                    '#' -> i += if (i + 7 < line.length) 8 else 2
                    else -> i += 2
                }
                if (visible >= targetCol) return link
                continue
            }
            visible++
            if (visible >= targetCol) return link
            i++
        }
        return null
    }

    fun cellAt(mouseX: Int, mouseY: Int, clamp: Boolean = false): IntArray? {
        val left = x + padding
        val top = y + padding
        var col = (mouseX - left) / charWidth + 1
        var row = (mouseY - top) / lineHeight + 1
        if (clamp) {
            col = col.coerceIn(1, cols)
            row = row.coerceIn(1, rows)
            return intArrayOf(row, col)
        }
        if (mouseX < left || mouseY < top || col < 1 || col > cols || row < 1 || row > rows) return null
        return intArrayOf(row, col)
    }

    // ---------------------------------------------------------------- 渲染

    /** 鼠标移动时调用，更新悬停链接（没悬停在链接上就是 null）。 */
    fun setHover(mouseX: Int, mouseY: Int) {
        hoverX = mouseX
        hoverY = mouseY
    }

    fun render(graphics: GuiGraphicsExtractor) {
        cursorVisibleNow = showCursor && (!blink || (System.currentTimeMillis() / BLINK_MS) % 2L == 0L)
        hoveredLink = if (hoverX >= 0 && hoverY >= 0) linkAt(hoverX, hoverY) else null
        selRangesNow.clear()
        if (hasSelection()) selRangesNow.addAll(selectionRanges())
        graphics.fill(x, y, x + width, y + height, BACKGROUND)
        val totalRows = ((height - padding * 2) / lineHeight).coerceAtLeast(1)
        val outputRows = (totalRows - (if (inputEnabled) 1 else 0)).coerceAtLeast(0)
        val end = (lines.size - scroll).coerceIn(0, lines.size)
        val start = (end - outputRows).coerceAtLeast(0)
        var drawY = y + padding
        for (index in start until end) {
            drawLine(graphics, lines[index], drawY, index)
            drawY += lineHeight
        }
        if (inputEnabled) {
            var inputX = x + padding
            for (ch in (prompt + input.toString() + "_")) {
                graphics.text(font, ch.toString(), inputX, drawY, INPUT_COLOR, false)
                inputX += charWidth
            }
            drawY += lineHeight
        }
    }

    private fun drawLine(graphics: GuiGraphicsExtractor, line: String, drawY: Int, index: Int) {
        var color = TEXT_COLOR
        var background = 0 // 0 = 没设背景；ARGB 是负数，不能拿 >= 0 判断
        var bold = false
        var dim = false
        var underline = false
        var strike = false
        var conceal = false
        var italic = false
        var blink = false
        var link: String? = null
        var drawX = x + padding
        var visible = 0
        var cursorX = -1
        var i = 0
        val rowNumber = index + 1

        // 连续同样式、同宽度的字符攒成一段，最后一次性画：
        // 一屏 1872 格的 text() 调用能降到几十次。
        val run = StringBuilder()
        var runX = 0
        var runWidth = 0
        var runWide = false
        var runUnderline = false

        fun flush() {
            if (run.isEmpty()) return
            drawRun(
                graphics, run.toString(), runX, drawY, runWidth,
                color, bold, dim, runUnderline, strike, conceal, italic, blink,
            )
            run.setLength(0)
            runWidth = 0
        }

        while (i < line.length) {
            val ch = line[i]
            if (ch == '\u00a7' && i + 1 < line.length) {
                val code = line[i + 1]
                if (code == 'W' && i + 2 < line.length) {
                    val wideChar = line[i + 2]
                    if (run.isNotEmpty() && !runWide) flush()
                    if (run.isEmpty()) {
                        runX = drawX
                        runUnderline = underline || (link != null && link == hoveredLink)
                        runWide = true
                    }
                    if (cursorVisibleNow && index == cursorRow && visible == cursorCol) cursorX = drawX
                    if (background != 0) {
                        graphics.fill(drawX, drawY, drawX + charWidth * 2, drawY + lineHeight, background)
                    }
                    if (inSelection(rowNumber, visible + 1)) {
                        graphics.fill(drawX, drawY, drawX + charWidth * 2, drawY + lineHeight, SELECTION_COLOR)
                    }
                    run.append(wideChar)
                    runWidth += charWidth * 2
                    drawX += charWidth * 2
                    visible += 2
                    i += 3
                    continue
                }
                flush()
                if (code == '!') {
                    // 背景：§!x 调色板 / §!- 默认 / §!#rrggbb 真彩
                    if (i + 8 < line.length && line[i + 2] == '#') {
                        background = hexColor(line, i + 3)
                        i += 9
                    } else if (i + 2 < line.length) {
                        background = if (line[i + 2] == '-') 0 else colorOf(line[i + 2])
                        i += 3
                    } else {
                        i += 2
                    }
                    continue
                }
                if (code == '#' && i + 7 < line.length) {
                    color = hexColor(line, i + 2)
                    i += 8
                    continue
                }
                if (code == 'r') { color = TEXT_COLOR; i += 2; continue }
                if (code == 'e') { link = null; i += 2; continue }
                if (code == 'L') {
                    // §L<uri>§: —— 以 §: 结束，避免和后面的正文混淆
                    val end = line.indexOf("\u00a7:", i + 2)
                    link = if (end < 0) line.substring(i + 2) else line.substring(i + 2, end)
                    i = if (end < 0) line.length else end + 2
                    continue
                }
                if (code == 'l') { bold = false; dim = false; underline = false; strike = false; conceal = false; italic = false; blink = false; i += 2; continue }
                if (code == 'g') { bold = true; i += 2; continue }
                if (code == 'h') { dim = true; i += 2; continue }
                if (code == 'i') { underline = true; i += 2; continue }
                if (code == 'j') { strike = true; i += 2; continue }
                if (code == 'k') { conceal = true; i += 2; continue }
                if (code == 'n') { italic = true; i += 2; continue }
                if (code == 'm') { blink = true; i += 2; continue }
                color = colorOf(code)
                i += 2
                continue
            }

            if (run.isNotEmpty() && runWide) flush()
            if (run.isEmpty()) {
                runX = drawX
                runUnderline = underline || (link != null && link == hoveredLink)
            }
            if (cursorVisibleNow && index == cursorRow && visible == cursorCol) cursorX = drawX
            if (background != 0) {
                graphics.fill(drawX, drawY, drawX + charWidth, drawY + lineHeight, background)
            }
            if (inSelection(rowNumber, visible + 1)) {
                graphics.fill(drawX, drawY, drawX + charWidth, drawY + lineHeight, SELECTION_COLOR)
            }
            run.append(ch)
            runWidth += charWidth
            drawX += charWidth
            visible++
            i++
        }
        flush()

        if (cursorVisibleNow && index == cursorRow && visible == cursorCol) cursorX = drawX
        if (cursorVisibleNow && index == cursorRow && cursorX >= 0) {
            when (cursorShape) {
                1, 2 -> graphics.fill(cursorX, drawY, cursorX + charWidth, drawY + lineHeight, 0x80FFFFFF.toInt())
                3, 4 -> graphics.fill(cursorX, drawY + lineHeight - 2, cursorX + charWidth, drawY + lineHeight, 0xFFFFFFFF.toInt())
                else -> {
                    // 竖线：0.5 逻辑像素宽（GUI scale 2 下为 1 物理像素）
                    graphics.pose().pushMatrix()
                    graphics.pose().translate(cursorX.toFloat(), drawY.toFloat())
                    graphics.pose().scale(0.5f, 1.0f)
                    graphics.fill(0, 0, 1, lineHeight, 0xFFFFFFFF.toInt())
                    graphics.pose().popMatrix()
                }
            }
        }
    }

    /** 画一段同样式文字：粗体双描、变暗、下划线/删除线、隐藏、斜体、闪烁。 */
    private fun drawRun(
        graphics: GuiGraphicsExtractor,
        text: String,
        x: Int,
        y: Int,
        width: Int,
        color: Int,
        bold: Boolean,
        dim: Boolean,
        underline: Boolean,
        strike: Boolean,
        conceal: Boolean,
        italic: Boolean,
        blink: Boolean,
    ) {
        if (conceal) return
        // 闪烁：客户端每帧都重画，这一帧跳过就行，不用服务端重渲染/重发
        if (blink && (System.currentTimeMillis() / BLINK_MS) % 2L != 0L) return
        val tint = if (dim) dimmed(color) else color
        if (italic) {
            // 斜体只作用于半角：真正的意大利体是底边固定、顶边右移。
            val shear = ITALIC_SHEAR
            val shift = shear * lineHeight / 2f
            graphics.pose().pushMatrix()
            graphics.pose().translate(x + shift, y.toFloat())
            graphics.pose().m10 = -shear
            graphics.text(font, text, 0, 0, tint, false)
            graphics.pose().popMatrix()
        } else {
            graphics.text(font, text, x, y, tint, false)
        }
        if (bold) {
            // 半像素偏移再画一次，模拟粗体（MC 字体没有原生 bold）
            graphics.pose().pushMatrix()
            graphics.pose().translate(0.5f, 0f)
            graphics.text(font, text, x, y, tint, false)
            graphics.pose().popMatrix()
        }
        if (underline) graphics.fill(x, y + lineHeight - 1, x + width, y + lineHeight, tint)
        if (strike) graphics.fill(x, y + lineHeight / 2, x + width, y + lineHeight / 2 + 1, tint)
    }

    private fun dimmed(color: Int): Int {
        val a = color and 0xFF000000.toInt()
        val r = ((color shr 16 and 0xFF) * 0.6f).toInt()
        val g = ((color shr 8 and 0xFF) * 0.6f).toInt()
        val b = ((color and 0xFF) * 0.6f).toInt()
        return a or (r shl 16) or (g shl 8) or b
    }

    private fun hexColor(s: String, from: Int): Int = runCatching {
        0xFF000000.toInt() or s.substring(from, from + 6).toInt(16)
    }.getOrDefault(0xFFFFFFFF.toInt())

    private fun colorOf(code: Char): Int = when (code) {
        '0' -> 0xFF000000.toInt()
        '1' -> 0xFF0000AA.toInt()
        '2' -> 0xFF00AA00.toInt()
        '3' -> 0xFF00AAAA.toInt()
        '4' -> 0xFFAA0000.toInt()
        '5' -> 0xFFAA00AA.toInt()
        '6' -> 0xFFFFAA00.toInt()
        '7' -> 0xFFAAAAAA.toInt()
        '8' -> 0xFF555555.toInt()
        '9' -> 0xFF5555FF.toInt()
        'a' -> 0xFF55FF55.toInt()
        'b' -> 0xFF55FFFF.toInt()
        'c' -> 0xFFFF5555.toInt()
        'd' -> 0xFFFF55FF.toInt()
        'e' -> 0xFFFFFF55.toInt()
        'f' -> 0xFFFFFFFF.toInt()
        else -> TEXT_COLOR
    }

    fun keyPressed(event: KeyEvent): Boolean {
        if (!inputEnabled) return false
        when (event.key()) {
            GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                val line = input.toString()
                input.setLength(0)
                scroll = 0
                onSubmit?.invoke(line)
                return true
            }
            GLFW.GLFW_KEY_BACKSPACE -> {
                if (input.isNotEmpty()) input.setLength(input.length - 1)
                return true
            }
            GLFW.GLFW_KEY_UP -> {
                scroll = (scroll + 1).coerceAtMost((lines.size - 1).coerceAtLeast(0))
                return true
            }
            GLFW.GLFW_KEY_DOWN -> {
                scroll = (scroll - 1).coerceAtLeast(0)
                return true
            }
        }
        return false
    }

    fun charTyped(event: CharacterEvent): Boolean {
        if (!inputEnabled || !event.isAllowedChatCharacter()) return false
        input.append(event.codepointAsString())
        return true
    }

    private companion object {
        const val MAX_LINES = 200
        const val BACKGROUND = 0xE0101010.toInt()
        const val TEXT_COLOR = 0xFF7FE07F.toInt()
        const val INPUT_COLOR = 0xFF7FC0FF.toInt()
        const val SELECTION_COLOR = 0x8048A0FF.toInt()
        const val BLINK_MS = 500L

        /** 斜体倾角：每行高横向偏移的比例。 */
        const val ITALIC_SHEAR = 0.22f
    }
}