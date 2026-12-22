package io.github.joonaduuniagentti.myfolder.core.notes

import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Storing the notes when something goes wrong. */
class NotesSafetyTest {
    private val base: Path = Files.createTempDirectory("myfolder-notes")
    private var time = 1_797_800_000_000L
    private val day = 24L * 3600 * 1000
    private fun store(root: Path = base) = NotesStore(root, clock = { time }, iterations = 500)

    @AfterTest
    fun clean() = FileOps.deleteTree(base)

    private fun raw(store: NotesStore, id: String) = String(Files.readAllBytes(store.folder.resolve(id)))

    /** Stale cache in tidy(): a note restored by the other device is erased for good. */
    @Test
    fun aNoteRestoredElsewhereIsNotErasedByAStaleList() {
        val phone = store()
        val computer = store() // same folder, as if the sync had carried the file
        val id = phone.create("Tärkeä", "sisältö")
        phone.delete(id)
        phone.list() // the phone's list has seen it as deleted
        time += 10 * day
        computer.restore(id)
        val session = assertNotNull(computer.open(id))
        session.sync(NoteContent("Tärkeä", "sisältö ja paljon lisää"))
        time += 21 * day // the phone's list has not been opened in between
        phone.list()
        assertTrue(raw(phone, id).contains("paljon lisää"), "restored note was erased: [${raw(phone, id)}]")
    }

    /** A failed write in the middle of joining makes the next round overwrite the other device's text. */
    @Test
    fun aFailedWriteWhileJoiningDoesNotLoseTheOtherDevicesText() {
        val here = store()
        val there = store()
        val mine = here.newNote()
        mine.sync(NoteContent("", "a\nb"))
        val id = mine.id!!
        assertNotNull(there.open(id)).sync(NoteContent("", "a\nb\nTOISELTA LAITTEELTA"))
        val blocker = here.folder.resolve("$id.part")
        Files.createDirectories(blocker.resolve("x")) // the disk refuses the write once
        assertFailsWith<java.io.IOException> { mine.sync(NoteContent("", "a\nb täällä")) }
        FileOps.deleteTree(blocker)
        val shown = mine.sync(NoteContent("", "a\nb täällä"))
        assertTrue(raw(here, id).contains("TOISELTA"), "lost: [${raw(here, id)}] shown=$shown")
    }

    /** lock() and removeLock() write over what has arrived since the last round. */
    @Test
    fun removingTheLockDoesNotOverwriteWhatJustArrived() {
        val here = store()
        val there = store()
        val mine = here.newNote()
        mine.sync(NoteContent("", "a"))
        mine.lock("x")
        val other = assertNotNull(there.open(mine.id!!))
        other.unlock("x")
        other.sync(NoteContent("", "a\nTOISELTA"))
        mine.removeLock()
        assertTrue(raw(here, mine.id!!).contains("TOISELTA"), raw(here, mine.id!!))
    }

    @Test
    fun lockingDoesNotOverwriteWhatJustArrived() {
        val here = store()
        val there = store()
        val mine = here.newNote()
        mine.sync(NoteContent("", "a"))
        assertNotNull(there.open(mine.id!!)).sync(NoteContent("", "a\nTOISELTA"))
        mine.lock("x")
        val again = assertNotNull(here.open(mine.id!!))
        again.unlock("x")
        assertTrue(again.content.body.contains("TOISELTA"), again.content.body)
    }

    /** A lock that failed to be stored must not take effect later on its own. */
    @Test
    fun aFailedLockLeavesTheNoteUnlocked() {
        val here = store()
        val mine = here.newNote()
        mine.sync(NoteContent("", "a"))
        val blocker = here.folder.resolve("${mine.id}.part")
        Files.createDirectories(blocker.resolve("x"))
        assertFailsWith<java.io.IOException> { mine.lock("salasana") }
        FileOps.deleteTree(blocker)
        mine.sync(NoteContent("", "a b"))
        assertFalse(raw(here, mine.id!!).contains("salaus"), "the note got locked although the user was told it failed")
    }

    /** removeLock() that fails leaves the open note asking for its password, with the text gone from the screen. */
    @Test
    fun aFailedRemovalOfTheLockKeepsTheNoteOpen() {
        val here = store()
        val mine = here.newNote()
        mine.sync(NoteContent("", "a"))
        mine.lock("salasana")
        val blocker = here.folder.resolve("${mine.id}.part")
        Files.createDirectories(blocker.resolve("x"))
        assertFailsWith<java.io.IOException> { mine.removeLock() }
        FileOps.deleteTree(blocker)
        assertFalse(mine.needsPassword, "the session forgot its key")
    }

    /** Both devices rename the note: one title is lost without a trace. */
    @Test
    fun bothTitlesSurviveWhenBothChange() {
        val here = store()
        val there = store()
        val mine = here.newNote()
        mine.sync(NoteContent("Vanha", "a"))
        assertNotNull(there.open(mine.id!!)).sync(NoteContent("TOISEN OTSIKKO", "a"))
        val joined = mine.sync(NoteContent("OMA OTSIKKO", "a"))
        val all = raw(here, mine.id!!)
        assertTrue(all.contains("TOISEN") && all.contains("OMA"), "$all / $joined")
    }

    /** A note over the reading limit would vanish from the list, so it is refused and the user is told. */
    @Test
    fun aNoteThatIsTooLongIsRefusedAndTheStoredOneStays() {
        val here = store()
        val mine = here.newNote()
        mine.sync(NoteContent("Iso", "x".repeat(4 shl 20)))
        assertEquals(NoteException.Reason.TOO_LONG, assertFailsWith<NoteException> { mine.lock("x") }.reason) // locking makes it a third longer
        assertFalse(mine.isLocked)
        assertEquals(NoteException.Reason.TOO_LONG, assertFailsWith<NoteException> { mine.sync(NoteContent("Iso", "x".repeat((5 shl 20) + 10))) }.reason)
        assertEquals(4 shl 20, here.open(here.list().single().id)!!.content.body.length)
    }

    /** Opening a note made with another program changes the file although nothing was written. */
    @Test
    fun openingANoteFromElsewhereDoesNotChangeIt() {
        val here = store()
        Files.createDirectories(here.folder)
        for ((n, text) in listOf("* maito\n* leipä", "5 * 3 = 15", "__lihava__", "a **auki").withIndex()) {
            val id = "oma$n.md"
            Files.write(here.folder.resolve(id), text.toByteArray())
            val s = assertNotNull(here.open(id))
            // what OpenNote does on its first round, without any typing
            s.sync(NoteContent(s.content.title, Markdown.write(Markdown.read(s.content.body))))
            assertEquals(text, raw(here, id), "shown as [${Markdown.plain(text)}]")
        }
    }

    /** Locked on the other device while it is being written here: the text is kept as a note of its own, and the writer is told. */
    @Test
    fun theWriterIsToldWhenTheNoteWasLockedChangedOrErasedElsewhere() {
        val here = store()
        val there = store()
        val mine = here.newNote()
        mine.sync(NoteContent("Pankki", "tunnusluku 1234"))
        val id = mine.id!!
        assertNull(mine.event)
        assertNotNull(there.open(id)).lock("x")
        mine.sync(NoteContent("Pankki", "tunnusluku 1234 ja"))
        assertEquals(NoteEvent.LOCKED_ELSEWHERE, mine.event)
        assertNotEquals(id, mine.id)
        assertEquals(setOf(true, false), here.list().map { it.locked }.toSet())
        mine.eventSeen()
        assertNull(mine.event)

        there.erase(mine.id!!)
        mine.sync(NoteContent("Pankki", "tunnusluku 1234 ja lisää"))
        assertEquals(NoteEvent.ERASED_ELSEWHERE, mine.event)
        assertTrue(here.list().any { "lisää" in it.preview })
    }

    /** Everything removed by mistake (select all, a wrong key) and the note closed: the text is among the deleted ones. */
    @Test
    fun aNoteEmptiedByMistakeCanBeRestored() {
        val here = store()
        val id = here.create("Tärkeä", "paljon tekstiä")
        val mine = assertNotNull(here.open(id))
        mine.sync(NoteContent("", ""))
        mine.close()
        assertTrue(here.list().isEmpty())
        assertEquals("Tärkeä", here.deleted().single().title)
        here.restore(id)
        assertEquals(NoteContent("Tärkeä", "paljon tekstiä"), here.open(id)!!.content)

        // A word written and removed again is nothing to keep.
        val brief = here.newNote()
        brief.sync(NoteContent("", "hups"))
        brief.sync(NoteContent("", ""))
        brief.close()
        assertEquals(1, here.list().size)
        assertTrue(here.deleted().isEmpty())
    }

    /** What a crash in the middle of storing leaves behind is removed: it can hold text that is locked by now. */
    @Test
    fun halfWrittenFilesAreRemoved() {
        val here = store()
        here.create("a", "b")
        val left = here.folder.resolve("20261221-101010-abcd.md.part")
        val fresh = here.folder.resolve("20261221-101010-abce.md.part")
        Files.write(left, "salainen".toByteArray())
        Files.write(fresh, "kesken".toByteArray())
        Files.setLastModifiedTime(left, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 3_600_000))
        here.list()
        assertFalse(Files.exists(left))
        assertTrue(Files.exists(fresh), "this one may be in the middle of being written")
    }

    @Test
    fun erasedStubsOfConflictCopies() {
        // a stub left as a conflict copy stays hidden
        val here = store()
        val id = here.create("a", "b")
        here.erase(id)
        val copy = "x (ristiriita 2026-12-21 10.00.00 puhelin).md"
        Files.move(here.folder.resolve(id), here.folder.resolve(copy))
        assertTrue(here.list().isEmpty() && here.deleted().isEmpty())
    }
}

/** The unusual cases of the editor. */
class NoteEditorSafetyTest {
    /** Text pasted with Windows line ends. The screen asks for the lit buttons right after. */
    @Test
    fun pastedWindowsLineEndsDoNotCrash() {
        val editor = NoteEditor()
        editor.onChange("eka\r\ntoka", 9, 9)
        assertTrue(editor.selectionStart <= editor.doc.length, "cursor ${editor.selectionStart} of ${editor.doc.length}")
        assertEquals("eka\ntoka", editor.doc.text)
        editor.isStyleOn(RichText.BOLD)
        editor.listKind()
        editor.headingLevel()
    }

    /** What Gboard sends when Enter also corrects the word: one change that replaces the word and adds the line. */
    @Test
    fun enterThatAlsoCorrectsTheWordContinuesTheList() {
        val editor = NoteEditor(Markdown.read("- [ ] matio"))
        val end = editor.doc.length
        editor.onChange(editor.doc.text, end, end)
        editor.onChange("☐ maito\n", 8, 8)
        assertEquals("☐ maito\n☐ ", editor.doc.text)
    }

    @Test
    fun undoMemoryOfALongNote() {
        val line = "tämä on tavallinen rivi muistiinpanossa, noin 50 m\n"
        val editor = NoteEditor(RichText.plain("☐ x\n" + line.repeat(5000)))
        for (n in 0 until 220) {
            val t = editor.doc.text
            editor.onChange(t.substring(0, 3) + "sana " + t.substring(3), 8, 8)
        }
        // Counted in characters, because how much memory they take differs from one system to another.
        var held = 0L
        var steps = 0
        while (editor.canUndo) {
            editor.undo()
            held += editor.doc.length
            steps++
        }
        assertTrue(steps >= 10, "only $steps steps can be undone")
        assertTrue(held < 5_000_000, "$steps steps hold $held characters")
    }

    @Test
    fun listButtonOnAWholeLongNote() {
        val line = "tämä on tavallinen rivi muistiinpanossa, noin 50 m\n"
        val editor = NoteEditor(RichText.plain(line.repeat(5000)))
        editor.onChange(editor.doc.text, 0, editor.doc.length)
        val t = System.currentTimeMillis()
        editor.toggleList(ListKind.TODO)
        val ms = System.currentTimeMillis() - t
        assertTrue(ms < 1000, "took $ms ms on the screen's thread")
    }

    /** The other device adds lines above; the cursor must stay at the same text. */
    @Test
    fun theCursorStaysAtItsTextWhenLinesAreAddedAbove() {
        val editor = NoteEditor(RichText.plain("yksi\nkaksi"))
        editor.onChange(editor.doc.text, 10, 10)
        editor.reset(RichText.plain("UUSI RIVI\nyksi\nkaksi"))
        assertEquals(20, editor.selectionStart, "cursor is now inside: " + editor.doc.text.take(editor.selectionStart))
    }

    /** Many lines are changed in one go; the result is the same as line by line. */
    @Test
    fun listButtonOnMixedLines() {
        val editor = NoteEditor(Markdown.read("# Otsikko\n- a\n  - **b** c\n\n5. d"))
        val all = editor.doc.text
        editor.onChange(all, 0, all.length)
        editor.toggleList(ListKind.TODO)
        assertEquals("- [ ] Otsikko\n- [ ] a\n  - [ ] **b** c\n- [ ] \n- [ ] d", Markdown.write(editor.doc))
        assertEquals(editor.doc.length, editor.selectionEnd)
        editor.toggleList(ListKind.TODO)
        assertEquals("Otsikko\na\n  **b** c\n\nd", Markdown.write(editor.doc))
        editor.undo()
        editor.undo()
        assertEquals("# Otsikko\n- a\n  - **b** c\n\n5. d", Markdown.write(editor.doc))
    }

    /** Italic text that starts with a space at the start of a line is not a bullet. */
    @Test
    fun italicSpaceIsNotABullet() {
        for (start in 0..2) {
            val doc = RichText.plain("   vino").withStyle(start, 7, RichText.ITALIC, true)
            assertEquals(doc, Markdown.read(Markdown.write(doc)), Markdown.write(doc))
        }
        assertEquals("• maito", Markdown.read("* maito").text)
        assertEquals("C:\\ x", Markdown.read("C:\\ x").text)
    }
}
