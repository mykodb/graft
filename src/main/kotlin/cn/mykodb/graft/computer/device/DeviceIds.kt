package cn.mykodb.graft.computer.device


/**
 * 设备短地址：`类型@哈希`。
 *
 * 种子是**设备自己的持久 UUID**，不是坐标：
 *  - 方块会动（飞行器、可移动结构），坐标会变；
 *  - UUID 在放置时生成一次、存在方块实体里，随方块走。
 *
 * 64 位、base36 编码（13 个字符）：百万设备碰撞概率约 2.7×10⁻⁸。
 */
object DeviceIds {

    /** `lamp@k3f9x2qm1`（种子 = 设备 UUID）。 */
    fun of(type: String, uuid: java.util.UUID): String =
        "$type@${hash(uuid)}"

    /** 只算哈希（UUID → 稳定的 13 字符，64 位）。 */
    fun hash(uuid: java.util.UUID): String {
        var h = -0x340d631b7bdddcdbL            // FNV-1a 64 偏移
        h = fnv(h, uuid.toString())
        return java.lang.Long.toUnsignedString(h, 36)   // 64 位 → base36，最多 13 字符
    }

    private fun fnv(hash: Long, text: String): Long {
        var h = hash
        for (ch in text) {
            h = h xor ch.code.toLong()
            h *= 0x100000001b3L
        }
        return h
    }


}
