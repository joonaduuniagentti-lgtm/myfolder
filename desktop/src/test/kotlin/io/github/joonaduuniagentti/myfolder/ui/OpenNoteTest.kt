package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.joonaduuniagentti.myfolder.core.notes.NoteContent
import io.github.joonaduuniagentti.myfolder.core.notes.NoteEvent
import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.notes.RichText
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The note in the editor, without a window: storing, leaving, and what the other device brings. */
class OpenNoteTest {
    private val base: Path = Files.createTempDirectory("myfolder-open")
    private val store = NotesStore(base, iterations = 500)

    @AfterTest
    fun clean() { base.toFile().deleteRecursively() }

    private fun suspended(block: suspend () -> Unit) {
        var failure: Throwable? = null
        var done = false
        block.startCoroutine(object : Continuation<Unit> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<Unit>) { failure = result.exceptionOrNull(); done = true }
        })
        failure?.let { throw it }
        check(done)
    }

    private fun OpenNote.round() = suspended { round { work -> work() } }
    private fun OpenNote.type(text: String) = onBody(TextFieldValue(body.text + text, TextRange(body.text.length + text.length)))
    private fun files() = if (Files.isDirectory(store.folder)) Files.newDirectoryStream(store.folder).use { d -> d.filter { Files.isRegularFile(it) }.map { String(Files.readAllBytes(it)) } } else emptyList()

    /** Type, press Home at once, come back: the header must not say "Tallennetaan…" for good. */
    @Test
    fun afterComingBackTheHeaderSaysThatTheTextIsStored() {
        val nav = Navigator(Tab.NOTES)
        nav.opened(OpenNote(store.newNote()))
        val note = nav.note!!
        note.type("maito")
        nav.leave() // onStop
        Thread.sleep(300)
        assertTrue(files().single().endsWith("maito"))
        repeat(20) { note.round(); Thread.sleep(200) } // back on the screen for four seconds
        assertEquals(OpenNote.Saved.STORED, note.savedState)
    }

    /** The folder is away for a while. Leaving the note must not lose its text, and it is stored once the folder is back. */
    @Test
    fun aNoteThatCouldNotBeStoredIsKeptAndStoredLater() {
        val nav = Navigator(Tab.NOTES)
        nav.opened(OpenNote(store.newNote()))
        val note = nav.note!!
        val away = base.resolveSibling(base.fileName.toString() + "-poissa")
        Files.move(base, away)
        note.type("tärkeä pitkä teksti")
        Thread.sleep(800)
        note.round()
        assertEquals(OpenNote.Saved.FAILED, note.savedState)
        assertTrue("Jakokansiota ei löydy" in note.problem, note.problem)
        nav.show(Tab.HOME)
        waitUntil { nav.unstored.isNotEmpty() }
        assertEquals("tärkeä pitkä teksti", nav.unstored.single().name)

        // It can be opened again meanwhile, and left again.
        nav.openUnstored(nav.unstored.single())
        assertTrue(nav.unstored.isEmpty())
        note.type(" jatkuu")
        nav.show(Tab.HOME)
        waitUntil { nav.unstored.isNotEmpty() }

        Files.move(away, base)
        waitUntil { nav.unstored.isEmpty() }
        assertTrue(files().single().endsWith("tärkeä pitkä teksti jatkuu"))
    }

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(50)
        }
    }

    /** Locking takes a moment. What the other device writes meanwhile is in the locked note and on the screen. */
    @Test
    fun lockingKeepsWhatTheOtherDeviceWroteMeanwhile() {
        val id = store.create("", "a\nx\nb")
        val note = OpenNote(store.open(id)!!)
        NotesStore(base, iterations = 500).open(id)!!.sync(NoteContent("", "MUU a\nx\nb"))
        note.type("!")
        note.lock("x", note.contentNow())
        note.refresh()
        assertTrue(note.isLocked && !note.needsPassword)
        assertEquals("MUU a\nx\nb!", note.body.text)
        val again = store.open(id)!!
        assertTrue(again.unlock("x"))
        assertEquals("MUU a\nx\nb!", again.content.body)
        note.removeLock(note.contentNow())
        note.refresh()
        assertFalse(note.isLocked)
        assertTrue(files().single().endsWith("MUU a\nx\nb!"))
    }

    /** An old search would hide the new note from the list. */
    @Test
    fun aNewNoteClearsTheSearch() {
        val nav = Navigator(Tab.NOTES)
        nav.search = "vanha haku"
        nav.newNote()
        assertEquals("", nav.search)
    }

    /** Pasting text with Windows line ends at the end of a note. */
    @Test
    fun pastingWindowsLineEnds() {
        val nav = Navigator(Tab.NOTES)
        nav.opened(OpenNote(store.newNote()))
        val note = nav.note!!
        note.onBody(TextFieldValue("eka\r\ntoka", TextRange(9)))
        note.editor.isStyleOn(RichText.BOLD) // the toolbar asks this on the next frame
    }

    /** Opening an existing note and doing nothing does not write it. */
    @Test
    fun openingDoesNotWrite() {
        val id = store.create("Otsikko", "a\n- b\n**c")
        val before = files()
        val nav = Navigator(Tab.NOTES)
        nav.opened(OpenNote(store.open(id)!!))
        Thread.sleep(1300)
        nav.note!!.round()
        nav.closeNote()!!.join()
        assertEquals(before, files())
    }

    /** Two versions made without a connection: when what is on the screen changes, the writer is told where the own version is. */
    @Test
    fun theWriterIsToldWhenTheOtherVersionTakesTheScreen() {
        val id = store.create("Lista", "a\nb")
        val nav = Navigator(Tab.NOTES)
        nav.opened(OpenNote(store.open(id)!!))
        val note = nav.note!!
        note.type("\nOMA RIVI")
        note.finish(false).join() // stored here
        // What the engine does on the side whose version is older: ours becomes a copy, theirs takes the name.
        Files.move(store.folder.resolve(id), store.folder.resolve(id.replace(".md", " (ristiriita 2026-12-21 10.00.00 puhelin).md")))
        Files.write(store.folder.resolve(id), "---\notsikko: Lista\n---\na\nb\nTOISEN RIVI".toByteArray())
        Thread.sleep(1300)
        note.round()
        assertEquals("a\nb\nTOISEN RIVI", note.body.text)
        assertEquals(NoteEvent.OTHER_VERSION, note.event)
        note.eventSeen()
        Thread.sleep(1300)
        note.round()
        assertNull(note.event)
    }

    /** The user types while the other device's change is being joined. */
    @Test
    fun typingWhileNewsArrive() {
        val id = store.create("", "a\nb")
        val other = NotesStore(base, iterations = 500)
        val nav = Navigator(Tab.NOTES)
        nav.opened(OpenNote(store.open(id)!!))
        val note = nav.note!!
        other.open(id)!!.sync(NoteContent("", "a\nb\nMUU"))
        Thread.sleep(1300)
        suspended { note.round { work -> work(); note.onBody(TextFieldValue("a!\nb", TextRange(2))) } }
        assertEquals("a!\nb\nMUU", note.body.text)
        Thread.sleep(1300)
        note.round()
        assertTrue(files().single().endsWith("a!\nb\nMUU"), files().single())
    }

    /** Random edits on two open notes over the same file: in the end both show the same, and nothing typed is lost. */
    @Test
    fun twoOpenNotesConverge() {
        val random = kotlin.random.Random(5)
        repeat(15) { turn ->
            val a = NotesStore(base, iterations = 500)
            val b = NotesStore(base, iterations = 500)
            val id = a.create("", "alku")
            val na = Navigator(Tab.NOTES).also { it.opened(OpenNote(a.open(id)!!)) }.note!!
            val nb = Navigator(Tab.NOTES).also { it.opened(OpenNote(b.open(id)!!)) }.note!!
            val words = ArrayList<String>()
            repeat(25) { n ->
                val note = if (random.nextBoolean()) na else nb
                val word = "w$turn-$n;"
                words += word
                val t = note.body.text
                val at = if (random.nextBoolean()) t.length else 0
                val insert = if (random.nextInt(3) == 0) "\n$word" else word
                note.onBody(TextFieldValue(t.substring(0, at) + insert + t.substring(at), TextRange(at + insert.length)))
                if (random.nextInt(2) == 0) { na.finish(false).join(); na.refresh() }
                if (random.nextInt(2) == 0) { nb.finish(false).join(); nb.refresh() }
            }
            repeat(4) { na.finish(false).join(); na.refresh(); nb.finish(false).join(); nb.refresh() }
            assertEquals(na.body.text, nb.body.text)
            for (w in words) assertTrue(w in na.body.text, "$w lost in\n${na.body.text}")
        }
    }
}
