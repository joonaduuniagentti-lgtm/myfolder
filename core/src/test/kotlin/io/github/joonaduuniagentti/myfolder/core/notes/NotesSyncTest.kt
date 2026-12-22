package io.github.joonaduuniagentti.myfolder.core.notes

import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.Rig
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Notes through the real sync engine. */
class NotesSyncTest {
    /**
     * The clock never shows a full second. The time in the file is then written without decimals,
     * four characters shorter, and a line of four characters added at that moment leaves the file as
     * long as it was. Within one second that looks like the same file, because these engines do not
     * wait for a file to settle. The apps wait two seconds, so there the times always differ.
     */
    private fun Rig.Node.notes() = NotesStore(
        root, clock = { System.currentTimeMillis() or 1 }, changed = { engine.requestScan() }, iterations = 1,
        undisturbed = { engine.undisturbed(it) },
    )

    /** One session as the editor drives it: the text on the screen, stored now and then. */
    private class Screen(val session: NoteSession) {
        var shown = session.content
        fun round() {
            session.sync(shown)?.let { shown = it }
        }
    }

    /** Both devices write the same open note while connected. Every word must be left somewhere. */
    @Test
    fun wordsWrittenOnBothSidesAtOnceAreAllLeftSomewhere() {
        val problems = java.util.Collections.synchronizedList(ArrayList<String>())
        for (turn in 0 until 4) Rig().use { rig ->
            val random = Random(turn)
            rig.connect()
            rig.settle()
            val a = rig.a.notes()
            val b = rig.b.notes()
            val id = a.create("Yhteinen", "alku")
            rig.waitUntil("note on B") { b.list().size == 1 }
            val sa = Screen(a.open(id)!!)
            val sb = Screen(b.open(id)!!)
            val words = java.util.Collections.synchronizedList(ArrayList<String>())
            val threads = listOf(sa to "A", sb to "B").map { (screen, name) ->
                Thread {
                    val r = Random(turn * 10 + name.hashCode())
                    for (n in 0 until 40) {
                        val w = "$name$turn-$n;"
                        words += w
                        val lines = screen.shown.body.split('\n').toMutableList()
                        if (r.nextInt(3) == 0) lines.add(r.nextInt(lines.size + 1), w) else lines[r.nextInt(lines.size)] += w
                        screen.shown = NoteContent("Yhteinen", lines.joinToString("\n"))
                        try {
                            screen.round()
                        } catch (e: java.io.IOException) {
                            // The app would tell and try again. Here it is a fault, but not one that may end the whole run.
                            problems += "turn $turn, $name: ${e.stackTraceToString().lines().take(12).joinToString("\n")}"
                        }
                        Thread.sleep(r.nextLong(if (turn % 2 == 0) 60 else 160))
                    }
                }.also { it.start() }
            }
            threads.forEach { it.join() }
            rig.settle(60_000)
            sa.round(); sb.round()
            rig.settle(60_000)
            val everything = Files.newDirectoryStream(a.folder).use { d -> d.joinToString("\n") { String(Files.readAllBytes(it)) } }
            val lost = words.filter { it !in everything }
            if (lost.isNotEmpty()) problems += "turn $turn: $lost"
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    /** One user, one device writing at a time, the note open on both: no extra versions may appear. */
    @Test
    fun writingOnOneDeviceAtATimeMakesNoExtraVersions() {
        Rig().use { rig ->
            rig.connect()
            rig.settle()
            val a = rig.a.notes()
            val b = rig.b.notes()
            val id = a.create("Yhteinen", "alku")
            rig.waitUntil("note on B") { b.list().size == 1 }
            val sa = Screen(a.open(id)!!)
            val sb = Screen(b.open(id)!!)
            for (turn in 0 until 6) {
                val (writer, reader) = if (turn % 2 == 0) sa to sb else sb to sa
                repeat(10) { n ->
                    writer.shown = NoteContent("Yhteinen", writer.shown.body + "\n$turn-$n")
                    writer.round()
                    reader.round()
                    Thread.sleep(15)
                }
                rig.waitUntil("the other to show it") { reader.round(); reader.shown == writer.shown }
            }
            rig.settle()
            assertEquals(1, a.list().size)
        }
    }

    /** Both changed the note without a connection. The newer one opens where the older was open, and the writer is told. */
    @Test
    fun theWriterIsToldWhenTheOtherVersionOpens() {
        Rig().use { rig ->
            rig.connect()
            rig.settle()
            val a = rig.a.notes()
            val b = rig.b.notes()
            val id = a.create("Lista", "a\nb\nc")
            rig.waitUntil("note on B") { b.list().size == 1 }
            rig.disconnect()
            val sa = Screen(a.open(id)!!)
            sa.shown = NoteContent("Lista", "a A\nb\nc")
            sa.round()
            Thread.sleep(1_100) // Android tells change times in whole seconds
            val sb = Screen(b.open(id)!!)
            sb.shown = NoteContent("Lista", "a\nb\nc BB")
            sb.round()
            rig.connect()
            rig.settle()
            sa.round()
            sb.round()
            assertEquals("a\nb\nc BB", sa.shown.body)
            assertEquals(NoteEvent.OTHER_VERSION, sa.session.event)
            assertNull(sb.session.event, "nothing changed on this screen")
            assertEquals(setOf("a A\nb\nc", "a\nb\nc BB"), a.list().map { it.preview }.toSet())
        }
    }

    /** Erasing many notes: when their empty files are removed later, that is not a "large deletion". */
    @Test
    fun removingTheEmptyFilesOfErasedNotesIsNotALargeDeletion() {
        Rig(massDeleteMinFiles = 20).use { rig ->
            var skew = 0L
            fun Rig.Node.late() = NotesStore(root, changed = { engine.requestScan() }, iterations = 1, clock = { System.currentTimeMillis() + skew })
            val a = rig.a.late()
            rig.connect()
            rig.settle()
            val ids = (0 until 25).map { a.create("n$it", "x$it") }
            rig.settle()
            ids.forEach { a.erase(it) }
            rig.settle()
            skew = 61L * 24 * 3600 * 1000
            a.list()
            skew += 2 * 3600 * 1000
            a.list()
            rig.a.engine.scan()
            assertNull(rig.a.engine.massDeletion())
            rig.settle()
            assertTrue(rig.b.engine.trashItems().isEmpty(), "empty files of erased notes are in the other device's trash")
        }
    }

    /** What a locked note leaves behind on the disks of both devices. */
    @Test
    fun nothingReadableIsLeftOfALockedNote() {
        Rig().use { rig ->
            rig.connect()
            rig.settle()
            val a = rig.a.notes()
            val b = rig.b.notes()
            val id = a.create("Salainen", "avainkoodi 4417")
            rig.waitUntil("note on B") { b.list().size == 1 }
            // deleted and restored, pinned, locked
            a.delete(id); rig.settle(); a.restore(id); rig.settle()
            val s = a.open(id)!!
            s.lock("x")
            rig.settle()
            for (node in listOf(rig.a, rig.b)) Files.walk(node.root).use { w ->
                w.filter { Files.isRegularFile(it) }.forEach { assertFalse("avainkoodi" in String(Files.readAllBytes(it)), "$it") }
            }
        }
    }
}
