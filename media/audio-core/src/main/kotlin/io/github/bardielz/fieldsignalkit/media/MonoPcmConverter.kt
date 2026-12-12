package io.github.bardielz.fieldsignalkit.media

internal object NativeResampler {
    init { System.loadLibrary("koe_pcm") }
    external fun create(rate: Int, target: Int): Long
    external fun latency(handle: Long): Int
    external fun process(handle: Long, input: FloatArray, output: FloatArray): Int
    external fun release(handle: Long)
}

/** One continuous stream of interleaved floats. Output is borrowed until the callback returns.
 * Equal-rate selection and mixing are pure Kotlin. Rate changes require the PCM native library.
 * finish drains the filter, reset abandons old phase, and close discards any undrained tail. */
class MonoPcmConverter(
    private val rate: Int,
    private val channels: Int,
    private val target: Int,
    private val selectedChannel: Int? = null,
    private val emit: (FloatArray) -> Unit
) : AutoCloseable {
    init {
        require(rate in 8000..192000 && target in 8000..192000 && channels in 1..32)
        require(selectedChannel == null || selectedChannel in 0 until channels)
    }

    private fun scaled(frames: Long) = scaleFrames(frames, rate, target)
    private var handle = 0L
    private var skip = 0
    private var inputFrames = 0L
    private var emitted = 0L
    private var finished = false
    private var closed = false

    fun accept(pcm: FloatArray) {
        check(!finished && !closed)
        require(pcm.size % channels == 0) { "Incomplete interleaved PCM frame" }
        val frames = pcm.size / channels
        var from = 0
        while (from < frames) {
            val count = minOf(4096, frames - from)
            val mono = if (channels == 1 && count == pcm.size) pcm else
                Pcm.mono(pcm, channels, from, count, selectedChannel)
            inputFrames += count
            if (rate == target) emit(mono) else convert(mono)
            from += count
        }
    }

    private fun convert(mono: FloatArray) {
        if (handle == 0L) {
            handle = NativeResampler.create(rate, target)
            check(handle != 0L) { "Cannot initialize PCM resampler" }
            skip = NativeResampler.latency(handle)
        }
        // One extra fractional frame and headroom for the resampler's retained phase.
        val out = FloatArray(scaled(mono.size.toLong()).toInt() + 8)
        val written = NativeResampler.process(handle, mono, out)
        check(written >= 0) { "Incomplete PCM conversion" }
        val first = minOf(written, skip)
        skip -= first
        val count = minOf((written - first).toLong(), scaled(inputFrames) - emitted).toInt()
        if (count > 0) {
            emit(out.copyOfRange(first, first + count))
            emitted += count
        }
    }

    fun finish() {
        check(!closed)
        if (finished) return
        if (handle != 0L) {
            // Drain the delayed filter tail while keeping the output clock bounded by the source duration.
            val missing = scaled(inputFrames) - emitted
            if (missing > 0) {
                convert(FloatArray(((missing + skip + 2) * rate / target + 2).toInt()))
                check(emitted == scaled(inputFrames))
            }
        }
        finished = true
    }

    private fun releaseConverter() {
        if (handle != 0L) NativeResampler.release(handle)
        handle = 0
    }

    fun reset() {
        check(!closed)
        releaseConverter()
        inputFrames = 0
        emitted = 0
        finished = false
    }

    override fun close() {
        if (!closed) {
            closed = true
            releaseConverter()
        }
    }
}
