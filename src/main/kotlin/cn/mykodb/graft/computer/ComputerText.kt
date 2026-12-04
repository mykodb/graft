package cn.mykodb.graft.computer

import net.minecraft.network.chat.Component
import java.util.Locale

/** 计算机/RTG 界面的文案与数字格式。 */
object ComputerText {

    /** 内部状态码 → 语言键；未知状态原样显示。 */
    fun status(code: String): Component =
        Component.translatable("graft.computer.status." + code.lowercase().replace(' ', '_'))

    fun fmt1(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

    fun fmt2(value: Double): String = String.format(Locale.ROOT, "%.2f", value)
}
