package io.github.bardielz.fieldsignalkit.media.android

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import java.nio.ByteBuffer

/** Encodes PCM16 from any producer. The caller owns the started codec and stops and releases it. */
fun openAudioEncoder(mime: String, rate: Int, channels: Int, bitrate: Int, maxBytes: Int,
                     select: (MediaFormat) -> String? = {
                         MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(it)
                     }): MediaCodec {
    require(mime == MediaFormat.MIMETYPE_AUDIO_AAC || mime == MediaFormat.MIMETYPE_AUDIO_OPUS)
    require(rate > 0 && channels in 1..2 && bitrate > 0 && maxBytes >= channels * 2)
    val format = MediaFormat.createAudioFormat(mime, rate, channels).apply {
        if (mime == MediaFormat.MIMETYPE_AUDIO_AAC)
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxBytes)
    }
    val name = checkNotNull(select(format)) { "Unsupported audio format: $format" }
    val codec = MediaCodec.createByCodecName(name)
    try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        return codec
    } catch (failure: Throwable) {
        try { codec.release() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
        throw failure
    }
}

/** Borrow an encoded packet only during the callback, including when the last packet carries EOS. */
inline fun MediaCodec.consumeAudioPacket(slot: Int, info: MediaCodec.BufferInfo,
                                         consume: (ByteBuffer, Int, Long) -> Unit): Boolean {
    try {
        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
            val output = checkNotNull(getOutputBuffer(slot))
            output.position(info.offset)
            output.limit(info.offset + info.size)
            consume(output, info.size, info.presentationTimeUs)
        }
        return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
    } finally { releaseOutputBuffer(slot, false) }
}
