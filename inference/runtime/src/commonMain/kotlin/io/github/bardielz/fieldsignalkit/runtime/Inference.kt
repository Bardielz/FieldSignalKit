package io.github.bardielz.fieldsignalkit.runtime

/** Hosts supply a model and a service goal. Device names belong only to providers and diagnostic receipts. */
enum class Workload { LIVE, TRANSCRIBE, SPEAKERS, REVIEW, SUMMARY, EMBED }
data class InferenceRequest(val workload: Workload, val model: String, val allowFallback: Boolean = true)
data class Placement(val encoder: String?, val decoder: String, val layers: Int? = null, val total: Int? = null) {
    init { require(decoder.isNotBlank() && (layers == null || (total != null && layers in 0..total))) }
}
data class ExecutionReceipt(val request: InferenceRequest, val candidate: String, val placement: Placement?,
                            val elapsedMs: Long, val fallback: Boolean, val failure: String? = null)
interface InferenceEngine<in Input, out Output> : AutoCloseable {
    val placement: Placement?
    fun run(input: Input): Output
}

fun interface EngineProvider<Input, Output> {
    fun open(request: InferenceRequest): InferenceEngine<Input, Output>
}

/** Retry only the safe boundary explicitly selected by the caller. Never replay a published stream. */
fun <B, T> selectEngine(request: InferenceRequest, candidates: List<B>, mayRetry: (Exception) -> Boolean,
                        failed: (B, Exception) -> Unit, open: (B) -> T): T {
    require(candidates.isNotEmpty())
    for ((index, candidate) in candidates.withIndex()) {
        try { return open(candidate) }
        catch (error: Exception) {
            if (!request.allowFallback || index == candidates.lastIndex || !mayRetry(error)) throw error
            failed(candidate, error)
        }
    }
    error("No available engine")
}

/** Caller serializes mutations. Keep live demand registered until the actual model owner exits. */
class InferenceBudget(private val capacity: Int = 2) {
    init { require(capacity > 0) }
    private var live = 0
    private val active = mutableMapOf<Workload, Int>()
    private fun Workload.text() = this == Workload.SUMMARY || this == Workload.REVIEW || this == Workload.EMBED
    val backgroundSlots get() = (capacity - live - active.filterKeys {
        it != Workload.LIVE && it != Workload.TRANSCRIBE
    }.values.sum()).coerceAtLeast(0)
    fun requestLive() { live++ }
    fun endLiveRequest() { check(live > 0); live-- }
    fun acquire(kind: Workload): Boolean {
        if (active.values.sum() >= capacity) return false
        if (kind != Workload.LIVE && live > (active[Workload.LIVE] ?: 0)) return false
        if (kind.text() && active.keys.any { it.text() }) return false
        if (kind == Workload.SPEAKERS && kind in active) return false
        active[kind] = (active[kind] ?: 0) + 1
        return true
    }
    fun release(kind: Workload) {
        val held = checkNotNull(active[kind])
        if (held == 1) active.remove(kind) else active[kind] = held - 1
    }
}

/** The worker validates placement against the loader before acknowledging accelerator startup. */
fun decoderPlacement(handshake: String, requested: String): Placement {
    val fields = handshake.split('|')
    check(fields.size == 4 && fields[0] == "ready" && fields[1] == requested) { "Unconfirmed model placement" }
    val layers = fields[2].toInt()
    val total = fields[3].toInt()
    check(layers in 0..total && if (requested == "CPU") layers == 0 else layers > 0)
    return Placement("CPU", requested, layers, total)
}
