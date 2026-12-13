package dev.koememo.sync

import org.json.JSONObject
import java.io.*
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Journal writers append newline-terminated UTF-8 events. Never include a torn final event. */
private fun completeBytes(file: File, size: Long): Long = RandomAccessFile(file, "r").use { source ->
    var end = size
    val buffer = ByteArray(4096)
    while (end > 0) {
        val n = minOf(end, buffer.size.toLong()).toInt()
        end -= n
        source.seek(end)
        source.readFully(buffer, 0, n)
        for (i in n - 1 downTo 0) if (buffer[i] == 10.toByte()) return@use end + i + 1
    }
    0L
}

internal fun InputStream.bounded(size: Long): InputStream = object : InputStream() {
    private var left = size.also { require(it >= 0) }
    override fun read(): Int {
        if (left == 0L) return -1
        val byte = this@bounded.read()
        if (byte < 0) throw EOFException("Journal shortened")
        left--
        return byte
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (left == 0L) return -1
        val count = this@bounded.read(b, off, minOf(left, len.toLong()).toInt())
        if (count < 0) throw EOFException("Journal shortened")
        left -= count
        return count
    }
}

/** A disposable index, never the source of truth. A writer need not wait for a scan. */
class SegmentJournal(private val cache: File? = null, private val clock: () -> Long = System::currentTimeMillis) {
    data class Snapshot(val limit: Long, val segments: List<Segment>) {
        // A marker, sensor update, stop, recovery or rescan creates a new snapshot
        // even if the list of audio objects did not change.
        @Volatile private var contextDigest: String? = null

        fun sendContext(out: DataOutputStream, journal: File, catalog: Map<String, String>,
                        peerDigest: String, progress: () -> Unit) {
            val complete = catalog.size == segments.size && segments.all { catalog[it.name] == it.hash }
            val unchanged = complete && peerDigest == contextDigest
            out.writeBoolean(!unchanged)
            if (!unchanged) {
                val digest = writeTimelineSnapshot(out, journal, catalog, true, limit, progress)
                if (complete) contextDigest = digest
            }
        }
    }
    private class Cached(val data: Snapshot, val fileKey: Any?, val modified: FileTime, val scannedMs: Long) {
        val expected = AtomicLong(data.limit)
    }
    private val known = ConcurrentHashMap<File, Cached>()

    fun appended(file: File, bytes: Int) {
        known[file]?.expected?.addAndGet(bytes.toLong())
    }

    fun retain(files: Set<File>) {
        known.keys.retainAll(files)
    }

    @Synchronized fun snapshot(file: File): Snapshot {
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        val now = clock()
        val session = requireNotNull(file.parentFile).name
        // Stagger integrity sweeps across days, even when many archives were imported together.
        val lifetime = (96L + Math.floorMod(session.hashCode(), 73)) * 3_600_000L
        known[file]?.let {
            if (it.fileKey == attrs.fileKey() && it.expected.get() == attrs.size() &&
                it.data.limit == attrs.size() && it.modified == attrs.lastModifiedTime() &&
                now - it.scannedMs in 0 until lifetime) return it.data
        }
        if (cache != null && known[file] == null) {
            restore(file, attrs, now, lifetime)?.let {
                known[file] = it
                return it.data
            }
        }
        val limit = completeBytes(file, attrs.size())
        // Only extend an index across writes we observed. Recovery, rewrites, unknown
        // growth, truncated files and the periodic reconciliation all rescan from zero.
        val prior = known[file]?.takeIf {
            it.fileKey == attrs.fileKey() && it.expected.get() == limit && limit == attrs.size() &&
                (limit > it.data.limit || it.modified == attrs.lastModifiedTime()) &&
                now - it.scannedMs in 0 until lifetime
        }
        if (prior != null && limit == prior.data.limit) return prior.data
        val offset = prior?.data?.limit ?: 0L
        val rows = linkedMapOf<String, Segment>()
        prior?.data?.segments?.forEach { rows[it.name] = it }
        file.inputStream().use { source ->
            source.channel.position(offset)
            source.bounded(limit - offset).bufferedReader().forEachLine { line ->
                if ("segment_closed" !in line) return@forEachLine
                val event = JSONObject(line)
                if (event.optString("event") == "segment_closed") {
                    val entry = Segment(session, event.getString("file"), event.getLong("bytes"), event.getString("sha256"))
                    rows[entry.name] = entry
                }
            }
        }
        val data = Snapshot(limit, rows.values.toList())
        known[file] = Cached(data, attrs.fileKey(), attrs.lastModifiedTime(), prior?.scannedMs ?: now)
        if (cache != null && limit == attrs.size()) persist(file, attrs, known.getValue(file))
        return data
    }

    // Private, disposable metadata only. Never use a disk checkpoint to infer an
    // unseen append: any difference after restart requires a scan of that session.
    private fun checkpoint(file: File) = File(cache, file.absolutePath.byteInputStream().sha256())
    private fun stamp(file: File, attrs: BasicFileAttributes) =
        "v1/$file/${attrs.fileKey()}/${attrs.size()}/${attrs.lastModifiedTime()}"

    private fun restore(file: File, attrs: BasicFileAttributes, now: Long, lifetime: Long): Cached? {
        val path = checkpoint(file)
        if (path.length() !in 33L..4_194_304L) return null
        return try {
            val bytes = path.readBytes()
            val n = bytes.size - 32
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            digest.update(bytes, 0, n)
            if (!digest.digest().contentEquals(bytes.copyOfRange(n, bytes.size))) return null
            DataInputStream(ByteArrayInputStream(bytes, 0, n)).use { input ->
                if (input.readUTF() != stamp(file, attrs)) return null
                val scanned = input.readLong()
                if (now - scanned !in 0 until lifetime) return null
                val rows = List(input.readInt().also { require(it in 0..50000) }) {
                    Segment.read(input).also { require(it.session == file.parentFile!!.name) }
                }
                require(input.read() == -1)
                Cached(Snapshot(attrs.size(), rows), attrs.fileKey(), attrs.lastModifiedTime(), scanned)
            }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }

    private fun persist(file: File, attrs: BasicFileAttributes, entry: Cached) {
        if (entry.data.segments.size > 50000) return
        val path = checkpoint(file)
        try {
            path.parentFile!!.mkdirs()
            val tmp = File.createTempFile("idx", ".tmp", path.parentFile)
            try {
                val hash = java.security.MessageDigest.getInstance("SHA-256")
                tmp.outputStream().buffered().use { output ->
                    val data = DataOutputStream(java.security.DigestOutputStream(output, hash))
                    data.writeUTF(stamp(file, attrs))
                    data.writeLong(entry.scannedMs)
                    data.writeInt(entry.data.segments.size)
                    entry.data.segments.forEach { it.send(data) }
                    output.write(hash.digest())
                }
                if (tmp.length() <= 4_194_304L) Files.move(tmp.toPath(), path.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally { tmp.delete() }
        } catch (_: IOException) { /* The journal remains authoritative even on a full disk. */ }
    }
}
