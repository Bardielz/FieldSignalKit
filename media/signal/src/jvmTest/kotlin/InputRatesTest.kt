package io.github.bardielz.fieldsignalkit.media

import org.junit.Assert.assertEquals
import org.junit.Test

class InputRatesTest {
    @Test fun negotiationPreservesWideBandAndBluetoothFallbacks() {
        assertEquals(listOf(16000, 8000), ratesForInput(intArrayOf(), true))
        assertEquals(48000, ratesForInput(intArrayOf(), false).first())
        assertEquals(listOf(44100, 24000, 8000, 16000), ratesForInput(intArrayOf(8000, 24000, 44100), false))
        assertEquals(listOf(48000, 16000, 8000), ratesForInput(intArrayOf(48000, 16000), true))
    }
}
