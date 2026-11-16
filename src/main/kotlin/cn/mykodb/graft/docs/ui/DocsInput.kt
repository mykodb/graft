package cn.mykodb.graft.docs.ui

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import org.lwjgl.glfw.GLFW

/**
 * 文档阅读器的输入分发：鼠标点击、拖拽、滚轮与键盘。
 *
 * 只负责「命中判断 + 改状态 + 触发导航」，真正重排仍由 [DocsScreen.refreshLayout]
 * 与各 pane 负责；返回 null 表示没处理，交回 [DocsScreen] 调 `super`。
 */
internal class DocsInput(private val screen: DocsScreen) {

    fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean? {
        // 左栏：上下两段各自滚动
        if (screen.inside(mouseX, mouseY, screen.state.navX - 8, 10, screen.state.navWidth, screen.height - 36)) {
            if (screen.state.searchMode) return true
            val layout = screen.state.navLayout ?: return true
            val step = (scrollY * 18.0).toInt()
            if (mouseY <= layout.docsBottom) {
                val max = (layout.docsContentHeight - (layout.docsBottom - layout.docsTop)).coerceAtLeast(0)
                screen.state.navScroll = (screen.state.navScroll - step).coerceIn(0, max)
            } else {
                val max = (layout.tocContentHeight - (layout.tocBottom - layout.tocTop)).coerceAtLeast(0)
                screen.state.tocScroll = (screen.state.tocScroll - step).coerceIn(0, max)
            }
            return true
        }
        val laid = screen.state.layout
        if (laid != null && screen.inside(
                mouseX,
                mouseY,
                screen.state.contentX,
                screen.state.contentY,
                screen.state.contentWidth,
                screen.state.contentHeight
            )
        ) {
            // 竖向滚轮永远翻页；按住 Shift 或横向滚轮才平移容器
            if (scrollX != 0.0 || screen.client.hasShiftDown()) {
                val docX = mouseX - screen.state.contentX
                val docY = mouseY - screen.state.contentY + screen.state.scroll
                val index = laid.containers.indexOfFirst { box ->
                    box.maxScrollX > 0 && docY >= box.y0 && docY <= box.y1 && docX >= box.x0 && docX <= box.x1
                }
                if (index >= 0) {
                    val box = laid.containers[index]
                    val current = screen.state.containerScroll[index] ?: 0f
                    val delta = if (scrollX != 0.0) scrollX.toFloat() else scrollY.toFloat()
                    screen.state.containerScroll[index] = (current - delta * 18.0f)
                        .coerceIn(0f, box.maxScrollX.toFloat())
                    return true
                }
            }
            screen.state.scroll = (screen.state.scroll - (scrollY * 18.0).toInt()).coerceIn(0, screen.state.maxScroll)
            return true
        }
        return null // superScrolled(mouseX, mouseY, scrollX, scrollY)
    }


    fun mouseDragged(event: MouseButtonEvent, dragX: Double, dragY: Double): Boolean? {
        val mouseX = event.x()
        val mouseY = event.y()
        if (screen.state.draggingPageBar) {
            val thumbHeight = screen.pageThumbHeight()
            val usable = (screen.state.contentHeight - thumbHeight).coerceAtLeast(1)
            val relative =
                (mouseY - screen.state.pageGrabOffset - screen.state.contentY).coerceIn(0.0, usable.toDouble())
            screen.state.scroll =
                (relative / usable * screen.state.maxScroll).toInt().coerceIn(0, screen.state.maxScroll)
            return true
        }
        if (screen.state.draggingContainerBar >= 0) {
            val laid = screen.state.layout ?: return true
            val box = laid.containers.getOrNull(screen.state.draggingContainerBar) ?: return true
            val trackWidth = (box.x1 - box.x0).coerceAtLeast(1)
            val thumbWidth = screen.containerThumbWidth(box)
            val usable = (trackWidth - thumbWidth).coerceAtLeast(1)
            val relative = (mouseX - screen.state.contentX - box.x0 - screen.state.containerGrabOffset)
                .coerceIn(0.0, usable.toDouble())
            screen.state.containerScroll[screen.state.draggingContainerBar] =
                (relative / usable * box.maxScrollX).toFloat()
            return true
        }
        return null // superDragged(event, dragX, dragY)
    }

    fun mouseReleased(event: MouseButtonEvent): Boolean? {
        if (screen.state.draggingPageBar || screen.state.draggingContainerBar >= 0) {
            screen.state.draggingPageBar = false
            screen.state.draggingContainerBar = -1
            return true
        }
        return null // superReleased(event)
    }


    fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean? {
        if (screen.state.searchMode) {
            val hit = screen.state.searchHitRects.firstOrNull { rect ->
                event.x() >= rect.x0 && event.x() <= rect.x1 && event.y() >= rect.y0 && event.y() <= rect.y1
            }
            if (hit?.hit != null) {
                screen.applySearch(hit.hit)
                return true
            }
            // 面板外的点击照常处理，这样搜索开着也能点正文里的链接
            if (event.x() < screen.state.navX + screen.state.navWidth) return true
        }
        val mouseX = event.x().toInt()
        val mouseY = event.y().toInt()
        screen.state.copyButtons.firstOrNull { mouseX >= it.x0 && mouseX <= it.x1 && mouseY >= it.y0 && mouseY <= it.y1 }
            ?.let { button ->
                screen.client.keyboardHandler.setClipboard(button.text)
                screen.state.copyFlashUntil = System.currentTimeMillis() + 1200
                screen.state.lastCopiedText = button.text
                return true
            }

        if (event.button() == 0) {
            // 竖向滚动条：点在轨道或滑块上都开始拖
            if (screen.state.maxScroll > 0 && mouseX >= screen.state.contentX + screen.state.contentWidth + 1 && mouseX <= screen.state.contentX + screen.state.contentWidth + 8 &&
                mouseY >= screen.state.contentY && mouseY <= screen.state.contentY + screen.state.contentHeight
            ) {
                val thumbHeight = screen.pageThumbHeight()
                val thumbY = screen.pageThumbY()
                if (mouseY >= thumbY && mouseY <= thumbY + thumbHeight) {
                    screen.state.pageGrabOffset = (mouseY - thumbY).toDouble()
                } else {
                    // 点轨道：滑块中心对到指针，再记录偏移
                    screen.state.pageGrabOffset = thumbHeight / 2.0
                    val usable = (screen.state.contentHeight - thumbHeight).coerceAtLeast(1)
                    val relative =
                        (mouseY - screen.state.contentY - screen.state.pageGrabOffset).coerceIn(0.0, usable.toDouble())
                    screen.state.scroll =
                        (relative / usable * screen.state.maxScroll).toInt().coerceIn(0, screen.state.maxScroll)
                }
                screen.state.draggingPageBar = true
                return true
            }
            val laid = screen.state.layout
            if (laid != null && screen.inside(
                    event.x(),
                    event.y(),
                    screen.state.contentX,
                    screen.state.contentY,
                    screen.state.contentWidth,
                    screen.state.contentHeight
                )
            ) {
                val barDocX = mouseX - screen.state.contentX
                val barDocY = mouseY - screen.state.contentY + screen.state.scroll
                laid.containers.forEachIndexed { index, box ->
                    if (box.maxScrollX <= 0) return@forEachIndexed
                    val barY = screen.containerBarY(box)
                    if (barDocY >= barY - 3 && barDocY <= barY + 5 &&
                        barDocX >= box.x0 && barDocX <= box.x1
                    ) {
                        val thumbWidth = screen.containerThumbWidth(box)
                        val thumbX = screen.containerThumbX(box, index)
                        if (barDocX >= thumbX && barDocX <= thumbX + thumbWidth) {
                            screen.state.containerGrabOffset = (barDocX - thumbX).toDouble()
                        } else {
                            screen.state.containerGrabOffset = thumbWidth / 2.0
                        }
                        screen.state.draggingContainerBar = index
                        return true
                    }
                }
            }
        }

        if (screen.inside(
                event.x(),
                event.y(),
                screen.state.contentX,
                screen.state.contentY,
                screen.state.contentWidth,
                screen.state.contentHeight
            )
        ) {
            val docX = mouseX - screen.state.contentX
            val docY = mouseY - screen.state.contentY + screen.state.scroll
            screen.state.linkHits.firstOrNull { hit ->
                val shift = hit.container?.let { screen.state.containerScroll[it]?.toInt() ?: 0 } ?: 0
                docX + screen.state.contentX + shift >= hit.x0 && docX + screen.state.contentX + shift <= hit.x1 &&
                        docY >= hit.y0 && docY <= hit.y1
            }
                ?.let { hit ->
                    screen.follow(hit.target)
                    return true
                }
        }

        screen.navItemAt(mouseX, mouseY)?.let { hit ->
            when {
                // 目录行：折叠/展开；空路径代表「回到全部文档」
                hit.dirPath == HIDDEN_ROW -> return true

                hit.dirPath != null && hit.dirPath.isEmpty() -> {
                    screen.state.rootPath = ""
                    screen.refreshDocuments()
                    screen.state.layout?.let { screen.buildNav(it) }
                }

                hit.dirPath != null -> {
                    val path = hit.dirPath
                    if (path in screen.state.collapsedDirs) screen.state.collapsedDirs -= path else screen.state.collapsedDirs += path
                    screen.state.layout?.let { screen.buildNav(it) }
                }

                hit.doc != null -> screen.openDocument(hit.doc)
                else -> screen.state.scroll = (hit.tocY - 8).coerceIn(0, screen.state.maxScroll)
            }
            return true
        }

        return null // superClicked(event, doubleClick)
    }


    fun keyPressed(event: KeyEvent): Boolean? {
        if (screen.state.searchMode) {
            when (event.key()) {
                GLFW.GLFW_KEY_ESCAPE -> {
                    screen.cancelSearchPreview(clearOrigin = true)
                    screen.state.searchMode = false
                    return true
                }

                GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                    screen.state.searchHits.getOrNull(screen.state.searchSelected)?.let { screen.applySearch(it) }
                    return true
                }

                GLFW.GLFW_KEY_UP -> {
                    screen.moveSearchSelection(-1)
                    return true
                }

                GLFW.GLFW_KEY_DOWN -> {
                    screen.moveSearchSelection(1)
                    return true
                }

                GLFW.GLFW_KEY_BACKSPACE -> {
                    if (screen.state.searchQuery.isEmpty()) {
                        // 关面板前先退回搜索前的位置
                        screen.cancelSearchPreview(clearOrigin = true)
                        screen.state.searchMode = false
                    } else {
                        screen.state.searchQuery = screen.state.searchQuery.dropLast(1)
                        screen.runSearch()
                    }
                    return true
                }
            }
            // 搜索时吞掉其它按键，别让方向键顺手把正文也翻了
            return true
        }

        val ctrl = InputConstants.isKeyDown(screen.client.window, GLFW.GLFW_KEY_LEFT_CONTROL) ||
                InputConstants.isKeyDown(screen.client.window, GLFW.GLFW_KEY_RIGHT_CONTROL)
        if (event.key() == GLFW.GLFW_KEY_SLASH || (ctrl && event.key() == GLFW.GLFW_KEY_F)) {
            screen.openSearch()
            // "/" 会以字符的形式再走一遍 charTyped，吞掉它；Ctrl+F 不会有字符事件，
            // 这里不能顺手置位，否则用户输入的第一个字会被吃掉。
            screen.state.swallowNextChar = event.key() == GLFW.GLFW_KEY_SLASH
            return true
        }
        when (event.key()) {
            GLFW.GLFW_KEY_UP -> {
                screen.state.scroll = (screen.state.scroll - 18).coerceIn(0, screen.state.maxScroll)
                return true
            }

            GLFW.GLFW_KEY_DOWN -> {
                screen.state.scroll = (screen.state.scroll + 18).coerceIn(0, screen.state.maxScroll)
                return true
            }

            GLFW.GLFW_KEY_PAGE_UP -> {
                screen.state.scroll =
                    (screen.state.scroll - screen.state.contentHeight + 24).coerceIn(0, screen.state.maxScroll)
                return true
            }

            GLFW.GLFW_KEY_PAGE_DOWN -> {
                screen.state.scroll =
                    (screen.state.scroll + screen.state.contentHeight - 24).coerceIn(0, screen.state.maxScroll)
                return true
            }

            GLFW.GLFW_KEY_HOME -> {
                screen.state.scroll = 0
                return true
            }

            GLFW.GLFW_KEY_END -> {
                screen.state.scroll = screen.state.maxScroll
                return true
            }

            GLFW.GLFW_KEY_BACKSPACE -> {
                if (screen.state.history.isNotEmpty()) {
                    val entry = screen.state.history.removeLast()
                    screen.openDocument(entry.id, recordHistory = false, restoreScroll = entry.scroll)
                    return true
                }
            }
        }
        return null // superPressed(event)
    }


    fun charTyped(event: CharacterEvent): Boolean? {
        if (!screen.state.searchMode) return null // superTyped(event)
        if (screen.state.swallowNextChar) {
            screen.state.swallowNextChar = false
            return true
        }
        if (!event.isAllowedChatCharacter()) return true
        screen.state.searchQuery += event.codepointAsString()
        screen.runSearch()
        return true
    }
}
