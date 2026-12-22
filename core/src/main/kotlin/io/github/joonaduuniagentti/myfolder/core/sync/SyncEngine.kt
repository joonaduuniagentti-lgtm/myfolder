package io.github.joonaduuniagentti.myfolder.core.sync

import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile
import io.github.joonaduuniagentti.myfolder.core.proto.Link
import io.github.joonaduuniagentti.myfolder.core.proto.Message
import io.github.joonaduuniagentti.myfolder.core.proto.Wire
import io.github.joonaduuniagentti.myfolder.core.sync.Versions.Order
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

class EngineConfig(
    /** The shared folder. */
    val root: Path,
    /** Private directory for the index. Must be outside the shared folder. */
    val stateDir: Path,
    /** Short name of this device for conflict copies, for example "puhelin". */
    val deviceLabel: String,
    /** Refuse names Windows cannot store. True on the computer. */
    val windowsNames: Boolean = System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true),
    /** Report names the other device (a Windows computer) cannot store. True on the phone. */
    val warnWindowsNames: Boolean = false,
    /** A file is left alone until it has been unchanged for this long, so half-written files are not synced. */
    val settleMs: Long = 2_000,
    /** Wait before retrying something that could not be done. */
    val retryMs: Long = 5_000,
    /** Full walk of the folder while connected, as a safety net for missed change notifications. */
    val scanIntervalMs: Long = 60_000,
    val trashDays: Int = 30,
    /**
     * When at least this many files, and at least [massDeletePercent] of all files, have
     * vanished from the folder at once, the deletion is not passed on to the other device
     * until the user has confirmed it.
     */
    val massDeleteMinFiles: Int = 20,
    val massDeletePercent: Int = 25,
    /**
     * How long a file just moved to the trash is safe from the trash's size limit. A rename or
     * move made on the other device arrives as a deletion followed by a new file, and the new
     * file is then taken from the trash instead of being fetched over the network.
     */
    val renameGraceMs: Long = 2 * 60_000L,
    val clock: () -> Long = System::currentTimeMillis,
)

enum class ProblemKind {
    UNREADABLE, INVALID_NAME, NAME_COLLISION, TYPE_CONFLICT, NO_SPACE, TRANSFER_FAILED,

    /** The shared folder is gone or is not the folder this index was made for. Nothing is synced. */
    FOLDER_MISSING,

    /** Many files vanished at once; the deletion waits for the user's decision. */
    MASS_DELETE,

    /** Something unexpected failed inside the engine; it keeps running and tries again. */
    INTERNAL,
}

data class Problem(val path: String, val kind: ProblemKind, val detail: String)

enum class ActivityKind {
    RECEIVED, SENT, DELETED, CONFLICT,

    /** The user asked for a vanished file back, but the other device did not have it either. */
    NOT_RESTORED,
}

/** One file in MyFolder's trash. */
data class TrashItem(
    /** Identifies the item for [SyncEngine.deleteFromTrash] and [SyncEngine.restoreFromTrash]. */
    val id: String,
    /** The file's name. */
    val name: String,
    /** Where the file was in the shared folder, for example "Kuvat/2026/kuva.jpg". */
    val originalPath: String,
    /** The day it was moved to the trash, as yyyy-MM-dd. */
    val day: String,
    val size: Long,
)

/** How much the trash holds. */
data class TrashStats(val files: Int, val bytes: Long)

/**
 * Two versions of one file: both devices changed it before either had the other's change.
 * The later change kept the name ([originalPath]); the earlier one was set aside as [copyPath].
 */
data class ConflictInfo(
    val copyPath: String,
    val originalPath: String,
    /** When the set-aside version was last changed, as "yyyy-MM-dd HH.mm.ss". */
    val copyTime: String,
    /** The device whose version was set aside, for example "puhelin". */
    val copyDevice: String,
    val copySize: Long,
    /** False if the file the copy belongs to is no longer there. */
    val originalExists: Boolean,
    val originalSize: Long,
    val originalMtime: Long,
)

enum class ConflictChoice {
    /** The set-aside version replaces the file; the other version goes to the trash. */
    KEEP_COPY,

    /** The file stays as it is; the set-aside version goes to the trash. */
    KEEP_ORIGINAL,

    /** Both stay as ordinary files; the copy gets a plain numbered name. */
    KEEP_BOTH,
}

/** A large deletion that waits for the user's decision. */
data class MassDeletion(val files: Int, val examples: List<String>)

/**
 * How long deleted files are kept and how much room they may take.
 * [maxBytes] 0 means no limit on size.
 */
data class TrashPolicy(val days: Int, val maxBytes: Long) {
    init {
        require(days in 1..3650) { "days out of range" }
        require(maxBytes >= 0) { "negative size limit" }
    }
}

/** Where the storage goes, for the apps to show. */
data class StorageInfo(
    val sharedFiles: Int,
    val sharedBytes: Long,
    val trash: TrashStats,
    /** Transfers that were cut off and wait to be continued. */
    val unfinishedFiles: Int,
    val unfinishedBytes: Long,
    /** Free space where the shared folder is, or -1 if it cannot be told. */
    val freeBytes: Long,
) {
    /** True when so little space is left that receiving files will soon fail. */
    val low: Boolean get() = freeBytes in 0 until LOW_SPACE_BYTES

    companion object {
        const val LOW_SPACE_BYTES = 1L shl 30
    }
}

/** Sizes as people read them, in Finnish: "2,5 Gt", "340 Mt", "12 kt". */
object Format {
    fun size(bytes: Long): String = when {
        bytes >= 1L shl 30 -> oneDecimal(bytes / (1L shl 30).toDouble()) + " Gt"
        bytes >= 1L shl 20 -> "${bytes shr 20} Mt"
        bytes >= 1L shl 10 -> "${bytes shr 10} kt"
        else -> "$bytes tavua"
    }

    private fun oneDecimal(value: Double): String {
        val tenths = Math.round(value * 10)
        return "${tenths / 10},${tenths % 10}"
    }
}

/** A large file on its way, for showing progress. */
data class TransferProgress(
    val path: String,
    /** True if this device is sending the file, false if it is receiving it. */
    val sending: Boolean,
    val doneBytes: Long,
    val totalBytes: Long,
    /** Recent speed, or 0 if not known yet. */
    val bytesPerSecond: Long,
) {
    val percent: Int get() = if (totalBytes <= 0) 0 else (doneBytes * 100 / totalBytes).toInt().coerceIn(0, 100)

    /** Seconds until done at the recent speed, or -1 if it cannot be told. */
    val secondsLeft: Long get() = if (bytesPerSecond <= 0) -1 else (totalBytes - doneBytes).coerceAtLeast(0) / bytesPerSecond
}

data class EngineStatus(
    val connected: Boolean,
    val peerName: String?,
    /** True while there is something left to transfer or apply. */
    val syncing: Boolean,
    /** True while files are actually being moved right now (not merely waiting to retry). */
    val transferring: Boolean,
    /** True while the other device is fetching files from this one. */
    val sending: Boolean,
    /** True while new or changed files are still being read; they have not been offered to the other device yet. */
    val checking: Boolean,
    val pending: Int,
    /** When the two folders were last known to be identical, or 0. */
    val lastSyncedAt: Long,
    val fileCount: Int,
    val problemCount: Int,
    /**
     * Whether the other device has nothing left to do either: true or false when it tells
     * (apps from version 0.3.0 on), null when it does not or has not yet.
     */
    val peerSettled: Boolean? = null,
    /** How many problems the other device reports on its side; 0 when it reports none or does not tell. */
    val peerProblems: Int = 0,
    /** A large file being received or sent right now, or null. */
    val transfer: TransferProgress? = null,
) {
    /** True when this device has nothing left to do. */
    val settled: Boolean get() = connected && !syncing && !checking
}

/** Callbacks come from engine threads. Do not call back into the engine from inside them. */
interface EngineListener {
    fun onActivity(kind: ActivityKind, path: String) {}

    /** A file was written into the shared folder (Android tells its media library). */
    fun onFileWritten(file: Path) {}

    fun onStateChanged() {}
}

/**
 * Keeps one folder in sync with the same folder on the other device.
 *
 * The rule everything else follows from: the engine never destroys content.
 * A file it replaces or deletes because of a remote change is first moved to
 * the trash inside the shared folder, and when both devices changed the same
 * file, the losing version is kept next to the winner as a conflict copy.
 *
 * Disk first, index second: every operation changes the disk and only then
 * records it. If the process dies in between, the index lags behind the disk,
 * and the next scan sees an ordinary local change.
 */
class SyncEngine(
    val config: EngineConfig,
    private val listener: EngineListener = object : EngineListener {},
) : Closeable {
    private val lock = Any()
    private val root: Path = config.root.toAbsolutePath().normalize()
    private val metaDir: Path = root.resolve(Names.META_DIR)
    private val tmpDir: Path = metaDir.resolve("tmp")
    private val trashDir: Path = metaDir.resolve("trash")
    private val store: IndexStore
    private val scanMutex = ReentrantLock()
    private val scanRequests = LinkedBlockingQueue<Unit>(1)

    // Guarded by lock.
    private var scanProblems: Map<String, Problem> = emptyMap()
    private var planProblems: Map<String, Problem> = emptyMap()
    private val transferProblems = LinkedHashMap<String, Problem>()
    private val recentTrash = HashMap<String, Path>()

    // Which paths the sync side changed on disk, and when (as a counter). A scan ignores what
    // its walk saw of a path that was changed after the walk began: that observation is stale.
    private var generation = 0L
    private val touched = HashMap<String, Long>()
    private var session: Session? = null

    /** When the folders were last known to be the same, with nothing wrong. Remembered over restarts. */
    private val lastSyncedFile: Path = config.stateDir.resolve("last-synced")
    private var lastSyncedAt = try {
        String(Files.readAllBytes(lastSyncedFile), Charsets.UTF_8).trim().toLong()
    } catch (_: Exception) {
        0L
    }
    private var lastSyncedSavedAt = 0L

    /** The folders are the same right now, as far as this device can tell. Called without the lock. */
    private fun noteSynced() {
        val now = config.clock()
        val save = locked {
            if (allProblems().isNotEmpty()) return
            lastSyncedAt = now
            // Written to disk at most once a minute, and outside the lock: nothing else waits for it.
            if (now - lastSyncedSavedAt < 60_000 && now >= lastSyncedSavedAt) {
                false
            } else {
                lastSyncedSavedAt = now
                true
            }
        }
        if (!save) return
        try {
            io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile.write(lastSyncedFile, now.toString().toByteArray(Charsets.UTF_8))
        } catch (_: IOException) {
        }
    }

    // A scan that has been asked for but has not run yet may be about to find something. Until
    // it has run, this device does not call itself done.
    private val scanRequestedGen = java.util.concurrent.atomic.AtomicLong()

    @Volatile
    private var scanServedGen = 0L
    private val scanPending: Boolean get() = scannerThread != null && !closed && scanRequestedGen.get() > scanServedGen

    /** Small delayed jobs: looking again once a time window has passed. */
    private val timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "myfolder-timer").apply { isDaemon = true }
    }

    private fun later(delayMs: Long, job: () -> Unit) {
        try {
            timer.schedule({
                try {
                    if (!closed) job()
                } catch (_: Exception) {
                }
            }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }

    @Volatile
    private var closed = false

    @Volatile
    private var scanIncomplete = false
    @Volatile
    private var scannerThread: Thread? = null

    // The shared folder carries an id that the index remembers. A folder without the right id
    // is not "the folder with everything deleted": it is a different folder, and syncing stops.
    private val folderMarker: Path = metaDir.resolve("folder-id")
    private val stateMarker: Path = config.stateDir.resolve("folder-id")

    @Volatile
    private var folderProblem: String? = null

    init {
        // The app's own data must never be inside the folder that is synced to another device.
        require(!config.stateDir.toAbsolutePath().normalize().startsWith(root)) { "state directory is inside the shared folder" }
        store = IndexStore(config.stateDir.resolve("index.journal"))
        checkFolder()
    }

    val actorId: String get() = store.actorId

    /** Something else that uses the connection alongside the sync (sending single files). Set before [start]. */
    @Volatile
    var guest: SessionGuest? = null

    // ------------------------------------------------------------------ public API

    /** Starts background work: periodic scans, scans on request, cleanup of old trash. */
    fun start() {
        synchronized(lock) {
            if (scannerThread != null || closed) return
            scannerThread = thread(name = "myfolder-scanner", isDaemon = true) { scannerLoop() }
        }
    }

    /** Asks for a scan soon, for example after the platform reported a change in the folder. */
    fun requestScan() {
        val wasPending = scanPending
        scanRequestedGen.incrementAndGet()
        scanRequests.offer(Unit)
        if (!wasPending && scanPending) stateChanged() // the other device hears that this one is not done after all
    }

    fun status(): EngineStatus = locked {
        val current = session
        EngineStatus(
            connected = current != null,
            peerName = current?.peerName,
            syncing = current != null && (!current.idle || current.servedRecently()),
            transferring = current != null && (current.working || current.servedRecently()),
            sending = current != null && current.servedRecently(),
            checking = hashing || settling || scanPending,
            pending = current?.pendingCount ?: 0,
            lastSyncedAt = lastSyncedAt,
            fileCount = store.all().count { it.entry.isLiveFile },
            problemCount = allProblems().size,
            peerSettled = current?.peerSettled(),
            peerProblems = current?.peerProblems() ?: 0,
            transfer = current?.transferProgress(),
        )
    }

    /** Something about this device's state changed: the app is told, and so is the other device. */
    private fun stateChanged() {
        try {
            session?.shareState()
        } catch (_: Exception) {
        }
        listener.onStateChanged()
    }

    fun problems(): List<Problem> = locked { allProblems() }

    /** Everything that is wrong right now. A missing folder is listed even before the first scan. */
    private fun allProblems(): List<Problem> {
        val missing = if (folderProblem != null && !scanProblems.containsKey("")) {
            listOf(folderProblemEntry())
        } else {
            emptyList()
        }
        val held = heldDeletion?.let { listOf(Problem("", ProblemKind.MASS_DELETE, it.files.toString())) } ?: emptyList()
        return (missing + held + scanProblems.values + planProblems.values + transferProblems.values).distinct()
    }

    // ---- two versions of one file ----

    /** Every conflict copy in the folder, with the file it belongs to. */
    fun conflicts(): List<ConflictInfo> = locked {
        if (folderProblem != null) return@locked emptyList()
        val found = ArrayList<ConflictInfo>()
        for (local in store.all()) {
            val entry = local.entry
            if (!entry.isLiveFile) continue
            val name = Names.parseConflict(entry.path) ?: continue
            val original = store[pathKey(name.original)]?.entry?.takeIf { it.isLiveFile }
            found += ConflictInfo(
                entry.path, original?.path ?: name.original, name.time, name.device, entry.size,
                original != null, original?.size ?: 0, original?.mtime ?: 0,
            )
        }
        found.sortedBy { it.originalPath.lowercase() }
    }

    /**
     * Settles a conflict the way the user chose. The change is made in the folder like any
     * change by the user, so it reaches the other device with the next sync. Whatever is
     * dropped goes to the trash.
     */
    @Throws(IOException::class)
    fun resolveConflict(copyPath: String, choice: ConflictChoice) {
        if (!folderStillOurs()) throw IOException("the shared folder is not available")
        val name = Names.parseConflict(copyPath) ?: throw IOException("not a conflict copy")
        var written: Path? = null
        locked {
            val copyKey = pathKey(copyPath)
            val copyLocal = store[copyKey]?.takeIf { it.entry.isLiveFile } ?: throw IOException("the copy is no longer there")
            val copyEntry = copyLocal.entry
            val copy = resolve(copyEntry.path)
            val copyStat = FileOps.stat(copy)
            if (copyStat?.isFile != true) throw IOException("the copy is no longer there")
            if (!matchesDisk(copyLocal, copyStat)) {
                // The copy was changed after it was last read. Its content is not known, so nothing
                // is decided on it now; after the scan the choice can be made again.
                requestScan()
                throw IOException("the copy has just changed; try again in a moment")
            }
            val originalKey = pathKey(name.original)
            val original = resolve(name.original)
            val originalStat = FileOps.stat(original)
            val now = config.clock()
            val changes = ArrayList<Entry>()

            /** The copy's own entry becomes a deletion: the copy is gone under that name. */
            fun copyIsGone() {
                val tombstone = Entry(copyEntry.path, false, true, 0, now, "", bumped(copyLocal))
                store.put(LocalEntry(tombstone, 0, 0))
                changes += tombstone
            }

            /** The copy's content now lives at [target], recorded right away with its real checksum. */
            fun copyIsNowAt(target: Path, key: String) {
                val stat = FileOps.stat(target) ?: throw IOException("the file vanished while it was being moved")
                val entry = Entry(relative(target), false, false, stat.size, copyEntry.mtime, copyEntry.hash, bumped(store[key]))
                store.put(LocalEntry(entry, stat.size, stat.mtime))
                changes += entry
                written = target
            }

            when (choice) {
                ConflictChoice.KEEP_ORIGINAL -> {
                    touch(copyKey)
                    moveToTrash(copy, copyEntry)
                    copyIsGone()
                }
                ConflictChoice.KEEP_COPY -> {
                    if (originalStat != null && !originalStat.isFile) throw IOException("a folder has the file's name")
                    Files.createDirectories(tmpDir)
                    touch(copyKey)
                    touch(originalKey)
                    // The copy is moved aside first. If it cannot be moved (it is open in another
                    // program), nothing has changed yet and the file it would replace is untouched.
                    val aside = FileOps.firstFree(tmpDir.resolve("resolve-${now}.part"))
                    Files.move(copy, aside)
                    var trashed: Path? = null
                    try {
                        if (originalStat != null) {
                            val known = store[originalKey]?.entry?.takeIf { it.isLiveFile }
                            trashed = moveToTrash(original, known ?: Entry(name.original, false, false, originalStat.size, originalStat.mtime, "", emptyMap()))
                        }
                        Files.createDirectories(original.parent)
                        Files.move(aside, original)
                    } catch (e: IOException) {
                        // Everything goes back where it was: the file out of the trash, the copy
                        // under its own name. The choice can then be made again.
                        try {
                            val inTrash = trashed
                            if (inTrash != null && FileOps.stat(original) == null) {
                                Files.move(inTrash, original)
                                recentTrash.values.removeIf { it == inTrash }
                                trashStats = null
                            }
                        } catch (_: IOException) {
                        }
                        try {
                            if (FileOps.stat(copy) == null) Files.move(aside, copy)
                        } catch (_: IOException) {
                        }
                        requestScan()
                        throw e
                    }
                    copyIsNowAt(original, originalKey)
                    copyIsGone()
                }
                ConflictChoice.KEEP_BOTH -> {
                    val free = if (originalStat == null) original else FileOps.firstFree(original)
                    val freeKey = pathKey(relative(free))
                    touch(copyKey)
                    touch(freeKey)
                    Files.createDirectories(free.parent)
                    Files.move(copy, free)
                    copyIsNowAt(free, freeKey)
                    copyIsGone()
                }
            }
            store.flush()
            publish(changes)
            session?.wake()
        }
        written?.let { listener.onFileWritten(it) }
        requestScan()
        stateChanged()
    }

    // ---- a large deletion waits for the user ----

    // Guarded by lock. Once a deletion is held, it stays held until the user decides or the
    // files are back: nothing else (new files, time passing, a restart) may let it through.
    private var heldDeletion: MassDeletion? = null

    /** The paths whose deletion waits for the user. Kept on disk, so a restart changes nothing. */
    private val heldKeys = LinkedHashSet<String>()

    /** The paths whose deletion the user confirmed, and no others. Recorded by the next scan. */
    private val approvedKeys = HashSet<String>()
    private val heldFile: Path = config.stateDir.resolve("held-deletion")

    private fun readHeld() {
        try {
            if (!Files.exists(heldFile)) return
            for (line in String(Files.readAllBytes(heldFile), Charsets.UTF_8).lines()) {
                when {
                    line.startsWith("H\t") -> heldKeys += line.substring(2)
                    line.startsWith("A\t") -> approvedKeys += line.substring(2)
                }
            }
        } catch (_: IOException) {
        }
    }

    /** Lock held. */
    private fun saveHeld() {
        try {
            if (heldKeys.isEmpty() && approvedKeys.isEmpty()) {
                Files.deleteIfExists(heldFile)
            } else {
                val text = heldKeys.joinToString("") { "H\t$it\n" } + approvedKeys.joinToString("") { "A\t$it\n" }
                io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile.write(heldFile, text.toByteArray(Charsets.UTF_8))
            }
        } catch (_: IOException) {
        }
    }

    /** Lock held. What the held paths amount to, for the user; null if no file's deletion is held. */
    private fun describeHeld(): MassDeletion? {
        val files = heldKeys.mapNotNull { store[it]?.entry }.filter { it.isLiveFile }
        return if (files.isEmpty()) null else MassDeletion(files.size, files.take(5).map { it.path })
    }

    init {
        // A deletion that was waiting when the app was closed is still waiting.
        readHeld()
        heldDeletion = describeHeld()
    }

    /** When and how many files were recorded as deleted lately, so that a slow large deletion is caught too. */
    private val recentDeletions = ArrayDeque<Pair<Long, Int>>()

    /** Paths that are missing here on purpose for now: they are being fetched back from the other device. */
    private val refetchFile: Path = config.stateDir.resolve("refetch")
    private val refetch: HashSet<String> = readRefetch()

    private fun readRefetch(): HashSet<String> {
        val keys = HashSet<String>()
        try {
            if (Files.exists(refetchFile)) {
                keys += String(Files.readAllBytes(refetchFile), Charsets.UTF_8).lines().filter { it.isNotEmpty() }
            }
        } catch (_: IOException) {
        }
        return keys
    }

    /** Lock held. */
    private fun saveRefetch() {
        try {
            if (refetch.isEmpty()) {
                Files.deleteIfExists(refetchFile)
            } else {
                io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile.write(
                    refetchFile, refetch.joinToString("\n").toByteArray(Charsets.UTF_8),
                )
            }
        } catch (_: IOException) {
        }
    }

    /** Lock held. Files the user wanted back that the other device did not have. */
    private val notRestored = ArrayList<String>()

    private fun reportNotRestored() {
        val paths = locked { notRestored.toList().also { notRestored.clear() } }
        for (path in paths) listener.onActivity(ActivityKind.NOT_RESTORED, path)
    }

    /** Lock held. A path that was being fetched back is in place again (or no longer wanted). */
    private fun refetchDone(key: String) {
        if (refetch.remove(key) && refetch.isEmpty()) saveRefetch()
    }

    /** The large deletion that waits for a decision, or null. */
    fun massDeletion(): MassDeletion? = locked { heldDeletion }

    /**
     * The user confirmed: the files are deleted on the other device too (into its trash).
     * The confirmation covers exactly the paths that were held, not whatever vanishes later.
     */
    fun confirmMassDeletion() {
        locked {
            if (heldKeys.isEmpty()) return@locked
            approvedKeys += heldKeys
            heldKeys.clear()
            heldDeletion = null
            saveHeld()
        }
        requestScan()
        stateChanged()
    }

    /**
     * The user did not mean to delete the files: they are fetched back from the other device.
     * Works when the other device still has them; what it does not have stays deleted.
     */
    fun restoreMassDeletion() {
        locked {
            if (heldKeys.isEmpty()) return@locked
            refetch += heldKeys
            saveRefetch()
            heldKeys.clear()
            heldDeletion = null
            saveHeld()
            // During a connection each device only hears of the other's own changes, so this
            // device cannot tell what the other one holds. The connection is ended; the next
            // one starts with the other device's whole list, and the files are fetched from that.
            session?.shutdown()
        }
        requestScan()
        stateChanged()
    }

    /** Why the shared folder cannot be used, or null if it is fine. */
    fun folderProblem(): String? = folderProblem

    /** True once the folder at the configured path has been seen to be the right one, and it has not gone away since. */
    fun isFolderReady(): Boolean = folderProblem == null && acceptedId != null

    /**
     * Makes the folder that is now at the configured path the shared folder, after the user
     * confirmed it. The index starts empty, so the first sync merges this folder with the
     * other device's and deletes nothing.
     */
    fun adoptFolder() {
        scanMutex.lock()
        try {
            locked {
                // The other device knows this one by its old index. The connection is ended so
                // that the next one starts from a clean exchange of both indexes.
                session?.shutdown()
                store.reset()
                heldDeletion = null
                heldKeys.clear()
                approvedKeys.clear()
                saveHeld()
                recentDeletions.clear()
                refetch.clear()
                saveRefetch()
                recentTrash.clear()
                transferProblems.clear()
                planProblems = emptyMap()
            }
            Files.deleteIfExists(stateMarker)
            checkFolder()
        } finally {
            scanMutex.unlock()
        }
        requestScan()
    }

    /**
     * Checks that the configured path holds the folder this index describes, creating
     * folder and id on first use. Returns false, and remembers why, if it does not.
     */
    private fun checkFolder(): Boolean {
        var unreadable = false
        folderProblem = try {
            val indexEmpty = locked { store.size == 0 }
            val expected = readId(stateMarker)
            // A folder that exists but cannot be examined right now is not a missing folder.
            val rootStat = if (FileOps.exists(root)) {
                FileOps.stat(root) ?: throw IOException("cannot be read")
            } else {
                null
            }
            if (expected == null && indexEmpty) {
                // First use: no folder has been chosen yet and nothing is known about any
                // folder, so nothing can be deleted by mistake. The folder is created and marked.
                Files.createDirectories(root)
                prepareMetaDir()
                val id = readId(folderMarker) ?: newId().also { AtomicFile.write(folderMarker, it.toByteArray()) }
                AtomicFile.write(stateMarker, id.toByteArray())
                acceptedId = id
                null
            } else if (expected == null) {
                // There is an index but no record of which folder it describes. That is never
                // a reason to trust whatever folder is in place now.
                "the record of the shared folder is missing"
            } else if (rootStat == null || !rootStat.isDir) {
                // Also when the index is empty: a folder was chosen once, and its replacement is not it.
                "shared folder is missing"
            } else if (readId(folderMarker) == expected) {
                acceptedId = expected
                null
            } else {
                "shared folder was replaced by another folder"
            }
        } catch (e: IOException) {
            unreadable = true
            "shared folder cannot be used: ${e.message}"
        }
        folderUnreadable = unreadable
        if (folderProblem != null) acceptedId = null
        return folderProblem == null
    }

    /** The id of the folder that the last full check accepted. */
    @Volatile
    private var acceptedId: String? = null

    /** True if the folder exists but could not be examined (as opposed to being gone or replaced). */
    @Volatile
    private var folderUnreadable = false

    private fun folderProblemEntry(): Problem = Problem(
        "", if (folderUnreadable) ProblemKind.UNREADABLE else ProblemKind.FOLDER_MISSING, folderProblem ?: "",
    )

    // New or changed files are being read right now / were too fresh to read in the last scan.
    @Volatile
    private var hashing = false

    @Volatile
    private var settling = false

    /**
     * A quick look, made right before anything on disk is changed or believed: is the folder
     * at the configured place still the one that was accepted? The folder can be renamed or
     * swapped at any moment, also in the middle of a scan or a transfer.
     */
    private fun folderStillOurs(): Boolean {
        val expected = acceptedId
        if (expected != null && folderProblem == null) {
            if (readId(folderMarker) == expected) return true
            Thread.sleep(150) // one more look, in case the small file was only briefly unreadable
            if (readId(folderMarker) == expected) return true
            folderProblem = "shared folder was moved or replaced"
            folderUnreadable = false
            acceptedId = null
        }
        locked { scanProblems = mapOf("" to folderProblemEntry()) }
        stateChanged()
        return false
    }

    private fun readId(file: Path): String? = try {
        String(Files.readAllBytes(file)).trim().takeIf { it.length in 8..64 }
    } catch (_: IOException) {
        null
    }

    private fun newId(): String = java.util.UUID.randomUUID().toString()

    // ---- the trash, as the apps show it -------------------------------------------------

    @Volatile
    private var trashStats: TrashStats? = null

    // ---- how long the trash is kept, and how big it may grow ----

    private val policyFile: Path = config.stateDir.resolve("trash-policy")

    @Volatile
    private var policy: TrashPolicy = readPolicy()

    @Volatile
    private var trashLimitCheckNeeded = false

    private fun readPolicy(): TrashPolicy {
        val fallback = TrashPolicy(config.trashDays.coerceIn(1, 3650), 0)
        return try {
            if (!Files.exists(policyFile)) return fallback
            val values = String(Files.readAllBytes(policyFile), Charsets.UTF_8).lines()
                .mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
                .toMap()
            TrashPolicy(values["days"]?.toIntOrNull() ?: fallback.days, values["maxBytes"]?.toLongOrNull() ?: 0)
        } catch (_: Exception) {
            fallback
        }
    }

    fun trashPolicy(): TrashPolicy = policy

    /** Changes how long and how much the trash keeps, remembers it, and tidies the trash accordingly at once. */
    @Throws(IOException::class)
    fun setTrashPolicy(newPolicy: TrashPolicy) {
        trashLock.lock()
        try {
            io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile.write(
                policyFile,
                "days=${newPolicy.days}\nmaxBytes=${newPolicy.maxBytes}\n".toByteArray(Charsets.UTF_8),
            )
            policy = newPolicy
            cleanOldFiles()
        } finally {
            trashLock.unlock()
        }
        stateChanged()
    }

    // When each file went into the trash. The trash folder only tells the day, so the times are
    // kept in the app's own data; a file without a recorded time counts as the oldest of its day.
    private val trashTimesFile: Path = config.stateDir.resolve("trash-times")
    private val trashTimes: HashMap<String, Long> by lazy {
        val times = HashMap<String, Long>()
        try {
            if (Files.exists(trashTimesFile)) {
                for (line in String(Files.readAllBytes(trashTimesFile), Charsets.UTF_8).lines()) {
                    val tab = line.indexOf('\t')
                    if (tab > 0) line.substring(0, tab).toLongOrNull()?.let { times[line.substring(tab + 1)] = it }
                }
            }
        } catch (_: IOException) {
        }
        times
    }

    /** Remembers that [file] went into the trash just now. */
    private fun noteTrashed(file: Path) {
        val id = trashDir.relativize(file).joinToString("/") { it.toString() }
        val now = config.clock()
        synchronized(trashTimesFile) {
            trashTimes[id] = now
            try {
                Files.createDirectories(trashTimesFile.parent)
                Files.write(
                    trashTimesFile, "$now\t$id\n".toByteArray(Charsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND,
                )
            } catch (_: IOException) {
            }
        }
    }

    /** Forgets the times of files that are no longer in the trash. */
    private fun pruneTrashTimes(present: Set<String>) {
        synchronized(trashTimesFile) {
            if (trashTimes.keys.all { it in present }) return
            trashTimes.keys.retainAll(present)
            try {
                if (trashTimes.isEmpty()) {
                    Files.deleteIfExists(trashTimesFile)
                } else {
                    io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile.write(
                        trashTimesFile,
                        trashTimes.entries.joinToString("") { "${it.value}\t${it.key}\n" }.toByteArray(Charsets.UTF_8),
                    )
                }
            } catch (_: IOException) {
            }
        }
    }

    private fun trashedAt(item: TrashItem): Long =
        synchronized(trashTimesFile) { trashTimes[item.id] } ?: try {
            LocalDate.parse(item.day).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        } catch (_: Exception) {
            0L
        }

    /** One at a time for everything that tidies or changes the trash. Taken before the engine lock, never after it. */
    private val trashLock = ReentrantLock()
    private val trashRecheckWaiting = java.util.concurrent.atomic.AtomicBoolean()

    /** Deletes the files that have been in the trash longest until it fits the size limit. */
    private fun enforceTrashLimit() {
        trashLock.lock()
        try {
            trashLimitCheckNeeded = false
            val limit = policy.maxBytes
            if (limit <= 0 || !folderStillOurs()) return
            val items = trashItems()
            pruneTrashTimes(items.mapTo(HashSet()) { it.id })
            var total = items.sumOf { it.size }
            if (total <= limit) return
            val now = config.clock()
            var spared = false
            for (item in items.sortedWith(compareBy<TrashItem> { trashedAt(it) }.thenBy { it.originalPath.lowercase() })) {
                if (total <= limit) break
                val file = trashFile(item.id) ?: continue
                // A file that went into the trash a moment ago may be on its way back under a new
                // name (a rename or move made on the other device). It is left alone for now and
                // the limit is applied again shortly, instead of fetching the file over the network.
                val justTrashed = now - trashedAt(item) in 0 until config.renameGraceMs
                if (justTrashed && locked { recentTrash.containsValue(file) }) {
                    spared = true
                    continue
                }
                try {
                    Files.deleteIfExists(file)
                } catch (_: IOException) {
                    FileOps.deleteTree(file)
                }
                if (!Files.exists(file)) total -= item.size
                locked { recentTrash.values.removeIf { it == file } }
                removeEmptyTrashFolders(file.parent)
            }
            trashStats = null
            if (spared && total > limit) {
                trashLimitCheckNeeded = true
                // One reminder at a time, however many scans run while the files are being spared.
                if (trashRecheckWaiting.compareAndSet(false, true)) {
                    later(config.renameGraceMs + 1_000) {
                        trashRecheckWaiting.set(false)
                        requestScan()
                    }
                }
            }
        } finally {
            trashLock.unlock()
        }
    }

    // ---- where the storage goes ----

    private class Unfinished(val file: Path, val size: Long, val fresh: Boolean)

    private fun unfinished(): List<Unfinished> {
        if (folderProblem != null || !Files.isDirectory(tmpDir)) return emptyList()
        val recent = config.clock() - SHARE_IMPORT_GRACE_MS
        return try {
            Files.list(tmpDir).use { files ->
                val receivingNow = activeTemp
                files.collect(java.util.stream.Collectors.toList()).mapNotNull { file ->
                    val stat = FileOps.stat(file) ?: return@mapNotNull null
                    if (stat.isDir) return@mapNotNull null
                    // Not unfinished: the file being received right now, and a file that is being
                    // copied in from the share menu (or moved by a choice the user just made).
                    if (file == receivingNow || stat.mtime > recent && !file.fileName.toString().matches(DOWNLOAD_PART)) {
                        return@mapNotNull null
                    }
                    Unfinished(file, stat.size, fresh = false)
                }
            }
        } catch (_: Exception) {
            emptyList() // also a folder that changes while it is being listed
        }
    }

    fun storage(): StorageInfo {
        var files = 0
        var bytes = 0L
        locked {
            for (local in store.all()) {
                if (local.entry.isLiveFile) {
                    files++
                    bytes += local.entry.size
                }
            }
        }
        val partial = unfinished()
        val free = if (folderProblem != null) -1 else FileOps.usableSpace(root).let { if (it == Long.MAX_VALUE) -1 else it }
        return StorageInfo(files, bytes, trashStats(), partial.size, partial.sumOf { it.size }, free)
    }

    /**
     * Deletes transfers that were cut off. They would have been continued from where they
     * stopped; after this the files are fetched from the start. Returns false, and deletes
     * nothing, while a file is being received.
     */
    fun deleteUnfinished(): Boolean {
        if (!folderStillOurs()) return false
        if (!pullMutex.tryLock()) return false
        try {
            for (item in unfinished()) if (!item.fresh) FileOps.deleteTree(item.file)
        } finally {
            pullMutex.unlock()
        }
        stateChanged()
        return true
    }

    /** Number of files in the trash and their total size. Counted once and remembered until the trash changes. */
    fun trashStats(): TrashStats {
        trashStats?.let { return it }
        val items = trashItems()
        trashStatsCountedAt = config.clock()
        return TrashStats(items.size, items.sumOf { it.size }).also { trashStats = it }
    }

    @Volatile
    private var trashStatsCountedAt = 0L

    /** Every file in the trash, newest day first. */
    fun trashItems(): List<TrashItem> {
        if (folderProblem != null || !Files.isDirectory(trashDir)) return emptyList()
        val items = ArrayList<TrashItem>()
        try {
            Files.walkFileTree(trashDir, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                    val parts = trashDir.relativize(file).map { it.toString() }
                    if (parts.size < 2) return FileVisitResult.CONTINUE // not inside a day's folder
                    val day = parts[0]
                    var inside = parts.drop(1)
                    var name = inside.last()
                    val madeUpName = inside.first() == TRASH_MISC ||
                        // The old folder name could also be a folder of the user's own; only a file
                        // named "<time in milliseconds>-<name>" directly in it is one of ours.
                        (inside.first() == TRASH_MISC_OLD && inside.size == 2 && Regex("\\d{12,}-.+").matches(name))
                    if (madeUpName) {
                        // Stored under a made-up name "<time>-<name>" because its own path was taken.
                        name = name.substringAfter('-', name)
                        inside = listOf(name)
                    }
                    items += TrashItem(parts.joinToString("/"), name, inside.dropLast(1).plus(name).joinToString("/"), day, attrs.size())
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            })
        } catch (_: IOException) {
        }
        items.sortWith(compareByDescending<TrashItem> { it.day }.thenBy { it.originalPath.lowercase() })
        return items
    }

    /** Deletes the given files from the trash for good. Returns how many were deleted. */
    fun deleteFromTrash(ids: Collection<String>): Int {
        if (!folderStillOurs()) return 0
        var deleted = 0
        trashLock.lock()
        try {
            for (id in ids) {
                val file = trashFile(id) ?: continue
                try {
                    if (Files.deleteIfExists(file)) deleted++
                } catch (_: IOException) {
                    FileOps.deleteTree(file) // clears a read-only flag if that was the reason
                    if (!Files.exists(file)) deleted++
                }
                locked { recentTrash.values.removeIf { it == file } }
                removeEmptyTrashFolders(file.parent)
            }
            trashStats = null
        } finally {
            trashLock.unlock()
        }
        stateChanged()
        return deleted
    }

    /** Deletes everything in the trash for good. */
    fun emptyTrash(): Boolean {
        if (!folderStillOurs()) return false
        trashLock.lock()
        val emptied = try {
            locked { recentTrash.clear() }
            try {
                if (Files.isDirectory(trashDir)) {
                    for (day in FileOps.list(trashDir)) FileOps.deleteTree(day)
                }
            } catch (_: IOException) {
            }
            trashStats = null
            val left = trashItems()
            pruneTrashTimes(left.mapTo(HashSet()) { it.id })
            left.isEmpty() // false if something could not be deleted, for example a file that is open
        } finally {
            trashLock.unlock()
        }
        stateChanged()
        return emptied
    }

    /**
     * Puts a file from the trash back where it was. If something else has that name now, the
     * restored file gets a number after its name. Returns the path it was restored to; from
     * there it is synced to the other device like any new file.
     */
    @Throws(IOException::class)
    fun restoreFromTrash(id: String): String {
        if (!folderStillOurs()) throw IOException("the shared folder is not available")
        trashLock.lock()
        val target = try {
            val file = trashFile(id) ?: throw IOException("not in the trash")
            val item = trashItems().firstOrNull { it.id == id } ?: throw IOException("not in the trash")
            val wanted = if (Names.isValidRelPath(item.originalPath)) item.originalPath else item.name
            val restored = locked {
                val free = FileOps.firstFree(resolve(wanted))
                Files.createDirectories(free.parent)
                touch(pathKey(relative(free)))
                Files.move(file, free)
                recentTrash.values.removeIf { it == file }
                free
            }
            removeEmptyTrashFolders(file.parent)
            trashStats = null
            restored
        } finally {
            trashLock.unlock()
        }
        listener.onFileWritten(target)
        requestScan()
        stateChanged()
        return relative(target)
    }

    /** The file an id names, but only if it really is a file inside the trash. */
    private fun trashFile(id: String): Path? {
        if (id.isEmpty() || id.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        val file = trashDir.resolve(id).normalize()
        if (!file.startsWith(trashDir) || file == trashDir) return null
        return file.takeIf { Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) }
    }

    private fun removeEmptyTrashFolders(start: Path?) {
        var dir = start
        while (dir != null && dir != trashDir && dir.startsWith(trashDir)) {
            try {
                Files.delete(dir) // fails, and stops the loop, if the folder is not empty
            } catch (_: IOException) {
                return
            }
            dir = dir.parent
        }
    }

    /** A copy of the index, for tests and diagnostics. */
    fun entries(): List<Entry> = locked { store.all().map { it.entry } }

    /** True when connected and nothing is left to do. */
    fun isIdle(): Boolean = locked { session?.idle == true }

    /**
     * Runs the sync session over an authenticated [link] and returns when the
     * connection ends. One session at a time; a new one replaces the old.
     */
    fun runSession(link: Link, peerName: String, peerFeatures: Int = 1) {
        if (closed) return
        val current = Session(link, peerName, peerFeatures)
        val visitor = guest
        // The guest hears of the connection before the first message can arrive, and it does not
        // wait for the scan below: a file sent to this device can start arriving at once.
        try {
            visitor?.sessionStarted(current)
        } catch (_: Exception) {
        }
        current.startIo()
        try {
            scan()
            if (closed || folderProblem != null) return // no syncing with a missing or foreign folder
            val started = locked {
                if (closed) {
                    false // closed while scanning: the index is no longer usable
                } else {
                    session?.shutdown()
                    session = current
                    current.sendIndex(store.all().map { it.entry }, full = true)
                    true
                }
            }
            if (!started) return
            stateChanged()
            current.startWorker()
            current.done.await()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            current.shutdown()
            try {
                visitor?.sessionEnded(current)
            } catch (_: Exception) {
            }
            locked {
                if (session === current) {
                    session = null
                    // These describe the session that just ended; the next one finds them again if they persist.
                    transferProblems.clear()
                    planProblems = emptyMap()
                }
            }
            stateChanged()
        }
    }

    /** Ends the current session, if any. */
    fun disconnect() {
        locked { session }?.shutdown()
    }

    override fun close() {
        closed = true
        timer.shutdownNow()
        disconnect()
        scannerThread?.interrupt()
        scanMutex.lock()
        try {
            locked { store.close() }
        } finally {
            scanMutex.unlock()
        }
    }

    // ------------------------------------------------------------------ scanning

    private class Seen(val path: String, val isDir: Boolean, val size: Long, val mtime: Long)

    /**
     * Walks the folder and records what changed since the last scan. Returns
     * true if the index changed. Safe to call from any thread; scans never overlap.
     */
    fun scan(): Boolean {
        scanMutex.lock()
        val covers = scanRequestedGen.get() // requests made up to here are answered by this scan
        try {
            if (closed) return false
            val changed = try {
                doScan()
            } catch (e: Exception) {
                // For example the index could not be written (disk full). Nothing was lost:
                // the disk is unchanged and the next scan sees the same changes again.
                locked { scanProblems = mapOf("" to Problem("", ProblemKind.INTERNAL, e.message ?: e.javaClass.simpleName)) }
                scanIncomplete = true
                false
            }
            if (trashLimitCheckNeeded) {
                try {
                    enforceTrashLimit()
                } catch (_: Exception) {
                }
            }
            // Without a change there is nothing new to plan; waking the worker anyway would
            // make the status flip to "syncing" and back on every periodic scan.
            if (changed) locked { session }?.wake()
            if (covers > scanServedGen) scanServedGen = covers // before the state is told: this scan is done
            stateChanged()
            return changed
        } finally {
            if (covers > scanServedGen) scanServedGen = covers
            scanMutex.unlock()
        }
    }

    private fun doScan(): Boolean {
        if (!checkFolder()) {
            // Never read a missing or swapped folder as "everything was deleted".
            locked { scanProblems = mapOf("" to folderProblemEntry()) }
            scanIncomplete = false
            return false
        }
        prepareMetaDir()

        val seen = LinkedHashMap<String, Seen>()
        val problems = LinkedHashMap<String, Problem>()
        var walkComplete = true
        val walkStarted = locked { generation }

        fun note(item: Seen) {
            if (!Names.isValidRelPath(item.path)) {
                problems[item.path] = Problem(item.path, ProblemKind.INVALID_NAME, "name cannot be synced")
                return
            }
            if (config.warnWindowsNames) {
                // The file is synced as far as possible, but the user is told here, on the device
                // where the name can be fixed, that the computer cannot store it.
                val reason = Names.windowsProblem(item.path)
                if (reason != null) problems[item.path] = Problem(item.path, ProblemKind.INVALID_NAME, reason)
            }
            val key = pathKey(item.path)
            val earlier = seen[key]
            if (earlier != null) {
                problems[item.path] = Problem(
                    item.path, ProblemKind.NAME_COLLISION, "differs from \"${earlier.path}\" only by letter case",
                )
            } else {
                seen[key] = item
            }
        }

        try {
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir == root) return FileVisitResult.CONTINUE
                    val rel = relative(dir)
                    if (Names.isIgnored(rel)) return FileVisitResult.SKIP_SUBTREE
                    note(Seen(rel, true, 0, 0))
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val rel = relative(file)
                    if (attrs.isRegularFile && !Names.isIgnored(rel)) {
                        note(Seen(rel, false, attrs.size(), attrs.lastModifiedTime().toMillis()))
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    if (exc !is NoSuchFileException) {
                        walkComplete = false
                        val rel = relative(file)
                        problems[rel] = Problem(rel, ProblemKind.UNREADABLE, exc.message ?: "cannot be read")
                    }
                    return FileVisitResult.CONTINUE
                }
            })
        } catch (e: IOException) {
            walkComplete = false
            problems[""] = Problem("", ProblemKind.UNREADABLE, e.message ?: "folder cannot be read")
        }

        // The folder may have been moved away or swapped while it was being walked. What the
        // walk saw (and above all what it did not see) then says nothing about the shared folder.
        if (!folderStillOurs()) {
            scanIncomplete = false
            return false
        }

        var changed = false
        var incomplete = !walkComplete
        val toHash = ArrayList<Pair<Seen, LocalEntry?>>()
        val now = config.clock()

        // Directories and deletions are recorded together and sent as one batch,
        // so the other device sees a removed directory together with its contents.
        locked {
            val batch = ArrayList<Entry>()
            try {
            for ((key, item) in seen) {
                if (touchedSince(key, walkStarted)) {
                    incomplete = true
                    continue
                }
                var current = store[key]
                if (current != null && !current.entry.deleted && current.entry.path != item.path &&
                    current.entry.path.substringAfterLast('/') == item.path.substringAfterLast('/')
                ) {
                    // Only a folder further up changed its letter case. That folder's own entry
                    // carries the rename; this entry just notes the new spelling, quietly.
                    current = LocalEntry(current.entry.copy(path = item.path), current.diskSize, current.diskMtime)
                    store.put(current)
                }
                if (item.isDir) {
                    if (current == null || !current.entry.isLiveDir || current.entry.path != item.path) {
                        val entry = Entry(item.path, true, false, 0, now, "", bumped(current))
                        store.put(LocalEntry(entry, 0, 0))
                        batch += entry
                    }
                } else {
                    val same = current != null && current.entry.isLiveFile &&
                        current.diskSize == item.size && current.diskMtime == item.mtime &&
                        current.entry.path == item.path
                    if (!same) toHash += item to current
                }
            }
            // A deletion is only believed after a complete walk, and after checking
            // again that the path really is gone.
            if (walkComplete) {
                if (refetch.isNotEmpty() && refetch.removeAll { seen.containsKey(it) }) saveRefetch()
                val gone = ArrayList<LocalEntry>()
                var liveFiles = 0
                for (current in store.all()) {
                    val entry = current.entry
                    if (entry.isLiveFile) liveFiles++
                    if (entry.deleted || seen.containsKey(entry.key)) continue
                    if (touchedSince(entry.key, walkStarted)) continue
                    if (entry.key in refetch) continue // being fetched back from the other device
                    if (FileOps.stat(resolve(entry.path)) != null) continue
                    gone += current
                }
                val toRecord = ArrayList<LocalEntry>()
                var heldChanged = false
                // What the user confirmed is recorded, and only that.
                val unconfirmed = ArrayList<LocalEntry>()
                for (current in gone) if (current.entry.key in approvedKeys) toRecord += current else unconfirmed += current
                if (approvedKeys.isNotEmpty()) {
                    approvedKeys.clear() // whatever of it is not gone any more is back in the folder
                    recentDeletions.clear() // the user said yes; the count starts over
                    heldChanged = true
                }
                if (unconfirmed.any { it.entry.isLiveFile && it.entry.key in heldKeys }) {
                    // A deletion is already waiting for the user. It keeps waiting whatever else
                    // happens in the folder, and anything else that vanishes meanwhile waits with it.
                    val keys = unconfirmed.map { it.entry.key }
                    if (keys.size != heldKeys.size || !heldKeys.containsAll(keys)) {
                        heldKeys.clear()
                        heldKeys += keys
                        heldChanged = true
                    }
                } else {
                    if (heldKeys.isNotEmpty()) {
                        heldKeys.clear() // the held files are back
                        heldChanged = true
                    }
                    // Files that were only moved or renamed show up as just as many new files; what
                    // counts is how many more vanished than appeared.
                    val goneFiles = unconfirmed.count { it.entry.isLiveFile }
                    val newFiles = toHash.count { (_, known) -> known == null || !known.entry.isLiveFile }
                    val net = goneFiles - newFiles
                    // Deleting many files takes a while, and a scan may run in the middle of it. What was
                    // recorded as deleted in the last minutes counts too, so a deletion that arrives in
                    // small pieces is stopped as soon as the pieces add up.
                    recentDeletions.removeAll { it.first < now - MASS_DELETE_WINDOW_MS || it.first > now }
                    val recent = recentDeletions.sumOf { it.second }
                    val large = net > 0 && net + recent >= config.massDeleteMinFiles &&
                        (net + recent) * 100L >= (liveFiles + recent).toLong() * config.massDeletePercent
                    if (large) {
                        heldKeys += unconfirmed.map { it.entry.key }
                        heldChanged = true
                    } else {
                        if (net > 0) recentDeletions += now to net
                        toRecord += unconfirmed
                    }
                }
                heldDeletion = describeHeld()
                if (heldChanged) saveHeld()
                for (current in toRecord) {
                    val entry = current.entry
                    val tombstone = Entry(entry.path, entry.isDir, true, 0, now, "", bumped(current))
                    store.put(LocalEntry(tombstone, 0, 0))
                    batch += tombstone
                }
            }
            } finally {
                // Also when writing the index failed half-way: what did get recorded must reach
                // the other device now, because a later scan will not see it as a change.
                if (batch.isNotEmpty()) {
                    changed = true
                    try {
                        store.flush()
                    } catch (_: IOException) {
                    }
                    publish(batch)
                }
            }
        }

        var waitingToSettle = false
        hashing = toHash.isNotEmpty()
        if (hashing) stateChanged()
        try {
        for ((item, planned) in toHash) {
            if (closed) break
            val path = resolve(item.path)
            val age = config.clock() - item.mtime
            // A time stamp slightly in the future (a clock correction) counts as fresh too.
            if (age > -config.settleMs && age < config.settleMs) {
                incomplete = true // possibly still being written
                waitingToSettle = true
                continue
            }
            val hash = try {
                FileOps.sha256(path)
            } catch (_: NoSuchFileException) {
                continue
            } catch (e: IOException) {
                problems[item.path] = Problem(item.path, ProblemKind.UNREADABLE, e.message ?: "cannot be read")
                incomplete = true
                continue
            }
            val after = FileOps.stat(path)
            if (after == null || !after.isFile || after.size != item.size || after.mtime != item.mtime) {
                incomplete = true // changed while it was being read
                continue
            }
            if (!folderStillOurs()) {
                scanIncomplete = false
                return changed
            }
            locked {
                val current = store[pathKey(item.path)]
                if (current !== planned || touchedSince(pathKey(item.path), walkStarted)) {
                    incomplete = true // the sync side touched this path meanwhile
                } else if (current != null && current.entry.isLiveFile &&
                    current.entry.hash == hash && current.entry.path == item.path
                ) {
                    // Touched but identical content: nothing to tell the other device.
                    store.put(LocalEntry(current.entry, item.size, item.mtime))
                } else {
                    val entry = Entry(item.path, false, false, item.size, item.mtime, hash, bumped(current))
                    store.put(LocalEntry(entry, item.size, item.mtime))
                    store.flush()
                    publish(listOf(entry))
                    changed = true
                }
            }
        }
        } finally {
            hashing = false
            settling = waitingToSettle
        }

        locked {
            scanProblems = problems
            touched.values.removeIf { it <= walkStarted } // no later scan can be older than this one
        }
        // The user may have tidied the trash by hand, so its size is counted again now and then,
        // but not after every scan: counting walks the whole trash.
        if (now - trashStatsCountedAt !in 0 until 60_000) trashStats = null
        scanIncomplete = incomplete
        return changed
    }

    /** Marks a path as changed on disk by the sync side. Lock held. */
    private fun touch(key: String) {
        touched[key] = ++generation
    }

    private fun touchedSince(key: String, walkStarted: Long): Boolean = (touched[key] ?: 0L) > walkStarted

    private fun bumped(current: LocalEntry?): Version =
        Versions.bump(current?.entry?.version ?: emptyMap(), store.actorId)

    private fun scannerLoop() {
        try {
            cleanOldFiles()
        } catch (_: Exception) {
            // Whatever goes wrong with tidying up, the scanner itself must start.
        }
        var lastCleanup = config.clock()
        // A file that keeps changing, or stays locked, makes every scan "incomplete". The repeat
        // scans then come further and further apart instead of walking the folder every two seconds.
        val firstRepeat = maxOf(config.settleMs, 200L)
        var repeatDelay = firstRepeat
        var repeatPending = false
        // One scan right away, also without a connection: what changed while the app was
        // closed is then known (and shown) before the other device connects.
        requestScan()
        try {
            while (!closed) {
                // The wait for a repeat scan is also a wait for requests, so a new file is
                // noticed at once even while some other file stays locked.
                val wait = if (repeatPending) repeatDelay else config.scanIntervalMs
                val requested = scanRequests.poll(wait, TimeUnit.MILLISECONDS) != null
                if (closed) break
                if (requested) {
                    Thread.sleep(minOf(300L, config.settleMs)) // let a burst of changes finish
                    scanRequests.clear()
                } else if (!repeatPending && locked { session } == null && folderProblem == null) {
                    continue // nobody to tell; the next connection starts with a scan
                }
                try {
                    scan()
                    if (scanIncomplete) {
                        if (repeatPending && !requested) {
                            repeatDelay = minOf(repeatDelay * 2, maxOf(config.scanIntervalMs, repeatDelay))
                        }
                        repeatPending = true
                    } else {
                        repeatPending = false
                        repeatDelay = firstRepeat
                    }
                    if (config.clock() - lastCleanup > 24 * 3600 * 1000L) {
                        cleanOldFiles()
                        lastCleanup = config.clock()
                    }
                } catch (e: InterruptedException) {
                    throw e
                } catch (_: Exception) {
                    Thread.sleep(config.retryMs) // the scanner must never die; try again later
                }
            }
        } catch (_: InterruptedException) {
            // closing
        }
    }

    // ------------------------------------------------------------------ planning

    private sealed class Action(val key: String, val remote: Entry, val local: LocalEntry?) {
        class MakeDir(key: String, remote: Entry, local: LocalEntry?, val finalVersion: Version) : Action(key, remote, local)
        class Pull(
            key: String, remote: Entry, local: LocalEntry?, val finalVersion: Version, val conflict: Boolean,
        ) : Action(key, remote, local)
        class Delete(key: String, remote: Entry, local: LocalEntry?) : Action(key, remote, local)
    }

    /**
     * Compares the two indexes and returns what this device has to do. Changes
     * that need no disk work (both sides already agree on the content) are
     * recorded right here. Must be called with the lock held.
     */
    private fun plan(current: Session): List<Action> {
        // A session that is ending knows only a part of what the other device has. Files that were just
        // asked back would be taken for ones it does not have, and recorded as deleted on both devices.
        if (folderProblem != null || current.closing) return emptyList()
        val now = config.clock()
        current.blockedUntil.entries.removeIf { it.value <= now }
        val actions = ArrayList<Action>()
        val batch = ArrayList<Entry>()
        val problems = LinkedHashMap<String, Problem>()

        for ((key, remote) in current.remote) {
            if (current.blockedUntil.containsKey(key)) continue
            if (!Names.isValidRelPath(remote.path) || Names.isIgnored(remote.path)) continue
            if (remote.isLiveFile && !isHash(remote.hash)) continue
            val local = store[key]
            val mine = local?.entry
            var order = if (mine == null) Order.OLDER else Versions.compare(mine.version, remote.version)
            // The same version must mean the same content. If it does not (an index restored
            // from an old copy can hand out a version number twice), neither side can be
            // trusted over the other: it is handled like two independent changes.
            if (order == Order.EQUAL && mine != null && sameVersionButDifferent(mine, remote)) order = Order.CONCURRENT
            if (key in refetch && mine != null && !mine.deleted && !remote.deleted) {
                // The user asked for files that vanished here to be brought back. Whatever version
                // the other device holds is the one that still exists, so that one is fetched, also
                // when this device had a newer one before it vanished.
                if (FileOps.stat(resolve(mine.path)) == null) {
                    if (config.windowsNames && Names.windowsProblem(remote.path) != null) {
                        problems[key] = Problem(remote.path, ProblemKind.INVALID_NAME, Names.windowsProblem(remote.path)!!)
                        continue
                    }
                    // Unless the versions were equal, the result is a new version that both devices
                    // then agree on: the other device's content, known to be newer than either record.
                    val version = if (order == Order.EQUAL || order == Order.OLDER) remote.version
                    else Versions.bump(Versions.merge(mine.version, remote.version), store.actorId)
                    actions += if (remote.isDir) Action.MakeDir(key, remote, local, version)
                    else Action.Pull(key, remote, local, version, conflict = false)
                    continue
                }
                refetchDone(key) // it is back by other means; from here on it is an ordinary path
            }
            if (order == Order.EQUAL || order == Order.NEWER) continue

            if (!remote.deleted && config.windowsNames) {
                val reason = Names.windowsProblem(remote.path)
                if (reason != null) {
                    problems[key] = Problem(remote.path, ProblemKind.INVALID_NAME, reason)
                    continue
                }
            }

            if (order == Order.OLDER) {
                when {
                    remote.deleted ->
                        if (mine == null || mine.deleted) store.put(LocalEntry(remote, 0, 0))
                        else actions += Action.Delete(key, remote, local)
                    remote.isDir ->
                        if (mine != null && mine.isLiveDir) adoptSameContent(local, remote, remote.version)
                        else actions += Action.MakeDir(key, remote, local, remote.version)
                    mine != null && mine.isLiveFile && mine.hash == remote.hash ->
                        adoptSameContent(local, remote, remote.version)
                    else -> actions += Action.Pull(key, remote, local, remote.version, conflict = false)
                }
                continue
            }

            // Both devices changed this path without knowing of the other's change.
            mine!!
            val merged = Versions.merge(mine.version, remote.version)
            when {
                mine.deleted && remote.deleted -> {
                    val entry = mine.copy(version = merged)
                    store.put(LocalEntry(entry, 0, 0))
                    batch += entry
                }
                // A change beats a deletion: the side that deleted takes the file back.
                mine.deleted ->
                    if (remote.isDir) actions += Action.MakeDir(key, remote, local, merged)
                    else actions += Action.Pull(key, remote, local, merged, conflict = false)
                remote.deleted -> Unit
                mine.isDir != remote.isDir ->
                    problems[key] = Problem(mine.path, ProblemKind.TYPE_CONFLICT, "a file on one device, a folder on the other")
                mine.isDir || mine.hash == remote.hash -> {
                    val entry = mine.copy(version = merged)
                    store.put(LocalEntry(entry, local.diskSize, local.diskMtime))
                    batch += entry
                }
                // Different content on both sides. Only the losing side acts: it keeps its
                // own version as a conflict copy and takes the winner. The winner waits.
                remoteWins(mine, remote) -> actions += Action.Pull(key, remote, local, merged, conflict = true)
                else -> Unit
            }
        }

        if (refetch.isNotEmpty() && current.remoteReady) {
            // Only what the other device does not have at all is given up. Nothing is lost by
            // recording those as deleted (there is no other copy to delete), so they are not
            // asked about again; the user is told which files could not be brought back.
            val hopeless = refetch.filter { key ->
                val mine = store[key]?.entry
                val theirs = current.remote[key]
                mine == null || mine.deleted || theirs == null || theirs.deleted
            }
            if (hopeless.isNotEmpty()) {
                refetch.removeAll(hopeless.toSet())
                saveRefetch()
                for (key in hopeless) {
                    val mine = store[key]?.entry ?: continue
                    if (mine.deleted) continue
                    approvedKeys += key
                    if (mine.isLiveFile) notRestored += mine.path
                }
                saveHeld()
                requestScan()
            }
        }
        planProblems = problems
        // A transfer problem is only worth showing while that transfer is still wanted.
        val wanted = actions.mapTo(HashSet()) { it.key }
        transferProblems.keys.retainAll { it in wanted || current.blockedUntil.containsKey(it) }
        if (batch.isNotEmpty()) {
            store.flush()
            publish(batch)
        }
        // Order: make directories top-down, remove files, fetch files, remove directories bottom-up.
        return actions.sortedWith(
            compareBy<Action> { rank(it) }.thenBy {
                val depth = it.remote.path.count { c -> c == '/' }
                if (it is Action.Delete) -depth else depth
            }.thenBy { it.remote.path },
        )
    }

    private fun rank(action: Action): Int = when (action) {
        is Action.MakeDir -> 0
        is Action.Delete -> if (action.local?.entry?.isDir == true) 3 else 1
        is Action.Pull -> 2
    }

    /** The later modification wins; equal times are broken by the content hash so both sides agree. */
    private fun remoteWins(mine: Entry, remote: Entry): Boolean =
        remote.mtime > mine.mtime || (remote.mtime == mine.mtime && remote.hash > mine.hash)

    /** Both sides have the same content already: take over the remote entry without touching the data. */
    private fun adoptSameContent(local: LocalEntry, remote: Entry, version: Version) {
        var path = local.entry.path
        if (local.entry.path != remote.path) {
            // Same content under a name that differs by letter case: follow the rename on disk,
            // then record the name the disk really has, so the next scan sees nothing new.
            val oldName = local.entry.path.substringAfterLast('/')
            val newName = remote.path.substringAfterLast('/')
            if (oldName != newName) {
                // This file or folder itself was renamed by letter case on the other device.
                if (!folderStillOurs()) return
                touch(local.entry.key)
                val target = resolve(remote.path)
                if (!FileOps.rename(target.resolveSibling(oldName), target)) {
                    // For example the file is open in another program. Nothing is recorded, so the
                    // rename is tried again on a later pass instead of being forgotten.
                    return
                }
            }
            // If only a folder further up is spelled differently, nothing is renamed here:
            // that folder has its own entry, and this one just records the spelling on disk.
            path = onDisk(remote.path)
        }
        store.put(LocalEntry(remote.copy(path = path, version = version), local.diskSize, local.diskMtime))
    }

    /**
     * The relative path exactly as the file system spells it. On file systems that ignore
     * letter case this can differ from the spelling that was asked for.
     */
    // ------------------------------------------------------------------ applying

    private fun sameVersionButDifferent(mine: Entry, remote: Entry): Boolean = when {
        mine.deleted != remote.deleted -> true
        mine.deleted -> false
        mine.isDir != remote.isDir -> true
        mine.isDir -> false
        else -> mine.hash != remote.hash
    }

    private fun execute(current: Session, action: Action): Boolean = when {
        // Nothing is created, moved or deleted unless the folder is verified right now.
        !folderStillOurs() -> false
        else -> executeVerified(current, action)
    }

    private fun executeVerified(current: Session, action: Action): Boolean = when (action) {
        is Action.MakeDir -> locked { makeDir(action) }
        is Action.Delete -> {
            val done = locked { delete(action) }
            if (done) listener.onActivity(ActivityKind.DELETED, action.remote.path)
            done
        }
        is Action.Pull -> pull(current, action)
    }

    private fun makeDir(action: Action.MakeDir): Boolean {
        val local = store[action.key]
        if (local !== action.local) return false
        touch(action.key)
        val remote = action.remote
        val target = resolve(remote.path)
        val stat = FileOps.stat(target)
        if (stat != null && !stat.isDir) {
            val mine = local?.entry
            if (mine != null && mine.isLiveFile && matchesDisk(local, stat)) {
                moveToTrash(target, mine)
            } else {
                requestScan()
                return false
            }
        }
        Files.createDirectories(target)
        if (Names.isOwn(remote.path)) hide(remote.path)
        refetchDone(action.key)
        val entry = remote.copy(version = action.finalVersion)
        store.put(LocalEntry(entry, 0, 0))
        if (action.finalVersion != remote.version) publish(listOf(entry))
        return true
    }

    private fun delete(action: Action.Delete): Boolean {
        val local = store[action.key]
        if (local == null || local !== action.local) return false
        touch(action.key)
        val mine = local.entry
        val path = resolve(mine.path)
        val stat = FileOps.stat(path)
        if (stat != null) {
            if (mine.isLiveFile) {
                if (!matchesDisk(local, stat)) {
                    requestScan() // changed locally since the last scan: let the scan sort it out
                    return false
                }
                if (isErasedNote(path, mine, stat)) Files.deleteIfExists(path) else moveToTrash(path, mine)
            } else if (mine.isLiveDir) {
                if (!stat.isDir) {
                    requestScan()
                    return false
                }
                if (hasRealContent(path)) {
                    // Something still lives in the directory here, so it stays, and the other device gets it back.
                    val kept = mine.copy(version = Versions.bump(Versions.merge(mine.version, action.remote.version), store.actorId))
                    store.put(LocalEntry(kept, 0, 0))
                    store.flush()
                    publish(listOf(kept))
                    return true
                }
                moveToTrash(path, mine)
            }
        }
        store.put(LocalEntry(action.remote, 0, 0))
        store.flush()
        return true
    }

    /**
     * Held while a file is fetched and put in place. Temporary files are named after their
     * content, so a worker of a session that was just replaced and the worker of the new
     * session could otherwise write the same file at the same time.
     */
    private val pullMutex = ReentrantLock()

    /** The partly received file that is being written right now, if any. */
    @Volatile
    private var activeTemp: Path? = null

    private fun pull(current: Session, action: Action.Pull): Boolean {
        pullMutex.lockInterruptibly()
        try {
            if (current.closing) return false
            return pullLocked(current, action)
        } finally {
            activeTemp = null
            current.clearReceiving()
            pullMutex.unlock()
        }
    }

    private fun pullLocked(current: Session, action: Action.Pull): Boolean {
        val remote = action.remote
        val usable = FileOps.usableSpace(root)
        if (usable < remote.size + FREE_SPACE_MARGIN) {
            locked { transferProblems[action.key] = Problem(remote.path, ProblemKind.NO_SPACE, "not enough free space") }
            return false
        }
        // If a file sits where one of the target's folders should be, downloading is pointless:
        // the result could never be put in place. (The file itself is reported as a type conflict.)
        var ancestor = resolve(remote.path).parent
        while (ancestor != null && ancestor != root && ancestor.startsWith(root)) {
            val stat = FileOps.stat(ancestor)
            if (stat != null && !stat.isDir) {
                locked {
                    transferProblems[action.key] = Problem(remote.path, ProblemKind.TYPE_CONFLICT, "a file is in the way of its folder")
                }
                return false
            }
            ancestor = ancestor.parent
        }
        Files.createDirectories(tmpDir)
        val temp = tmpDir.resolve(remote.hash + ".part")
        activeTemp = temp
        val fromTrash = arrayOfNulls<Path>(1)
        if (!obtainLocally(remote, temp, fromTrash)) {
            if (!download(current, remote, temp)) return false
            if (FileOps.sha256(temp) != remote.hash) {
                Files.deleteIfExists(temp)
                throw IOException("received content does not match its checksum")
            }
        }
        val conflictCopy = arrayOfNulls<String>(1)
        val written = locked { commitPull(action, temp, conflictCopy) } ?: return false
        locked { transferProblems.remove(action.key) }
        val usedTrash = fromTrash[0]
        if (usedTrash != null) {
            // The content is back in the folder (a rename or move), so the trash copy is redundant.
            // It is removed only now, after the file is safely in place.
            locked { if (recentTrash[remote.hash] == usedTrash) recentTrash.remove(remote.hash) }
            try {
                Files.deleteIfExists(usedTrash)
                removeEmptyTrashFolders(usedTrash.parent)
                trashStats = null
            } catch (_: IOException) {
            }
        }
        listener.onFileWritten(written)
        val copy = conflictCopy[0]
        if (copy != null) {
            listener.onFileWritten(resolve(copy))
            listener.onActivity(ActivityKind.CONFLICT, copy)
        }
        listener.onActivity(ActivityKind.RECEIVED, remote.path)
        return true
    }

    /** Tries to produce the wanted content without the network: a renamed or moved file is already here. */
    private fun obtainLocally(remote: Entry, temp: Path, fromTrash: Array<Path?>): Boolean {
        try {
            val existing = FileOps.stat(temp)
            if (existing != null && existing.size == remote.size && FileOps.sha256(temp) == remote.hash) return true

            // A file this engine just moved to the trash (the other device renamed or moved it).
            // It is copied, not moved: the trash keeps its copy until the file is in place.
            val trashed = locked { recentTrash[remote.hash] }
            if (trashed != null) {
                val stat = FileOps.stat(trashed)
                if (stat != null && stat.isFile && stat.size == remote.size) {
                    Files.copy(trashed, temp, StandardCopyOption.REPLACE_EXISTING)
                    if (FileOps.sha256(temp) == remote.hash) {
                        fromTrash[0] = trashed
                        return true
                    }
                    Files.deleteIfExists(temp)
                }
            }

            val source = locked {
                store.all().firstOrNull {
                    it.entry.isLiveFile && it.entry.hash == remote.hash && it.entry.size == remote.size
                }?.let { resolve(it.entry.path) }
            } ?: return false
            Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING)
            if (FileOps.sha256(temp) == remote.hash) return true
            Files.deleteIfExists(temp)
        } catch (_: IOException) {
            // Fall back to the network.
        }
        return false
    }

    /** Fetches the content in chunks, continuing a partial download if one is there. */
    private fun download(current: Session, remote: Entry, temp: Path): Boolean {
        var offset = FileOps.stat(temp)?.size ?: 0L
        if (offset > remote.size) {
            Files.deleteIfExists(temp)
            offset = 0
        }
        FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND).use { out ->
            while (offset < remote.size) {
                val length = minOf(Wire.CHUNK_SIZE.toLong(), remote.size - offset).toInt()
                val response = current.request(remote.path, remote.hash, offset, length)
                if (response.status != Message.Response.OK) return false
                if (response.data.size != length) throw IOException("wrong chunk size")
                val buffer = ByteBuffer.wrap(response.data)
                while (buffer.hasRemaining()) out.write(buffer)
                offset += length
                current.noteProgress(remote.path, sending = false, done = offset, total = remote.size)
            }
            out.force(false)
        }
        return true
    }

    /**
     * Puts a fetched file in place. Returns the written path, or null if the
     * local state changed since planning (then nothing was touched and the
     * plan is made again). Must be called with the lock held.
     */
    private fun commitPull(action: Action.Pull, temp: Path, conflictCopy: Array<String?>): Path? {
        val remote = action.remote
        val local = store[action.key]
        if (local !== action.local) return null
        // The download may have taken long; the folder is verified again right before the file goes in.
        if (!folderStillOurs()) return null
        touch(action.key)
        val target = resolve(remote.path)
        val mine = local?.entry

        if (mine != null && mine.isLiveFile) {
            val currentPath = resolve(mine.path)
            val stat = FileOps.stat(currentPath)
            if (stat == null && action.key in refetch) {
                // Missing on purpose: this pull is what brings it back. Nothing to move aside.
            } else if (stat == null || !matchesDisk(local, stat)) {
                requestScan() // edited locally since the last scan
                return null
            } else if (action.conflict) {
                val copy = FileOps.firstFree(resolve(Names.conflictPath(mine.path, mine.mtime, config.deviceLabel)))
                Files.move(currentPath, copy)
                conflictCopy[0] = relative(copy)
            } else if (!Names.isOwn(mine.path)) {
                moveToTrash(currentPath, mine)
            }
            // A note is stored every few seconds while it is being written, and the tasks at every
            // change, so their earlier versions are replaced in place. In the trash they would pile
            // up, and an unlocked version of a note that has since been locked with a password would
            // stay readable there.
        } else if (mine != null && mine.isLiveDir) {
            val stat = FileOps.stat(target)
            if (stat != null) {
                if (!stat.isDir || hasRealContent(target)) {
                    planProblems = planProblems + (action.key to Problem(remote.path, ProblemKind.TYPE_CONFLICT, "a folder is in the way"))
                    requestScan()
                    return null
                }
                moveToTrash(target, mine)
            }
        } else if (FileOps.exists(target)) { // throws if the path cannot be examined: then nothing is replaced
            requestScan() // a file appeared here that the index does not know yet
            return null
        }

        // If the directory for this file is not there (this device had deleted it), it is
        // created now, and a scan records it so that both devices agree it exists again.
        val parentWasMissing = FileOps.stat(target.parent) == null
        Files.createDirectories(target.parent)
        if (parentWasMissing) requestScan()
        if (parentWasMissing && Names.isOwn(remote.path)) hide(remote.path)
        // The time is set and noted before the file is in its place. If some program saves its own
        // version there right after, that one is not taken for the file that arrived.
        FileOps.trySetMtime(temp, remote.mtime)
        val stat = FileOps.stat(temp) ?: throw IOException("the fetched file vanished")
        if (Names.isOwn(remote.path)) {
            FileOps.moveInto(temp, target)
        } else if (!FileOps.moveIfFree(temp, target)) {
            // Saved by some program after this device's version was moved aside: a change of its own.
            requestScan()
            return null
        }
        // Record the name as the disk spells it (an existing directory may differ in letter case).
        // The file's own name is the one just written: an older file at this place was moved
        // away above (to the trash or to a conflict copy), so no old spelling can remain.
        val entry = remote.copy(path = onDisk(remote.path), version = action.finalVersion)
        store.put(LocalEntry(entry, stat.size, stat.mtime))
        store.flush()
        refetchDone(action.key)
        if (action.finalVersion != remote.version) publish(listOf(entry))
        if (conflictCopy[0] != null) requestScan() // index the conflict copy
        return target
    }

    private fun matchesDisk(local: LocalEntry, stat: DiskStat): Boolean =
        stat.isFile && stat.size == local.diskSize && stat.mtime == local.diskMtime

    private fun hasRealContent(dir: Path): Boolean =
        FileOps.list(dir).any { !Names.isIgnoredName(it.fileName.toString()) }

    private fun moveToTrash(path: Path, entry: Entry): Path {
        val dayDir = trashDir.resolve(today().toString())
        var destination = FileOps.firstFree(dayDir.resolve(entry.path))
        try {
            Files.createDirectories(destination.parent)
        } catch (_: IOException) {
            // Something trashed earlier today has the name of one of the folders on the way
            // (a file "a" was trashed, and now "a/b.txt" is). Use a separate place instead.
            destination = FileOps.firstFree(dayDir.resolve(TRASH_MISC).resolve("${config.clock()}-${path.fileName}"))
            Files.createDirectories(destination.parent)
        }
        Files.move(path, destination)
        if (entry.isLiveFile && entry.hash.isNotEmpty()) recentTrash[entry.hash] = destination
        noteTrashed(destination)
        trashStats = null
        if (policy.maxBytes > 0) {
            trashLimitCheckNeeded = true
            requestScan() // the limit is applied after the scan, outside this lock
        }
        return destination
    }

    // ------------------------------------------------------------------ serving the other device

    private fun serve(current: Session, request: Message.Request) {
        current.noteServed()
        var data: ByteArray? = null
        try {
            if (folderProblem == null && request.offset >= 0 && request.length in 0..Wire.CHUNK_SIZE) {
                val local = locked { store[pathKey(request.path)] }
                if (local != null && local.entry.isLiveFile && local.entry.hash == request.hash &&
                    request.offset + request.length <= local.entry.size
                ) {
                    val path = resolve(local.entry.path)
                    val stat = FileOps.stat(path)
                    if (stat != null && matchesDisk(local, stat)) {
                        data = readChunk(path, request.offset, request.length)
                        current.noteProgress(local.entry.path, sending = true, done = request.offset + request.length, total = local.entry.size)
                        if (request.offset + request.length >= local.entry.size) {
                            listener.onActivity(ActivityKind.SENT, local.entry.path)
                        }
                    } else {
                        requestScan()
                    }
                }
            }
        } catch (_: Exception) {
            data = null
        }
        current.enqueue(
            if (data != null) Message.Response(request.id, Message.Response.OK, data)
            else Message.Response(request.id, Message.Response.UNAVAILABLE, ByteArray(0)),
        )
    }

    private fun readChunk(path: Path, offset: Long, length: Int): ByteArray {
        val buffer = ByteBuffer.allocate(length)
        FileChannel.open(path, StandardOpenOption.READ).use { channel ->
            var position = offset
            while (buffer.hasRemaining()) {
                val read = channel.read(buffer, position)
                if (read < 0) throw IOException("file is shorter than expected")
                position += read
            }
        }
        return buffer.array()
    }

    // ------------------------------------------------------------------ session

    private inner class Session(val link: Link, val peerName: String, override val peerFeatures: Int = 1) : SessionPort {
        override fun send(message: Message) = enqueue(message)

        override val isClosed: Boolean get() = closing

        // ---- what the two devices tell each other about their state ----
        private val indexPartsSent = java.util.concurrent.atomic.AtomicLong()
        private val indexPartsReceived = java.util.concurrent.atomic.AtomicLong()

        @Volatile
        private var peerState: Message.State? = null

        @Volatile
        private var lastShared: Message.State? = null

        /** True if the other device says it is done and that already covers everything sent to it. */
        fun peerSettled(): Boolean? {
            val state = peerState ?: return null
            return state.settled && state.indexParts == indexPartsSent.get()
        }

        /** How many things the other device reports as wrong on its side. */
        fun peerProblems(): Int = peerState?.problems ?: 0

        private val stateMonitor = Any()

        fun notePeerState(state: Message.State) {
            peerState = state
        }

        /** Sends this device's state to the other one if it differs from what was sent last. */
        fun shareState() {
            if (peerFeatures < Wire.FEATURES_PEER_STATE || closing) return
            // The state is read and queued in one step (engine lock first, then this monitor, always
            // in that order), so that two threads can never queue their states in the wrong order.
            locked {
                synchronized(stateMonitor) {
                    val settledNow = idle && !working && !hashing && !settling && !scanPending && !servedRecently()
                    val state = Message.State(settledNow, indexPartsReceived.get(), pendingCount, allProblems().size)
                    if (state != lastShared) {
                        lastShared = state
                        enqueue(state)
                    }
                }
            }
        }

        // ---- progress of the file being transferred ----
        @Volatile
        private var receiving: TransferProgress? = null

        @Volatile
        private var sendingFile: TransferProgress? = null
        /** Speed is measured separately for each direction: both can be moving a file at once. */
        private inner class SpeedMeter {
            var markAt = 0L
            var markBytes = 0L
            var speed = 0L
        }

        private val sendSpeed = SpeedMeter()
        private val receiveSpeed = SpeedMeter()

        @Volatile
        private var lastProgressNoticeAt = 0L

        /** Called as bytes arrive or leave. Files too small to be worth a progress line are skipped. */
        fun noteProgress(path: String, sending: Boolean, done: Long, total: Long) {
            if (total < PROGRESS_MIN_BYTES) return
            val now = config.clock()
            synchronized(this) {
                val previous = if (sending) sendingFile else receiving
                val meter = if (sending) sendSpeed else receiveSpeed
                if (previous == null || previous.path != path || done < previous.doneBytes || now < meter.markAt) {
                    meter.markAt = now
                    meter.markBytes = done
                    meter.speed = 0
                } else if (now - meter.markAt >= 1_000) {
                    meter.speed = ((done - meter.markBytes) * 1000 / (now - meter.markAt)).coerceAtLeast(0)
                    meter.markAt = now
                    meter.markBytes = done
                }
                val progress = TransferProgress(path, sending, done, total, meter.speed)
                if (sending) sendingFile = progress else receiving = progress
            }
            if (now - lastProgressNoticeAt >= 500 || done >= total) {
                lastProgressNoticeAt = now
                listener.onStateChanged()
            }
        }

        fun clearReceiving() {
            receiving = null
        }

        fun transferProgress(): TransferProgress? =
            receiving ?: sendingFile?.takeIf { servedRecently() && it.doneBytes < it.totalBytes }

        private val sendQueue = LinkedBlockingQueue<Message>()
        private val pending = ConcurrentHashMap<Int, CompletableFuture<Message.Response>>()
        private val nextId = AtomicInteger()
        private val wakeups = LinkedBlockingQueue<Unit>(1)
        private val serveExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "myfolder-serve").apply { isDaemon = true }
        }
        private val threads = java.util.concurrent.CopyOnWriteArrayList<Thread>()
        private val shutdownStarted = java.util.concurrent.atomic.AtomicBoolean()
        val done = CountDownLatch(1)

        // Guarded by the engine lock.
        val remote = HashMap<String, Entry>()
        var remoteReady = false

        // Worker thread only.
        val blockedUntil = HashMap<String, Long>()

        /** How many times in a row each pending change has failed. */
        val failures = HashMap<String, Int>()
        private var appliedSinceCheck = false

        @Volatile
        var idle = false

        @Volatile
        var pendingCount = 0

        /** True while the worker is applying changes, as opposed to waiting to retry something. */
        @Volatile
        var working = false

        // Sending files to the other device is work too: the phone must stay awake for it
        // and the status must not claim that nothing is happening.
        @Volatile
        private var lastServedAt = 0L

        @Volatile
        private var lastServeNoticeAt = 0L

        fun servedRecently(): Boolean = config.clock() - lastServedAt < SERVE_WINDOW_MS

        fun noteServed() {
            val now = config.clock()
            lastServedAt = now
            if (now - lastServeNoticeAt > SERVE_WINDOW_MS / 2) {
                lastServeNoticeAt = now
                stateChanged()
            }
            checkWhenServingEnds()
        }

        private val serveCheckWaiting = java.util.concurrent.atomic.AtomicBoolean()

        /** Sending counts as work for a moment after the last request. When that moment is over, the state is told again. */
        private fun checkWhenServingEnds() {
            if (!serveCheckWaiting.compareAndSet(false, true)) return
            later(SERVE_WINDOW_MS + 100) {
                serveCheckWaiting.set(false)
                if (closing) return@later
                if (servedRecently()) checkWhenServingEnds() else stateChanged()
            }
        }

        @Volatile
        var closing = false
            private set

        fun startIo() {
            threads += thread(name = "myfolder-writer", isDaemon = true) { writeLoop() }
            threads += thread(name = "myfolder-reader", isDaemon = true) { readLoop() }
        }

        fun startWorker() {
            threads += thread(name = "myfolder-worker", isDaemon = true) { workLoop() }
        }

        fun enqueue(message: Message) {
            sendQueue.add(message)
        }

        /** Queues index entries as one batch that the other side applies in one step. */
        fun sendIndex(entries: List<Entry>, full: Boolean) {
            if (entries.isEmpty()) {
                if (full) {
                    indexPartsSent.incrementAndGet()
                    enqueue(Message.Index(full = true, last = true, entries = emptyList()))
                }
                return
            }
            val parts = entries.chunked(Wire.INDEX_PART)
            for ((i, part) in parts.withIndex()) {
                indexPartsSent.incrementAndGet()
                enqueue(Message.Index(full = full, last = i == parts.lastIndex, entries = part))
            }
        }

        private val idleMonitor = Any()

        @Volatile
        private var wakeSeq = 0L

        fun wake() {
            synchronized(idleMonitor) {
                wakeSeq++
                idle = false
            }
            wakeups.offer(Unit)
        }

        fun shutdown() {
            if (!shutdownStarted.compareAndSet(false, true)) return
            closing = true
            try {
                link.close()
                serveExecutor.shutdownNow()
                for (future in pending.values) future.completeExceptionally(IOException("connection closed"))
                wakeups.offer(Unit)
                for (thread in threads) thread.interrupt()
            } finally {
                done.countDown() // whoever runs the session must always be released
            }
        }

        fun request(path: String, hash: String, offset: Long, length: Int): Message.Response {
            val id = nextId.incrementAndGet()
            val future = CompletableFuture<Message.Response>()
            pending[id] = future
            try {
                if (closing) throw IOException("connection closed")
                enqueue(Message.Request(id, path, hash, offset, length))
                return future.get(REQUEST_TIMEOUT_S, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("interrupted")
            } catch (e: Exception) {
                throw IOException("no answer from the other device", e)
            } finally {
                pending.remove(id)
            }
        }

        private fun writeLoop() {
            try {
                while (!closing) {
                    val message = sendQueue.poll(PING_INTERVAL_S, TimeUnit.SECONDS) ?: Message.Ping
                    link.send(message)
                }
            } catch (_: IOException) {
            } catch (_: InterruptedException) {
            } finally {
                shutdown()
            }
        }

        private fun readLoop() {
            val batch = ArrayList<Entry>()
            var batchIsFull = false
            var partsInBatch = 0L
            try {
                while (!closing) {
                    when (val message = link.receive()) {
                        is Message.Index -> {
                            partsInBatch++
                            batch += message.entries
                            if (message.full) batchIsFull = true
                            if (message.last) {
                                // In one step: the entries are taken in, counted as received, and
                                // the session is marked as having work. The other device is never
                                // told "received and done" about entries nobody has looked at yet.
                                locked {
                                    for (entry in batch) remote[entry.key] = entry
                                    if (batchIsFull) remoteReady = true
                                    indexPartsReceived.addAndGet(partsInBatch)
                                    wake()
                                }
                                partsInBatch = 0L
                                batch.clear()
                                batchIsFull = false
                                shareState()
                            }
                        }
                        is Message.Request -> serveExecutor.execute { serve(this, message) }
                        is Message.Response -> pending.remove(message.id)?.complete(message)
                        Message.Ping -> Unit
                        is Message.State -> {
                            notePeerState(message)
                            listener.onStateChanged()
                        }
                        is Message.Close -> break
                        is Message.Hello -> throw IOException("unexpected hello")
                        is Message.Offer, is Message.Fetch, is Message.Piece, is Message.Receipt, is Message.Withdraw ->
                            try {
                                guest?.received(this, message)
                            } catch (_: Exception) {
                                // a failure in handling a sent file never ends the sync
                            }
                    }
                }
            } catch (_: IOException) {
            } catch (_: java.util.concurrent.RejectedExecutionException) {
            } finally {
                shutdown()
            }
        }

        private fun workLoop() {
            try {
                while (!closing) {
                    wakeups.poll(config.retryMs, TimeUnit.MILLISECONDS)
                    if (closing) break
                    if (!locked { remoteReady }) continue
                    try {
                        runPass()
                    } catch (e: InterruptedException) {
                        throw e
                    } catch (_: Exception) {
                        // Unexpected failure in one pass: keep the session and try again on the next wake-up.
                    } finally {
                        working = false
                    }
                }
            } catch (_: InterruptedException) {
            } finally {
                shutdown()
            }
        }

        private fun runPass() {
            while (!closing) {
                val seenWake = wakeSeq
                val actions = locked { plan(this) }
                reportNotRestored()
                pendingCount = actions.size + blockedUntil.size
                if (actions.isEmpty()) {
                    val nowIdle = blockedUntil.isEmpty()
                    if (nowIdle && appliedSinceCheck) {
                        // After applying changes, look at the disk once more. This catches anything
                        // the applied changes left behind that the index does not describe.
                        appliedSinceCheck = false
                        requestScan()
                    }
                    var changed = false
                    var wokenMeanwhile = false
                    synchronized(idleMonitor) {
                        // If something arrived while this pass was planning, the plan is out of
                        // date: the session is not idle, and the pass starts over.
                        if (wakeSeq != seenWake) {
                            wokenMeanwhile = true
                        } else if (nowIdle != idle) {
                            idle = nowIdle
                            changed = true
                        }
                    }
                    if (wokenMeanwhile) continue
                    if (changed) {
                        if (nowIdle) noteSynced()
                        stateChanged()
                    }
                    return
                }
                val wasIdle = synchronized(idleMonitor) { idle.also { idle = false } }
                if (wasIdle) stateChanged()
                var progressed = false
                working = true
                for (action in actions) {
                    if (closing) return
                    val ok = try {
                        execute(this, action)
                    } catch (e: Exception) {
                        if (closing) return
                        locked {
                            transferProblems[action.key] =
                                Problem(action.remote.path, ProblemKind.TRANSFER_FAILED, e.message ?: "failed")
                        }
                        false
                    }
                    if (ok) {
                        progressed = true
                        appliedSinceCheck = true
                        failures.remove(action.key)
                        locked { transferProblems.remove(action.key) }
                    } else {
                        // The first retries come quickly; something that keeps failing is tried
                        // less and less often, up to once in five minutes.
                        val count = (failures[action.key] ?: 0) + 1
                        failures[action.key] = count
                        val wait = minOf(config.retryMs shl minOf(count - 1, 6), maxOf(config.retryMs, MAX_RETRY_WAIT_MS))
                        blockedUntil[action.key] = config.clock() + wait
                    }
                }
                pendingCount = blockedUntil.size
                working = false
                if (!progressed) return
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private inline fun <T> locked(block: () -> T): T = synchronized(lock, block)

    /** Runs [work] while no file that has arrived is put in place. It must be short: the sync waits for it. */
    fun undisturbed(work: () -> Unit) = locked(work)

    /** Sends changed entries to the other device, if one is connected. Lock held. */
    private fun publish(entries: List<Entry>) {
        session?.sendIndex(entries, full = false)
    }

    private fun relative(path: Path): String = root.relativize(path).joinToString("/") { it.toString() }

    private fun resolve(relativePath: String): Path {
        if (!Names.isValidRelPath(relativePath)) throw IOException("invalid path")
        val resolved = root.resolve(onDisk(relativePath)).normalize()
        if (!resolved.startsWith(root)) throw IOException("path leaves the shared folder")
        return resolved
    }

    /**
     * The path as this device's disk spells it. The two devices may write a folder's name
     * with different letter case ("Kuvat" here, "kuvat" there). Every folder on the way is
     * taken in the spelling the index recorded from this disk; the last name is kept as given.
     *
     * Android cannot be asked for the real spelling of a path (it answers with whatever was
     * asked), so the index is the one reliable source. Found by the emulator tests.
     */
    private fun onDisk(relativePath: String): String = locked {
        val parts = relativePath.split('/')
        if (parts.size == 1) return@locked relativePath
        val result = StringBuilder()
        val prefix = StringBuilder()
        for (index in 0 until parts.size - 1) {
            if (index > 0) {
                prefix.append('/')
                result.append('/')
            }
            prefix.append(parts[index])
            val known = store[pathKey(prefix.toString())]?.entry?.takeIf { it.isLiveDir }?.path?.substringAfterLast('/')
            result.append(known ?: parts[index])
        }
        result.append('/').append(parts.last())
        result.toString()
    }

    // Instant.atZone works on every supported Android version (LocalDate.ofInstant does not).
    private fun today(): LocalDate = Instant.ofEpochMilli(config.clock()).atZone(ZoneId.systemDefault()).toLocalDate()

    private fun isHash(text: String): Boolean =
        text.length == 64 && text.all { it in '0'..'9' || it in 'a'..'f' }

    /** The folders of the notes and the tasks are out of sight on both devices: the phone goes by the name, Windows has to be told. */
    private fun hide(path: String) {
        if (!config.windowsNames) return
        try {
            Files.setAttribute(root.resolve(path.substringBefore('/')), "dos:hidden", true)
        } catch (_: IOException) {
        } catch (_: UnsupportedOperationException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    /** The empty file that is left of a note deleted for good. There is nothing in it to keep in the trash. */
    private fun isErasedNote(path: Path, entry: Entry, stat: DiskStat): Boolean = try {
        Names.isNote(entry.path) && stat.size < 200 && NotesStore.isErased(String(Files.readAllBytes(path), Charsets.UTF_8))
    } catch (_: IOException) {
        false
    }

    private fun prepareMetaDir() {
        try {
            Files.createDirectories(tmpDir)
            Files.createDirectories(trashDir)
            val noMedia = metaDir.resolve(".nomedia")
            if (!Files.exists(noMedia)) Files.createFile(noMedia)
            if (config.windowsNames) Files.setAttribute(metaDir, "dos:hidden", true)
        } catch (_: IOException) {
        } catch (_: UnsupportedOperationException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    /** Empties trash older than the retention time and abandoned partial downloads. */
    private fun cleanOldFiles() {
        if (!folderStillOurs()) return // never tidy up in a folder that is not the shared folder
        trashLock.lock()
        try {
            cleanOldFilesLocked()
        } finally {
            trashLock.unlock()
        }
    }

    private fun cleanOldFilesLocked() {
        try {
            val today = today()
            if (Files.isDirectory(trashDir)) {
                Files.list(trashDir).use { days ->
                    for (dayDir in days) {
                        val day = try {
                            LocalDate.parse(dayDir.fileName.toString())
                        } catch (_: Exception) {
                            continue
                        }
                        if (day.plusDays(policy.days.toLong()).isBefore(today)) {
                            FileOps.deleteTree(dayDir)
                            trashStats = null
                        }
                    }
                }
            }
            if (Files.isDirectory(tmpDir)) {
                val limit = config.clock() - 7 * 24 * 3600 * 1000L
                Files.list(tmpDir).use { files ->
                    for (file in files) {
                        val stat = FileOps.stat(file) ?: continue
                        if (stat.mtime < limit) FileOps.deleteTree(file)
                    }
                }
            }
        } catch (_: Exception) {
            // Also a folder that changes or vanishes while it is being listed. Tidying up is
            // tried again later; it must never stop the thread that called it.
        }
        try {
            // The record of when files were trashed is kept only for files that are still there.
            pruneTrashTimes(trashItems().mapTo(HashSet()) { it.id })
            enforceTrashLimit()
        } catch (_: Exception) {
        }
    }

    private companion object {
        /** Deletions within this time of each other are judged together. */
        const val MASS_DELETE_WINDOW_MS = 10 * 60_000L

        /** The name of a partly received file: its checksum and ".part". */
        val DOWNLOAD_PART = Regex("[0-9a-f]{64}\\.part")

        /** A share-menu copy that changed this recently may still be in progress. */
        const val SHARE_IMPORT_GRACE_MS = 10 * 60_000L

        const val FREE_SPACE_MARGIN = 16L shl 20

        /** The other device counts as fetching files from here for this long after its last request. */
        const val SERVE_WINDOW_MS = 4_000L

        const val MAX_RETRY_WAIT_MS = 5 * 60_000L

        /** Progress is shown for files of at least this size. */
        const val PROGRESS_MIN_BYTES = 4L shl 20

        /**
         * Folder inside a day's trash for files whose own path there was already taken. It has
         * the name of MyFolder's own hidden folder, which can never be a folder of the user's.
         */
        const val TRASH_MISC = Names.META_DIR

        /** The name used for the same purpose up to version 0.3.0; still understood when listing. */
        const val TRASH_MISC_OLD = "_muut"
        const val REQUEST_TIMEOUT_S = 60L
        const val PING_INTERVAL_S = 15L
    }
}

/**
 * The folder check for code that writes into the shared folder while no engine is running
 * (the phone's share target).
 */
object FolderCheck {
    /** False if a folder was chosen earlier and [root] is not that folder. */
    fun matches(root: Path, stateDir: Path): Boolean {
        fun read(file: Path): String? = try {
            String(Files.readAllBytes(file)).trim().takeIf { it.length in 8..64 }
        } catch (_: IOException) {
            null
        }
        val expected = read(stateDir.resolve("folder-id"))
            // No record of a chosen folder: fine on first use, but not when an index exists.
            ?: return Files.isDirectory(root) && !Files.exists(stateDir.resolve("index.journal"))
        return read(root.resolve(Names.META_DIR).resolve("folder-id")) == expected
    }
}
