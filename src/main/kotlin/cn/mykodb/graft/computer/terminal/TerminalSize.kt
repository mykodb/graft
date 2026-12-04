package cn.mykodb.graft.computer.terminal

/**
 * 终端尺寸。宿主（机器档位）决定用哪一档，终端本身不做假设。
 *
 * 只给预设和边界，具体档位映射留在外面——比如"基础机 80×24、宽屏机 100×30"。
 * 增大尺寸是安全的；减小到 80×24 以下会破坏大量 TUI，不建议。
 */
data class TerminalSize(val cols: Int, val rows: Int) {

    /** 夹到可渲染范围：太小没意义，太大 X10 鼠标/带宽都吃不消。 */
    fun clamped(): TerminalSize = TerminalSize(
        cols.coerceIn(MIN_COLS, MAX_COLS),
        rows.coerceIn(MIN_ROWS, MAX_ROWS),
    )

    companion object {
        val STANDARD = TerminalSize(80, 24)
        val WIDE = TerminalSize(100, 30)
        val LARGE = TerminalSize(132, 43)

        const val MIN_COLS = 20
        const val MAX_COLS = 400
        const val MIN_ROWS = 5
        const val MAX_ROWS = 200

        /** X10 鼠标坐标只能表达 223 列；超过这个宽度必须走 SGR（?1006）。 */
        const val X10_MAX_COLS = 223
        const val X10_MAX_ROWS = 255
    }
}
