package io.github.bardielz.fieldsignalkit.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/** Mono ASR input conditioner. Owned by one continuous stream, never by the recording writer. */
class DistantSpeechEnhancer(val sampleRate: Int) {
    init { require(sampleRate in 8000..192000) }

    // Second-order Butterworth high-pass removes handling noise and rumble.
    private val k = tan(PI * 90 / sampleRate)
    private val b0 = 1 / (1 + sqrt(2.0) * k + k * k)
    private val a1 = 2 * (k * k - 1) * b0
    private val a2 = (1 - sqrt(2.0) * k + k * k) * b0
    private var z1 = 0.0
    private var z2 = 0.0

    // Differences of adjacent low-pass outputs plus the residual sum back to the input.
    private val cutoffs = intArrayOf(250, 650, 1500, 3200)
    private val alpha = DoubleArray(cutoffs.size) { 1 - exp(-2 * PI * cutoffs[it] / sampleRate) }
    private val low = DoubleArray(cutoffs.size)
    private val bands = cutoffs.size + 1
    private val power = DoubleArray(bands)
    private val smoothed = DoubleArray(bands)
    private val floor = DoubleArray(bands)
    private val minimum = DoubleArray(bands) { Double.POSITIVE_INFINITY }
    private val priorMinimum = minimum.copyOf()
    private val gain = DoubleArray(bands) { 1.0 }
    private val gainStep = DoubleArray(bands)
    private val frameSize = sampleRate / 100
    private var inFrame = 0
    private var frames = 0L

    fun process(pcm: FloatArray) {
        for (i in pcm.indices) {
            val input = pcm[i].toDouble()
            val high = b0 * input + z1
            z1 = -2 * b0 * input - a1 * high + z2
            z2 = b0 * input - a2 * high
            var previous = 0.0
            var mixed = 0.0
            for (band in 0 until bands) {
                val bandTop = if (band == low.size) high else {
                    low[band] += alpha[band] * (high - low[band])
                    low[band]
                }
                val value = bandTop - previous
                previous = bandTop
                power[band] += value * value
                gain[band] += gainStep[band]
                mixed += value * gain[band]
            }
            // Retain half the high-passed input to limit distortion from uncertain band estimates.
            mixed = 0.50 * mixed + 0.50 * high
            val level = abs(mixed)
            // Soft knee above -1.9 dBFS. Quiet speech stays linear.
            pcm[i] = if (level <= 0.8) mixed.toFloat()
                else (mixed / level * (1 - 0.2 / (1 + (level - 0.8) / 0.2))).toFloat()
            if (++inFrame == frameSize) updateGains()
        }
    }

    private fun updateGains() {
        var energy = 0.0
        for (band in power.indices) {
            val p = power[band] / frameSize
            power[band] = p
            smoothed[band] = if (frames == 0L) p else smoothed[band] + 0.18 * (p - smoothed[band])
            minimum[band] = min(minimum[band], smoothed[band])
            val estimate = min(priorMinimum[band], minimum[band]).coerceAtLeast(1e-9)
            floor[band] = if (frames == 0L) estimate else
                floor[band] + (if (estimate < floor[band]) 0.15 else 0.04) * (estimate - floor[band])
            energy += p
        }
        // Boost only bands standing above their recent background, up to +12 dB.
        val boost = (0.065 / sqrt(energy.coerceAtLeast(1e-9))).coerceIn(1.0, 4.0)
        for (band in power.indices) {
            val p = power[band].coerceAtLeast(1e-9)
            val contrast = (1 - 1.5 * floor[band] / p).coerceIn(0.0, 1.0)
            val target = 0.40 + contrast * (boost - 0.40)
            val follow = if (target < gain[band]) 0.55 else 0.25
            gainStep[band] = (target - gain[band]) * follow / frameSize
            power[band] = 0.0
        }
        frames++
        if (frames % 40 == 0L) {
            minimum.copyInto(priorMinimum)
            minimum.fill(Double.POSITIVE_INFINITY)
        }
        inFrame = 0
    }
}
