package cn.mykodb.graft.client

import cn.mykodb.graft.computer.wireless.WirelessApActionPayload
import cn.mykodb.graft.computer.wireless.WirelessApMenu
import cn.mykodb.graft.computer.wireless.WirelessApView
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory
import net.neoforged.neoforge.client.network.ClientPacketDistributor

/**
 * 无线 AP 配置界面：策略开关 + 容量 + 待批准列表。
 *
 * 所有动作都是一发 [WirelessApActionPayload]；服务端改完状态后推一份新的
 * [cn.mykodb.graft.computer.wireless.WirelessApSyncPayload] 回来，界面直接换 view。
 * 只有主人（或公开 AP）能改，其他人看到的是只读视图。
 */
class WirelessApScreen(
    menu: WirelessApMenu,
    inventory: Inventory,
    title: Component,
) : OwnershipScreen<WirelessApMenu>(
    menu, inventory, title, WirelessApMenu.WIDTH, WirelessApMenu.HEIGHT,
) {

    /** 服务端推来新状态：换掉视图即可。 */
    fun update(view: WirelessApView) {
        menu.update(view)
    }

    /** 供网络包比对（只刷新自己这扇窗）。 */
    fun containerId(): Int = menu.containerId

    override fun drawContent(
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xF0141418.toInt())
        val view = menu.view

        // 状态摘要（右侧一列纯文字）
        label(graphics, leftPos + 94, topPos + 24, Component.translatable("graft.ap.clients", view.clients, view.maxClients))
        label(graphics, leftPos + 94, topPos + 42, Component.translatable("graft.ap.pending_count", view.pending.size))

        if (!view.canConfigure) {
            label(graphics, leftPos + 8, topPos + 24, Component.translatable("graft.ap.readonly"))
            return
        }

        for (button in buttons()) {
            drawPill(graphics, button, mouseX, mouseY)
        }
        drawPending(graphics)
    }

    /** 当前应该显示的所有可点方块（绘制和命中共用一份布局）。 */
    private fun buttons(): List<Button> {
        val view = menu.view
        val id = menu.containerId
        val list = ArrayList<Button>()

        fun toggle(x: Int, y: Int, labelKey: String, on: Boolean, action: String) {
            list += Button(
                leftPos + x, topPos + y, COLUMN_W, ROW_H,
                Component.translatable(labelKey), on, true,
                WirelessApActionPayload(id, action),
            )
        }
        toggle(8, 20, "graft.ap.auto", view.autoApprove, WirelessApActionPayload.ACTION_AUTO_APPROVE)
        toggle(8, 38, "graft.ap.read", view.allowRead, WirelessApActionPayload.ACTION_ALLOW_READ)
        toggle(8, 56, "graft.ap.write", view.allowWrite, WirelessApActionPayload.ACTION_ALLOW_WRITE)
        toggle(8, 74, "graft.ap.storage", view.allowStorage, WirelessApActionPayload.ACTION_ALLOW_STORAGE)

        // 容量：点一下轮换到下一档
        list += Button(
            leftPos + 8, topPos + 92, COLUMN_W, ROW_H,
            Component.translatable("graft.ap.capacity", view.maxClients), true, true,
            WirelessApActionPayload(id, WirelessApActionPayload.ACTION_MAX_CLIENTS),
        )

        // 待批准列表：最多显示 MAX_ROWS 条，逐条批准/拒绝
        view.pending.take(MAX_ROWS).forEachIndexed { index, entry ->
            val y = topPos + PENDING_Y + index * ROW_H
            list += Button(
                leftPos + PENDING_BTN_X, y, BTN_W, ROW_H,
                Component.translatable("graft.ap.approve"), false, true,
                WirelessApActionPayload(id, WirelessApActionPayload.ACTION_APPROVE, entry.client),
            )
            list += Button(
                leftPos + PENDING_BTN_X + BTN_W + 2, y, BTN_W, ROW_H,
                Component.translatable("graft.ap.deny"), false, true,
                WirelessApActionPayload(id, WirelessApActionPayload.ACTION_DENY, entry.client),
            )
        }

        // 底部批量操作
        list += Button(
            leftPos + 8, topPos + 150, COLUMN_W, ROW_H,
            Component.translatable("graft.ap.approve_all"), false, view.pending.isNotEmpty(),
            WirelessApActionPayload(id, WirelessApActionPayload.ACTION_APPROVE_ALL),
        )
        list += Button(
            leftPos + 94, topPos + 150, COLUMN_W, ROW_H,
            Component.translatable("graft.ap.deny_all"), false, view.pending.isNotEmpty(),
            WirelessApActionPayload(id, WirelessApActionPayload.ACTION_DENY_ALL),
        )
        return list
    }

    private fun drawPending(graphics: GuiGraphicsExtractor) {
        val pending = menu.view.pending
        if (pending.isEmpty()) {
            label(graphics, leftPos + 8, topPos + PENDING_Y + 3, Component.translatable("graft.ap.none"))
            return
        }
        pending.take(MAX_ROWS).forEachIndexed { index, entry ->
            val y = topPos + PENDING_Y + index * ROW_H
            val who = entry.client.take(8)
            val text = if (entry.payload.isBlank()) who else "$who ${entry.payload}"
            graphics.text(
                font, fit(text, 108), leftPos + 8, y + 3, 0xFFCCCCCC.toInt(), false,
            )
        }
    }

    private fun drawPill(graphics: GuiGraphicsExtractor, button: Button, mouseX: Int, mouseY: Int) {
        val hovered = button.enabled &&
            mouseX in button.x until button.x + button.w && mouseY in button.y until button.y + button.h
        val bg = when {
            !button.enabled -> 0xFF1C1C20.toInt()
            hovered -> 0xFF3A3A44.toInt()
            else -> 0xFF24242A.toInt()
        }
        graphics.fill(button.x, button.y, button.x + button.w, button.y + button.h, bg)
        val text = if (button.on) {
            button.label.string + " " + Component.translatable("graft.ap.on").string
        } else {
            button.label.string
        }
        val color = if (button.enabled) 0xFFCCCCCC.toInt() else 0xFF777777.toInt()
        val center = button.x + (button.w - font.width(text)) / 2
        graphics.text(font, text, center, button.y + 3, color, false)
    }

    private fun label(graphics: GuiGraphicsExtractor, x: Int, y: Int, text: Component) {
        graphics.text(font, text.string, x, y, 0xFFAAAAAA.toInt(), false)
    }

    private fun fit(text: String, width: Int): String {
        if (font.width(text) <= width) return text
        var cut = text
        while (cut.isNotEmpty() && font.width(cut) > width) cut = cut.dropLast(1)
        return cut
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (super.mouseClicked(event, doubleClick)) return true
        val mx = event.x().toInt()
        val my = event.y().toInt()
        for (button in buttons()) {
            if (!button.enabled) continue
            if (mx !in button.x until button.x + button.w) continue
            if (my !in button.y until button.y + button.h) continue
            ClientPacketDistributor.sendToServer(button.payload)
            return true
        }
        return false
    }

    private data class Button(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val label: Component,
        val on: Boolean,
        val enabled: Boolean,
        val payload: WirelessApActionPayload,
    )

    private companion object {
        const val COLUMN_W = 74
        const val ROW_H = 14
        const val BTN_W = 26
        const val MAX_ROWS = 3
        const val PENDING_Y = 106
        const val PENDING_BTN_X = 116
    }
}