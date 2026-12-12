package io.github.bardielz.fieldsignalkit.android.inference

import java.io.DataInputStream
import java.util.concurrent.CancellationException
import io.github.bardielz.fieldsignalkit.runtime.InferenceRequest
import io.github.bardielz.fieldsignalkit.runtime.Workload
import io.github.bardielz.fieldsignalkit.android.inference.qualcomm.SnapdragonInference
import org.junit.Assert.*
import org.junit.Test

class InferenceBackendsTest {
    @Test fun autoTriesOnlyOfferedBackendsAndManualSelectionStaysPinned() {
        val backends = InferenceCapabilities { it != InferenceCapability.OFFLINE_GPU }
        val order = AsrProcessor.AUTO.candidates(backends)
        assertEquals(listOf(AsrProcessor.NPU, AsrProcessor.CPU), order)
        assertEquals(listOf(AsrProcessor.NPU), AsrProcessor.NPU.candidates(backends))
        val failures = mutableListOf<AsrProcessor>()
        val actual = startBackend(InferenceRequest(Workload.TRANSCRIBE, "speech"), order, { p, _ -> failures.add(p) }) {
            if (it == AsrProcessor.NPU) error("accelerator unavailable")
            it
        }
        assertEquals(AsrProcessor.CPU, actual)
        assertEquals(listOf(AsrProcessor.NPU), failures)
        assertThrows(CancellationException::class.java) {
            startBackend(InferenceRequest(Workload.TRANSCRIBE, "speech"), order, { _, _ -> fail("retried during cancellation") }) { throw CancellationException() }
        }
    }

    @Test fun providerDiscoveryRespectsProcessorAndPackagedWorkers() {
        val chip = AndroidChip("SM8650", "Qualcomm", true)
        val basic = registry(chip, "/lib") { it == "libkoe_asr_cpu.so" || it.startsWith("libkoe_portable_") }
        assertEquals(listOf(AsrProcessor.CPU), AsrProcessor.AUTO.candidates(basic))
        assertEquals("libkoe_asr_cpu.so", basic.target(InferenceCapability.OFFLINE_CPU)?.executable)
        assertFalse(basic.offers(InferenceCapability.NOTES_NPU))
        val all = registry(chip, "/lib") { true }
        assertEquals(listOf(AsrProcessor.NPU, AsrProcessor.GPU, AsrProcessor.CPU), AsrProcessor.AUTO.candidates(all))
        val generic = registry(AndroidChip("", "Other", true), "/lib") { true }
        assertEquals(listOf(AsrProcessor.CPU), AsrProcessor.AUTO.candidates(generic))
        assertFalse(registry(chip.copy(arm64 = false), "/lib") { true }.offers(InferenceCapability.OFFLINE_CPU))
        assertFalse(registry(chip, "/lib") { it == "libkoe_asr_cpu.so" }.offers(InferenceCapability.OFFLINE_CPU))
    }

    @Test fun boundedFrameRejectsNegativeAndOversizedResponses() {
        fun frame(vararg bytes: Int) = readFrame(DataInputStream(ByteArray(bytes.size) { bytes[it].toByte() }.inputStream()))
        assertArrayEquals(byteArrayOf(42), frame(0, 0, 0, 1, 42))
        assertThrows(InferenceUnavailable::class.java) { frame(0, 1, 0, 1) }
        assertThrows(InferenceUnavailable::class.java) { frame(255, 255, 255, 255) }
        assertThrows(java.io.EOFException::class.java) { frame(0, 0, 0, 4, 42) }
    }
    @Test fun replacementProvidersOfferIndividualCapabilities() {
        val external = InferenceProvider { task, _ ->
            if (task == InferenceCapability.EMBEDDINGS_NPU) InferenceTarget("example-accelerator") else null
        }
        val registry = InferenceBackends(listOf(external, PortableInference), "/libs")
        assertTrue(registry.offers(InferenceCapability.OFFLINE_CPU))
        assertFalse(registry.offers(InferenceCapability.LIVE_SINGLE_CPU))
        assertFalse(registry.offers(InferenceCapability.NOTES_NPU))
        assertEquals("example-accelerator", registry.target(InferenceCapability.EMBEDDINGS_NPU)?.device)
    }
    @Test fun compatibleSocStillRequiresWorkloadSpecificSupport() {
        fun forSoc(soc: String) = InferenceBackends(listOf(SnapdragonInference(soc), PortableInference), "/libs")
        val verified = forSoc("SM8650")
        assertTrue(verified.offers(InferenceCapability.LIVE_SINGLE_CPU))
        assertEquals("HTP0", verified.target(InferenceCapability.NOTES_NPU)?.readyToken)
        assertEquals("GPUOpenCL", verified.target(InferenceCapability.OFFLINE_GPU)?.device)
        assertFalse(forSoc("other").offers(InferenceCapability.LIVE_SINGLE_CPU))
        assertTrue(InferenceBackends(listOf(PortableInference), "/libs").target(InferenceCapability.OFFLINE_CPU)!!
            .environment.values.none { it.contains("/vendor") })
    }
    @Test fun automaticFallbackRetriesOnceAndHonorsCancellation() {
        val calls = mutableListOf<String>()
        fun attempt(name: String): String {
            calls.add(name)
            if (name == "accelerator") throw InferenceUnavailable("declined")
            return "ok"
        }
        assertEquals("ok", withPortableFallback("accelerator", "cpu", { true }, {}, ::attempt))
        assertEquals(listOf("accelerator","cpu"), calls)
        calls.clear()
        assertThrows(InferenceUnavailable::class.java) {
            withPortableFallback("accelerator", "cpu", { false }, {}, ::attempt)
        }
        assertEquals(listOf("accelerator"), calls)
    }
}
