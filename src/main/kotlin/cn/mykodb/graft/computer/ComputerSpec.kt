package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.terminal.TerminalSize

/**
 * 计算机型号定义：开发者新增机型（或别的模组注册自己的计算机方块）时在这里填。
 *
 * 尺寸只影响终端与客户端面板，协议和 Lua API 都不用动。
 * 以后要扩（CPU 主频、内存、指令预算…）就往这里加字段。
 */
data class ComputerSpec(
    /** 终端尺寸，默认 80×24；建议只增不减。 */
    val size: TerminalSize = TerminalSize.STANDARD,
    /** 是否允许程序通过 OSC 52 读写系统剪贴板（安全开关，默认开）。 */
    val allowClipboard: Boolean = true,
    /**
     * 终端渲染模式：
     * 0 = 服务端解析（共享设备用，多人只看一份网格）
     * 1 = 客户端解析（个人机器用，服务端只转发原始字节，省 CPU）
     */
    val renderMode: Int = 0,
    /** 是否带终端。false = 无头机器：不解析输出、不开界面，只跑脚本/设备。 */
    val hasTerminal: Boolean = true,
    /** 整机音量（百分比 0..200），乘法叠加到脚本里指定的音量上。 */
    val volume: Int = 100,
    /** 机箱自带的基础能力（默认空壳，能力全靠模块）。 */
    val capabilities: Set<String> = emptySet(),
) {
    companion object {
        val STANDARD = ComputerSpec(TerminalSize.STANDARD)
        val WIDE = ComputerSpec(TerminalSize.WIDE)
        val LARGE = ComputerSpec(TerminalSize.LARGE)
    }
}
