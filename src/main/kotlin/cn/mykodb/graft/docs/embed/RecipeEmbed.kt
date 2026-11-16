package cn.mykodb.graft.docs.embed

import cn.mykodb.graft.docs.DocsLang
import cn.mykodb.graft.docs.layout.DocTheme
import cn.mykodb.graft.docs.model.Embed
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.util.context.ContextMap
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.display.*

/**
 * 配方块：`<recipe id="minecraft:oak_planks"/>`
 *
 * 原版配方自己画，不依赖 JEI：配方统一有 [RecipeDisplay]（网格形状 + 槽位 + 产物），
 * 按 display 的具体类型摆槽位就行。配方本体从集成服务器的 RecipeManager 里按 ID 取，
 * 多人游戏里客户端拿不到配方表，这时退回红框说明。
 */
object RecipeBlockEmbed : BlockEmbed {

    private const val SLOT = 18
    private const val GAP = 6
    private const val ARROW_W = 22
    private const val ARROW_H = 15
    private const val HEIGHT_PAD = 6

    private val SLOT_SPRITE: Identifier =
        Identifier.fromNamespaceAndPath("minecraft", "container/slot")

    // 从原版工作台 GUI 里抠出来、去掉背景的箭头，作为自己的贴图资源
    private val ARROW_TEXTURE: Identifier =
        Identifier.fromNamespaceAndPath("graft", "textures/gui/recipe_arrow.png")

    private data class Layout(
        val width: Int,
        val height: Int,
        val slots: List<Placed>,
        val arrowX: Int,
        val arrowY: Int,
        /** 画不出完整骨架时挂在下面的一行说明。 */
        val note: String? = null,
        /** 连产物都解析不出来，按不兼容处理。 */
        val error: Boolean = false,
        /** 不兼容时用来在提示里写清是哪种 display。 */
        val errorDetail: String? = null,
    )

    private data class Placed(
        val x: Int,
        val y: Int,
        val display: SlotDisplay? = null,
        /** 已经解析好的产物，用于「没有布局定义」时逐个画输出。 */
        val stack: ItemStack? = null,
    )

    override fun measure(embed: Embed, width: Int, font: net.minecraft.client.gui.Font): Int {
        val layout = layoutOf(embed) ?: return 22 + HEIGHT_PAD
        val note = if (layout.note == null) 0 else font.lineHeight + 2
        val label = if (embed.attr("label") == null) 0 else font.lineHeight + 2
        return layout.height + label + note + HEIGHT_PAD
    }

    override fun render(box: EmbedBox) {
        val layout = layoutOf(box.embed)
        if (layout == null) {
            DocEmbeds.renderError(box, failureMessage(box.embed))
            return
        }
        if (layout.error) {
            val id = EmbedIds.raw(box.embed) ?: "?"
            val detail = layout.errorDetail ?: box.embed.attr("id") ?: "?"
            DocEmbeds.renderError(box, DocsLang.s("graft.docs.error.recipe_unsupported", detail, id))
            return
        }
        val painter = Painter(box, contextMap())
        // 排版坐标是相对这个块左上角的，画的时候要加上块自己的位置
        layout.slots.forEach { placed -> painter.slot(placed, box.x, box.y) }
        if (layout.note == null) {
            painter.arrow(box.x + layout.arrowX, box.y + layout.arrowY)
        }
        // 成对标签里的文字（<recipe ...>木棍</recipe>）画在骨架下面
        var captionY = box.y + layout.height + 2
        box.embed.attr("label")?.let { label ->
            box.graphics.text(box.font, label, box.x, captionY, DocTheme.MUTED, false)
            captionY += box.font.lineHeight + 2
        }
        layout.note?.let { note ->
            box.graphics.text(box.font, note, box.x, captionY, DocTheme.MUTED, false)
        }
    }

    private fun failureMessage(embed: Embed): String {
        val id = EmbedIds.raw(embed) ?: return EmbedIds.missing(DocsLang.kind("recipe"))
        val client = Minecraft.getInstance()
        return when {
            client.singleplayerServer == null && client.level != null ->
                DocsLang.s("graft.docs.error.recipe_singleplayer", id)

            else -> DocsLang.s("graft.docs.error.recipe_not_found", id)
        }
    }

    /** 客户端只有配方书里的 display，没有带 ID 的配方表，所以走集成服务器。 */
    private fun resolve(embed: Embed): RecipeDisplay? {
        val idText = EmbedIds.raw(embed) ?: return null
        val id = EmbedIds.parse(idText) ?: return null
        val server = Minecraft.getInstance().singleplayerServer ?: return null
        val manager = server.recipeManager
        val key = ResourceKey.create(Registries.RECIPE, id)
        val holder = manager.byKey(key).orElse(null) ?: return null
        holder.value().display().firstOrNull()?.let { return it }
        var found: RecipeDisplay? = null
        manager.listDisplaysForRecipe(key) { entry -> if (found == null) found = entry.display }
        return found
    }

    private fun layoutOf(embed: Embed): Layout? {
        val id = EmbedIds.raw(embed) ?: return null
        if (layouts.containsKey(id)) return layouts[id]
        val layout = resolve(embed)?.let { layoutOf(it) }
        layouts[id] = layout
        return layout
    }

    private fun contextMap(): ContextMap? {
        val level = Minecraft.getInstance().level ?: return null
        if (contextLevel === level) return contextCached
        val context = SlotDisplayContext.fromLevel(level)
        contextLevel = level
        contextCached = context
        return context
    }

    private fun layoutOf(display: RecipeDisplay): Layout = when (display) {
        is ShapedCraftingRecipeDisplay ->
            crafting(display.width, display.height, display.ingredients, display.result)

        is ShapelessCraftingRecipeDisplay ->
            crafting(3, 3, display.ingredients(), display.result())

        is FurnaceRecipeDisplay -> furnace(display)
        is SmithingRecipeDisplay -> smithing(display)
        is StonecutterRecipeDisplay -> stonecutter(display)
        // 没有布局定义的类型：箭头照画，产物有几个就排几个格子
        else -> {
            val outputs = outputsOf(display.result())
            if (outputs.isEmpty()) {
                return Layout(width = SLOT, height = SLOT, slots = emptyList(), arrowX = 0, arrowY = 0, error = true)
            }
            val arrowX = 0
            val firstX = arrowX + ARROW_W + GAP
            Layout(
                width = firstX + maxOf(1, outputs.size) * SLOT,
                height = SLOT,
                slots = if (outputs.isEmpty()) {
                    listOf(Placed(firstX, 0))
                } else {
                    outputs.mapIndexed { index, stack -> Placed(firstX + index * SLOT, 0, stack = stack) }
                },
                arrowX = arrowX,
                arrowY = (SLOT - ARROW_H) / 2,
                note = DocsLang.s("graft.docs.recipe.no_layout_note"),
            )
        }
    }

    /** 产物可能是一个标签，解析出全部候选物品，按顺序各占一格。 */
    private fun outputsOf(result: SlotDisplay): List<ItemStack> {
        val context = contextMap() ?: return emptyList()
        return runCatching { result.resolveForStacks(context) }.getOrDefault(emptyList())
    }

    /**
     * 工作台配方一律按完整的 3×3 骨架排：
     * 只有两个材料的配方也占满九格，看到的形状就是工作台本身。
     */
    private fun crafting(
        width: Int,
        height: Int,
        ingredients: List<SlotDisplay?>,
        result: SlotDisplay,
    ): Layout {
        val cells = mutableListOf<Placed>()
        for (row in 0 until 3) {
            for (column in 0 until 3) {
                val index = row * width + column
                val inside = row < height && column < width
                cells += Placed(column * SLOT, row * SLOT, if (inside) ingredients.getOrNull(index) else null)
            }
        }
        return withResult(cells, 3 * SLOT, 3 * SLOT, result)
    }

    /** 熔炉（熔炼/烟熏/高炉）：只画材料和成品，燃料不画。 */
    private fun furnace(display: FurnaceRecipeDisplay): Layout =
        withResult(listOf(Placed(0, 0, display.ingredient())), SLOT, SLOT, display.result())

    /** 锻造台：模板、底材、附加自上而下。 */
    private fun smithing(display: SmithingRecipeDisplay): Layout {
        val cells = listOf(
            Placed(0, 0, display.template()),
            Placed(0, SLOT, display.base()),
            Placed(0, 2 * SLOT, display.addition()),
        )
        return withResult(cells, SLOT, 3 * SLOT, display.result())
    }

    /** 切石机：一个输入，箭头，成品。 */
    private fun stonecutter(display: StonecutterRecipeDisplay?): Layout =
        stonecutter(display?.input(), display?.result() ?: return Layout(0, 0, emptyList(), 0, 0))

    private fun stonecutter(input: SlotDisplay?, result: SlotDisplay): Layout =
        withResult(listOf(Placed(0, 0, input)), SLOT, SLOT, result)

    /** 把左边这堆格子加上箭头和右边产物槽，整体尺寸跟着算出来。 */
    private fun withResult(cells: List<Placed>, leftWidth: Int, leftHeight: Int, result: SlotDisplay): Layout {
        val arrowX = leftWidth + GAP
        val arrowY = (leftHeight - ARROW_H) / 2
        val resultX = arrowX + ARROW_W + GAP
        val height = maxOf(leftHeight, SLOT)
        val resultY = (height - SLOT) / 2
        return Layout(
            width = resultX + SLOT,
            height = height,
            slots = cells + Placed(resultX, resultY, result),
            arrowX = arrowX,
            arrowY = arrowY,
        )
    }

    /** 排好的配方块布局，按配方 id 缓存；重新打开文档时清空。 */
    private val layouts = HashMap<String, Layout?>()

    /** 槽位上下文跟着 level 走，同一个 level 上只建一次。 */
    private var contextLevel: net.minecraft.world.level.Level? = null
    private var contextCached: ContextMap? = null

    /** 解析过的槽位候选，按 display 缓存；重新打开文档时清空。 */
    private val resolved = HashMap<SlotDisplay, List<ItemStack>>()

    fun clearRecipeCache() {
        layouts.clear()
        contextLevel = null
        contextCached = null
        resolved.clear()
    }

    private class Painter(val box: EmbedBox, val context: ContextMap?) {


        fun slot(placed: Placed, offsetX: Int = 0, offsetY: Int = 0) {
            val graphics = box.graphics
            val x = offsetX + placed.x
            val y = offsetY + placed.y
            // 原版物品槽是一个 GUI sprite，直接贴过来比自己画框稳
            graphics.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT_SPRITE, x, y, SLOT, SLOT)
            val stack = placed.stack ?: placed.display?.let { nextInCycle(it) }
            if (stack == null || stack.isEmpty) return
            graphics.item(stack, x + 1, y + 1)
            graphics.itemDecorations(box.font, stack, x + 1, y + 1)
        }

        fun arrow(x: Int, y: Int) {
            box.graphics.blit(
                RenderPipelines.GUI_TEXTURED, ARROW_TEXTURE, x, y,
                0f, 0f, ARROW_W, ARROW_H, ARROW_W, ARROW_H,
            )
        }

        /** 标签匹配的槽位按秒轮询候选，解析结果缓存，每帧只做一次取模。 */
        private fun nextInCycle(display: SlotDisplay): ItemStack? {
            val context = context ?: return null
            val candidates = resolved.getOrPut(display) {
                runCatching { display.resolveForStacks(context) }.getOrDefault(emptyList())
            }
            if (candidates.isEmpty()) return null
            val index = ((System.currentTimeMillis() / 1000L) % candidates.size).toInt()
            return candidates[index]
        }
    }
}
