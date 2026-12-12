package io.github.bardielz.fieldsignalkit.runtime

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** Run on the loading thread. Never treat length or modification time as proof of content. */
fun verifyWeights(directory: File, expected: Map<String, String>, cancelled: () -> Boolean = { false }): Long {
    require(expected.isNotEmpty())
    val buffer = ByteArray(128 * 1024)
    var read = 0L
    for ((name, sha) in expected) {
        val f = File(directory, name)
        require(f.canonicalFile.parentFile == directory.canonicalFile && f.isFile && f.length() > 0)
        val hash = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            while (true) {
                if (cancelled()) throw CancellationException()
                val n = input.read(buffer)
                if (n == -1) break
                hash.update(buffer, 0, n)
                read += n
            }
        }
        check(hash.digest().joinToString("") { "%02x".format(it) }.equals(sha, true)) { "Checksum mismatch for $name" }
    }
    return read
}
