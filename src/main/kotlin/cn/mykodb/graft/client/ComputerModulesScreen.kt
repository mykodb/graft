package cn.mykodb.graft.client

import cn.mykodb.graft.computer.module.ComputerModulesMenu
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.Inventory

/**
 * 装配界面：只画槽位背景，用原版自带的容器槽位贴图（26.x 的 GUI 组件化 sprite）。
 */
class ComputerModulesScreen(
    menu: ComputerModulesMenu,
    inventory: Inventory,
    title: Component,
) : OwnershipScreen<ComputerModulesMenu>(
    menu, inventory, title, ComputerModulesMenu.WIDTH, ComputerModulesMenu.HEIGHT,
) {

    override fun drawContent(
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, PANEL)

        // 原版槽位底图：18×18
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
        const val TITLE = 0xFFBFBFBF.toInt()
        const val LABEL = 0xFF9A9A9A.toInt()
        const val PANEL = 0xF0141418.toInt()
    }
}
