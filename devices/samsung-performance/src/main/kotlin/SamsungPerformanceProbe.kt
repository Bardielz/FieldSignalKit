package dev.koememo.samsung

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import io.github.bardielz.fieldsignalkit.devices.PerformanceProbe
import io.github.bardielz.fieldsignalkit.devices.ProbeResult
import org.json.JSONObject

fun performanceProbes(context: Context, title: String, report: (String) -> Unit = {}): List<PerformanceProbe> =
    if (Build.MANUFACTURER.equals("samsung", ignoreCase = true))
        listOf(SamsungPerformanceProbe(context.applicationContext, title, report)) else emptyList()

private class SamsungPerformanceProbe(private val context: Context, override val title: String,
                                      private val report: (String) -> Unit) : PerformanceProbe {
    @Volatile override var result: ProbeResult? = null
        private set

    /** Called on a worker. Concurrent settings instances share one probe per process. */
    @Synchronized override fun run(): ProbeResult {
        result?.let { return it }
        val start = SystemClock.elapsedRealtime()
        val event = JSONObject().put("event", "samsung_performance_probe")
            .put("model", Build.MODEL).put("build", Build.DISPLAY).put("time_ms", System.currentTimeMillis())
        fun failed(error: Throwable): ProbeResult {
            event.put("status", "error").put("exception", error.javaClass.name)
            return ProbeResult.Failed(error.javaClass.simpleName)
        }
        val message = try {
            val (status, version) = SamsungPerformance.probe(context)
            event.put("status", status).put("sdk_version", version)
            when (status) {
                "initialized" -> ProbeResult.Ready(version)
                "returned_false" -> ProbeResult.Rejected
                else -> ProbeResult.Unavailable
            }
        } catch (error: Exception) {
            failed(error)
        } catch (error: LinkageError) {
            failed(error)
        }
        event.put("elapsed_ms", SystemClock.elapsedRealtime() - start)
        try { report(event.toString()) }
        catch (error: Exception) { Log.w("FieldSignalKit", "Probe observer failed", error) }
        result = message
        return message
    }
}
