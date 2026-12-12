package io.github.bardielz.fieldsignalkit.devices

sealed interface ProbeResult {
    data class Ready(val version: String?) : ProbeResult
    data object Unavailable : ProbeResult
    data object Rejected : ProbeResult
    data class Failed(val reason: String) : ProbeResult
}

/** Explicit diagnostic operation. Constructing a probe must not start the vendor runtime. */
interface PerformanceProbe {
    val title: String
    val result: ProbeResult?
    fun run(): ProbeResult
}
