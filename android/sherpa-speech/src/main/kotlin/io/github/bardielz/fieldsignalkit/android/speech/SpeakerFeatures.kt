package io.github.bardielz.fieldsignalkit.android.speech

import com.k2fsa.sherpa.onnx.*
import java.io.File

/** Anonymous indices only. Resolving identities across windows belongs to the caller. */
data class SpeechRegion(val start: Float, val end: Float, val speaker: Int)

class SpeakerSegmentation(segmentation: File, embedding: File) : AutoCloseable {
    private val diarizer = OfflineSpeakerDiarization(config = OfflineSpeakerDiarizationConfig(
        segmentation = OfflineSpeakerSegmentationModelConfig(
            OfflineSpeakerSegmentationPyannoteModelConfig(segmentation.path), numThreads = 2),
        embedding = SpeakerEmbeddingExtractorConfig(model = embedding.path, numThreads = 2)))
    val sampleRate = try { diarizer.sampleRate().also { check(it == 16000) } }
        catch (t: Throwable) { diarizer.release(); throw t }

    fun process(pcm: FloatArray) = diarizer.process(pcm).map { SpeechRegion(it.start, it.end, it.speaker) }
    override fun close() = diarizer.release()
}

class SpeakerEmbedding(model: File) : AutoCloseable {
    private val extractor = SpeakerEmbeddingExtractor(config = SpeakerEmbeddingExtractorConfig(
        model = model.path, numThreads = 2, provider = "cpu"))

    fun extract(pcm: FloatArray, sampleRate: Int = 16000): FloatArray? {
        val stream = extractor.createStream()
        try {
            stream.acceptWaveform(pcm, sampleRate)
            stream.inputFinished()
            if (!extractor.isReady(stream)) return null
            return extractor.compute(stream)
        } finally { stream.release() }
    }
    override fun close() = extractor.release()
}
