package io.github.bardielz.fieldsignalkit.android.inference

import android.content.Context
import android.os.Build
import android.os.Process
import io.github.bardielz.fieldsignalkit.android.inference.qualcomm.SnapdragonInference

object AndroidInference {
    private val device by lazy {
        val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else ""
        val vendor = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else Build.HARDWARE
        AndroidChip(soc, vendor, Process.is64Bit() && Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a")
    }

    fun backends(context: Context, additional: List<InferenceProvider> = emptyList()): InferenceBackends {
        val dir = context.applicationInfo.nativeLibraryDir
        return registry(device, dir, additional) { name -> java.io.File(dir, name).isFile }
    }

    fun capabilities(context: Context): InferenceCapabilities = backends(context)
}

internal data class AndroidChip(val soc: String, val vendor: String, val arm64: Boolean)

/** Discover packaged candidates only. Native initialization confirms the actual assignment. */
internal fun registry(chip: AndroidChip, dir: String, additional: List<InferenceProvider> = emptyList(),
                      exists: (String) -> Boolean): InferenceBackends {
    val providers = buildList {
        addAll(additional)
        if (chip.arm64) {
            val vendor = chip.vendor
            if (vendor.equals("qcom", true) || vendor.equals("QTI", true) ||
                vendor.contains("qualcomm", true) || chip.soc.startsWith("SM", true))
                add(SnapdragonInference(chip.soc))
            add(PortableInference)
        }
    }
    return InferenceBackends(providers, dir) { target ->
        val executable = target.executable
        (executable == null || exists(executable)) &&
            target.environment["LD_PRELOAD"].orEmpty().split(':').filter(String::isNotEmpty)
                .all { exists(it.substringAfterLast('/')) } &&
            target.environment["KOE_CPU_BACKEND"]?.let { exists(it.substringAfterLast('/')) } != false
    }
}
