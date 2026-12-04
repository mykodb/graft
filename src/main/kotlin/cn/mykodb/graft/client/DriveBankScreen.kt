package cn.mykodb.graft.client

import cn.mykodb.graft.computer.drive.DriveBankMenu
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.Inventory

/** 硬盘库界面：8 个硬盘槽。 */
class DriveBankScreen(
    menu: DriveBankMenu,
    inventory: Inventory,
    title: Component,
) : OwnershipScreen<DriveBankMenu>(
    menu, inventory, title, DriveBankMenu.WIDTH, DriveBankMenu.HEIGHT,
) {

    override fun drawContent(
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xF0141418.toInt())
        for (slot in menu.slots) {
            graphics.blitSprite(
                RenderPipelines.GUI_TEXTURED,
                SLOT,
                leftPos + slot.x - 1,
                topPos + slot.y - 1,
                18,
                18,
            )
        }

    }

    private companion object {
        val SLOT: Identifier = Identifier.withDefaultNamespace("container/slot")
    }
}
