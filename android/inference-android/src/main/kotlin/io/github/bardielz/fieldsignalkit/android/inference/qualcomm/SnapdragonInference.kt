package io.github.bardielz.fieldsignalkit.android.inference.qualcomm

import io.github.bardielz.fieldsignalkit.android.inference.InferenceCapability
import io.github.bardielz.fieldsignalkit.android.inference.InferenceProvider
import io.github.bardielz.fieldsignalkit.android.inference.InferenceTarget

/** Runtime placement is checked by the native worker before publishing any accelerated result. */
class SnapdragonInference(private val soc: String) : InferenceProvider {
    override fun target(capability: InferenceCapability, libraryPath: String): InferenceTarget? {
        val verified = soc.equals("SM8650", ignoreCase = true)
        val environment = mapOf("LD_LIBRARY_PATH" to "$libraryPath:/vendor/lib64:/vendor/lib64/egl",
            "ADSP_LIBRARY_PATH" to "$libraryPath;/vendor/lib/rfsa/adsp;/vendor/dsp;/dsp")
        return when (capability) {
            InferenceCapability.OFFLINE_CPU -> if (verified) InferenceTarget("CPU", environment, executable = "libkoe_asr.so", checkWeightMemory = true) else null
            InferenceCapability.LIVE_SINGLE_CPU -> if (verified) InferenceTarget("CPU") else null
            InferenceCapability.OFFLINE_GPU -> InferenceTarget("GPUOpenCL", environment, executable = "libkoe_asr.so")
            InferenceCapability.OFFLINE_NPU -> InferenceTarget("HTP0", environment, executable = "libkoe_asr.so")
            InferenceCapability.NOTES_NPU, InferenceCapability.EMBEDDINGS_NPU -> if (verified) {
                val env = environment + ("KOE_USE_HTP" to "1")
                InferenceTarget("HTP0", if (capability == InferenceCapability.NOTES_NPU)
                    env + ("GGML_HEXAGON_HOSTBUF" to "0") else env, readyToken = "HTP0", executable = "libkoe_transcript.so")
            } else null
            else -> null
        }
    }
}
