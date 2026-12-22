package io.github.joonaduuniagentti.myfolder.core.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.text.Normalizer
import java.util.Locale

/** A version vector: for each index (actor) the number of changes it has made to one path. */
typealias Version = Map<String, Long>

object Versions {
    enum class Order { EQUAL, NEWER, OLDER, CONCURRENT }

    /** How [a] relates to [b]: NEWER means a has seen everything b has, and more. */
    fun compare(a: Version, b: Version): Order {
        var aAhead = false
        var bAhead = false
        for (actor in a.keys + b.keys) {
            val x = a[actor] ?: 0L
            val y = b[actor] ?: 0L
            if (x > y) aAhead = true
            if (y > x) bAhead = true
        }
        return when {
            aAhead && bAhead -> Order.CONCURRENT
            aAhead -> Order.NEWER
            bAhead -> Order.OLDER
            else -> Order.EQUAL
        }
    }

    fun merge(a: Version, b: Version): Version {
        val result = HashMap<String, Long>(a)
        for ((actor, count) in b) {
            if (count > (result[actor] ?: 0L)) result[actor] = count
        }
        return result
    }

    fun bump(version: Version, actor: String): Version {
        val result = HashMap<String, Long>(version)
        result[actor] = (result[actor] ?: 0L) + 1
        return result
    }
}

/**
 * What both devices agree on for one path. A deleted path keeps its entry
 * (a tombstone) so that the deletion can be told apart from "never existed".
 */
data class Entry(
    /** Relative path with '/' separators, in its original letter case. */
    val path: String,
    val isDir: Boolean,
    val deleted: Boolean,
    val size: Long,
    /** Modification time in milliseconds on the device that last changed the content. */
    val mtime: Long,
    /** SHA-256 of the content as lowercase hex. Empty for directories and tombstones. */
    val hash: String,
    val version: Version,
) {
    val key: String get() = pathKey(path)
    val isLiveFile: Boolean get() = !deleted && !isDir
    val isLiveDir: Boolean get() = !deleted && isDir
}

/** An [Entry] plus what this device last saw on its own disk, used to notice local changes. */
class LocalEntry(val entry: Entry, val diskSize: Long, val diskMtime: Long)

/**
 * Paths are compared without regard to letter case or Unicode form, because
 * Windows and Android shared storage treat such names as the same file.
 */
fun pathKey(path: String): String =
    Normalizer.normalize(path, Normalizer.Form.NFC).lowercase(Locale.ROOT)

fun DataOutputStream.writeEntry(entry: Entry) {
    writeUTF(entry.path)
    writeByte((if (entry.isDir) 1 else 0) or (if (entry.deleted) 2 else 0))
    writeLong(entry.size)
    writeLong(entry.mtime)
    writeUTF(entry.hash)
    writeInt(entry.version.size)
    for ((actor, count) in entry.version) {
        writeUTF(actor)
        writeLong(count)
    }
}

fun DataInputStream.readEntry(): Entry {
    val path = readUTF()
    val flags = readByte().toInt()
    val size = readLong()
    val mtime = readLong()
    val hash = readUTF()
    val count = readInt()
    if (count < 0 || count > 10_000) throw java.io.IOException("bad version vector size $count")
    val version = HashMap<String, Long>(count * 2)
    repeat(count) { version[readUTF()] = readLong() }
    return Entry(path, flags and 1 != 0, flags and 2 != 0, size, mtime, hash, version)
}
