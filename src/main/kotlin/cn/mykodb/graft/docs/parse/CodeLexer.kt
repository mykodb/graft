package cn.mykodb.graft.docs.parse

/** 代码高亮的词法单元，只区分最基础的几类，够读就行。 */
enum class CodeTokenKind { PLAIN, KEYWORD, STRING, COMMENT, NUMBER, CALL, TYPE, KEY }

data class CodeToken(val text: String, val kind: CodeTokenKind)

/**
 * 极简代码词法扫描：注释、字符串、数字、关键字、调用、类型。
 *
 * 按语言只换关键字表和注释符号，不做语义分析。跨行的块注释用实例状态记住，
 * 所以一个代码块要用同一个 [CodeLexer] 逐行调用。
 */
class CodeLexer(language: String?) {
    private val family: String = when (language?.lowercase()?.trim()) {
        "kotlin", "kt", "kts" -> "kotlin"
        "java" -> "java"
        "js", "javascript", "ts", "typescript" -> "js"
        "json" -> "json"
        "lua" -> "lua"
        else -> "generic"
    }

    private var inBlockComment = false

    fun tokenize(line: String): List<CodeToken> {
        val out = ArrayList<CodeToken>()
        val plain = StringBuilder()

        fun flush() {
            if (plain.isNotEmpty()) {
                out += CodeToken(plain.toString(), CodeTokenKind.PLAIN)
                plain.setLength(0)
            }
        }

        var i = 0
        while (i < line.length) {
            if (inBlockComment) {
                val end = line.indexOf("*/", i)
                if (end < 0) {
                    out += CodeToken(line.substring(i), CodeTokenKind.COMMENT)
                    return out
                }
                out += CodeToken(line.substring(i, end + 2), CodeTokenKind.COMMENT)
                inBlockComment = false
                i = end + 2
                continue
            }

            val c = line[i]
            val pair = if (i + 1 < line.length) line.substring(i, i + 2) else ""

            // 行注释
            if (pair == "//" || (family == "lua" && pair == "--") || (c == '#' && supportsHashComment())) {
                flush()
                out += CodeToken(line.substring(i), CodeTokenKind.COMMENT)
                return out
            }
            // 块注释
            if (pair == "/*" && supportsBlockComment()) {
                flush()
                inBlockComment = true
                i += 2
                continue
            }
            // 字符串
            if (c == '"' || c == '\'' || (c == '`' && family == "js")) {
                flush()
                val end = findStringEnd(line, i, c)
                val isKey = family == "json" && isFollowedByColon(line, end)
                out += CodeToken(
                    line.substring(i, end),
                    if (isKey) CodeTokenKind.KEY else CodeTokenKind.STRING,
                )
                i = end
                continue
            }
            // 数字
            if (c.isDigit() || (c == '.' && i + 1 < line.length && line[i + 1].isDigit() && plain.isEmpty())) {
                flush()
                var j = i
                while (j < line.length && (line[j].isLetterOrDigit() || line[j] == '.' || line[j] == '_')) j++
                out += CodeToken(line.substring(i, j), CodeTokenKind.NUMBER)
                i = j
                continue
            }
            // 标识符
            if (c.isLetter() || c == '_' || c == '$') {
                var j = i
                while (j < line.length && (line[j].isLetterOrDigit() || line[j] == '_' || line[j] == '$')) j++
                val word = line.substring(i, j)
                when {
                    isKeyword(word) -> {
                        flush()
                        out += CodeToken(word, CodeTokenKind.KEYWORD)
                    }

                    isCall(word, line, j) -> {
                        flush()
                        out += CodeToken(word, CodeTokenKind.CALL)
                    }

                    word.first().isUpperCase() -> {
                        flush()
                        out += CodeToken(word, CodeTokenKind.TYPE)
                    }

                    else -> plain.append(word)
                }
                i = j
                continue
            }
            plain.append(c)
            i++
        }
        flush()
        return out
    }

    private fun supportsHashComment(): Boolean =
        family == "generic" || family == "lua"

    private fun supportsBlockComment(): Boolean =
        family == "kotlin" || family == "java" || family == "js"

    private fun findStringEnd(line: String, start: Int, quote: Char): Int {
        var i = start + 1
        while (i < line.length) {
            when {
                line[i] == '\\' -> i += 2
                line[i] == quote -> return i + 1
                else -> i++
            }
        }
        return line.length
    }

    private fun isKeyword(word: String): Boolean = word in KEYWORDS.getValue(family)

    /** JSON 里引号后面紧跟冒号的当成键，和值区分开。 */
    private fun isFollowedByColon(line: String, from: Int): Boolean {
        var k = from
        while (k < line.length && line[k] == ' ') k++
        return k < line.length && line[k] == ':'
    }

    /** 后面紧跟左括号的标识符当作调用/方法名。 */
    private fun isCall(word: String, line: String, nextIndex: Int): Boolean {
        var k = nextIndex
        while (k < line.length && line[k] == ' ') k++
        return k < line.length && line[k] == '('
    }

    private companion object {
        private val KOTLIN_TAIL = """
            fun val var if else when for while do return break continue class object interface data enum
            import package public private protected internal override open abstract sealed lateinit companion
            suspend init try catch finally throw null true false is in as this super object typealias
            sealed by get set constructor vararg inline noinline crossinline reified where out
        """.trimIndent()

        private val JAVA = """
            public private protected class interface extends implements static final abstract void
            int long double float boolean char byte short if else for while do return break continue
            new import package try catch finally throw throws this super null true false instanceof
            record enum synchronized volatile transient native strictfp assert switch case default
        """.trimIndent()

        private val JS = """
            function const let var if else for while do return break continue class extends new
            import export default async await try catch finally throw this super null true false
            undefined typeof instanceof in of delete yield static get set
        """.trimIndent()

        private val LUA = """
            function local end if then else elseif for while do return break repeat until and or not
            nil true false in pairs ipairs self
        """.trimIndent()

        private val JSON = "true false null"

        private val KEYWORDS: Map<String, Set<String>> = mapOf(
            "kotlin" to ("$KOTLIN_TAIL $JAVA").words(),
            "java" to ("$JAVA $KOTLIN_TAIL").words(),
            "js" to ("$JS $JAVA").words(),
            "lua" to LUA.words(),
            "json" to JSON.words(),
            "generic" to ("$KOTLIN_TAIL $JAVA $JS $LUA").words(),
        )

        private fun String.words(): Set<String> =
            split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
    }
}
