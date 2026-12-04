package cn.mykodb.graft.computer.cable

/** 总线里的一条独立通道。 */
enum class CableLane(val key: String) {
    POWER("power"),
    DATA("data"),
    AE("ae"),

    /** 占位/测试用的白线，没有功能。 */
    WHITE("white"),
}
