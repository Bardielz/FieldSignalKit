package io.github.bardielz.fieldsignalkit.devices

data class WearSample(val type: String, val raw: Float, val elapsedNs: Long)

sealed interface WearSubscription {
    data object Missing : WearSubscription
    data object Rejected : WearSubscription
    class Active(val stop: () -> Unit) : WearSubscription
}

/** An undocumented value remains available for comparison but cannot produce a wear transition. */
interface WearSignalSource {
    val label: String
    val reportsOffOn: Boolean
    fun listen(callback: (WearSample) -> Unit): WearSubscription
}
