package io.github.joonaduuniagentti.myfolder.core.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.SecureRandom
import java.util.zip.CRC32

/**
 * The index of one shared folder: every path this device knows about, kept in
 * memory and persisted as an append-only journal.
 *
 * Each record carries a checksum. A torn write at the end of the file (power
 * loss, killed process) is detected on the next start and cut off; the index
 * then simply lags behind the disk, which the next scan repairs.
 *
 * Every new index gets a fresh random [actorId]. If the index is ever lost and
 * rebuilt, its changes count as coming from a new actor, so they can never be
 * mistaken for newer versions of what the old index had sent out.
 *
 * Not thread-safe; the engine guards it with its own lock.
 */
class IndexStore(private val file: Path) : Closeable {
    private val entries = HashMap<String, LocalEntry>()
    // A plain stream, not a FileChannel: a channel is closed for good when the writing
    // thread is interrupted, and engine threads are interrupted whenever a connection ends.
    private var output: FileOutputStream
    private var recordsInFile = 0

    /** Set when a write failed: the file may end in half a record and is rewritten before the next write. */
    private var needsRepair = false

    var actorId: String = ""
        private set

    init {
        Files.createDirectories(file.toAbsolutePath().parent)
        val loaded = if (Files.exists(file)) load() else false
        if (!loaded) {
            actorId = newActorId()
            entries.clear()
            writeFresh(file)
        }
        output = FileOutputStream(file.toFile(), true)
        if (recordsInFile > entries.size * 2 + 1000) compact()
    }

    val size: Int get() = entries.size

    operator fun get(key: String): LocalEntry? = entries[key]

    fun all(): List<LocalEntry> = ArrayList(entries.values)

    /**
     * Adds or replaces the entry for its path and appends it to the journal. If the
     * write fails (for example a full disk) the entry is not taken into the index.
     */
    @Throws(IOException::class)
    fun put(local: LocalEntry) {
        if (needsRepair) compact() // rewrites the file from memory; throws if the disk is still unusable
        val record = encodeRecord(local)
        try {
            output.write(record)
        } catch (e: IOException) {
            needsRepair = true
            throw e
        }
        entries[local.entry.key] = local
        recordsInFile++
        // The journal only grows while the app runs. Once most of it is old versions of
        // entries, it is rewritten; if that fails, the journal simply stays as it is.
        if (recordsInFile > entries.size * 2 + COMPACT_SLACK) {
            try {
                compact()
            } catch (_: IOException) {
            }
        }
    }

    /** Forgets everything and starts over as a new actor. Used when the shared folder is adopted afresh. */
    fun reset() {
        entries.clear()
        actorId = newActorId()
        needsRepair = true // the file still holds the old index until the rewrite below succeeds
        compact()
    }

    /** Forces written records to the disk. */
    fun flush() {
        output.flush()
        try {
            output.fd.sync()
        } catch (_: IOException) {
            // Some file systems cannot sync; the data is still written.
        }
    }

    override fun close() {
        try {
            flush()
        } catch (_: IOException) {
        }
        output.close()
    }

    /** Rewrites the journal with one record per path. */
    @Throws(IOException::class)
    fun compact() {
        // The new file is written first. If that fails (a full disk), the journal and its
        // open stream are untouched and the index keeps working as before.
        val temp = file.resolveSibling(file.fileName.toString() + ".new")
        writeFresh(temp)
        try {
            output.close() // Windows cannot replace a file that is open
        } catch (_: IOException) {
        }
        try {
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: IOException) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
            needsRepair = false
        } catch (e: IOException) {
            needsRepair = true
            throw e
        } finally {
            // Whatever happened, there is an open stream again, on the new file or the old one.
            // If even that fails, the next write knows that the file has to be set right first.
            try {
                output = FileOutputStream(file.toFile(), true)
            } catch (e: IOException) {
                needsRepair = true
                throw e
            }
        }
    }

    // A plain stream here too: the thread may be interrupted, and a channel would be closed by that.
    private fun writeFresh(target: Path) {
        FileOutputStream(target.toFile(), false).use { out ->
            val header = ByteArrayOutputStream()
            DataOutputStream(header).apply {
                write(MAGIC)
                writeUTF(actorId)
            }
            val buffered = java.io.BufferedOutputStream(out, 1 shl 16)
            buffered.write(header.toByteArray())
            for (local in entries.values) buffered.write(encodeRecord(local))
            buffered.flush()
            try {
                out.fd.sync()
            } catch (_: IOException) {
                // Some file systems cannot sync; the data is still written.
            }
        }
        recordsInFile = entries.size
    }

    /** Returns false if the file is not a usable index (then a new one is started). */
    private fun load(): Boolean {
        val bytes = Files.readAllBytes(file)
        val input = DataInputStream(ByteArrayInputStream(bytes))
        try {
            val magic = ByteArray(MAGIC.size)
            input.readFully(magic)
            if (!magic.contentEquals(MAGIC)) return false
            actorId = input.readUTF()
        } catch (_: IOException) {
            return false
        }
        var goodLength = bytes.size - input.available()
        while (true) {
            try {
                val length = input.readInt()
                if (length <= 0 || length > MAX_RECORD) break
                val payload = ByteArray(length)
                input.readFully(payload)
                val storedCrc = input.readInt()
                if (storedCrc != crcOf(payload)) break
                val record = DataInputStream(ByteArrayInputStream(payload))
                val entry = record.readEntry()
                val local = LocalEntry(entry, record.readLong(), record.readLong())
                entries[entry.key] = local
                recordsInFile++
                goodLength = bytes.size - input.available()
            } catch (_: EOFException) {
                break
            } catch (_: IOException) {
                break
            }
        }
        if (goodLength < bytes.size) {
            // Records were lost (a torn write or corruption). Some of them may already have been
            // sent to the other device, so this index must not reuse their version numbers:
            // it continues as a new actor, and the file is rewritten without the damaged part.
            actorId = newActorId()
            // Written beside the journal and moved into place, so that a crash in the middle
            // of this leaves the old file, damaged part and all, instead of half a file.
            val temp = file.resolveSibling(file.fileName.toString() + ".new")
            writeFresh(temp)
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: IOException) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        return true
    }

    private fun encodeRecord(local: LocalEntry): ByteArray {
        val payloadBytes = ByteArrayOutputStream()
        DataOutputStream(payloadBytes).apply {
            writeEntry(local.entry)
            writeLong(local.diskSize)
            writeLong(local.diskMtime)
        }
        val payload = payloadBytes.toByteArray()
        val record = ByteArrayOutputStream(payload.size + 8)
        DataOutputStream(record).apply {
            writeInt(payload.size)
            write(payload)
            writeInt(crcOf(payload))
        }
        return record.toByteArray()
    }

    private fun crcOf(bytes: ByteArray): Int = CRC32().apply { update(bytes) }.value.toInt()

    private fun newActorId(): String {
        val bytes = ByteArray(8)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        val MAGIC = "MFIX1\n".toByteArray(Charsets.US_ASCII)
        const val MAX_RECORD = 1 shl 20

        /** Rewrite the journal when it holds this many more records than twice the entries. */
        const val COMPACT_SLACK = 1000
    }
}
