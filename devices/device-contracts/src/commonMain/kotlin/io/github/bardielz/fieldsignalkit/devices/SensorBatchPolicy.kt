package io.github.bardielz.fieldsignalkit.devices

/** Evaluate the requested delivery latency using guaranteed FIFO space, even on a shared hub. */
object SensorBatchPolicy {
    const val SAMPLE_US = 200_000
    const val LONG_BATCH_US = 5_000_000

    fun latencyUs(reservedEvents: Int, maxPeriodUs: Int): Int {
        val period = if (maxPeriodUs > 0) minOf(SAMPLE_US, maxPeriodUs) else SAMPLE_US
        return if (reservedEvents.toLong() * period >= LONG_BATCH_US) LONG_BATCH_US else 2_000_000
    }
}
