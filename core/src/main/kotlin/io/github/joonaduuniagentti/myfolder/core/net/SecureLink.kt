package io.github.joonaduuniagentti.myfolder.core.net

import io.github.joonaduuniagentti.myfolder.core.crypto.Identity
import io.github.joonaduuniagentti.myfolder.core.crypto.Pairing
import io.github.joonaduuniagentti.myfolder.core.proto.Link
import io.github.joonaduuniagentti.myfolder.core.proto.Message
import io.github.joonaduuniagentti.myfolder.core.proto.Wire
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket

/** Why the other device was turned away. */
enum class AuthFailure { NOT_PAIRED, WRONG_DEVICE, PAIRING_FAILED, PROTOCOL_MISMATCH, REFUSED }

class AuthException(val failure: AuthFailure, message: String) : IOException(message)

/** The other device after it has proved who it is. */
class PeerInfo(
    val deviceName: String,
    val actorId: String,
    val fingerprint: String,
    /** True if this connection paired the devices; the caller then stores the fingerprint. */
    val pairedNow: Boolean,
    /** What the other app can do (see [Wire.OWN_FEATURES]); 1 for an app that announces nothing. */
    val features: Int = 1,
)

/** TLS 1.3 connections between the two devices, each presenting its own certificate. */
object SecureLink {
    /** No traffic for this long (pings included) means the connection is dead. */
    const val READ_TIMEOUT_MS = 45_000

    /** Until the other side has proved who it is, it gets only this long to speak. */
    const val AUTH_TIMEOUT_MS = 10_000

    /**
     * The computer's side: connects to the phone. [host] must be a private IPv4
     * literal; nothing else is ever dialled.
     */
    @Throws(IOException::class)
    fun connect(identity: Identity, host: String, port: Int, timeoutMs: Int = 5_000): Link {
        val address = PrivateNet.parseIpv4(host) ?: throw IOException("not an IPv4 address: $host")
        if (!PrivateNet.isLocalPeer(address)) throw IOException("not a private address: $host")
        val socket = identity.sslContext().socketFactory.createSocket() as SSLSocket
        try {
            socket.connect(InetSocketAddress(address, port), timeoutMs)
            socket.useClientMode = true
            return secure(socket, socket, identity, timeoutMs)
        } catch (e: IOException) {
            closeQuietly(socket)
            throw e
        }
    }

    /** The phone's side: wraps an accepted plain socket in TLS and requires the client's certificate. */
    @Throws(IOException::class)
    fun accept(identity: Identity, plain: Socket, timeoutMs: Int = 5_000): Link {
        val remote = (plain.remoteSocketAddress as? InetSocketAddress)?.address
        if (remote == null || !PrivateNet.isLocalPeer(remote) || !PrivateNet.isOnSameLink(plain.localAddress, remote)) {
            closeQuietly(plain)
            throw IOException("connection from outside the local network")
        }
        plain.soTimeout = timeoutMs
        try {
            val socket = identity.sslContext().socketFactory
                .createSocket(plain, remote.hostAddress, plain.port, true) as SSLSocket
            socket.useClientMode = false
            socket.needClientAuth = true
            return secure(socket, plain, identity, timeoutMs)
        } catch (e: Exception) {
            closeQuietly(plain)
            throw if (e is IOException) e else IOException("handshake failed", e)
        }
    }

    /** A listening socket on IPv4 only, so the port cannot be reached over IPv6. */
    @Throws(IOException::class)
    fun listen(port: Int): ServerSocket {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(InetAddress.getByAddress(ByteArray(4)), port))
        return server
    }

    private fun secure(socket: SSLSocket, transport: Socket, identity: Identity, timeoutMs: Int): Link {
        socket.enabledProtocols = arrayOf("TLSv1.3")
        socket.soTimeout = timeoutMs
        socket.startHandshake()
        val peer = socket.session.peerCertificates.firstOrNull() as? X509Certificate
            ?: throw IOException("the other device sent no certificate")
        socket.soTimeout = AUTH_TIMEOUT_MS
        socket.tcpNoDelay = true
        return Link(
            input = socket.inputStream,
            output = socket.outputStream,
            peerFingerprint = Identity.fingerprintOf(peer),
            ownFingerprint = identity.fingerprint,
            // Close the TCP connection directly. A polite TLS close waits for the other
            // side's answer, which can take the whole read timeout when that side is gone.
            closer = Closeable {
                try {
                    transport.close()
                } finally {
                    if (socket !== transport) closeQuietly(socket)
                }
            },
            readTimeoutSetter = { socket.soTimeout = it },
        )
    }

    private fun closeQuietly(closeable: Closeable) {
        try {
            closeable.close()
        } catch (_: IOException) {
        }
    }
}

/**
 * The first exchange on a new connection. The client speaks first. Either the
 * peer's certificate is the pinned one, or both sides are pairing and prove
 * that they know the pairing secret.
 */
object Auth {
    /**
     * @param pinned fingerprint of the paired device, or null if not paired
     * @param pairingSecret the one-time secret while pairing is open, else null
     */
    @Throws(IOException::class)
    fun client(link: Link, deviceName: String, actorId: String, pinned: String?, pairingSecret: String?): PeerInfo {
        val pairing = pairingSecret != null
        if (!pairing) {
            if (pinned == null) fail(link, AuthFailure.NOT_PAIRED, "this device is not paired")
            if (link.peerFingerprint != pinned) fail(link, AuthFailure.WRONG_DEVICE, "the other device is not the paired one")
        }
        val proof = if (pairingSecret != null) {
            Pairing.proof(pairingSecret, senderIsClient = true, link.ownFingerprint, link.peerFingerprint)
        } else {
            ByteArray(0)
        }
        link.send(Message.Hello(Wire.PROTOCOL_VERSION, deviceName, actorId, pairing, proof, Wire.OWN_FEATURES))

        val hello = readHello(link)
        if (hello.protocol != Wire.PROTOCOL_VERSION) {
            fail(link, AuthFailure.PROTOCOL_MISMATCH, "the apps have different versions")
        }
        if (pairingSecret != null) {
            val expected = Pairing.proof(pairingSecret, senderIsClient = false, link.ownFingerprint, link.peerFingerprint)
            if (!Pairing.proofMatches(expected, hello.proof)) fail(link, AuthFailure.PAIRING_FAILED, "pairing code did not match")
        }
        return PeerInfo(hello.deviceName, hello.actorId, link.peerFingerprint, pairedNow = pairing, features = hello.features)
    }

    @Throws(IOException::class)
    fun server(link: Link, deviceName: String, actorId: String, pinned: String?, pairingSecret: String?): PeerInfo {
        val hello = readHello(link)
        if (hello.protocol != Wire.PROTOCOL_VERSION) {
            fail(link, AuthFailure.PROTOCOL_MISMATCH, "the apps have different versions")
        }
        val proof: ByteArray
        if (hello.pairing) {
            if (pairingSecret == null) fail(link, AuthFailure.PAIRING_FAILED, "pairing is not open")
            val expected = Pairing.proof(pairingSecret, senderIsClient = true, link.peerFingerprint, link.ownFingerprint)
            if (!Pairing.proofMatches(expected, hello.proof)) fail(link, AuthFailure.PAIRING_FAILED, "pairing code did not match")
            proof = Pairing.proof(pairingSecret, senderIsClient = false, link.peerFingerprint, link.ownFingerprint)
        } else {
            if (pinned == null) fail(link, AuthFailure.NOT_PAIRED, "this device is not paired")
            if (link.peerFingerprint != pinned) fail(link, AuthFailure.WRONG_DEVICE, "the other device is not the paired one")
            proof = ByteArray(0)
        }
        link.send(Message.Hello(Wire.PROTOCOL_VERSION, deviceName, actorId, hello.pairing, proof, Wire.OWN_FEATURES))
        return PeerInfo(hello.deviceName, hello.actorId, link.peerFingerprint, pairedNow = hello.pairing, features = hello.features)
    }

    private fun readHello(link: Link): Message.Hello = when (val message = link.receive(Wire.MAX_HELLO_FRAME)) {
        is Message.Hello -> message
        is Message.Close -> {
            link.close()
            throw AuthException(closeReason(message.reason), "the other device refused: ${message.reason}")
        }
        else -> {
            link.close()
            throw IOException("unexpected first message")
        }
    }

    private fun closeReason(reason: String): AuthFailure =
        AuthFailure.entries.firstOrNull { it.name == reason } ?: AuthFailure.REFUSED

    /** Tells the other side why, closes, and throws. */
    private fun fail(link: Link, failure: AuthFailure, message: String): Nothing {
        try {
            link.send(Message.Close(failure.name))
        } catch (_: IOException) {
        }
        link.close()
        throw AuthException(failure, message)
    }
}
