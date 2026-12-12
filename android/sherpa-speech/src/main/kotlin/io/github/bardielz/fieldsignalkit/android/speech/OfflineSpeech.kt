package io.github.bardielz.fieldsignalkit.android.speech

import com.k2fsa.sherpa.onnx.*
import java.io.File

data class DecodedSpeech(val text: String, val tokens: Array<String>, val timestamps: FloatArray,
                         val durations: FloatArray)

class SenseVoice(model: File, tokens: File, language: String = "auto") : AutoCloseable {
    private val engine = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = OfflineModelConfig(
        senseVoice = OfflineSenseVoiceModelConfig(model.path, language, true), tokens = tokens.path,
        numThreads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4), provider = "cpu")))

    fun recognize(samples: FloatArray, rate: Int): DecodedSpeech {
        val stream = engine.createStream()
        try {
            stream.acceptWaveform(samples, rate)
            engine.decode(stream)
            val result = engine.getResult(stream)
            return DecodedSpeech(result.text.trim(), result.tokens, result.timestamps, result.durations)
        } finally { stream.release() }
    }
    override fun close() = engine.release()
}
