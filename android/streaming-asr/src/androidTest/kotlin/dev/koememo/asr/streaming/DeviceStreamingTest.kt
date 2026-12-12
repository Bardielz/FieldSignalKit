package dev.koememo.asr.streaming

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ReplayActivity : Activity()

/** Replay a public speech fixture at microphone cadence without opening a microphone. */
class DeviceStreamingTest {
    @Test fun qwen() = replay(GgufAsrFamily.QWEN, "qwen3-asr-0.6b-q8",
        "mmproj-Qwen3-ASR-0.6B-Q8_0.gguf", "Qwen3-ASR-0.6B-Q8_0.gguf")

    @Test fun funNano() = replay(GgufAsrFamily.FUN, "fun-asr-nano-2512-q8",
        "funasr-encoder-f16.gguf", "qwen3-0.6b-q8_0.gguf")

    private fun replay(family: GgufAsrFamily, dir: String, enc: String, dec: String) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val model = File(ctx.filesDir, dir)
        val fixture = File(ctx.cacheDir, "asr-smoke.pcm")
        assumeTrue(fixture.isFile && File(model, enc).isFile && File(model, dec).isFile)
        val samples = ByteBuffer.wrap(fixture.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val screen = inst.startActivitySync(Intent(ctx, ReplayActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        inst.runOnMainSync { screen.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        try {
            val updates = mutableListOf<AsrUpdate>()
            val opened = SystemClock.elapsedRealtime()
            var started = opened
            var first = -1L
            var beforeEnd = false
            GgufStreamingAsr.open(ctx, family, File(model, enc), File(model, dec)) {
                updates += it
                if (!it.isFinal && it.text.isNotBlank() && first < 0) {
                    first = SystemClock.elapsedRealtime() - started
                    beforeEnd = samples.hasRemaining()
                }
            }.use { stream ->
                started = SystemClock.elapsedRealtime()
                while (samples.hasRemaining()) {
                    val pcm = FloatArray(minOf(2048, samples.remaining())) { samples.get() / 32768f }
                    val remaining = started + samples.position() * 1000L / 16000 - SystemClock.elapsedRealtime()
                    if (remaining > 0) SystemClock.sleep(remaining)
                    stream.accept(pcm)
                }
                stream.finish()
                val finals = updates.filter { it.isFinal }
                assertTrue("Missing draft before end of input", beforeEnd)
                assertTrue("Missing committed text", finals.any { it.text.isNotBlank() })
                assertTrue("No token-level drafts within a decoding window",
                    updates.filterNot { it.isFinal }.groupBy { it.endSample }.values.any { it.size > 1 })
                assertTrue(finals.zipWithNext().all { (a,b) -> a.endSample <= b.startSample })
                assertTrue(finals.all { it.endSample <= samples.limit() })
                val ended = SystemClock.elapsedRealtime()
                Log.i("KoeMemoStreamTest", "model=$family loadMs=${started-opened} firstDraftMs=$first totalMs=${ended-started} frames=${samples.limit()} partials=${updates.size-finals.size} finals=${finals.size}")
            }
        } finally { inst.runOnMainSync { screen.finish() } }
    }
}
