package dev.watchmemory.recording.infrastructure.audio

fun codecEvidence(error: Throwable): Map<String, Any> {
    val fields = mutableMapOf<String, Any>()
    var current: Throwable? = error
    repeat(8) {
        val item = current ?: return@repeat
        if (item is android.media.MediaCodec.CodecException) {
            fields["codec_diagnostic_info"] = item.diagnosticInfo
            fields["codec_error_code"] = item.errorCode
            fields["codec_recoverable"] = item.isRecoverable
            fields["codec_transient"] = item.isTransient
        }
        current = item.cause
    }
    return fields
}
