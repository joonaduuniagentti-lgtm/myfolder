package io.github.joonaduuniagentti.myfolder.core.sync

import io.github.joonaduuniagentti.myfolder.core.proto.Message

/** The open connection as a [SessionGuest] sees it. */
interface SessionPort {
    /** What the other app can do (see [io.github.joonaduuniagentti.myfolder.core.proto.Wire.OWN_FEATURES]). */
    val peerFeatures: Int

    val isClosed: Boolean

    /** Queues a message for the other device. Never blocks. */
    fun send(message: Message)
}

/**
 * Something that shares the sync engine's connection: it is told when a connection opens and
 * closes and gets the messages that are not the sync's own. The calls come from the
 * connection's threads and must return quickly.
 */
interface SessionGuest {
    fun sessionStarted(port: SessionPort)

    fun received(port: SessionPort, message: Message)

    fun sessionEnded(port: SessionPort)
}
