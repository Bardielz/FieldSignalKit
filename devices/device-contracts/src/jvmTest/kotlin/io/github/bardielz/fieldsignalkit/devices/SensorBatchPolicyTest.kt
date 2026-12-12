package io.github.bardielz.fieldsignalkit.devices

import org.junit.Assert.assertEquals
import org.junit.Test

class SensorBatchPolicyTest {
    @Test fun guaranteedCapacityAccountsForMinimumHardwareSamplingRate() {
        assertEquals(2_000_000, SensorBatchPolicy.latencyUs(0, 0))
        assertEquals(2_000_000, SensorBatchPolicy.latencyUs(25, 160_000))
        assertEquals(5_000_000, SensorBatchPolicy.latencyUs(300, 160_000))
        assertEquals(5_000_000, SensorBatchPolicy.latencyUs(600, 1_000_000))
    }
}
