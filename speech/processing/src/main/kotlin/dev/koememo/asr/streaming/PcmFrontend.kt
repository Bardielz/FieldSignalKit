package dev.koememo.asr.streaming

/** Interleaved, normalized Float PCM. A null channel mixes all input channels with equal weights. */
data class PcmFormat(val sampleRate: Int, val channels: Int = 1, val selectedChannel: Int? = null) {
    init {
        require(sampleRate in 8000..96000)
        require(channels in 1..32)
        require(selectedChannel == null || selectedChannel in 0 until channels)
    }

    /** Caption journals use one 16 kHz clock regardless of capture format. */
    fun captionSamples(sourceFrames: Long): Long = io.github.bardielz.fieldsignalkit.media.scaleFrames(sourceFrames, sampleRate, 16000)
}

/** Feed one complete block of interleaved signed PCM16 from AudioRecord.read(shortArray, …). */
fun PcmTranscriptStream.acceptPcm16(samples: ShortArray, count: Int = samples.size) {
    require(count in 0..samples.size)
    accept(FloatArray(count) { samples[it] / 32768f })
}

internal object NativeResampler {
    init { System.loadLibrary("koe_pcm") }
    external fun create(rate: Int): Long
    external fun latency(handle: Long): Int
    external fun process(handle: Long, input: FloatArray, output: FloatArray): Int
    external fun release(handle: Long)
}

/** The returned stream owns this decoder. Each input block must contain complete interleaved frames. */
fun PcmTranscriptStream.withInputFormat(format: PcmFormat): PcmTranscriptStream =
    if (format.sampleRate == 16000 && format.channels == 1) this else ConvertingStream(this, format)

private class ConvertingStream(
    private val decoder: PcmTranscriptStream,
    private val format: PcmFormat,
) : PcmTranscriptStream {
    private var handle = 0L
    private var skip = 0
    private var inputFrames = 0L
    private var emitted = 0L
    private var finished = false
    private var closed = false

    override fun accept(pcm: FloatArray) {
        check(!finished && !closed)
        require(pcm.size % format.channels == 0) { "Incomplete interleaved PCM frame" }
        val frames = pcm.size / format.channels
        var from = 0
        while (from < frames) {
            val count = minOf(4096, frames - from)
            val mono = if (format.channels == 1 && count == pcm.size) pcm else
                io.github.bardielz.fieldsignalkit.media.Pcm.mono(pcm, format.channels, from, count, format.selectedChannel)
            inputFrames += count
            if (format.sampleRate == 16000) decoder.accept(mono) else convert(mono)
            from += count
        }
    }

    private fun convert(mono: FloatArray) {
        if (handle == 0L) {
            handle = NativeResampler.create(format.sampleRate)
            check(handle != 0L) { "Cannot initialize PCM resampler" }
            skip = NativeResampler.latency(handle)
        }
        // One extra fractional frame and headroom for the resampler's retained phase.
        val out = FloatArray(format.captionSamples(mono.size.toLong()).toInt() + 8)
        val written = NativeResampler.process(handle, mono, out)
        check(written >= 0) { "Incomplete PCM conversion" }
        val first = minOf(written, skip)
        skip -= first
        val count = minOf((written - first).toLong(), format.captionSamples(inputFrames) - emitted).toInt()
        if (count > 0) {
            decoder.accept(out.copyOfRange(first, first + count))
            emitted += count
        }
    }

    override fun finish() {
        check(!closed)
        if (finished) return
        if (handle != 0L) {
            // Drain the delayed filter tail while keeping the caption clock bounded by the source duration.
            val missing = format.captionSamples(inputFrames) - emitted
            if (missing > 0) {
                convert(FloatArray(((missing + skip + 2) * format.sampleRate / 16000 + 2).toInt()))
                check(emitted == format.captionSamples(inputFrames))
            }
        }
        decoder.finish()
        finished = true
    }

    private fun releaseConverter() {
        if (handle != 0L) NativeResampler.release(handle)
        handle = 0
    }

    override fun reset() {
        check(!closed)
        releaseConverter()
        inputFrames = 0
        emitted = 0
        finished = false
        decoder.reset()
    }

    override fun close() {
        if (!closed) {
            closed = true
            releaseConverter()
            decoder.close()
        }
    }
}
