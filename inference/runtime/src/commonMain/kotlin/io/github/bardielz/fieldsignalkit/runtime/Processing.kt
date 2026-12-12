package io.github.bardielz.fieldsignalkit.runtime

enum class TaskState { QUEUED, WAIT_AUDIO, WAIT_MODEL, PAUSED, FAILED, COMPLETE }

/** A confirmed silent unit counts as processed. Missing units cannot imply silence. */
data class Coverage(val expected: Set<String>, val covered: Set<String>, val failed: Set<String>,
                    val sealed: Boolean) {
    val missing get() = expected - covered
    fun state(paused: Boolean = false, missingModel: Boolean = false): TaskState = when {
        paused -> TaskState.PAUSED
        missingModel -> TaskState.WAIT_MODEL
        failed.isNotEmpty() -> TaskState.FAILED
        !sealed || expected.isEmpty() || missing.isNotEmpty() -> TaskState.WAIT_AUDIO
        else -> TaskState.COMPLETE
    }
}

data class EvidenceBlock(val start: Int, val end: Int, val text: String)

/** Max UTF-8 bytes, with source offsets in UTF-16. Preserve paragraph boundaries and surrogate pairs. */
fun evidenceBlocks(text: String, budget: Int): List<EvidenceBlock> {
    require(budget >= 4)
    val blocks = mutableListOf<EvidenceBlock>()
    var start = 0
    while (start < text.length) {
        var end = start
        var boundary = start
        var size = 0
        while (end < text.length) {
            val c = text[end]
            val pair = c.isHighSurrogate() && text.getOrNull(end + 1)?.isLowSurrogate() == true
            val bytes = when { pair -> 4; c.code < 128 -> 1; c.code < 2048 -> 2; else -> 3 }
            if (size + bytes > budget) break
            size += bytes
            end += if (pair) 2 else 1
            if (c in "\n。！？!?") boundary = end
        }
        if (end < text.length && boundary > start) end = boundary
        blocks += EvidenceBlock(start, end, text.substring(start, end))
        start = end
    }
    return blocks
}

/** Length-prefix fields before hashing. A processor change alone does not change content. */
fun revisionKey(vararg components: String): String = components.joinToString("") { "${it.length}:$it" }
