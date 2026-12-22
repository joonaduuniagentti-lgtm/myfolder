package io.github.joonaduuniagentti.myfolder.core.send

import io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile
import io.github.joonaduuniagentti.myfolder.core.proto.Message
import io.github.joonaduuniagentti.myfolder.core.proto.Wire
import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.Names
import io.github.joonaduuniagentti.myfolder.core.sync.SessionGuest
import io.github.joonaduuniagentti.myfolder.core.sync.SessionPort
import io.github.joonaduuniagentti.myfolder.core.sync.TransferProgress
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

enum class SendState {
    /** The file is still being read before it can be offered to the other device. */
    PREPARING,

    /** Ready; goes as soon as the other device is connected and free to take it. */
    WAITING,
    SENDING,

    /** Did not go through; see [Outgoing.problem]. */
    FAILED,
}

enum class SendProblem {
    NONE,

    /** The other device does not have room for the file. */
    NO_SPACE,

    /** The folder where the other device saves received files is missing or cannot be written. */
    NO_FOLDER,

    /** The file did not arrive whole. */
    DAMAGED,

    /** The file to send has been moved or deleted. */
    SOURCE_GONE,
    UNREADABLE,
    FAILED,
}

/** One file the user asked to send to the other device and that has not arrived there yet. */
data class Outgoing(
    val id: String,
    val name: String,
    val size: Long,
    val state: SendState,
    val problem: SendProblem,
    val doneBytes: Long,
)

/** Everything the apps show about sent files. */
data class SendStatus(
    val outgoing: List<Outgoing>,
    /** A large file moving right now, in either direction, or null. */
    val transfer: TransferProgress?,
    /** True while a file is on its way or about to go, in either direction: the connection should stay up. */
    val busy: Boolean,
    /** Files the other device has offered that are not saved here yet. */
    val incoming: Int,
    /** True if the other device is connected but its app is too old to receive files. */
    val peerTooOld: Boolean,
) {
    companion object {
        val NONE = SendStatus(emptyList(), null, busy = false, incoming = 0, peerTooOld = false)
    }
}

enum class DestinationResult { OK, INSIDE_SHARED_FOLDER, NOT_WRITABLE }

/** Callbacks come from the courier's threads. Do not call back into the courier from inside them. */
interface CourierListener {
    fun onSendsChanged() {}

    /** A file from the other device was saved as [file]. */
    fun onFileArrived(name: String, file: Path) {}

    /** The other device confirmed that it has saved the file. */
    fun onFileDelivered(name: String) {}
}

class CourierConfig(
    /** Private directory for the queue of outgoing files. */
    val stateDir: Path,
    /** Where received files go until the user chooses another folder. */
    val defaultDestination: Path,
    /** The shared folder. Received files are never saved into it: they would be synced straight back. */
    val sharedFolder: Path? = null,
    /** The app's own data. Nothing from it is ever sent. */
    val privateDir: Path? = null,
    val clock: () -> Long = System::currentTimeMillis,
    /** How soon a file that the other device could not take is offered again. */
    val retryMs: Long = 5 * 60_000L,
    val requestTimeoutMs: Long = 60_000L,
    /** Free space on the disk that holds a folder. */
    val freeSpace: (Path) -> Long = FileOps::usableSpace,
)

/**
 * Sends single files to the other device and receives the ones it sends, apart from the
 * shared folder. A file to send waits in a queue until the other device has confirmed that
 * it saved the file; only then is it forgotten here. Received files go to one folder the
 * user chooses, and a file already there is never overwritten.
 *
 * The courier uses the sync engine's connection (see [SessionGuest]) but none of its state.
 */
class Courier(
    private val config: CourierConfig,
    private val listener: CourierListener = object : CourierListener {},
) : SessionGuest, Closeable {
    private class Item(
        val id: String,
        val name: String,
        val path: Path,
        /** True if [path] is a copy made for sending, deleted once the file has arrived. */
        val owned: Boolean,
        var size: Long,
        var mtime: Long,
        /** SHA-256 of the content, or empty while the file has not been read yet. */
        var hash: String,
        val addedAt: Long,
    ) {
        var state = SendState.PREPARING
        var problem = SendProblem.NONE
        var done = 0L
        var attempts = 0
    }

    /** One connection to the other device. */
    private inner class Live(val port: SessionPort) {
        val canSend = Wire.canReceiveSends(port.peerFeatures)
        val offers = LinkedBlockingQueue<Message.Offer>()

        /** Offers queued or being received right now. Guarded by the courier lock. */
        val known = HashSet<String>()
        val withdrawn: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val pending = ConcurrentHashMap<Int, CompletableFuture<Message.Piece>>()
        val nextId = AtomicInteger()
        val server: ExecutorService = Executors.newSingleThreadExecutor { task ->
            Thread(task, "myfolder-send-serve").apply { isDaemon = true }
        }

        @Volatile
        var receiver: Thread? = null

        @Volatile
        var ended = false
    }

    private val lock = Any()
    private val outbox: Path = config.stateDir.resolve("outbox")
    private val queueFile: Path = config.stateDir.resolve("outbox.txt")
    private val deliveredFile: Path = config.stateDir.resolve("delivered.txt")
    private val destinationFile: Path = config.stateDir.resolve("destination")

    // Guarded by lock.
    private val items = LinkedHashMap<String, Item>()
    private val delivered = LinkedHashMap<String, Long>()
    private var current: Live? = null
    private var destination: Path = config.defaultDestination.toAbsolutePath().normalize()

    @Volatile
    private var closed = false

    /** Reading files before they are offered, and trying again later. */
    private val timer = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "myfolder-send").apply { isDaemon = true }
    }

    private val random = SecureRandom()

    init {
        Files.createDirectories(outbox)
        readDestination()
        readDelivered()
        readQueue()
        background { cleanOldPartials() }
    }

    // ------------------------------------------------------------------ what the apps call

    /**
     * Queues the file at [path] for sending. The file itself stays where it is and is read when
     * it goes. Returns the item's id, or null if [path] is not a file that can be sent.
     */
    fun queueFile(path: Path): String? {
        val absolute = path.toAbsolutePath().normalize()
        val private = config.privateDir?.toAbsolutePath()?.normalize()
        if (private != null && absolute.startsWith(private)) return null
        val stat = FileOps.stat(absolute) ?: return null
        if (!stat.isFile) return null
        val item = synchronized(lock) {
            // The same file asked twice before it has gone is sent once.
            items.values.firstOrNull { !it.owned && it.path == absolute }?.let { return it.id }
            Item(newId(), Names.safeFileName(absolute.fileName.toString()), absolute, false, stat.size, stat.mtime, "", config.clock())
                .also {
                    items[it.id] = it
                    saveQueue()
                }
        }
        background { prepare(item) }
        changed()
        return item.id
    }

    /**
     * Copies [input] into the queue and sends the copy; the copy is deleted when the other
     * device has the file. Returns when the copy is complete. Throws if it cannot be made,
     * for example because the storage is full.
     */
    @Throws(IOException::class)
    fun queueStream(name: String, mtime: Long, input: InputStream): String {
        val id = newId()
        Files.createDirectories(outbox)
        val temp = outbox.resolve("$id$COPY_SUFFIX")
        val file = outbox.resolve(id)
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            Files.newOutputStream(temp).use { out ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                    size += read
                }
            }
            Files.move(temp, file)
        } catch (e: IOException) {
            deleteQuietly(temp)
            deleteQuietly(file)
            throw e
        }
        val item = Item(id, Names.safeFileName(name), file, true, size, mtime, hex(digest.digest()), config.clock())
        item.state = SendState.WAITING
        synchronized(lock) {
            if (closed) {
                deleteQuietly(file)
                throw IOException("closed")
            }
            items[id] = item
            saveQueue()
            offer(item)
        }
        changed()
        return id
    }

    /** Takes a file out of the queue. A file that has already arrived stays at the other device. */
    fun cancel(id: String) {
        val item = synchronized(lock) {
            val removed = items.remove(id) ?: return
            saveQueue()
            current?.let { live -> if (live.canSend && !live.ended) live.port.send(Message.Withdraw(id)) }
            removed
        }
        if (item.owned) deleteQuietly(item.path)
        changed()
    }

    /** Tries again a file that did not go through. */
    fun retry(id: String) {
        val item = synchronized(lock) {
            val found = items[id] ?: return
            if (found.state != SendState.FAILED) return
            found.attempts = 0
            found
        }
        if (item.problem == SendProblem.SOURCE_GONE || item.problem == SendProblem.UNREADABLE) {
            synchronized(lock) {
                item.state = SendState.PREPARING
                item.problem = SendProblem.NONE
            }
            background { prepare(item) }
        } else {
            synchronized(lock) {
                item.state = SendState.WAITING
                item.problem = SendProblem.NONE
                offer(item)
            }
        }
        changed()
    }

    fun status(): SendStatus = synchronized(lock) {
        val live = current
        val connected = live != null && !live.ended
        val canSend = connected && live!!.canSend
        val outgoing = items.values.map { Outgoing(it.id, it.name, it.size, it.state, it.problem, it.done) }
        val incoming = if (connected) live!!.known.size else 0
        val moving = outgoing.any { it.state != SendState.FAILED }
        SendStatus(
            outgoing = outgoing,
            transfer = if (connected) receiving ?: sending?.takeIf { p -> p.doneBytes < p.totalBytes } else null,
            busy = canSend && (moving || incoming > 0),
            incoming = incoming,
            peerTooOld = connected && !live!!.canSend,
        )
    }

    /** The folder where received files are saved. */
    fun destination(): Path = synchronized(lock) { destination }

    fun setDestination(folder: Path): DestinationResult {
        val target = folder.toAbsolutePath().normalize()
        val shared = config.sharedFolder?.toAbsolutePath()?.normalize()
        if (shared != null && target.startsWith(shared)) return DestinationResult.INSIDE_SHARED_FOLDER
        // The only real test of "can files be saved here" is to save something.
        val probe = target.resolve(TMP_DIR)
        try {
            Files.createDirectories(probe)
            hide(probe)
            val file = Files.createTempFile(probe, "check-", PART_SUFFIX)
            Files.delete(file)
        } catch (_: Exception) {
            return DestinationResult.NOT_WRITABLE
        }
        removeIfEmpty(probe)
        val old = synchronized(lock) {
            val previous = destination
            if (previous == target) return DestinationResult.OK
            try {
                AtomicFile.write(destinationFile, target.toString().toByteArray(Charsets.UTF_8))
            } catch (_: IOException) {
                return DestinationResult.NOT_WRITABLE
            }
            destination = target
            previous
        }
        // Half-received files in the old folder would never be finished there.
        background { FileOps.deleteTree(old.resolve(TMP_DIR)) }
        changed()
        return DestinationResult.OK
    }

    /** Forgets everything that waits to be sent. Called when the devices are unpaired. */
    fun clear() {
        val removed = synchronized(lock) {
            val all = items.values.toList()
            items.clear()
            delivered.clear()
            saveQueue()
            saveDelivered()
            all
        }
        for (item in removed) if (item.owned) deleteQuietly(item.path)
        changed()
    }

    override fun close() {
        closed = true
        timer.shutdownNow()
        val live = synchronized(lock) { current.also { current = null } }
        if (live != null) end(live)
    }

    // ------------------------------------------------------------------ the connection

    override fun sessionStarted(port: SessionPort) {
        if (closed) return
        val live = Live(port)
        val previous = synchronized(lock) { current.also { current = live } }
        if (previous != null) end(previous)
        if (live.canSend) {
            live.receiver = thread(name = "myfolder-receive", isDaemon = true) { receiveLoop(live) }
            synchronized(lock) {
                for (item in items.values) {
                    if (item.state == SendState.FAILED && retryable(item.problem)) {
                        item.state = SendState.WAITING
                        item.problem = SendProblem.NONE
                    }
                    if (item.state == SendState.WAITING) offer(item)
                }
            }
        }
        changed()
    }

    override fun received(port: SessionPort, message: Message) {
        val live = synchronized(lock) { current?.takeIf { it.port === port && !it.ended } } ?: return
        when (message) {
            is Message.Offer -> {
                val isNew = synchronized(lock) { live.known.add(message.parcel) }
                if (isNew) {
                    live.withdrawn.remove(message.parcel)
                    live.offers.add(message)
                    changed()
                }
            }
            is Message.Fetch -> try {
                live.server.execute {
                    try {
                        serve(live, message)
                    } catch (_: Exception) {
                        // Whatever went wrong, the receiver gets an answer and does not wait in vain.
                        if (!live.ended) live.port.send(Message.Piece(message.id, Message.Piece.UNAVAILABLE, ByteArray(0)))
                    }
                }
            } catch (_: RejectedExecutionException) {
            }
            is Message.Piece -> live.pending.remove(message.id)?.complete(message)
            is Message.Receipt -> onReceipt(message)
            is Message.Withdraw -> {
                live.withdrawn.add(message.parcel)
                val waitingHere = synchronized(lock) { message.parcel in live.known }
                if (!waitingHere) {
                    // Nothing of it is being received now; an earlier connection may have left a part.
                    live.withdrawn.remove(message.parcel)
                    background { dropPartials(destination().resolve(TMP_DIR), message.parcel, keep = null) }
                }
            }
            else -> Unit
        }
    }

    override fun sessionEnded(port: SessionPort) {
        val live = synchronized(lock) {
            val mine = current?.takeIf { it.port === port } ?: return
            current = null
            mine
        }
        end(live)
    }

    private fun end(live: Live) {
        live.ended = true
        live.server.shutdownNow()
        for (future in live.pending.values) future.completeExceptionally(IOException("connection closed"))
        live.receiver?.interrupt()
        synchronized(lock) {
            live.known.clear()
            for (item in items.values) {
                if (item.state == SendState.SENDING) item.state = SendState.WAITING
                item.done = 0
            }
            sending = null
            receiving = null
        }
        changed()
    }

    // ------------------------------------------------------------------ sending

    /** Lock held. */
    private fun offer(item: Item) {
        val live = current ?: return
        if (!live.canSend || live.ended || item.hash.isEmpty()) return
        live.port.send(Message.Offer(item.id, item.name, item.size, item.mtime, item.hash))
    }

    /** Reads a file that is sent from where it lies, so that the receiver can check what it gets. */
    private fun prepare(item: Item) {
        repeat(PREPARE_ROUNDS) {
            if (closed || synchronized(lock) { items[item.id] !== item }) return
            val before = FileOps.stat(item.path)
            if (before == null || !before.isFile) return fail(item, SendProblem.SOURCE_GONE)
            val hash = try {
                FileOps.sha256(item.path)
            } catch (_: IOException) {
                return fail(item, SendProblem.UNREADABLE)
            }
            val after = FileOps.stat(item.path)
            if (after != null && after.isFile && after.size == before.size && after.mtime == before.mtime) {
                synchronized(lock) {
                    if (items[item.id] !== item) return
                    item.size = after.size
                    item.mtime = after.mtime
                    item.hash = hash
                    item.state = SendState.WAITING
                    item.problem = SendProblem.NONE
                    item.done = 0
                    saveQueue()
                    offer(item)
                }
                changed()
                return
            }
            // The file changed while it was being read: it is probably still being written.
            try {
                Thread.sleep(PREPARE_PAUSE_MS)
            } catch (_: InterruptedException) {
                return
            }
        }
        fail(item, SendProblem.UNREADABLE)
    }

    private fun fail(item: Item, problem: SendProblem) {
        synchronized(lock) {
            if (items[item.id] !== item) return
            item.state = SendState.FAILED
            item.problem = problem
            item.done = 0
        }
        changed()
    }

    private fun serve(live: Live, fetch: Message.Fetch) {
        val item = synchronized(lock) {
            items[fetch.parcel]?.takeIf { it.hash.isNotEmpty() && (it.state == SendState.WAITING || it.state == SendState.SENDING) }
        }
        var data: ByteArray? = null
        if (item != null && fetch.offset >= 0 && fetch.length in 1..Wire.CHUNK_SIZE && fetch.offset + fetch.length <= item.size) {
            val stat = FileOps.stat(item.path)
            if (stat != null && stat.isFile && stat.size == item.size && (item.owned || stat.mtime == item.mtime)) {
                data = try {
                    readChunk(item.path, fetch.offset, fetch.length)
                } catch (_: IOException) {
                    null
                }
            }
            if (data == null) sourceChanged(item)
        }
        if (live.ended) return
        live.port.send(
            if (data != null) Message.Piece(fetch.id, Message.Piece.OK, data)
            else Message.Piece(fetch.id, Message.Piece.UNAVAILABLE, ByteArray(0)),
        )
        if (data != null && item != null) {
            val done = fetch.offset + fetch.length
            val started = synchronized(lock) {
                val first = item.state != SendState.SENDING
                if (items[item.id] === item) {
                    item.state = SendState.SENDING
                    item.done = done
                }
                first
            }
            noteProgress(item.name, sending = true, done = done, total = item.size, force = started)
        }
    }

    /** The file is not what was offered any more. */
    private fun sourceChanged(item: Item) {
        val stat = FileOps.stat(item.path)
        if (!item.owned && stat != null && stat.isFile) {
            // Still there but different: read it again and offer the new content.
            synchronized(lock) {
                if (items[item.id] !== item) return
                item.state = SendState.PREPARING
                item.hash = ""
                item.done = 0
            }
            background { prepare(item) }
            changed()
        } else {
            fail(item, SendProblem.SOURCE_GONE)
        }
    }

    private fun onReceipt(receipt: Message.Receipt) {
        var arrived: Item? = null
        synchronized(lock) {
            val item = items[receipt.parcel] ?: return
            if (receipt.status == Message.Receipt.DELIVERED) {
                items.remove(item.id)
                saveQueue()
                arrived = item
            } else {
                item.state = SendState.FAILED
                item.problem = when (receipt.status) {
                    Message.Receipt.NO_SPACE -> SendProblem.NO_SPACE
                    Message.Receipt.NO_FOLDER -> SendProblem.NO_FOLDER
                    Message.Receipt.DAMAGED -> SendProblem.DAMAGED
                    else -> SendProblem.FAILED
                }
                item.done = 0
                item.attempts++
            }
            if (items.values.none { it.state == SendState.SENDING }) sending = null
        }
        val done = arrived
        if (done != null) {
            if (done.owned) deleteQuietly(done.path)
            listener.onFileDelivered(done.name)
        } else {
            try {
                timer.schedule({
                    try {
                        retryFailed()
                    } catch (_: Exception) {
                    }
                }, config.retryMs, TimeUnit.MILLISECONDS)
            } catch (_: RejectedExecutionException) {
            }
        }
        changed()
    }

    /** Offers again what the other device could not take earlier. */
    private fun retryFailed() {
        var any = false
        synchronized(lock) {
            val live = current ?: return
            if (!live.canSend || live.ended) return
            for (item in items.values) {
                if (item.state != SendState.FAILED || !retryable(item.problem)) continue
                // Room or a folder may appear at any time; anything else is tried a few times only.
                val keepTrying = item.problem == SendProblem.NO_SPACE || item.problem == SendProblem.NO_FOLDER
                if (!keepTrying && item.attempts >= MAX_ATTEMPTS) continue
                item.state = SendState.WAITING
                item.problem = SendProblem.NONE
                offer(item)
                any = true
            }
        }
        if (any) changed()
    }

    private fun retryable(problem: SendProblem): Boolean =
        problem == SendProblem.NO_SPACE || problem == SendProblem.NO_FOLDER || problem == SendProblem.DAMAGED || problem == SendProblem.FAILED

    // ------------------------------------------------------------------ receiving

    /** Why the last file that failed to arrive did so, for tests and diagnostics. */
    @Volatile
    var lastFailure: String? = null
        private set

    private fun receiveLoop(live: Live) {
        try {
            while (!live.ended) {
                val offer = live.offers.take()
                try {
                    receive(live, offer)
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) {
                    lastFailure = e.toString()
                    reply(live, offer, Message.Receipt.FAILED)
                } finally {
                    synchronized(lock) {
                        live.known.remove(offer.parcel)
                        receiving = null
                    }
                    changed()
                }
            }
        } catch (_: InterruptedException) {
        }
    }

    private fun reply(live: Live, offer: Message.Offer, status: Int) {
        if (!live.ended) live.port.send(Message.Receipt(offer.parcel, status))
    }

    private fun receive(live: Live, offer: Message.Offer) {
        if (!ID.matches(offer.parcel) || !HASH.matches(offer.hash) || offer.size < 0 || offer.name.length > 1000) {
            return reply(live, offer, Message.Receipt.FAILED)
        }
        val folder = destination()
        val tmp = folder.resolve(TMP_DIR)
        if (live.withdrawn.remove(offer.parcel)) {
            dropPartials(tmp, offer.parcel, keep = null)
            return
        }
        // Already saved, but the sender did not hear of it before the connection broke.
        if (synchronized(lock) { offer.parcel in delivered }) return reply(live, offer, Message.Receipt.DELIVERED)
        // Whatever folder is set, nothing is ever saved into the shared folder: it would be synced straight back.
        val shared = config.sharedFolder?.toAbsolutePath()?.normalize()
        if (shared != null && folder.startsWith(shared)) return reply(live, offer, Message.Receipt.NO_FOLDER)
        try {
            synchronized(arrivalsLock) { Files.createDirectories(tmp) }
            hide(tmp)
        } catch (_: Exception) {
            return reply(live, offer, Message.Receipt.NO_FOLDER)
        }
        val temp = tmp.resolve(offer.parcel + "-" + offer.hash.take(16) + PART_SUFFIX)
        dropPartials(tmp, offer.parcel, keep = temp)
        var have = FileOps.stat(temp)?.takeIf { it.isFile }?.size ?: 0L
        if (have > offer.size) {
            deleteQuietly(temp)
            have = 0
        }
        if (config.freeSpace(folder) - RESERVE_BYTES < offer.size - have) {
            return reply(live, offer, Message.Receipt.NO_SPACE)
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var refused = false
        var takenBack = false
        try {
            openPartial(tmp, temp).use { channel ->
                // What an earlier connection already brought is read once, so that the check at
                // the end covers the whole file.
                var position = 0L
                val buffer = ByteBuffer.allocate(1 shl 20)
                while (position < have) {
                    buffer.clear()
                    buffer.limit(minOf(buffer.capacity().toLong(), have - position).toInt())
                    val read = channel.read(buffer, position)
                    if (read <= 0) throw IOException("cannot read what was received earlier")
                    buffer.flip()
                    digest.update(buffer)
                    position += read
                }
                noteProgress(offer.name, sending = false, done = position, total = offer.size, force = true)
                while (position < offer.size) {
                    if (live.ended) return
                    if (live.withdrawn.remove(offer.parcel)) {
                        takenBack = true
                        break
                    }
                    val length = minOf(Wire.CHUNK_SIZE.toLong(), offer.size - position).toInt()
                    val piece = fetch(live, offer.parcel, position, length)
                    if (piece.status != Message.Piece.OK) {
                        refused = true
                        break
                    }
                    if (piece.data.size != length) throw IOException("a piece of the wrong size")
                    val out = ByteBuffer.wrap(piece.data)
                    var at = position
                    while (out.hasRemaining()) at += channel.write(out, at)
                    digest.update(piece.data)
                    position += length
                    noteProgress(offer.name, sending = false, done = position, total = offer.size, force = false)
                }
                if (!refused && !takenBack) channel.force(false)
            }
        } catch (e: IOException) {
            if (live.ended) return // the connection broke; what has arrived is kept for the next one
            lastFailure = e.toString()
            return reply(live, offer, if (config.freeSpace(folder) < RESERVE_BYTES) Message.Receipt.NO_SPACE else Message.Receipt.FAILED)
        }
        if (refused || takenBack) {
            // The sender no longer offers this content. If the file only changed, it comes as a new offer.
            deleteQuietly(temp)
            removeIfEmpty(tmp)
            return
        }
        if (hex(digest.digest()) != offer.hash) {
            deleteQuietly(temp)
            removeIfEmpty(tmp)
            return reply(live, offer, Message.Receipt.DAMAGED)
        }
        val target = try {
            place(temp, folder, Names.safeFileName(offer.name))
        } catch (_: IOException) {
            return reply(live, offer, Message.Receipt.NO_FOLDER)
        }
        // The time of arrival, not the time the sender's copy was last changed: the folder for
        // received files is a downloads folder, and a file that just came belongs at its top.
        FileOps.trySetMtime(target, config.clock())
        synchronized(lock) {
            delivered[offer.parcel] = config.clock()
            saveDelivered()
        }
        removeIfEmpty(tmp)
        try {
            listener.onFileArrived(target.fileName.toString(), target)
        } catch (_: Exception) {
        }
        reply(live, offer, Message.Receipt.DELIVERED)
    }

    /**
     * Held while the folder for arriving files is removed because it is empty, and while a file
     * is started in it. Otherwise the tidying at start could remove it right under a new file.
     */
    private val arrivalsLock = Any()

    private fun openPartial(tmp: Path, temp: Path): FileChannel = synchronized(arrivalsLock) {
        if (!Files.isDirectory(tmp)) {
            Files.createDirectories(tmp)
            hide(tmp)
        }
        FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)
    }

    /** Moves a finished file into the folder under a name that is not in use. Nothing is ever overwritten. */
    private fun place(temp: Path, folder: Path, name: String): Path {
        repeat(50) {
            val target = FileOps.firstFree(folder.resolve(name))
            try {
                Files.move(temp, target)
                return target
            } catch (_: FileAlreadyExistsException) {
                // taken between the look and the move: the next free name
            }
        }
        throw IOException("no free name for $name")
    }

    private fun fetch(live: Live, parcel: String, offset: Long, length: Int): Message.Piece {
        val id = live.nextId.incrementAndGet()
        val future = CompletableFuture<Message.Piece>()
        live.pending[id] = future
        try {
            if (live.ended) throw IOException("connection closed")
            live.port.send(Message.Fetch(id, parcel, offset, length))
            return future.get(config.requestTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            throw IOException("no answer from the other device", e)
        } finally {
            live.pending.remove(id)
        }
    }

    /** Removes what has been received of [parcel], except the file [keep]. */
    private fun dropPartials(tmp: Path, parcel: String, keep: Path?) {
        if (!ID.matches(parcel)) return
        try {
            for (file in FileOps.list(tmp)) {
                val name = file.fileName.toString()
                if (file != keep && name.startsWith("$parcel-") && name.endsWith(PART_SUFFIX)) deleteQuietly(file)
            }
        } catch (_: IOException) {
        }
        if (keep == null) removeIfEmpty(tmp)
    }

    /** A half-received file that nobody has continued for a week is not going to be finished. */
    fun cleanOldPartials() {
        val tmp = destination().resolve(TMP_DIR)
        val limit = config.clock() - PARTIAL_KEEP_MS
        try {
            for (file in FileOps.list(tmp)) {
                if (!file.fileName.toString().endsWith(PART_SUFFIX)) continue
                val stat = FileOps.stat(file) ?: continue
                if (stat.isFile && stat.mtime < limit) deleteQuietly(file)
            }
        } catch (_: IOException) {
        }
        removeIfEmpty(tmp)
    }

    // ------------------------------------------------------------------ progress

    private class SpeedMeter {
        var markAt = 0L
        var markBytes = 0L
        var speed = 0L
    }

    // Guarded by lock.
    private var sending: TransferProgress? = null
    private var receiving: TransferProgress? = null
    private val sendSpeed = SpeedMeter()
    private val receiveSpeed = SpeedMeter()

    @Volatile
    private var lastNoticeAt = 0L

    private fun noteProgress(name: String, sending: Boolean, done: Long, total: Long, force: Boolean) {
        val now = config.clock()
        synchronized(lock) {
            val previous = if (sending) this.sending else receiving
            val meter = if (sending) sendSpeed else receiveSpeed
            if (previous == null || previous.path != name || done < previous.doneBytes || now < meter.markAt) {
                meter.markAt = now
                meter.markBytes = done
                meter.speed = 0
            } else if (now - meter.markAt >= 1_000) {
                meter.speed = ((done - meter.markBytes) * 1000 / (now - meter.markAt)).coerceAtLeast(0)
                meter.markAt = now
                meter.markBytes = done
            }
            // Small files are over before a progress line could be read.
            val progress = if (total >= PROGRESS_MIN_BYTES) TransferProgress(name, sending, done, total, meter.speed) else null
            if (sending) this.sending = progress else receiving = progress
        }
        if (force || done >= total || now - lastNoticeAt >= 500 || now < lastNoticeAt) {
            lastNoticeAt = now
            changed()
        }
    }

    private fun changed() {
        try {
            listener.onSendsChanged()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ what is remembered on disk

    /** Lock held. */
    private fun saveQueue() {
        val text = StringBuilder()
        for (item in items.values) {
            text.append(item.id).append('\t')
                .append(if (item.owned) '1' else '0').append('\t')
                .append(item.size).append('\t')
                .append(item.mtime).append('\t')
                .append(item.hash.ifEmpty { "-" }).append('\t')
                .append(item.addedAt).append('\t')
                .append(encode(item.name)).append('\t')
                .append(encode(item.path.toString())).append('\n')
        }
        try {
            AtomicFile.write(queueFile, text.toString().toByteArray(Charsets.UTF_8))
        } catch (_: IOException) {
            // The queue still works for as long as the app runs.
        }
    }

    private fun readQueue() {
        val lines = try {
            if (Files.exists(queueFile)) String(AtomicFile.readWithRetries(queueFile), Charsets.UTF_8).lines() else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val unread = ArrayList<Item>()
        for (line in lines) {
            val parts = line.split('\t')
            if (parts.size != 8 || !ID.matches(parts[0])) continue
            try {
                val owned = parts[1] == "1"
                val path = if (owned) outbox.resolve(parts[0]) else config.stateDir.fileSystem.getPath(decode(parts[7]))
                val hash = parts[4].takeIf { HASH.matches(it) } ?: ""
                if (owned && (hash.isEmpty() || FileOps.stat(path)?.isFile != true)) continue // the copy is gone
                val item = Item(parts[0], Names.safeFileName(decode(parts[6])), path, owned, parts[2].toLong(), parts[3].toLong(), hash, parts[5].toLong())
                if (hash.isEmpty()) unread += item else item.state = SendState.WAITING
                items[item.id] = item
            } catch (_: Exception) {
                // a damaged line: that one file is not sent
            }
        }
        // Copies that belong to nothing in the queue: a copy that was cut off, or one already delivered.
        try {
            for (file in FileOps.list(outbox)) if (file.fileName.toString() !in items) deleteQuietly(file)
        } catch (_: IOException) {
        }
        for (item in unread) background { prepare(item) }
    }

    /** Lock held. */
    private fun saveDelivered() {
        val limit = config.clock() - DELIVERED_KEEP_MS
        delivered.values.removeIf { it < limit }
        while (delivered.size > DELIVERED_MAX) delivered.remove(delivered.keys.first())
        val text = delivered.entries.joinToString("") { "${it.key}\t${it.value}\n" }
        try {
            AtomicFile.write(deliveredFile, text.toByteArray(Charsets.UTF_8))
        } catch (_: IOException) {
        }
    }

    private fun readDelivered() {
        try {
            if (!Files.exists(deliveredFile)) return
            for (line in String(AtomicFile.readWithRetries(deliveredFile), Charsets.UTF_8).lines()) {
                val parts = line.split('\t')
                if (parts.size == 2 && ID.matches(parts[0])) delivered[parts[0]] = parts[1].toLongOrNull() ?: continue
            }
        } catch (_: Exception) {
        }
    }

    private fun readDestination() {
        try {
            if (!Files.exists(destinationFile)) return
            val text = String(AtomicFile.readWithRetries(destinationFile), Charsets.UTF_8).trim()
            if (text.isNotEmpty()) destination = config.stateDir.fileSystem.getPath(text).toAbsolutePath().normalize()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun background(job: () -> Unit) {
        try {
            timer.execute {
                try {
                    job()
                } catch (_: Exception) {
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun newId(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return hex(bytes)
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun encode(text: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))

    private fun decode(text: String): String = String(Base64.getUrlDecoder().decode(text), Charsets.UTF_8)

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

    private fun deleteQuietly(path: Path) {
        try {
            Files.deleteIfExists(path)
        } catch (_: IOException) {
        }
    }

    private fun removeIfEmpty(dir: Path) {
        synchronized(arrivalsLock) {
            try {
                Files.delete(dir) // fails, as it should, when something is still inside
            } catch (_: IOException) {
            }
        }
    }

    /** On Windows a name that starts with a dot is not hidden by itself. */
    private fun hide(dir: Path) {
        if (!WINDOWS) return
        try {
            Files.setAttribute(dir, "dos:hidden", true)
        } catch (_: Exception) {
        }
    }

    companion object {
        /** Holds files that are still arriving, inside the folder where they will be saved. */
        const val TMP_DIR = ".myfolder-saapuvat"
        private const val PART_SUFFIX = ".part"
        private const val COPY_SUFFIX = ".copy"
        private val ID = Regex("[0-9a-f]{32}")
        private val HASH = Regex("[0-9a-f]{64}")
        private val WINDOWS = System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)

        /** Free space that receiving a file must leave untouched. */
        const val RESERVE_BYTES = 64L shl 20
        private const val PROGRESS_MIN_BYTES = 4L shl 20
        private const val MAX_ATTEMPTS = 5
        private const val PREPARE_ROUNDS = 5
        private const val PREPARE_PAUSE_MS = 2_000L
        private const val DELIVERED_KEEP_MS = 30L * 24 * 60 * 60 * 1000
        private const val DELIVERED_MAX = 1000
        private const val PARTIAL_KEEP_MS = 7L * 24 * 60 * 60 * 1000
    }
}
