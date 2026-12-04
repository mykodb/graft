package cn.mykodb.graft.client

import cn.mykodb.graft.Graft
import cn.mykodb.graft.docs.DocsCaches
import cn.mykodb.graft.docs.embed.StructurePictureInPictureRenderer
import cn.mykodb.graft.docs.embed.StructureRenderState
import cn.mykodb.graft.docs.ui.DocsScreen
import cn.mykodb.graft.computer.cable.CableSyncCache
import cn.mykodb.graft.registry.ModBlockEntities
import cn.mykodb.graft.registry.ModMenus
import cn.mykodb.graft.scratch.ScratchCardTitles
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.*
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider
import org.lwjgl.glfw.GLFW
import java.util.concurrent.CompletableFuture

// RegisterMenuScreensEvent 继承 IModBusEvent，会自动注册到 mod 事件总线。
// Kotlin object 会被按“实例”注册，因此处理方法不能是 static（不要加 @JvmStatic）。
@EventBusSubscriber(modid = Graft.MOD_ID, value = [Dist.CLIENT])
object ClientEvents {

    /** 打开文档阅读器。 */
    val OPEN_DOCS: KeyMapping = KeyMapping(
        "key.graft.open_docs",
        InputConstants.Type.KEYSYM,
        GLFW.GLFW_KEY_F10,
        KeyMapping.Category.MISC,
    )

    @SubscribeEvent
    fun onRegisterKeyMappings(event: RegisterKeyMappingsEvent) {
        event.register(OPEN_DOCS)
    }

    @SubscribeEvent
    fun onRegisterMenuScreens(event: RegisterMenuScreensEvent) {
        event.register(ModMenus.SCRATCH_CARD.get()) { menu, inventory, title ->
            ScratchCardScreen(menu, inventory, title)
        }
        event.register(ModMenus.COMPUTER_MODULES.get()) { menu, inventory, title ->
            ComputerModulesScreen(menu, inventory, title)
        }
        event.register(ModMenus.DRIVE_BANK.get()) { menu, inventory, title ->
            DriveBankScreen(menu, inventory, title)
        }
        event.register(ModMenus.WIRELESS_AP.get()) { menu, inventory, title ->
            WirelessApScreen(menu, inventory, title)
        }
    }

    /**
     * 资源包重载（F3+T、换材质包、切语言）后，文档里的图片、结构/实体/方块预览缓存
     * 和已经画好的离屏纹理都要作废，否则会继续显示旧贴图。
     */
    @SubscribeEvent
    fun onAddClientReloadListeners(event: AddClientReloadListenersEvent) {
        event.addListener(Identifier.fromNamespaceAndPath(Graft.MOD_ID, "docs_cache")) { _, _, barrier, executor ->
            barrier.wait(CompletableFuture.completedFuture(Unit))
                .thenAcceptAsync({ DocsCaches.invalidateAll() }, executor)
        }
    }

    /** 文档里的结构预览走 PiP：原版负责离屏纹理、投影和贴回，我们只画方块模型。 */
    @SubscribeEvent
    fun onRegisterPictureInPictureRenderers(event: RegisterPictureInPictureRenderersEvent) {
        event.register(StructureRenderState::class.java) { buffers ->
            StructurePictureInPictureRenderer(buffers)
        }
    }

    @SubscribeEvent
    fun onRegisterBlockStateModels(event: net.neoforged.neoforge.client.event.RegisterBlockStateModels) {
        event.registerModel(
            net.minecraft.resources.Identifier.fromNamespaceAndPath("graft", "camouflage"),
            CamouflageUnbaked.CODEC,
        )
    }

    @SubscribeEvent
    fun onLevelUnload(event: net.neoforged.neoforge.event.level.LevelEvent.Unload) {
        if (event.level.isClientSide) CableSyncCache.clear()
    }

    /** 线缆的臂由方块实体渲染器画（每条通道独立方向）。 */
    @SubscribeEvent
    fun onRegisterBlockEntityRenderers(event: net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers) {
        event.registerBlockEntityRenderer(ModBlockEntities.CABLE.get()) { context: BlockEntityRendererProvider.Context ->
            CableRenderer(context)
        }
    }

    @SubscribeEvent
    fun onClientTick(event: ClientTickEvent.Post) {
        val minecraft = Minecraft.getInstance()
        // 把客户端当前 level 的注册表快照交给物品标题解析（纯客户端连远程服时用）
        ScratchCardTitles.updateClientRegistryAccess(minecraft.level?.registryAccess())
        while (OPEN_DOCS.consumeClick()) {
            if (minecraft.screen == null && minecraft.level != null) DocsScreen.open()
        }
    }
}
