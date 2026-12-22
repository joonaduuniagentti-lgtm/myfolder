package io.github.joonaduuniagentti.myfolder.core.crypto

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * This device's long-lived identity: an EC P-256 key and a self-signed
 * certificate. The SHA-256 of the certificate is the device's fingerprint,
 * which the other device pins when the two are paired.
 */
class Identity private constructor(
    private val privateKey: PrivateKey,
    val certificate: X509Certificate,
) {
    val fingerprint: String = fingerprintOf(certificate)

    /**
     * A TLS 1.3 context that presents this identity and accepts any peer
     * certificate. Accepting any certificate is deliberate: certificates are
     * self-signed, and the caller compares the peer's fingerprint with the
     * pinned one (or runs the pairing proof) before any data is exchanged.
     */
    fun sslContext(): SSLContext {
        val keyStore = KeyStore.getInstance("PKCS12")
        keyStore.load(null, null)
        keyStore.setKeyEntry(ALIAS, privateKey, PASSWORD, arrayOf(certificate))
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keyManagers.init(keyStore, PASSWORD)
        val context = SSLContext.getInstance("TLSv1.3")
        context.init(keyManagers.keyManagers, arrayOf(AcceptAnyCertificate), SecureRandom())
        return context
    }

    private fun save(file: Path) {
        val keyStore = KeyStore.getInstance("PKCS12")
        keyStore.load(null, null)
        keyStore.setKeyEntry(ALIAS, privateKey, PASSWORD, arrayOf(certificate))
        val bytes = ByteArrayOutputStream()
        keyStore.store(bytes, PASSWORD)
        AtomicFile.write(file, bytes.toByteArray())
    }

    private object AcceptAnyCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        private const val ALIAS = "myfolder"

        // The key file lives in the app's private data directory; this password
        // only satisfies the PKCS12 format and is not what protects the key.
        private val PASSWORD = "myfolder-identity".toCharArray()

        /** Loads the identity stored in [file], or creates and stores a new one. */
        fun loadOrCreate(file: Path): Identity {
            if (Files.exists(file)) {
                // A file that exists but cannot be read right now (locked by a virus scanner at
                // startup, say) must not be replaced: that would silently break the pairing.
                // Reading is retried, and if it still fails the app reports an error instead.
                val bytes = AtomicFile.readWithRetries(file)
                try {
                    val keyStore = KeyStore.getInstance("PKCS12")
                    keyStore.load(java.io.ByteArrayInputStream(bytes), PASSWORD)
                    val key = keyStore.getKey(ALIAS, PASSWORD) as? PrivateKey
                    val certificate = keyStore.getCertificate(ALIAS) as? X509Certificate
                    if (key != null && certificate != null) return Identity(key, certificate)
                } catch (_: Exception) {
                }
                // The content itself is damaged. It is kept aside and a new identity is made;
                // the devices then need to be paired again.
                try {
                    Files.move(file, file.resolveSibling(file.fileName.toString() + ".damaged"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                } catch (_: java.io.IOException) {
                }
            }
            return generate().also { it.save(file) }
        }

        /** Creates a new identity without storing it. */
        fun generate(): Identity {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            val keyPair = generator.generateKeyPair()
            return Identity(keyPair.private, selfSign(keyPair))
        }

        fun fingerprintOf(certificate: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }

        private fun selfSign(keyPair: KeyPair): X509Certificate {
            val serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE)
            val tbs = Der.tbsCertificate(serial, "MyFolder", keyPair.public.encoded)
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(keyPair.private)
                update(tbs)
                sign()
            }
            val der = Der.certificate(tbs, signature)
            return CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        }
    }
}

/**
 * Just enough DER to write one self-signed X.509 certificate with an ECDSA
 * P-256 key. Writing it by hand avoids a large crypto library dependency on
 * both platforms; the result is parsed back by the platform's own certificate
 * parser, which rejects anything malformed.
 */
object Der {
    private val OID_ECDSA_SHA256 = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)
    private val OID_COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03)

    fun tbsCertificate(serial: BigInteger, commonName: String, subjectPublicKeyInfo: ByteArray): ByteArray {
        val name = sequence(set(sequence(tlv(0x06, OID_COMMON_NAME), tlv(0x0C, commonName.toByteArray(Charsets.UTF_8)))))
        // The certificate is pinned by fingerprint, so its validity period is not what
        // grants trust. UTCTime covers years up to 2049.
        val validity = sequence(utcTime("200101000000Z"), utcTime("491231235959Z"))
        return sequence(
            tlv(0xA0, tlv(0x02, byteArrayOf(2))), // version 3
            tlv(0x02, serial.toByteArray()),
            signatureAlgorithm(),
            name,
            validity,
            name,
            subjectPublicKeyInfo,
        )
    }

    fun certificate(tbs: ByteArray, signature: ByteArray): ByteArray =
        sequence(tbs, signatureAlgorithm(), tlv(0x03, byteArrayOf(0) + signature))

    private fun signatureAlgorithm(): ByteArray = sequence(tlv(0x06, OID_ECDSA_SHA256))

    private fun utcTime(text: String): ByteArray = tlv(0x17, text.toByteArray(Charsets.US_ASCII))

    private fun sequence(vararg parts: ByteArray): ByteArray = tlv(0x30, concat(parts))

    private fun set(vararg parts: ByteArray): ByteArray = tlv(0x31, concat(parts))

    private fun concat(parts: Array<out ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return out.toByteArray()
    }

    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        val length = content.size
        when {
            length < 0x80 -> out.write(length)
            length < 0x100 -> {
                out.write(0x81)
                out.write(length)
            }
            else -> {
                out.write(0x82)
                out.write(length shr 8)
                out.write(length and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }
}

/** Replaces a small state file in one step, so a crash never leaves half of it behind. */
object AtomicFile {
    /**
     * Reads a state file that exists. A file that is briefly locked (a virus scanner at
     * sign-in) is tried again a few times before giving up with an error.
     */
    @Throws(java.io.IOException::class)
    fun readWithRetries(file: Path): ByteArray {
        var last: java.io.IOException? = null
        repeat(5) { attempt ->
            try {
                return Files.readAllBytes(file)
            } catch (e: java.io.IOException) {
                last = e
                Thread.sleep(300L * (attempt + 1))
            }
        }
        throw java.io.IOException("cannot read ${file.fileName}: ${last?.message}", last)
    }

    @Throws(java.io.IOException::class)
    fun write(file: Path, bytes: ByteArray) {
        val absolute = file.toAbsolutePath()
        Files.createDirectories(absolute.parent)
        val temp = absolute.resolveSibling(absolute.fileName.toString() + ".new")
        java.io.FileOutputStream(temp.toFile()).use { out ->
            out.write(bytes)
            try {
                out.fd.sync()
            } catch (_: java.io.IOException) {
            }
        }
        try {
            Files.move(temp, absolute, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.io.IOException) {
            Files.move(temp, absolute, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
