package cn.mykodb.graft.client

import net.minecraft.client.input.KeyEvent
import org.lwjgl.glfw.GLFW

/**
 * 快捷键匹配：配置里写 "ctrl+t"、"shift+f1"、"alt+enter" 这种字符串。
 * 键名来自 GLFW 常量（GLFW_KEY_T → "t"，GLFW_KEY_PAGE_UP → "pageup"/"page_up"）。
 */
object TerminalKeys {

    private val keyCodes: Map<String, Int> = buildMap {
        for (field in GLFW::class.java.fields) {
            val name = field.name
            if (!name.startsWith("GLFW_KEY_")) continue
            val key = runCatching { field.getInt(null) }.getOrNull() ?: continue
            val plain = name.removePrefix("GLFW_KEY_").lowercase()
            put(plain, key)
            put(plain.replace("_", ""), key)
        }
    }

    /** 事件是否匹配 spec（大小写不敏感）。 */
    fun matches(event: KeyEvent, spec: String): Boolean {
        val parts = spec.trim().lowercase().split('+').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return false
        val wantCtrl = "ctrl" in parts || "control" in parts
        val wantShift = "shift" in parts
        val wantAlt = "alt" in parts
        // 最后一个非修饰键就是主键
        val keyName = parts.lastOrNull { it !in setOf("ctrl", "control", "shift", "alt") } ?: return false
        val code = keyCodes[keyName] ?: return false
        return event.key() == code &&
            event.hasControlDown() == wantCtrl &&
            event.hasShiftDown() == wantShift &&
            event.hasAltDown() == wantAlt
    }
}
