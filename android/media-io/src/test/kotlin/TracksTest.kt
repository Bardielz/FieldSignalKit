import io.github.bardielz.fieldsignalkit.media.android.*
import org.junit.Assert.*
import org.junit.Test

class TracksTest {
    @Test fun firstTrackMayBeVideo() {
        val tracks = listOf(Track(0,"video/avc",null,1000), Track(1,"audio/opus","zh",900),
            Track(2,"audio/mp4a-latm","en",950))
        assertEquals(1, selectAudio(tracks).index)
        assertEquals("en", selectAudio(tracks, 2).language)
        assertThrows(IllegalArgumentException::class.java) { selectAudio(tracks, 0) }
        assertThrows(IllegalArgumentException::class.java) { selectAudio(tracks.take(1)) }
    }
}
