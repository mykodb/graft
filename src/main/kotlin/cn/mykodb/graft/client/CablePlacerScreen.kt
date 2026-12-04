package cn.mykodb.graft.client

import cn.mykodb.graft.computer.cable.CableLane
import cn.mykodb.graft.computer.cable.PlacerConfigPayload
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.neoforged.neoforge.client.network.ClientPacketDistributor

/**
 * 铺线工具设置：选择要铺的通道 + 路径模式。
 * 点击即时保存（发回服务端写进物品组件）。
 */
class CablePlacerScreen(
    private var lanesMask: Int,
    private var pathMode: Int,
) : Screen(Component.translatable("graft.placer.title")) {

    private val laneButtons = CableLane.entries.mapIndexed { index, lane ->
        lane to Rect(10 + index * 40, 34, 36, 20)
    }
    private val pathL = Rect(10, 70, 70, 20)
    private val pathStraight = Rect(86, 70, 70, 20)
    private val doneButton = Rect(10, 100, 70, 20)

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        graphics.fill(0, 0, width, height, BACKGROUND)
        graphics.text(font, title, 10, 10, TITLE_COLOR, false)

        for ((lane, rect) in laneButtons) {
            val selected = lanesMask and (1 shl lane.ordinal) != 0
            graphics.fill(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h, if (selected) SELECTED else UNSELECTED)
            graphics.text(font, lane.key.take(1).uppercase(), rect.x + 14, rect.y + 6, LABEL_COLOR, false)
        }

        drawButton(graphics, pathL, pathMode == 0, Component.translatable("graft.placer.path_l"))
        drawButton(graphics, pathStraight, pathMode == 1, Component.translatable("graft.placer.path_straight"))
        drawButton(graphics, doneButton, false, Component.translatable("graft.placer.done_button"))
        graphics.text(font, Component.translatable("graft.placer.hint"), 10, 128, HINT_COLOR, false)
    }

    private fun drawButton(graphics: GuiGraphicsExtractor, rect: Rect, selected: Boolean, label: Component) {
        graphics.fill(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h, if (selected) SELECTED else UNSELECTED)
        graphics.text(font, label, rect.x + 6, rect.y + 6, LABEL_COLOR, false)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (event.button() != 0) return super.mouseClicked(event, doubleClick)
        val x = event.x().toInt()
        val y = event.y().toInt()

        for ((lane, rect) in laneButtons) {
            if (rect.contains(x, y)) {
                lanesMask = lanesMask xor (1 shl lane.ordinal)
                if (lanesMask == 0) lanesMask = 1 shl lane.ordinal
                sendConfig()
                return true
            }
        }
        if (pathL.contains(x, y)) {
            pathMode = 0
            sendConfig()
            return true
        }
        if (pathStraight.contains(x, y)) {
            pathMode = 1
            sendConfig()
            return true
        }
        if (doneButton.contains(x, y)) {
            onClose()
            return true
        }
        return super.mouseClicked(event, doubleClick)
    }

    private fun sendConfig() {
        ClientPacketDistributor.sendToServer(PlacerConfigPayload(lanesMask, pathMode))
    }

    override fun isPauseScreen(): Boolean = false

    private data class Rect(val x: Int, val y: Int, val w: Int, val h: Int) {
        fun contains(mx: Int, my: Int): Boolean = mx in x until x + w && my in y until y + h
    }

    companion object {
        private const val BACKGROUND = 0xE0202020.toInt()
        private const val SELECTED = 0xFF3A6EA5.toInt()
        private const val UNSELECTED = 0xFF404040.toInt()
        private const val TITLE_COLOR = 0xFFFFFFFF.toInt()
        private const val LABEL_COLOR = 0xFFE0E0E0.toInt()
        private const val HINT_COLOR = 0xFF9A9A9A.toInt()
    }
}
