package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.test.Test
import kotlin.test.assertEquals

/** The keyboard goes on from the text it knows until the field has been drawn with the app's text. */
class FieldTextTest {
    private fun value(text: String, cursor: Int = text.length) = TextFieldValue(text, TextRange(cursor))

    /** The keyboard has written [old], and the app shows [shown] instead. */
    private fun after(old: String, shown: TextFieldValue, now: TextFieldValue): TextFieldValue {
        val field = FieldText()
        field.drawn(value("x"))
        field.changed(value(old), value("x"))
        return field.changed(now, shown)
    }

    @Test
    fun nothingIsDoneWhenTheAppKeptWhatWasWritten() {
        val field = FieldText()
        field.drawn(value(""))
        assertEquals(value("m"), field.changed(value("m"), value("")))
        assertEquals(value("ma"), field.changed(value("ma"), value("m")))
        assertEquals(value("ma", 1), field.changed(value("ma", 1), value("ma")))
    }

    @Test
    fun aFieldThatWasEmptiedStaysEmpty() {
        val empty = TextFieldValue()
        assertEquals(empty, after("maito\n", empty, value("maito\n"))) // the word is finished once more
        assertEquals(empty, after("maito\n", empty, value("maito")))
        assertEquals(empty, after("maito\n", empty, value("maitoa\n")))
        assertEquals(empty, after("maito\n", empty, value("Maito\n")))
        assertEquals(value("l"), after("maito\n", empty, value("maito\nl")))
        assertEquals(value("leipä\n"), after("maito\n", empty, value("maito\nleipä\n")))
    }

    @Test
    fun severalChangesBeforeTheFieldIsDrawn() {
        val field = FieldText()
        field.drawn(value("maito"))
        field.changed(value("maito\n"), value("maito"))
        assertEquals(value("m"), field.changed(value("maito\nm"), value("")))
        assertEquals(value("ma"), field.changed(value("maito\nma"), value("m")))
        field.drawn(value("ma"))
        assertEquals(value("mak"), field.changed(value("mak"), value("ma")))
    }

    @Test
    fun aListThatWasContinuedStaysSo() {
        val list = value("☐ maito\n☐ ")
        assertEquals(list, after("☐ maito\n", list, value("☐ maito\n")))
        assertEquals(value("☐ maito\n☐ l"), after("☐ maito\n", list, value("☐ maito\nl")))
        assertEquals(value("☐ maito\n☐ \n"), after("☐ maito\n", list, value("☐ maito\n\n")))
        assertEquals(value("☐ maitoa\n☐ "), after("☐ maito\n", list, value("☐ maitoa\n"))) // the word was corrected
        // In the middle of a text.
        assertEquals(value("☐ a\n☐ xb", 7), after("☐ a\nb", value("☐ a\n☐ b", 6), value("☐ a\nxb", 5)))
    }

    @Test
    fun whatTheOtherDeviceWroteStays() {
        assertEquals(value("eka!\ntoka\nMUU", 4), after("eka\ntoka", value("eka\ntoka\nMUU", 8), value("eka!\ntoka", 4)))
        assertEquals(value("MUU\neka!", 8), after("eka", value("MUU\neka", 7), value("eka!")))
        assertEquals(value("MUU\nek"), after("eka", value("MUU\neka"), value("ek")))
    }
}
