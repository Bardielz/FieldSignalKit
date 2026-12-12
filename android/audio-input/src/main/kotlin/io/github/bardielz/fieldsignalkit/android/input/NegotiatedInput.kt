package io.github.bardielz.fieldsignalkit.android.input

import android.media.AudioDeviceInfo
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import dev.watchmemory.recording.infrastructure.audio.PcmInput
import dev.watchmemory.recording.infrastructure.audio.openPcmInput
import io.github.bardielz.fieldsignalkit.media.ratesForInput

/** Negotiate the client recording format on the already selected input route. */
fun openAacInput(device: AudioDeviceInfo, sourceId: Int, narrowFallback: Boolean, bitRatePerChannel: Int): PcmInput {
    require(bitRatePerChannel in 1..Int.MAX_VALUE / 2)
    val supported = device.sampleRates
    val candidates = ratesForInput(supported, narrowFallback)
    val channels = if (2 in device.channelCounts) listOf(2, 1) else listOf(1)
    val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
    var failure: RuntimeException? = null
    for (hz in candidates) for (ch in channels) {
        val aac = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, hz, ch).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitRatePerChannel * ch)
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        }
        if (codecs.findEncoderForFormat(aac) == null) continue
        try {
            return openPcmInput(sourceId, hz, device, ch)
        } catch (error: IllegalStateException) {
            failure = error
        } catch (error: IllegalArgumentException) {
            failure = error
        }
    }
    throw IllegalStateException("No compatible microphone / AAC format", failure)
}
