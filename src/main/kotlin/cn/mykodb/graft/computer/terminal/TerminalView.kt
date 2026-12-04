package cn.mykodb.graft.computer.terminal

/**
 * 一屏终端视图：客户端渲染只依赖这些字段，和"计算机"业务无关。
 *
 * 抽离终端时，这个 data class 连同 [AnsiTerminal] / [TerminalInput] /
 * [TerminalInputParser] 一起搬走即可；网络编码留在 mod 层（见 ComputerTerminalPayload）。
 */
data class TerminalView(
    /** 终端是否生效；false = 关机/无头，客户端什么都不画。 */
    val enabled: Boolean = true,
    /** 渲染模式：0 = 服务端解析（默认），1 = 客户端解析（output 是原始字节）。 */
    val mode: Int = 0,
    /** 客户端解析模式：这段是不是"从头重放"（要先 reset 本地终端）。 */
    val replay: Boolean = false,
    /** 这一屏的文本（含 § 颜色编码）；客户端解析模式下是原始字节。 */
    val output: String,
    /** 窗口第一行的绝对行号。 */
    val topLine: Int,
    /** 贴底时的 topLine。 */
    val maxTop: Int,
    /** 最上面能翻到的 topLine。 */
    val minTop: Int,
    val cursorRow: Int,
    val cursorCol: Int,
    val cursorVisible: Boolean,
    /** OSC 133 命令起点（绝对行号，逗号分隔，最多 100 个）。 */
    val prompts: String = "",
    /** OSC 3008 会话上下文：user@host（空串表示没有）。 */
    val session: String = "",
    /** OSC 3008 的当前目录。 */
    val sessionCwd: String = "",
    /** 程序设置的窗口标题（OSC 0/2），空串表示没设。 */
    val title: String = "",
    /** DECSCUSR 光标形状：0 默认 / 1-2 方块 / 3-4 下划线 / 5-6 竖线。 */
    val cursorShape: Int = 0,
    val cols: Int,
    val rows: Int,
    /** 程序是否要鼠标（终端模式 ?1000/1002/1003）。 */
    val mouse: Boolean,
    /** 鼠标用 SGR（?1006）还是 X10 格式。 */
    val mouseSgr: Boolean,
    /** 前台是否有程序占着屏幕（PTY/常驻程序/备用屏）：有的话 Esc 归程序，关界面用 Ctrl+Esc。 */
    val foregroundProgram: Boolean = false,
    /** 程序是否开启括号粘贴（?2004）：粘贴时要用 ESC[200~ … ESC[201~ 包起来。 */
    val bracketedPaste: Boolean = false,
)
