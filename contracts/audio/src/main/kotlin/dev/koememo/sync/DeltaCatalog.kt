package dev.koememo.sync

import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.BitSet

/**
 * Single-writer catalog using Syncthing BEP's index ID / sequence semantics.
 * This is an application codec, not the BEP wire format. Slots in a transfer
 * always refer to live rows ordered by sequence, never to transfer priority.
 */
class DeltaCatalog<T>(
    private val key: (T) -> String,
    private val encode: (T, DataOutputStream) -> Unit,
    private val decode: (DataInputStream) -> T
) {
    data class Row<T>(val sequence: Long, val item: T, val removed: Boolean = false)
    class Index<T> internal constructor(val id: Long, internal val rows: List<Row<T>>) {
        val sequence = rows.lastOrNull()?.sequence ?: 0L
        val items = rows.mapNotNull { if (it.removed) null else it.item }
    }
    data class Listing<T>(val index: Index<T>, val changed: List<T>, val full: Boolean, val receipts: BitSet)

    // Missing generations always force a full index, even if both counts happen to match.
    fun empty() = Index<T>(0, emptyList())

    private fun count(n: Int) = n.also { require(it in 0..100_000) }

    /** Touching an existing key moves it to the end. Tombstones affect metadata only. */
    fun update(previous: Index<T>, current: List<T>): Index<T> {
        count(current.size)
        val old = previous.rows.associateByTo(linkedMapOf()) { key(it.item) }
        val present = hashSetOf<String>()
        var sequence = previous.sequence
        for (item in current) {
            val id = key(item)
            require(present.add(id))
            val row = old[id]
            if (row == null || row.removed || row.item != item) {
                old.remove(id)
                old[id] = Row(++sequence, item)
            }
        }
        for (row in previous.rows) {
            val id = key(row.item)
            if (!row.removed && id !in present) {
                old.remove(id)
                old[id] = Row(++sequence, row.item, true)
            }
        }
        if (previous.id == 0L || old.size > 100_000 || old.size - current.size > 1024 || sequence < 0) {
            val random = SecureRandom()
            var id: Long
            do { id = random.nextLong() } while (id == 0L || id == previous.id)
            return Index(id, current.mapIndexed { i, item -> Row(i + 1L, item) })
        }
        return if (sequence == previous.sequence) previous else Index(previous.id, old.values.toList())
    }

    fun request(out: DataOutputStream, previous: Index<T>) {
        out.writeLong(previous.id)
        out.writeLong(previous.sequence)
        out.flush()
    }

    private fun writeRow(out: DataOutputStream, row: Row<T>) {
        out.writeLong(row.sequence)
        out.writeBoolean(row.removed)
        encode(row.item, out)
    }

    /** Refresh receipts independently. A lost receipt must be repairable without a new object. */
    fun respond(input: DataInputStream, out: DataOutputStream, index: Index<T>, received: (T) -> Boolean) {
        require(index.id != 0L)
        val id = input.readLong()
        val sequence = input.readLong()
        val start = if (id == index.id && sequence in 1..index.sequence) sequence else 0L
        val from = index.rows.binarySearchBy(start) { it.sequence }.let { if (it >= 0) it + 1 else -it - 1 }
        out.writeLong(index.id)
        out.writeLong(start)
        out.writeLong(index.sequence)
        out.writeInt(index.rows.size - from)
        for (i in from until index.rows.size) writeRow(out, index.rows[i])
        val missing = BitSet()
        index.items.forEachIndexed { i, item -> if (!received(item)) missing.set(i) }
        val missingCount = missing.cardinality()
        if (missingCount * 4 < (missing.length() + 7) / 8) {
            out.writeInt(-missingCount)
            var i = missing.nextSetBit(0)
            while (i >= 0) {
                out.writeInt(i)
                i = missing.nextSetBit(i + 1)
            }
        } else {
            val bits = missing.toByteArray()
            out.writeInt(bits.size)
            out.write(bits)
        }
        out.flush()
    }

    private fun merge(input: DataInputStream, base: Index<T>, progress: () -> Unit): Pair<Index<T>, List<T>> {
        val size = count(input.readInt())
        if (size == 0) return base to emptyList()
        val rows = base.rows.associateByTo(linkedMapOf()) { key(it.item) }
        val changed = ArrayList<T>(size)
        var last = base.sequence
        repeat(size) {
            val seq = input.readLong()
            require(seq > last)
            val removed = input.readBoolean()
            val item = decode(input)
            val id = key(item)
            val prior = rows.remove(id)
            require(prior == null || prior.sequence <= base.sequence)
            rows[id] = Row(seq, item, removed)
            changed.add(item)
            last = seq
            progress()
        }
        count(rows.size)
        return Index(base.id, rows.values.toList()) to changed
    }

    fun receive(input: DataInputStream, previous: Index<T>, progress: () -> Unit = {}): Listing<T> {
        val id = input.readLong()
        val start = input.readLong()
        val end = input.readLong()
        require(id != 0L && end >= start && (start == 0L || (id == previous.id && start == previous.sequence)))
        val base = if (start == 0L) Index<T>(id, emptyList()) else previous
        val (index, changed) = merge(input, base, progress)
        require(index.sequence == end)
        val size = input.readInt()
        require(size in -index.items.size..(index.items.size + 7) / 8)
        val receipts = if (size >= 0) BitSet.valueOf(ByteArray(size).also(input::readFully)) else BitSet().apply {
            var last = -1
            repeat(-size) {
                val slot = input.readInt()
                require(slot > last && slot < index.items.size)
                set(slot)
                last = slot
            }
        }
        require(receipts.length() <= index.items.size)
        receipts.flip(0, index.items.size)
        return Listing(index, changed, start == 0L, receipts)
    }

    private class Cached<T>(val attrs: BasicFileAttributes, val index: Index<T>)
    private val recent = linkedMapOf<File, Cached<T>>()

    private fun remember(file: File, attrs: BasicFileAttributes, index: Index<T>) {
        if (recent.size >= 4) recent.remove(recent.keys.first())
        if (index.items.size <= 10_000) recent[file] = Cached(attrs, index)
    }

    /** A torn or corrupt disposable cache is a cold start. The cursor and all rows move together. */
    @Synchronized fun load(file: File): Index<T> {
        return try {
            val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            recent[file]?.let {
                if (attrs.fileKey() != null && attrs.fileKey() == it.attrs.fileKey() &&
                    attrs.size() == it.attrs.size() && attrs.lastModifiedTime() == it.attrs.lastModifiedTime())
                    return it.index
            }
            require(attrs.size() >= 48)
            val hash = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { raw ->
                val stream = DigestInputStream(raw.bounded(attrs.size() - 32), hash)
                val input = DataInputStream(stream.buffered())
                require(input.readInt() == 1)
                val id = input.readLong()
                require(id != 0L)
                val index = merge(input, Index<T>(id, emptyList())) {}.first
                require(input.read() == -1)
                val expected = ByteArray(32).also(DataInputStream(raw)::readFully)
                require(raw.read() == -1 && MessageDigest.isEqual(expected, hash.digest()))
                remember(file, attrs, index)
                index
            }
        } catch (_: IOException) {
            empty()
        } catch (_: IllegalArgumentException) {
            empty()
        }
    }

    @Synchronized fun save(file: File, index: Index<T>) {
        require(index.id != 0L)
        val temp = File.createTempFile("catalog-", ".tmp", file.absoluteFile.parentFile)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            val stream = DigestOutputStream(temp.outputStream(), hash)
            DataOutputStream(stream.buffered()).use { out ->
                out.writeInt(1)
                out.writeLong(index.id)
                out.writeInt(count(index.rows.size))
                index.rows.forEach { writeRow(out, it) }
                out.flush()
                stream.on(false)
                out.write(hash.digest())
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            remember(file, Files.readAttributes(file.toPath(), BasicFileAttributes::class.java), index)
        } finally {
            temp.delete()
        }
    }
}
