package io.github.joonaduuniagentti.myfolder.core.net

import io.github.joonaduuniagentti.myfolder.core.crypto.Identity
import io.github.joonaduuniagentti.myfolder.core.crypto.Pairing
import io.github.joonaduuniagentti.myfolder.core.crypto.PeerStore
import io.github.joonaduuniagentti.myfolder.core.proto.Link
import io.github.joonaduuniagentti.myfolder.core.sync.EngineConfig
import io.github.joonaduuniagentti.myfolder.core.sync.SyncEngine
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecureLinkTest {
    /** Opens a TLS connection over loopback and hands both ends to the test. */
    private fun <T> withLinks(phone: Identity, computer: Identity, block: (phoneLink: Link, computerLink: Link) -> T): T {
        SecureLink.listen(0).use { server ->
            val accepted = CompletableFuture<Link>()
            thread(isDaemon = true) {
                try {
                    accepted.complete(SecureLink.accept(phone, server.accept()))
                } catch (e: Exception) {
                    accepted.completeExceptionally(e)
                }
            }
            val computerLink = SecureLink.connect(computer, "127.0.0.1", server.localPort)
            val phoneLink = accepted.get(10, TimeUnit.SECONDS)
            try {
                return block(phoneLink, computerLink)
            } finally {
                phoneLink.close()
                computerLink.close()
            }
        }
    }

    /** Runs the server side of the first exchange on another thread while [client] runs here. */
    private fun <T> handshake(server: () -> PeerInfo, client: () -> T): Pair<Result<PeerInfo>, Result<T>> {
        val serverResult = CompletableFuture<Result<PeerInfo>>()
        thread(isDaemon = true) { serverResult.complete(runCatching(server)) }
        val clientResult = runCatching(client)
        return serverResult.get(10, TimeUnit.SECONDS) to clientResult
    }

    @Test
    fun identityIsStableAcrossRestartsAndUniquePerDevice() {
        val dir = Files.createTempDirectory("myfolder-id")
        val file = dir.resolve("private").resolve("identity.p12")
        val first = Identity.loadOrCreate(file)
        val again = Identity.loadOrCreate(file)
        assertEquals(first.fingerprint, again.fingerprint)
        assertEquals(64, first.fingerprint.length)
        assertNotEquals(first.fingerprint, Identity.generate().fingerprint)
        first.certificate.verify(first.certificate.publicKey) // the self-signature is valid
        dir.toFile().deleteRecursively()
    }

    @Test
    fun bothSidesSeeEachOthersCertificateOverTls() {
        val phone = Identity.generate()
        val computer = Identity.generate()
        withLinks(phone, computer) { phoneLink, computerLink ->
            assertEquals(computer.fingerprint, phoneLink.peerFingerprint)
            assertEquals(phone.fingerprint, computerLink.peerFingerprint)
            assertEquals(phone.fingerprint, phoneLink.ownFingerprint)
        }
    }

    @Test
    fun pairingWithTheSameSecretSucceedsAndPinsBothSides() {
        val phone = Identity.generate()
        val computer = Identity.generate()
        val secret = Pairing.newSecret()
        withLinks(phone, computer) { phoneLink, computerLink ->
            val (server, client) = handshake(
                server = { Auth.server(phoneLink, "Phone", "actor-p", pinned = null, pairingSecret = Pairing.formatSecret(secret).lowercase()) },
                client = { Auth.client(computerLink, "Computer", "actor-c", pinned = null, pairingSecret = secret) },
            )
            val phoneView = server.getOrThrow()
            val computerView = client.getOrThrow()
            assertTrue(phoneView.pairedNow && computerView.pairedNow)
            assertEquals("Computer", phoneView.deviceName)
            assertEquals("Phone", computerView.deviceName)
            assertEquals(computer.fingerprint, phoneView.fingerprint)
            assertEquals(phone.fingerprint, computerView.fingerprint)
        }
    }

    @Test
    fun pairingWithAWrongSecretFailsOnBothSides() {
        withLinks(Identity.generate(), Identity.generate()) { phoneLink, computerLink ->
            val (server, client) = handshake(
                server = { Auth.server(phoneLink, "Phone", "p", null, Pairing.newSecret()) },
                client = { Auth.client(computerLink, "Computer", "c", null, Pairing.newSecret()) },
            )
            assertEquals(AuthFailure.PAIRING_FAILED, (server.exceptionOrNull() as AuthException).failure)
            assertEquals(AuthFailure.PAIRING_FAILED, (client.exceptionOrNull() as AuthException).failure)
        }
    }

    @Test
    fun pairingIsRefusedWhenThePhoneHasNotOpenedIt() {
        withLinks(Identity.generate(), Identity.generate()) { phoneLink, computerLink ->
            val (server, client) = handshake(
                server = { Auth.server(phoneLink, "Phone", "p", pinned = "f".repeat(64), pairingSecret = null) },
                client = { Auth.client(computerLink, "Computer", "c", null, Pairing.newSecret()) },
            )
            assertEquals(AuthFailure.PAIRING_FAILED, (server.exceptionOrNull() as AuthException).failure)
            assertTrue(client.isFailure)
        }
    }

    @Test
    fun pairedDevicesConnectWithoutASecret() {
        val phone = Identity.generate()
        val computer = Identity.generate()
        withLinks(phone, computer) { phoneLink, computerLink ->
            val (server, client) = handshake(
                server = { Auth.server(phoneLink, "Phone", "p", pinned = computer.fingerprint, pairingSecret = null) },
                client = { Auth.client(computerLink, "Computer", "c", pinned = phone.fingerprint, pairingSecret = null) },
            )
            assertFalse(server.getOrThrow().pairedNow)
            assertEquals("Phone", client.getOrThrow().deviceName)
        }
    }

    @Test
    fun aStrangerIsTurnedAwayByThePhone() {
        val phone = Identity.generate()
        val paired = Identity.generate()
        val stranger = Identity.generate()
        withLinks(phone, stranger) { phoneLink, strangerLink ->
            val (server, client) = handshake(
                server = { Auth.server(phoneLink, "Phone", "p", pinned = paired.fingerprint, pairingSecret = null) },
                // The stranger even knows the phone's fingerprint; it still lacks the paired key.
                client = { Auth.client(strangerLink, "Stranger", "s", pinned = phone.fingerprint, pairingSecret = null) },
            )
            assertEquals(AuthFailure.WRONG_DEVICE, (server.exceptionOrNull() as AuthException).failure)
            assertEquals(AuthFailure.WRONG_DEVICE, (client.exceptionOrNull() as AuthException).failure)
        }
    }

    @Test
    fun theComputerRefusesAnImpostorPhone() {
        val realPhone = Identity.generate()
        val impostor = Identity.generate()
        val computer = Identity.generate()
        withLinks(impostor, computer) { _, computerLink ->
            val failure = assertFailsWith<AuthException> {
                Auth.client(computerLink, "Computer", "c", pinned = realPhone.fingerprint, pairingSecret = null)
            }
            assertEquals(AuthFailure.WRONG_DEVICE, failure.failure)
        }
    }

    @Test
    fun publicAddressesAreNeverDialled() {
        val failure = assertFailsWith<IOException> { SecureLink.connect(Identity.generate(), "8.8.8.8", 443, timeoutMs = 200) }
        assertTrue(failure.message!!.contains("not a private address"), failure.message)
        assertFailsWith<IOException> { SecureLink.connect(Identity.generate(), "example.com", 443, timeoutMs = 200) }
    }

    @Test
    fun secretsAreWellFormedAndPeerStorePersists() {
        val secret = Pairing.newSecret()
        assertEquals(26, secret.length)
        assertTrue(Pairing.isValidSecret(Pairing.formatSecret(secret)))
        assertFalse(Pairing.isValidSecret("ABC"))
        assertNotEquals(secret, Pairing.newSecret())

        val dir = Files.createTempDirectory("myfolder-peer")
        val file = dir.resolve("peer.properties")
        val store = PeerStore(file)
        assertFalse(store.isPaired)
        store.pair("a".repeat(64), "Puhelin")
        assertEquals("a".repeat(64), PeerStore(file).fingerprint)
        assertEquals("Puhelin", PeerStore(file).name)
        store.unpair()
        assertNull(PeerStore(file).fingerprint)
        dir.toFile().deleteRecursively()
    }

    @Test
    fun filesSyncOverTheRealEncryptedConnection() {
        val base = Files.createTempDirectory("myfolder-tls")
        val phone = Identity.generate()
        val computer = Identity.generate()
        fun engine(name: String): Pair<SyncEngine, Path> {
            val root = base.resolve(name).resolve("shared")
            return SyncEngine(EngineConfig(root, base.resolve(name).resolve("state"), name, windowsNames = false, settleMs = 0, retryMs = 100)) to root
        }
        val (phoneEngine, phoneRoot) = engine("puhelin")
        val (computerEngine, computerRoot) = engine("tietokone")
        try {
            Files.write(phoneRoot.resolve("photo.jpg"), ByteArray(300_000) { (it * 7).toByte() })
            Files.createDirectories(computerRoot.resolve("docs"))
            Files.write(computerRoot.resolve("docs").resolve("note.txt"), "from the computer".toByteArray())
            withLinks(phone, computer) { phoneLink, computerLink ->
                val (server, client) = handshake(
                    server = { Auth.server(phoneLink, "Phone", phoneEngine.actorId, computer.fingerprint, null) },
                    client = { Auth.client(computerLink, "Computer", computerEngine.actorId, phone.fingerprint, null) },
                )
                server.getOrThrow()
                client.getOrThrow()
                thread(isDaemon = true) { phoneEngine.runSession(phoneLink, "Computer") }
                thread(isDaemon = true) { computerEngine.runSession(computerLink, "Phone") }
                val deadline = System.currentTimeMillis() + 20_000
                while (System.currentTimeMillis() < deadline &&
                    !(Files.exists(computerRoot.resolve("photo.jpg")) && Files.exists(phoneRoot.resolve("docs").resolve("note.txt")))
                ) Thread.sleep(20)
                assertEquals(300_000L, Files.size(computerRoot.resolve("photo.jpg")))
                assertEquals("from the computer", String(Files.readAllBytes(phoneRoot.resolve("docs").resolve("note.txt"))))
            }
        } finally {
            phoneEngine.close()
            computerEngine.close()
            base.toFile().deleteRecursively()
        }
    }
}
