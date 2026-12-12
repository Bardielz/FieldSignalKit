package dev.koememo.asr.streaming

import java.io.Closeable

/** Sample offsets on the 16 kHz caption clock. A partial replaces the preceding partial. */
data class AsrWord(val text: String, val startMs: Int, val endMs: Int)
data class AsrText(val text: String, val words: List<AsrWord> = emptyList())
data class AsrUpdate @JvmOverloads constructor(val startSample: Long, val endSample: Long, val text: String, val isFinal: Boolean,
                     val words: List<AsrWord> = emptyList(), val carrySamples: Int = 0)

/** Single-worker API. Feed normalized, interleaved PCM in the format supplied at open, off the capture thread. */
interface PcmTranscriptStream : Closeable {
    fun accept(pcm: FloatArray)
    fun finish()
    /** Discard the current utterance and reset sample offsets to zero after an input gap. */
    fun reset()
}

/** A bounded utterance recognizer shared by live GGUF and offline file input.
 * Absolute offsets refer only to newly committed audio. Context may precede startSample.
 */
class UtteranceStream(
    private val decode: (FloatArray, (String) -> Unit) -> AsrText,
    private val emit: (AsrUpdate) -> Unit,
    private val drafts: Boolean,
    private val release: () -> Unit = {},
    previousText: String = "",
    leftContext: FloatArray = FloatArray(0),
    startSample: Long = 0L,
) : PcmTranscriptStream {
    companion object {
        const val RATE = 16000
        const val OVERLAP = RATE
        private const val FRAME = RATE / 50
    }
    private val audio = FloatArray(12 * RATE)
    private var used = leftContext.size
    private var left = used
    private var previous = previousText
    private var overlapText: String? = null
    private var cursor = startSample
    private var quiet = 0
    private var nonzero = false
    private var voiced = false
    private var nextDraft = RATE * 2
    private var cached: AsrText? = null
    private var cachedAt = -1
    private var visible = ""
    private var finished = false
    private var closed = false
    init {
        require(left in 0..OVERLAP)
        leftContext.copyInto(audio)
    }

    override fun accept(pcm: FloatArray) {
        check(!closed && !finished)
        var offset = 0
        while (offset < pcm.size) {
            val n = minOf(FRAME - (used - left) % FRAME, pcm.size - offset, audio.size - used)
            pcm.copyInto(audio, used, offset, offset + n)
            used += n
            cursor += n
            offset += n
            if ((used - left) % FRAME != 0 && used != audio.size) continue
            measure(maxOf(used - FRAME, left))
            when {
                voiced && quiet >= RATE * 7 / 10 -> commit(false)
                // Near capacity prefer a short acoustic pause to cutting a word at the hard bound.
                voiced && used >= RATE * 10 && quiet >= RATE / 6 -> commit(true)
                used == audio.size -> commitWithLookahead()
                drafts && !voiced && used >= RATE / 2 && left == 0 -> {
                    audio.copyInto(audio, 0, used - RATE / 5, used)
                    used = RATE / 5
                }
                drafts && voiced && used >= nextDraft -> recognize(false)
            }
        }
    }

    private fun measure(from: Int) {
        var energy = 0.0
        for (i in from until used) energy += audio[i] * audio[i]
        nonzero = nonzero || energy > 0
        if (energy > (used - from) * 0.00001) { voiced = true; quiet = 0 }
        else quiet += used - from
    }

    private val begin get() = cursor - (used - left)

    private fun recognize(final: Boolean): AsrText {
        if (cachedAt == used) return checkNotNull(cached)
        val started = System.nanoTime()
        val all = decode(audio.copyOf(used)) { partial ->
            if (drafts && !final && left == 0 && !visible.startsWith(partial)) publish(partial)
        }
        val result = if (left == 0) all else {
            val timed = all.words.dropWhile { (it.startMs + it.endMs) / 2 < left / 16 }
            when {
                all.words.isNotEmpty() && timed.isNotEmpty() -> AsrText(timed.joinToString("") { it.text },
                    timed.map { AsrWord(it.text, (it.startMs - left / 16).coerceAtLeast(0), it.endMs - left / 16) })
                else -> {
                    // Repeated sentences can match many words despite only a second of shared audio.
                    // Verify the candidate against the actual overlap before removing any text.
                    val anchor = overlapText ?: decode(audio.copyOf(left)) {}.text.also { overlapText = it }
                    trimAgreedOverlap(previous, all.text, anchor)?.let(::AsrText)
                        ?: decode(audio.copyOfRange(left, used)) {}
                }
            }
        }
        cachedAt = used
        cached = result
        if (drafts && !final) publish(result.text)
        val cost = (System.nanoTime() - started) / 1_000_000 * RATE / 1000
        nextDraft = used + (2 * cost).coerceIn(RATE.toLong(), 4L * RATE).toInt()
        return result
    }

    private fun publish(text: String) {
        if (visible != text) {
            visible = text
            emit(AsrUpdate(begin, cursor, text, false))
        }
    }

    private fun commit(keepContext: Boolean) {
        if (used <= left) return
        // Offline quiet input may still contain distant speech; never discard it by RMS alone.
        val result = if (voiced || (!drafts && nonzero)) recognize(true) else AsrText("")
        commitResult(result, keepContext)
    }

    private fun commitWithLookahead() {
        if (!nonzero) { commit(true); return }
        val full = recognize(true)
        val target = used - RATE
        val targetMs = (target - left) / 16
        val timed = full.words.takeWhile { it.endMs <= targetMs }
        val lastWord = timed.lastOrNull()
        val cut: Int
        val stable: AsrText
        if (lastWord != null && targetMs - lastWord.endMs <= 1200 && lastWord.endMs > 0) {
            cut = left + lastWord.endMs * 16
            stable = AsrText(timed.joinToString("") { it.text }, timed)
        } else {
            // Compare the shorter decode against the decode with one more second of audio.
            // Only accept an agreed, complete lexical prefix. Otherwise retain all fresh audio.
            used = target
            val shorter = recognize(true)
            used = audio.size
            val prefix = agreedPrefix(shorter.text, full.text)
            if (prefix == null) { commitResult(full, true); return }
            cut = target
            stable = AsrText(prefix)
        }
        val pending = audio.copyOfRange(cut, used)
        used = cut
        cursor -= pending.size
        commitResult(stable, true)
        accept(pending)
    }

    private fun commitResult(result: AsrText, keepContext: Boolean) {
        val keep = if (keepContext && result.text.isNotBlank()) minOf(OVERLAP, used - left) else 0
        if (result.text.isNotBlank() || !drafts)
            emit(AsrUpdate(begin, cursor, result.text, true, result.words, keep))
        previous = result.text
        if (keep > 0) audio.copyInto(audio, 0, used - keep, used)
        clear(keep)
    }

    private fun clear(keep: Int) {
        left = keep
        overlapText = null
        used = keep
        quiet = 0
        nonzero = false
        voiced = false
        cached = null
        cachedAt = -1
        visible = ""
        nextDraft = keep + RATE * 2
    }

    override fun finish() = finishBoundary(false)

    fun finishBoundary(continuousFile: Boolean) {
        check(!closed)
        if (finished) return
        if (used > left && (used - left) % FRAME != 0) measure(used - (used - left) % FRAME)
        commit(continuousFile && quiet < RATE / 4)
        finished = true
    }

    override fun reset() { check(!closed); clear(0); previous = ""; cursor = 0; finished = false }
    override fun close() { if (!closed) { closed = true; release() } }
}

// An uncertain boundary gets a second decode of only fresh audio. Never drop a partial word.
private val units = Regex("""[\p{sc=Han}\p{sc=Hiragana}\p{sc=Katakana}]|[\p{L}\p{N}&&[^\p{sc=Han}\p{sc=Hiragana}\p{sc=Katakana}]]+""")
private fun agreedPrefix(shorter: String, longer: String): String? {
    val hypothesis = units.findAll(longer).iterator()
    var end = -1
    for (word in units.findAll(shorter)) {
        if (!hypothesis.hasNext()) return null
        val next = hypothesis.next()
        if (!word.value.equals(next.value, ignoreCase = true)) return null
        end = next.range.last + 1
    }
    if (end < 0 || !hypothesis.hasNext()) return null
    return longer.substring(0, hypothesis.next().range.first).trimEnd()
}

internal fun trimAgreedOverlap(previous: String, next: String, acousticAnchor: String): String? {
    val a = units.findAll(previous).toList().takeLast(20)
    val b = units.findAll(next).take(21).toList()
    val anchor = units.findAll(acousticAnchor).take(13).map { it.value }.toList()
    if (anchor.size !in 2..12) return null
    for (n in minOf(a.size, b.size - 1, anchor.size) downTo 2) {
        if ((0 until n).all {
                a[a.size - n + it].value.equals(b[it].value, ignoreCase = true) &&
                    anchor[anchor.size - n + it].equals(b[it].value, ignoreCase = true)
            })
            return next.substring(b[n - 1].range.last + 1).trimStart { it.isWhitespace() || it in "，。！？,.!?、；;:" }
    }
    return null
}

fun RevisingStream(decode: (FloatArray, (String) -> Unit) -> String, emit: (AsrUpdate) -> Unit,
                            release: () -> Unit): PcmTranscriptStream =
    UtteranceStream({ pcm, partial -> AsrText(decode(pcm, partial)) }, emit, true, release)
