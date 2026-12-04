package cn.mykodb.graft.client

import cn.mykodb.graft.computer.perm.OwnershipMenu
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component

/**
 * 归属开关的共用绘制/点击逻辑：所有继承了 [OwnershipMenu] 的界面都能直接用。
 */
object OwnershipUi {

    private const val W = 54
    private const val H = 14

    /** 在 (x, y) 画一个"公开/私有"小按钮。 */
    fun draw(graphics: GuiGraphicsExtractor, font: Font, menu: OwnershipMenu, x: Int, y: Int, mouseX: Int, mouseY: Int) {
        if (!menu.canEdit()) return
        val hovered = mouseX in x until x + W && mouseY in y until y + H
        val bg = if (hovered) 0xFF3A3A44.toInt() else 0xFF24242A.toInt()
        graphics.fill(x, y, x + W, y + H, bg)
        val text = Component.translatable(
            if (menu.isPublic()) "graft.ownership.public" else "graft.ownership.private",
        ).string
        graphics.text(font, text, x + (W - font.width(text)) / 2, y + 3, 0xFFCCCCCC.toInt(), false)
    }

    /** 点击命中就切换。 */
    fun click(menu: OwnershipMenu, x: Int, y: Int, mouseX: Int, mouseY: Int): Boolean {
        if (!menu.canEdit()) return false
        if (mouseX !in x until x + W || mouseY !in y until y + H) return false
        Minecraft.getInstance().gameMode?.handleInventoryButtonClick(
            menu.containerId,
            OwnershipMenu.BUTTON_TOGGLE_PUBLIC,
        )
        return true
    }

    const val WIDTH = W
    const val HEIGHT = H
}
