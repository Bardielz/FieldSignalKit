package io.github.bardielz.fieldsignalkit.media

/** Preserve declared rates before fallbacks. An unknown rate list is not proof of wideband support. */
fun ratesForInput(supported: IntArray, narrowFallback: Boolean): List<Int> {
    val preferred = listOf(48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000)
    val rates = preferred.filter { it in supported || (supported.isEmpty() && !narrowFallback) }
    return (rates + listOf(16000, 8000)).distinct()
}
