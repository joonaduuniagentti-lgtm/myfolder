package io.github.joonaduuniagentti.myfolder.core.sync

import io.github.joonaduuniagentti.myfolder.core.TestEnv
import io.github.joonaduuniagentti.myfolder.core.proto.Link
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.concurrent.thread

/**
 * Two engines with real folders on disk, joined over a loopback socket.
 * "A" plays the computer and "B" the phone.
 */
class Rig(
    private val windowsNamesOnA: Boolean = false,
    /** What each engine is told the other app can do; 1 imitates an app from before version 0.3.0. */
    private val peerFeaturesSeenByA: Int = io.github.joonaduuniagentti.myfolder.core.proto.Wire.OWN_FEATURES,
    private val peerFeaturesSeenByB: Int = io.github.joonaduuniagentti.myfolder.core.proto.Wire.OWN_FEATURES,
    /** Deletions of at least this many files wait for a confirmation. Off unless a test asks for it. */
    private val massDeleteMinFiles: Int = Int.MAX_VALUE,
    /** How long a just-trashed file is safe from the trash's size limit. Off unless a test asks for it. */
    private val renameGraceMs: Long = 0,
) : Closeable {
    private val base: Path = Files.createTempDirectory("myfolder-test")

    // On Android the tests put the two shared folders on the phone's shared storage (the file
    // system the app really uses), while the engines' private state stays in the app's own data.
    private val sharedBase: Path = TestEnv.sharedStorage?.let { Files.createTempDirectory(it, "rig") } ?: base
    val a = Node("A", "tietokone", windowsNamesOnA)
    val b = Node("B", "puhelin", false)
    private var sessions = listOf<Thread>()
    private var clock = System.currentTimeMillis() - 30L * 24 * 3600 * 1000

    /** Added to the engines' clocks, so that a test can let time pass. */
    @Volatile
    var timeSkewMs = 0L

    /** What the engines told their apps, as "A NOT_RESTORED path". */
    val events: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

    inner class Node(val name: String, private val label: String, private val windowsNames: Boolean) {
        val root: Path = sharedBase.resolve(name).resolve("shared")
        val state: Path = base.resolve(name).resolve("state")

        /** Told about each file that the sync has put in its place, as the app is. */
        @Volatile
        var onFileWritten: (Path) -> Unit = {}
        var engine: SyncEngine = open()
            private set

        private fun open(): SyncEngine = SyncEngine(
            EngineConfig(
                root = root, stateDir = state, deviceLabel = label, windowsNames = windowsNames,
                warnWindowsNames = name == "B" && windowsNamesOnA, // B is the phone of a Windows computer
                settleMs = 0, retryMs = 100, scanIntervalMs = 3_600_000,
                massDeleteMinFiles = massDeleteMinFiles,
                renameGraceMs = renameGraceMs,
                clock = { System.currentTimeMillis() + timeSkewMs },
            ),
            object : EngineListener {
                override fun onActivity(kind: ActivityKind, path: String) {
                    events += "$name $kind $path"
                }

                override fun onFileWritten(file: Path) = this@Node.onFileWritten(file)
            },
        ).also { it.start() }

        /** Simulates an app restart. With [loseIndex] the app's private data is gone too. */
        fun restart(loseIndex: Boolean = false) {
            engine.close() // closing twice is harmless
            if (loseIndex) FileOps.deleteTree(state)
            engine = open()
        }

        fun file(path: String): Path = root.resolve(path)

        fun write(path: String, content: String) = writeBytes(path, content.toByteArray())

        /** Writes a file with a modification time later than everything written before. */
        fun writeBytes(path: String, content: ByteArray) {
            val target = file(path)
            Files.createDirectories(target.parent)
            Files.write(target, content)
            Files.setLastModifiedTime(target, FileTime.fromMillis(tick()))
        }

        /** Gives a file that is there already a time of its own. */
        fun stamp(path: String) = FileOps.trySetMtime(file(path), tick())

        fun read(path: String): String? = file(path).let { if (Files.isRegularFile(it)) String(Files.readAllBytes(it)) else null }

        fun delete(path: String) = FileOps.deleteTree(file(path))

        fun mkdir(path: String) {
            Files.createDirectories(file(path))
        }

        fun move(from: String, to: String) {
            Files.createDirectories(file(to).parent)
            Files.move(file(from), file(to))
        }

        fun exists(path: String): Boolean = Files.exists(file(path))

        /**
         * Every path outside MyFolder's own directory, with file contents. The engine may move
         * files while this runs, so a walk that trips over a vanished file is simply repeated.
         */
        fun tree(): Map<String, String> {
            var lastError: Exception? = null
            repeat(50) {
                try {
                    return readTree()
                } catch (e: java.io.IOException) {
                    lastError = e
                } catch (e: java.io.UncheckedIOException) {
                    lastError = e
                }
                Thread.sleep(10)
            }
            throw AssertionError("folder kept changing", lastError)
        }

        private fun readTree(): Map<String, String> {
            val result = sortedMapOf<String, String>()
            Files.walk(root).use { stream ->
                for (path in stream) {
                    if (path == root) continue
                    val rel = root.relativize(path).joinToString("/") { it.toString() }
                    if (rel == Names.META_DIR || rel.startsWith(Names.META_DIR + "/")) continue
                    result[rel] = if (Files.isDirectory(path)) "<dir>" else String(Files.readAllBytes(path), Charsets.ISO_8859_1)
                }
            }
            return result
        }

        /** Contents of all files in this device's trash. */
        fun trash(): List<String> {
            val dir = root.resolve(Names.META_DIR).resolve("trash")
            if (!Files.isDirectory(dir)) return emptyList()
            Files.walk(dir).use { stream ->
                return stream.filter { Files.isRegularFile(it) }
                    .map { String(Files.readAllBytes(it), Charsets.ISO_8859_1) }
                    // Not Stream.toList(): that only exists from Java 16 on, and Android 11 does not have it.
                    .collect(java.util.stream.Collectors.toList())
            }
        }

        fun tempFile(name: String): Path = root.resolve(Names.META_DIR).resolve("tmp").resolve(name)
    }

    /** A modification time that grows by a second on every call, so every write is visible to a scan. */
    @Synchronized
    fun tick(): Long {
        clock += 1000
        return clock
    }

    val connected: Boolean get() = sessions.isNotEmpty()

    fun connect() {
        check(sessions.isEmpty()) { "already connected" }
        val loopback = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, loopback).use { server ->
            val client = Socket(loopback, server.localPort)
            val accepted = server.accept()
            val linkA = Link(client.getInputStream(), client.getOutputStream(), "fingerprint-b", "fingerprint-a", client)
            val linkB = Link(accepted.getInputStream(), accepted.getOutputStream(), "fingerprint-a", "fingerprint-b", accepted)
            val engineA = a.engine
            val engineB = b.engine
            sessions = listOf(
                thread(name = "session-a", isDaemon = true) { engineA.runSession(linkA, "B", peerFeaturesSeenByA) },
                thread(name = "session-b", isDaemon = true) { engineB.runSession(linkB, "A", peerFeaturesSeenByB) },
            )
        }
    }

    fun disconnect() {
        a.engine.disconnect()
        b.engine.disconnect()
        val deadline = System.currentTimeMillis() + 10_000
        // A session that was still starting when disconnect() was called registers itself afterwards.
        while (sessions.any { it.isAlive } && System.currentTimeMillis() < deadline) {
            a.engine.disconnect()
            b.engine.disconnect()
            Thread.sleep(10)
        }
        val stuck = sessions.filter { it.isAlive }.map { it.name }
        sessions = emptyList()
        if (stuck.isNotEmpty()) throw AssertionError("sessions did not end: $stuck")
    }

    fun waitUntil(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs * TestEnv.slowness
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting until $what; A=${a.engine.status()} ${a.engine.problems()} B=${b.engine.status()} ${b.engine.problems()}")
    }

    /** Scans both folders and waits until both engines are idle and the folders are identical. */
    fun settle(timeoutMs: Long = 20_000) {
        check(sessions.isNotEmpty()) { "not connected" }
        a.engine.scan()
        b.engine.scan()
        val deadline = System.currentTimeMillis() + timeoutMs * TestEnv.slowness
        var stable = 0
        while (System.currentTimeMillis() < deadline) {
            if (a.engine.isIdle() && b.engine.isIdle() && sameContent(a.tree(), b.tree())) {
                if (++stable >= 4) return
            } else {
                stable = 0
            }
            Thread.sleep(15)
        }
        val treeA = a.tree()
        val treeB = b.tree()
        val differing = (treeA.keys + treeB.keys).filter { treeA[it] != treeB[it] }.map { pathKey(it) }.toSet()
        val indexA = a.engine.entries().filter { it.key in differing }
        val indexB = b.engine.entries().filter { it.key in differing }
        throw AssertionError(
            "folders did not converge\nindex A: $indexA\nindex B: $indexB\nA: ${a.tree()}\nB: ${b.tree()}\n" +
                "A idle=${a.engine.isIdle()} problems=${a.engine.problems()}\n" +
                "B idle=${b.engine.isIdle()} problems=${b.engine.problems()}",
        )
    }

    /**
     * Folders are the same if they hold the same files under the same names, where names are
     * compared like the devices compare them: without regard to letter case.
     */
    private fun sameContent(first: Map<String, String>, second: Map<String, String>): Boolean =
        first.mapKeys { pathKey(it.key) } == second.mapKeys { pathKey(it.key) }

    override fun close() {
        try {
            disconnect()
        } finally {
            a.engine.close()
            b.engine.close()
            FileOps.deleteTree(base)
            if (sharedBase != base) FileOps.deleteTree(sharedBase)
        }
    }
}
