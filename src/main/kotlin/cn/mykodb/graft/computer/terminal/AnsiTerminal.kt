package cn.mykodb.graft.computer.terminal

/**
 * 最小的 ANSI 终端缓冲：
 *  - 80×24 网格、光标定位、清屏/清行；
 *  - SGR 前景色（30–37 / 90–97）映射成 § 颜色码；
 *  - 输出滚动。
 */
class AnsiTerminal(cols: Int = 80, rows: Int = 24) {

    var cols: Int = cols
        private set

    var rows: Int = rows
        private set

    private data class Cell(
        var ch: Char = ' ',
        var fg: Int = -1,
        var bg: Int = -1,
        var wide: Boolean = false,
        var continuation: Boolean = false,
        var reverse: Boolean = false,
        var fgRgb: Int = -1,
        var bgRgb: Int = -1,
        var bold: Boolean = false,
        var dim: Boolean = false,
        var italic: Boolean = false,
        var underline: Boolean = false,
        var strike: Boolean = false,
        var conceal: Boolean = false,
        var blink: Boolean = false,
        var link: String? = null,
    )

    private var grid = Array(rows) { Array(cols) { Cell() } }

    /** 滚出屏幕的历史行（渲染好的字符串，含 § 码）。 */
    private val history = ArrayDeque<String>()

    /** 已经产生过的总行数；当前屏幕永远是最后 [rows] 行。 */
    private var totalRows = rows

    /** 当前屏幕第一行的绝对行号（贴底时的窗口位置）。 */
    val topLine: Int get() = totalRows - rows

    /** 能翻到的最上面一行。 */
    val minTop: Int get() = (topLine - history.size).coerceAtLeast(0)

    val scrollbackSize: Int get() = history.size
    var cursorRow: Int = 0
        private set
    var cursorCol: Int = 0
        private set

    /** 光标可见性（CSI ?25 h/l）。 */
    var cursorVisible: Boolean = true
        private set

    /** 程序是否要鼠标上报（xterm ?1000/?1002/?1003 h/l）。 */
    var mouseReporting: Boolean = false
        private set

    private var fg = -1
    private var bg = -1

    /** SGR 文字属性（目前粗体/变暗/斜体/下划线/删除线/隐藏）。 */
    private var bold = false
    private var dim = false
    private var italic = false
    private var underline = false
    private var strike = false
    private var conceal = false
    private var blink = false

    /** OSC 52 写剪贴板：宿主接这个钩子（null = 不允许）。 */
    var onClipboardWrite: ((String) -> Unit)? = null

    /** OSC 52 读剪贴板：宿主接这个钩子，拿到内容后调 [supplyClipboard]。 */
    var onClipboardQuery: (() -> Unit)? = null

    /** OSC 3008：systemd shell 集成上报的会话上下文。 */
    var sessionUser: String = ""
        private set
    var sessionHost: String = ""
        private set
    var sessionCwd: String = ""
        private set

    /** 清掉会话级信息（标题、USER@HOST、cwd）；回到 shell 时用。 */
    fun clearSession() {
        title = ""
        sessionUser = ""
        sessionHost = ""
        sessionCwd = ""
    }

    /** OSC 133：每条命令提示符的起始绝对行号（新→旧在尾部）。 */
    private val promptMarks = ArrayDeque<Int>()

    /** OSC 9 通知：预留接口，宿主可以接 [onNotification] 自己决定怎么展示。 */
    var lastNotification: String = ""
        private set
    var onNotification: ((String) -> Unit)? = null

    /** 程序设置的窗口标题（OSC 0/2）。 */
    var title: String = ""
        private set

    /** ANSI 16 色调色板覆盖（OSC 4）。 */
    private val paletteOverride = HashMap<Int, Int>()

    /** 默认前景/背景（OSC 10/11）。 */
    private var defaultFgRgb: Int = -1
    private var defaultBgRgb: Int = -1

    /** OSC 8 打开的当前超链接（null = 无）。 */
    private var currentLink: String? = null

    /** 括号粘贴（?2004）。 */
    private var bracketedPaste = false

    /** 256 色/真彩：>=0 时优先于调色板色，值就是 0xRRGGBB。 */
    private var fgRgb = -1
    private var bgRgb = -1

    /** SGR 7 反显（VT100 的"选中/状态栏"画法）。 */
    private var reverse = false

    /** 滚动区（DECSTBM），闭区间；默认整屏。 */
    private var scrollTop = 0
    private var scrollBottom = rows - 1

    /** 查询应答的出口（DSR/DA/窗口尺寸）；没有接就丢弃。 */
    var onReply: ((String) -> Unit)? = null

    /** IRM 插入模式。 */
    private var insertMode = false
    /** DECAWM 自动换行。 */
    private var autoWrap = true
    /** DECOM 原点模式（CUP 相对滚动区）。 */
    private var originMode = false
    /** G0 是否指定成 DEC 特殊图形字符集（ESC ( 0）。 */
    private var graphicsCharset = false
    /** 制表位，默认每 8 列一个。 */
    private var tabStops = BooleanArray(cols) { it % 8 == 0 }
    /** REP（CSI b）重复的上一个字符。 */
    private var lastChar: Char = ' '
    private var lastCharFg = -1
    private var lastCharBg = -1
    private var lastCharFgRgb = -1
    private var lastCharBgRgb = -1
    private var lastCharWide = false
    /** 光标形状（DECSCUSR，CSI Ps SP q）：0 默认 / 1-2 方块 / 3-4 下划线 / 5-6 竖线。 */
    var cursorShape: Int = 0
        private set

    /** 宿主拿到剪贴板内容后回调：按 OSC 52 格式回给程序。 */
    fun supplyClipboard(text: String) {
        val encoded = java.util.Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        onReply?.invoke("\u001b]52;c;" + encoded + "\u001b\\")
    }

    /** 最近若干条命令的提示符行号（绝对行号，老的在前）。 */
    fun promptMarks(): List<Int> = promptMarks.toList()

    /** 程序是否在备用屏（全屏程序，如 vim/less）。 */
    val isAltScreen: Boolean get() = savedGrid != null

    /** 程序是否开了括号粘贴（?2004）。 */
    val bracketedPasteEnabled: Boolean get() = bracketedPaste

    /** 程序是否开了 SGR 鼠标（?1006）。 */
    var mouseSgr: Boolean = false
        private set

    /** ESC 7 / ESC 8 保存与恢复的位置和属性（和备用屏那组分开）。 */
    private var decRow = 0
    private var decCol = 0
    private var decFg = -1
    private var decBg = -1
    private var decReverse = false

    /** 写满最后一列后不立即换行，等下一个字符（真实终端的 deferred wrap）。 */
    private var pendingWrap = false

    /** 备用屏幕（编辑器等 TUI 用）：保存主屏，退出时恢复。 */
    private var savedGrid: Array<Array<Cell>>? = null
    private var savedRow = 0
    private var savedCol = 0
    private var savedFg = -1

    fun clear() {
        for (row in grid) for (cell in row) {
            cell.ch = ' '
            cell.fg = -1
            cell.bg = -1
            cell.wide = false
            cell.continuation = false
            cell.reverse = false
            cell.fgRgb = -1
            cell.bgRgb = -1
            cell.bold = false
            cell.dim = false
            cell.italic = false
            cell.underline = false
            cell.strike = false
            cell.conceal = false
            cell.blink = false
            cell.link = null
        }
        cursorRow = 0
        cursorCol = 0
        fg = -1
        bg = -1
        fgRgb = -1
        bgRgb = -1
        reverse = false
        pendingWrap = false
    }

    /** 上次 write 末尾没写完的转义序列（PTY 分块读取会从中间断开）。 */
    private val pending = StringBuilder()

    fun write(text: String) {
        // 拼上上一块残留，保证转义序列不会跨块被截断、载荷被当文本打出来
        val input: String = if (pending.isEmpty()) text else {
            val merged = pending.toString() + text
            pending.setLength(0)
            merged
        }
        var index = 0
        while (index < input.length) {
            val ch = input[index]
            if (ch == '\u001b') {
                // ESC 序列必须整体吞掉，否则载荷会当普通字符打到屏幕上
                val seqEnd = sequenceEnd(input, index)
                if (seqEnd < 0) {
                    // 序列还没收完：整段留到下一次 write（上限 64K，防止程序发坏包撑爆内存）
                    if (input.length - index <= PENDING_LIMIT) {
                        pending.append(input, index, input.length)
                    }
                    return
                }
                when (input[index + 1]) {
                    '[' -> {
                        val end = findCsiEnd(input, index + 2)
                        if (end == -1) break
                        handleCsi(input.substring(index + 2, end), input[end])
                        index = end + 1
                        continue
                    }
                    ']' -> {
                        // OSC：吃到 BEL 或 ST（ESC \）为止
                        val end = findStringEnd(input, index + 2)
                        if (end == -1) break
                        handleOsc(input.substring(index + 2, end))
                        index = if (input[end] == '\u0007') end + 1 else end + 2
                        continue
                    }
                    'P', '^', '_' -> {
                        // DCS / PM / APC：同样吃到 ST
                        val end = findStringEnd(input, index + 2)
                        if (end == -1) break
                        index = if (input[end] == '\u0007') end + 1 else end + 2
                        continue
                    }
                    '(', ')', '*', '+', '-', '.', '/' -> {
                        // 字符集指定：ESC ( 0 = DEC 图形字符集，ESC ( B = ASCII
                        val designator = if (index + 2 < input.length) input[index + 2] else 'B'
                        if (input[index + 1] == '(') graphicsCharset = designator == '0'
                        index += 3
                        continue
                    }
                    'M' -> {
                        // RI：反向索引（顶行往下滚）
                        if (cursorRow == scrollTop) scrollRegionDown(1) else if (cursorRow > 0) cursorRow--
                        pendingWrap = false
                        index += 2
                        continue
                    }
                    'D' -> {
                        // IND：下移一行，到底滚
                        if (cursorRow == scrollBottom) scrollRegionUp(1) else if (cursorRow < rows - 1) cursorRow++
                        pendingWrap = false
                        index += 2
                        continue
                    }
                    'E' -> {
                        // NEL：下移一行并回车
                        if (cursorRow == scrollBottom) scrollRegionUp(1) else if (cursorRow < rows - 1) cursorRow++
                        cursorCol = 0
                        pendingWrap = false
                        index += 2
                        continue
                    }
                    'H' -> {
                        tabStops[cursorCol] = true
                        index += 2
                        continue
                    }
                    'c' -> {
                        // RIS：全复位
                        resetTerminal()
                        index += 2
                        continue
                    }
                    '7' -> {
                        // DECSC：保存光标和属性
                        decRow = cursorRow
                        decCol = cursorCol
                        decFg = fg
                        decBg = bg
                        decReverse = reverse
                        index += 2
                        continue
                    }
                    '8' -> {
                        // DECRC：恢复光标和属性
                        cursorRow = decRow.coerceIn(0, rows - 1)
                        cursorCol = decCol.coerceIn(0, cols - 1)
                        fg = decFg
                        bg = decBg
                        reverse = decReverse
                        pendingWrap = false
                        index += 2
                        continue
                    }
                    else -> {
                        // 其它单字符序列：ESC =/M/c 等，整体丢弃
                        index += 2
                        continue
                    }
                }
            }
            when (ch) {
                '\n' -> {
                    // 换行永远下移一行；pendingWrap 只影响"下一个字符"，
                    // 不能吞掉显式的换行，否则 cat 长内容后提示符会盖住最后一行。
                    cursorRow++
                    if (cursorRow > scrollBottom) scrollUp()
                    pendingWrap = false
                    // LF 往前走一格但没到行首 = 程序想"续行"，此时必须顺手回到行首：
                    // 像 gsh 这种用 \n 换行的脚本，一行刚好折到边后列不复位，
                    // 下一段就会从第 N 列开始，错位一路累积下去（提示符越来越靠右）。
                    if (cursorCol != 0) cursorCol = 0
                }
                '\r' -> {
                    cursorCol = 0
                    pendingWrap = false
                }
                '\b' -> if (cursorCol > 0) {
                    cursorCol--
                    pendingWrap = false
                }
                '\t' -> {
                    var col = cursorCol + 1
                    while (col < cols && !tabStops[col]) col++
                    cursorCol = if (col < cols) col else cols - 1
                }
                else -> {
                    if (ch.code >= 32) {
                        if (pendingWrap) {
                            if (autoWrap) {
                                cursorCol = 0
                                cursorRow++
                                if (cursorRow > scrollBottom) scrollUp()
                            }
                            pendingWrap = false
                        }
                        val mapped = if (graphicsCharset) decGraphics(ch) else ch
                        if (mapped != ch) {
                            // 图形字符集只影响显示，宽度按 1 列
                            writeCell(cursorRow, cursorCol, mapped, false)
                            if (cursorCol == cols - 1) pendingWrap = true else cursorCol++
                            index++
                            continue
                        }
                        lastChar = ch
                        lastCharFg = fg
                        lastCharBg = bg
                        lastCharFgRgb = fgRgb
                        lastCharBgRgb = bgRgb
                        lastCharWide = isWide(ch)
                        if (insertMode) insertChars(1)
                        if (isWide(ch)) {
                            if (cursorCol >= cols - 1) {
                                cursorCol = 0
                                cursorRow++
                                if (cursorRow >= rows) scrollUp()
                            }
                            grid[cursorRow][cursorCol].ch = ch
                            grid[cursorRow][cursorCol].fg = fg
                            grid[cursorRow][cursorCol].bg = bg
                            grid[cursorRow][cursorCol].wide = true
                            grid[cursorRow][cursorCol].continuation = false
                            grid[cursorRow][cursorCol].reverse = reverse
                            grid[cursorRow][cursorCol].fgRgb = fgRgb
                            grid[cursorRow][cursorCol].bgRgb = bgRgb
                            grid[cursorRow][cursorCol].bold = bold
                            grid[cursorRow][cursorCol].italic = italic
                            grid[cursorRow][cursorCol].dim = dim
                            grid[cursorRow][cursorCol].underline = underline
                            grid[cursorRow][cursorCol].strike = strike
                            grid[cursorRow][cursorCol].conceal = conceal
                            grid[cursorRow][cursorCol].blink = blink
                            grid[cursorRow][cursorCol].link = currentLink
                            grid[cursorRow][cursorCol + 1].ch = ' '
                            grid[cursorRow][cursorCol + 1].fg = fg
                            grid[cursorRow][cursorCol + 1].bg = bg
                            grid[cursorRow][cursorCol + 1].continuation = true
                            grid[cursorRow][cursorCol + 1].reverse = reverse
                            grid[cursorRow][cursorCol + 1].fgRgb = fgRgb
                            grid[cursorRow][cursorCol + 1].bgRgb = bgRgb
                            grid[cursorRow][cursorCol + 1].bold = bold
                            grid[cursorRow][cursorCol + 1].italic = italic
                            grid[cursorRow][cursorCol + 1].dim = dim
                            grid[cursorRow][cursorCol + 1].underline = underline
                            grid[cursorRow][cursorCol + 1].strike = strike
                            grid[cursorRow][cursorCol + 1].conceal = conceal
                            grid[cursorRow][cursorCol + 1].blink = blink
                            grid[cursorRow][cursorCol + 1].link = currentLink
                            cursorCol += 2
                            if (cursorCol >= cols) {
                                pendingWrap = true
                                cursorCol = cols - 1
                            }
                        } else {
                            grid[cursorRow][cursorCol].ch = ch
                            grid[cursorRow][cursorCol].fg = fg
                            grid[cursorRow][cursorCol].bg = bg
                            grid[cursorRow][cursorCol].wide = false
                            grid[cursorRow][cursorCol].continuation = false
                            grid[cursorRow][cursorCol].reverse = reverse
                            grid[cursorRow][cursorCol].fgRgb = fgRgb
                            grid[cursorRow][cursorCol].bgRgb = bgRgb
                            grid[cursorRow][cursorCol].bold = bold
                            grid[cursorRow][cursorCol].italic = italic
                            grid[cursorRow][cursorCol].dim = dim
                            grid[cursorRow][cursorCol].underline = underline
                            grid[cursorRow][cursorCol].strike = strike
                            grid[cursorRow][cursorCol].conceal = conceal
                            grid[cursorRow][cursorCol].blink = blink
                            grid[cursorRow][cursorCol].link = currentLink
                            if (cursorCol == cols - 1) {
                                pendingWrap = true
                            } else {
                                cursorCol++
                            }
                        }
                    }
                }
            }
            index++
        }
    }

    /**
     * 渲染一个窗口：默认贴底（当前屏幕）；[atTop] 是窗口第一行的绝对行号，
     * 用来往上翻历史，取值 [minTop]..[topLine]。
     */
    fun render(atTop: Int = topLine): String {
        val top = atTop.coerceIn(minTop, topLine)
        val builder = StringBuilder()
        for (row in 0 until rows) {
            val absolute = top + row
            if (absolute < topLine) {
                builder.append(history[absolute - minTop])
            } else {
                builder.append(renderRow(grid[absolute - topLine]))
            }
            if (row < rows - 1) builder.append('\n')
        }
        return builder.toString()
    }

    /** 只有贴着底部时才显示光标。 */
    fun cursorVisibleAt(atTop: Int): Boolean = atTop >= topLine

    /** 完全重置（重启时用）：屏幕和历史一起清掉。 */
    fun reset() {
        history.clear()
        totalRows = rows
        clear()
    }

    private fun renderRow(row: Array<Cell>): String {
        val line = StringBuilder()
        var lastFg = Long.MIN_VALUE
        var lastBg = Long.MIN_VALUE
        var lastAttr = 0
        var lastLink: String? = null
        for (cell in row) {
            if (cell.continuation) continue
            // SGR 7：前景/背景对调；两边都没设颜色时按白底黑字
            var fRgb = cell.fgRgb
            var fPal = cell.fg
            var bRgb = cell.bgRgb
            var bPal = cell.bg
            if (cell.reverse) {
                val t1 = fRgb; fRgb = bRgb; bRgb = t1
                val t2 = fPal; fPal = bPal; bPal = t2
                if (fRgb < 0 && fPal < 0) fPal = 7
                if (bRgb < 0 && bPal < 0) bPal = 0
            }
            val fgKey = colorKey(fRgb, fPal)
            val bgKey = colorKey(bRgb, bPal)
            if (fgKey != lastFg) {
                line.append('\u00a7')
                appendColor(line, fRgb, fPal, isBg = false)
                lastFg = fgKey
            }
            if (bgKey != lastBg) {
                line.append('\u00a7').append('!')
                appendColor(line, bRgb, bPal, isBg = true)
                lastBg = bgKey
            }
            val attr = attrMask(cell)
            if (attr != lastAttr) {
                // 每个属性一个两字符 token，避免和后面的正文首字母混淆
                line.append('\u00a7').append('l')
                if (attr and ATTR_BOLD != 0) line.append("\u00a7g")
                if (attr and ATTR_DIM != 0) line.append("\u00a7h")
                if (attr and ATTR_UNDERLINE != 0) line.append("\u00a7i")
                if (attr and ATTR_STRIKE != 0) line.append("\u00a7j")
                if (attr and ATTR_CONCEAL != 0) line.append("\u00a7k")
                if (attr and ATTR_ITALIC != 0) line.append("\u00a7n")
                if (attr and ATTR_BLINK != 0) line.append("\u00a7m")
                lastAttr = attr
            }
            if (cell.link != lastLink) {
                line.append('\u00a7').append('e')
                if (cell.link != null) line.append("\u00a7L").append(cell.link).append("\u00a7:")
                lastLink = cell.link
            }
            if (cell.wide) {
                line.append('\u00a7').append('W').append(cell.ch)
            } else {
                line.append(cell.ch)
            }
        }
        return line.toString()
    }

    private fun attrMask(cell: Cell): Int {
        var mask = 0
        if (cell.bold) mask = mask or ATTR_BOLD
        if (cell.dim) mask = mask or ATTR_DIM
        if (cell.underline) mask = mask or ATTR_UNDERLINE
        if (cell.strike) mask = mask or ATTR_STRIKE
        if (cell.conceal) mask = mask or ATTR_CONCEAL
        if (cell.blink) mask = mask or ATTR_BLINK
        if (cell.italic) mask = mask or ATTR_ITALIC
        return mask
    }

    private fun colorKey(rgb: Int, pal: Int): Long = when {
        rgb >= 0 -> (2L shl 40) or (rgb.toLong() and 0xFFFFFF)
        pal >= 0 -> (1L shl 40) or pal.toLong()
        else -> 0L
    }

    private fun appendColor(sb: StringBuilder, rgb: Int, pal: Int, isBg: Boolean) {
        when {
            rgb >= 0 -> sb.append('#').append(String.format("%06x", rgb and 0xFFFFFF))
            pal >= 0 -> sb.append(COLOR_CODES[pal.coerceIn(0, 15)])
            isBg -> sb.append('-')
            else -> sb.append('r')
        }
    }

    private fun scrollUp() {
        // 整屏滚动才进历史；设了滚动区（DECSTBM）就只在区内滚
        if (scrollTop == 0 && scrollBottom == rows - 1) {
            history.addLast(renderRow(grid[0]))
            if (history.size > HISTORY_LIMIT) history.removeFirst()
            totalRows++
        }
        scrollRegionUp(1)
        cursorRow = scrollBottom
        pendingWrap = false
    }

    /** 滚动区上滚 n 行（CSI S，也用于整屏滚动）。 */
    private fun scrollRegionUp(count: Int) {
        val height = scrollBottom - scrollTop + 1
        val n = count.coerceIn(0, height)
        if (n == 0) return
        repeat(n) {
            val first = grid[scrollTop]
            for (row in scrollTop until scrollBottom) grid[row] = grid[row + 1]
            grid[scrollBottom] = first
            blankRow(first)
        }
    }

    /** 滚动区下滚 n 行（CSI T）。 */
    private fun scrollRegionDown(count: Int) {
        val height = scrollBottom - scrollTop + 1
        val n = count.coerceIn(0, height)
        if (n == 0) return
        repeat(n) {
            val last = grid[scrollBottom]
            for (row in scrollBottom downTo scrollTop + 1) grid[row] = grid[row - 1]
            grid[scrollTop] = last
            blankRow(last)
        }
    }

    /** 改尺寸：保留左上角内容，重置滚动区和未完成的序列。 */
    fun resize(newCols: Int, newRows: Int) {
        if (newCols == cols && newRows == rows) return
        val newGrid = Array(newRows) { Array(newCols) { Cell() } }
        val copyRows = minOf(rows, newRows)
        val copyCols = minOf(cols, newCols)
        for (r in 0 until copyRows) for (c in 0 until copyCols) newGrid[r][c] = grid[r][c]
        grid = newGrid
        cols = newCols
        rows = newRows
        scrollTop = 0
        scrollBottom = rows - 1
        cursorRow = cursorRow.coerceIn(0, rows - 1)
        cursorCol = cursorCol.coerceIn(0, cols - 1)
        // 视口变高时 topLine 不能变成负数
        totalRows = maxOf(totalRows, rows)
        tabStops = BooleanArray(cols) { it % 8 == 0 }
        pending.setLength(0)
        pendingWrap = false
        history.clear()
    }

    /** RIS（ESC c）：把终端恢复到上电状态。 */
    private fun resetTerminal() {
        exitAltScreen()
        clear()
        scrollTop = 0
        scrollBottom = rows - 1
        originMode = false
        insertMode = false
        autoWrap = true
        graphicsCharset = false
        cursorVisible = true
        cursorShape = 0
        promptMarks.clear()
        mouseReporting = false
        mouseSgr = false
        tabStops.fill(false)
        var col = 0
        while (col < cols) {
            tabStops[col] = true
            col += 8
        }
    }

    private fun writeCell(row: Int, col: Int, ch: Char, wide: Boolean) {
        val cell = grid[row][col]
        cell.ch = ch
        cell.fg = fg
        cell.bg = bg
        cell.fgRgb = fgRgb
        cell.bgRgb = bgRgb
        cell.reverse = reverse
        cell.bold = bold
        cell.dim = dim
        cell.italic = italic
        cell.underline = underline
        cell.strike = strike
        cell.conceal = conceal
        cell.blink = blink
        cell.link = currentLink
        cell.wide = wide
        cell.continuation = false
    }

    /** DEC 特殊图形字符集（ESC ( 0）：把 q x l k m j 等映射成制表线。 */
    private fun decGraphics(ch: Char): Char = when (ch) {
        'j' -> '┘'; 'k' -> '┐'; 'l' -> '┌'; 'm' -> '└'
        'n' -> '┼'; 'q' -> '─'; 't' -> '├'; 'u' -> '┤'
        'v' -> '┴'; 'w' -> '┬'; 'x' -> '│'
        'f' -> '°'; 'g' -> '±'; 'y' -> '≤'; 'z' -> '≥'
        '`' -> '◆'; 'a' -> '▒'; '~' -> '·'
        else -> ch
    }

    private fun blankRow(row: Array<Cell>) {
        for (cell in row) {
            cell.ch = ' '
            cell.fg = -1
            cell.bg = -1
            cell.wide = false
            cell.continuation = false
            cell.reverse = false
            cell.fgRgb = -1
            cell.bgRgb = -1
            cell.bold = false
            cell.dim = false
            cell.italic = false
            cell.underline = false
            cell.strike = false
            cell.conceal = false
            cell.blink = false
            cell.link = null
        }
    }

    /** CSI L：在光标行插入 n 个空行，区内下移。 */
    private fun insertLines(count: Int) {
        if (cursorRow !in scrollTop..scrollBottom) return
        val n = count.coerceIn(0, scrollBottom - cursorRow + 1)
        repeat(n) {
            val last = grid[scrollBottom]
            for (row in scrollBottom downTo cursorRow + 1) grid[row] = grid[row - 1]
            grid[cursorRow] = last
            blankRow(last)
        }
        cursorCol = 0
    }

    /** CSI M：删除光标行起的 n 行，区内上移。 */
    private fun deleteLines(count: Int) {
        if (cursorRow !in scrollTop..scrollBottom) return
        val n = count.coerceIn(0, scrollBottom - cursorRow + 1)
        repeat(n) {
            val first = grid[cursorRow]
            for (row in cursorRow until scrollBottom) grid[row] = grid[row + 1]
            grid[scrollBottom] = first
            blankRow(first)
        }
        cursorCol = 0
    }

    /** CSI @：光标处插入 n 个空格，本行右移。 */
    private fun insertChars(count: Int) {
        val n = count.coerceIn(0, cols - cursorCol)
        if (n == 0) return
        val row = grid[cursorRow]
        for (col in cols - 1 downTo cursorCol + n) row[col] = row[col - n]
        for (col in cursorCol until cursorCol + n) {
            row[col] = Cell()
        }
    }

    /** CSI P：光标处删除 n 个字符，本行左移。 */
    private fun deleteChars(count: Int) {
        val n = count.coerceIn(0, cols - cursorCol)
        if (n == 0) return
        val row = grid[cursorRow]
        for (col in cursorCol until cols - n) row[col] = row[col + n]
        for (col in cols - n until cols) row[col] = Cell()
    }

    /** CSI X：把光标起 n 个字符清成空格（颜色保留）。 */
    private fun eraseChars(count: Int) {
        val n = count.coerceIn(0, cols - cursorCol)
        for (col in cursorCol until cursorCol + n) clearCell(grid[cursorRow][col])
    }

    /** 找 OSC/DCS 的结尾：BEL（0x07）或 ST（ESC \\），返回最后一个字节的下标。 */
    /**
     * 从 [start] 处的 ESC 开始，返回整个转义序列的结束下标（不含）；
     * 还没收完整（比如分块读取断开）返回 -1。
     */
    private fun sequenceEnd(text: String, start: Int): Int {
        if (start + 1 >= text.length) return -1
        return when (text[start + 1]) {
            '[' -> {
                var i = start + 2
                while (i < text.length && text[i] in '\u0020'..'?') i++
                if (i < text.length && text[i] in '@'..'~') i + 1 else -1
            }
            ']' -> stringEnd(text, start + 2)
            'P', '^', '_' -> stringEnd(text, start + 2)
            '(', ')', '*', '+', '-', '.', '/' -> if (start + 2 < text.length) start + 3 else -1
            else -> start + 2
        }
    }

    /** OSC/DCS 这类字符串序列：吃到 BEL 或 ST；没收完返回 -1。 */
    private fun stringEnd(text: String, from: Int): Int {
        var i = from
        while (i < text.length) {
            if (text[i] == '\u0007') return i + 1
            if (text[i] == '\u001b' && i + 1 < text.length && text[i + 1] == '\\') return i + 2
            i++
        }
        return -1
    }

    private fun findStringEnd(text: String, from: Int): Int {
        var index = from
        while (index < text.length) {
            val ch = text[index]
            if (ch == '\u0007') return index
            if (ch == '\u001b' && index + 1 < text.length && text[index + 1] == '\\') return index
            index++
        }
        return -1
    }

    private fun findCsiEnd(text: String, from: Int): Int {
        var index = from
        while (index < text.length) {
            val ch = text[index]
            if (ch in '@'..'~') return index
            index++
        }
        return -1
    }

    /** OSC 分派：目前只认超链接（8），其它整体忽略。 */
    /** OSC 分派：标题(0/2)、超链接(8)、调色板(4)、默认色(10/11/12)，其余忽略。 */
    private fun handleOsc(body: String) {
        var content = body
        if (content.endsWith("\u0007")) content = content.dropLast(1)
        if (content.endsWith("\u001b\\")) content = content.dropLast(2)
        val sep = content.indexOf(';')
        if (sep < 0) return
        val code = content.substring(0, sep)
        val rest = content.substring(sep + 1)
        when (code) {
            "0", "2" -> title = rest
            "8" -> {
                val parts = rest.split(';', limit = 2)
                val uri = if (parts.size == 2) parts[1] else ""
                currentLink = if (uri.isEmpty()) null else uri
            }
            "4" -> handlePalette(rest)
            "3008" -> {
                // 3008;key=value;key=value…（systemd 的 shell 集成）
                var user = ""
                var target = ""
                for (item in rest.split(';')) {
                    val eq = item.indexOf('=')
                    if (eq <= 0) continue
                    when (item.substring(0, eq)) {
                        "user" -> user = item.substring(eq + 1)
                        "targetuser" -> target = item.substring(eq + 1)
                        "hostname" -> sessionHost = item.substring(eq + 1)
                        "cwd" -> sessionCwd = item.substring(eq + 1)
                    }
                }
                sessionUser = if (target.isNotEmpty()) target else user
            }
            "52" -> {
                // 52;<targets>;<base64 或 ?>  —— 只支持剪贴板本身，targets 忽略
                val parts = rest.split(';', limit = 2)
                val data = parts.getOrElse(1) { "" }
                if (data == "?") {
                    onClipboardQuery?.invoke()
                } else {
                    runCatching { String(java.util.Base64.getDecoder().decode(data)) }
                        .onSuccess { onClipboardWrite?.invoke(it) }
                }
            }
            "9" -> {
                lastNotification = rest
                onNotification?.invoke(rest)
            }
            "133" -> {
                // 133;A = 提示符开始；P 是新版写法，同样视为命令起点
                val kind = rest.substringBefore(';')
                if (kind == "A" || kind == "P") {
                    promptMarks.addLast(totalRows)
                    while (promptMarks.size > PROMPT_MARK_LIMIT) promptMarks.removeFirst()
                }
            }
            "10" -> handleDefaultColor(10, rest)
            "11" -> handleDefaultColor(11, rest)
            "12" -> handleDefaultColor(12, rest)
        }
    }

    /** OSC 4;index;spec[;index;spec...]：spec 是 rgb:rr/gg/bb 或 ?（查询）。 */
    private fun handlePalette(rest: String) {
        val items = rest.split(';')
        var i = 0
        while (i + 1 < items.size) {
            val index = items[i].toIntOrNull() ?: break
            val spec = items[i + 1]
            if (spec == "?") {
                val rgb = paletteOverride[index] ?: ANSI_RGB.getOrElse(index) { 0 }
                onReply?.invoke("\u001b]4;" + index + ";" + rgbSpec(rgb) + "\u001b\\")
            } else {
                parseRgb(spec)?.let { if (index in 0..15) paletteOverride[index] = it }
            }
            i += 2
        }
    }

    /** OSC 10/11/12：默认前景/背景/光标色的设置与查询。 */
    private fun handleDefaultColor(code: Int, spec: String) {
        if (spec == "?") {
            val rgb = when (code) {
                10 -> if (defaultFgRgb >= 0) defaultFgRgb else paletteOverride[7] ?: ANSI_RGB[7]
                11 -> if (defaultBgRgb >= 0) defaultBgRgb else 0x000000
                else -> 0xFFFFFF
            }
            onReply?.invoke("\u001b]" + code + ";" + rgbSpec(rgb) + "\u001b\\")
            return
        }
        val rgb = parseRgb(spec) ?: return
        when (code) {
            10 -> defaultFgRgb = rgb
            11 -> defaultBgRgb = rgb
        }
    }

    private fun rgbSpec(rgb: Int): String {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return String.format("rgb:%02x%02x/%02x%02x/%02x%02x", r, r, g, g, b, b)
    }

    private fun parseRgb(spec: String): Int? {
        val body = spec.removePrefix("rgb:")
        if (body == spec) return null
        val parts = body.split('/')
        if (parts.size != 3) return null
        fun channel(s: String): Int? {
            val v = s.toIntOrNull(16) ?: return null
            // X11 写法：1 位(0-f) → 0xFF 级别；2 位 → 8 位；4 位 → 16 位
            return when (s.length) {
                1 -> v * 17
                2 -> v
                4 -> v shr 8
                else -> null
            }
        }
        val r = channel(parts[0]) ?: return null
        val g = channel(parts[1]) ?: return null
        val b = channel(parts[2]) ?: return null
        return (r shl 16) or (g shl 8) or b
    }

    private fun handleCsi(params: String, final: Char) {
        if (params.startsWith("?")) {
            val code = params.substring(1).split(';').firstOrNull()?.trim()
            if (code == "25") {
                cursorVisible = final == 'h'
                return
            }
            if (final == 'h' && (code == "1049" || code == "1047" || code == "47")) enterAltScreen()
            if (final == 'l' && (code == "1049" || code == "1047" || code == "47")) exitAltScreen()
            val on = final == 'h'
            if (code == "9" || code == "1000" || code == "1002" || code == "1003") mouseReporting = on
            if (code == "1006") mouseSgr = on
            if (code == "2004") bracketedPaste = on
            if (code == "7") autoWrap = on
            if (code == "6") {
                originMode = on
                cursorRow = if (on) scrollTop else 0
                cursorCol = 0
            }
            if (code == "1048") {
                if (on) { decRow = cursorRow; decCol = cursorCol } else {
                    cursorRow = decRow.coerceIn(0, rows - 1)
                    cursorCol = decCol.coerceIn(0, cols - 1)
                }
            }
            return
        }
        val values = params.split(';').mapNotNull { it.toIntOrNull() }
        if (final == 'h' || final == 'l') {
            val on = final == 'h'
            for (v in values) {
                when (v) {
                    4 -> insertMode = on      // IRM
                    20 -> {}                  // LNM：我们的 \n 本来就回车
                }
            }
            if (final == 'h' && values.isEmpty()) insertMode = true
            if (final == 'l' && values.isEmpty()) insertMode = false
            return
        }
        when (final) {
            'A' -> {
                pendingWrap = false
                cursorRow = (cursorRow - (values.firstOrNull() ?: 1)).coerceAtLeast(0)
            }
            'B' -> {
                pendingWrap = false
                cursorRow = (cursorRow + (values.firstOrNull() ?: 1)).coerceAtMost(rows - 1)
            }
            'C' -> {
                pendingWrap = false
                cursorCol = (cursorCol + (values.firstOrNull() ?: 1)).coerceAtMost(cols - 1)
            }
            'D' -> {
                pendingWrap = false
                cursorCol = (cursorCol - (values.firstOrNull() ?: 1)).coerceAtLeast(0)
            }
            'H', 'f' -> {
                pendingWrap = false
                val base = if (originMode) scrollTop else 0
                cursorRow = (base + (values.getOrNull(0) ?: 1) - 1).coerceIn(0, rows - 1)
                cursorCol = ((values.getOrNull(1) ?: 1) - 1).coerceIn(0, cols - 1)
            }
            'J' -> when (values.firstOrNull() ?: 0) {
                2, 3 -> clear()
                else -> {
                    for (col in cursorCol until cols) clearCell(grid[cursorRow][col])
                    for (row in cursorRow + 1 until rows) for (cell in grid[row]) clearCell(cell)
                }
            }
            'K' -> when (values.firstOrNull() ?: 0) {
                1 -> for (col in 0..cursorCol) clearCell(grid[cursorRow][col])
                2 -> for (col in 0 until cols) clearCell(grid[cursorRow][col])
                else -> for (col in cursorCol until cols) clearCell(grid[cursorRow][col])
            }
            'm' -> applySgr(values)
            'r' -> {
                // DECSTBM：设置滚动区（空参数 = 整屏）
                val top = (values.getOrNull(0) ?: 1) - 1
                val bottom = (values.getOrNull(1) ?: rows) - 1
                if (top in 0 until bottom && bottom <= rows - 1) {
                    scrollTop = top
                    scrollBottom = bottom
                } else if (values.isEmpty()) {
                    scrollTop = 0
                    scrollBottom = rows - 1
                }
                cursorRow = scrollTop
                cursorCol = 0
                pendingWrap = false
            }
            'S' -> scrollRegionUp(values.firstOrNull() ?: 1)
            'T' -> scrollRegionDown(values.firstOrNull() ?: 1)
            'L' -> insertLines(values.firstOrNull() ?: 1)
            'M' -> deleteLines(values.firstOrNull() ?: 1)
            '@' -> insertChars(values.firstOrNull() ?: 1)
            'P' -> deleteChars(values.firstOrNull() ?: 1)
            'X' -> eraseChars(values.firstOrNull() ?: 1)
            'G', '`' -> {
                pendingWrap = false
                cursorCol = ((values.firstOrNull() ?: 1) - 1).coerceIn(0, cols - 1)
            }
            'd' -> {
                pendingWrap = false
                val base = if (originMode) scrollTop else 0
                cursorRow = (base + (values.firstOrNull() ?: 1) - 1).coerceIn(0, rows - 1)
            }
            'E' -> {
                pendingWrap = false
                cursorRow++
                if (cursorRow > scrollBottom) scrollUp()
                cursorCol = 0
            }
            'F' -> {
                pendingWrap = false
                cursorRow = (cursorRow - (values.firstOrNull() ?: 1)).coerceAtLeast(0)
                cursorCol = 0
            }
            'a' -> {
                pendingWrap = false
                cursorCol = (cursorCol + (values.firstOrNull() ?: 1)).coerceAtMost(cols - 1)
            }
            'e' -> {
                pendingWrap = false
                cursorRow = (cursorRow + (values.firstOrNull() ?: 1)).coerceAtMost(rows - 1)
            }
            'I' -> {
                pendingWrap = false
                repeat(values.firstOrNull() ?: 1) {
                    var col = cursorCol + 1
                    while (col < cols && !tabStops[col]) col++
                    cursorCol = if (col < cols) col else cols - 1
                }
            }
            'Z' -> {
                pendingWrap = false
                repeat(values.firstOrNull() ?: 1) {
                    var col = cursorCol - 1
                    while (col > 0 && !tabStops[col]) col--
                    cursorCol = col.coerceAtLeast(0)
                }
            }
            'b' -> {
                // REP：重复上一个字符
                val n = values.firstOrNull() ?: 1
                repeat(n.coerceIn(0, cols)) {
                    if (cursorCol > cols - 1) return@repeat
                    if (isWide(lastChar) && cursorCol < cols - 1) {
                        writeCell(cursorRow, cursorCol, lastChar, wide = true)
                        writeCell(cursorRow, cursorCol + 1, ' ', wide = false)
                        grid[cursorRow][cursorCol + 1].continuation = true
                        cursorCol += 2
                    } else {
                        writeCell(cursorRow, cursorCol, lastChar, wide = false)
                        if (cursorCol == cols - 1) pendingWrap = true else cursorCol++
                    }
                }
            }
            's' -> {
                decRow = cursorRow; decCol = cursorCol
                decFg = fg; decBg = bg; decReverse = reverse
            }
            'u' -> {
                cursorRow = decRow.coerceIn(0, rows - 1)
                cursorCol = decCol.coerceIn(0, cols - 1)
                fg = decFg; bg = decBg; reverse = decReverse
                pendingWrap = false
            }
            'g' -> when (values.firstOrNull() ?: 0) {
                3 -> tabStops.fill(false)
                else -> tabStops[cursorCol] = false
            }
            'n' -> when (values.firstOrNull() ?: 0) {
                5 -> onReply?.invoke("\u001b[0n")
                6 -> onReply?.invoke("\u001b[" + (cursorRow + 1) + ";" + (cursorCol + 1) + "R")
            }
            'c' -> onReply?.invoke("\u001b[?1;2c")
            'q' -> {
                // DECSCUSR 带一个空格中间字节：CSI Ps SP q
                val shape = params.trim().toIntOrNull() ?: 0
                if (shape in 0..6) cursorShape = shape
            }
            't' -> when (values.firstOrNull() ?: 0) {
                18 -> onReply?.invoke("\u001b[8;" + rows + ";" + cols + "t")
                19 -> onReply?.invoke("\u001b[9;" + rows + ";" + cols + "t")
            }
        }
    }

    private fun enterAltScreen() {
        if (savedGrid != null) return
        savedGrid = Array(rows) { row -> Array(cols) { col -> grid[row][col].copy() } }
        savedRow = cursorRow
        savedCol = cursorCol
        savedFg = fg
        clear()
    }

    private fun exitAltScreen() {
        val saved = savedGrid ?: return
        for (row in 0 until rows) for (col in 0 until cols) grid[row][col] = saved[row][col]
        cursorRow = savedRow
        cursorCol = savedCol
        fg = savedFg
        savedGrid = null
    }

    private fun applySgr(values: List<Int>) {
        if (values.isEmpty()) {
            // CSI m（无参）等于 CSI 0 m：颜色 + 所有文字属性一起复位，
            // 漏掉任何一个都会让属性漏到后面的行（vim 大量用裸 \e[m）
            fg = -1
            bg = -1
            fgRgb = -1
            bgRgb = -1
            reverse = false
            bold = false
            dim = false
            italic = false
            underline = false
            strike = false
            conceal = false
            blink = false
            return
        }
        var i = 0
        while (i < values.size) {
            val value = values[i]
            // 扩展色：38;5;n / 38;2;r;g;b（前景），48;… 同理（背景）
            // 58/59 是下划线颜色，这里不消费参数的话 58;5;1 会被拆成 5(闪烁)+1(粗体)
            if ((value == 38 || value == 48 || value == 58) && i + 1 < values.size) {
                val bgMode = value == 48
                val underlineColor = value == 58
                when {
                    values[i + 1] == 5 && i + 2 < values.size -> {
                        if (!underlineColor) {
                            if (bgMode) setBg256(values[i + 2]) else setFg256(values[i + 2])
                        }
                        i += 3
                        continue
                    }
                    values[i + 1] == 2 && i + 4 < values.size -> {
                        if (!underlineColor) {
                            val rgb = (values[i + 2] shl 16) or (values[i + 3] shl 8) or values[i + 4]
                            if (bgMode) { setBgRgb(rgb) } else { setFgRgb(rgb) }
                        }
                        i += 5
                        continue
                    }
                }
                i += 2
                continue
            }
            when {
                value == 0 -> {
                    fg = -1; bg = -1; fgRgb = -1; bgRgb = -1; reverse = false
                    bold = false; dim = false; italic = false
                    underline = false; strike = false; conceal = false; blink = false
                }
                value == 1 -> bold = true
                value == 2 -> dim = true
                value == 3 -> italic = true
                value == 4 -> underline = true
                value == 5 || value == 6 -> blink = true
                value == 7 -> reverse = true
                value == 8 -> conceal = true
                value == 9 -> strike = true
                value == 21 || value == 22 -> { bold = false; dim = false }
                value == 23 -> italic = false
                value == 24 -> underline = false
                value == 25 -> blink = false
                value == 27 -> reverse = false
                value == 28 -> conceal = false
                value == 29 -> strike = false
                value == 39 -> { fg = -1; fgRgb = -1 }
                value == 49 -> { bg = -1; bgRgb = -1 }
                value in 30..37 -> setAnsiFg(value - 30)
                value in 90..97 -> setAnsiFg(value - 90 + 8)
                value in 40..47 -> setAnsiBg(value - 40)
                value in 100..107 -> setAnsiBg(value - 100 + 8)
            }
            i++
        }
    }

    /** 256 色：0–15 用标准调色板（和 30-37/90-97 一致），16+ 走 RGB。 */
    private fun setFg256(n: Int) {
        if (n in 0..7) { fg = ANSI_DARK[n]; fgRgb = -1 }
        else if (n in 8..15) { fg = ANSI_BRIGHT[n - 8]; fgRgb = -1 }
        else { fg = -1; fgRgb = xterm256Rgb(n) }
    }

    private fun setBg256(n: Int) {
        if (n in 0..7) { bg = ANSI_DARK[n]; bgRgb = -1 }
        else if (n in 8..15) { bg = ANSI_BRIGHT[n - 8]; bgRgb = -1 }
        else { bg = -1; bgRgb = xterm256Rgb(n) }
    }

    /** 16 色：程序用 OSC 4 覆盖过就按 RGB 画，否则走调色板码。 */
    private fun setAnsiFg(index: Int) {
        val override = paletteOverride[index]
        if (override != null) { fg = -1; fgRgb = override } else {
            fg = if (index < 8) ANSI_DARK[index] else ANSI_BRIGHT[index - 8]
            fgRgb = -1
        }
    }

    private fun setAnsiBg(index: Int) {
        val override = paletteOverride[index]
        if (override != null) { bg = -1; bgRgb = override } else {
            bg = if (index < 8) ANSI_DARK[index] else ANSI_BRIGHT[index - 8]
            bgRgb = -1
        }
    }

    private fun setFgRgb(rgb: Int) {
        if (rgb < 0) { fg = -1; fgRgb = -1 } else { fg = -1; fgRgb = rgb }
    }

    private fun setBgRgb(rgb: Int) {
        if (rgb < 0) { bg = -1; bgRgb = -1 } else { bg = -1; bgRgb = rgb }
    }

    /** xterm 256 色 → RGB；0–15 走基础调色板（返回 -1 表示用调色板色）。 */
    private fun xterm256Rgb(n: Int): Int {
        if (n < 0) return -1
        if (n < 16) return -1
        if (n < 232) {
            val idx = n - 16
            val steps = intArrayOf(0, 95, 135, 175, 215, 255)
            val r = steps[idx / 36]
            val g = steps[(idx % 36) / 6]
            val b = steps[idx % 6]
            return (r shl 16) or (g shl 8) or b
        }
        val gray = 8 + (n - 232) * 10
        return (gray shl 16) or (gray shl 8) or gray
    }

    private fun clearCell(cell: Cell) {
        cell.ch = ' '
        cell.fg = fg
        cell.bg = bg
        cell.wide = false
        cell.continuation = false
        cell.reverse = reverse
        cell.fgRgb = fgRgb
        cell.bgRgb = bgRgb
        // 擦除出来的格子不该带字面属性（下划线/粗体/斜体…），否则会残留
        cell.bold = false
        cell.dim = false
        cell.italic = false
        cell.underline = false
        cell.strike = false
        cell.conceal = false
        cell.blink = false
        cell.link = null
    }

    private fun isWide(ch: Char): Boolean = TerminalText.isWide(ch)

    private companion object {
        /** 未完成的转义序列最多缓存这么多字符。 */
        const val PENDING_LIMIT = 64 * 1024

        /** ANSI 16 色的默认 RGB，用来回答 OSC 4/10/11 查询。 */
        val ANSI_RGB = intArrayOf(
            0x000000, 0xAA0000, 0x00AA00, 0xAA5500, 0x0000AA, 0xAA00AA, 0x00AAAA, 0xAAAAAA,
            0x555555, 0xFF5555, 0x55FF55, 0xFFFF55, 0x5555FF, 0xFF55FF, 0x55FFFF, 0xFFFFFF,
        )

        const val PROMPT_MARK_LIMIT = 200

        const val ATTR_BOLD = 1
        const val ATTR_DIM = 2
        const val ATTR_UNDERLINE = 4
        const val ATTR_STRIKE = 8
        const val ATTR_CONCEAL = 16
        const val ATTR_ITALIC = 32
        const val ATTR_BLINK = 64

        const val HISTORY_LIMIT = 200

        const val COLOR_CODES = "0123456789abcdef"

        /** ANSI 30–37 → Minecraft 颜色码（0–15）。 */
        /**
         * 标准 ANSI 16 色正好等于 MC 的 16 色调色板，按下标映射：
         *   ANSI 黑/红/绿/黄/蓝/紫/青/白 → MC 0/4/2/6/1/5/3/7（暗）和 8/12/10/14/9/13/11/15（亮）。
         * 之前 30-37 映到亮色、90-97 按顺序映到 8..15，亮色顺序全错（ANSI 91=亮红，MC 9 却是蓝）。
         */
        val ANSI_DARK = intArrayOf(0, 4, 2, 6, 1, 5, 3, 7)
        val ANSI_BRIGHT = intArrayOf(8, 12, 10, 14, 9, 13, 11, 15)
    }
}
