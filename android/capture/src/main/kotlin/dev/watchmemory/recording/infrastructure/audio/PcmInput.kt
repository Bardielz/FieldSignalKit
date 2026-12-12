package dev.watchmemory.recording.infrastructure.audio

import android.media.AudioDeviceInfo
import dev.watchmemory.recording.domain.RecordingSource

fun androidPcmInput(source: RecordingSource, rate: Int, device: AudioDeviceInfo? = null,
    sourceId: Int = AudioFormats.sourceId(source), channels: Int = 1): PcmInput =
    openPcmInput(sourceId, rate, device, channels)
