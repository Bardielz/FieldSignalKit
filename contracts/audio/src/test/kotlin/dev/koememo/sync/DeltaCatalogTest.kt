package dev.koememo.sync

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.nio.file.Files

class DeltaCatalogTest {
    private val catalog = segmentCatalog
    @Test fun batchVerificationDiscardsPartialStateAfterAnInputFailure() {
        val reader = Sha256Reader()
        val broken = object : InputStream() {
            var n = 0
            override fun read(): Int = if (++n > 30) throw IOException("cut") else 1
        }
        assertThrows(IOException::class.java) { reader.read(broken) }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            reader.read("abc".byteInputStream()))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            reader.read("".byteInputStream()))
    }

    private fun segment(n: Int) = Segment("20261212-183025-4c2e1312",
        "run-0123abcd-" + n.toString().padStart(4, '0') + ".aac", 32768, n.toString(16).padStart(64, '0'))

    private fun exchange(client: DeltaCatalog.Index<Segment>, server: DeltaCatalog.Index<Segment>,
                         have: (Segment) -> Boolean = { true }): Pair<DeltaCatalog.Listing<Segment>, Int> {
        val request = ByteArrayOutputStream()
        val reply = ByteArrayOutputStream()
        catalog.request(DataOutputStream(request), client)
        catalog.respond(DataInputStream(request.toByteArray().inputStream()), DataOutputStream(reply), server, have)
        val input = DataInputStream(reply.toByteArray().inputStream())
        val received = catalog.receive(input, client)
        assertEquals(-1, input.read())
        assertEquals(server.items, received.index.items)
        assertEquals(server.id, received.index.id)
        assertEquals(server.sequence, received.index.sequence)
        server.items.forEachIndexed { i, item -> assertEquals(have(item), received.receipts[i]) }
        return received to request.size() + reply.size()
    }

    @Test fun warmExchangeCostsLessThanOnePercentOfLegacyForOneNewObject() {
        val items = (1..634).map(::segment)
        val history = catalog.update(catalog.empty(), items.dropLast(1))
        val old = ByteArrayOutputStream()
        DataOutputStream(old).use { out ->
            out.writeInt(items.size)
            items.forEach { it.send(out); out.writeBoolean(it != items.last()) }
        }
        val client = exchange(catalog.empty(), history).first.index
        val server = catalog.update(history, items)
        val (result, bytes) = exchange(client, server) { it != items.last() }
        assertFalse(result.full)
        assertEquals(listOf(items.last()), result.changed)
        assertEquals(78620, old.size())
        assertEquals(184, bytes)
        assertTrue(bytes * 100 < old.size())
        val (again, idleBytes) = exchange(result.index, server)
        assertTrue(again.changed.isEmpty())
        assertEquals(48, idleBytes)
        assertEquals(0, exchange(result.index, server) { false }.first.receipts.cardinality())
    }

    @Test fun changesAreOrderedByRevisionEvenWhenAnOlderRecordingReturns() {
        val a = segment(1)
        val b = segment(2)
        val c = segment(3)
        val first = catalog.update(catalog.empty(), listOf(a, b, c))
        assertSame(first, catalog.update(first, listOf(c, a, b)))
        val edited = b.copy(size = 64)
        val next = catalog.update(first, listOf(edited, c))
        val removed = exchange(first, next).first
        assertFalse(removed.full)
        assertEquals(listOf(c, edited), removed.index.items)
        val last = catalog.update(next, listOf(a, edited, c))
        assertEquals(listOf(a), exchange(removed.index, last).first.changed)
        assertEquals(listOf(edited, a), exchange(first, last).first.changed)
        assertTrue(exchange(last, first).first.full)
        assertTrue(exchange(first, catalog.update(catalog.empty(), listOf(a))).first.full)
        assertTrue(exchange(first, catalog.update(first, emptyList())).first.index.items.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { catalog.update(first, listOf(a, a)) }
    }

    @Test fun tornMessagesCannotAdvanceACursorOrModifyItsBase() {
        val first = catalog.update(catalog.empty(), listOf(segment(1)))
        val next = catalog.update(first, listOf(segment(1), segment(2)))
        val request = ByteArrayOutputStream()
        val reply = ByteArrayOutputStream()
        catalog.request(DataOutputStream(request), first)
        catalog.respond(DataInputStream(request.toByteArray().inputStream()), DataOutputStream(reply), next) { true }
        val bytes = reply.toByteArray()
        for (n in listOf(0, 8, 24, 48, bytes.size - 1)) {
            assertThrows(EOFException::class.java) {
                catalog.receive(DataInputStream(ByteArrayInputStream(bytes, 0, n)), first)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            catalog.receive(DataInputStream(bytes.inputStream()), catalog.empty())
        }
        assertEquals(listOf(segment(1)), first.items)
    }

    @Test fun aFreshCodecCanRecoverAndCorruptCachesAlwaysRequestAFullIndex() {
        val directory = Files.createTempDirectory("delta").toFile()
        try {
            val file = File(directory, "checkpoint")
            val index = catalog.update(catalog.empty(), listOf(segment(1), segment(2)))
            catalog.save(file, index)
            fun coldLoad() = DeltaCatalog<Segment>({ it.session + "/" + it.name }, Segment::send, Segment.Companion::read).load(file)
            assertEquals(index.items, coldLoad().items)
            assertEquals(48, exchange(coldLoad(), index).second)
            val bytes = file.readBytes()
            file.writeBytes(bytes.copyOf(bytes.size - 1))
            assertTrue(exchange(coldLoad(), index).first.full)
            bytes[9] = (bytes[9].toInt() xor 1).toByte()
            file.writeBytes(bytes)
            assertEquals(0L, coldLoad().id)
        } finally { directory.deleteRecursively() }
    }
}
