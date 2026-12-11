package cn.mykodb.graft.computer

/**
 * 脚本接口清单 + 加载期扫描。
 *
 * 目的：固件/程序是冻结的，但接口会变。**在加载时**就把它引用了不存在的接口报出来，
 * 而不是等运行到那一行才静默失败（比如字段改名后读到 nil）。
 *
 * 只检查"我们自己的接口"（sys / fs / term / colors / event），标准库不管；
 * 字符串和注释里的内容会先被剥掉，避免误报。
 */
object LuaApiManifest {

    /** 命名空间 → 直接成员。叶子（函数）不出现在 key 里。 */
    private val MEMBERS: Map<String, Set<String>> = mapOf(
        "sys" to setOf("device", "wireless", "power", "sound", "event", "has", "caps", "cwd", "cd"),
        "sys.device" to setOf("list", "get", "all", "categories"),
        "sys.wireless" to setOf("find", "open", "close", "list", "device", "cost", "request", "status"),
        "sys.power" to setOf("energy", "capacity"),
        "sys.sound" to setOf("play", "tone", "sequence", "volume"),
        "sys.event" to setOf("on", "off"),
        "fs" to setOf("list", "read", "write", "usage", "mount", "umount"),
        "term" to setOf(
            "write", "clear", "clearLine", "setCursorPos", "setCursor", "getCursorPos",
            "getSize", "size", "setTextColor", "getTextColor", "setBackgroundColor",
            "getBackgroundColor", "isColor", "scroll", "blit", "native", "current",
            "mouse", "alternate",
        ),
        "colors" to setOf(
            "white", "orange", "magenta", "lightBlue", "yellow", "lime", "pink", "gray",
            "lightGray", "cyan", "purple", "blue", "brown", "green", "red", "black",
            "combine", "subtract", "toBlit", "fromBlit",
        ),
        "event" to setOf("on", "off"),
    )

    /** 我们能识别的命名空间前缀。 */
    private val ROOTS = MEMBERS.keys.mapNotNull { it.substringBefore('.') }.toSet()

    /**
     * 扫一遍源码，返回引用了不存在的接口的全路径（去重、有序）。
     * 空列表 = 没发现问题。
     */
    fun scan(source: String): List<String> {
        val code = stripStringsAndComments(source)
        val found = LinkedHashSet<String>()
        val regex = Regex("""\b(${ROOTS.joinToString("|")})\.([A-Za-z_][A-Za-z0-9_]*)(?:\.([A-Za-z_][A-Za-z0-9_]*))?""")
        for (match in regex.findAll(code)) {
            val base = match.groupValues[1]
            val first = match.groupValues[2]
            val second = match.groupValues[3].ifEmpty { null }
            validate(base, first, second)?.let { found.add(it) }
        }
        return found.toList()
    }

    /** 第一个问题（给"加载失败"用）；没有返回 null。 */
    fun firstProblem(source: String): String? = scan(source).firstOrNull()

    private fun validate(base: String, first: String, second: String?): String? {
        val members = MEMBERS[base] ?: return null
        if (first !in members) return "$base.$first"
        if (second == null) return null
        val sub = MEMBERS["$base.$first"] ?: return "$base.$first.$second"
        if (second !in sub) return "$base.$first.$second"
        return null
    }

    /**
     * 把字符串字面量和注释换成空格（保留长度与换行，方便定位），
     * 这样 `print("sys.device.foo")` 不会误报。
     */
    internal fun stripStringsAndComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        fun blank(c: Char) {
            out.append(if (c == '\n') '\n' else ' ')
        }
        while (i < n) {
            val c = source[i]
            when {
                // 注释：--[[ ... ]] / --[==[ ... ]==] / -- 行注释
                c == '-' && i + 1 < n && source[i + 1] == '-' -> {
                    blank(c); blank(source[i + 1]); i += 2
                    val longOpen = longBracketOpen(source, i)
                    if (longOpen != null) {
                        // 长注释：吃到匹配的 ]==]
                        val (level, afterOpen) = longOpen
                        var j = afterOpen
                        while (j < n) {
                            if (source[j] == ']' && longBracketClose(source, j, level)) {
                                var k = j
                                while (k <= j + level + 1 && k < n) { blank(source[k]); k++ }
                                i = k
                                break
                            }
                            blank(source[j]); j++
                        }
                        if (j >= n) i = n
                    } else {
                        while (i < n && source[i] != '\n') { blank(source[i]); i++ }
                    }
                }
                // 长字符串 [[ ... ]] / [==[ ... ]==]
                c == '[' && longBracketOpen(source, i) != null -> {
                    val (level, afterOpen) = longBracketOpen(source, i)!!
                    var j = i
                    while (j < afterOpen) { blank(source[j]); j++ }
                    while (j < n) {
                        if (source[j] == ']' && longBracketClose(source, j, level)) {
                            var k = j
                            while (k <= j + level + 1 && k < n) { blank(source[k]); k++ }
                            j = k
                            break
                        }
                        blank(source[j]); j++
                    }
                    i = j
                }
                // 普通字符串
                c == '"' || c == '\'' -> {
                    val quote = c
                    blank(c); i++
                    while (i < n) {
                        val ch = source[i]
                        if (ch == '\\') {
                            blank(ch); i++
                            if (i < n) { blank(source[i]); i++ }
                        } else if (ch == quote) {
                            blank(ch); i++
                            break
                        } else {
                            blank(ch); i++
                        }
                    }
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    private fun longBracketOpen(s: String, at: Int): Pair<Int, Int>? {
        if (at >= s.length || s[at] != '[') return null
        var j = at + 1
        var level = 0
        while (j < s.length && s[j] == '=') { level++; j++ }
        if (j >= s.length || s[j] != '[') return null
        return level to (j + 1)
    }

    private fun longBracketClose(s: String, at: Int, level: Int): Boolean {
        if (at >= s.length || s[at] != ']') return false
        var j = at + 1
        var seen = 0
        while (j < s.length && s[j] == '=') { seen++; j++ }
        return seen == level && j < s.length && s[j] == ']'
    }
}
