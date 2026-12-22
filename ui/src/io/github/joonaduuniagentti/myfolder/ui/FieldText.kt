package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * Keeps the keyboard and the app in step in a field whose text the app changes by itself: it
 * empties the field when a task is added, continues a list on a new line, and shows what the other
 * device wrote. The keyboard learns of that only when the field is drawn the next time, and until
 * then it goes on from the old text. Many keyboards touch the last word once more right after
 * Enter. Taken as such, that would undo what the app did, or add the same task again.
 */
internal class FieldText {
    /** Grows with every change, so that the field's text is looked at again also when the app kept its own. */
    private var changes by mutableIntStateOf(0)

    /** The text as the keyboard sees it. */
    private var held = ""

    /** Belongs beside the field, with the [value] the field is given. */
    @Composable
    fun Drawn(value: TextFieldValue) {
        val seen = changes
        SideEffect { if (seen == changes) drawn(value) }
    }

    fun drawn(value: TextFieldValue) {
        held = value.text
    }

    /** The keyboard left the text as [now]. Returns the same change made to [shown], which is the app's text at the moment. */
    fun changed(now: TextFieldValue, shown: TextFieldValue): TextFieldValue {
        val old = held
        held = now.text
        changes++
        if (old == shown.text) return now
        if (old == now.text) return shown
        // What each of them changed in the old text: the app from..to, and the keyboard start..end.
        val from = sameStart(old, shown.text)
        val to = old.length - sameEnd(old, shown.text, from)
        val start = sameStart(old, now.text)
        val end = old.length - sameEnd(old, now.text, start)
        val shift = shown.text.length - old.length
        val move = when {
            start >= to -> shift
            end < from || start == end && end == from -> 0
            else -> return shown // the same place: the app has already dealt with it
        }
        val written = now.text.substring(start, now.text.length - (old.length - end))
        val text = shown.text.replaceRange(start + move, end + move, written)
        fun at(place: Int): Int {
            if (place in start..start + written.length) return place + move
            val growth = if (place < start) 0 else written.length - (end - start)
            val before = place - growth
            return ((if (before >= to) before + shift else minOf(before, from)) + growth).coerceIn(0, text.length)
        }
        return TextFieldValue(text, TextRange(at(now.selection.start), at(now.selection.end)))
    }

    private fun sameStart(a: String, b: String): Int {
        val most = minOf(a.length, b.length)
        var same = 0
        while (same < most && a[same] == b[same]) same++
        return same
    }

    /** How many of the last letters are the same, not counting the first [start] ones. */
    private fun sameEnd(a: String, b: String, start: Int): Int {
        val most = minOf(a.length, b.length) - start
        var same = 0
        while (same < most && a[a.length - 1 - same] == b[b.length - 1 - same]) same++
        return same
    }
}
