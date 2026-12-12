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

/** The returned stream owns this decoder. Each input block must contain complete interleaved frames. */
fun PcmTranscriptStream.withInputFormat(format: PcmFormat): PcmTranscriptStream =
    if (format.sampleRate == 16000 && format.channels == 1) this else ConvertingStream(this, format)

private class ConvertingStream(
    private val decoder: PcmTranscriptStream,
    format: PcmFormat
) : PcmTranscriptStream {
    private val converter = io.github.bardielz.fieldsignalkit.media.MonoPcmConverter(
        format.sampleRate, format.channels, 16000, format.selectedChannel, decoder::accept)
    private var finished = false
    private var closed = false

    override fun accept(pcm: FloatArray) = converter.accept(pcm)
    override fun finish() {
        check(!closed)
        if (finished) return
        converter.finish()
        decoder.finish()
        finished = true
    }
    override fun reset() {
        converter.reset()
        decoder.reset()
        finished = false
    }
    override fun close() {
        if (closed) return
        closed = true
        try { converter.close() } finally { decoder.close() }
    }
}
