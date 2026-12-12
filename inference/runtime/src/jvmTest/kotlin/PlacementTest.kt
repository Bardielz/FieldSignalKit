import io.github.bardielz.fieldsignalkit.runtime.*
import org.junit.Assert.*
import org.junit.Test

class PlacementTest {
    @Test fun partialOffloadIsNotFullOffload() {
        val place = decoderPlacement("ready|HTP0|13|28","HTP0")
        assertEquals(Placement("CPU","HTP0",13,28), place)
        assertThrows(IllegalStateException::class.java) { decoderPlacement("ready|HTP0|0|28","HTP0") }
        assertThrows(IllegalStateException::class.java) { decoderPlacement("ready|CPU|0|0","GPUOpenCL") }
        assertThrows(IllegalStateException::class.java) { decoderPlacement("ready","HTP0") }
    }
}
