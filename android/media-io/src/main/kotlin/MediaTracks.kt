package io.github.bardielz.fieldsignalkit.media.android

import android.media.*
import android.os.SystemClock
import dev.watchmemory.recording.infrastructure.opus.OpusPackets
import io.github.bardielz.fieldsignalkit.media.scaleFrames
import java.io.FileDescriptor
import java.nio.ByteOrder

data class Track(val index: Int, val mime: String, val language: String?, val durationUs: Long?)

fun selectAudio(tracks: List<Track>, index: Int? = null): Track =
    requireNotNull(tracks.firstOrNull { it.mime.startsWith("audio/") && (index == null || index == it.index) }) {
        "No matching audio track"
    }

/** Caller owns the descriptor. Track inspection never creates a decoder. */
object MediaTracks {
    private fun tracks(source: MediaExtractor) = List(source.trackCount) { index ->
        val format = source.getTrackFormat(index)
        Track(index, format.getString(MediaFormat.KEY_MIME).orEmpty(), format.getString(MediaFormat.KEY_LANGUAGE),
            if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else null)
    }

    fun inspect(fd: FileDescriptor): List<Track> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(fd)
            return tracks(extractor)
        } finally { extractor.release() }
    }

    /** Borrowed mono PCM. The fourth argument is the first frame's presentation time in microseconds.
     * Set raw flags only for elementary ADTS or standalone Ogg Opus, never for a movie. */
    fun decodeMono(fd: FileDescriptor, track: Int? = null, blockMs: Int = 100,
                   rawAdts: Boolean = false, oggOpus: Boolean = false,
                   cancelled: () -> Boolean = { false }, resumeFrame16k: Long = 0,
                   onStartFrame: (Long) -> Unit = {},
                   consume: (FloatArray, Int, Int, Long) -> Unit) {
        require(blockMs in 1..60000 && resumeFrame16k >= 0 && !(rawAdts && oggOpus))
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(fd)
            val selected = selectAudio(tracks(extractor), track)
            extractor.selectTrack(selected.index)
            val format = extractor.getTrackFormat(selected.index)
            val mime = selected.mime
            val landed = if (rawAdts) seekAacPreroll(extractor, format, resumeFrame16k) else null
            var discard = if (landed == null) 0L else resumeFrame16k - landed
            onStartFrame(if (landed == null) 0L else resumeFrame16k)
            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            require(rate in 8000..192000 && channels in 1..32)
            var startUs = 0L
            val toc = ByteArray(2)
            var opusUs = 0L
            var inputEnded = false
            var window = FloatArray((rate.toLong() * blockMs / 1000).toInt())
            var count = 0
            var lastProgress = SystemClock.elapsedRealtime()
            while (!Thread.currentThread().isInterrupted) {
                if (cancelled()) return
                check(SystemClock.elapsedRealtime() - lastProgress < 30000) { "Audio decoder timed out" }
                if (!inputEnded) {
                    val slot = codec.dequeueInputBuffer(10000)
                    if (slot >= 0) {
                        val input = checkNotNull(codec.getInputBuffer(slot))
                        input.clear()
                        val size = extractor.readSampleData(input, 0)
                        inputEnded = size < 0
                        val pts = when {
                            inputEnded -> 0L
                            oggOpus && mime == "audio/opus" -> opusUs
                            else -> extractor.sampleTime
                        }
                        if (!inputEnded) {
                            if (oggOpus && mime == "audio/opus") {
                                val n = minOf(2, size)
                                for (i in 0 until n) toc[i] = input.get(i)
                                opusUs += OpusPackets.samples(toc, n) * 1000000L / 48000
                            }
                            extractor.advance()
                        }
                        codec.queueInputBuffer(slot, 0, size.coerceAtLeast(0), pts,
                            if (inputEnded) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        lastProgress = SystemClock.elapsedRealtime()
                    }
                }
                val slot = codec.dequeueOutputBuffer(info, 10000)
                if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val decoded = codec.outputFormat
                    channels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    check(channels in 1..32)
                    check(decoded.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) == AudioFormat.ENCODING_PCM_16BIT)
                    if (count > 0) consume(window.copyOf(count), rate, count, startUs)
                    count = 0
                    rate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    check(rate in 8000..192000)
                    window = FloatArray((rate.toLong() * blockMs / 1000).toInt())
                } else if (slot >= 0) {
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val data = checkNotNull(codec.getOutputBuffer(slot)).order(ByteOrder.LITTLE_ENDIAN)
                            data.position(info.offset); data.limit(info.offset + info.size)
                            val shorts = data.asShortBuffer()
                            check(shorts.remaining() % channels == 0)
                            if (discard > 0) {
                                check(rate == 16000)
                                val skip = minOf(discard, (shorts.remaining() / channels).toLong()).toInt()
                                shorts.position(shorts.position() + skip * channels)
                                discard -= skip
                            }
                            val frameUs = info.presentationTimeUs + scaleFrames((shorts.position() / channels).toLong(), rate, 1000000)
                            if (count > 0 && !rawAdts && !oggOpus &&
                                kotlin.math.abs(frameUs - startUs - scaleFrames(count.toLong(), rate, 1000000)) > 1000) {
                                consume(window.copyOf(count), rate, count, startUs)
                                count = 0
                            }
                            while (shorts.hasRemaining()) {
                                if (count == 0) startUs = info.presentationTimeUs +
                                    scaleFrames((shorts.position() / channels).toLong(), rate, 1000000)
                                var sum = 0
                                repeat(channels) { sum += shorts.get().toInt() }
                                window[count++] = sum / (32768f * channels)
                                if (count == window.size) {
                                    consume(window, rate, count, startUs)
                                    count = 0
                                }
                            }
                        }
                    } finally { codec.releaseOutputBuffer(slot, false) }
                    lastProgress = SystemClock.elapsedRealtime()
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        if (count > 0) consume(window.copyOf(count), rate, count, startUs)
                        return
                    }
                }
            }
            throw InterruptedException()
        } finally { try { decoder?.release() } finally { extractor.release() } }
    }

    /** Raw 16 kHz AAC-LC has 1024 samples per access unit and no container edit list.
     * Only trust a seek which lands on that clock, with at least a second of decoder preroll. */
    private fun seekAacPreroll(extractor: MediaExtractor, format: MediaFormat, resume: Long): Long? {
        if (resume <= 16_000 ||
            format.getString(MediaFormat.KEY_MIME) != MediaFormat.MIMETYPE_AUDIO_AAC ||
            format.getInteger(MediaFormat.KEY_SAMPLE_RATE) != 16000) return null
        val config = format.getByteBuffer("csd-0")?.duplicate() ?: return null
        if (config.remaining() < 2 || (config.get().toInt() and 255) ushr 3 != 2 ||
            (config.get().toInt() and 4) != 0) return null
        val originUs = extractor.sampleTime
        if (originUs < 0) return null
        val targetUs = originUs + (resume - 16_000) * 1_000_000 / 16_000
        extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val landedUs = extractor.sampleTime
        if (landedUs == originUs) return null
        val elapsed = landedUs - originUs
        if (landedUs in (originUs + 1)..targetUs && elapsed % 64_000L == 0L) {
            return elapsed / 64_000L * 1024
        }
        extractor.seekTo(originUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        check(extractor.sampleTime == originUs) { "Cannot restore track position" }
        return null
    }
}
