package cn.mykodb.graft.client

import cn.mykodb.graft.computer.perm.OwnershipMenu
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory

/**
 * 带归属开关的界面基类。
 *
 * 设备界面继承它，就自动获得右上角的"公开/私有"按钮——
 * 不需要各自记得去画、去处理点击。
 */
abstract class OwnershipScreen<T : OwnershipMenu>(
    menu: T,
    inventory: Inventory,
    title: Component,
    width: Int,
    height: Int,
) : AbstractContainerScreen<T>(menu, inventory, title, width, height) {

    private fun toggleX(): Int = leftPos + imageWidth - OwnershipUi.WIDTH - 6
    private fun toggleY(): Int = topPos + 6

    override fun extractRenderState(
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        drawContent(graphics, mouseX, mouseY, partialTick)
        OwnershipUi.draw(graphics, font, menu, toggleX(), toggleY(), mouseX, mouseY)
        super.extractRenderState(graphics, mouseX, mouseY, partialTick)
    }

    /** 子类的背景/槽位绘制。 */
    protected open fun drawContent(
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
    }

    override fun mouseClicked(event: net.minecraft.client.input.MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (OwnershipUi.click(menu, toggleX(), toggleY(), event.x().toInt(), event.y().toInt())) return true
        return super.mouseClicked(event, doubleClick)
    }
}
