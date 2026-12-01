package io.github.bardielz.fieldsignal.peer

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

interface PeerStream : Closeable {
    fun input(): InputStream
    fun output(): OutputStream
}

interface PeerChannel : PeerStream {
    val nodeId: String
    val path: String
}

class PeerConnectionException(message: String, cause: Throwable) : java.io.IOException(message, cause)
