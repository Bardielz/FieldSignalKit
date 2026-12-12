package io.github.bardielz.fieldsignalkit.speech

import kotlin.math.abs
import kotlin.math.sqrt
import org.apache.commons.math3.linear.Array2DRowRealMatrix
import org.apache.commons.math3.linear.EigenDecomposition
import org.apache.commons.math3.ml.clustering.Clusterable
import org.apache.commons.math3.ml.clustering.KMeansPlusPlusClusterer
import org.apache.commons.math3.ml.distance.EuclideanDistance
import org.apache.commons.math3.random.JDKRandomGenerator

fun clusterCenters(vectors: List<FloatArray>, labels: IntArray): Map<Int, FloatArray> =
    vectors.indices.groupBy { labels[it] }.mapValues { (_, members) ->
        FloatArray(vectors.first().size) { dim -> members.sumOf { vectors[it][dim].toDouble() }.div(members.size).toFloat() }
    }

private fun normalized(vector: FloatArray): DoubleArray {
    val norm = sqrt(vector.sumOf { it.toDouble() * it })
    return DoubleArray(vector.size) { if (norm > 0) vector[it] / norm else 0.0 }
}

private fun cosine(a: DoubleArray, b: DoubleArray) = a.indices.sumOf { a[it] * b[it] }

// Mobile implementation of FunASR ClusterBackend's short-recording and spectral paths.
// The 60 s input bound keeps each affinity matrix well below the upstream 2048-window switch.
fun funSpeakerClusters(vectors: List<FloatArray>): IntArray {
    require(vectors.size <= 2048 && vectors.all {
        it.isNotEmpty() && it.size == vectors.first().size && it.all(Float::isFinite)
    }) { "Expected a bounded window of equal-sized, finite embeddings" }
    val n = vectors.size
    val labels = IntArray(n)
    if (n < 20) return labels
    val unit = vectors.map(::normalized)
    val affinity = Array(n) { i -> DoubleArray(n) { j -> cosine(unit[i], unit[j]) } }
    val remove = ((1.0 - maxOf(0.022, 6.0 / n)) * n).toInt()
    for (row in affinity) row.indices.sortedBy { row[it] }.take(remove).forEach { row[it] = 0.0 }
    val laplacian = Array(n) { i ->
        DoubleArray(n) { j -> if (i == j) 0.0 else -(affinity[i][j] + affinity[j][i]) / 2 }
            .also { it[i] = it.sumOf(::abs) }
    }
    val eigen = EigenDecomposition(Array2DRowRealMatrix(laplacian, false))
    val order = (0 until n).sortedBy { eigen.getRealEigenvalue(it) }
    val k = (1..minOf(15, n - 1)).maxBy { eigen.getRealEigenvalue(order[it]) - eigen.getRealEigenvalue(order[it - 1]) }
    if (k == 1) return labels
    val axes = order.take(k).map { eigen.getEigenvector(it).toArray() }
    class Point(val index: Int) : Clusterable {
        private val coordinates = DoubleArray(k) { axes[it][index] }
        override fun getPoint() = coordinates
    }
    val clusterer = KMeansPlusPlusClusterer<Point>(k, 300, EuclideanDistance(), JDKRandomGenerator(0))
    clusterer.cluster(List(n) { Point(it) }).forEachIndexed { id, cluster -> cluster.points.forEach { labels[it.index] = id } }
    while (true) {
        val means = clusterCenters(vectors, labels).mapValues { normalized(it.value) }
        val pairs = means.keys.flatMap { a -> means.keys.filter { it > a }.map { b -> a to b } }
        val pair = pairs.maxByOrNull { (a, b) -> cosine(means.getValue(a), means.getValue(b)) } ?: break
        if (cosine(means.getValue(pair.first), means.getValue(pair.second)) < 0.78) break
        for (i in labels.indices) if (labels[i] == pair.second) labels[i] = pair.first
    }
    return labels
}
