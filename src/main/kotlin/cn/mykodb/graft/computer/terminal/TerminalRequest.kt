package cn.mykodb.graft.computer.terminal

/**
 * 客户端要终端渲染哪一屏。
 *
 * 只描述"终端"需要什么；`-1` 表示贴底跟随。谁在看哪台终端属于宿主的事
 * （现在的 `ComputerTerminalRequestPayload` 用 pos 寻址），抽离时把这个
 * data class 连同编码一起搬走即可。
 */
data class TerminalRequest(
    /** 窗口第一行的绝对行号；-1 = 贴底。 */
    val topLine: Int = -1,
    /** 客户端解析模式：要一份完整重放（刚打开界面时用）。 */
    val replay: Boolean = false,
    /** 非渲染请求：0 渲染，1 终止程序，2 重启，3 关机。 */
    val action: Int = ACTION_VIEW,
) {
    companion object {
        const val ACTION_VIEW = 0
        const val ACTION_TERMINATE = 1
        const val ACTION_REBOOT = 2
        const val ACTION_SHUTDOWN = 3
        const val ACTION_LEAVE = 4
    }
}
