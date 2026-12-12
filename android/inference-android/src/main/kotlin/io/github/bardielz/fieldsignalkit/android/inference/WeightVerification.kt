package io.github.bardielz.fieldsignalkit.android.inference

import java.io.File
import io.github.bardielz.fieldsignalkit.runtime.verifyWeights

// Process-local cache for immutable private weights. Replacing an import changes inode even
// when the file sizes are identical. A cold process always verifies the bytes before use.
private val loadLocks = Array(16) { Any() }
private val verified = java.util.concurrent.ConcurrentHashMap<String, List<Any>>()
fun verifyForLoad(dir: File, weights: Map<String, String>, cancelled: () -> Boolean = { false }) {
    val key = dir.canonicalPath
    fun stamp() = weights.flatMap { (name, hash) ->
        val stat = android.system.Os.stat(File(dir, name).path)
        listOf(name, hash, stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime, stat.st_ctime)
    }
    synchronized(loadLocks[key.hashCode() and 15]) {
        if (cancelled()) throw java.util.concurrent.CancellationException()
        val before = stamp()
        if (verified[key] != before) {
            verifyWeights(dir, weights, cancelled)
            check(before == stamp()) { "Model changed during verification" }
            verified[key] = before
        }
    }
}
