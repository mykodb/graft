package cn.mykodb.graft.docs

import net.minecraft.network.chat.Component

/**
 * 文档界面的文案出口。
 *
 * 所有会显示在游戏里的字都走 lang 文件（`graft.docs.*`），这里只做一层转发，
 * 免得各处自己拼 `Component.translatable(...).string()`。
 */
internal object DocsLang {
    /** 取本地化文案；[args] 对应 lang 里的 `%s` 占位。 */
    fun s(key: String, vararg args: Any): String = Component.translatable(key, *args).string

    /** 嵌入元素的种类名（物品 / 方块 / 实体 / 流体 / 结构 / 配方）。 */
    fun kind(key: String): String = s("graft.docs.kind.$key")
}
