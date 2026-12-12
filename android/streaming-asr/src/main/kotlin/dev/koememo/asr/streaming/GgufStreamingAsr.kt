package dev.koememo.asr.streaming

import android.content.Context
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class GgufAsrFamily(internal val wireName: String) { QWEN("qwen"), FUN("fun") }

data class AsrRuntime(val executable: String, val device: String, val environment: Map<String, String>) {
    companion object {
        fun portableCpu(context: Context): AsrRuntime {
            val dir = context.applicationInfo.nativeLibraryDir
            val preload = listOf("ggml-base", "ggml", "llama", "mtmd").joinToString(":") { "$dir/libkoe_portable_$it.so" }
            return AsrRuntime("libkoe_asr_cpu.so", "CPU", mapOf("LD_LIBRARY_PATH" to dir, "LD_PRELOAD" to preload,
                "KOE_CPU_BACKEND" to "$dir/libkoe_portable_ggml-cpu-android_armv8.0_1.so"))
        }
    }
}

object GgufStreamingAsr {
    fun open(context: Context, family: GgufAsrFamily, encoder: File, decoder: File,
             runtime: AsrRuntime = AsrRuntime.portableCpu(context), onUpdate: (AsrUpdate) -> Unit): PcmTranscriptStream {
        return open(context, family, encoder, decoder, PcmFormat(16000), runtime, onUpdate)
    }

    fun open(context: Context, family: GgufAsrFamily, encoder: File, decoder: File, input: PcmFormat,
             runtime: AsrRuntime = AsrRuntime.portableCpu(context), onUpdate: (AsrUpdate) -> Unit): PcmTranscriptStream {
        val worker = GgufAsrWorker(context, family, encoder, decoder, runtime)
        return RevisingStream({ pcm, preview -> worker.transcribe(pcm, 16000, preview) }, onUpdate, worker::close).withInputFormat(input)
    }
}

/** The worker protocol uses little-endian floats with a big-endian count header. */
internal class WorkerPcmWriter {
    private val pcm = ByteBuffer.allocate(32 * 1024).order(ByteOrder.LITTLE_ENDIAN)
    private val floats = pcm.asFloatBuffer()

    fun write(output: OutputStream, samples: FloatArray) {
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(floats.capacity(), samples.size - offset)
            floats.clear()
            floats.put(samples, offset, count)
            output.write(pcm.array(), 0, count * Float.SIZE_BYTES)
            offset += count
        }
    }
}

class GgufAsrWorker(context: Context, private val family: GgufAsrFamily, encoder: File, decoder: File,
                    private val runtime: AsrRuntime) : Closeable {
    private val process: Process
    private val reader: DataInputStream
    private val writer: DataOutputStream
    private val pcm = WorkerPcmWriter()
    val placement: io.github.bardielz.fieldsignalkit.runtime.Placement
    @Volatile private var diagnostic = ""
    init {
        val lib = File(context.applicationInfo.nativeLibraryDir)
        require(encoder.isFile && decoder.isFile) { "Missing GGUF encoder or decoder" }
        val binary = File(lib, runtime.executable)
        check(binary.canExecute()) { "ARM64 ASR worker unavailable in nativeLibraryDir" }
        val builder = ProcessBuilder(binary.path, family.wireName, runtime.device, encoder.path, decoder.path)
        builder.directory(context.cacheDir)
        builder.environment().putAll(runtime.environment)
        builder.environment()["KOE_PLACEMENT_V1"] = "1"
        process = builder.start()
        reader = DataInputStream(process.inputStream.buffered())
        writer = DataOutputStream(process.outputStream.buffered())
        kotlin.concurrent.thread(isDaemon = true, name = "ASR diagnostics") {
            runCatching { process.errorStream.bufferedReader().useLines { lines ->
                lines.forEach { line -> if (line.startsWith("KoeMemo ASR:")) diagnostic = line.take(180) }
            } }
        }
        try { placement = io.github.bardielz.fieldsignalkit.runtime.decoderPlacement(receive(), runtime.device) }
        catch (e: Exception) { close(); throw e }
    }
    private fun receive(onPartial: ((String) -> Unit)? = null): String {
        try {
            while (true) {
                val header = reader.readInt()
                val size = header and Int.MAX_VALUE
                check(size <= 65536) { "识别进程返回了无效的结果长度" }
                val bytes = ByteArray(size)
                reader.readFully(bytes)
                val text = bytes.toString(Charsets.UTF_8)
                if (header >= 0) return text
                // A token can end halfway through a UTF-8 character. The next frame contains the full prefix.
                if (text.endsWith('\uFFFD')) continue
                val caption = if (family == GgufAsrFamily.QWEN) text.substringAfter("<asr_text>", "") else text
                if (caption.isNotBlank()) onPartial?.invoke(caption.trim())
            }
        } catch (e: java.io.IOException) {
            throw IllegalStateException("${family.name}/${runtime.device} 推理进程已退出 ${diagnostic}", e)
        }
    }
    fun transcribe(samples: FloatArray, rate: Int, onPartial: ((String) -> Unit)? = null): String {
        require(rate in 8000..96000 && samples.size in 1..rate * 15)
        writer.writeInt(rate)
        writer.writeInt(if (onPartial == null) samples.size else samples.size or Int.MIN_VALUE)
        pcm.write(writer, samples)
        writer.flush()
        val text = receive(onPartial)
        return (if (family == GgufAsrFamily.QWEN) text.substringAfter("<asr_text>") else text).trim()
    }
    override fun close() {
        runCatching { writer.close() }
        process.destroy()
        // The next lane owner may immediately load another resident model.
        try {
            if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
            }
        } catch (_: InterruptedException) {
            process.destroyForcibly()
            Thread.currentThread().interrupt()
        } finally { runCatching { reader.close() } }
    }
}
