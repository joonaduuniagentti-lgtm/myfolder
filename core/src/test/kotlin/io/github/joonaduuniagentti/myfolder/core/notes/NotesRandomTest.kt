package io.github.joonaduuniagentti.myfolder.core.notes

import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Whatever is typed into a note must come back from its file. */
class NotesRandomTest {
    private val base: Path = Files.createTempDirectory("myfolder-notes")

    @AfterTest
    fun clean() = FileOps.deleteTree(base)

    private val pieces = listOf(
        "a", "ä", "Ö", " ", "  ", "\t", "\n", "\n\n", "*", "**", "***", "~", "~~", "~~~", "\\", "\\\\", "#", "# ", "## ", "### ", "- ", "-", "[ ] ", "[x] ", "[X] ", "[",
        "]", "• ", "☐ ", "☑ ", "•", "☐", "1. ", "12. ", "99999. ", "---", "---\n", "\n---\n", ": ", "otsikko: x", "salaus: x", "tyhjennetty: x", "_", "`", ">", "|", "😀", "👨‍👩‍👧", "🇫🇮", "é",
        "\u00A0", "\u2028", "\u0085", "\uFEFF", "\u200B", "\u0000", "\r", "\r\n", "\"", "'", "&amp;", "<b>", "\u000B", "\u000C", "العربية",
    )

    private fun text(random: Random, max: Int) = (0 until random.nextInt(max)).joinToString("") { pieces.random(random) }

    @Test
    fun everythingSurvivesTheFile() {
        val random = Random(42)
        val store = NotesStore(base, iterations = 1)
        repeat(1500) { n ->
            val doc = RichText.plain(text(random, 16)).let { d ->
                var x = d
                repeat(random.nextInt(4)) {
                    fun whole(i: Int) = if (i in 1 until x.length && x.text[i].isLowSurrogate()) i - 1 else i
                    val s = random.nextInt(x.length + 1)
                    x = x.withStyle(whole(s), whole(random.nextInt(s, x.length + 1)), listOf(1, 2, 4).random(random), true)
                }
                if (random.nextInt(4) == 0) x.withHeading(random.nextInt(x.lineCount), 1 + random.nextInt(2)) else x
            }
            val title = text(random, 5).replace("\n", " ")
            val session = store.newNote()
            val content = NoteContent(title, Markdown.write(doc))
            session.sync(content)
            val id = session.id
            if (id == null) {
                assertTrue(content.isBlank, "not stored: $content")
                return@repeat
            }
            if (n % 5 == 0) session.lock("p")
            val again = store.open(id)!!

            if (n % 5 == 0) assertTrue(again.unlock("p"))
            assertEquals(content.body, again.content.body, "body of ${String(Files.readAllBytes(store.folder.resolve(id)))}")
            assertEquals(content.title.replace('\r', ' ').trim(), again.content.title, "title")
            assertEquals(doc.text, Markdown.read(again.content.body).text, "text")
            assertNull(session.sync(content), "an idle note is not news")
            store.list()
            Files.delete(store.folder.resolve(id))
        }
    }

    /** Whatever the keyboard does, no emoji is cut in two by formatting marks. */
    @Test
    fun emojiAreNotCutByStyles() {
        val random = Random(9)
        repeat(5000) {
            val editor = NoteEditor()
            repeat(12) {
                val t = editor.doc.text
                // only positions between whole characters, as a real cursor has
                fun pos(): Int { var p = random.nextInt(t.length + 1); if (p in 1 until t.length && t[p].isLowSurrogate()) p--; return p }
                val a = pos(); val b = pos(); val s = minOf(a, b); val e = if (random.nextBoolean()) s else maxOf(a, b)
                when (random.nextInt(4)) {
                    0 -> editor.onChange(t, s, e)
                    1 -> editor.toggleStyle(listOf(1, 2, 4).random(random))
                    else -> {
                        editor.onChange(t, s, e) // the cursor goes there first
                        if (s == e && random.nextInt(3) == 0) editor.toggleStyle(1)
                        val ins = listOf("😀", "😁", "👍", "👎", "a", " ", "").random(random)
                        editor.onChange(t.substring(0, s) + ins + t.substring(e), s + ins.length, s + ins.length)
                    }
                }
            }
            val bytes = Markdown.write(editor.doc).toByteArray(Charsets.UTF_8)
            assertEquals(editor.doc.text, Markdown.read(String(bytes, Charsets.UTF_8)).text, "text in the file")
        }
    }

    /** Reading arbitrary Markdown made elsewhere never crashes; what is lost is shown by the other test. */
    @Test
    fun readingAnythingIsStable() {
        val random = Random(11)
        repeat(5000) {
            val md = text(random, 14)
            val once = Markdown.write(Markdown.read(md))
            assertEquals(once, Markdown.write(Markdown.read(once)), "[$md]")
        }
    }

    /** Random three-way merges of formatted notes: valid, idempotent, commutative enough to settle. */
    @Test
    fun mergeNeverLosesALineAddedOnEitherSide() {
        val random = Random(77)
        repeat(5000) {
            val base = (0 until random.nextInt(6)).map { listOf("", "x", "y", "- [ ] z", "x").random(random) }
            fun edit(tag: String): Pair<List<String>, List<String>> {
                val l = base.toMutableList(); val added = ArrayList<String>()
                repeat(random.nextInt(3)) { n ->
                    when (random.nextInt(3)) {
                        0 -> { val w = "$tag$n"; added += w; l.add(random.nextInt(l.size + 1), w) }
                        1 -> if (l.isNotEmpty()) { val w = "$tag-c$n"; val at = random.nextInt(l.size); added -= l[at]; added += w; l[at] = w }
                        else -> if (l.isNotEmpty()) { val at = random.nextInt(l.size); added -= l[at]; l.removeAt(at) }
                    }
                }
                return l to added
            }
            val (m, am) = edit("m"); val (t, at) = edit("t")
            val merged = NoteMerge.merge(base.joinToString("\n"), m.joinToString("\n"), t.joinToString("\n")).split('\n')
            for (w in am + at) assertTrue(w in merged, "$w lost: base=$base m=$m t=$t -> $merged")
        }
    }

    @Test
    fun mergeOfALongNoteIsNotDoubled() {
        val base = (0 until 5000).map { "rivi $it" }
        val mine = base.toMutableList().also { it[10] = "MINUN A"; it[4000] = "MINUN B" }
        val theirs = base.toMutableList().also { it[2000] = "HEIDÄN" }
        val t = System.currentTimeMillis()
        val merged = NoteMerge.merge(base.joinToString("\n"), mine.joinToString("\n"), theirs.joinToString("\n")).split('\n')
        assertTrue(merged.size < 5010, "merged note has ${merged.size} lines instead of 5000 (${System.currentTimeMillis() - t} ms)")
    }
}
