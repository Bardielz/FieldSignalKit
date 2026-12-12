package io.github.bardielz.fieldsignalkit.android.sensors

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import io.github.bardielz.fieldsignalkit.devices.WearSample
import io.github.bardielz.fieldsignalkit.devices.WearSignalSource
import io.github.bardielz.fieldsignalkit.devices.WearSubscription

internal class AndroidWearSignal(
    private val sensors: SensorManager,
    private val type: String,
    override val label: String,
    override val reportsOffOn: Boolean = false
) : WearSignalSource {
    override fun listen(callback: (WearSample) -> Unit): WearSubscription {
        val sensor = sensors.getSensorList(Sensor.TYPE_ALL).firstOrNull { it.stringType == type }
            ?: return WearSubscription.Missing
        var listening = true
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (!listening) return
                val raw = event.values.firstOrNull()?.takeIf { it.isFinite() } ?: return
                callback(WearSample(type, raw, event.timestamp))
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        val registered = try {
            sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        } catch (_: SecurityException) { false }
        if (!registered) return WearSubscription.Rejected
        return WearSubscription.Active {
            listening = false
            sensors.unregisterListener(listener)
        }
    }
}
