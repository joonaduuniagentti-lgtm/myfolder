package io.github.joonaduuniagentti.myfolder.core.proto

import io.github.joonaduuniagentti.myfolder.core.sync.Entry
import io.github.joonaduuniagentti.myfolder.core.sync.readEntry
import io.github.joonaduuniagentti.myfolder.core.sync.writeEntry
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Messages of the MyFolder protocol. Both apps run this same code, so the format has one definition. */
sealed interface Message {
    /**
     * First message in each direction. [proof] is only set while pairing.
     * [features] tells what the sender can do beyond the basic protocol (see [Wire.OWN_FEATURES]);
     * it travels at the very end of the message, where an app from before version 0.3.0
     * does not look, and such an app's own greeting reads as features 1.
     */
    data class Hello(
        val protocol: Int,
        val deviceName: String,
        val actorId: String,
        val pairing: Boolean,
        val proof: ByteArray,
        val features: Int = 1,
    ) : Message

    /** Index entries. The full index is sent in parts; [last] marks the final part. */
    data class Index(val full: Boolean, val last: Boolean, val entries: List<Entry>) : Message

    /** Asks for [length] bytes of the file at [path], which must still have content [hash]. */
    data class Request(val id: Int, val path: String, val hash: String, val offset: Long, val length: Int) : Message

    data class Response(val id: Int, val status: Int, val data: ByteArray) : Message {
        companion object {
            const val OK = 0
            /** The file is gone or changed since the index entry was sent. */
            const val UNAVAILABLE = 1
        }
    }

    data object Ping : Message

    /**
     * Tells the other device how this one is doing, so that both can show when the two folders
     * are really the same. [settled] means nothing is left to do here; [indexParts] is how many
     * index messages this device has received in this session, which lets the receiver tell
     * whether the state already takes its latest changes into account.
     * Only sent to a peer that announced [Wire.FEATURES_PEER_STATE].
     */
    data class State(val settled: Boolean, val indexParts: Long, val pending: Int, val problems: Int) : Message

    data class Close(val reason: String) : Message

    // ---- sending single files to the other device, outside the shared folder ----
    // Only exchanged with a peer that announced [Wire.FEATURES_SEND].

    /**
     * Offers one file that the user asked to send. [parcel] identifies the offer and stays
     * the same if the offer is repeated; [hash] is the SHA-256 of the content, by which the
     * receiver checks that the file arrived whole. [mtime] is when the sender's file was last
     * changed; since version 0.4.1 the receiver saves the file with the time it arrived instead.
     */
    data class Offer(val parcel: String, val name: String, val size: Long, val mtime: Long, val hash: String) : Message

    /** The receiver asks for [length] bytes of an offered file. */
    data class Fetch(val id: Int, val parcel: String, val offset: Long, val length: Int) : Message

    data class Piece(val id: Int, val status: Int, val data: ByteArray) : Message {
        companion object {
            const val OK = 0
            /** The offer is no longer valid: it was cancelled, or the file is gone or has changed. */
            const val UNAVAILABLE = 1
        }
    }

    /** The receiver tells what became of an offered file. */
    data class Receipt(val parcel: String, val status: Int) : Message {
        companion object {
            /** Saved in the receiver's folder. The sender may forget the file. */
            const val DELIVERED = 0
            const val NO_SPACE = 1
            /** The folder where received files go is missing or cannot be written. */
            const val NO_FOLDER = 2
            /** The content did not match the offered hash. */
            const val DAMAGED = 3
            const val FAILED = 4
        }
    }

    /** The sender takes an offer back; the receiver drops what it has of the file. */
    data class Withdraw(val parcel: String) : Message
}

object Wire {
    const val PROTOCOL_VERSION = 1

    // Newer abilities are announced in the greeting without changing PROTOCOL_VERSION, so that
    // an updated app still syncs with one that has not been updated yet.

    /** The peer understands [Message.State]. */
    const val FEATURES_PEER_STATE = 2

    /** The peer can receive single files sent to it ([Message.Offer] and the messages that go with it). */
    const val FEATURES_SEND = 4

    /**
     * What this build of the app can do. The value doubles as a level for the oldest ability
     * (an app from version 0.3 asks "is it at least [FEATURES_PEER_STATE]?"), so abilities added
     * later are bits above it.
     */
    const val OWN_FEATURES = FEATURES_PEER_STATE or FEATURES_SEND

    fun canReceiveSends(features: Int): Boolean = features and FEATURES_SEND != 0

    /** Largest chunk of file content in one [Message.Response]. */
    const val CHUNK_SIZE = 1 shl 20

    /** Index entries per [Message.Index] part. */
    const val INDEX_PART = 500

    const val MAX_FRAME = 8 shl 20

    /** Before the other side has proved who it is, it may only send one small message. */
    const val MAX_HELLO_FRAME = 4096

    private const val T_HELLO = 1
    private const val T_INDEX = 2
    private const val T_REQUEST = 3
    private const val T_RESPONSE = 4
    private const val T_PING = 5
    private const val T_CLOSE = 6
    private const val T_STATE = 7
    private const val T_OFFER = 8
    private const val T_FETCH = 9
    private const val T_PIECE = 10
    private const val T_RECEIPT = 11
    private const val T_WITHDRAW = 12

    fun encode(message: Message): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        when (message) {
            is Message.Hello -> {
                out.writeByte(T_HELLO)
                out.writeInt(message.protocol)
                out.writeUTF(message.deviceName)
                out.writeUTF(message.actorId)
                out.writeBoolean(message.pairing)
                out.writeInt(message.proof.size)
                out.write(message.proof)
                out.writeByte(message.features)
            }
            is Message.Index -> {
                out.writeByte(T_INDEX)
                out.writeBoolean(message.full)
                out.writeBoolean(message.last)
                out.writeInt(message.entries.size)
                for (entry in message.entries) out.writeEntry(entry)
            }
            is Message.Request -> {
                out.writeByte(T_REQUEST)
                out.writeInt(message.id)
                out.writeUTF(message.path)
                out.writeUTF(message.hash)
                out.writeLong(message.offset)
                out.writeInt(message.length)
            }
            is Message.Response -> {
                out.writeByte(T_RESPONSE)
                out.writeInt(message.id)
                out.writeByte(message.status)
                out.writeInt(message.data.size)
                out.write(message.data)
            }
            Message.Ping -> out.writeByte(T_PING)
            is Message.State -> {
                out.writeByte(T_STATE)
                out.writeBoolean(message.settled)
                out.writeLong(message.indexParts)
                out.writeInt(message.pending)
                out.writeInt(message.problems)
            }
            is Message.Close -> {
                out.writeByte(T_CLOSE)
                out.writeUTF(message.reason.take(500))
            }
            is Message.Offer -> {
                out.writeByte(T_OFFER)
                out.writeUTF(message.parcel)
                out.writeUTF(message.name)
                out.writeLong(message.size)
                out.writeLong(message.mtime)
                out.writeUTF(message.hash)
            }
            is Message.Fetch -> {
                out.writeByte(T_FETCH)
                out.writeInt(message.id)
                out.writeUTF(message.parcel)
                out.writeLong(message.offset)
                out.writeInt(message.length)
            }
            is Message.Piece -> {
                out.writeByte(T_PIECE)
                out.writeInt(message.id)
                out.writeByte(message.status)
                out.writeInt(message.data.size)
                out.write(message.data)
            }
            is Message.Receipt -> {
                out.writeByte(T_RECEIPT)
                out.writeUTF(message.parcel)
                out.writeByte(message.status)
            }
            is Message.Withdraw -> {
                out.writeByte(T_WITHDRAW)
                out.writeUTF(message.parcel)
            }
        }
        return bytes.toByteArray()
    }

    @Throws(IOException::class)
    fun decode(frame: ByteArray): Message {
        val input = DataInputStream(ByteArrayInputStream(frame))
        return when (val type = input.readByte().toInt()) {
            T_HELLO -> Message.Hello(
                protocol = input.readInt(),
                deviceName = input.readUTF(),
                actorId = input.readUTF(),
                pairing = input.readBoolean(),
                proof = input.readSized(1024),
                features = if (input.available() > 0) input.readUnsignedByte() else 1,
            )
            T_INDEX -> {
                val full = input.readBoolean()
                val last = input.readBoolean()
                val count = input.readInt()
                if (count < 0 || count > 100_000) throw IOException("bad index part size $count")
                val entries = ArrayList<Entry>(count)
                repeat(count) { entries += input.readEntry() }
                Message.Index(full, last, entries)
            }
            T_REQUEST -> Message.Request(
                id = input.readInt(),
                path = input.readUTF(),
                hash = input.readUTF(),
                offset = input.readLong(),
                length = input.readInt(),
            )
            T_RESPONSE -> Message.Response(
                id = input.readInt(),
                status = input.readByte().toInt(),
                data = input.readSized(CHUNK_SIZE),
            )
            T_PING -> Message.Ping
            T_STATE -> Message.State(input.readBoolean(), input.readLong(), input.readInt(), input.readInt())
            T_CLOSE -> Message.Close(input.readUTF())
            T_OFFER -> Message.Offer(
                parcel = input.readUTF(),
                name = input.readUTF(),
                size = input.readLong(),
                mtime = input.readLong(),
                hash = input.readUTF(),
            )
            T_FETCH -> Message.Fetch(
                id = input.readInt(),
                parcel = input.readUTF(),
                offset = input.readLong(),
                length = input.readInt(),
            )
            T_PIECE -> Message.Piece(
                id = input.readInt(),
                status = input.readByte().toInt(),
                data = input.readSized(CHUNK_SIZE),
            )
            T_RECEIPT -> Message.Receipt(input.readUTF(), input.readByte().toInt())
            T_WITHDRAW -> Message.Withdraw(input.readUTF())
            else -> throw IOException("unknown message type $type")
        }
    }

    private fun DataInputStream.readSized(max: Int): ByteArray {
        val size = readInt()
        if (size < 0 || size > max) throw IOException("bad payload size $size")
        return ByteArray(size).also { readFully(it) }
    }

    fun writeFrame(out: DataOutputStream, message: Message) {
        val frame = encode(message)
        out.writeInt(frame.size)
        out.write(frame)
        out.flush()
    }

    fun readFrame(input: DataInputStream, maxFrame: Int = MAX_FRAME): Message {
        val size = input.readInt()
        if (size <= 0 || size > maxFrame) throw IOException("bad frame size $size")
        val frame = ByteArray(size)
        input.readFully(frame)
        return decode(frame)
    }
}

/**
 * One open connection to the other device, already encrypted by whoever made it.
 * [send] and [receive] may be used from different threads, but each by one thread at a time.
 */
class Link(
    input: InputStream,
    output: OutputStream,
    /** SHA-256 fingerprint of the certificate the other side proved it owns. */
    val peerFingerprint: String,
    /** Fingerprint of this side's own certificate. */
    val ownFingerprint: String,
    private val closer: Closeable,
    private val readTimeoutSetter: (Int) -> Unit = {},
) : Closeable {
    private val input = DataInputStream(BufferedInputStream(input, 1 shl 16))
    private val output = DataOutputStream(BufferedOutputStream(output, 1 shl 16))

    @Volatile
    var closed = false
        private set

    @Throws(IOException::class)
    fun send(message: Message) {
        synchronized(output) { Wire.writeFrame(output, message) }
    }

    @Throws(IOException::class)
    fun receive(maxFrame: Int = Wire.MAX_FRAME): Message = Wire.readFrame(input, maxFrame)

    /** How long a read may wait before the connection counts as dead. */
    fun setReadTimeout(millis: Int) {
        try {
            readTimeoutSetter(millis)
        } catch (_: IOException) {
        }
    }

    override fun close() {
        closed = true
        try {
            closer.close()
        } catch (_: IOException) {
        }
    }
}
