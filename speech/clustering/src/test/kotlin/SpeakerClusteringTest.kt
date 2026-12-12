import io.github.bardielz.fieldsignalkit.speech.*
import org.junit.Assert.*
import org.junit.Test

class SpeakerClusteringTest {
    @Test fun separatesVectorsWithoutTranscriptOrAndroid() {
        val vectors = List(32) { if (it % 2 == 0) floatArrayOf(0f,1f) else floatArrayOf(1f,0f) }
        val labels = funSpeakerClusters(vectors)
        assertNotEquals(labels[0], labels[1])
        val centers = clusterCenters(vectors, labels)
        for (i in labels.indices) assertArrayEquals(vectors[i], centers[labels[i]], 0f)
        assertThrows(IllegalArgumentException::class.java) { funSpeakerClusters(listOf(floatArrayOf(Float.NaN))) }
    }
}
