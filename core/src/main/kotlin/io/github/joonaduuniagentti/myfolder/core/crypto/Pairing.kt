package io.github.joonaduuniagentti.myfolder.core.crypto

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Properties
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pairing: the computer shows a one-time secret (as a QR code and as text),
 * the phone reads it, and each side proves over the TLS connection that it
 * knows the secret. The proof is bound to both certificates, so a device in
 * the middle, which would have to use its own certificates, cannot produce it.
 */
object Pairing {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val SECRET_LENGTH = 26

    /** A new 26-character secret from an alphabet without look-alike characters (130 bits). */
    fun newSecret(): String {
        val random = SecureRandom()
        return buildString { repeat(SECRET_LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }
    }

    /** Removes spaces and dashes and uppercases, so a hand-typed secret matches the shown one. */
    fun normalizeSecret(text: String): String =
        text.uppercase().filter { it in ALPHABET }

    fun isValidSecret(text: String): Boolean = normalizeSecret(text).length == SECRET_LENGTH

    /** "ABCDE-FGHJK-..." for showing the secret to a person. */
    fun formatSecret(secret: String): String = normalizeSecret(secret).chunked(5).joinToString("-")

    /**
     * The proof one side sends. [senderIsClient] makes the two directions
     * differ, so a proof cannot be reflected back to its sender.
     */
    fun proof(secret: String, senderIsClient: Boolean, clientFingerprint: String, serverFingerprint: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(normalizeSecret(secret).toByteArray(Charsets.US_ASCII), "HmacSHA256"))
        val role = if (senderIsClient) "client" else "server"
        return mac.doFinal("MyFolder pairing v1|$role|$clientFingerprint|$serverFingerprint".toByteArray(Charsets.US_ASCII))
    }

    fun proofMatches(expected: ByteArray, actual: ByteArray): Boolean = MessageDigest.isEqual(expected, actual)
}

/** The one paired device, remembered across restarts. */
class PeerStore(private val file: Path) {
    @Volatile
    var fingerprint: String? = null
        private set

    @Volatile
    var name: String? = null
        private set

    init {
        if (Files.exists(file)) {
            // A file that cannot be read right now is an error for the app to report, not a
            // reason to act as if the devices had never been paired.
            val bytes = AtomicFile.readWithRetries(file)
            try {
                val properties = Properties()
                properties.load(java.io.ByteArrayInputStream(bytes))
                fingerprint = properties.getProperty("fingerprint")?.takeIf { it.length == 64 }
                name = properties.getProperty("name")
            } catch (_: Exception) {
                // Damaged content: behave as unpaired.
            }
        }
    }

    val isPaired: Boolean get() = fingerprint != null

    @Synchronized
    fun pair(peerFingerprint: String, peerName: String) {
        val properties = Properties()
        properties.setProperty("fingerprint", peerFingerprint)
        properties.setProperty("name", peerName)
        val bytes = java.io.ByteArrayOutputStream()
        properties.store(bytes, "MyFolder paired device")
        AtomicFile.write(file, bytes.toByteArray())
        fingerprint = peerFingerprint
        name = peerName
    }

    @Synchronized
    fun unpair() {
        Files.deleteIfExists(file)
        fingerprint = null
        name = null
    }
}
