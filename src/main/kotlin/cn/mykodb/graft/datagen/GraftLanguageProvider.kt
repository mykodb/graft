package cn.mykodb.graft.datagen

import cn.mykodb.graft.Graft
import net.minecraft.data.PackOutput
import net.neoforged.neoforge.common.data.LanguageProvider

/**
 * 语言文件的数据生成。每加一个语言就多注册一个实例。
 *
 * 键值集中放在下面两张表里，改文案只动这里。
 */
class GraftLanguageProvider(
    output: PackOutput,
    private val locale: String,
) : LanguageProvider(output, Graft.MOD_ID, locale) {
    override fun addTranslations() {
        val translations = if (locale == "zh_cn") ZH_CN else EN_US
        translations.forEach { (key, value) -> add(key, value) }
    }

    private companion object {
        val EN_US: Map<String, String> = linkedMapOf(
            "item.graft.scratch_card" to "Scratch Card",
            "item.graft.gui_tool" to "GUI Tool",
            "itemGroup.graft" to "Graft",
            "graft.scratch_card.common" to "Common Scratch Card",
            "graft.scratch_card.hint" to "Press Space to reveal all",
            "graft.scratch_card.close_hint" to "Click to close",
            "graft.reward.title" to "Rewards",
            "graft.reward.hint" to "Click or press Space to close",
            "graft.reward.none" to "No reward",
            "key.graft.open_docs" to "Open Docs",
            "graft.docs.title" to "Docs",
            "graft.docs.nav.documents" to "Documents",
            "graft.docs.nav.toc" to "On this page",
            "graft.docs.empty" to "No docs found under assets/graft/docs",
            "graft.docs.hint" to "Scroll to read  ·  click a heading to jump  ·  Esc to close",
            "graft.docs.hint_back" to "Scroll to read  ·  Backspace to go back  ·  Esc to close",
            "graft.docs.search.title" to "Search",
            "graft.docs.search.placeholder" to "Type to search…",
            "graft.docs.search.empty" to "No matches",
            "graft.docs.search.empty_hint" to "Enter a keyword",
            "graft.docs.search.hint" to "Up/down preview  ·  Enter to open  ·  Esc to close",
            "graft.docs.kind.item" to "item",
            "graft.docs.kind.block" to "block",
            "graft.docs.kind.entity" to "entity",
            "graft.docs.kind.fluid" to "fluid",
            "graft.docs.kind.structure" to "structure",
            "graft.docs.kind.recipe" to "recipe",
            "graft.docs.link.this_page" to "This page · %s",
            "graft.docs.error.missing" to "Missing id for %s",
            "graft.docs.error.missing_kind" to "Missing id or snbt for %s",
            "graft.docs.error.bad_id" to "Malformed %s id: %s",
            "graft.docs.error.unknown" to "Unknown %s id: %s",
            "graft.docs.error.nbt" to "Invalid SNBT for %s: %s",
            "graft.docs.error.cannot_draw" to "%s render error: %s",
            "graft.docs.error.cannot_draw_generic" to "%s render error",
            "graft.docs.error.needs_level" to "%s preview requires a loaded world",
            "graft.docs.error.needs_level_id" to "%s preview requires a loaded world: %s",
            "graft.docs.error.structure_snbt" to "Structure snbt is empty or malformed",
            "graft.docs.error.structure_file" to "Structure file missing or unreadable: %s",
            "graft.docs.error.recipe_singleplayer" to "Recipe data is only available in singleplayer: %s",
            "graft.docs.error.recipe_not_found" to "Recipe not found: %s",
            "graft.docs.error.recipe_unsupported" to "Unsupported recipe display type (%s): %s",
            "graft.docs.recipe.no_layout_note" to "No layout defined for this recipe type; outputs only",
        )

        val ZH_CN: Map<String, String> = linkedMapOf(
            "item.graft.scratch_card" to "刮刮乐",
            "item.graft.gui_tool" to "GUI 工具",
            "itemGroup.graft" to "Graft",
            "graft.scratch_card.common" to "普通刮刮乐",
            "graft.scratch_card.hint" to "空格一键刮开",
            "graft.scratch_card.close_hint" to "点击关闭",
            "graft.reward.title" to "获得奖励",
            "graft.reward.hint" to "点击或按空格关闭",
            "graft.reward.none" to "没有中奖",
            "key.graft.open_docs" to "打开文档",
            "graft.docs.title" to "文档",
            "graft.docs.nav.documents" to "文档列表",
            "graft.docs.nav.toc" to "本页目录",
            "graft.docs.empty" to "没找到文档（assets/graft/docs）",
            "graft.docs.hint" to "滚轮翻页 · 点标题跳转 · Esc 关闭",
            "graft.docs.hint_back" to "滚轮翻页 · Backspace 返回 · Esc 关闭",
            "graft.docs.search.title" to "搜索",
            "graft.docs.search.placeholder" to "输入关键词…",
            "graft.docs.search.empty" to "没有匹配的内容",
            "graft.docs.search.empty_hint" to "输入关键词开始搜索",
            "graft.docs.search.hint" to "上下键切换 · Enter 确认 · Esc 关闭",
            "graft.docs.kind.item" to "物品",
            "graft.docs.kind.block" to "方块",
            "graft.docs.kind.entity" to "实体",
            "graft.docs.kind.fluid" to "流体",
            "graft.docs.kind.structure" to "结构",
            "graft.docs.kind.recipe" to "配方",
            "graft.docs.link.this_page" to "本页 · %s",
            "graft.docs.error.missing" to "缺少%s id",
            "graft.docs.error.missing_kind" to "缺少%s id 或 snbt",
            "graft.docs.error.bad_id" to "%s id 格式不正确：%s",
            "graft.docs.error.unknown" to "未知%sid：%s",
            "graft.docs.error.nbt" to "%s 的 nbt 不是合法 SNBT：%s",
            "graft.docs.error.cannot_draw" to "%s渲染错误：%s",
            "graft.docs.error.cannot_draw_generic" to "%s渲染错误",
            "graft.docs.error.needs_level" to "%s预览需要进入世界后使用",
            "graft.docs.error.needs_level_id" to "%s预览需要进入世界后使用：%s",
            "graft.docs.error.structure_snbt" to "结构 snbt 为空或无法解析",
            "graft.docs.error.structure_file" to "结构文件不存在或无法解析：%s",
            "graft.docs.error.recipe_singleplayer" to "配方数据仅在单人游戏中可用：%s",
            "graft.docs.error.recipe_not_found" to "未找到配方：%s",
            "graft.docs.error.recipe_unsupported" to "不支持的配方展示类型（%s）：%s",
            "graft.docs.recipe.no_layout_note" to "该配方类型无布局定义，仅显示产物",
        )
    }
}
