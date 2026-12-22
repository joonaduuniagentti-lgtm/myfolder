package io.github.joonaduuniagentti.myfolder.core.notes

import io.github.joonaduuniagentti.myfolder.core.TestEnv
import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.Rig
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A locked note made with another program (Python), as the file has it. The password is "Äiti ja 1234 €". */
internal const val LOCKED_ELSEWHERE_HEADER = "pbkdf2-sha256-aes256gcm 1000 AAECAwQFBgcICQoLDA0ODw=="
internal const val LOCKED_ELSEWHERE_BODY = "ZGVmZ2hpamtsbW5v9b8I5TBD8U1DtB7oCNtZjMRfoElFsC6ScZHlRr+OjjbQ6FcfODWY0RPMvqA/c4BPlJNukQ=="

class RichTextTest {
    private fun NoteEditor.type(text: String) {
        for (c in text) {
            val at = selectionStart
            onChange(doc.text.substring(0, at) + c + doc.text.substring(selectionEnd), at + 1, at + 1)
        }
    }

    private fun NoteEditor.backspace() {
        val at = selectionStart
        onChange(doc.text.removeRange(at - 1, at), at - 1, at - 1)
    }

    private fun NoteEditor.select(start: Int, end: Int) = onChange(doc.text, start, end)

    @Test
    fun formattingSurvivesStoringAndReading() {
        val markdown = "# Otsikko\n\nTavallista ja **lihavaa** ja *vinoa*, ***molempia*** ja ~~yli~~\n- kohta\n  - alakohta\n- [ ] tekemättä\n- [x] tehty\n1. eka\n## Pieni otsikko"
        val doc = Markdown.read(markdown)
        assertEquals(
            "Otsikko\n\nTavallista ja lihavaa ja vinoa, molempia ja yli\n• kohta\n  • alakohta\n☐ tekemättä\n☑ tehty\n1. eka\nPieni otsikko",
            doc.text,
        )
        assertEquals(1, doc.heading(0))
        assertEquals(2, doc.heading(8))
        assertTrue(doc.hasStyle(doc.text.indexOf("lihavaa"), doc.text.indexOf("lihavaa") + 7, RichText.BOLD))
        assertTrue(doc.hasStyle(doc.text.indexOf("molempia"), doc.text.indexOf("molempia") + 8, RichText.BOLD or RichText.ITALIC))
        assertEquals(markdown, Markdown.write(doc))
    }

    @Test
    fun textThatLooksLikeMarkdownStaysAsItWasTyped() {
        for (text in listOf(
            "- ei luettelo", "  - ei tämäkään", "# ei otsikko", "2 * 3 * 4 = 24", "~~ei yli~~", "\\ kenoviiva \\* tähti", "• [ ] hakasulut",
            "- [ ] ei tehtävä", "•", "☐", "1.", "**", "a\\", "\\", "### kolme", "", "\n\n", " ", "- ", "# ",
        )) {
            assertEquals(text, Markdown.read(Markdown.write(RichText.plain(text))).text, "[$text] -> [${Markdown.write(RichText.plain(text))}]")
        }
    }

    @Test
    fun anyTextAndFormattingSurvives() {
        val random = kotlin.random.Random(20261221)
        val pieces = listOf("a", "ä", " ", "  ", "\n", "*", "**", "~", "~~", "\\", "#", "# ", "## ", "- ", "[ ] ", "[x] ", "• ", "☐ ", "☑ ", "1. ", "sana", "_", "[", "😀")
        repeat(3000) {
            var doc = RichText.plain((0 until random.nextInt(14)).joinToString("") { pieces.random(random) })
            repeat(random.nextInt(4)) {
                val start = random.nextInt(doc.length + 1)
                doc = doc.withStyle(start, random.nextInt(start, doc.length + 1), listOf(1, 2, 4).random(random), true)
            }
            if (random.nextInt(3) == 0) doc = doc.withHeading(random.nextInt(doc.lineCount), 1 + random.nextInt(2))
            val written = Markdown.write(doc)
            val back = Markdown.read(written)
            assertEquals(doc.text, back.text, written)
            assertEquals(written, Markdown.write(back))
            for (line in 0 until doc.lineCount) {
                assertEquals(doc.heading(line), back.heading(line))
                // List markers and leading spaces carry no style of their own; everything else keeps it.
                val raw = doc.lineText(line)
                val skip = maxOf(ListMarker.of(raw)?.length ?: 0, raw.length - raw.trimStart(' ').length)
                for (i in doc.lineStart(line) + skip until doc.lineEnd(line)) assertEquals(doc.styleAt(i), back.styleAt(i), "$written at $i")
            }
        }
    }

    @Test
    fun editingKeepsTheFormattingInStep() {
        val random = kotlin.random.Random(7)
        repeat(400) {
            val editor = NoteEditor(Markdown.read("# Yksi **kaksi**\n- kolme *neljä*\n- [ ] viisi\nkuusi"))
            repeat(40) {
                val text = editor.doc.text
                val start = random.nextInt(text.length + 1)
                val end = if (random.nextInt(3) == 0) random.nextInt(start, text.length + 1) else start
                when (random.nextInt(9)) {
                    0 -> editor.select(start, end)
                    1 -> editor.toggleStyle(listOf(1, 2, 4).random(random))
                    2 -> editor.toggleList(ListKind.entries.random(random))
                    3 -> editor.cycleHeading()
                    4 -> editor.undo()
                    5 -> editor.redo()
                    6 -> if (editor.selectionStart > 0 && editor.selectionStart == editor.selectionEnd) editor.backspace()
                    else -> {
                        val insert = listOf("x", " ", "\n", "- ", "monta\nriviä", "").random(random)
                        editor.onChange(text.replaceRange(start, end, insert), start + insert.length, start + insert.length)
                    }
                }
                val doc = editor.doc
                assertEquals(doc.text.count { c -> c == '\n' } + 1, doc.lineCount)
                assertTrue(editor.selectionStart in 0..doc.length && editor.selectionEnd in editor.selectionStart..doc.length)
                assertEquals(doc.text, Markdown.read(Markdown.write(doc)).text)
            }
            while (editor.canUndo) editor.undo()
            assertEquals("# Yksi **kaksi**\n- kolme *neljä*\n- [ ] viisi\nkuusi", Markdown.write(editor.doc), "everything can be undone")
        }
    }

    @Test
    fun listsContinueAndEndWithEnter() {
        val editor = NoteEditor()
        editor.type("- maito\nleipä\n\nvalmis")
        assertEquals("• maito\n• leipä\nvalmis", editor.doc.text)

        val tasks = NoteEditor()
        tasks.type("[] eka")
        assertTrue(tasks.toggleTask(3))
        assertEquals("☑ eka", tasks.doc.text)
        tasks.select(tasks.doc.length, tasks.doc.length)
        tasks.type("\ntoka")
        assertEquals("☑ eka\n☐ toka", tasks.doc.text, "a new task is not done")

        val numbers = NoteEditor()
        numbers.toggleList(ListKind.NUMBER)
        numbers.type("yksi\nkaksi")
        assertEquals("1. yksi\n2. kaksi", numbers.doc.text)
        // Enter in front of the text of an item makes a new item above it.
        numbers.select(3, 3)
        numbers.type("\n")
        assertEquals("1. \n2. yksi\n2. kaksi", numbers.doc.text)
    }

    @Test
    fun aBulletIsRemovedWithOneBackspaceAndTypingItCanBeUndone() {
        val editor = NoteEditor()
        editor.type("- ")
        assertEquals("• ", editor.doc.text)
        editor.backspace()
        assertEquals("", editor.doc.text)
        editor.type("- ")
        editor.undo()
        assertEquals("- ", editor.doc.text, "the user really wanted a hyphen")
        editor.type("viiva")
        assertEquals("- viiva", Markdown.read(Markdown.write(editor.doc)).text)
    }

    @Test
    fun theHeadingBelongsToItsLine() {
        val editor = NoteEditor()
        editor.type("# Lista\nteksti")
        assertEquals("Lista\nteksti", editor.doc.text)
        assertEquals(listOf(1, 0), listOf(editor.doc.heading(0), editor.doc.heading(1)), "the line after a heading is ordinary text")
        editor.select(0, 0)
        editor.type("\n")
        assertEquals(listOf(0, 1, 0), (0..2).map { editor.doc.heading(it) }, "the heading moves down with its text")
        editor.backspace()
        assertEquals(listOf(1, 0), (0..1).map { editor.doc.heading(it) })
        editor.cycleHeading()
        assertEquals(2, editor.headingLevel())
        editor.cycleHeading()
        assertEquals(0, editor.headingLevel())
    }

    @Test
    fun boldIsTypedAfterPressingTheButtonAndOnSelectedText() {
        val editor = NoteEditor()
        editor.type("aa ")
        editor.toggleStyle(RichText.BOLD)
        assertTrue(editor.isStyleOn(RichText.BOLD))
        editor.type("bb")
        editor.toggleStyle(RichText.BOLD)
        editor.type(" cc")
        assertEquals("aa **bb** cc", Markdown.write(editor.doc))
        editor.select(0, 2)
        editor.toggleStyle(RichText.ITALIC)
        assertEquals("*aa* **bb** cc", Markdown.write(editor.doc))
        editor.toggleStyle(RichText.ITALIC)
        assertEquals("aa **bb** cc", Markdown.write(editor.doc))
        // A word replaced by the keyboard's suggestion keeps the look of the word it replaced.
        editor.onChange("aa bbbb cc", 7, 7)
        assertEquals("aa **bbbb** cc", Markdown.write(editor.doc))
    }

    @Test
    fun typingIsUndoneAWordAtATime() {
        val editor = NoteEditor()
        editor.type("yksi kaksi")
        editor.undo()
        assertEquals("yksi", editor.doc.text)
        editor.undo()
        assertEquals("", editor.doc.text)
        editor.redo()
        editor.redo()
        assertEquals("yksi kaksi", editor.doc.text)
        assertFalse(editor.canRedo)
    }

    @Test
    fun changesToDifferentLinesAreJoinedAndNothingWrittenIsLost() {
        val base = "a\nb\nc\nd"
        assertEquals("A\nb\nc\nD", NoteMerge.merge(base, "A\nb\nc\nd", "a\nb\nc\nD"))
        assertEquals("a\nb\nx\nc\nd\ny", NoteMerge.merge(base, "a\nb\nx\nc\nd", "a\nb\nc\nd\ny"))
        assertEquals("a\nc\nD", NoteMerge.merge(base, "a\nc\nd", "a\nb\nc\nD"))
        assertEquals("a\nT\nM\nc\nd", NoteMerge.merge(base, "a\nM\nc\nd", "a\nT\nc\nd"), "both versions of the same line are kept")
        assertEquals("sama", NoteMerge.merge(base, "sama", "sama"))
        val random = kotlin.random.Random(3)
        repeat(2000) {
            val lines = (0 until random.nextInt(1, 8)).map { "r$it" }
            fun change(who: String): String {
                val copy = lines.toMutableList()
                repeat(random.nextInt(4)) { n ->
                    when (random.nextInt(3)) {
                        0 -> copy.add(random.nextInt(copy.size + 1), "$who-uusi$n")
                        1 -> if (copy.isNotEmpty()) copy.removeAt(random.nextInt(copy.size))
                        else -> if (copy.isNotEmpty()) copy[random.nextInt(copy.size)] = "$who-muutos$n"
                    }
                }
                return copy.joinToString("\n")
            }
            val mine = change("m")
            val theirs = change("t")
            val merged = NoteMerge.merge(lines.joinToString("\n"), mine, theirs).split('\n')
            for (line in mine.split('\n') + theirs.split('\n')) if ('-' in line) assertTrue(line in merged, "$line lost: $merged")
        }
    }
}

class NotesStoreTest {
    private val base: Path = Files.createTempDirectory(TestEnv.sharedStorage ?: Files.createTempDirectory("notes"), "notes")
    private var time = 1_797_800_000_000L
    private var changes = 0

    private fun store(root: Path = base) = NotesStore(root, changed = { changes++ }, clock = { time }, iterations = 500)

    @AfterTest
    fun clean() {
        FileOps.deleteTree(base)
    }

    private fun files(): List<String> = store().folder.let { dir ->
        if (!Files.isDirectory(dir)) emptyList() else Files.newDirectoryStream(dir).use { found -> found.map { it.fileName.toString() }.sorted() }
    }

    @Test
    fun aNewNoteIsStoredOnlyOnceSomethingIsWritten() {
        val store = store()
        val session = store.newNote()
        assertNull(session.sync(NoteContent("", "")))
        val empty = store.newNote()
        assertNull(empty.sync(NoteContent("", "  \n ")))
        empty.close()
        assertNull(empty.id)

        val note = store.newNote()
        note.sync(NoteContent("", "M"))
        val id = assertNotNull(note.id)
        note.sync(NoteContent("", "Maito\nja leipä"))
        assertEquals(id, note.id, "the same note, not a new one for every letter")
        val listed = store.list().first { it.id == id }
        assertEquals("Maito", listed.title)
        assertEquals("ja leipä", listed.preview)
        assertEquals("", listed.ownTitle)

        note.sync(NoteContent("Kauppa", "Maito\nja leipä"))
        val titled = store.list().first { it.id == id }
        assertEquals("Kauppa", titled.title)
        assertEquals("Maito\nja leipä", titled.preview)
        assertTrue(files().none { it.endsWith(".part") })
        assertTrue(changes >= 3)
    }

    @Test
    fun aNoteEmptiedOfEverythingIsNotKept() {
        val store = store()
        val note = store.newNote()
        note.sync(NoteContent("", "tekstiä"))
        note.sync(NoteContent("", ""))
        assertEquals(1, store.list().size, "still there while it is open")
        note.close()
        assertTrue(store.list().isEmpty() && store.deleted().isEmpty())
    }

    @Test
    fun notesAreListedPinnedFirstThenLatestFirstAndCanBeSearched() {
        val store = store()
        val first = store.create("Vanha", "Äidin syntymäpäivä")
        time += 1000
        store.create("Uusi", "**Kahvi** loppu")
        time += 1000
        store.create("", "- [ ] pese auto")
        assertEquals(listOf("- [ ] pese auto", "Uusi", "Vanha"), store.list().map { it.title }, "shared text is kept as it was")
        store.setPinned(first, true)
        assertEquals("Vanha", store.list().first().title)
        assertEquals(listOf("Vanha"), store.list("äidin SYNTYMÄ").map { it.title })
        assertEquals(listOf("Uusi"), store.list("kahvi").map { it.title })
        assertTrue(store.list("ei löydy").isEmpty())

        val tasks = store.newNote()
        tasks.sync(NoteContent("Tehtävät", "- [ ] a\n- [x] b\n- [x] c\n- d"))
        val info = store.list().first { it.title == "Tehtävät" }
        assertEquals(2 to 3, info.tasksDone to info.tasks)
    }

    @Test
    fun deletedNotesCanBeRestoredForThirtyDaysAndErasedForGood() {
        val store = store()
        val id = store.create("Poistettava", "sisältö")
        store.delete(id)
        assertTrue(store.list().isEmpty())
        assertEquals("Poistettava", store.deleted().single().title)
        store.restore(id)
        assertEquals("Poistettava", store.list().single().title)

        store.erase(id)
        assertTrue(store.list().isEmpty() && store.deleted().isEmpty())
        assertNull(store.open(id))
        assertFalse(String(Files.readAllBytes(store.folder.resolve(id))).contains("sis"), "the text is gone, only the empty file is left")

        val old = store.create("Vanha", "x")
        store.delete(old)
        time += 31L * 24 * 3600 * 1000
        store.list() // reads
        time += 2 * 3600 * 1000
        store.list() // tidies
        assertTrue(store.deleted().isEmpty())
        assertFalse(String(Files.readAllBytes(store.folder.resolve(old))).contains("Vanha"))
        time += 70L * 24 * 3600 * 1000
        store.list()
        assertTrue(files().isEmpty(), "in the end nothing is left: ${files()}")
    }

    @Test
    fun whatTheOtherDeviceWritesIsShownAndJoinedWithWhatIsWrittenHere() {
        val here = store()
        val there = store() // the same folder, as if the sync had carried the file
        val mine = here.newNote()
        mine.sync(NoteContent("Lista", "a\nb\nc"))
        val theirs = assertNotNull(there.open(mine.id!!))

        // Only the other one changes: the change is shown here.
        theirs.sync(NoteContent("Lista", "a\nb\nc\nd"))
        assertEquals(NoteContent("Lista", "a\nb\nc\nd"), mine.sync(NoteContent("Lista", "a\nb\nc")))
        assertNull(mine.sync(NoteContent("Lista", "a\nb\nc\nd")), "nothing new")

        // Both change: both changes are kept.
        assertNull(theirs.sync(NoteContent("Uusi nimi", "a\nb\nc\nd\ne")))
        val joined = assertNotNull(mine.sync(NoteContent("Lista", "A\nb\nc\nd")))
        assertEquals(NoteContent("Uusi nimi", "A\nb\nc\nd\ne"), joined)
        assertEquals(joined, theirs.sync(NoteContent("Uusi nimi", "a\nb\nc\nd\ne")))

        // Deleted there while it is written here: the writing wins and the note comes back.
        there.delete(mine.id!!)
        assertNull(mine.sync(joined))
        assertTrue(mine.isDeleted)
        mine.sync(NoteContent("Uusi nimi", "vielä kesken"))
        assertFalse(mine.isDeleted)
        assertEquals(1, here.list().size)

        // Erased there with nothing new here: the note is gone. With something new: it is kept as its own note.
        val other = assertNotNull(here.open(mine.id!!))
        there.erase(mine.id!!)
        mine.sync(NoteContent("Uusi nimi", "vielä kesken"))
        assertTrue(mine.isGone)
        other.sync(NoteContent("Uusi nimi", "kirjoitettu juuri"))
        assertEquals("kirjoitettu juuri", here.list().single().preview)
    }

    @Test
    fun aLockedNoteIsUnreadableWithoutItsPassword() {
        val store = store()
        val note = store.newNote()
        note.sync(NoteContent("Pankki", "tunnusluku 1234"))
        note.lock("Äiti €")
        val id = note.id!!
        val stored = String(Files.readAllBytes(store.folder.resolve(id)))
        assertFalse(stored.contains("tunnusluku") || stored.contains("1234"), stored)
        val listed = store.list().single()
        assertTrue(listed.locked)
        assertEquals("Pankki", listed.title, "the title stays readable so that the note can be found")
        assertEquals("", listed.preview)
        assertTrue(store.list("tunnusluku").isEmpty(), "searching does not reveal the text")

        note.sync(NoteContent("Pankki", "tunnusluku 5678")) // written further while open
        note.close()
        assertTrue(note.needsPassword)
        assertEquals("", note.content.body)

        val again = assertNotNull(store.open(id))
        assertTrue(again.needsPassword)
        assertNull(again.sync(NoteContent("Pankki", "")), "nothing is stored over a note that has not been opened")
        assertFalse(again.unlock("väärä"))
        assertTrue(again.unlock("Äiti €"))
        assertEquals("tunnusluku 5678", again.content.body)

        // Changed on the other device under the same password: read without asking again.
        val there = assertNotNull(store().open(id))
        assertTrue(there.unlock("Äiti €"))
        there.sync(NoteContent("Pankki", "tunnusluku 5678\nuusi rivi"))
        assertEquals("tunnusluku 5678\nuusi rivi", again.sync(NoteContent("Pankki", "tunnusluku 5678"))?.body)

        // The password changed there: it is asked again here.
        there.lock("toinen")
        again.sync(NoteContent("Pankki", "tunnusluku 5678\nuusi rivi"))
        assertTrue(again.needsPassword)
        assertTrue(again.unlock("toinen"))
        again.removeLock()
        assertTrue(String(Files.readAllBytes(store.folder.resolve(id))).contains("uusi rivi"))
        assertFalse(store.list().single().locked)

        val nameless = store.newNote()
        nameless.sync(NoteContent("", "salaisuus ekalla rivillä"))
        nameless.lock("x")
        assertTrue(store.list().any { it.title == NoteInfo.LOCKED }, "without a title of its own the list tells nothing of the text")
    }

    @Test
    fun aNoteLockedOnAnotherSystemOpens() {
        val store = store()
        Files.createDirectories(store.folder)
        Files.write(
            store.folder.resolve("20261221-120000-abcd.md"),
            "---\notsikko: Muualta\nsalaus: $LOCKED_ELSEWHERE_HEADER\n---\n$LOCKED_ELSEWHERE_BODY".toByteArray(),
        )
        val note = assertNotNull(store.open("20261221-120000-abcd.md"))
        assertTrue(note.unlock("Äiti ja 1234 €"))
        assertEquals("Salainen: *kahvi* ja äö\n- [ ] osta", note.content.body)
        // The same letters written the other way (a letter and its dots apart) are the same password.
        assertTrue(assertNotNull(store.open("20261221-120000-abcd.md")).unlock("A\u0308iti ja 1234 €"))
    }

    @Test
    fun ordinaryTextFilesInTheFolderAreNotesTooAndStrangeOnesDoNoHarm() {
        val store = store()
        Files.createDirectories(store.folder.resolve("alikansio.md"))
        Files.write(store.folder.resolve("oma.md"), "Oma tiedosto\r\ntoinen rivi".toByteArray())
        Files.write(store.folder.resolve("viivat.md"), "---\nei kenttiä\n---\nteksti".toByteArray())
        Files.write(store.folder.resolve("tyhja.md"), ByteArray(0))
        Files.write(store.folder.resolve("roska.md"), ByteArray(300) { (it * 7).toByte() })
        Files.write(store.folder.resolve("kuva.png"), ByteArray(3))
        assertEquals(4, store.list().size)
        val own = store.list().first { it.id == "oma.md" }
        assertEquals("Oma tiedosto" to "toinen rivi", own.title to own.preview)
        assertNull(store.open("../oma.md"))
        assertNull(store.open("ei-ole.md"))
    }

    @Test
    fun withoutTheSharedFolderNothingIsStoredAnywhere() {
        val missing = base.resolve("poissa")
        val store = store(missing)
        assertTrue(store.list().isEmpty())
        assertFailsWith<java.io.IOException> { store.newNote().sync(NoteContent("", "x")) }
        assertFalse(Files.exists(missing), "a missing shared folder is never created by the notes")
    }

    @Test
    fun notesTravelBetweenTheDevicesWithoutFillingTheTrash() {
        Rig().use { rig ->
            fun Rig.Node.notes() = NotesStore(root, changed = { engine.requestScan() }, iterations = 500, undisturbed = { engine.undisturbed(it) })
            rig.connect()
            rig.settle()
            val onA = rig.a.notes()
            val onB = rig.b.notes()
            val note = onA.newNote()
            note.sync(NoteContent("Kauppa", "maito"))
            rig.waitUntil("the note on B") { onB.list().singleOrNull()?.preview == "maito" }
            // Each change alters the length: Android tells change times in whole seconds, and this
            // test runs without the two seconds that the app waits before it takes a file.
            for (n in 1..5) {
                val row = "rivi " + "x".repeat(n)
                note.sync(NoteContent("Kauppa", "maito\n$row"))
                rig.waitUntil("change $n on B") { onB.list().singleOrNull()?.preview == "maito\n$row" }
            }
            val there = assertNotNull(onB.open(note.id!!))
            there.sync(NoteContent("Kauppa", "maito\nrivi xxxxx\npuhelimesta"))
            rig.waitUntil("the reply on A") { onA.list().single().preview.endsWith("puhelimesta") }
            assertTrue(rig.a.trash().isEmpty() && rig.b.trash().isEmpty(), "earlier versions of a note are not kept in the trash")

            // Changed on both without a connection: both versions stay, and the list tells which is which.
            rig.disconnect()
            Thread.sleep(5)
            note.sync(NoteContent("Kauppa", "maito\nrivi xxxxx\npuhelimesta\nA"))
            assertNotNull(onB.open(note.id!!)).sync(NoteContent("Kauppa", "maito\nrivi xxxxx\npuhelimesta\nB"))
            rig.connect()
            rig.settle()
            rig.waitUntil("both versions on both") { onA.list().size == 2 && onB.list().size == 2 }
            val copy = onA.list().single { it.versionOf != null }
            assertEquals(".muistiinpanot/${note.id}", ".muistiinpanot/" + copy.versionOf)
            assertEquals(setOf("A", "B"), onA.list().map { it.preview.takeLast(1) }.toSet())
            val kept = onA.keepVersion(copy.id)
            rig.waitUntil("two separate notes on both") { onB.list().size == 2 && onB.list().none { it.versionOf != null } }
            onB.erase(kept)
            rig.waitUntil("the erased note is gone on A") { onA.list().size == 1 }
        }
    }
}
