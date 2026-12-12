package io.github.bardielz.fieldsignalkit.android.inference

object PortableInference : InferenceProvider {
    override fun target(capability: InferenceCapability, libraryPath: String): InferenceTarget? = when (capability) {
        InferenceCapability.OFFLINE_CPU, InferenceCapability.NOTES_CPU, InferenceCapability.EMBEDDINGS_CPU -> {
            val offline = capability == InferenceCapability.OFFLINE_CPU
            val libraries = if (offline) listOf("ggml-base", "ggml", "llama", "mtmd") else listOf("ggml-base", "ggml", "llama")
            InferenceTarget("CPU", mapOf("LD_LIBRARY_PATH" to libraryPath,
                "LD_PRELOAD" to libraries.joinToString(":") { "$libraryPath/libkoe_portable_$it.so" },
                "KOE_CPU_BACKEND" to "$libraryPath/libkoe_portable_ggml-cpu-android_armv8.0_1.so"),
                executable = if (offline) "libkoe_asr_cpu.so" else "libkoe_transcript.so",
                checkWeightMemory = offline)
        }
        else -> null
    }
}
