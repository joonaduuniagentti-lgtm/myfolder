package io.github.joonaduuniagentti.myfolder.core.app

import io.github.joonaduuniagentti.myfolder.core.CoreInfo
import io.github.joonaduuniagentti.myfolder.core.crypto.Identity
import io.github.joonaduuniagentti.myfolder.core.crypto.Pairing
import io.github.joonaduuniagentti.myfolder.core.crypto.PeerStore
import io.github.joonaduuniagentti.myfolder.core.net.Auth
import io.github.joonaduuniagentti.myfolder.core.net.AuthException
import io.github.joonaduuniagentti.myfolder.core.net.AuthFailure
import io.github.joonaduuniagentti.myfolder.core.net.SecureLink
import io.github.joonaduuniagentti.myfolder.core.proto.Link
import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.send.Courier
import io.github.joonaduuniagentti.myfolder.core.send.CourierConfig
import io.github.joonaduuniagentti.myfolder.core.send.CourierListener
import io.github.joonaduuniagentti.myfolder.core.sync.EngineConfig
import io.github.joonaduuniagentti.myfolder.core.sync.EngineListener
import io.github.joonaduuniagentti.myfolder.core.sync.Names
import io.github.joonaduuniagentti.myfolder.core.sync.SyncEngine
import io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore
import java.io.Closeable
import java.io.IOException
import java.net.ServerSocket
import java.nio.file.Path
import kotlin.concurrent.thread

/** Where the connection to the other device stands. */
enum class LinkState {
    /** Not paired yet: pairing has to be done first. */
    NOT_PAIRED,

    /** Pairing is open and waiting for the other device. */
    PAIRING,

    /** Paired, but the other device is not reachable right now. */
    WAITING,
    CONNECTED,

    /** The other device answered but was refused; see the detail text. */
    REFUSED,
}

interface NodeListener : EngineListener, CourierListener {
    fun onLinkState(state: LinkState, detail: String) {}

    /** A note was stored, deleted or restored on this device. */
    fun onNotesChanged() {}

    /** The tasks changed, here or on the other device. May be called on any thread. */
    fun onTasksChanged() {}
}

class NodeConfig(
    val sharedFolder: Path,
    /** Private app data directory: identity key, paired device, index. */
    val stateDir: Path,
    /** Shown on the other device, for example the model of the phone. */
    val deviceName: String,
    /** Used in the names of conflict copies: "puhelin" or "tietokone". */
    val deviceLabel: String,
    val port: Int = CoreInfo.DEFAULT_PORT,
    /** True on the phone: names the Windows computer cannot store are reported as problems. */
    val peerIsWindows: Boolean = false,
    val engine: (EngineConfig) -> EngineConfig = { it },
    /**
     * Where files sent from the other device are saved until the user chooses another folder:
     * the downloads folder of the device.
     */
    val inbox: Path = stateDir.resolveSibling("received"),
)

/**
 * Everything the two apps have in common: this device's identity, the paired
 * device, the sync engine, and the pairing rules. [PhoneNode] listens,
 * [ComputerNode] connects.
 */
abstract class Node(protected val config: NodeConfig, protected val listener: NodeListener) : Closeable {
    // The engine is made first and may call its listener at once.
    @Volatile
    private var tasksToRefresh: TasksStore? = null
    private val tasksFolder: Path = config.sharedFolder.toAbsolutePath().normalize().resolve(Names.TASKS_DIR)

    val identity: Identity = Identity.loadOrCreate(config.stateDir.resolve("identity.p12"))
    val peers = PeerStore(config.stateDir.resolve("peer.properties"))
    val engine = SyncEngine(
        config.engine(
            EngineConfig(config.sharedFolder, config.stateDir, config.deviceLabel, warnWindowsNames = config.peerIsWindows),
        ),
        object : EngineListener by listener {
            override fun onFileWritten(file: Path) {
                if (file.parent == tasksFolder) tasksToRefresh?.arrived(file) else listener.onFileWritten(file)
            }

            override fun onStateChanged() {
                // Among other things, the shared folder may have come back, with or without what is in it.
                tasksToRefresh?.refreshSoon(2_000)
                listener.onStateChanged()
            }
        },
    )

    /** Sends single files to the other device and receives the ones it sends. */
    val courier = Courier(
        CourierConfig(
            stateDir = config.stateDir.resolve("send"),
            defaultDestination = config.inbox,
            sharedFolder = config.sharedFolder,
            privateDir = config.stateDir,
        ),
        listener,
    )

    /** The notes, kept in a hidden folder of the shared folder. */
    val notes = NotesStore(
        root = config.sharedFolder,
        usable = { engine.folderProblem() == null },
        changed = {
            engine.requestScan()
            listener.onNotesChanged()
        },
        undisturbed = { engine.undisturbed(it) },
    )

    /** The tasks, kept in this device's own data. Through a hidden folder of the shared folder they get to the other device. */
    val tasks = TasksStore(
        root = config.sharedFolder.toAbsolutePath().normalize(),
        stateDir = config.stateDir.resolve("tasks"),
        usable = { engine.isFolderReady() },
        written = { engine.requestScan() },
        changed = { listener.onTasksChanged() },
    )

    init {
        engine.guest = courier
        tasksToRefresh = tasks
    }

    @Volatile
    protected var closed = false

    @Volatile
    protected var pairingSecret: String? = null

    @Volatile
    private var pairingDeadline = 0L

    /** The connection currently in use, so that unpairing can cut it at any moment. */
    @Volatile
    private var activeLink: Link? = null

    @Volatile
    private var pairingFailures = 0

    @Volatile
    var linkState: LinkState = if (peers.isPaired) LinkState.WAITING else LinkState.NOT_PAIRED
        private set

    @Volatile
    var linkDetail: String = ""
        private set

    val isPairingOpen: Boolean get() = currentPairingSecret() != null

    /** Forgets the paired device and drops the connection. The devices must be paired again. */
    fun unpair() {
        peers.unpair()
        cancelPairing()
        activeLink?.close()
        engine.disconnect()
        // What was queued was meant for the device that is now forgotten, not for whichever comes next.
        courier.clear()
        setState(LinkState.NOT_PAIRED, "")
    }

    fun cancelPairing() {
        pairingSecret = null
        if (linkState == LinkState.PAIRING) {
            setState(if (peers.isPaired) LinkState.WAITING else LinkState.NOT_PAIRED, "")
        }
    }

    /** Opens pairing with [secret] for [durationMs]. A previous pairing is replaced. */
    protected fun openPairing(secret: String, durationMs: Long) {
        pairingSecret = Pairing.normalizeSecret(secret)
        pairingDeadline = System.currentTimeMillis() + durationMs
        pairingFailures = 0
        setState(LinkState.PAIRING, "")
    }

    /** The pairing secret if pairing is open and not expired. */
    protected fun currentPairingSecret(): String? {
        val secret = pairingSecret ?: return null
        if (System.currentTimeMillis() > pairingDeadline || pairingFailures >= MAX_PAIRING_FAILURES) {
            cancelPairing()
            return null
        }
        return secret
    }

    protected fun notePairingFailure() {
        pairingFailures++
        currentPairingSecret() // closes pairing after too many wrong attempts
    }

    protected fun completePairing(fingerprint: String, name: String) {
        peers.pair(fingerprint, name)
        pairingSecret = null
    }

    protected fun setState(state: LinkState, detail: String) {
        if (state == linkState && detail == linkDetail) return
        linkState = state
        linkDetail = detail
        listener.onLinkState(state, detail)
    }

    /** Runs the sync session on an authenticated link until it ends. */
    protected fun runSession(link: Link, peerName: String, peerFeatures: Int = 1) {
        synchronized(linkLock) { activeLink = link }
        try {
            // The pairing may have been removed between the handshake and this point.
            if (closed || peers.fingerprint != link.peerFingerprint) return
            setState(LinkState.CONNECTED, peerName)
            engine.runSession(link, peerName, peerFeatures)
        } finally {
            link.close()
            // A newer connection may already have replaced this one (the computer reconnected
            // before the old connection timed out). Then the state is the newer connection's to set.
            val wasCurrent = synchronized(linkLock) {
                if (activeLink === link) {
                    activeLink = null
                    true
                } else {
                    false
                }
            }
            if (!closed && wasCurrent && !isPairingOpen) {
                setState(if (peers.isPaired) LinkState.WAITING else LinkState.NOT_PAIRED, "")
            }
        }
    }

    private val linkLock = Any()

    protected fun describe(failure: AuthException): String = when (failure.failure) {
        AuthFailure.NOT_PAIRED -> "not paired"
        AuthFailure.WRONG_DEVICE -> "the other device is not the paired one"
        AuthFailure.PAIRING_FAILED -> "pairing code did not match"
        AuthFailure.PROTOCOL_MISMATCH -> "the apps have different versions; update both"
        AuthFailure.REFUSED -> "refused"
    }

    override fun close() {
        closed = true
        activeLink?.close()
        tasks.close()
        engine.close()
        courier.close()
    }

    protected companion object {
        const val MAX_PAIRING_FAILURES = 5
        const val PAIRING_WINDOW_MS = 5 * 60 * 1000L
    }
}

/** The phone: listens for the paired computer and serves one connection at a time. */
class PhoneNode(config: NodeConfig, listener: NodeListener = object : NodeListener {}) : Node(config, listener) {
    @Volatile
    private var server: ServerSocket? = null

    /** At most this many connections may be in the "who are you?" stage at once. */
    private val unauthenticated = java.util.concurrent.Semaphore(4)

    /** The port actually bound, or -1 when not listening. */
    val localPort: Int get() = server?.localPort ?: -1

    /** Opens the port and starts accepting. Throws if the port cannot be opened. */
    @Throws(IOException::class)
    fun start() {
        if (server != null) return
        val socket = SecureLink.listen(config.port)
        server = socket
        engine.start()
        tasks.refreshSoon(1_000)
        thread(name = "myfolder-accept", isDaemon = true) { acceptLoop(socket) }
    }

    /** Called when the user has scanned or typed the secret the computer shows. */
    fun beginPairing(secret: String) {
        require(Pairing.isValidSecret(secret)) { "not a pairing code" }
        openPairing(secret, PAIRING_WINDOW_MS)
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!closed && !socket.isClosed) {
            val plain = try {
                socket.accept()
            } catch (_: IOException) {
                break
            }
            // Strangers on the network can reach this port. They get a few slots, a short
            // time and a tiny message size until they have proved to be the paired computer.
            if (!unauthenticated.tryAcquire()) {
                try {
                    plain.close()
                } catch (_: IOException) {
                }
                continue
            }
            thread(name = "myfolder-connection", isDaemon = true) {
                var link: Link? = null
                var slotHeld = true
                try {
                    link = SecureLink.accept(identity, plain)
                    val secret = currentPairingSecret()
                    val peer = try {
                        Auth.server(link, config.deviceName, engine.actorId, peers.fingerprint, secret)
                    } catch (e: AuthException) {
                        if (e.failure == AuthFailure.PAIRING_FAILED && secret != null) notePairingFailure()
                        return@thread
                    }
                    unauthenticated.release()
                    slotHeld = false
                    link.setReadTimeout(SecureLink.READ_TIMEOUT_MS)
                    if (peer.pairedNow) completePairing(peer.fingerprint, peer.deviceName)
                    runSession(link, peer.deviceName, peer.features)
                } catch (_: Throwable) {
                    // Not a MyFolder client, a dropped connection, or an unexpected failure:
                    // this connection ends, the app keeps running.
                } finally {
                    if (slotHeld) unauthenticated.release()
                    link?.close()
                }
            }
        }
    }

    override fun close() {
        closed = true
        try {
            server?.close()
        } catch (_: IOException) {
        }
        super.close()
    }
}

/**
 * The computer: looks for the phone at the addresses [candidates] returns
 * (on a hotspot, the default gateway) and keeps the connection up.
 */
class ComputerNode(
    config: NodeConfig,
    /** Addresses where the phone may be, best guess first. Called before every attempt. */
    private val candidates: () -> List<String>,
    listener: NodeListener = object : NodeListener {},
    private val minRetryMs: Long = 1_000,
    private val maxRetryMs: Long = 30_000,
    /** A session shorter than this counts as a failed attempt when choosing how soon to retry. */
    private val stableSessionMs: Long = 10_000,
) : Node(config, listener) {
    private var connector: Thread? = null
    private val wakeLock = Object()

    fun start() {
        synchronized(this) {
            if (connector != null) return
            engine.start()
            tasks.refreshSoon(1_000)
            connector = thread(name = "myfolder-connector", isDaemon = true) { connectLoop() }
        }
    }

    /** Starts pairing and returns the secret to show as a QR code and as text. */
    fun beginPairing(): String {
        val secret = Pairing.newSecret()
        openPairing(secret, PAIRING_WINDOW_MS)
        engine.disconnect()
        retryNow()
        return secret
    }

    /** Skips the current wait, for example after the network changed. */
    fun retryNow() {
        synchronized(wakeLock) { wakeLock.notifyAll() }
    }

    private fun connectLoop() {
        var delay = minRetryMs
        while (!closed) {
            val connected = try {
                attemptAll()
            } catch (_: InterruptedException) {
                return
            } catch (_: Exception) {
                false // never let the connector die; try again after the usual wait
            }
            // Only a session that really ran resets the wait. One that ends at once (for example
            // because a shared folder is missing) must not cause a new connection every second.
            delay = if (connected || isPairingOpen) minRetryMs else minOf(delay * 2, maxRetryMs)
            try {
                synchronized(wakeLock) { wakeLock.wait(delay) }
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    /** Tries each candidate address once. Returns true if a session ran. */
    private fun attemptAll(): Boolean {
        val secret = currentPairingSecret()
        if (secret == null && !peers.isPaired) {
            setState(LinkState.NOT_PAIRED, "")
            return false
        }
        if (engine.folderProblem() != null) {
            engine.requestScan() // notices when the folder is back; until then there is nothing to sync
            if (linkState == LinkState.CONNECTED) setState(LinkState.WAITING, "")
            return false
        }
        for (host in candidates().distinct()) {
            if (closed) return false
            val link = try {
                SecureLink.connect(identity, host, config.port, timeoutMs = 3_000)
            } catch (_: IOException) {
                continue // nothing listening there
            }
            try {
                val peer = Auth.client(link, config.deviceName, engine.actorId, peers.fingerprint, secret)
                link.setReadTimeout(SecureLink.READ_TIMEOUT_MS)
                if (peer.pairedNow) completePairing(peer.fingerprint, peer.deviceName)
                val started = System.nanoTime()
                runSession(link, peer.deviceName, peer.features)
                return peer.pairedNow || System.nanoTime() - started >= stableSessionMs * 1_000_000L
            } catch (e: AuthException) {
                // While pairing, a refusal usually means the phone has not read the code yet: keep trying.
                // Wrong attempts are counted by the phone, which is the side that could be guessed at.
                if (linkState != LinkState.PAIRING) setState(LinkState.REFUSED, describe(e))
            } catch (_: Exception) {
                // Something else is listening on that port, the connection dropped, or the session failed.
            } finally {
                link.close()
            }
        }
        if (linkState == LinkState.CONNECTED) setState(LinkState.WAITING, "")
        return false
    }

    override fun close() {
        closed = true
        connector?.interrupt()
        super.close()
    }
}
