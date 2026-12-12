package dev.koememo.asr.streaming

import org.junit.Assert.*
import org.junit.Test

class RevisingStreamTest {
    @Test fun revisesDraftAndFlushesOnceAcrossArbitraryBlocks() {
        val updates = mutableListOf<AsrUpdate>()
        val calls = mutableListOf<Int>()
        RevisingStream({ pcm, _ -> calls.add(pcm.size); "samples=${pcm.size}" }, updates::add, {}).use { stream ->
            repeat(33) { stream.accept(FloatArray(1001) { 0.2f }) }
            assertEquals(1, updates.count { !it.isFinal })
            stream.finish()
            stream.finish()
            assertEquals(listOf(32000, 33033), calls)
            assertEquals(AsrUpdate(0, 33033, "samples=33033", true), updates.last())
            stream.reset()
            stream.accept(FloatArray(10000))
            stream.finish()
            assertEquals(2, calls.size)
        }
    }

    @Test fun silenceAndContinuousSpeechBoundTheUncommittedAudio() {
        val finals = mutableListOf<AsrUpdate>()
        RevisingStream({ pcm, _ -> assertTrue(pcm.size <= 12 * 16000); "speech" },
            { if (it.isFinal) finals += it }, {}).use { stream ->
            stream.accept(FloatArray(32000))
            stream.accept(FloatArray(16000) { 0.15f })
            stream.accept(FloatArray(16000))
            stream.accept(FloatArray(244000) { 0.15f })
            stream.finish()
        }
        assertTrue(finals.size >= 3)
        assertTrue(finals.first().startSample > 0)
        assertTrue(finals.zipWithNext().all { (a,b) -> a.endSample <= b.startSample })
        assertEquals(308000L, finals.last().endSample)
    }

    @Test fun longFileAndResumeHaveTheSameWordsAndFrameRanges() {
        val rate = UtteranceStream.RATE
        // Each second acoustically identifies a different word. Tokens on either side of
        // 8 and 15 seconds must survive model overlaps and process recreation.
        val audio = FloatArray(28 * rate) { ((it / rate) + 1) / 40f }
        val decode = { pcm: FloatArray, _: (String) -> Unit ->
            val words = pcm.toList().filterIndexed { i, v -> i == 0 || pcm[i-1] != v }
            AsrText(words.joinToString(" ") { "word" + kotlin.math.round(it * 40).toInt() })
        }
        val full = mutableListOf<AsrUpdate>()
        UtteranceStream(decode, full::add, false).use { stream ->
            for (i in audio.indices step 9000) stream.accept(audio.copyOfRange(i, minOf(i+9000, audio.size)))
            stream.finish()
        }
        assertEquals((1..28).joinToString(" ") { "word$it" }, full.joinToString(" ") { it.text })
        val first = full.first()
        val cursor = first.endSample.toInt()
        val resumed = mutableListOf(first)
        UtteranceStream(decode, resumed::add, false, previousText = first.text, startSample = first.endSample,
            leftContext = audio.copyOfRange(cursor-first.carrySamples,cursor)).use {
            it.accept(audio.copyOfRange(cursor, audio.size)); it.finish()
        }
        assertEquals(full, resumed)
        assertTrue(full.zipWithNext().all { (a,b) -> a.endSample == b.startSample })
        assertEquals(audio.size.toLong(), full.last().endSample)
    }

    @Test fun agreementRequiresCompleteWordsAndNewContent() {
        assertEquals("然后继续", trimAgreedOverlap("先坐飞机", "飞机然后继续", "飞机"))
        assertEquals("again", trimAgreedOverlap("wait just here", "Just here, again", "just here"))
        assertNull(trimAgreedOverlap("We saw the same long sentence", "We saw the same long sentence again", "previous"))
        assertNull(trimAgreedOverlap("inter", "international flights", "inter"))
        assertNull(trimAgreedOverlap("再来一次", "一次", "一次"))
    }

    @Test fun decoderTokensAppearBeforeTheWindowCompletesAndPrefixesDoNotFlicker() {
        val updates = mutableListOf<AsrUpdate>()
        RevisingStream({ _, preview ->
            preview("今")
            preview("今天")
            "今天"
        }, updates::add, {}).use { stream ->
            stream.accept(FloatArray(40000) { 0.15f })
            stream.finish()
        }
        assertEquals(listOf("今", "今天"), updates.filterNot { it.isFinal }.map { it.text })
        assertEquals("今天", updates.single { it.isFinal }.text)
    }
}
