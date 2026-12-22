package io.github.joonaduuniagentti.myfolder.core.notes

/**
 * The editing behind the note screen, the same on both devices and free of any screen code:
 * the screen hands over what the keyboard did to the text, and this keeps the formatting in
 * step, continues lists, turns "- " into a bullet, and remembers what can be undone.
 */
class NoteEditor(initial: RichText = RichText.EMPTY) {
    private class Step(val doc: RichText, val start: Int, val end: Int)

    var doc: RichText = initial
        private set
    var selectionStart = 0
        private set
    var selectionEnd = 0
        private set

    /** The style that the next typed character gets, when the user has chosen one; otherwise null. */
    private var chosenStyle: Int? = null

    private val undo = ArrayDeque<Step>()
    private val redo = ArrayDeque<Step>()
    private var lastKind = Kind.OTHER
    private var lastAt = -1

    private enum class Kind { TYPING, DELETING, OTHER }

    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()

    /** Replaces everything, for example when the other device changed the note. Nothing before it can be undone. */
    fun reset(next: RichText) {
        val start = moved(selectionStart, next.text)
        val end = maxOf(start, moved(selectionEnd, next.text))
        doc = next
        selectionStart = start
        selectionEnd = end
        chosenStyle = null
        undo.clear()
        redo.clear()
        lastKind = Kind.OTHER
    }

    /** Where the cursor at [at] belongs in [next]: at the same text, also when lines have come above it. */
    private fun moved(at: Int, next: String): Int {
        val old = doc.text
        val shorter = minOf(old.length, next.length)
        var head = 0
        while (head < shorter && old[head] == next[head]) head++
        if (at <= head) return at
        var tail = 0
        while (tail < shorter - head && old[old.length - 1 - tail] == next[next.length - 1 - tail]) tail++
        return if (old.length - at <= tail) next.length - (old.length - at) else at.coerceAtMost(next.length)
    }

    /**
     * The keyboard or the mouse left the text as [newText] with the selection [start]..[end].
     * Afterwards [doc] and the selection say what the screen should show; the text can differ
     * from [newText], for example when a list was continued on a new line.
     */
    fun onChange(newText: String, start: Int, end: Int) {
        if ("\r\n" in newText) {
            // Pasted from Windows. The text gets shorter, so the cursor moves too.
            fun at(index: Int) = newText.substring(0, index.coerceIn(0, newText.length)).replace("\r\n", "\n").length
            return onChange(newText.replace("\r\n", "\n"), at(start), at(end))
        }
        val old = doc.text
        val from = minOf(start, end).coerceIn(0, newText.length)
        val to = maxOf(start, end).coerceIn(0, newText.length)
        if (newText == old) {
            if (from != selectionStart || to != selectionEnd) {
                chosenStyle = null
                lastKind = Kind.OTHER // moving the cursor ends a stretch of typing
            }
            selectionStart = from
            selectionEnd = to
            return
        }
        // What was replaced: the longest common end first, but not past the cursor, so that a
        // letter typed in the middle of equal letters is found where it was really typed.
        var tail = 0
        val maxTail = minOf(old.length, newText.length - (if (from == to) to else 0)).coerceAtLeast(0)
        while (tail < maxTail && old[old.length - 1 - tail] == newText[newText.length - 1 - tail]) tail++
        var head = 0
        val maxHead = minOf(old.length, newText.length) - tail
        while (head < maxHead && old[head] == newText[head]) head++
        val removedTo = old.length - tail
        val inserted = newText.substring(head, newText.length - tail)
        val removed = removedTo - head

        val kind = when {
            inserted.length == 1 && removed == 0 && inserted != "\n" -> Kind.TYPING
            inserted.isEmpty() && removed == 1 -> Kind.DELETING
            else -> Kind.OTHER
        }
        // Letters typed one after another are undone as one step, up to the next space.
        val continues = kind != Kind.OTHER && kind == lastKind &&
            (if (kind == Kind.TYPING) head == lastAt && inserted != " " else removedTo == lastAt)
        if (!continues) remember()
        redo.clear()

        val style = chosenStyle ?: inheritedStyle(head, removedTo)
        doc = doc.replace(head, removedTo, inserted, style)
        selectionStart = from
        selectionEnd = to
        lastKind = kind
        lastAt = if (kind == Kind.TYPING) head + 1 else head
        if (inserted.isNotEmpty()) chosenStyle = null

        if (from == to) {
            // The keyboard may correct the last word in the same step as it starts the new line.
            val newLine = inserted.endsWith("\n") && inserted.indexOf('\n') == inserted.length - 1 &&
                from == head + inserted.length && '\n' !in old.substring(head, removedTo)
            if (newLine) continueList(from - 1)
            else if (inserted == " " && removed == 0) shorthand(head)
            else if (inserted.isEmpty() && removed == 1) dropBrokenMarker(head)
        }
    }

    /** Typed text looks like the text before it, or like the text it replaces. */
    private fun inheritedStyle(start: Int, end: Int): Int = when {
        end > start -> doc.styleAt(start)
        start > 0 && doc.text[start - 1] != '\n' && !inMarker(start) -> doc.styleAt(start - 1)
        else -> 0
    }

    private fun inMarker(index: Int): Boolean {
        val line = doc.lineOf(index)
        val marker = ListMarker.of(doc.lineText(line)) ?: return false
        return index <= doc.lineStart(line) + marker.length
    }

    /** Enter at the end of a list line starts the next one; on an empty list line it ends the list. */
    private fun continueList(at: Int) {
        val line = doc.lineOf(at)
        val before = doc.lineText(line)
        val marker = ListMarker.of(before) ?: return
        val pushedDown = doc.lineEnd(line + 1) > doc.lineStart(line + 1) // Enter was pressed in front of some text
        if (before.length == marker.length && !pushedDown) {
            val start = doc.lineStart(line)
            doc = doc.replace(start, start + marker.length + 1, "")
            moveTo(start)
            return
        }
        val kind = if (marker.kind == ListKind.DONE) ListKind.TODO else marker.kind
        val next = " ".repeat(marker.indent) + ListMarker.text(kind, marker.number + 1)
        doc = doc.replace(at + 1, at + 1, next)
        moveTo(at + 1 + next.length)
    }

    /** "- " at the start of a line becomes a bullet, "[] " a task, and "# " a heading. */
    private fun shorthand(at: Int) {
        val line = doc.lineOf(at)
        val start = doc.lineStart(line)
        val typed = doc.text.substring(start, at + 1)
        val indent = typed.length - typed.trimStart(' ').length
        val mark = typed.substring(indent)
        val list = when (mark) {
            "- ", "* " -> ListKind.BULLET
            "[] ", "[ ] " -> ListKind.TODO
            else -> null
        }
        if (list != null) {
            remember() // undoing gives back what was typed
            val marker = ListMarker.text(list)
            doc = doc.withHeading(line, 0).replace(start + indent, at + 1, marker)
            moveTo(start + indent + marker.length)
            lastKind = Kind.OTHER
        } else if (typed == "# " || typed == "## ") {
            remember()
            doc = doc.replace(start, at + 1, "").withHeading(line, typed.length - 1)
            moveTo(start)
            lastKind = Kind.OTHER
        }
    }

    /** Backspace right after a bullet removes the whole marker, not only the space after it. */
    private fun dropBrokenMarker(at: Int) {
        val line = doc.lineOf(at)
        val start = doc.lineStart(line)
        val before = doc.text.substring(start, at)
        val sign = before.trimStart(' ')
        if (sign.length == 1 && sign[0] in "${ListMarker.BULLET}${ListMarker.TODO}${ListMarker.DONE}") {
            doc = doc.replace(start, at, "")
            moveTo(start)
            lastKind = Kind.OTHER
        }
    }

    private fun moveTo(index: Int) {
        selectionStart = index
        selectionEnd = index
    }

    private fun remember() {
        undo.addLast(Step(doc, selectionStart, selectionEnd))
        // Each step holds the whole text, so for a very long note there is room for fewer of them.
        var held = 0L
        for (step in undo) held += step.doc.length
        while (undo.size > 1 && (undo.size > MAX_UNDO || held > MAX_UNDO_CHARS)) held -= undo.removeFirst().doc.length
    }

    private fun change(next: RichText) {
        if (next == doc) return
        remember()
        redo.clear()
        doc = next
        lastKind = Kind.OTHER
        selectionStart = selectionStart.coerceAtMost(doc.length)
        selectionEnd = selectionEnd.coerceAtMost(doc.length)
    }

    fun undo() {
        val step = undo.removeLastOrNull() ?: return
        redo.addLast(Step(doc, selectionStart, selectionEnd))
        restore(step)
    }

    fun redo() {
        val step = redo.removeLastOrNull() ?: return
        undo.addLast(Step(doc, selectionStart, selectionEnd))
        restore(step)
    }

    private fun restore(step: Step) {
        doc = step.doc
        selectionStart = step.start.coerceAtMost(doc.length)
        selectionEnd = step.end.coerceAtMost(doc.length)
        chosenStyle = null
        lastKind = Kind.OTHER
    }

    // ---- the buttons above the keyboard ----

    /** Whether the button for [style] is lit: the selection has it, or the next letter gets it. */
    fun isStyleOn(style: Int): Boolean =
        if (selectionStart == selectionEnd) (chosenStyle ?: inheritedStyle(selectionStart, selectionStart)) and style != 0
        else doc.hasStyle(selectionStart, selectionEnd, style)

    fun toggleStyle(style: Int) {
        if (selectionStart == selectionEnd) {
            chosenStyle = (chosenStyle ?: inheritedStyle(selectionStart, selectionStart)) xor style
        } else {
            change(doc.withStyle(selectionStart, selectionEnd, style, !doc.hasStyle(selectionStart, selectionEnd, style)))
        }
    }

    private fun selectedLines(): IntRange = doc.lineOf(selectionStart)..doc.lineOf(selectionEnd)

    fun headingLevel(): Int = doc.heading(doc.lineOf(selectionStart))

    /** Text, large heading, small heading, and back to text. */
    fun cycleHeading() {
        change(doc.withHeadings(selectedLines(), (headingLevel() + 1) % 3))
    }

    fun listKind(): ListKind? = ListMarker.of(doc.lineText(doc.lineOf(selectionStart)))?.kind

    /** Makes the selected lines a list of this [kind], or ordinary text again if they already are one. */
    fun toggleList(kind: ListKind) {
        val lines = selectedLines()
        val markers = ArrayList<ListMarker?>()
        val starts = ArrayList<Int>()
        var at = doc.lineStart(lines.first)
        for (line in lines) {
            val lineEnd = doc.text.indexOf('\n', at).let { if (it < 0) doc.length else it }
            starts += at
            markers += ListMarker.of(doc.text.substring(at, lineEnd))
            at = lineEnd + 1
        }
        val same = markers.all { it != null && (it.kind == kind || kind == ListKind.TODO && it.kind == ListKind.DONE) }
        // All the changes are made in one go: one by one, a long note would be copied once for each line.
        val changes = ArrayList<RichText.Change>()
        var start = selectionStart
        var end = selectionEnd
        var moved = 0
        for ((index, old) in markers.withIndex()) {
            val indent = old?.indent ?: 0
            val oldLength = if (old == null) 0 else old.length - indent
            val marker = if (same) "" else ListMarker.text(kind, index + 1)
            val from = starts[index] + indent
            changes += RichText.Change(from, from + oldLength, marker)
            val shift = marker.length - oldLength
            val edge = from + moved
            if (start >= edge) start = maxOf(edge + marker.length, start + shift)
            if (end >= edge) end = maxOf(edge + marker.length, end + shift)
            moved += shift
        }
        change(doc.withHeadings(lines, 0).replaceWithinLines(changes))
        selectionStart = start.coerceIn(0, doc.length)
        selectionEnd = end.coerceIn(selectionStart, doc.length)
    }

    /** Ticks or unticks the task on the line where [index] is. Returns false if there is no task. */
    fun toggleTask(index: Int): Boolean {
        val line = doc.lineOf(index)
        val marker = ListMarker.of(doc.lineText(line)) ?: return false
        val next = when (marker.kind) {
            ListKind.TODO -> ListMarker.DONE
            ListKind.DONE -> ListMarker.TODO
            else -> return false
        }
        val at = doc.lineStart(line) + marker.indent
        change(doc.replace(at, at + 1, next.toString()))
        return true
    }

    companion object {
        private const val MAX_UNDO = 200
        private const val MAX_UNDO_CHARS = 4_000_000L
    }
}
