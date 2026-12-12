import dev.watchmemory.recording.infrastructure.storage.OpusSegmentWriter
import io.github.bardielz.fieldsignalkit.recovery.AudioScanner
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class RecoveryTest {
    @get:Rule val dir = TemporaryFolder()
    @Test fun lastBadPageNeverReplacesGoodData() {
        val file = dir.root.resolve("run-0001.ogg")
        OpusSegmentWriter(dir.root, "run") {}.use { writer ->
            writer.configureHeader("OpusHead".toByteArray() + byteArrayOf(1, 1) + ByteArray(9))
            repeat(51) { writer.write(byteArrayOf(-8, -1, -2), it * 20000L, 3) }
        }
        assertTrue(AudioScanner.opus(file)!!.complete)
        val corrupt = file.readBytes().apply { this[lastIndex] = 0 }
        file.writeBytes(corrupt)
        val valid = checkNotNull(AudioScanner.opus(file))
        assertFalse(valid.complete)
        assertEquals(1000000L, valid.durationUs)
        val copy = dir.newFile()
        valid.copyTo(file, copy)
        assertTrue(AudioScanner.opus(copy)!!.complete)
        assertArrayEquals(corrupt, file.readBytes())
    }
}
