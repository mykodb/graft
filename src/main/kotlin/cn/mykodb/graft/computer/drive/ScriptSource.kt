package cn.mykodb.graft.computer.drive

import java.util.UUID

/** 脚本来源：计算机 boot 时从它读入口文件，`require` 从它解析模块。 */
interface ScriptSource {
    /** 开机自动运行 init.lua；没有就返回 init.lua（调用方会回退到固件终端）。 */
    fun entry(): String = "init.lua"

    fun read(path: String): String?

    fun list(): List<String>

    /** 列某个目录下的项（默认忽略目录，返回全部）。 */
    fun list(path: String): List<String> = list()

    /** 是否可写（只有硬盘可写）。 */
    fun write(path: String, content: String): Boolean = false

    /** 删文件；换库/腾空间时用。 */
    fun delete(path: String): Boolean = false
}

/** 一块硬盘作为脚本来源。 */
class DriveScriptSource(private val driveId: UUID, private val tier: DriveTier) : ScriptSource {


    override fun read(path: String): String? = DriveRepository.store()?.read(driveId, path)

    override fun list(): List<String> = DriveRepository.store()?.files(driveId) ?: emptyList()

    override fun write(path: String, content: String): Boolean =
        DriveRepository.store()?.write(driveId, tier, path, content) == WriteResult.OK

    override fun delete(path: String): Boolean =
        DriveRepository.store()?.delete(driveId, path) == true

    fun usage(): DriveUsage? = DriveRepository.usage(driveId, tier)
}

/** 没有盘（或世界还没加载）时的空来源。 */
object EmptyScriptSource : ScriptSource {
    override fun read(path: String): String? = null

    override fun list(): List<String> = emptyList()
}
