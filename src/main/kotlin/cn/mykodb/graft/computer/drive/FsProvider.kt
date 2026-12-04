package cn.mykodb.graft.computer.drive

import java.util.UUID

/**
 * 一个可挂载的文件系统提供者。
 *
 * 本地盘和网络盘都实现这个接口，挂载表只认接口。
 * 所有路径都是"相对于挂载点"的。
 */
interface FsProvider {
    /** 是否还活着（盘被拔、网络断开等）。 */
    val alive: Boolean

    fun list(relative: String): List<String>

    fun read(relative: String): String?

    fun write(relative: String, content: String): WriteResult

    fun delete(relative: String): Boolean

    fun usage(): DriveUsage?
}

/** 本地硬盘（插在计算机槽里）。 */
class LocalDriveProvider(
    private val driveId: UUID,
    private val tier: DriveTier,
) : FsProvider {

    override val alive: Boolean
        get() = DriveRepository.store()?.exists(driveId) == true

    override fun list(relative: String): List<String> =
        flatten(DriveRepository.store()?.files(driveId) ?: emptyList(), relative)

    override fun read(relative: String): String? =
        DriveRepository.store()?.read(driveId, relative)

    override fun write(relative: String, content: String): WriteResult =
        DriveRepository.store()?.write(driveId, tier, relative, content) ?: WriteResult.NO_DRIVE

    override fun delete(relative: String): Boolean =
        DriveRepository.store()?.delete(driveId, relative) == true

    override fun usage(): DriveUsage? = DriveRepository.usage(driveId, tier)
}

/** 网络盘（硬盘库里的某一块，通过设备地址访问）。 */
class NetworkDriveProvider(
    val bankId: String,
    val slot: Int,
    private val resolve: (String, Int) -> FsProvider?,
) : FsProvider {

    private fun target(): FsProvider? = resolve(bankId, slot)

    override val alive: Boolean
        get() = target()?.alive == true

    override fun list(relative: String): List<String> = target()?.list(relative) ?: emptyList()

    override fun read(relative: String): String? = target()?.read(relative)

    override fun write(relative: String, content: String): WriteResult =
        target()?.write(relative, content) ?: WriteResult.NO_DRIVE

    override fun delete(relative: String): Boolean = target()?.delete(relative) == true

    override fun usage(): DriveUsage? = target()?.usage()
}

/** 把扁平文件列表按目录整理出子项（和 MountedSource 的展示一致）。 */
private fun flatten(files: List<String>, relative: String): List<String> {
    val prefix = if (relative.isEmpty()) "" else relative.trim('/') + "/"
    return files.mapNotNull { file ->
        val trimmed = file.trimStart('/')
        if (!trimmed.startsWith(prefix)) null
        else {
            val rest = trimmed.removePrefix(prefix)
            if (rest.isEmpty()) null
            else if (rest.contains('/')) rest.substringBefore('/') + "/" else rest
        }
    }.distinct().sorted()
}
