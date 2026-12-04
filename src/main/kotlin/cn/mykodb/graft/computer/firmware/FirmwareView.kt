package cn.mykodb.graft.computer.firmware

/**
 * 一台机器"当前的 ROM 视图"：把固件内容（builtin id / literal blob）解析成可读的源码。
 *
 * - `builtin`：从模组 jar 里读（随模组更新）；
 * - `literal`：从 [FirmwareRepository] 里读（缺失 = 内容损坏）。
 */
class FirmwareView(
    val content: FirmwareContent,
    private val repository: FirmwareRepository? = FirmwareRepository.active,
) {

    /** `/rom` 下的程序名。 */
    fun names(): List<String> = content.entries.map { it.name }

    /** 读某个程序；不存在或 blob 缺失 → null。 */
    fun read(name: String): String? {
        val entry = content.entry(name) ?: return null
        return when (entry) {
            is FirmwareContent.Entry.Builtin -> FirmwareRom.readById(entry.id)
            is FirmwareContent.Entry.Literal -> repository?.read(entry.blob)
        }
    }

    /** `/rom/init.lua` 是否还在（引导缺失 = 机器起不来）。 */
    fun hasBoot(): Boolean = content.entry(BOOT) != null

    companion object {
        const val BOOT = "init.lua"

        /** 没有装固件物品时的默认 ROM（模组自带的那份，保证老档还能开机）。 */
        fun default(): FirmwareView = FirmwareView(
            FirmwareContent(
                FirmwareRom.names.map { name ->
                    FirmwareContent.Entry.Builtin(name, "graft:" + name.removeSuffix(".lua"))
                },
            ),
        )
    }
}
