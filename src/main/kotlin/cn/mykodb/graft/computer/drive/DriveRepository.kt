package cn.mykodb.graft.computer.drive

import net.minecraft.resources.Identifier
import net.neoforged.neoforge.server.ServerLifecycleHooks
import org.slf4j.LoggerFactory
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.storage.LevelResource
import java.util.UUID

/**
 * 全服硬盘仓库。
 *
 * 根目录跟着存档走：`<世界存档>/graft/drives/<uuid>/`。
 * 出厂镜像（`data/<ns>/graft/images/<id>/`）第一次用到时复制到盘里，之后各自演化。
 */
object DriveRepository {

    private val LOGGER = LoggerFactory.getLogger("graft-drives")

    @Volatile
    private var store: DriveStore? = null

    fun init(server: MinecraftServer) {
        val root = server.getWorldPath(LevelResource.ROOT).resolve("graft/drives")
        store = DriveStore(root)
    }

    fun store(): DriveStore? = store

    /** 确保盘存在；不存在就创建并按需从镜像初始化。 */
    fun ensure(driveId: UUID, tier: DriveTier, image: String? = null): DriveStore? {
        val s = store ?: return null
        if (!s.exists(driveId)) {
            s.create(driveId)
            if (image != null) copyImage(s, driveId, tier, image)
        } else if (image != null && s.files(driveId).isEmpty()) {
            // 空盘（上次镜像复制失败/被格式化）→ 再试一次镜像
            copyImage(s, driveId, tier, image)
        }
        return s
    }

    fun usage(driveId: UUID, tier: DriveTier): DriveUsage? = store?.usage(driveId, tier)

    private fun copyImage(s: DriveStore, driveId: UUID, tier: DriveTier, image: String) {
        val server = ServerLifecycleHooks.getCurrentServer()
        if (server == null) {
            LOGGER.warn("drive image copy skipped: server not available (image={})", image)
            return
        }
        val resources = server.resourceManager
        val base = "graft/images/$image"

        val manifest = readResource(resources, base, "manifest.txt")
        if (manifest == null) {
            LOGGER.warn("drive image manifest missing: graft:{}", "$base/manifest.txt")
            return
        }

        for (line in manifest.lines()) {
            val path = line.trim().removePrefix("\uFEFF")
            if (path.isEmpty() || path.startsWith("#")) continue
            val text = readResource(resources, base, path)
            if (text == null) {
                LOGGER.warn("drive image file missing: graft:{}/{}", base, path)
                continue
            }
            val result = s.write(driveId, tier, path, text)
            if (result != WriteResult.OK) {
                LOGGER.warn("drive image write failed: drive={} path={} result={}", driveId, path, result)
            }
        }
    }

    private fun readResource(resources: net.minecraft.server.packs.resources.ResourceManager, base: String, path: String): String? {
        val id = Identifier.fromNamespaceAndPath("graft", "$base/$path")
        val resource = resources.getResource(id).orElse(null) ?: return null
        return runCatching { resource.openAsReader().use { it.readText() } }.getOrNull()
    }
}