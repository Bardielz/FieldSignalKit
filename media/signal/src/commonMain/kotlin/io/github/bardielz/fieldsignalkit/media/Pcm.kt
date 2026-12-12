package io.github.bardielz.fieldsignalkit.media

import kotlin.math.log10
import kotlin.math.sqrt

/** Positions are cumulative frames, independent of the number of interleaved channels. */
fun scaleFrames(frames: Long, sourceRate: Int, targetRate: Int): Long {
    require(frames >= 0 && sourceRate > 0 && targetRate > 0)
    val fraction = (frames % sourceRate) * targetRate / sourceRate
    val whole = frames / sourceRate
    if (whole > (Long.MAX_VALUE - fraction) / targetRate) throw ArithmeticException("Frame clock overflow")
    return whole * targetRate + fraction
}

data class MediaInterval(val startUs: Long, val endUs: Long) {
    init { require(startUs <= endUs) }
    fun intersect(other: MediaInterval): MediaInterval? {
        val start = maxOf(startUs, other.startUs)
        val end = minOf(endUs, other.endUs)
        return if (start < end) MediaInterval(start, end) else null
    }
}

object Pcm {
    private fun sample(data: ByteArray, i: Int) =
        (data[i].toInt() and 255) or (data[i + 1].toInt() shl 8)

    fun decode16le(data: ByteArray, count: Int, output: FloatArray) {
        require(count in 0..data.size && count % 2 == 0 && output.size >= count / 2)
        for (i in 0 until count / 2) output[i] = sample(data, 2 * i) / 32768f
    }

    fun rms16le(data: ByteArray, count: Int = data.size): Double {
        require(count in 2..data.size && count % 2 == 0)
        var sum = 0.0
        for (i in 0 until count step 2) {
            val s = sample(data, i).toDouble()
            sum += s * s
        }
        return sqrt(sum / (count / 2)) / 32768.0
    }

    fun dbfs16le(data: ByteArray, count: Int = data.size) =
        20 * log10(maxOf(1.0 / 32768, rms16le(data, count)))

    /** Return owned mono frames, either an explicit channel or a uniform downmix. */
    fun mono(data: FloatArray, channels: Int, firstFrame: Int, frames: Int, channel: Int? = null): FloatArray {
        require(channels > 0 && data.size % channels == 0 && frames >= 0)
        require(firstFrame in 0..(data.size / channels - frames))
        require(channel == null || channel in 0 until channels)
        return FloatArray(frames) { i ->
            val start = (firstFrame + i) * channels
            if (channel != null) data[start + channel] else {
                var total = 0f
                for (c in 0 until channels) total += data[start + c]
                total / channels
            }
        }
    }
}
