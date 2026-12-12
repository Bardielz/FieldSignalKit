package io.github.bardielz.fieldsignalkit.android.inference

data class InferenceTarget(val device: String, val environment: Map<String, String> = emptyMap(),
    val readyToken: String = "ready", val executable: String? = null, val checkWeightMemory: Boolean = false)

fun interface InferenceProvider {
    fun target(capability: InferenceCapability, libraryPath: String): InferenceTarget?
}

class InferenceBackends(private val providers: List<InferenceProvider>, private val libraryPath: String,
                        private val packaged: (InferenceTarget) -> Boolean = { true }) : InferenceCapabilities {
    fun target(capability: InferenceCapability) = providers.firstNotNullOfOrNull { it.target(capability, libraryPath)?.takeIf(packaged) }
    override fun offers(capability: InferenceCapability) = target(capability) != null
}
