package io.github.bardielz.fieldsignalkit.speech

// JNI entry point used by fun_vad.cpp.
object FunVad {
    init { System.loadLibrary("koe_fun_vad") }
    external fun detect(model: String, samples: FloatArray): IntArray
}
