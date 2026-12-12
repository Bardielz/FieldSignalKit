package io.github.bardielz.fieldsignalkit.android.routing

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock

/** Input IDs and communication endpoint IDs are separate Android namespaces. */
data class Microphone(val id: Int, val communication: Boolean, val headset: String? = null) {
    companion object {
        internal fun bluetooth(type: Int) = type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == AudioDeviceInfo.TYPE_BLE_HEADSET

        fun available(context: Context): List<Microphone> {
            val manager = context.getSystemService(AudioManager::class.java)
            val inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            val builtin = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            val headsets = if (Build.VERSION.SDK_INT >= 31)
                manager.availableCommunicationDevices.filter { bluetooth(it.type) }
            else inputs.filter { bluetooth(it.type) }
            return listOfNotNull(builtin?.let { Microphone(it.id, false) }) +
                headsets.map { Microphone(it.id, Build.VERSION.SDK_INT >= 31, it.productName.toString()) }
        }
    }
}

class MicrophoneRoute internal constructor(val device: AudioDeviceInfo) {
    val bluetooth = Microphone.bluetooth(device.type)
    val sourceId = if (bluetooth) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC
}

enum class RouteFailure { MISSING, BUSY, REJECTED, CANCELLED, TIMEOUT }
class InputRouteException(val reason: RouteFailure) : IllegalStateException(reason.name)

/** Caller owns microphone permission and must release its PCM input before leaving the block. */
@Suppress("DEPRECATION")
fun <T> withInputRoute(context: Context, choice: Microphone, stopping: () -> Boolean,
                       record: (MicrophoneRoute) -> T): T {
    val manager = context.getSystemService(AudioManager::class.java)
    fun inputs() = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
    val endpoint = if (choice.communication && Build.VERSION.SDK_INT >= 31)
        manager.availableCommunicationDevices.firstOrNull { it.id == choice.id && Microphone.bluetooth(it.type) }
    else inputs().firstOrNull { it.id == choice.id }
    if (endpoint == null || Microphone.bluetooth(endpoint.type) != (choice.headset != null) ||
        choice.headset != null && endpoint.productName.toString() != choice.headset)
        throw InputRouteException(RouteFailure.MISSING)
    if (!Microphone.bluetooth(endpoint.type)) {
        check(endpoint.isSource && endpoint.type == AudioDeviceInfo.TYPE_BUILTIN_MIC)
        return record(MicrophoneRoute(endpoint))
    }
    if (manager.mode != AudioManager.MODE_NORMAL) throw InputRouteException(RouteFailure.BUSY)
    manager.mode = AudioManager.MODE_IN_COMMUNICATION
    try {
        if (Build.VERSION.SDK_INT >= 31) {
            if (!manager.setCommunicationDevice(endpoint)) throw InputRouteException(RouteFailure.REJECTED)
        } else {
            manager.startBluetoothSco()
            manager.isBluetoothScoOn = true
        }
        val deadline = SystemClock.elapsedRealtime() + 12000
        while (!stopping() && SystemClock.elapsedRealtime() < deadline) {
            val routed = Build.VERSION.SDK_INT < 31 || manager.communicationDevice?.id == endpoint.id
            if (routed) {
                val candidates = inputs().filter { it.type == endpoint.type }
                val input = candidates.firstOrNull { it.id == endpoint.id } ?:
                    candidates.singleOrNull { endpoint.address.isNotEmpty() && it.address == endpoint.address } ?:
                    candidates.singleOrNull()?.takeIf { endpoint.address.isEmpty() || it.address.isEmpty() }
                if (input != null) return record(MicrophoneRoute(input))
            }
            SystemClock.sleep(80)
        }
        throw InputRouteException(if (stopping()) RouteFailure.CANCELLED else RouteFailure.TIMEOUT)
    } finally {
        try {
            if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
            else { manager.isBluetoothScoOn = false; manager.stopBluetoothSco() }
        } finally {
            manager.mode = AudioManager.MODE_NORMAL
        }
    }
}
