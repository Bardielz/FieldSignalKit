package dev.koememo.asr.streaming

import kotlin.math.PI
import kotlin.math.sin
import io.github.bardielz.fieldsignalkit.media.MonoPcmConverter
import org.junit.Assert.*
import org.junit.Test

class PcmFrontendTest {
    @Test fun pcmConversionWorksWithNoRecognizerAndArbitraryOutputRate() {
        val blocks = listOf(1, 20, 137, 352, 701, 1500, 1777, 1902)
        for (input in listOf(8000, 16000, 22050, 24000, 44100, 48000, 96000, 192000)) {
            for (output in listOf(8000, 16000, 24000, 44100, 48000, 96000, 192000)) {
                var frames = 0L
                MonoPcmConverter(input, 2, output) { frames += it.size }.use { converter ->
                    blocks.forEach { converter.accept(FloatArray(it * 2)) }
                    converter.finish()
                }
                assertEquals("$input to $output", blocks.sum().toLong() * output / input, frames)
            }
        }
    }

    private class Sink : PcmTranscriptStream {
        val audio = ArrayList<Float>()
        override fun accept(pcm: FloatArray) { for (v in pcm) audio += v }
        override fun reset() = audio.clear()
        override fun finish() {}
        override fun close() {}
    }

    @Test fun rightOnlyStereoSurvivesIrregularBlocksAndReset() {
        val frames = 44100 + 83
        val stereo = FloatArray(frames * 2) { i ->
            if (i % 2 == 0) 0f else sin(2 * PI * 440 * (i / 2) / 44100).toFloat()
        }
        fun convert(blockFrames: IntArray, channel: Int? = null): FloatArray {
            val sink = Sink()
            sink.withInputFormat(PcmFormat(44100, 2, channel)).use { stream ->
                stream.accept(stereo.copyOfRange(0, 674))
                stream.reset()
                var from = 0
                var block = 0
                while (from < frames) {
                    val to = minOf(frames, from + blockFrames[block++ % blockFrames.size])
                    stream.accept(stereo.copyOfRange(2 * from, 2 * to))
                    from = to
                }
                stream.finish()
                stream.finish()
            }
            return sink.audio.toFloatArray()
        }
        val split = intArrayOf(1, 13, 307, 891, 2)
        val mono = convert(split)
        assertEquals(frames * 16000 / 44100, mono.size)
        assertArrayEquals(convert(intArrayOf(frames)), mono, 1e-6f)
        assertTrue(mono.max() in 0.45f..0.55f)
        assertTrue(convert(split, 0).all { it == 0f })
        assertTrue(convert(split, 1).max() > 0.90f)
    }

    @Test fun splittingIntoSingleFramesKeepsTheResamplingPhase() {
        for (rate in listOf(8000, 11025, 16001, 24000, 48000, 88200, 96000)) {
            val pcm = FloatArray(971) { sin(2 * PI * 441 * it / rate).toFloat() }
            fun render(step: Int): FloatArray {
                val sink = Sink()
                sink.withInputFormat(PcmFormat(rate)).use { stream ->
                    for (from in pcm.indices step step) {
                        stream.accept(pcm.copyOfRange(from, minOf(pcm.size, from + step)))
                    }
                    stream.finish()
                }
                return sink.audio.toFloatArray()
            }
            val full = render(pcm.size)
            assertEquals(pcm.size * 16000 / rate, full.size)
            assertArrayEquals("input rate $rate", full, render(1), 1e-6f)
        }
    }

    @Test fun monoPassesThroughAndUpsamplingKeepsTheSourceClock() {
        val sink = Sink()
        assertSame(sink, sink.withInputFormat(PcmFormat(16000)))
        sink.withInputFormat(PcmFormat(8000)).use { stream ->
            repeat(73) { stream.accept(floatArrayOf(0.8f)) }
            stream.finish()
        }
        assertEquals(146, sink.audio.size)
        assertTrue(sink.audio.max() > 0.7f)
    }
}
