package io.github.joonaduuniagentti.myfolder.core.app

import io.github.joonaduuniagentti.myfolder.core.sync.EngineConfig
import io.github.joonaduuniagentti.myfolder.core.crypto.Identity
import io.github.joonaduuniagentti.myfolder.core.net.Auth
import io.github.joonaduuniagentti.myfolder.core.net.SecureLink
import io.github.joonaduuniagentti.myfolder.core.proto.Link
import io.github.joonaduuniagentti.myfolder.core.proto.Message
import io.github.joonaduuniagentti.myfolder.core.sync.Entry
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The phone and the computer as the apps run them, on loopback: pairing, reconnecting, refusing strangers. */
class NodeTest {
    private val base: Path = Files.createTempDirectory("myfolder-node")

    private fun fast(config: EngineConfig) = EngineConfig(
        config.root, config.stateDir, config.deviceLabel, windowsNames = false, settleMs = 0, retryMs = 100,
    )

    private fun phone(name: String = "phone") = PhoneNode(
        NodeConfig(base.resolve(name).resolve("shared"), base.resolve(name).resolve("state"), "Test Phone", "puhelin", port = 0, engine = ::fast),
    )

    private fun computer(port: Int, name: String = "computer") = ComputerNode(
        NodeConfig(base.resolve(name).resolve("shared"), base.resolve(name).resolve("state"), "Test Computer", "tietokone", port = port, engine = ::fast),
        candidates = { listOf("127.0.0.1") },
        minRetryMs = 50,
        maxRetryMs = 200,
    )

    private fun waitFor(what: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs * io.github.joonaduuniagentti.myfolder.core.TestEnv.slowness
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting for: $what")
    }

    private fun shared(name: String, file: String): Path = base.resolve(name).resolve("shared").resolve(file)

    @Test
    fun pairThenSyncThenReconnectAfterRestartWithoutPairingAgain() {
        var phone = phone()
        phone.start()
        var computer = computer(phone.localPort)
        try {
            computer.start()
            assertEquals(LinkState.NOT_PAIRED, computer.linkState)
            assertEquals(LinkState.NOT_PAIRED, phone.linkState)

            // The computer shows the secret; the user reads it into the phone.
            val secret = computer.beginPairing()
            phone.beginPairing(secret)
            waitFor("pairing") { phone.linkState == LinkState.CONNECTED && computer.linkState == LinkState.CONNECTED }
            assertEquals(computer.identity.fingerprint, phone.peers.fingerprint)
            assertEquals(phone.identity.fingerprint, computer.peers.fingerprint)
            assertEquals("Test Computer", phone.peers.name)
            assertFalse(phone.isPairingOpen)

            Files.write(shared("phone", "photo.jpg"), "taken on the phone".toByteArray())
            phone.engine.requestScan()
            waitFor("file on computer") { Files.exists(shared("computer", "photo.jpg")) }

            // Both apps restart (the phone gets a new port here because the test uses port 0).
            computer.close()
            phone.close()
            phone = phone()
            phone.start()
            computer = computer(phone.localPort)
            assertEquals(LinkState.WAITING, computer.linkState)
            Files.write(shared("computer", "reply.txt"), "written while apart".toByteArray())
            computer.start()
            waitFor("reconnect") { computer.linkState == LinkState.CONNECTED }
            waitFor("file on phone") { Files.exists(shared("phone", "reply.txt")) }
            assertEquals("written while apart", String(Files.readAllBytes(shared("phone", "reply.txt"))))
        } finally {
            computer.close()
            phone.close()
        }
    }

    /** Nobody asks for anything here: the tasks have to travel by themselves, also over a restart. */
    @Test
    fun tasksTravelByThemselves() {
        val phone = phone()
        phone.tasks.addTask(null, "puhelimesta") // before the folder has even been looked at
        phone.start()
        var computer = computer(phone.localPort)
        fun texts(node: Node) = node.tasks.board.lists.flatMap { it.tasks }.map { it.text }.toSet()
        try {
            computer.start()
            phone.beginPairing(computer.beginPairing())
            waitFor("the phone's task on the computer") { texts(computer) == setOf("puhelimesta") }
            computer.tasks.addTask(null, "koneelta")
            waitFor("the computer's task on the phone") { texts(phone).size == 2 }
            computer.close()
            phone.tasks.addTask(null, "sillä välin")
            computer = computer(phone.localPort)
            assertEquals(2, texts(computer).size)
            computer.start()
            waitFor("the third task on the computer") { texts(computer).size == 3 }
        } finally {
            computer.close()
            phone.close()
        }
    }

    @Test
    fun aSingleFileIsSentEachWayOverTheRealConnectionAndUnpairingEmptiesTheQueue() {
        val phone = phone()
        phone.start()
        val computer = computer(phone.localPort)
        try {
            computer.start()
            phone.beginPairing(computer.beginPairing())
            waitFor("pairing") { phone.linkState == LinkState.CONNECTED && computer.linkState == LinkState.CONNECTED }

            // Computer to phone: the file is sent from where it lies and stays there.
            val document = base.resolve("document.pdf")
            Files.write(document, ByteArray(3_000_000) { (it % 250).toByte() })
            computer.courier.queueFile(document)
            val onPhone = base.resolve("phone").resolve("received").resolve("document.pdf")
            waitFor("file on the phone") { computer.courier.status().outgoing.isEmpty() && Files.exists(onPhone) }
            assertTrue(Files.readAllBytes(onPhone).contentEquals(Files.readAllBytes(document)))
            assertTrue(Files.exists(document))

            // Phone to computer: a copy is queued, as when something is shared from another app.
            phone.courier.queueStream("note.txt", 0, "from the phone".toByteArray().inputStream())
            val onComputer = base.resolve("computer").resolve("received").resolve("note.txt")
            waitFor("file on the computer") { phone.courier.status().outgoing.isEmpty() && Files.exists(onComputer) }
            assertEquals("from the phone", String(Files.readAllBytes(onComputer)))

            // Nothing sent this way ends up in the shared folders, and syncing goes on as before.
            assertFalse(Files.exists(shared("phone", "document.pdf")) || Files.exists(shared("computer", "note.txt")))
            Files.write(shared("computer", "synced.txt"), "still syncing".toByteArray())
            computer.engine.requestScan()
            waitFor("sync still works") { Files.exists(shared("phone", "synced.txt")) }

            // A file queued for a device that is then forgotten is not kept for the next one.
            computer.unpair()
            Files.write(document, "changed".toByteArray())
            waitFor("phone notices") { phone.linkState != LinkState.CONNECTED }
            phone.courier.queueStream("late.txt", 0, "too late".toByteArray().inputStream())
            phone.unpair()
            assertTrue(phone.courier.status().outgoing.isEmpty())
        } finally {
            computer.close()
            phone.close()
        }
    }

    @Test
    fun wrongPairingCodeDoesNotPair() {
        val phone = phone()
        phone.start()
        val computer = computer(phone.localPort)
        try {
            computer.start()
            computer.beginPairing()
            phone.beginPairing("ABCDEFGHJKLMNPQRSTUVWXYZ23") // not the code the computer shows
            // Five wrong attempts close pairing on the phone.
            waitFor("pairing closed after wrong attempts") { !phone.isPairingOpen }
            assertFalse(phone.peers.isPaired)
            assertFalse(computer.peers.isPaired)
            assertEquals(LinkState.NOT_PAIRED, phone.linkState)
        } finally {
            computer.close()
            phone.close()
        }
    }

    @Test
    fun anotherComputerCannotConnectToAPairedPhone() {
        val phone = phone()
        phone.start()
        val computer = computer(phone.localPort)
        val stranger = computer(phone.localPort, name = "stranger")
        try {
            computer.start()
            phone.beginPairing(computer.beginPairing())
            waitFor("pairing") { computer.linkState == LinkState.CONNECTED }

            // The stranger tries to pair without the phone having opened pairing.
            stranger.start()
            stranger.beginPairing()
            Thread.sleep(600)
            assertFalse(stranger.peers.isPaired)
            assertEquals(computer.identity.fingerprint, phone.peers.fingerprint)
            assertEquals(LinkState.CONNECTED, computer.linkState, "the real computer stays connected")

            Files.write(shared("phone", "secret.txt"), "private".toByteArray())
            phone.engine.requestScan()
            waitFor("file on the paired computer") { Files.exists(shared("computer", "secret.txt")) }
            assertFalse(Files.exists(shared("stranger", "secret.txt")))
        } finally {
            stranger.close()
            computer.close()
            phone.close()
        }
    }

    @Test
    fun unpairingStopsTheSync() {
        val phone = phone()
        phone.start()
        val computer = computer(phone.localPort)
        try {
            computer.start()
            phone.beginPairing(computer.beginPairing())
            waitFor("pairing") { computer.linkState == LinkState.CONNECTED && phone.linkState == LinkState.CONNECTED }
            phone.unpair()
            waitFor("refused") { computer.linkState == LinkState.REFUSED || computer.linkState == LinkState.WAITING }
            Files.write(shared("phone", "after.txt"), "after unpairing".toByteArray())
            phone.engine.scan()
            Thread.sleep(500)
            assertFalse(Files.exists(shared("computer", "after.txt")))
            assertTrue(computer.linkState != LinkState.CONNECTED)
        } finally {
            computer.close()
            phone.close()
        }
    }

    @Test
    fun strangersCannotExhaustThePhoneBeforeProvingWhoTheyAre() {
        val phone = phone()
        phone.start()
        val computer = computer(phone.localPort)
        val idle = ArrayList<Link>()
        try {
            // A stranger opens with a message far larger than a greeting: cut off at once, not read into memory.
            val big = SecureLink.connect(Identity.generate(), "127.0.0.1", phone.localPort)
            val entries = (1..400).map { Entry("file-$it.bin", false, false, 1, 1, "ab".repeat(32), mapOf("x" to 1L)) }
            val started = System.currentTimeMillis()
            try {
                big.send(Message.Index(full = true, last = true, entries = entries))
                big.receive()
                throw AssertionError("the phone answered an oversized first message")
            } catch (_: IOException) {
                // expected: the phone hung up
            } finally {
                big.close()
            }
            assertTrue(System.currentTimeMillis() - started < 5_000, "the phone must hang up promptly")

            // Strangers who connect and then say nothing only ever hold a few slots, and only briefly.
            repeat(12) {
                try {
                    idle += SecureLink.connect(Identity.generate(), "127.0.0.1", phone.localPort)
                } catch (_: IOException) {
                    // turned away at the door, which is fine
                }
            }
            idle.forEach { it.close() }

            // The real computer still gets through.
            computer.start()
            phone.beginPairing(computer.beginPairing())
            waitFor("pairing after the strangers", timeoutMs = 30_000) {
                phone.linkState == LinkState.CONNECTED && computer.linkState == LinkState.CONNECTED
            }
        } finally {
            idle.forEach { it.close() }
            computer.close()
            phone.close()
        }
    }

    @Test
    fun aNewConnectionReplacingAnOldOneLeavesThePhoneConnected() {
        val phone = phone()
        phone.start()
        val computer = computer(phone.localPort)
        val links = ArrayList<Link>()
        try {
            computer.start()
            phone.beginPairing(computer.beginPairing())
            waitFor("pairing") { phone.linkState == LinkState.CONNECTED && computer.linkState == LinkState.CONNECTED }
            val identity = computer.identity
            computer.close()
            waitFor("phone notices") { phone.linkState == LinkState.WAITING }

            // The computer comes back twice in a row, the second time before the phone has
            // given up on the first connection (as after a short Wi-Fi drop).
            fun dial(): Link {
                val link = SecureLink.connect(identity, "127.0.0.1", phone.localPort)
                Auth.client(link, "Test Computer", "actor", phone.identity.fingerprint, null)
                return link.also { links += it }
            }
            dial()
            waitFor("first connection") { phone.linkState == LinkState.CONNECTED }
            dial()
            Thread.sleep(1_000) // the first connection is shut down by the second during this time
            assertEquals(LinkState.CONNECTED, phone.linkState)
        } finally {
            links.forEach { it.close() }
            computer.close()
            phone.close()
        }
    }
}

class ActivityLogTest {
    @Test
    fun linesCanBeRemovedOneByOneOrAllAtOnce() {
        val zone = java.time.ZoneId.of("Europe/Helsinki")
        val log = ActivityLog(max = 3, zone = { zone })
        val at = java.time.ZonedDateTime.of(2026, 12, 21, 14, 32, 5, 0, zone).toInstant().toEpochMilli()
        log.add("Vastaanotettu: a.jpg", at)
        log.add("Vastaanotettu: a.jpg", at) // the same words twice are still two lines
        log.add("Lähetetty: b.txt", at)
        assertEquals(listOf("14:32:05  Lähetetty: b.txt", "14:32:05  Vastaanotettu: a.jpg", "14:32:05  Vastaanotettu: a.jpg"), log.lines())

        val twin = log.entries()[1]
        log.remove(twin.id)
        assertEquals(listOf("14:32:05  Lähetetty: b.txt", "14:32:05  Vastaanotettu: a.jpg"), log.lines())
        log.remove(twin.id) // already gone: nothing happens
        assertEquals(2, log.entries().size)

        log.add("c", at)
        log.add("d", at)
        assertEquals(3, log.entries().size, "the oldest lines go when the list is full")
        assertEquals("14:32:05  d", log.lines().first())

        log.clear()
        assertTrue(log.entries().isEmpty())
        log.add("e", at)
        assertEquals(listOf("14:32:05  e"), log.lines())
    }
}
