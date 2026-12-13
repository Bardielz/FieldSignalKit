package dev.koememo.sync

import java.io.*
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class SegmentJournalTest {
    private val hash = "a".repeat(64)
    private fun row(name: String) =
        """{"event":"segment_closed","file":"$name.aac","bytes":128,"sha256":"$hash","run":"r","playback_start_us":1,"end_pts_us":2}""" + "\n"

    @Test fun timelineAndCatalogShareTheExactSameBoundAcrossStopAndRecovery() {
        val dir = Files.createTempDirectory("archive").toFile()
        try {
            val journal = File(dir, "events.jsonl")
            val index = SegmentJournal()
            journal.writeText(row("one"))
            val first = index.snapshot(journal)
            val more = row("two") + """{"event":"run_stopped","wall_ms":123}""" + "\n"
            journal.appendText(more)
            index.appended(journal, more.toByteArray().size)
            fun render(snapshot: SegmentJournal.Snapshot): String {
                val out = ByteArrayOutputStream()
                val catalog = snapshot.segments.associate { it.name to it.hash }
                writeTimelineSnapshot(DataOutputStream(out), journal, catalog, true, snapshot.limit) {}
                TimelineTransfer.receive(DataInputStream(out.toByteArray().inputStream()), dir) {}
                return File(dir, TimelineJournal.FILE).readText()
            }
            val early = render(first)
            assertTrue("one.aac" in early)
            assertFalse("two.aac" in early || "run_stopped" in early)
            val second = index.snapshot(journal)
            assertEquals(2, second.segments.size)
            assertTrue("run_stopped" in render(second))
            assertFalse("run_stopped" in render(second.copy(segments = first.segments)))
            journal.appendText(row("torn").trimEnd())
            assertEquals(second, index.snapshot(journal))
            journal.writeText(row("new") + """{"event":"unclean_restart","wall_ms":987,"exit_history":"private"}""" + "\n")
            val restored = index.snapshot(journal)
            assertEquals("new.aac", restored.segments.single().name)
            val projected = render(restored)
            assertTrue("unclean_restart" in projected)
            assertFalse("private" in projected || "987" in projected)
            assertThrows(EOFException::class.java) { render(second) }
        } finally { dir.deleteRecursively() }
    }

    @Test fun onlyMatchingCompleteContextCanBeOmittedAndAMarkerInvalidatesIt() {
        val dir = Files.createTempDirectory("markers").toFile()
        try {
            val journal = File(dir, "events.jsonl").apply { writeText(row("one")) }
            val index = SegmentJournal()
            fun transfer(digest: String): Boolean {
                val wire = ByteArrayOutputStream()
                index.snapshot(journal).sendContext(DataOutputStream(wire), journal, mapOf("one.aac" to hash), digest) {}
                val input = DataInputStream(wire.toByteArray().inputStream())
                val sent = input.readBoolean()
                if (sent) TimelineTransfer.receive(input, dir) {}
                assertEquals(-1, input.read())
                return sent
            }
            assertTrue(transfer(""))
            val timeline = File(dir, TimelineJournal.FILE)
            val digest = timeline.sha256()
            assertFalse(transfer(digest))
            assertTrue(transfer("0".repeat(64)))
            val more = """{"event":"marker","wall_ms":200,"elapsed_ms":20}""" + "\n"
            journal.appendText(more)
            index.appended(journal, more.length)
            assertTrue(transfer(digest))
            assertTrue("marker" in timeline.readText())
        } finally { dir.deleteRecursively() }
    }

    @Test fun dailyRestartReusesIndexButDamageChangesAndExpiryRescan() {
        val dir = Files.createTempDirectory("archive").toFile()
        try {
            val cache = File(dir, "index")
            val file = File(dir, "events.jsonl").apply { writeText(row("one")) }
            val day = 86_400_000L
            fun read(at: Long) = SegmentJournal(cache) { at }.snapshot(file).segments.map { it.name }
            assertEquals(listOf("one.aac"), read(0))
            val saved = cache.listFiles()!!.single()
            val original = saved.readBytes()
            assertEquals(listOf("one.aac"), read(day))
            assertArrayEquals(original, saved.readBytes())
            saved.writeBytes(original.copyOf(45))
            assertEquals(listOf("one.aac"), read(day))
            val rebuilt = saved.readBytes()
            assertTrue(rebuilt.size > 45)
            assertEquals(listOf("one.aac"), read(day * 9))
            assertFalse(rebuilt.contentEquals(saved.readBytes()))
            file.appendText(row("two"))
            assertEquals(listOf("one.aac", "two.aac"), read(day * 9))
            file.writeText(row("end"))
            assertEquals(listOf("end.aac"), read(day * 9))
        } finally { dir.deleteRecursively() }
    }
}
