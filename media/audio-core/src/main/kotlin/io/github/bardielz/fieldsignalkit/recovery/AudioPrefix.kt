package io.github.bardielz.fieldsignalkit.recovery

import dev.watchmemory.recording.infrastructure.opus.OpusPackets
import dev.watchmemory.recording.infrastructure.storage.OggCrc
import io.github.bardielz.fieldsignalkit.media.scaleFrames
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Structural checks for our AAC-LC and non-continuation Ogg Opus writers. Never search past a hole. */
data class AudioPrefix internal constructor(
    val bytes: Long, val samples: Long, val rate: Int, val channels: Int,
    val complete: Boolean, private val sealPage: Long? = null
) {
    val durationUs get() = scaleFrames(samples, rate, 1_000_000)

    /** Caller provides an empty temporary file. Only a copied last Opus page may be modified. */
    fun copyTo(source: File, target: File): String {
        require(source.canonicalFile != target.canonicalFile && target.length() == 0L)
        val hash = MessageDigest.getInstance("SHA-256")
        source.inputStream().use { input ->
            FileOutputStream(target).use { output ->
                fun write(b: ByteArray, n: Int) {
                    output.write(b, 0, n)
                    hash.update(b, 0, n)
                }
                val buffer = ByteArray(65536)
                var left = sealPage ?: bytes
                while (left > 0) {
                    val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    check(n > 0)
                    write(buffer, n)
                    left -= n
                }
                if (sealPage != null) {
                    val size = (bytes - sealPage).toInt()
                    DataInputStream(input).readFully(buffer, 0, size)
                    buffer[5] = 4
                    val page = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
                    page.putInt(22, 0)
                    page.putInt(22, OggCrc.calculate(buffer, size))
                    write(buffer, size)
                }
                output.fd.sync()
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }
}

object AudioScanner {
    private val rates = intArrayOf(96000,88200,64000,48000,44100,32000,24000,22050,16000,12000,11025,8000,7350)
    fun adts(file: File): AudioPrefix? = RandomAccessFile(file, "r").use { f ->
        var bytes = 0L
        var frames = 0L
        var rate = 0
        var channels = 0
        val size = f.length()
        while (size - bytes >= 7) {
            if (f.readUnsignedShort() != 0xfff1) break
            val h = f.read()
            val ch = f.read()
            val len = ((ch and 3) shl 11) or (f.read() shl 3) or (f.read() ushr 5)
            val hz = rates.getOrNull((h ushr 2) and 15) ?: break
            val c = ch ushr 6
            if (h and 0xc3 != 0x40 || c !in 1..2 || ch and 0x3c != 0 ||
                f.read() and 3 != 0 || len <= 7 || bytes + len > size) break
            if (frames > 0 && (rate != hz || channels != c)) break
            rate = hz
            channels = c
            frames++
            bytes += len
            f.seek(bytes)
        }
        if (frames == 0L) null else AudioPrefix(bytes, frames * 1024, rate, channels, bytes == size)
    }

    fun opus(file: File): AudioPrefix? = DataInputStream(file.inputStream().buffered()).use { f ->
        val buf = ByteArray(65536)
        val page = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 0L
        var serial = 0
        var sequence = 0
        var skip = 0
        var granule = 0L
        var last: AudioPrefix? = null
        val size = file.length()
        while (size - offset >= 27) {
            f.readFully(buf, 0, 27)
            val flags = buf[5].toInt()
            if (page.getInt(0) != 0x5367674f || buf[4].toInt() != 0 || page.getInt(18) != sequence) break
            if (sequence == 0) serial = page.getInt(14)
            if (page.getInt(14) != serial || flags != (if (sequence == 0) 2 else 0) && !(sequence >= 2 && flags == 4)) break
            val count = buf[26].toInt() and 255
            val header = 27 + count
            if (size - offset < header) break
            f.readFully(buf, 27, count)
            val length = header + (27 until header).sumOf { buf[it].toInt() and 255 }
            if (size - offset < length || count > 0 && buf[header - 1].toInt() == -1) break
            f.readFully(buf, header, length - header)
            val crc = page.getInt(22)
            page.putInt(22, 0)
            if (OggCrc.calculate(buf, length) != crc) break
            if (sequence < 2) {
                if (length < header + 8 || page.getLong(6) != 0L) break
                val magic = String(buf, header, 8, Charsets.US_ASCII)
                if (sequence == 0) {
                    if (magic != "OpusHead" || length != header + 19 || buf[header + 8].toInt() != 1 ||
                        buf[header + 9].toInt() != 1 || buf[header + 18].toInt() != 0) break
                    skip = page.getShort(header + 10).toInt() and 65535
                } else if (magic != "OpusTags" || length < header + 16) break
            } else {
                if (count == 0 && flags != 4) break
                var start = header
                var end = start
                try {
                    for (i in 27 until header) {
                        val n = buf[i].toInt() and 255
                        end += n
                        if (n < 255) {
                            require(end - start in 1..8191)
                            granule += OpusPackets.samples(buf.copyOfRange(start, end))
                            start = end
                        }
                    }
                } catch (_: IllegalArgumentException) { break }
                if (granule != page.getLong(6)) break
                if (granule > skip) last = AudioPrefix(offset + length, granule - skip, 48000, 1,
                    flags == 4 && size == offset + length, if (flags == 4) null else offset)
                if (flags == 4) break
            }
            offset += length
            sequence++
        }
        last
    }
}
