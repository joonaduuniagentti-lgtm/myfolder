package io.github.joonaduuniagentti.myfolder.core.send

import io.github.joonaduuniagentti.myfolder.core.TestEnv
import io.github.joonaduuniagentti.myfolder.core.proto.Message
import io.github.joonaduuniagentti.myfolder.core.proto.Wire
import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.SessionPort
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two couriers joined by a connection the test controls: it can be cut, and single
 * messages can be dropped or changed on the way. "A" plays the computer, "B" the phone.
 */
private class Pair2(
    private val featuresOfA: Int = Wire.OWN_FEATURES,
    private val featuresOfB: Int = Wire.OWN_FEATURES,
    retryMs: Long = 3_600_000,
) : Closeable {
    val base: Path = Files.createTempDirectory("myfolder-send")
    private val sharedBase: Path = TestEnv.sharedStorage?.let { Files.createTempDirectory(it, "send") } ?: base
    val events: MutableList<String> = Collections.synchronizedList(ArrayList())

    /** Free space the receivers are told they have. */
    val free = AtomicLong(Long.MAX_VALUE)

    /** Called for every message on its way; returns the message to deliver, or null to lose it. */
    @Volatile
    var onTheWay: (from: String, message: Message) -> Message? = { _, message -> message }

    /** How many bytes of file content have crossed the connection. */
    val bytesCarried = AtomicLong()

    inner class Side(val name: String) {
        val state: Path = base.resolve(name).resolve("state")
        val inbox: Path = sharedBase.resolve(name).resolve("inbox")
        val shared: Path = sharedBase.resolve(name).resolve("shared")
        val files: Path = sharedBase.resolve(name).resolve("files")
        var courier: Courier = open()
            private set

        private fun open() = Courier(
            CourierConfig(
                stateDir = state.resolve("send"), defaultDestination = inbox, sharedFolder = shared, privateDir = state,
                retryMs = retryMsValue, requestTimeoutMs = 15_000 * TestEnv.slowness, freeSpace = { free.get() },
            ),
            object : CourierListener {
                override fun onFileArrived(name: String, file: Path) {
                    events += "${this@Side.name} arrived $name"
                }

                override fun onFileDelivered(name: String) {
                    events += "${this@Side.name} delivered $name"
                }
            },
        )

        /** Simulates an app restart. */
        fun restart() {
            courier.close()
            courier = open()
        }

        fun write(name: String, content: ByteArray): Path {
            Files.createDirectories(files)
            return files.resolve(name).also { Files.write(it, content) }
        }

        /** Names of the received files, without the folder for files still arriving. */
        fun received(): List<String> {
            if (!Files.isDirectory(inbox)) return emptyList()
            return Files.newDirectoryStream(inbox).use { found ->
                found.map { it.fileName.toString() }.filter { it != Courier.TMP_DIR }.sorted()
            }
        }

        fun partials(): List<Path> {
            val tmp = inbox.resolve(Courier.TMP_DIR)
            return try {
                FileOps.list(tmp)
            } catch (_: java.nio.file.NoSuchFileException) {
                emptyList() // removed because it was empty, perhaps while it was being read
            }
        }
    }

    private val retryMsValue = retryMs
    val a = Side("A")
    val b = Side("B")

    private inner class End(val from: Side, val to: Side, override val peerFeatures: Int) : SessionPort {
        @Volatile
        override var isClosed = false
        lateinit var other: End

        /** Opened when both sides know of the connection, as in the apps: nothing is read before that. */
        val open = java.util.concurrent.CountDownLatch(1)
        val carrier = Executors.newSingleThreadExecutor { task -> Thread(task, "wire-${from.name}").apply { isDaemon = true } }

        override fun send(message: Message) {
            if (isClosed) return
            val copy = Wire.decode(Wire.encode(message)) // every message really goes through the wire format
            try {
                carrier.execute {
                    try {
                        open.await()
                        val passed = onTheWay(from.name, copy) ?: return@execute
                        if (passed is Message.Piece) bytesCarried.addAndGet(passed.data.size.toLong())
                        if (!other.isClosed) to.courier.received(other, passed)
                    } catch (_: InterruptedException) {
                        // the connection was cut while this message was on its way
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
            }
        }
    }

    private var ends: List<End> = emptyList()
    val connected: Boolean get() = ends.isNotEmpty()

    fun connect() {
        check(ends.isEmpty())
        val endA = End(a, b, featuresOfB)
        val endB = End(b, a, featuresOfA)
        endA.other = endB
        endB.other = endA
        ends = listOf(endA, endB)
        a.courier.sessionStarted(endA)
        b.courier.sessionStarted(endB)
        endA.open.countDown()
        endB.open.countDown()
    }

    fun disconnect() {
        val old = ends
        ends = emptyList()
        for (end in old) end.isClosed = true
        for (end in old) {
            end.carrier.shutdownNow()
            end.from.courier.sessionEnded(end)
        }
    }

    fun waitUntil(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs * TestEnv.slowness
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("timed out waiting until $what; failures: A ${a.courier.lastFailure}, B ${b.courier.lastFailure}; A=${a.courier.status()} B=${b.courier.status()} events=$events")
    }

    override fun close() {
        try {
            disconnect()
        } finally {
            a.courier.close()
            b.courier.close()
            FileOps.deleteTree(base)
            if (sharedBase != base) FileOps.deleteTree(sharedBase)
        }
    }
}

class CourierTest {
    private fun bytes(size: Int, seed: Int = 1): ByteArray = ByteArray(size) { ((it * 31 + seed * 7) % 251).toByte() }

    private fun content(file: Path): ByteArray = Files.readAllBytes(file)

    @Test
    fun aFileIsSentAndForgottenOnlyWhenTheOtherDeviceHasIt() = Pair2().use { pair ->
        val source = pair.a.write("kuva.jpg", bytes(300_000))
        pair.connect()
        assertNotNull(pair.a.courier.queueFile(source))
        pair.waitUntil("the file has arrived") { "A delivered kuva.jpg" in pair.events }
        assertEquals(listOf("kuva.jpg"), pair.b.received())
        assertTrue(content(pair.b.inbox.resolve("kuva.jpg")).contentEquals(bytes(300_000)))
        assertTrue("B arrived kuva.jpg" in pair.events)
        assertTrue(pair.a.courier.status().outgoing.isEmpty())
        assertTrue(Files.exists(source), "the user's own file stays where it is")
        assertTrue(pair.b.partials().isEmpty())
        assertFalse(Files.exists(pair.b.inbox.resolve(Courier.TMP_DIR)), "the folder for arriving files is removed when empty")
    }

    @Test
    fun aCopyMadeForSendingIsDeletedOnceItHasArrived() = Pair2().use { pair ->
        val id = pair.b.courier.queueStream("video.mp4", 1_700_000_000_000, ByteArrayInputStream(bytes(2_500_000)))
        val copy = pair.b.state.resolve("send").resolve("outbox").resolve(id)
        assertTrue(Files.exists(copy))
        assertEquals(SendState.WAITING, pair.b.courier.status().outgoing.single().state)
        pair.connect()
        pair.waitUntil("the file has arrived") { "B delivered video.mp4" in pair.events }
        assertTrue(content(pair.a.inbox.resolve("video.mp4")).contentEquals(bytes(2_500_000)))
        assertFalse(Files.exists(copy), "the copy is no longer needed")
        // Saved with the time it arrived, so that it is at the top of a downloads folder sorted by date.
        val saved = Files.getLastModifiedTime(pair.a.inbox.resolve("video.mp4")).toMillis()
        assertTrue(System.currentTimeMillis() - saved in -5_000..60_000, "the time of arrival, not the sender's time: $saved")
    }

    @Test
    fun aFileAlreadyInTheFolderIsNeverOverwritten() = Pair2().use { pair ->
        Files.createDirectories(pair.b.inbox)
        Files.write(pair.b.inbox.resolve("muistio.txt"), "oma".toByteArray())
        pair.connect()
        pair.a.courier.queueFile(pair.a.write("muistio.txt", "lahetetty".toByteArray()))
        pair.waitUntil("the file has arrived") { "A delivered muistio.txt" in pair.events }
        assertEquals(listOf("muistio (2).txt", "muistio.txt"), pair.b.received())
        assertEquals("oma", String(content(pair.b.inbox.resolve("muistio.txt"))))
        assertEquals("lahetetty", String(content(pair.b.inbox.resolve("muistio (2).txt"))))
    }

    @Test
    fun aFileQueuedWithoutAConnectionWaitsOverARestartAndGoesWhenConnected() = Pair2().use { pair ->
        pair.a.courier.queueFile(pair.a.write("raportti.pdf", bytes(50_000)))
        pair.b.courier.queueStream("teksti.txt", 0, ByteArrayInputStream("hei".toByteArray()))
        pair.waitUntil("the file has been read") { pair.a.courier.status().outgoing.single().state == SendState.WAITING }
        pair.a.restart()
        pair.b.restart()
        assertEquals(listOf("raportti.pdf"), pair.a.courier.status().outgoing.map { it.name })
        assertEquals(listOf("teksti.txt"), pair.b.courier.status().outgoing.map { it.name })
        assertFalse(pair.a.courier.status().busy, "nothing moves without a connection")
        pair.connect()
        pair.waitUntil("both files have arrived") { "A delivered raportti.pdf" in pair.events && "B delivered teksti.txt" in pair.events }
        assertEquals(listOf("raportti.pdf"), pair.b.received())
        assertEquals("hei", String(content(pair.a.inbox.resolve("teksti.txt"))))
    }

    /** The tidying at start removes the folder for arriving files if it is empty. A file may be about to come into it just then. */
    @Test
    fun tidyingDoesNotStopAFileThatIsAboutToArrive() = Pair2().use { pair ->
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val tidying = Thread {
            while (!done.get()) pair.b.courier.cleanOldPartials()
        }.also { it.start() }
        try {
            pair.connect()
            for (n in 1..60) pair.a.courier.queueStream("pieni $n.txt", 0, ByteArrayInputStream("hei $n".toByteArray()))
            pair.waitUntil("all files have arrived") { pair.b.received().size == 60 && pair.a.courier.status().outgoing.isEmpty() }
        } finally {
            done.set(true)
            tidying.join()
        }
    }

    @Test
    fun aBrokenConnectionContinuesFromWhereItStopped() = Pair2().use { pair ->
        val data = bytes(5 * Wire.CHUNK_SIZE + 12_345)
        pair.a.courier.queueFile(pair.a.write("iso.bin", data))
        var pieces = 0
        pair.onTheWay = { _, message ->
            if (message is Message.Piece && ++pieces == 3) null else message // the third piece never arrives
        }
        pair.connect()
        // The receiver now waits for the lost piece. The connection is cut long before it would give
        // up on it (a slow test machine once took over two seconds here, the old limit).
        pair.waitUntil("two pieces have arrived") { pieces >= 3 }
        pair.disconnect()
        val partial = pair.b.partials().single()
        assertEquals(2L * Wire.CHUNK_SIZE, Files.size(partial))
        assertEquals(SendState.WAITING, pair.a.courier.status().outgoing.single().state)

        pair.onTheWay = { _, message -> message }
        pair.bytesCarried.set(0)
        pair.connect()
        pair.waitUntil("the file has arrived") { "A delivered iso.bin" in pair.events }
        assertTrue(content(pair.b.inbox.resolve("iso.bin")).contentEquals(data))
        assertEquals(data.size - 2L * Wire.CHUNK_SIZE, pair.bytesCarried.get(), "only the missing part was sent again")
    }

    @Test
    fun aLostConfirmationDoesNotMakeASecondCopy() = Pair2().use { pair ->
        pair.a.courier.queueFile(pair.a.write("kerran.txt", "kerran".toByteArray()))
        pair.onTheWay = { _, message -> if (message is Message.Receipt) null else message }
        pair.connect()
        pair.waitUntil("the file has been saved") { "B arrived kerran.txt" in pair.events }
        pair.disconnect()
        assertEquals(1, pair.a.courier.status().outgoing.size, "the sender has not heard that the file arrived")

        pair.onTheWay = { _, message -> message }
        pair.b.restart() // what has arrived is remembered over a restart too
        pair.connect()
        pair.waitUntil("the sender hears of it") { "A delivered kerran.txt" in pair.events }
        assertEquals(listOf("kerran.txt"), pair.b.received())
        assertEquals(1, pair.events.count { it == "B arrived kerran.txt" })
    }

    @Test
    fun contentDamagedOnTheWayIsNotSavedAndTheFileIsSentAgain() = Pair2(retryMs = 200).use { pair ->
        val data = bytes(100_000)
        pair.a.courier.queueFile(pair.a.write("ehja.bin", data))
        var damaged = false
        pair.onTheWay = { _, message ->
            if (message is Message.Piece && !damaged) {
                damaged = true
                Message.Piece(message.id, message.status, message.data.copyOf().also { it[5] = (it[5] + 1).toByte() })
            } else {
                message
            }
        }
        pair.connect()
        pair.waitUntil("the file has arrived whole") { "A delivered ehja.bin" in pair.events }
        assertTrue(damaged)
        assertEquals(listOf("ehja.bin"), pair.b.received())
        assertTrue(content(pair.b.inbox.resolve("ehja.bin")).contentEquals(data))
    }

    @Test
    fun aFileThatDoesNotFitWaitsUntilThereIsRoom() = Pair2(retryMs = 200).use { pair ->
        pair.free.set(Courier.RESERVE_BYTES + 10)
        pair.a.courier.queueFile(pair.a.write("suuri.bin", bytes(10_000)))
        pair.connect()
        pair.waitUntil("the sender is told there is no room") {
            pair.a.courier.status().outgoing.singleOrNull()?.problem == SendProblem.NO_SPACE
        }
        assertTrue(pair.b.received().isEmpty())
        assertFalse(pair.a.courier.status().busy, "a file that cannot go does not keep the connection needed")
        pair.free.set(Long.MAX_VALUE)
        pair.waitUntil("the file has arrived") { "A delivered suuri.bin" in pair.events }
        assertEquals(listOf("suuri.bin"), pair.b.received())
    }

    @Test
    fun aCancelledFileIsNotSentAndWhatArrivedOfItIsRemoved() = Pair2().use { pair ->
        // Cancelled before any connection: it never goes.
        val early = pair.a.courier.queueFile(pair.a.write("peruttu.txt", "x".toByteArray()))!!
        pair.a.courier.cancel(early)
        // Cancelled in the middle: the receiver drops the part it has.
        val id = pair.a.courier.queueFile(pair.a.write("kesken.bin", bytes(4 * Wire.CHUNK_SIZE)))!!
        var pieces = 0
        val gate = java.util.concurrent.CountDownLatch(1)
        pair.onTheWay = { _, message ->
            if (message is Message.Piece && ++pieces == 2) gate.await(20, java.util.concurrent.TimeUnit.SECONDS)
            message
        }
        pair.connect()
        pair.waitUntil("the transfer is under way") { pieces >= 2 }
        pair.a.courier.cancel(id)
        gate.countDown()
        pair.waitUntil("the part is removed") { pair.b.partials().isEmpty() && pair.b.courier.status().incoming == 0 }
        assertTrue(pair.b.received().isEmpty())
        assertTrue(pair.a.courier.status().outgoing.isEmpty())
        assertTrue(pair.events.none { it.contains("delivered") || it.contains("arrived") })
    }

    @Test
    fun aFileChangedAfterItWasQueuedArrivesInItsNewFormAndNeverAsAMix() = Pair2().use { pair ->
        val source = pair.a.write("muuttuva.bin", bytes(3 * Wire.CHUNK_SIZE, seed = 1))
        pair.a.courier.queueFile(source)
        pair.waitUntil("the file has been read") { pair.a.courier.status().outgoing.single().state == SendState.WAITING }
        val newer = bytes(3 * Wire.CHUNK_SIZE + 5, seed = 2)
        Files.write(source, newer)
        Files.setLastModifiedTime(source, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5_000))
        pair.connect()
        pair.waitUntil("the file has arrived", 20_000) { "A delivered muuttuva.bin" in pair.events }
        assertEquals(listOf("muuttuva.bin"), pair.b.received())
        assertTrue(content(pair.b.inbox.resolve("muuttuva.bin")).contentEquals(newer))
        assertTrue(pair.b.partials().isEmpty())
    }

    @Test
    fun aFileThatWasDeletedBeforeItCouldGoIsReportedAndCanBeRemoved() = Pair2().use { pair ->
        val source = pair.a.write("poistuva.txt", bytes(1000))
        val id = pair.a.courier.queueFile(source)!!
        pair.waitUntil("the file has been read") { pair.a.courier.status().outgoing.single().state == SendState.WAITING }
        Files.delete(source)
        pair.connect()
        pair.waitUntil("the problem is shown") { pair.a.courier.status().outgoing.single().problem == SendProblem.SOURCE_GONE }
        pair.waitUntil("the receiver is done with it") { pair.b.courier.status().incoming == 0 }
        assertTrue(pair.b.received().isEmpty())
        assertTrue(pair.b.partials().isEmpty())
        assertFalse(pair.a.courier.status().busy)
        pair.a.courier.cancel(id)
        assertTrue(pair.a.courier.status().outgoing.isEmpty())
    }

    @Test
    fun aNameFromTheOtherDeviceCannotPointOutsideTheFolder() = Pair2().use { pair ->
        pair.connect()
        val data = "sisalto".toByteArray()
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val parcel = "0123456789abcdef0123456789abcdef"
        // A made-up sender: offers a file under a hostile name and serves its content.
        val replies = Collections.synchronizedList(ArrayList<Message>())
        val port = object : SessionPort {
            override val peerFeatures = Wire.OWN_FEATURES
            override val isClosed = false

            override fun send(message: Message) {
                replies += message
                if (message is Message.Fetch) {
                    val piece = Message.Piece(message.id, Message.Piece.OK, data.copyOfRange(message.offset.toInt(), message.offset.toInt() + message.length))
                    Thread { pair.b.courier.received(this, piece) }.start()
                }
            }
        }
        pair.disconnect()
        pair.b.courier.sessionStarted(port)
        pair.b.courier.received(port, Message.Offer(parcel, "../../../ulos/..\\paha.txt", data.size.toLong(), 0, hash))
        pair.waitUntil("the file is saved") { replies.any { it is Message.Receipt } }
        assertEquals(Message.Receipt(parcel, Message.Receipt.DELIVERED), replies.last { it is Message.Receipt })
        val saved = pair.b.received().single()
        assertFalse(saved.contains('/') || saved.contains('\\'))
        assertEquals("sisalto", String(content(pair.b.inbox.resolve(saved))))
        assertFalse(Files.exists(pair.b.inbox.parent.resolve("ulos")))

        // Offers that are not well-formed are refused without touching the disk.
        replies.clear()
        pair.b.courier.received(port, Message.Offer("../x", "a.txt", 1, 0, hash))
        pair.b.courier.received(port, Message.Offer("fedcba9876543210fedcba9876543210", "a.txt", -5, 0, hash))
        pair.waitUntil("both are refused") { replies.count { it is Message.Receipt && it.status == Message.Receipt.FAILED } == 2 }
        assertEquals(1, pair.b.received().size)
        pair.b.courier.sessionEnded(port)
    }

    @Test
    fun receivedFilesGoToTheChosenFolderButNeverIntoTheSharedFolder() = Pair2().use { pair ->
        Files.createDirectories(pair.b.shared.resolve("ali"))
        assertEquals(DestinationResult.INSIDE_SHARED_FOLDER, pair.b.courier.setDestination(pair.b.shared))
        assertEquals(DestinationResult.INSIDE_SHARED_FOLDER, pair.b.courier.setDestination(pair.b.shared.resolve("ali")))
        assertEquals(pair.b.inbox, pair.b.courier.destination())
        val chosen = pair.b.inbox.resolveSibling("valittu")
        assertEquals(DestinationResult.OK, pair.b.courier.setDestination(chosen))
        assertFalse(Files.exists(chosen.resolve(Courier.TMP_DIR)), "trying the folder leaves nothing behind")
        pair.b.restart()
        assertEquals(chosen, pair.b.courier.destination())
        pair.connect()
        pair.a.courier.queueFile(pair.a.write("minne.txt", "tanne".toByteArray()))
        pair.waitUntil("the file has arrived") { "A delivered minne.txt" in pair.events }
        assertEquals("tanne", String(content(chosen.resolve("minne.txt"))))
        assertTrue(pair.b.received().isEmpty())
    }

    @Test
    fun nothingIsSavedIntoTheSharedFolderEvenIfTheFolderForReceivedFilesIsInsideIt() {
        val base = Files.createTempDirectory("myfolder-send-shared")
        val shared = base.resolve("shared")
        // The default folder for received files lies inside the shared folder (a shared folder
        // chosen long ago can be the downloads folder).
        val courier = Courier(CourierConfig(stateDir = base.resolve("state/send"), defaultDestination = shared.resolve("Downloads"), sharedFolder = shared))
        val replies = Collections.synchronizedList(ArrayList<Message>())
        val port = object : SessionPort {
            override val peerFeatures = Wire.OWN_FEATURES
            override val isClosed = false

            override fun send(message: Message) {
                replies += message
            }
        }
        try {
            courier.sessionStarted(port)
            courier.received(port, Message.Offer("0123456789abcdef0123456789abcdef", "a.txt", 3, 0, "0f".repeat(32)))
            val deadline = System.currentTimeMillis() + 10_000 * TestEnv.slowness
            while (replies.none { it is Message.Receipt } && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertEquals(listOf<Message>(Message.Receipt("0123456789abcdef0123456789abcdef", Message.Receipt.NO_FOLDER)), replies.toList())
            assertFalse(Files.exists(shared), "nothing was created in the shared folder")
        } finally {
            courier.close()
            FileOps.deleteTree(base)
        }
    }

    @Test
    fun anAppThatCannotReceiveYetIsNotSentAnythingAndTheFileWaits() = Pair2(featuresOfB = Wire.FEATURES_PEER_STATE).use { pair ->
        var sent = 0
        pair.onTheWay = { from, message ->
            if (from == "A") sent++
            message
        }
        pair.a.courier.queueFile(pair.a.write("odottaa.txt", "x".toByteArray()))
        pair.connect()
        pair.waitUntil("the file has been read") { pair.a.courier.status().outgoing.single().state == SendState.WAITING }
        Thread.sleep(200)
        assertEquals(0, sent, "an older app would end the connection on a message it does not know")
        val status = pair.a.courier.status()
        assertTrue(status.peerTooOld)
        assertFalse(status.busy)
        assertEquals(1, status.outgoing.size)
    }

    @Test
    fun unpairingEmptiesTheQueue() = Pair2().use { pair ->
        val id = pair.b.courier.queueStream("vanhalle.txt", 0, ByteArrayInputStream("x".toByteArray()))
        pair.a.courier.queueFile(pair.a.write("toinen.txt", "y".toByteArray()))
        pair.b.courier.clear()
        pair.a.courier.clear()
        assertTrue(pair.b.courier.status().outgoing.isEmpty())
        assertFalse(Files.exists(pair.b.state.resolve("send").resolve("outbox").resolve(id)))
        pair.connect()
        Thread.sleep(200)
        assertTrue(pair.a.received().isEmpty() && pair.b.received().isEmpty())
        pair.a.restart()
        assertTrue(pair.a.courier.status().outgoing.isEmpty())
    }

    @Test
    fun emptyFilesFoldersAndTheAppsOwnDataAreHandledSensibly() = Pair2().use { pair ->
        pair.connect()
        pair.a.courier.queueFile(pair.a.write("tyhja.txt", ByteArray(0)))
        pair.waitUntil("the empty file has arrived") { "A delivered tyhja.txt" in pair.events }
        assertEquals(0L, Files.size(pair.b.inbox.resolve("tyhja.txt")))
        // A folder is not a file to send, and the app's own data is never sent.
        assertNull(pair.a.courier.queueFile(pair.a.files))
        assertNull(pair.a.courier.queueFile(pair.a.files.resolve("ei-ole.txt")))
        Files.write(pair.a.state.resolve("salainen.key"), "avain".toByteArray())
        assertNull(pair.a.courier.queueFile(pair.a.state.resolve("salainen.key")))
        // The same file asked twice in a row is one item.
        val source = pair.a.write("kahdesti.bin", bytes(10))
        pair.disconnect()
        assertEquals(pair.a.courier.queueFile(source), pair.a.courier.queueFile(source))
        assertEquals(1, pair.a.courier.status().outgoing.size)
    }

    @Test
    fun manyFilesInBothDirectionsAllArriveOnce() = Pair2().use { pair ->
        pair.connect()
        val expectedAtB = HashMap<String, ByteArray>()
        val expectedAtA = HashMap<String, ByteArray>()
        for (i in 1..12) {
            val toB = bytes(1000 * i + i, seed = i)
            expectedAtB["a$i.bin"] = toB
            pair.a.courier.queueFile(pair.a.write("a$i.bin", toB))
            val toA = bytes(700 * i + 3, seed = 100 + i)
            expectedAtA["b$i.bin"] = toA
            pair.b.courier.queueStream("b$i.bin", 0, ByteArrayInputStream(toA))
        }
        pair.waitUntil("everything has arrived", 30_000) {
            pair.a.courier.status().outgoing.isEmpty() && pair.b.courier.status().outgoing.isEmpty()
        }
        assertEquals(expectedAtB.keys.sorted(), pair.b.received())
        assertEquals(expectedAtA.keys.sorted(), pair.a.received())
        for ((name, data) in expectedAtB) assertTrue(content(pair.b.inbox.resolve(name)).contentEquals(data), name)
        for ((name, data) in expectedAtA) assertTrue(content(pair.a.inbox.resolve(name)).contentEquals(data), name)
        pair.waitUntil("both are at rest") { !pair.a.courier.status().busy && !pair.b.courier.status().busy }
    }
}
