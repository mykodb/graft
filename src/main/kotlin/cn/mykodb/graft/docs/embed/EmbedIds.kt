package cn.mykodb.graft.docs.embed

import cn.mykodb.graft.docs.DocsLang

import cn.mykodb.graft.docs.model.Embed
import net.minecraft.resources.Identifier

/**
 * 嵌入标签里 `id` 属性 的统一入口。
 *
 * 六个嵌入原来各写一遍「取属性 → 去空白 → 判空 → 补命名空间 → Identifier.parse」，
 * 失败文案也各说各话。这里只收拢取值、补默认命名空间和解析这一层；
 * 具体错误怎么措辞仍由调用方决定（不同标签的说法本来就不一样）。
 */
internal object EmbedIds {

    /** 读 `id`：去掉首尾空白，空串按「没写」处理。 */
    fun raw(embed: Embed): String? = embed.attr("id")?.trim()?.takeIf { it.isNotEmpty() }

    /** 省略命名空间时补默认值；结构文件用 `graft`，注册表内容用 `minecraft`。 */
    fun qualify(text: String, namespace: String = "minecraft"): String =
        if (':' in text) text else "$namespace:$text"

    /** 解析成 Identifier；写坏了返回 null。 */
    fun parse(text: String, namespace: String = "minecraft"): Identifier? =
        runCatching { Identifier.parse(qualify(text, namespace)) }.getOrNull()

    fun missing(kind: String): String = DocsLang.s("graft.docs.error.missing", kind)

    fun badFormat(kind: String, text: String): String = DocsLang.s("graft.docs.error.bad_id", kind, text)

    fun unknown(kind: String, text: String): String = DocsLang.s("graft.docs.error.unknown", kind, text)
}
