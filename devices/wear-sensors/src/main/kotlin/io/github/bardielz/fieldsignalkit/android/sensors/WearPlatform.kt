package io.github.bardielz.fieldsignalkit.android.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import io.github.bardielz.fieldsignalkit.devices.WearSignalSource

/** Discovery is side-effect free. The vendor detector has no guaranteed polarity. */
class WearPlatform(context: Context) {
    private val app = context.applicationContext
    fun signals(standard: String = "Android", vendor: String = Build.MANUFACTURER): List<WearSignalSource> {
        val manager = app.getSystemService(SensorManager::class.java)
        return buildList {
            add(AndroidWearSignal(manager, Sensor.STRING_TYPE_LOW_LATENCY_OFFBODY_DETECT, standard, reportsOffOn = true))
            if (Build.MANUFACTURER.equals("samsung", ignoreCase = true))
                add(AndroidWearSignal(manager, "com.samsung.sensor.low_power_offbody_detector", vendor))
        }
    }
}
