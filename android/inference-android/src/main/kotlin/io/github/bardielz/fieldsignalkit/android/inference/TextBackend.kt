package io.github.bardielz.fieldsignalkit.android.inference

import android.content.Context
import android.os.SystemClock
import io.github.bardielz.fieldsignalkit.runtime.ExecutionReceipt
import io.github.bardielz.fieldsignalkit.runtime.InferenceEngine
import io.github.bardielz.fieldsignalkit.runtime.InferenceRequest
import io.github.bardielz.fieldsignalkit.runtime.Placement
import io.github.bardielz.fieldsignalkit.runtime.Workload
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

enum class TextProcessor(val label: String) {
    CPU("CPU"), HTP("NPU");
    fun capability(embedding: Boolean) = when (this) {
        CPU -> if (embedding) InferenceCapability.EMBEDDINGS_CPU else InferenceCapability.NOTES_CPU
        HTP -> if (embedding) InferenceCapability.EMBEDDINGS_NPU else InferenceCapability.NOTES_NPU
    }
    companion object {
        fun preferred(offers: InferenceCapabilities, embedding: Boolean, accelerate: Boolean = true) =
            if (accelerate && offers.offers(HTP.capability(embedding))) HTP else CPU
    }
}

internal fun readFrame(reader: DataInputStream): ByteArray {
    val size = reader.readInt()
    if (size !in 0..65536) throw InferenceUnavailable("Invalid text worker response length")
    return ByteArray(size).also(reader::readFully)
}

private class TextProcess(context: Context, model: File, embedding: Boolean, val target: InferenceTarget) :
    AutoCloseable {
    private val closed = AtomicBoolean()
    private val process = try {
        val binary = File(context.applicationInfo.nativeLibraryDir, target.executable ?: "libkoe_transcript.so")
        ProcessBuilder(binary.path, if (embedding) "embed" else "notes", model.path).apply {
            directory(context.cacheDir)
            environment().putAll(target.environment)
            redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
        }.start()
    } catch (error: IOException) { throw InferenceUnavailable("Text worker unavailable", error) }

    private val reader = DataInputStream(process.inputStream.buffered())
    private val writer = DataOutputStream(process.outputStream.buffered())
    fun initialize() {
        if (readFrame(reader).decodeToString() != target.readyToken)
            throw InferenceUnavailable("Unconfirmed text worker placement")
    }
    fun exchange(bytes: ByteArray): ByteArray {
        writer.writeInt(bytes.size)
        writer.write(bytes)
        writer.flush()
        return readFrame(reader)
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        process.destroyForcibly()
        runCatching { writer.close() }
        runCatching { reader.close() }
        runCatching { process.waitFor() }
    }
}

/** Single caller. Close is safe from a cancellation thread, including during the handshake. */
class AndroidTextEngine(context: Context, private val request: InferenceRequest, private val model: File,
                        private val registry: InferenceBackends = AndroidInference.backends(context),
                        private val preferred: TextProcessor = TextProcessor.preferred(registry, request.workload == Workload.EMBED),
                        private val cancelled: () -> Boolean = { false },
                        private val receipt: (ExecutionReceipt) -> Unit = {}) : InferenceEngine<String, ByteArray> {
    init {
        require(request.workload in listOf(Workload.EMBED, Workload.REVIEW, Workload.SUMMARY))
        require(model.isFile)
    }
    private val app = context.applicationContext
    private val closed = AtomicBoolean()
    private var next = preferred
    @Volatile private var active: TextProcess? = null
    override val placement get() = ready
    @Volatile private var ready: Placement? = null
    private fun stopped() = closed.get() || cancelled() || Thread.currentThread().isInterrupted

    private fun connect(): TextProcess {
        if (stopped()) throw CancellationException()
        active?.let { return it }
        val start = SystemClock.elapsedRealtime()
        var failure: String? = null
        try {
            val embedding = request.workload == Workload.EMBED
            val target = registry.target(next.capability(embedding)) ?: throw InferenceUnavailable("No text backend")
            val worker = TextProcess(app, model, embedding, target)
            active = worker
            if (stopped()) throw CancellationException()
            worker.initialize()
            if (stopped()) throw CancellationException()
            ready = Placement(null, target.device)
            return worker
        } catch (error: Exception) {
            failure = error.javaClass.simpleName
            disconnect()
            throw error
        } finally {
            val event = ExecutionReceipt(request, next.name, ready, SystemClock.elapsedRealtime() - start, next != preferred, failure)
            try { receipt(event) } catch (_: Exception) {}
        }
    }

    // Only the current unpublished response may be retried. Keep using the successful fallback.
    private fun <T> execute(call: (TextProcess) -> T): T =
        withPortableFallback(next, TextProcessor.CPU, { request.allowFallback && !stopped() }, {
            next = TextProcessor.CPU
        }) {
            try { call(connect()) }
            catch (error: IOException) {
                disconnect()
                throw InferenceUnavailable("Text worker exited", error)
            } catch (error: InferenceUnavailable) {
                disconnect()
                throw error
            }
        }

    fun initialize() = execute { Unit }
    override fun run(input: String): ByteArray {
        val bytes = input.encodeToByteArray()
        require(bytes.size in 1..65536)
        return execute { it.exchange(bytes) }
    }
    private fun disconnect() {
        active?.close()
        active = null
        ready = null
    }
    override fun close() {
        closed.set(true)
        disconnect()
    }
}
