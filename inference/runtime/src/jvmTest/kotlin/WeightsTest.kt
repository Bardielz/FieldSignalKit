import io.github.bardielz.fieldsignalkit.runtime.verifyWeights
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException
import java.io.File

class WeightsTest {
    @Test fun sameSizeChangesFailVerification() {
        val file = File.createTempFile("model", ".bin")
        try {
            val files = mapOf(file.name to "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
            file.writeText("abc")
            assertEquals(3L, verifyWeights(file.parentFile, files))
            file.writeText("abd")
            assertThrows(IllegalStateException::class.java) { verifyWeights(file.parentFile, files) }
            assertThrows(CancellationException::class.java) { verifyWeights(file.parentFile, files) { true } }
        } finally { file.delete() }
    }
}
