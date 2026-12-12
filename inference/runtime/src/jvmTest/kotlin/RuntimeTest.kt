import io.github.bardielz.fieldsignalkit.runtime.*
import org.junit.Assert.*
import org.junit.Test

class RuntimeTest {
    @Test fun reserveLiveWhileDraining() {
        val b = InferenceBudget()
        assertTrue(b.acquire(Workload.REVIEW))
        assertFalse(b.acquire(Workload.SUMMARY))
        assertTrue(b.acquire(Workload.TRANSCRIBE))
        b.requestLive()
        assertEquals(0, b.backgroundSlots)
        b.release(Workload.TRANSCRIBE)
        assertFalse(b.acquire(Workload.SPEAKERS))
        assertTrue(b.acquire(Workload.LIVE))
        b.release(Workload.LIVE)
        b.endLiveRequest()
        b.release(Workload.REVIEW)
        assertEquals(2, b.backgroundSlots)
    }
    @Test fun neverFinishAnOpenScope() {
        val c = Coverage(setOf("a","b"), setOf("a"), emptySet(), true)
        assertEquals(TaskState.WAIT_AUDIO, c.state())
        assertEquals(TaskState.PAUSED, c.state(paused = true))
        assertEquals(TaskState.WAIT_MODEL, c.state(missingModel = true))
        assertEquals(TaskState.FAILED, c.copy(failed = setOf("b")).state())
        assertEquals(TaskState.WAIT_AUDIO, c.copy(covered=c.expected, sealed=false).state())
        assertEquals(TaskState.COMPLETE, c.copy(covered=c.expected).state())
    }
    @Test fun allEvidenceSurvives() {
        val text = "正文。🗂".repeat(1400) + "决定延期" + "改期\n".repeat(2400)
        val blocks = evidenceBlocks(text, 420)
        assertTrue(blocks.all { it.text.encodeToByteArray().size <= 420 && text.substring(it.start,it.end) == it.text })
        assertEquals(text, blocks.joinToString("") { it.text })
        assertNotEquals(revisionKey("a","bc"), revisionKey("ab","c"))
    }
    @Test fun explicitBackendNeverFallsThrough() {
        val request = InferenceRequest(Workload.TRANSCRIBE,"test", false)
        assertThrows(IllegalStateException::class.java) {
            selectEngine(request, listOf(1,2), { true }, { _, _ -> fail() }) { error("unavailable") }
        }
    }
}
