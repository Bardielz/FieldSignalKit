import io.github.bardielz.fieldsignalkit.media.MonoPcmConverter
import org.junit.Assert.*
import org.junit.Test

class MonoPcmConverterTest {
    @Test fun pcmOnlyNeverLoadsAsrOrNativeCode() {
        val out = mutableListOf<Float>()
        MonoPcmConverter(48000, 2, 48000, 1) { out.addAll(it.toList()) }.use {
            it.accept(floatArrayOf(0f,1f,0f,0.75f))
            it.finish()
            it.finish()
            assertThrows(IllegalStateException::class.java) { it.accept(FloatArray(2)) }
            it.reset()
            it.accept(floatArrayOf(1f,0.5f))
        }
        assertEquals(listOf(1f,0.75f,0.5f), out)
    }
}
