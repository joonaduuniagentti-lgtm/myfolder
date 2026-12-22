package io.github.joonaduuniagentti.myfolder.core.tasks

/**
 * Just enough JSON for the tasks: their own files, and the file of the old "Tehtävät" app.
 * Objects are maps, arrays are lists, whole numbers are Long and others Double.
 */
object Json {
    class ParseException(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val reader = Reader(text.removePrefix("\uFEFF"))
        val value = reader.value(0)
        reader.space()
        if (!reader.atEnd) reader.fail("something follows the value")
        return value
    }

    fun write(value: Any?): String = StringBuilder().also { write(value, it) }.toString()

    fun write(value: Any?, out: StringBuilder) {
        when (value) {
            null -> out.append("null")
            is Boolean, is Long, is Int -> out.append(value.toString())
            is Double -> when {
                value.isNaN() || value.isInfinite() -> out.append("null")
                value == Math.rint(value) && Math.abs(value) < 1e15 -> out.append(value.toLong())
                else -> out.append(value.toString())
            }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, one) in value) {
                    if (!first) out.append(',')
                    first = false
                    string(key.toString(), out)
                    out.append(':')
                    write(one, out)
                }
                out.append('}')
            }
            is List<*> -> {
                out.append('[')
                for ((index, one) in value.withIndex()) {
                    if (index > 0) out.append(',')
                    write(one, out)
                }
                out.append(']')
            }
            else -> string(value.toString(), out)
        }
    }

    private fun string(text: String, out: StringBuilder) {
        out.append('"')
        for ((index, c) in text.withIndex()) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                // Half of an emoji cannot be stored in UTF-8, so it is written as a number.
                c < ' ' || c == '\u2028' || c == '\u2029' || isHalf(text, index) -> out.append("\\u").append(Integer.toHexString(c.code).padStart(4, '0'))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    private fun isHalf(text: String, index: Int): Boolean = when {
        text[index].isHighSurrogate() -> index + 1 >= text.length || !text[index + 1].isLowSurrogate()
        text[index].isLowSurrogate() -> index == 0 || !text[index - 1].isHighSurrogate()
        else -> false
    }

    private class Reader(private val text: String) {
        private var at = 0
        val atEnd: Boolean get() = at >= text.length

        fun fail(why: String): Nothing = throw ParseException("$why at $at")

        fun space() {
            while (at < text.length && text[at] in " \t\r\n") at++
        }

        private fun expect(word: String, value: Any?): Any? {
            if (!text.startsWith(word, at)) fail("unexpected text")
            at += word.length
            return value
        }

        fun value(depth: Int): Any? {
            if (depth > 60) fail("too deep")
            space()
            if (atEnd) fail("the text ends")
            return when (text[at]) {
                '{' -> {
                    at++
                    val map = LinkedHashMap<String, Any?>()
                    space()
                    if (peek('}')) return map
                    while (true) {
                        space()
                        if (atEnd || text[at] != '"') fail("a name was expected")
                        val key = string()
                        space()
                        if (!peek(':')) fail("a colon was expected")
                        map[key] = value(depth + 1)
                        space()
                        if (peek('}')) return map
                        if (!peek(',')) fail("a comma was expected")
                    }
                    @Suppress("UNREACHABLE_CODE")
                    map
                }
                '[' -> {
                    at++
                    val list = ArrayList<Any?>()
                    space()
                    if (peek(']')) return list
                    while (true) {
                        list += value(depth + 1)
                        space()
                        if (peek(']')) return list
                        if (!peek(',')) fail("a comma was expected")
                    }
                    @Suppress("UNREACHABLE_CODE")
                    list
                }
                '"' -> string()
                't' -> expect("true", true)
                'f' -> expect("false", false)
                'n' -> expect("null", null)
                else -> number()
            }
        }

        private fun peek(c: Char): Boolean {
            if (atEnd || text[at] != c) return false
            at++
            return true
        }

        private fun number(): Any {
            val start = at
            while (at < text.length && (text[at].isLetterOrDigit() || text[at] in "+-.")) at++
            val word = text.substring(start, at)
            return word.toLongOrNull() ?: word.toDoubleOrNull()?.takeIf { word[0] == '-' || word[0].isDigit() } ?: fail("not a value")
        }

        private fun string(): String {
            at++ // the opening quote
            val out = StringBuilder()
            while (true) {
                if (atEnd) fail("a text does not end")
                val c = text[at++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (atEnd) fail("a text does not end")
                        when (val mark = text[at++]) {
                            'n' -> out.append('\n')
                            't' -> out.append('\t')
                            'r' -> out.append('\r')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'u' -> {
                                if (at + 4 > text.length) fail("a text does not end")
                                out.append((text.substring(at, at + 4).toIntOrNull(16) ?: fail("a bad character")).toChar())
                                at += 4
                            }
                            else -> out.append(mark)
                        }
                    }
                    else -> out.append(c)
                }
            }
        }
    }
}
