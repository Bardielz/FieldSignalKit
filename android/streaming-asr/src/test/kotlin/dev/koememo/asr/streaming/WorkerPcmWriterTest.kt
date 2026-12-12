package dev.koememo.asr.streaming

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class WorkerPcmWriterTest {
    @Test fun consecutiveWindowsKeepWireFormatAcrossBufferBoundaries() {
        val pcm = WorkerPcmWriter()
        val output = ByteArrayOutputStream()
        val samples = FloatArray(16_003) { (it - 8000) / 8192f }
        val tail = floatArrayOf(-0f, 0.125f)
        pcm.write(output, samples)
        pcm.write(output, FloatArray(0))
        pcm.write(output, tail)
        val expected = ByteBuffer.allocate((samples.size + tail.size) * 4).order(ByteOrder.LITTLE_ENDIAN)
        expected.asFloatBuffer().put(samples).put(tail)
        assertArrayEquals(expected.array(), output.toByteArray())
    }
}
