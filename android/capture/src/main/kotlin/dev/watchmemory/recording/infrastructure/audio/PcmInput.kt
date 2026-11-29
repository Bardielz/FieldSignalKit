package dev.watchmemory.recording.infrastructure.audio

import java.nio.ByteBuffer
import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioDeviceInfo
import android.os.SystemClock
import dev.watchmemory.recording.domain.RecordingSource

/** Interleaved signed 16-bit little-endian PCM. read returns a byte count. */
interface PcmInput {
    val audioSessionId: Int? get() = null
    val channels: Int get() = 1
    val sampleRate: Int
    val deviceSampleRate: Int?
    val bufferSizeInFrames: Int
    val silenced: Boolean?
    fun captureTimestamp(): android.media.AudioTimestamp? = null
    fun start()
    fun read(buffer: ByteArray): Int
    fun readDirect(buffer: ByteBuffer, length: Int): Int? = null
    fun stop()
    fun release()
}

@SuppressLint("MissingPermission") // The activity and recording service check RECORD_AUDIO.
fun androidPcmInput(source: RecordingSource, rate: Int, device: AudioDeviceInfo? = null,
    sourceId: Int = AudioFormats.sourceId(source), channels: Int = 1): PcmInput {
    require(channels in 1..2)
    val channel = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
    val format = AudioFormat.ENCODING_PCM_16BIT
    val minimum = AudioRecord.getMinBufferSize(rate, channel, format)
    check(minimum > 0) { "Microphone does not support $rate Hz" }
    val mic = AudioRecord(sourceId, rate, channel, format, maxOf(minimum * 2, rate * channels * 2))
    if (mic.state != AudioRecord.STATE_INITIALIZED) {
        mic.release()
        error("Microphone initialization failed")
    }
    if (device != null && !mic.setPreferredDevice(device)) {
        mic.release()
        error("系统未接受所选麦克风")
    }
    return object : PcmInput {
        override val audioSessionId get() = mic.audioSessionId
        override val channels get() = mic.channelCount
        override val sampleRate get() = mic.sampleRate
        override val deviceSampleRate get() = mic.activeRecordingConfiguration?.format?.sampleRate
        override val bufferSizeInFrames get() = mic.bufferSizeInFrames
        override val silenced get() = mic.activeRecordingConfiguration?.isClientSilenced
        override fun captureTimestamp() = android.media.AudioTimestamp().takeIf {
            mic.getTimestamp(it, android.media.AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS
        }
        override fun start() {
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone did not start" }
            if (device != null) {
                val deadline = SystemClock.elapsedRealtime() + 1500
                while (mic.routedDevice == null && SystemClock.elapsedRealtime() < deadline)
                    SystemClock.sleep(25)
                checkRoute()
            }
        }
        private fun checkRoute() {
            check(device == null || mic.routedDevice?.id == device.id) { "所选麦克风已断开或系统更换了输入" }
        }
        override fun read(buffer: ByteArray) = mic.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING).also { checkRoute() }
        override fun readDirect(buffer: ByteBuffer, length: Int) = mic.read(buffer, length, AudioRecord.READ_BLOCKING).also { checkRoute() }
        override fun stop() = mic.stop()
        override fun release() = mic.release()
    }
}
