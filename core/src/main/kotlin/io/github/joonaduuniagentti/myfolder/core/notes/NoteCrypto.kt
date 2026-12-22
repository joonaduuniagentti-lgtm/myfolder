package io.github.joonaduuniagentti.myfolder.core.notes

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** The key of one locked note, made from its password. Kept in memory only while the note is open. */
class NoteKey internal constructor(internal val key: SecretKeySpec, internal val header: String)

/**
 * Locks the text of a note with a password: AES-256-GCM with a key made from the password by
 * PBKDF2 (HMAC-SHA256, [ITERATIONS] rounds, a salt of its own for every note). There is no
 * second way in: without the password the text cannot be read by anyone.
 */
internal object NoteCrypto {
    private const val NAME = "pbkdf2-sha256-aes256gcm"
    const val ITERATIONS = 600_000
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun newKey(password: String, iterations: Int = ITERATIONS): NoteKey {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        return NoteKey(derive(password, salt, iterations), "$NAME $iterations ${Base64.getEncoder().encodeToString(salt)}")
    }

    /** The key for a note whose file says [header], or null if this version does not know that way of locking. */
    fun keyFor(password: String, header: String): NoteKey? {
        val parts = header.split(' ')
        if (parts.size != 3 || parts[0] != NAME) return null
        val iterations = parts[1].toIntOrNull()?.takeIf { it in 1..10_000_000 } ?: return null
        val salt = try {
            Base64.getDecoder().decode(parts[2])
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (salt.isEmpty()) return null
        return NoteKey(derive(password, salt, iterations), header)
    }

    private fun derive(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        // Written out in plain letters first, because systems differ in how they turn other
        // letters (ä, ö) into bytes, and the phone and the computer must get the same key.
        val same = Normalizer.normalize(password, Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)
        val letters = Base64.getEncoder().encodeToString(same).toCharArray()
        val spec = PBEKeySpec(letters, salt, iterations, 256)
        try {
            return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    fun encrypt(text: String, key: NoteKey): String {
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key.key, GCMParameterSpec(TAG_BITS, iv))
        val sealed = iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(sealed).chunked(76).joinToString("\n")
    }

    /** The text, or null if the password was wrong or the file is damaged. */
    fun decrypt(body: String, key: NoteKey): String? = try {
        val sealed = Base64.getDecoder().decode(body.filterNot { it.isWhitespace() })
        if (sealed.size < IV_BYTES + TAG_BITS / 8) {
            null
        } else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key.key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES), Charsets.UTF_8)
        }
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
