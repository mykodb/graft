package cn.mykodb.graft.docs.ui

import cn.mykodb.graft.docs.DocsSource
import cn.mykodb.graft.docs.layout.DocLayout
import cn.mykodb.graft.docs.model.DocDocument
import cn.mykodb.graft.docs.search.DocSearch
import net.minecraft.resources.Identifier

/** 返回栈的一步：哪篇文档、当时的滚动位置。 */
internal data class HistoryEntry(val id: Identifier, val scroll: Int)

/**
 * 阅读器的可变状态。
 *
 * 界面类只做「把输入喂进来、把画面画出去」，具体这些数字放这里，方便一眼看清
 * 整个界面到底记着哪些东西；拆分出来的 pane 只读它、不改它。
 */
internal class DocsState {
    /** 目录作用域：非空时只显示这个子目录下的文档，由入口工具或目录点击设置。 */
    var rootPath: String = ""

    var documents: List<DocsSource.Entry> = emptyList()
    var currentId: Identifier? = null
    var document: DocDocument? = null
    var layout: DocLayout? = null

    var scroll = 0
    val containerScroll = mutableMapOf<Int, Float>()
    var maxScroll = 0

    var draggingPageBar = false
    var draggingContainerBar = -1

    /** 按下时指针在滑块内的偏移，拖拽时保持住，滑块才不会跳到指针中心。 */
    var pageGrabOffset = 0.0
    var containerGrabOffset = 0.0

    /** 历史记录带上当时的滚动位置，返回时才回得到原处。 */
    val history = ArrayDeque<HistoryEntry>()

    // 正文视口与左栏的屏幕几何
    var navX = 16
    var navWidth = 120
    var contentX = 0
    var contentY = 20
    var contentWidth = 320
    var contentHeight = 200

    var navLayout: NavLayout? = null
    var navItems: List<NavItem> = emptyList()
    var linkHits: List<LinkHit> = emptyList()
    var navScroll = 0
    var tocScroll = 0

    /** 目录折叠状态：默认全部展开，只记住被点过的。 */
    val collapsedDirs = mutableSetOf<String>()

    // 代码块复制按钮（屏幕坐标，每帧重算）
    var copyButtons: List<CopyButton> = emptyList()
    var copyFlashUntil = 0L
    var lastCopiedText: String? = null

    // 搜索
    var searchMode = false
    var searchQuery = ""
    var searchHits: List<DocSearch.Hit> = emptyList()
    var searchSelected = 0
    var searchHitRects: List<NavHit> = emptyList()
    var searchOriginDoc: Identifier? = null
    var searchOriginScroll = 0

    /** `/` 打开搜索后紧跟的那个字符事件要吞掉，别把斜杠打进输入框。 */
    var swallowNextChar = false
}
