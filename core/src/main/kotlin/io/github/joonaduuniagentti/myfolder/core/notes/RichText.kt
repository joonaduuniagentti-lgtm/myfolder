package io.github.joonaduuniagentti.myfolder.core.notes

/**
 * The text of a note with its formatting, as the editor holds it. Immutable.
 *
 * Bold, italic and strike-through belong to single characters. A heading belongs to a whole
 * line. Lists need nothing of their own: the bullet, the box or the number is part of the text
 * at the start of the line ("• ", "☐ ", "☑ ", "1. "), so what is on the screen is what is in
 * the text, on both devices.
 */
class RichText private constructor(
    val text: String,
    /** One set of bits per character of [text]; always 0 for a line break. */
    private val styles: ByteArray,
    /** One heading level (0, 1 or 2) per line of [text]. */
    private val headings: ByteArray,
) {
    val length: Int get() = text.length
    val lineCount: Int get() = headings.size
    val isBlank: Boolean get() = text.isBlank()

    fun styleAt(index: Int): Int = if (index in styles.indices) styles[index].toInt() else 0

    fun heading(line: Int): Int = if (line in headings.indices) headings[line].toInt() else 0

    /** The line that the position [index] (0..length) is on. */
    fun lineOf(index: Int): Int {
        var line = 0
        for (i in 0 until index.coerceIn(0, text.length)) if (text[i] == '\n') line++
        return line
    }

    fun lineStart(line: Int): Int {
        var at = 0
        repeat(line) {
            val next = text.indexOf('\n', at)
            if (next < 0) return text.length
            at = next + 1
        }
        return at
    }

    fun lineEnd(line: Int): Int = text.indexOf('\n', lineStart(line)).let { if (it < 0) text.length else it }

    fun lineText(line: Int): String = text.substring(lineStart(line), lineEnd(line))

    /** Replaces the characters from [start] to [end] with [insert], which gets the character style [style]. */
    fun replace(start: Int, end: Int, insert: String, style: Int = 0): RichText {
        require(start in 0..end && end <= text.length) { "range $start..$end of ${text.length}" }
        val clean = insert.replace("\r\n", "\n").replace('\r', '\n')
        val newText = text.substring(0, start) + clean + text.substring(end)
        val newStyles = ByteArray(newText.length)
        styles.copyInto(newStyles, 0, 0, start)
        for (i in clean.indices) newStyles[start + i] = if (clean[i] == '\n') 0 else style.toByte()
        styles.copyInto(newStyles, start + clean.length, end, styles.size)

        val first = lineOf(start)
        val last = lineOf(end)
        val added = clean.count { it == '\n' }
        val newHeadings = ByteArray(headings.size - (last - first) + added)
        headings.copyInto(newHeadings, 0, 0, first)
        // The first line keeps what it was, unless everything before the change on that line is
        // gone too and the text joined to it is a line of its own (a deleted line above a heading).
        val firstEmptied = start == lineStart(first) && added == 0 && last > first
        newHeadings[first] = if (firstEmptied) headings[last] else headings[first]
        if (added > 0) {
            // What follows the change keeps the heading only if it really is the rest of a line
            // that was split; a new empty line after a heading is ordinary text.
            val tail = if (end < lineEnd(last)) headings[last] else 0
            newHeadings[first + added] = tail
            if (start == lineStart(first) && last == first && end < lineEnd(last)) newHeadings[first] = 0
        }
        headings.copyInto(newHeadings, first + added + 1, last + 1, headings.size)
        return RichText(newText, newStyles, newHeadings)
    }

    /** Turns the bits [style] on or off for the characters from [start] to [end]. */
    fun withStyle(start: Int, end: Int, style: Int, on: Boolean): RichText {
        val changed = styles.copyOf()
        for (i in start.coerceAtLeast(0) until end.coerceAtMost(text.length)) {
            if (text[i] == '\n') continue
            val now = changed[i].toInt()
            changed[i] = (if (on) now or style else now and style.inv()).toByte()
        }
        return RichText(text, changed, headings)
    }

    /** True if every character from [start] to [end] has [style]. False for an empty range. */
    fun hasStyle(start: Int, end: Int, style: Int): Boolean {
        var any = false
        for (i in start.coerceAtLeast(0) until end.coerceAtMost(text.length)) {
            if (text[i] == '\n') continue
            if (styles[i].toInt() and style != style) return false
            any = true
        }
        return any
    }

    fun withHeading(line: Int, level: Int): RichText = withHeadings(line..line, level)

    fun withHeadings(lines: IntRange, level: Int): RichText {
        val here = lines.filter { it in headings.indices && headings[it].toInt() != level }
        if (here.isEmpty()) return this
        val changed = headings.copyOf()
        for (line in here) changed[line] = level.toByte()
        return RichText(text, styles, changed)
    }

    /** One of several changes: the characters from [start] to [end] become [insert]. */
    class Change(val start: Int, val end: Int, val insert: String)

    /** Makes many [changes] at once. They are in order, do not overlap, and none has a line break in it. */
    fun replaceWithinLines(changes: List<Change>): RichText {
        if (changes.isEmpty()) return this
        val newText = StringBuilder(text.length + changes.sumOf { it.insert.length })
        val newStyles = java.io.ByteArrayOutputStream(newText.capacity())
        var at = 0
        for (change in changes) {
            newText.append(text, at, change.start).append(change.insert)
            newStyles.write(styles, at, change.start - at)
            repeat(change.insert.length) { newStyles.write(0) }
            at = change.end
        }
        newText.append(text, at, text.length)
        newStyles.write(styles, at, styles.size - at)
        return RichText(newText.toString(), newStyles.toByteArray(), headings)
    }

    /** Calls [block] for each stretch of characters that share a style other than none. */
    inline fun forEachRun(block: (start: Int, end: Int, style: Int) -> Unit) {
        var at = 0
        while (at < length) {
            val style = styleAt(at)
            var end = at + 1
            while (end < length && styleAt(end) == style) end++
            if (style != 0) block(at, end, style)
            at = end
        }
    }

    override fun equals(other: Any?): Boolean =
        other is RichText && other.text == text && other.styles.contentEquals(styles) && other.headings.contentEquals(headings)

    override fun hashCode(): Int = text.hashCode()

    override fun toString(): String = "RichText(${Markdown.write(this)})"

    companion object {
        const val BOLD = 1
        const val ITALIC = 2
        const val STRIKE = 4

        val EMPTY = RichText("", ByteArray(0), ByteArray(1))

        fun plain(text: String): RichText = EMPTY.replace(0, 0, text)

        /** Text read from Markdown: [styles] are ranges as start, end and bits, [headings] one level per line. */
        internal fun of(text: String, styles: List<IntArray>, headings: List<Int>): RichText {
            val bits = ByteArray(text.length)
            for ((start, end, style) in styles) for (i in start until end) if (text[i] != '\n') bits[i] = style.toByte()
            return RichText(text, bits, ByteArray(headings.size) { headings[it].toByte() })
        }
    }
}

/** What stands at the start of a line of a list. */
enum class ListKind { BULLET, TODO, DONE, NUMBER }

/** The list marker at the start of a line: "  • " has an [indent] of two and a [length] of four. */
class ListMarker(val kind: ListKind, val indent: Int, val length: Int, val number: Int) {
    companion object {
        const val BULLET = '•'
        const val TODO = '☐'
        const val DONE = '☑'
        private val number = Regex("""^( *)(\d{1,4})\. """)

        fun of(line: String): ListMarker? {
            var indent = 0
            while (indent < line.length && line[indent] == ' ') indent++
            if (indent + 1 < line.length && line[indent + 1] == ' ') {
                when (line[indent]) {
                    BULLET -> return ListMarker(ListKind.BULLET, indent, indent + 2, 0)
                    TODO -> return ListMarker(ListKind.TODO, indent, indent + 2, 0)
                    DONE -> return ListMarker(ListKind.DONE, indent, indent + 2, 0)
                }
            }
            val match = number.find(line) ?: return null
            return ListMarker(ListKind.NUMBER, indent, match.value.length, match.groupValues[2].toInt())
        }

        fun text(kind: ListKind, number: Int = 1): String = when (kind) {
            ListKind.BULLET -> "$BULLET "
            ListKind.TODO -> "$TODO "
            ListKind.DONE -> "$DONE "
            ListKind.NUMBER -> "$number. "
        }
    }
}

/**
 * Notes are stored as Markdown, so that they can be read with any other program too:
 * "# " and "## " start a heading, "- " a list, "- [ ] " and "- [x] " a task, and **bold**,
 * *italic* and ~~struck~~ mark the text. A mark holds to the end of its line at most.
 * Reading what was written gives back exactly the same text and formatting.
 */
object Markdown {
    fun write(doc: RichText): String {
        val out = StringBuilder(doc.length + 16)
        var end = -1
        for (line in 0 until doc.lineCount) {
            if (line > 0) out.append('\n')
            val start = end + 1
            end = doc.text.indexOf('\n', start).let { if (it < 0) doc.length else it }
            val lineAt = out.length
            when (doc.heading(line)) {
                1 -> out.append("# ")
                2 -> out.append("## ")
            }
            var at = start
            var escapeAt = -1 // a character that would be read as the start of a heading, a list or a task
            val raw = doc.text.substring(start, end)
            val marker = ListMarker.of(raw)
            if (doc.heading(line) == 0) {
                if (marker != null && marker.kind != ListKind.NUMBER) {
                    repeat(marker.indent) { out.append(' ') }
                    out.append(
                        when (marker.kind) {
                            ListKind.TODO -> "- [ ] "
                            ListKind.DONE -> "- [x] "
                            else -> "- "
                        },
                    )
                    at = start + marker.length
                    // A plain bullet whose own text begins like a task box stays a plain bullet.
                    if (marker.kind == ListKind.BULLET && doc.text.startsWith("[", at)) escapeAt = at
                } else {
                    // Ordinary text that would be read as a heading or a list is marked as text.
                    val indent = raw.length - raw.trimStart(' ').length
                    if (raw.startsWith("# ") || raw.startsWith("## ")) escapeAt = start
                    else if (raw.startsWith("- ", indent)) escapeAt = start + indent
                }
            }
            var style = 0
            while (at < end) {
                val next = doc.styleAt(at)
                if (next != style) {
                    // "* " at the start of a line would be read as a bullet: the space is marked as text.
                    if (style xor next == RichText.ITALIC && doc.text[at] == ' ' && (lineAt until out.length).all { out[it] == ' ' }) escapeAt = at
                    marks(out, style xor next)
                    style = next
                }
                val c = doc.text[at]
                if (c == '\\' || c == '*' || c == '~' || at == escapeAt) out.append('\\')
                out.append(c)
                at++
            }
            marks(out, style)
        }
        return out.toString()
    }

    private fun marks(out: StringBuilder, changed: Int) {
        if (changed and RichText.BOLD != 0) out.append("**")
        if (changed and RichText.ITALIC != 0) out.append('*')
        if (changed and RichText.STRIKE != 0) out.append("~~")
    }

    fun read(markdown: String): RichText {
        val source = markdown.replace("\r\n", "\n").replace('\r', '\n')
        val text = StringBuilder(source.length)
        val styles = ArrayList<IntArray>() // start, end, style
        val headings = ArrayList<Int>()
        for ((number, line) in source.split('\n').withIndex()) {
            if (number > 0) text.append('\n')
            var at = 0
            var heading = 0
            var indent = 0
            while (indent < line.length && line[indent] == ' ') indent++
            if (line.startsWith("# ")) {
                heading = 1
                at = 2
            } else if (line.startsWith("## ")) {
                heading = 2
                at = 3
            } else {
                val marker = when {
                    line.startsWith("- [ ] ", indent) -> 6 to ListKind.TODO
                    line.startsWith("- [x] ", indent) || line.startsWith("- [X] ", indent) -> 6 to ListKind.DONE
                    // Other programs write "* " as well. MyFolder never does: it marks a plain star as text.
                    line.startsWith("- ", indent) || line.startsWith("* ", indent) -> 2 to ListKind.BULLET
                    else -> null
                }
                if (marker != null) {
                    repeat(indent) { text.append(' ') }
                    text.append(ListMarker.text(marker.second))
                    at = indent + marker.first
                }
            }
            headings += heading
            var style = 0
            var from = text.length
            fun flip(bit: Int) {
                if (style != 0 && text.length > from) styles += intArrayOf(from, text.length, style)
                from = text.length
                style = style xor bit
            }
            while (at < line.length) {
                val c = line[at]
                when {
                    c == '\\' && at + 1 < line.length && (line[at + 1] in ESCAPED || line[at + 1] == ' ' && at == indent + 1 && line[indent] == '*') -> {
                        text.append(line[at + 1])
                        at += 2
                    }
                    line.startsWith("**", at) -> {
                        flip(RichText.BOLD)
                        at += 2
                    }
                    c == '*' -> {
                        flip(RichText.ITALIC)
                        at++
                    }
                    line.startsWith("~~", at) -> {
                        flip(RichText.STRIKE)
                        at += 2
                    }
                    else -> {
                        text.append(c)
                        at++
                    }
                }
            }
            flip(0)
        }
        return RichText.of(text.toString(), styles, headings)
    }

    /** The same text the way MyFolder writes it. A note made with another program may be written differently. */
    fun tidy(markdown: String): String = write(read(markdown))

    private const val ESCAPED = "\\*~#-["

    /** The text alone, without marks, for lists, searching and the widget. */
    fun plain(markdown: String): String = read(markdown).text
}
