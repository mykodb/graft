package cn.mykodb.graft.docs.embed

import cn.mykodb.graft.docs.DocsLang

import cn.mykodb.graft.docs.layout.DocTheme
import cn.mykodb.graft.docs.model.Embed
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.NbtOps
import net.minecraft.nbt.TagParser
import net.minecraft.network.chat.Component
import net.minecraft.resources.RegistryOps
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/**
 * `<item id="minecraft:diamond" count="2" nbt="{components:{...}}"/>`
 *
 * 行内是一个图标，块级是图标加名字。属性：id（必填）、count（可选）、
 * nbt（可选，SNBT 写法，和 `/give` 的物品参数一样，用来加组件/附魔）。
 */
private val stackCache = HashMap<String, ItemStack>()

private fun resolveItem(embed: Embed): ItemStack? {
    val idText = EmbedIds.raw(embed) ?: return null
    val count = embed.attrs["count"]?.toIntOrNull()?.coerceIn(1, 64) ?: 1
    val nbtText = embed.attrs["nbt"]?.trim()?.takeIf { it.isNotEmpty() }
    val cacheKey = "$idText#$count#$nbtText"
    stackCache[cacheKey]?.let { return it }
    val id = EmbedIds.parse(idText) ?: return null
    val item = BuiltInRegistries.ITEM.getValue(id)
    if (item == Items.AIR) return null
    // 资源还没加载完时物品的组件还没绑定，这时建 ItemStack 会抛 NPE，先按失败处理
    val stack = if (nbtText != null) stackFromNbt(nbtText, idText, count) ?: return null
    else runCatching { ItemStack(item, count) }.getOrNull() ?: return null
    stackCache[cacheKey] = stack
    return stack
}

/**
 * 用 SNBT 建物品。
 *
 * `nbt` 只写额外数据（`components` 之类）时，`id` 和 `count` 取标签属性补进去；
 * 自己写了 `id`/`count` 的以 nbt 里的为准（和 `/give` 的写法一致）。
 */
private fun stackFromNbt(text: String, idText: String, count: Int): ItemStack? {
    val level = Minecraft.getInstance().level ?: return null
    val tag = runCatching { TagParser.parseCompoundFully(text) }.getOrNull() ?: return null
    if (!tag.contains("id")) tag.putString("id", EmbedIds.qualify(idText))
    if (!tag.contains("count")) tag.putInt("count", count)
    val ops = RegistryOps.create(NbtOps.INSTANCE, level.registryAccess())
    return ItemStack.CODEC.parse(ops, tag).result().orElse(null)?.takeIf { !it.isEmpty }
}

/** 物品 nbt 写坏时给的提示。 */
private fun nbtError(embed: Embed): String? {
    val nbtText = embed.attrs["nbt"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val idText = EmbedIds.raw(embed) ?: return null
    runCatching { TagParser.parseCompoundFully(nbtText) }.getOrNull()
        ?: return DocsLang.s("graft.docs.error.nbt", DocsLang.kind("item"), nbtText)
    val count = embed.attrs["count"]?.toIntOrNull()?.coerceIn(1, 64) ?: 1
    if (stackFromNbt(nbtText, idText, count) == null) return "物品 nbt 解析不出物品：$nbtText"
    return null
}

fun clearItemCache() {
    stackCache.clear()
}

object ItemInlineEmbed : InlineEmbed {
    override fun width(embed: Embed, font: Font): Int = 17

    override fun errorOf(embed: Embed, font: Font): String? {
        val idText = EmbedIds.raw(embed) ?: return EmbedIds.missing(DocsLang.kind("item"))
        nbtError(embed)?.let { return it }
        val id = EmbedIds.parse(idText) ?: return EmbedIds.badFormat(DocsLang.kind("item"), idText)
        val item = BuiltInRegistries.ITEM.getValue(id)
        if (item == Items.AIR) return EmbedIds.unknown(DocsLang.kind("item"), idText)
        return null
    }

    override fun height(embed: Embed, font: Font): Int = 16

    override fun render(box: EmbedBox) {
        val stack = resolveItem(box.embed)
        if (stack == null) {
            DocEmbeds.renderError(box, EmbedIds.unknown(DocsLang.kind("item"), EmbedIds.raw(box.embed) ?: ""))
            return
        }
        box.graphics.item(stack, box.x, box.y)
        box.graphics.itemDecorations(box.font, stack, box.x, box.y)
    }
}

object ItemBlockEmbed : BlockEmbed {
    override fun measure(embed: Embed, width: Int, font: Font): Int = 20

    override fun render(box: EmbedBox) {
        val stack = resolveItem(box.embed)
        if (stack == null) {
            DocEmbeds.renderError(
                box,
                nbtError(box.embed) ?: EmbedIds.unknown(DocsLang.kind("item"), EmbedIds.raw(box.embed) ?: ""),
            )
            return
        }
        box.graphics.item(stack, box.x, box.y + 2)
        box.graphics.itemDecorations(box.font, stack, box.x, box.y + 2)
        val name = box.embed.attr("label")?.let { Component.literal(it) } ?: stack.hoverName
        box.graphics.text(box.font, name, box.x + 20, box.y + 6, DocTheme.TEXT, false)
    }
}
