package io.github.bardielz.fieldsignalkit.android.inference

import android.content.Context
import android.os.SystemClock
import dev.koememo.asr.streaming.AsrRuntime
import dev.koememo.asr.streaming.GgufAsrFamily
import dev.koememo.asr.streaming.GgufAsrWorker
import io.github.bardielz.fieldsignalkit.runtime.*
import java.io.File
import java.util.concurrent.CancellationException

enum class AsrProcessor(val label: String, val capability: InferenceCapability?) {
    CPU("CPU", InferenceCapability.OFFLINE_CPU), GPU("GPU", InferenceCapability.OFFLINE_GPU),
    NPU("NPU", InferenceCapability.OFFLINE_NPU), AUTO("Auto", null)
}

fun AsrProcessor.candidates(backends: InferenceCapabilities): List<AsrProcessor> {
    val order = if (this == AsrProcessor.AUTO) listOf(AsrProcessor.NPU, AsrProcessor.GPU, AsrProcessor.CPU)
        else listOf(this)
    return order.filter { backends.offers(requireNotNull(it.capability)) }
}

internal fun <T> startBackend(request: InferenceRequest, candidates: List<AsrProcessor>,
                             failed: (AsrProcessor, Exception) -> Unit, start: (AsrProcessor) -> T): T =
    selectEngine(request, candidates, { error ->
        error !is CancellationException && error !is InterruptedException && !Thread.currentThread().isInterrupted
    }, failed) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        start(it)
    }

/** Resolve only during open. Once the caller receives a stream, never replay it on another backend. */
fun openSpeechWorker(context: Context, request: InferenceRequest, family: GgufAsrFamily,
                     encoder: File, decoder: File, processor: AsrProcessor = AsrProcessor.AUTO,
                     registry: InferenceBackends = AndroidInference.backends(context),
                     cancelled: () -> Boolean = { false },
                     receipt: (ExecutionReceipt) -> Unit = {}): GgufAsrWorker {
    require(request.workload == Workload.LIVE || request.workload == Workload.TRANSCRIBE)
    val options = processor.candidates(registry)
    if (options.isEmpty()) throw InferenceUnavailable("No compatible speech backend")
    return startBackend(request, options, { _, _ -> }) { candidate ->
        if (cancelled()) throw CancellationException()
        val start = SystemClock.elapsedRealtime()
        fun report(worker: GgufAsrWorker?, error: Exception?) {
            val event = ExecutionReceipt(request, candidate.label, worker?.placement, SystemClock.elapsedRealtime() - start,
                candidate != options.first(), error?.javaClass?.simpleName)
            // A diagnostic sink must not leak a worker or trigger a second initialization.
            try { receipt(event) } catch (_: Exception) {}
        }
        try {
            val target = registry.target(requireNotNull(candidate.capability)) ?: throw InferenceUnavailable(candidate.label)
            if (target.checkWeightMemory) requireWeightMemory(context, encoder.length() + decoder.length())
            val runtime = AsrRuntime(target.executable ?: "libkoe_asr.so", target.device, target.environment)
            val worker = GgufAsrWorker(context, family, encoder, decoder, runtime)
            if (cancelled() || Thread.currentThread().isInterrupted) {
                worker.close()
                throw CancellationException()
            }
            report(worker, null)
            worker
        } catch (error: Exception) {
            report(null, error)
            throw error
        }
    }
}
