package cn.mykodb.graft.client

import cn.mykodb.graft.client.ui.TerminalPanel
import cn.mykodb.graft.computer.ComputerInputPayload
import cn.mykodb.graft.computer.ComputerText
import cn.mykodb.graft.computer.terminal.TerminalInput
import cn.mykodb.graft.computer.terminal.TerminalRequest
import cn.mykodb.graft.computer.ComputerTerminalPayload
import cn.mykodb.graft.computer.ComputerTerminalRequestPayload
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.ConfirmLinkScreen
import net.minecraft.util.Util
import java.net.URI
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.neoforged.neoforge.client.network.ClientPacketDistributor
import org.lwjgl.glfw.GLFW
import java.util.Locale

/**
 * 计算机终端：状态、电量、多行输出、文件列表；没有编辑功能。
 */
class ComputerScreen(
    private val pos: BlockPos,
    private var entry: String,
    private var output: String,
    private var files: List<String>,
    private var power: Int,
    private var capacity: Int,
    private var status: String,
    private var editor: Boolean = false,
    private var cursorRow: Int = 0,
    private var cursorCol: Int = 0,
    private var cursorVisible: Boolean = true,
    private var cols: Int = 80,
    private var rows: Int = 24,
    enabled: Boolean = true,
) : Screen(Component.translatable("graft.computer.title")) {

    private lateinit var terminal: TerminalPanel

    /** 终端不可用（无终端模块 / 已关机）：不画面板。构造时就定好，避免首帧闪一下。 */
    private var disabled = !enabled
    private var refreshTimer = 0

    /** 顶部按钮：图标用 8×8 点阵，不用文字。 */
    private class IconButton(val action: Int, val rows: List<String>)

    private val buttons = listOf(
        IconButton(TerminalRequest.ACTION_TERMINATE, ICON_STOP),
        IconButton(TerminalRequest.ACTION_REBOOT, ICON_REBOOT),
        IconButton(TerminalRequest.ACTION_SHUTDOWN, ICON_POWER),
        IconButton(ACTION_CLOSE, ICON_CLOSE),
    )

    private fun iconX(index: Int): Int =
        leftPos() + imageWidth() - 8 - (buttons.size - index) * (ICON_SIZE + 4)

    /** 在标题行里垂直居中（HEADER_H 内）。 */
    private fun iconY(): Int = topPos() + (HEADER_H - ICON_SIZE) / 2

    private fun iconAt(mouseX: Int, mouseY: Int): IconButton? {
        if (mouseY < iconY() || mouseY >= iconY() + ICON_SIZE) return null
        for ((i, button) in buttons.withIndex()) {
            val x = iconX(i)
            if (mouseX >= x && mouseX < x + ICON_SIZE) return button
        }
        return null
    }

    private fun drawButton(graphics: GuiGraphicsExtractor, index: Int, hovered: Boolean) {
        val button = buttons[index]
        val x = iconX(index)
        val y = iconY()
        val color = if (hovered) ICON_HOVER else ICON_COLOR
        for ((row, line) in button.rows.withIndex()) {
            for (col in 0 until line.length) {
                if (line[col] != '#') continue
                graphics.fill(x + col, y + row, x + col + 1, y + row + 1, color)
            }
        }
    }

    /** 想看的窗口顶部（绝对行号）；-1 = 跟随底部。 */
    private var topLine = -1
    private var maxTop = 0
    private var minTop = 0
    /** 程序注册了 on("click")，鼠标事件交给它，不做本地选择。 */
    private var mouseMode = false
    /** 程序要的是 SGR(1006) 还是 X10 鼠标格式。 */
    private var mouseSgr = false
    /** 程序是否开启括号粘贴。 */
    private var bracketedPaste = false
    /** 渲染模式：0 服务端解析，1 客户端解析。 */
    private var renderMode = 0

    /** 当前前台是不是编辑器（决定 Ctrl+S 归谁）。 */
    private var editorOpen = false
    /** 客户端解析模式下的本地终端。 */
    private var localTerminal: cn.mykodb.graft.computer.terminal.AnsiTerminal? = null
    /** 客户端解析模式下的本地滚动位置。-1 = 贴底。 */
    private var localTop = -1
    /** 打开界面后先要一次完整重放。 */
    private var needsReplay = true
    /** 前台是否有程序占着屏幕（决定 Esc 归谁）。 */
    private var foregroundProgram = false
    /** 程序设置的窗口标题（OSC 0/2）。 */
    private var programTitle = ""
    /** OSC 133 命令起点（绝对行号）。 */
    private var promptMarks: IntArray = IntArray(0)
    /** OSC 3008 会话上下文。 */
    private var session = ""
    private var sessionCwd = ""
    /** 这次按下有没有发给服务端（抬起时配对用）。 */
    private var mouseDownSent = false


    override fun init() {
        super.init()
        terminal = TerminalPanel(
            x = panelX(),
            y = panelY(),
            width = panelW(),
            height = panelH(),
            font = TerminalFont.get(),
            inputEnabled = false,
            lineHeight = LINE_HEIGHT,
            charWidth = CHAR_WIDTH,
        )
        terminal.setText(output)
        terminal.cursorRow = cursorRow
        terminal.cursorCol = cursorCol
        terminal.showCursor = true
    }

    /** 终端面板尺寸。 */
    private fun powerComponent(): Component =
        Component.translatable("graft.computer.power", format(power), format(capacity))

    private fun powerLabel(): String = powerComponent().string

    private fun panelW(): Int = cols * CHAR_WIDTH + 12

    private fun panelH(): Int = rows * LINE_HEIGHT + 12

    /** 整个界面（头部 + 面板）的尺寸，按原版 GUI 惯例命名。 */
    private fun imageWidth(): Int = panelW()

    /** 尺寸固定（没有终端也保留占位），这样头部位置不会跳。 */
    private fun imageHeight(): Int = HEADER_H + panelH()

    private fun leftPos(): Int = (width - imageWidth()) / 2

    private fun topPos(): Int = (height - imageHeight()) / 2

    /** 终端面板左上角（头部下方）。 */
    private fun panelX(): Int = leftPos()

    private fun panelY(): Int = topPos() + HEADER_H

    /** 服务端推回新数据时，如果还是同一台计算机就原地更新。 */
    fun matches(target: BlockPos): Boolean = pos == target

    fun update(payload: ComputerTerminalPayload) {
        val view = payload.view
        // 终端未启用（关机 / 无头）：清屏、清选区、不画光标
        if (!view.enabled) {
            terminal.setText("")
            terminal.clearSelection()
            terminal.showCursor = false
            status = payload.status
            disabled = true
            return
        }
        // 关机/清屏后选区没意义，留着会出现一块高亮残留
        if (payload.status == "stopped" || view.output.isEmpty()) terminal.clearSelection()
        editorOpen = payload.editor
        renderMode = view.mode
        if (view.mode == MODE_CLIENT) {
            val local = localTerminal ?: cn.mykodb.graft.computer.terminal.AnsiTerminal(view.cols, view.rows).also {
                // 客户端解析模式下不回应答：一来一回至少一个服务器 tick（50ms），
                // 迟到的应答会被程序当按键（之前踩过），宁可让它等超时。
                localTerminal = it
            }
            if (local.cols != view.cols || local.rows != view.rows) local.resize(view.cols, view.rows)
            if (view.replay) {
                local.reset()
                localTop = -1
            }
            if (view.output.isNotEmpty()) local.write(view.output)
            val top = if (localTop < 0) local.topLine else localTop.coerceIn(local.minTop, local.topLine)
            terminal.setText(local.render(top))
            terminal.inputEnabled = false
            terminal.cursorRow = local.cursorRow
            terminal.cursorCol = local.cursorCol
            terminal.showCursor = local.cursorVisible && top >= local.topLine
            terminal.cursorShape = local.cursorShape
            maxTop = local.topLine
            minTop = local.minTop
            topLine = if (top >= local.topLine) -1 else top
            mouseMode = local.mouseReporting
            mouseSgr = local.mouseSgr || local.cols > 223
            bracketedPaste = local.bracketedPasteEnabled
            foregroundProgram = local.isAltScreen
            programTitle = local.title
            return
        }
        val previousOutput = output
        entry = payload.entry
        output = view.output
        files = payload.files.split('\n').filter { it.isNotBlank() }
        power = payload.power
        capacity = payload.capacity
        status = payload.status
        editor = payload.editor
        cursorRow = view.cursorRow
        cursorCol = view.cursorCol
        cursorVisible = view.cursorVisible
        maxTop = view.maxTop
        minTop = view.minTop
        mouseMode = view.mouse
        mouseSgr = view.mouseSgr
        bracketedPaste = view.bracketedPaste
        foregroundProgram = view.foregroundProgram
        programTitle = view.title
        promptMarks = view.prompts.split(',').mapNotNull { it.toIntOrNull() }.toIntArray()
        session = view.session
        sessionCwd = view.sessionCwd
        topLine = if (topLine < 0) -1 else topLine.coerceIn(view.minTop, view.maxTop)
        if (::terminal.isInitialized) {
            // 内容没变就别重建，否则每次刷新都会清掉正在拖的选区
            if (view.output != previousOutput) terminal.setText(view.output)
            terminal.inputEnabled = false
            terminal.cursorRow = cursorRow
            terminal.cursorCol = cursorCol
            terminal.showCursor = view.cursorVisible
            terminal.cursorShape = view.cursorShape
        }
    }

    override fun tick() {
        super.tick()
        if (++refreshTimer >= REFRESH_TICKS) {
            refreshTimer = 0
            requestView()
        }
    }

    override fun extractRenderState(
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        val header = buildString {
            append(title.string).append("  ·  ").append(ComputerText.status(status).string)
            val context = if (programTitle.isNotEmpty()) programTitle else session
            if (context.isNotEmpty()) append("  ·  ").append(context)
            if (sessionCwd.isNotEmpty()) append("  ·  ").append(sessionCwd.take(40))
            if (topLine >= 0 && topLine < maxTop) append("  ·  scroll ").append(maxTop - topLine)
        }
        val px = leftPos()
        val headerY = topPos()
        val hovered = iconAt(mouseX, mouseY)
        for (i in buttons.indices) drawButton(graphics, i, buttons[i] === hovered)
        graphics.text(font, header, px, headerY + HEADER_TEXT_Y, HEADER_COLOR, false)

        // 只保留进度条，不再显示电量文字（避免和标题挤在一起）
        val powerColor = when {
            capacity <= 0 -> HINT_COLOR
            power <= 0 -> EMPTY_COLOR
            power * 10 < capacity -> LOW_COLOR
            power * 3 < capacity -> MID_COLOR
            else -> OK_COLOR
        }

        val barY = headerY + BAR_OFFSET
        val barW = imageWidth()
        graphics.fill(px, barY, px + barW, barY + BAR_H, BAR_BG)
        if (capacity > 0 && power > 0) {
            val filled = ((power.toLong() * barW) / capacity).toInt().coerceIn(1, barW)
            graphics.fill(px, barY, px + filled, barY + BAR_H, powerColor)
        }

        if (disabled) {
            // 占位：保留终端区域的大小和位置，只画一个淡边框
            val x0 = panelX()
            val y0 = panelY()
            val x1 = x0 + panelW()
            val y1 = y0 + panelH()
            graphics.fill(x0, y0, x1, y1, PANEL_BG)
            graphics.fill(x0, y0, x1, y0 + 1, PANEL_LINE)
            graphics.fill(x0, y1 - 1, x1, y1, PANEL_LINE)
            graphics.fill(x0, y0, x0 + 1, y1, PANEL_LINE)
            graphics.fill(x1 - 1, y0, x1, y1, PANEL_LINE)

            val hint = if (status == "stopped") {
                Component.translatable("graft.computer.halted")
            } else {
                Component.translatable("graft.computer.no_terminal")
            }.string
            graphics.text(
                font,
                hint,
                x0 + (panelW() - font.width(hint)) / 2,
                y0 + panelH() / 2 - 4,
                HINT_COLOR,
                false,
            )
        } else {
            terminal.render(graphics)
        }
    }

    override fun mouseMoved(mouseX: Double, mouseY: Double) {
        terminal.setHover(mouseX.toInt(), mouseY.toInt())
        super.mouseMoved(mouseX, mouseY)
    }

    override fun isPauseScreen(): Boolean = false

    /** 可配置的终端快捷键（默认对齐 CC：Ctrl+T/R/S/W）。 */
    private fun handleShortcuts(event: KeyEvent): Boolean {
        val close = runCatching { cn.mykodb.graft.config.Config.keyClose.get() }.getOrDefault("ctrl+w")
        val terminate = runCatching { cn.mykodb.graft.config.Config.keyTerminate.get() }.getOrDefault("ctrl+t")
        val reboot = runCatching { cn.mykodb.graft.config.Config.keyReboot.get() }.getOrDefault("ctrl+r")
        val shutdown = runCatching { cn.mykodb.graft.config.Config.keyShutdown.get() }.getOrDefault("ctrl+s")
        when {
            TerminalKeys.matches(event, close) -> { onClose(); return true }
            TerminalKeys.matches(event, terminate) -> { sendAction(TerminalRequest.ACTION_TERMINATE); return true }
            TerminalKeys.matches(event, reboot) -> { sendAction(TerminalRequest.ACTION_REBOOT); return true }
            // 编辑器里 Ctrl+S 是"保存"，让给编辑器
            !editorOpen && TerminalKeys.matches(event, shutdown) -> { sendAction(TerminalRequest.ACTION_SHUTDOWN); return true }
        }
        return false
    }

    private fun sendAction(action: Int) {
        ClientPacketDistributor.sendToServer(ComputerTerminalRequestPayload(pos, TerminalRequest(action = action)))
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        // Esc 家族只用三个组合，不去抢 Ctrl+Q（XON）、Ctrl+[（ESC）这些程序要用的控制字符：
        //   Ctrl+Esc  永远关界面
        //   Shift+Esc 恒定把 ESC 发给程序
        //   Esc       有程序占屏就发给程序，空闲就关界面
        if (event.isEscape()) {
            when {
                event.hasControlDown() -> onClose()
                event.hasShiftDown() -> sendInput("\u001b")
                foregroundProgram -> sendInput("\u001b")
                else -> onClose()
            }
            return true
        }
        if (handleShortcuts(event)) return true
        if (event.isCopy() && terminal.hasSelection()) {
            Minecraft.getInstance().keyboardHandler.setClipboard(terminal.selectionText())
            terminal.clearSelection()
            return true
        }
        if (event.hasControlDown() && (event.key() == GLFW.GLFW_KEY_UP || event.key() == GLFW.GLFW_KEY_DOWN)) {
            jumpPrompt(if (event.key() == GLFW.GLFW_KEY_UP) -1 else 1)
            return true
        }
        if (event.isPaste()) {
            val clip = Minecraft.getInstance().keyboardHandler.clipboard
            if (clip.isNotEmpty()) {
                val text = TerminalInput.paste(clip.take(MAX_PASTE))
                sendInput(if (bracketedPaste) "\u001b[200~$text\u001b[201~" else text)
            }
            return true
        }
        sendInput(TerminalInput.key(event.key(), 0, event.hasControlDown()))
        return true
    }

    override fun charTyped(event: CharacterEvent): Boolean {
        if (event.isAllowedChatCharacter() && !ctrlDown()) {
            sendInput(TerminalInput.key(0, event.codepoint(), false))
        }
        return true
    }

    private fun ctrlDown(): Boolean {
        val window = Minecraft.getInstance().window
        return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL) ||
            InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_CONTROL)
    }

    override fun onClose() {
        // 告诉服务端"我不看了"（不再推画面/剪贴板）
        sendAction(TerminalRequest.ACTION_LEAVE)
        super.onClose()
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val hit = iconAt(event.x().toInt(), event.y().toInt())
        if (hit != null) {
            terminal.clearSelection()
            if (hit.action == ACTION_CLOSE) onClose() else sendAction(hit.action)
            return true
        }
        // Ctrl+点击超链接：和聊天栏一样先弹原版的风险确认，确认后才打开
        if (event.button() == 0 && event.hasControlDown()) {
            val link = terminal.linkAt(event.x().toInt(), event.y().toInt())
            if (link != null) {
                // 和聊天栏同一套确认界面；打开交给系统处理程序（xdg-open 等），
                // 所以 file://、vscode://、mailto: 这类非网页链接也走同一条路。
                Minecraft.getInstance().setScreen(
                    ConfirmLinkScreen(
                        { confirmed ->
                            if (confirmed) runCatching { Util.getPlatform().openUri(URI(link)) }
                            Minecraft.getInstance().setScreen(this)
                        },
                        link,
                        false,
                    ),
                )
                return true
            }
        }
        val cell = terminal.cellAt(event.x().toInt(), event.y().toInt()) ?: return super.mouseClicked(event, doubleClick)
        // 程序接管鼠标时把事件给它，否则做终端自己的选区
        val takeover = mouseMode
        if (!takeover && event.button() == 0) {
            terminal.beginSelection(cell[0], cell[1])
        }
        // 编辑器/输入行也要靠这次点击定位光标，所以照发（程序没接就由服务端忽略）
        mouseDownSent = takeover || editor
        if (mouseDownSent) sendMouse(cell, event.button(), action = 0)
        if (!takeover && event.button() != 0) return super.mouseClicked(event, doubleClick)
        return true
    }

    override fun mouseDragged(event: MouseButtonEvent, dragX: Double, dragY: Double): Boolean {
        if (terminal.hasSelection()) {
            val cell = terminal.cellAt(event.x().toInt(), event.y().toInt(), clamp = true) ?: return true
            terminal.extendSelection(cell[0], cell[1])
            return true
        }
        if (mouseDownSent) {
            val cell = terminal.cellAt(event.x().toInt(), event.y().toInt(), clamp = true) ?: return true
            sendMouse(cell, event.button(), action = 2)
            return true
        }
        return super.mouseDragged(event, dragX, dragY)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        // 单击（没拖动）不留选区，免得屏幕上挂着一格高亮
        if (terminal.isPointSelection()) terminal.clearSelection()
        if (mouseDownSent) {
            mouseDownSent = false
            val cell = terminal.cellAt(event.x().toInt(), event.y().toInt(), clamp = true)
            if (cell != null) sendMouse(cell, event.button(), action = 1)
            return true
        }
        return super.mouseReleased(event)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (scrollY == 0.0) return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
        if (mouseMode) {
            val cell = terminal.cellAt(mouseX.toInt(), mouseY.toInt(), clamp = true) ?: return true
            sendMouse(cell, if (scrollY > 0) 64 else 65, action = 3)
            return true
        }
        if (renderMode == MODE_CLIENT) {
            val local = localTerminal ?: return true
            val current = if (localTop < 0) local.topLine else localTop
            val next = (current - (scrollY.toInt() * LINES_PER_SCROLL)).coerceIn(local.minTop, local.topLine)
            localTop = if (next >= local.topLine) -1 else next
            val top = if (localTop < 0) local.topLine else localTop
            terminal.setText(local.render(top))
            maxTop = local.topLine
            minTop = local.minTop
            topLine = if (top >= local.topLine) -1 else top
            return true
        }
        val current = if (topLine < 0) maxTop else topLine
        val next = (current - (scrollY.toInt() * LINES_PER_SCROLL)).coerceIn(minTop, maxTop)
        topLine = if (next >= maxTop) -1 else next
        requestView()
        return true
    }

    /** Ctrl+↑/↓：在历史里跳到上一条/下一条命令（OSC 133 标记）。 */
    private fun jumpPrompt(direction: Int) {
        if (promptMarks.isEmpty()) return
        val current = if (topLine < 0) maxTop else topLine
        val target = if (direction < 0) {
            promptMarks.lastOrNull { it < current }
        } else {
            promptMarks.firstOrNull { it > current }
        }
        topLine = when {
            target != null -> if (target >= maxTop) -1 else target.coerceIn(minTop, maxTop)
            direction > 0 -> -1 // 没有更下面的了，回底部
            else -> topLine
        }
        requestView()
    }

    private fun requestView() {
        ClientPacketDistributor.sendToServer(
            ComputerTerminalRequestPayload(pos, TerminalRequest(topLine, needsReplay)),
        )
        needsReplay = false
    }

    /** 发给程序的鼠标事件：x = 列，y = 行（都从 1 起算）。 */
    private fun sendMouse(cell: IntArray, button: Int, action: Int) {
        sendInput(TerminalInput.mouse(cell[1], cell[0], button, action, mouseSgr))
    }

    /** 终端输入统一走一条通道：编码成字节发给服务端。 */
    private fun sendInput(bytes: String) {
        if (bytes.isEmpty()) return
        ClientPacketDistributor.sendToServer(ComputerInputPayload(pos, bytes))
    }

    private fun format(value: Int): String = String.format(Locale.ROOT, "%,d", value)

    companion object {
        private const val CHAR_WIDTH = 4
        private const val LINE_HEIGHT = 9
        private const val REFRESH_TICKS = 1

        /** 客户端解析模式。 */
        private const val MODE_CLIENT = 1
        private const val LINES_PER_SCROLL = 3
        private const val MAX_PASTE = 4096
        private const val ICON_SIZE = 8
        private const val ACTION_CLOSE = -1
        private const val ICON_COLOR = 0xFF8FD4A0.toInt()
        private const val ICON_HOVER = 0xFFFFFFFF.toInt()

        private val ICON_STOP = listOf(
            "........",
            ".######.",
            ".######.",
            ".######.",
            ".######.",
            ".######.",
            ".######.",
            "........",
        )
        private val ICON_REBOOT = listOf(
            "..####..",
            ".#....#.",
            "#..#...#",
            "#.#....#",
            "#...#..#",
            "#....#.#",
            ".#....#.",
            "..####..",
        )
        private val ICON_POWER = listOf(
            "...##...",
            "...##...",
            ".######.",
            "##....##",
            "##....##",
            "##....##",
            ".######.",
            "..####..",
        )
        private val ICON_CLOSE = listOf(
            "#......#",
            ".#....#.",
            "..#..#..",
            "...#....",
            "..#..#..",
            ".#....#.",
            "#......#",
            "........",
        )

        /** 头部高度（标题 + 电量条），面板从 topPos + HEADER_H 开始。 */
        private const val HEADER_H = 24
        private const val BAR_OFFSET = 20
        private const val BAR_H = 3
        /** 标题文字在头部里的纵向偏移（居中）。 */
        private const val HEADER_TEXT_Y = 8

        private const val PANEL_BG = 0x33000000
        private const val PANEL_LINE = 0x553A3A44
        private const val FILE_COLOR = 0xFF808080.toInt()
        private const val HINT_COLOR = 0xFFA0A0A0.toInt()
        private const val HEADER_COLOR = 0xFF7FC0FF.toInt()
        private const val OK_COLOR = 0xFF4ADE80.toInt()
        private const val MID_COLOR = 0xFFFACC15.toInt()
        private const val LOW_COLOR = 0xFFF87171.toInt()
        private const val EMPTY_COLOR = 0xFF606060.toInt()
        private const val BAR_BG = 0xFF303030.toInt()
    }
}
