package dev.koememo.asr.streaming

/** A single continuous utterance stream, owned by one worker. */
interface StreamingDecoder : AutoCloseable {
    fun accept(pcm: FloatArray)
    /** True when at least one new encoder step was decoded. */
    fun drain(): Boolean
    fun finishInput()
    fun text(): String
    fun endpoint(): Boolean
    fun nextSentence()
    fun restart()
}
