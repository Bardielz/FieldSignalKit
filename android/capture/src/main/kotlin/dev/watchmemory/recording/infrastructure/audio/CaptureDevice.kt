package dev.watchmemory.recording.infrastructure.audio

import android.content.Context
import android.media.AudioManager
import android.os.Build
import dev.watchmemory.recording.application.WatchDevice

fun captureDevice() = WatchDevice(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT)
fun supportsUnprocessed(context: Context) = context.getSystemService(AudioManager::class.java)
    .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
