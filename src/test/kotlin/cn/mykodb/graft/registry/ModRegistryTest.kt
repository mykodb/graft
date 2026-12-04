package cn.mykodb.graft.registry

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 注册表级检查：这些用例要在 Minecraft 引导下跑（`neoForge { unitTest { enable() } }`），
 * 所以能直接问注册表"东西在不在、叫什么"。
 */
class ModRegistryTest {

    @Test
    fun `无线 AP 方块注册成功`() {
        val block = ModBlocks.WIRELESS_AP.get()
        assertEquals(
            Identifier.fromNamespaceAndPath("graft", "wireless_ap"),
            BuiltInRegistries.BLOCK.getKey(block),
        )
    }

    @Test
    fun `无线 AP 方块实体类型与菜单都注册了`() {
        assertTrue(
            BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(ModBlockEntities.WIRELESS_AP.get()) != null,
            "无线 AP 的方块实体类型没注册",
        )
        assertEquals(
            Identifier.fromNamespaceAndPath("graft", "wireless_ap"),
            BuiltInRegistries.MENU.getKey(ModMenus.WIRELESS_AP.get()),
        )
    }
}
