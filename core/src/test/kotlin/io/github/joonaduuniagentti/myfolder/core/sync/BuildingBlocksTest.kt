package io.github.joonaduuniagentti.myfolder.core.sync

import io.github.joonaduuniagentti.myfolder.core.proto.Message
import io.github.joonaduuniagentti.myfolder.core.proto.Wire
import io.github.joonaduuniagentti.myfolder.core.sync.Versions.Order
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VersionsTest {
    @Test
    fun comparison() {
        assertEquals(Order.EQUAL, Versions.compare(mapOf("a" to 1L), mapOf("a" to 1L)))
        assertEquals(Order.NEWER, Versions.compare(mapOf("a" to 2L), mapOf("a" to 1L)))
        assertEquals(Order.OLDER, Versions.compare(mapOf("a" to 1L), mapOf("a" to 1L, "b" to 1L)))
        assertEquals(Order.CONCURRENT, Versions.compare(mapOf("a" to 2L), mapOf("a" to 1L, "b" to 1L)))
        assertEquals(Order.OLDER, Versions.compare(emptyMap(), mapOf("a" to 1L)))
        assertEquals(Order.EQUAL, Versions.compare(emptyMap(), emptyMap()))
    }

    @Test
    fun mergeDominatesBothAndBumpDominatesItsInput() {
        val a = mapOf("a" to 3L, "b" to 1L)
        val b = mapOf("b" to 2L, "c" to 5L)
        val merged = Versions.merge(a, b)
        assertEquals(mapOf("a" to 3L, "b" to 2L, "c" to 5L), merged)
        assertEquals(Order.NEWER, Versions.compare(merged, a))
        assertEquals(Order.NEWER, Versions.compare(merged, b))
        assertEquals(Order.NEWER, Versions.compare(Versions.bump(a, "x"), a))
    }
}

class NamesTest {
    @Test
    fun onlyPlainRelativePathsAreValid() {
        for (good in listOf("a", "a/b.txt", "ä ö/ü.jpg", ".hidden", "a..b")) assertTrue(Names.isValidRelPath(good), good)
        for (bad in listOf("", "/a", "a/", "a//b", "..", "a/../b", "./a", "a\\b", "a\u0000b")) {
            assertFalse(Names.isValidRelPath(bad), bad)
        }
    }

    @Test
    fun ignoredNames() {
        for (ignored in listOf(
            ".myfolder", ".myfolder/trash/x", ".MyFolder/tmp", "Thumbs.db", "sub/desktop.ini", "~\$doc.docx",
            "a/.trashed-1-x.jpg", ".pending-9-y.mp4", "film.mkv.crdownload", "x.part", "~WRL0001.tmp", ".~lock.a.odt#",
        )) assertTrue(Names.isIgnored(ignored), ignored)
        for (kept in listOf("notes.txt", "my.myfolder.txt", "part", "a/b/c.tmp", ".nomedia", "~notes")) {
            assertFalse(Names.isIgnored(kept), kept)
        }
    }

    @Test
    fun windowsRules() {
        for (good in listOf("a.txt", "docs/Ääkköset (1).pdf", "console.txt", "com10")) assertNull(Names.windowsProblem(good), good)
        for (bad in listOf("what?.txt", "a:b", "x/CON", "nul.txt", "COM1.log", "trailing.", "space ", "a|b", "q\"q", "t\tb")) {
            assertNotNull(Names.windowsProblem(bad), bad)
        }
    }

    @Test
    fun conflictAndNumberedNames() {
        val time = 1_797_761_445_000L // 2026-12-20 10:10:45 UTC
        assertEquals(
            "docs/report (ristiriita 2026-12-20 10.10.45 puhelin).docx",
            Names.conflictPath("docs/report.docx", time, "puhelin", ZoneOffset.UTC),
        )
        assertEquals("README (ristiriita 2026-12-20 10.10.45 laite)", Names.conflictPath("README", time, "?!", ZoneOffset.UTC))
        assertEquals(".bashrc (ristiriita 2026-12-20 10.10.45 pc)", Names.conflictPath(".bashrc", time, "pc", ZoneOffset.UTC))
        assertEquals("a/b (2).txt", Names.numbered("a/b.txt", 2))
        assertNull(Names.windowsProblem(Names.conflictPath("x.txt", time, "tietokone", ZoneOffset.UTC)))
    }

    @Test
    fun keysIgnoreCaseAndUnicodeForm() {
        assertEquals(pathKey("Ääni.TXT"), pathKey("a\u0308a\u0308ni.txt".replaceFirst("a\u0308", "A\u0308")))
        assertNotEquals(pathKey("a.txt"), pathKey("b.txt"))
    }
}

class IndexStoreTest {
    private fun entry(path: String, n: Long, deleted: Boolean = false) = LocalEntry(
        Entry(path, false, deleted, 10 * n, 1000 * n, if (deleted) "" else "ab".repeat(32), mapOf("actor" to n)), 10 * n, 1000 * n,
    )

    @Test
    fun survivesRestartAndKeepsActor() {
        val dir = Files.createTempDirectory("myfolder-index")
        val file = dir.resolve("state").resolve("index.journal")
        val first = IndexStore(file)
        val actor = first.actorId
        first.put(entry("a.txt", 1))
        first.put(entry("B/c.txt", 2))
        first.put(entry("a.txt", 3, deleted = true))
        first.close()

        val second = IndexStore(file)
        assertEquals(actor, second.actorId)
        assertEquals(2, second.size)
        assertTrue(assertNotNull(second["a.txt"]).entry.deleted)
        assertEquals(mapOf("actor" to 3L), second["a.txt"]!!.entry.version)
        assertEquals("B/c.txt", assertNotNull(second["b/c.txt"]).entry.path)
        assertEquals(20L, second["b/c.txt"]!!.diskSize)
        second.close()
        FileOps.deleteTree(dir)
    }

    @Test
    fun tornTailIsCutOffAndWritingContinues() {
        val dir = Files.createTempDirectory("myfolder-index")
        val file = dir.resolve("index.journal")
        IndexStore(file).apply {
            put(entry("a.txt", 1))
            put(entry("b.txt", 2))
            close()
        }
        // A crash in the middle of a write leaves half a record at the end.
        Files.write(file, byteArrayOf(0, 0, 0, 90, 1, 2, 3), StandardOpenOption.APPEND)

        val firstActor = IndexStore(dir.resolve("other.journal")).let { other -> other.close(); other.actorId }
        val reopened = IndexStore(file)
        assertEquals(setOf("a.txt", "b.txt"), reopened.all().map { it.entry.path }.toSet())
        assertNotEquals(firstActor, reopened.actorId)
        reopened.put(entry("c.txt", 3))
        reopened.close()
        assertEquals(3, IndexStore(file).also { it.close() }.size)
        FileOps.deleteTree(dir)
    }

    @Test
    fun journalIsRewrittenWhileRunningInsteadOfGrowingForever() {
        val dir = Files.createTempDirectory("myfolder-index")
        val file = dir.resolve("index.journal")
        val store = IndexStore(file)
        val actor = store.actorId
        repeat(5_000) { store.put(entry("same.txt", it.toLong() + 1)) }
        store.put(entry("other.txt", 1))
        store.flush()
        assertTrue(Files.size(file) < 200_000, "journal is ${Files.size(file)} bytes after 5000 rewrites of one entry")
        store.close()
        val reopened = IndexStore(file)
        assertEquals(actor, reopened.actorId)
        assertEquals(setOf("same.txt", "other.txt"), reopened.all().map { it.entry.path }.toSet())
        assertEquals(mapOf("actor" to 5_000L), reopened["same.txt"]!!.entry.version)
        reopened.close()
    }

    @Test
    fun resetStartsAnEmptyIndexUnderANewActor() {
        val dir = Files.createTempDirectory("myfolder-index")
        val file = dir.resolve("index.journal")
        val store = IndexStore(file)
        val actor = store.actorId
        store.put(entry("a.txt", 1))
        store.reset()
        assertNotEquals(actor, store.actorId)
        store.put(entry("b.txt", 1))
        store.close()
        val reopened = IndexStore(file)
        assertEquals(listOf("b.txt"), reopened.all().map { it.entry.path })
        assertEquals(store.actorId, reopened.actorId)
        reopened.close()
    }

    @Test
    fun corruptRecordStopsTheReplayAtTheLastGoodOne() {
        val dir = Files.createTempDirectory("myfolder-index")
        val file = dir.resolve("index.journal")
        val originalActor = IndexStore(file).run {
            put(entry("a.txt", 1))
            put(entry("b.txt", 2))
            close()
            actorId
        }
        val bytes = Files.readAllBytes(file)
        bytes[bytes.size - 20] = (bytes[bytes.size - 20] + 1).toByte() // flip a byte inside the last record
        Files.write(file, bytes)
        val reopened = IndexStore(file)
        assertEquals(listOf("a.txt"), reopened.all().map { it.entry.path })
        // Records were lost, so the index continues under a new actor and never reuses a version number.
        assertNotEquals(originalActor, reopened.actorId)
        reopened.close()
        assertEquals(reopened.actorId, IndexStore(file).also { it.close() }.actorId)
        FileOps.deleteTree(dir)
    }

    @Test
    fun garbageFileStartsAFreshIndexWithANewActor() {
        val dir = Files.createTempDirectory("myfolder-index")
        val file = dir.resolve("index.journal")
        val original = IndexStore(file)
        val actor = original.actorId
        original.close()
        Files.write(file, "not an index".toByteArray())
        val fresh = IndexStore(file)
        assertEquals(0, fresh.size)
        assertNotEquals(actor, fresh.actorId)
        fresh.close()
        FileOps.deleteTree(dir)
    }

    @Test
    fun compactionKeepsTheLatestRecordPerPath() {
        val dir = Files.createTempDirectory("myfolder-index")
        val file = dir.resolve("index.journal")
        val store = IndexStore(file)
        for (n in 1L..3000L) store.put(entry("same.txt", n))
        store.put(entry("other.txt", 1))
        val before = Files.size(file)
        store.compact()
        assertTrue(Files.size(file) < before / 100)
        store.put(entry("third.txt", 1))
        store.close()
        val reopened = IndexStore(file)
        assertEquals(3, reopened.size)
        assertEquals(mapOf("actor" to 3000L), reopened["same.txt"]!!.entry.version)
        reopened.close()
        FileOps.deleteTree(dir)
    }
}

class WireTest {
    private fun roundTrip(message: Message): Message = Wire.decode(Wire.encode(message))

    @Test
    fun statusIsDescribedInPlainWords() {
        val base = EngineStatus(true, "PC", false, false, false, false, 0, 0, 12, 0)
        assertTrue(Texts.sync(base.copy(peerSettled = true)).startsWith("Valmista molemmissa laitteissa. Yhteyden voi katkaista."))
        assertTrue(Texts.sync(base.copy(peerSettled = false)).contains("Toinen laite käsittelee vielä"))
        assertEquals("Ajan tasalla. Tiedostoja: 12.", Texts.sync(base))
        assertTrue(Texts.sync(base.copy(syncing = true, pending = 3, peerSettled = true)).startsWith("Synkronoidaan, jäljellä 3."))
        assertTrue(Texts.sync(base.copy(problemCount = 1, peerSettled = true)).contains("Ongelmat"))
        assertEquals("Tiedostoja kansiossa: 12", Texts.sync(base.copy(connected = false)))

        val progress = TransferProgress("Videot/loma.mp4", false, 1L shl 30, 4L shl 30, 10L shl 20)
        assertEquals(25, progress.percent)
        assertEquals("Vastaanotetaan: loma.mp4 · 25 % (1,0 Gt / 4,0 Gt) · 10 Mt/s · noin 5 min jäljellä", Texts.transfer(progress))
        assertEquals("Vastaanotetaan 25 %", Texts.syncShort(base.copy(syncing = true, transfer = progress)))
        assertEquals("noin 40 s jäljellä", Texts.timeLeft(42))
        assertEquals("noin 2 h jäljellä", Texts.timeLeft(7_000))

        val zone = java.time.ZoneId.of("Europe/Helsinki")
        val now = java.time.ZonedDateTime.of(2026, 12, 20, 18, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(null, Texts.lastSynced(0, now, zone))
        assertEquals("Viimeksi ajan tasalla tänään klo 14.05.", Texts.lastSynced(now - (3 * 60 + 55) * 60_000L, now, zone))
        assertEquals("Viimeksi ajan tasalla eilen klo 18.00.", Texts.lastSynced(now - 24 * 3600_000L, now, zone))
        assertEquals("Viimeksi ajan tasalla 10.12.2026 klo 18.00.", Texts.lastSynced(now - 10 * 24 * 3600_000L, now, zone))

        val info = StorageInfo(3, 5L shl 20, TrashStats(1, 3L shl 29), 2, 700L shl 20, 200L shl 20)
        assertEquals(
            listOf("Jakokansio: 3 tiedostoa, 5 Mt", "Roskakori: 1 tiedosto, 1,5 Gt", "Keskeneräiset siirrot: 2 tiedostoa, 700 Mt", "Vapaata tilaa: 200 Mt"),
            Texts.storage(info),
        )
        assertTrue(Texts.lowSpace(info)!!.contains("1,5 Gt"))
        assertEquals(null, Texts.lowSpace(info.copy(freeBytes = 50L shl 30)))
        assertEquals(null, Texts.lowSpace(info.copy(freeBytes = -1)))
        assertEquals(listOf("Ei rajaa", "1 Gt", "5 Gt", "10 Gt", "20 Gt"), Texts.trashLimits.map { Texts.trashLimit(it) })
    }

    @Test
    fun freeSpaceOfAFullDiskIsNotTakenForUnknown() {
        val here = java.nio.file.Paths.get(".").toAbsolutePath()
        val free = FileOps.usableSpace(here)
        assertTrue(free >= 0 && free < Long.MAX_VALUE, "a real disk reports a real number: $free")
        // Only a path that is on no disk at all is "unknown".
        assertEquals(Long.MAX_VALUE, FileOps.usableSpace(java.nio.file.Paths.get("/ei/ole/olemassa/missaan")))
    }

    @Test
    fun conflictNamesCanBeReadBack() {
        val zone = java.time.ZoneId.of("Europe/Helsinki")
        for (path in listOf("docs/report.docx", "muistio", "a.b/c.tar.gz", "Kuvat/äiti (1).jpg")) {
            val copy = Names.conflictPath(path, 1797723045000L, "puhelin", zone)
            val parsed = Names.parseConflict(copy) ?: throw AssertionError("not recognised: $copy")
            assertEquals(path, parsed.original)
            assertEquals("puhelin", parsed.device)
            assertEquals(Names.stamp(1797723045000L, zone), parsed.time)
        }
        assertEquals("docs/report.docx", Names.parseConflict("docs/report (ristiriita 2026-12-20 15.30.45 tietokone) (2).docx")?.original)
        assertEquals(null, Names.parseConflict("docs/report.docx"))
        assertEquals(null, Names.parseConflict("report (2).docx"))
        assertEquals(null, Names.parseConflict("(ristiriita 2026-12-20 15.30.45 puhelin).txt"))
    }

    @Test
    fun everyMessageSurvivesEncoding() {
        val entry = Entry("Kuvat/äiti ja isä.jpg", false, false, 123456789012L, 1797723045000L, "0f".repeat(32), mapOf("a1" to 4L, "b2" to 9L))
        val tombstone = Entry("old", true, true, 0, 5, "", mapOf("a1" to 1L))
        assertEquals(Message.Index(true, false, listOf(entry, tombstone)), roundTrip(Message.Index(true, false, listOf(entry, tombstone))))
        assertEquals(Message.Request(7, "a/b", "0f".repeat(32), 1L shl 33, 4096), roundTrip(Message.Request(7, "a/b", "0f".repeat(32), 1L shl 33, 4096)))
        assertEquals(Message.Ping, roundTrip(Message.Ping))
        assertEquals(Message.State(true, 1L shl 40, 3, 2), roundTrip(Message.State(true, 1L shl 40, 3, 2)))
        assertEquals(Message.Close("WRONG_DEVICE"), roundTrip(Message.Close("WRONG_DEVICE")))

        // A greeting from before version 0.3.0 has no features at its end, and reads as features 1.
        val newHello = Wire.encode(Message.Hello(1, "PC", "abcd", false, ByteArray(0), Wire.OWN_FEATURES))
        assertEquals(Wire.OWN_FEATURES, assertIs<Message.Hello>(Wire.decode(newHello)).features)
        assertEquals(1, assertIs<Message.Hello>(Wire.decode(newHello.copyOf(newHello.size - 1))).features)

        val hello = assertIs<Message.Hello>(roundTrip(Message.Hello(1, "Pixel", "abcd", true, byteArrayOf(1, 2, 3))))
        assertEquals("Pixel", hello.deviceName)
        assertTrue(hello.pairing)
        assertContentEquals(byteArrayOf(1, 2, 3), hello.proof)

        val response = assertIs<Message.Response>(roundTrip(Message.Response(9, Message.Response.OK, ByteArray(70_000) { it.toByte() })))
        assertEquals(9, response.id)
        assertContentEquals(ByteArray(70_000) { it.toByte() }, response.data)

        // Sending single files.
        val offer = Message.Offer("0123456789abcdef0123456789abcdef", "Loma (2026) äiti.mp4", 5L shl 32, 1797723045000L, "0f".repeat(32))
        assertEquals(offer, roundTrip(offer))
        assertEquals(Message.Fetch(3, offer.parcel, 1L shl 33, 4096), roundTrip(Message.Fetch(3, offer.parcel, 1L shl 33, 4096)))
        assertEquals(Message.Receipt(offer.parcel, Message.Receipt.NO_SPACE), roundTrip(Message.Receipt(offer.parcel, Message.Receipt.NO_SPACE)))
        assertEquals(Message.Withdraw(offer.parcel), roundTrip(Message.Withdraw(offer.parcel)))
        val piece = assertIs<Message.Piece>(roundTrip(Message.Piece(4, Message.Piece.OK, ByteArray(Wire.CHUNK_SIZE) { it.toByte() })))
        assertEquals(4, piece.id)
        assertContentEquals(ByteArray(Wire.CHUNK_SIZE) { it.toByte() }, piece.data)
    }

    @Test
    fun whatAnAppCanDoIsReadFromItsGreeting() {
        // An app from version 0.3 asks whether the number is at least 2; this one asks for the bit.
        assertTrue(Wire.OWN_FEATURES >= Wire.FEATURES_PEER_STATE)
        assertTrue(Wire.canReceiveSends(Wire.OWN_FEATURES))
        assertFalse(Wire.canReceiveSends(Wire.FEATURES_PEER_STATE), "version 0.3 cannot receive sent files")
        assertFalse(Wire.canReceiveSends(1), "versions before 0.3 cannot either")
        assertTrue(Wire.OWN_FEATURES in 0..255, "the greeting carries one byte")
    }

    @Test
    fun namesFromElsewhereAreMadeSafe() {
        assertEquals("kuva.jpg", Names.safeFileName("kuva.jpg"))
        assertEquals(".._.._salainen.txt", Names.safeFileName("../../salainen.txt"))
        assertEquals("C__Users_x.txt", Names.safeFileName("C:\\Users\\x.txt"))
        assertEquals("Tiedosto", Names.safeFileName(".."))
        assertEquals("Tiedosto", Names.safeFileName("  . "))
        assertEquals("_con.txt", Names.safeFileName("con.txt"))
        assertEquals("_NUL", Names.safeFileName("NUL"))
        assertEquals("a_b", Names.safeFileName("a\u0000b"))
        val long = Names.safeFileName("x".repeat(300) + ".jpeg")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".jpeg"))
        for (name in listOf("../../salainen.txt", "a/b", "a\\b", "..", "nul.txt", "x".repeat(500))) {
            val safe = Names.safeFileName(name)
            assertTrue(Names.isValidRelPath(safe) && !safe.contains('/') && Names.windowsProblem(safe) == null, safe)
        }
    }

    @Test
    fun sentFilesComeFirstInTheStatusBecauseTheConnectionMustStayUp() {
        val done = EngineStatus(true, "PC", false, false, false, false, 0, 0, 12, 0, peerSettled = true)
        val none = io.github.joonaduuniagentti.myfolder.core.send.SendStatus.NONE
        assertEquals(Texts.sync(done), Texts.status(done, none))
        val item = io.github.joonaduuniagentti.myfolder.core.send.Outgoing(
            "id", "video.mp4", 5L shl 29, io.github.joonaduuniagentti.myfolder.core.send.SendState.SENDING,
            io.github.joonaduuniagentti.myfolder.core.send.SendProblem.NONE, 5L shl 28,
        )
        val sending = none.copy(outgoing = listOf(item), busy = true, transfer = TransferProgress("video.mp4", true, 5L shl 28, 5L shl 29, 0))
        assertEquals("Lähetetään toiselle laitteelle, jäljellä 1 tiedosto. Älä katkaise yhteyttä vielä.", Texts.status(done, sending))
        assertEquals("Lähetetään 50 %", Texts.statusShort(done, sending))
        assertEquals("video.mp4 (2,5 Gt): lähetetään 50 %", Texts.outgoing(item, connected = true, peerTooOld = false))
        val waiting = item.copy(state = io.github.joonaduuniagentti.myfolder.core.send.SendState.WAITING, doneBytes = 0)
        assertEquals("video.mp4 (2,5 Gt): odottaa yhteyttä", Texts.outgoing(waiting, connected = false, peerTooOld = false))
        assertEquals("video.mp4 (2,5 Gt): jonossa", Texts.outgoing(waiting, connected = true, peerTooOld = false))
        assertTrue(Texts.outgoing(waiting, connected = true, peerTooOld = true).contains("päivitetty"))
        assertTrue(Texts.status(done, none.copy(busy = true, incoming = 2)).startsWith("Vastaanotetaan toisen laitteen lähettämiä tiedostoja."))
        // Without a connection nothing can be on its way, whatever waits in the queue.
        assertEquals(Texts.sync(done.copy(connected = false)), Texts.status(done.copy(connected = false), none.copy(outgoing = listOf(waiting))))
        assertEquals(Texts.syncShort(done), Texts.statusShort(done, none.copy(outgoing = listOf(waiting.copy(state = io.github.joonaduuniagentti.myfolder.core.send.SendState.FAILED)))))
    }

    @Test
    fun malformedFramesAreRejected() {
        assertFailsWith<IOException> { Wire.decode(byteArrayOf(99)) }
        assertFailsWith<IOException> { Wire.decode(byteArrayOf(4, 0, 0, 0, 1, 0, 0x7f, 0, 0, 0)) } // response claiming a huge payload
        assertFailsWith<IOException> { Wire.decode(byteArrayOf(2, 1, 1, 0x7f, 0, 0, 0)) } // index claiming a huge count
        assertFailsWith<IOException> { Wire.decode(Wire.encode(Message.Request(1, "p", "h", 0, 1)).copyOf(6)) } // cut short
    }

    /** Found on Android 16: a note was out of sight for longer than five quick looks while the other device's version took its place. */
    @Test
    fun aFileThatIsOutOfSightForAMomentIsWaitedFor() {
        val seenAgain = System.nanoTime() + 200_000_000L
        val text = FileOps.whenInSight {
            if (System.nanoTime() < seenAgain) throw java.nio.file.NoSuchFileException("note.md")
            "words"
        }
        assertEquals("words", text)
    }

    /** Found on Android 11: the storage said so only when the file was already being read. */
    @Test
    fun aFileThatGoesOutOfSightWhileItIsReadIsWaitedFor() {
        var looks = 0
        assertEquals("words", FileOps.whenInSight { if (++looks < 4) throw IOException("No such file or directory") else "words" })
        looks = 0
        assertFailsWith<IOException> { FileOps.whenInSight<String> { looks++; throw IOException("Input/output error") } }
        assertEquals(1, looks, "another fault is told at once")
    }

    @Test
    fun aFileThatStaysOutOfSightIsToldAbout() {
        var looks = 0
        assertFailsWith<java.nio.file.NoSuchFileException> {
            FileOps.whenInSight<String> {
                looks++
                throw java.nio.file.NoSuchFileException("note.md")
            }
        }
        assertTrue(looks in 5..20, "looked $looks times")
    }
}
