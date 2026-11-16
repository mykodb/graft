package cn.mykodb.graft.docs.layout

/** 文档阅读器的配色与尺寸。改外观只动这里。 */
object DocTheme {
    const val BACKGROUND = 0xF0121418.toInt()
    const val PANEL = 0xFF1A1D24.toInt()

    const val TEXT = 0xFFD6DCE5.toInt()
    const val MUTED = 0xFF7E8798.toInt()
    const val ACCENT = 0xFF6FC2B0.toInt()
    const val DIVIDER = 0xFF2A2F3A.toInt()

    /** 标题统一白色，层级只靠字号和留白，不靠颜色。 */
    const val HEADING = 0xFFFFFFFF.toInt()

    /** 六级标题：不放大了，靠浅一点的灰和正文区分。 */
    const val HEADING_SMALL = 0xFFAEB8C6.toInt()

    const val LINK = 0xFF7FB2FF.toInt()

    // 代码块配色照 IDEA 深色主题：正文浅灰，只给关键字、字符串、注释、数字上色
    const val CODE_FG = 0xFFBCBEC4.toInt()
    const val CODE_KEYWORD = 0xFFCC7832.toInt()
    const val CODE_STRING = 0xFF6A8759.toInt()
    const val CODE_COMMENT = 0xFF7A7E85.toInt()
    const val CODE_NUMBER = 0xFF6897BB.toInt()
    const val CODE_CALL = 0xFF7FB2FF.toInt()

    /** JSON 的键：偏紫，和字符串值、方法名都错开。 */
    const val CODE_KEY = 0xFFB78BD9.toInt()


    /** 行内代码：浅底块 + 接近正文的颜色，不靠鲜艳字色区分。 */
    const val INLINE_CODE_FG = 0xFFE3E9F1.toInt()
    const val INLINE_CODE_BG = 0x14FFFFFF

    /** 行内代码缩放，1 表示和正文同字号；缩小会略糊，默认不缩。 */
    const val INLINE_CODE_SCALE = 1f

    /** 代码块底色跟行内代码用的是同一层浅底，保持两种代码视觉一致。 */
    const val CODE_BG = 0x14FFFFFF

    const val QUOTE_TEXT = 0xFFA9B4C4.toInt()
    const val QUOTE_BAR = 0xFF3E6B7A.toInt()
    const val SELECTED = 0xFF24303A.toInt()

    const val TABLE_RULE = 0xFF3A424E.toInt()

    /** 图片还没建好纹理时的占位底色。 */
    const val IMAGE_PLACEHOLDER = 0x1AFFFFFF

    /** 行高比字体高一点，中文密排不挤。 */
    const val LINE_GAP = 3

    /** 行内间距。 */
    const val CODE_PADDING = 4
    const val QUOTE_INDENT = 10
    const val LIST_INDENT = 10

    /** 单元格左右、上下内边距。 */
    const val TABLE_CELL_PAD = 5
    const val TABLE_CELL_PAD_Y = 3

    /** 行高里包含下方 3 单位的行距，居中后文字会显得偏上，往下补一点。 */
    const val TABLE_TEXT_SHIFT = 2

    /** 标题放大倍数：Markdown 只有六级，四到六级不再放大，只靠加粗和留白区分。 */
    fun headingScale(level: Int): Float = when (level) {
        1 -> 1.75f
        2 -> 1.45f
        3 -> 1.2f
        else -> 1f
    }

    fun headingColor(level: Int): Int = if (level >= 6) HEADING_SMALL else HEADING

    /** 扩展块的错误态：红框 + 淡红底，出错必须一眼看得见。 */
    const val ERROR = 0xFFFF6B6B.toInt()
    const val ERROR_BG = 0x22FF5555
    const val ERROR_TEXT = 0xFFFFC9C9.toInt()
}
