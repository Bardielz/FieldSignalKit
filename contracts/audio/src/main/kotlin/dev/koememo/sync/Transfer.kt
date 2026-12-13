package dev.koememo.sync

import java.io.*
import java.security.MessageDigest

const val CHANNEL = "/koememo/audio/v1"
const val CAPABILITY = "koememo_audio_v1"
const val SESSION_CAPABILITY = "koememo_audio_sessions"

const val RECEIPTS_CAPABILITY = "koememo_audio_receipts"
const val RECEIPTS_CHANNEL = "$CHANNEL/receipts"

data class Segment(val session: String, val name: String, val size: Long, val hash: String) {
    init {
        require(session.matches(sessionPattern))
        require(name.matches(namePattern))
        require(size in 1..64L*1024*1024 && hash.matches(hashPattern))
    }
    fun send(out: DataOutputStream) {
        out.writeUTF(session); out.writeUTF(name); out.writeLong(size); out.writeUTF(hash)
    }
    companion object {
        private val sessionPattern = Regex("[A-Za-z0-9-]{1,100}")
        private val namePattern = Regex("[A-Za-z0-9-]{1,120}\\.(aac|ogg)")
        private val hashPattern = Regex("[0-9a-f]{64}")
        fun read(input: DataInputStream) = Segment(input.readUTF(), input.readUTF(), input.readLong(), input.readUTF())
    }
}

val segmentCatalog = DeltaCatalog<Segment>({ it.session + "/" + it.name }, Segment::send, Segment.Companion::read)

fun copyExactly(input: InputStream, output: OutputStream, length: Long, progress: (Int) -> Unit = {}) {
    val buffer = ByteArray(32768)
    var remaining = length
    while (remaining > 0) {
        val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
        if (count <= 0) throw EOFException("传输中断")
        output.write(buffer, 0, count)
        remaining -= count
        progress(count)
    }
}
fun File.sha256(): String = inputStream().use { it.sha256() }

fun InputStream.sha256(): String = Sha256Reader().read(this)

/** One instance per serial audit. Each file is read in full, including after an earlier read failed. */
class Sha256Reader {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val buffer = ByteArray(32768)

    fun read(input: InputStream): String {
        digest.reset()
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().hexDigest()
    }
}

internal fun ByteArray.hexDigest(): String {
    val hex = "0123456789abcdef"
    val result = CharArray(size * 2)
    for (i in indices) {
        val value = this[i].toInt() and 255
        result[2 * i] = hex[value ushr 4]
        result[2 * i + 1] = hex[value and 15]
    }
    return result.concatToString()
}

class TransferProgress(private val now: () -> Long) {
    @Volatile private var lastActivity = now()
    @Volatile var stage = "open"
        private set
    @Volatile var segment = "-"
        private set
    @Volatile var bytes = 0L
        private set

    fun enter(stage: String, segment: String = this.segment, offset: Long = bytes) {
        lastActivity = now()
        this.segment = segment
        bytes = offset
        this.stage = stage
    }

    fun advanced(count: Int) {
        bytes += count
        lastActivity = now()
    }

    fun expired(timeoutMs: Long) = now() - lastActivity >= timeoutMs
}

const val TIMELINE_CAPABILITY = "koememo_audio_timeline_v1"
const val TIMELINE_CHANNEL = "$CHANNEL/timeline-v1"

const val CONTEXT_CAPABILITY = "koememo_audio_context_v1"
const val CONTEXT_CHANNEL = "$CHANNEL/context-v1"
