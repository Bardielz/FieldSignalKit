package io.github.bardielz.fieldsignalkit.android.inference

import android.app.ActivityManager
import android.content.Context

class InsufficientModelMemory(message: String) : IllegalStateException(message)

/** Reserve Android's own low-memory threshold before starting a CPU worker with resident weights. */
internal fun requireWeightMemory(context: Context, weightBytes: Long) {
    val info = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
    if (info.lowMemory || weightBytes > (info.availMem - info.threshold).coerceAtLeast(0L)) {
        throw InsufficientModelMemory("Insufficient available memory for model weights")
    }
}
