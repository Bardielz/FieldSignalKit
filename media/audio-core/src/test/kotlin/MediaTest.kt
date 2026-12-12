import io.github.bardielz.fieldsignalkit.media.*
import io.github.bardielz.fieldsignalkit.recovery.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MediaTest {
    @Test fun cumulativeTimeAndChannels() {
        assertEquals(16000L * 86400, scaleFrames(44100L * 86400, 44100, 16000))
        assertNull(MediaInterval(1, 5).intersect(MediaInterval(5, 7)))
        assertEquals(MediaInterval(3, 5), MediaInterval(1, 5).intersect(MediaInterval(3, 7)))
        val stereo = floatArrayOf(1f, -1f, 0f, 0.5f)
        assertArrayEquals(floatArrayOf(0f, 0.25f), Pcm.mono(stereo, 2, 0, 2), 0f)
        assertArrayEquals(floatArrayOf(-1f, 0.5f), Pcm.mono(stereo, 2, 0, 2, 1), 0f)
        assertEquals(-6.0206, Pcm.dbfs16le(byteArrayOf(0, -64)), 0.0001)
    }
    @Test fun droppedSamplesAdvanceClockAndEndAlwaysFits() {
        val q = Pcm16Queue(2, 1)
        val data = byteArrayOf(0,-128,0,64)
        assertTrue(q.offer(data, 4))
        data.fill(0)
        assertFalse(q.offer(data, 4))
        q.finishInput()
        q.finishInput()
        assertEquals(2L, q.frames)
        assertTrue(q.read { pos, pcm ->
            assertEquals(0L, pos)
            assertArrayEquals(floatArrayOf(-1f,0.5f), pcm, 0f)
        })
        assertFalse(q.read { _, _ -> fail() })
    }
    @Test fun truncatedAdtsStopsAtLastFullFrame() {
        val frame = byteArrayOf(-1,-15,96,64,1,31,-4,0)
        val source = File.createTempFile("source", ".aac")
        val copy = File.createTempFile("prefix", ".aac")
        try {
            source.writeBytes(frame + frame.copyOf(7))
            val prefix = checkNotNull(AudioScanner.adts(source))
            assertEquals(64000L, prefix.durationUs)
            assertFalse(prefix.complete)
            prefix.copyTo(source, copy)
            assertEquals(15L, source.length())
            assertArrayEquals(frame, copy.readBytes())
            assertTrue(AudioScanner.adts(copy)!!.complete)
            source.writeBytes(frame.copyOf(7))
            assertNull(AudioScanner.adts(source))
        } finally { source.delete(); copy.delete() }
    }
}
