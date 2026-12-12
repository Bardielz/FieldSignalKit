package dev.watchmemory.recording.infrastructure.storage

import dev.watchmemory.recording.application.EncodedAudioFormat
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class NegotiatedAacTest {
    @Test fun stereoHeaderAndEndTimeUseTheEncoderFormat() {
        val dir = Files.createTempDirectory("negotiated-aac").toFile()
        try {
            lateinit var segment: ClosedSegment
            SegmentWriter(dir, "phone") { segment = it }.use { writer ->
                writer.configure(EncodedAudioFormat(44100, 2, null))
                writer.write(byteArrayOf(1), 1000)
            }
            val header = dir.resolve(segment.name).readBytes()
            assertEquals(4, (header[2].toInt() ushr 2) and 15) // ADTS index for 44.1 kHz.
            assertEquals(2, ((header[2].toInt() and 1) shl 2) or ((header[3].toInt() ushr 6) and 3))
            assertEquals(1000L + 1024L * 1_000_000 / 44100, segment.endPtsUs)
        } finally {
            dir.deleteRecursively()
        }
    }
}
