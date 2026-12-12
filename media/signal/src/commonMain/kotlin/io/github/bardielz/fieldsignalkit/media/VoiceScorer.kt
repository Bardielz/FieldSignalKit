package io.github.bardielz.fieldsignalkit.media

/** Mono signed 16-bit little-endian PCM at the configured rate. */
interface VoiceScorer : AutoCloseable {
    fun score(pcm: ByteArray, size: Int): Float
}
