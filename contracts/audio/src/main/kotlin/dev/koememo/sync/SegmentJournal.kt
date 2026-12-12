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

/** An in-memory accelerator, never the source of truth. A writer need not wait for a scan. */
class SegmentJournal {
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
    private class Cached(val data: Snapshot, val fileKey: Any?, val modified: FileTime, val scannedNs: Long) {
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
        val limit = completeBytes(file, attrs.size())
        val now = System.nanoTime()
        // Only extend an index across writes we observed. Recovery, rewrites, unknown
        // growth, truncated files and the periodic reconciliation all rescan from zero.
        val prior = known[file]?.takeIf {
            it.fileKey == attrs.fileKey() && it.expected.get() == limit && limit == attrs.size() &&
                (limit > it.data.limit || it.modified == attrs.lastModifiedTime()) &&
                now - it.scannedNs < 600_000_000_000L
        }
        if (prior != null && limit == prior.data.limit) return prior.data
        val offset = prior?.data?.limit ?: 0L
        val rows = linkedMapOf<String, Segment>()
        prior?.data?.segments?.forEach { rows[it.name] = it }
        val session = requireNotNull(file.parentFile).name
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
        known[file] = Cached(data, attrs.fileKey(), attrs.lastModifiedTime(), prior?.scannedNs ?: now)
        return data
    }
}
