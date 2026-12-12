package io.github.bardielz.fieldsignalkit.android.speech

import com.k2fsa.sherpa.onnx.*
import dev.koememo.asr.streaming.StreamingDecoder
import java.io.File

/** One owner feeds mono 16 kHz samples. No microphone or permission is required. */
fun openZipformer(encoder: File, decoder: File, joiner: File, tokens: File): StreamingDecoder {
    val model = OnlineRecognizer(config = OnlineRecognizerConfig(modelConfig = OnlineModelConfig(
        transducer = OnlineTransducerModelConfig(encoder.path, decoder.path, joiner.path),
        tokens = tokens.path, modelType = "zipformer2", numThreads = 2)))
    val initial = try { model.createStream() } catch (failure: Throwable) {
        model.release()
        throw failure
    }
    return object : StreamingDecoder {
        private var stream = initial
        override fun accept(pcm: FloatArray) { stream.acceptWaveform(pcm, 16000) }
        override fun drain(): Boolean {
            var advanced = false
            while (model.isReady(stream)) {
                model.decode(stream)
                advanced = true
            }
            return advanced
        }
        override fun finishInput() = stream.inputFinished()
        override fun text() = model.getResult(stream).text.trim()
        override fun endpoint() = model.isEndpoint(stream)
        override fun nextSentence() = model.reset(stream)
        override fun restart() {
            val next = model.createStream()
            stream.release()
            stream = next
        }
        override fun close() { try { stream.release() } finally { model.release() } }
    }
}
