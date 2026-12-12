package dev.koememo.asr.streaming

import dev.koememo.asr.streaming.AsrUpdate
import dev.koememo.asr.streaming.PcmTranscriptStream

class OnlineCaptionStream(private val decoder: StreamingDecoder, private val emit: (AsrUpdate) -> Unit) : PcmTranscriptStream {
    private var cursor = 0L
    private var start = 0L
    private var draft = ""

    override fun accept(pcm: FloatArray) {
        decoder.accept(pcm)
        cursor += pcm.size
        val advanced = decoder.drain()
        if (decoder.endpoint()) {
            finalizeText()
            decoder.nextSentence()
        } else if (advanced) {
            val text = decoder.text()
            if (text != draft) {
                draft = text
                emit(AsrUpdate(start, cursor, draft, false))
            }
        }
    }

    private fun finalizeText() {
        emit(AsrUpdate(start, cursor, decoder.text(), true))
        start = cursor
        draft = ""
    }

    override fun finish() {
        if (cursor > start) {
            decoder.accept(FloatArray(UtteranceStream.RATE * 6 / 10))
            decoder.finishInput()
            decoder.drain()
            finalizeText()
        }
    }
    override fun reset() {
        decoder.restart()
        cursor = 0
        start = 0
        draft = ""
    }
    override fun close() = decoder.close()
}
