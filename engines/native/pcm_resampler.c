// Keep one miniaudio resampler per input stream, including its low-pass filter and fractional phase.
#define MA_NO_DEVICE_IO
#define MA_NO_DECODING
#define MA_NO_ENCODING
#define MA_NO_RESOURCE_MANAGER
#define MA_NO_NODE_GRAPH
#define MA_NO_GENERATION
#define MINIAUDIO_IMPLEMENTATION
#include "miniaudio.h"
#include <jni.h>

JNIEXPORT jlong JNICALL Java_io_github_bardielz_fieldsignalkit_media_NativeResampler_create(JNIEnv *env, jobject self, jint rate, jint target) {
    ma_resampler *state = calloc(1, sizeof(*state));
    if (!state) return 0;
    ma_resampler_config config = ma_resampler_config_init(ma_format_f32, 1, rate, target, ma_resample_algorithm_linear);
    config.linear.lpfOrder = 8;
    if (ma_resampler_init(&config, NULL, state) != MA_SUCCESS) {
        free(state);
        return 0;
    }
    return (jlong)(intptr_t)state;
}

JNIEXPORT jint JNICALL Java_io_github_bardielz_fieldsignalkit_media_NativeResampler_latency(JNIEnv *env, jobject self, jlong handle) {
    return (jint)ma_resampler_get_output_latency((ma_resampler *)(intptr_t)handle);
}

JNIEXPORT jint JNICALL Java_io_github_bardielz_fieldsignalkit_media_NativeResampler_process(JNIEnv *env, jobject self,
        jlong handle, jfloatArray input, jfloatArray output) {
    ma_uint64 inCount = (*env)->GetArrayLength(env, input);
    ma_uint64 outCount = (*env)->GetArrayLength(env, output);
    jfloat *in = (*env)->GetFloatArrayElements(env, input, NULL);
    if (!in) return -1;
    jfloat *out = (*env)->GetFloatArrayElements(env, output, NULL);
    if (!out) {
        (*env)->ReleaseFloatArrayElements(env, input, in, JNI_ABORT);
        return -1;
    }
    ma_result result = ma_resampler_process_pcm_frames((ma_resampler *)(intptr_t)handle, in, &inCount, out, &outCount);
    (*env)->ReleaseFloatArrayElements(env, input, in, JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, output, out, 0);
    return result == MA_SUCCESS && inCount == (ma_uint64)(*env)->GetArrayLength(env, input) ? (jint)outCount : -1;
}

JNIEXPORT void JNICALL Java_io_github_bardielz_fieldsignalkit_media_NativeResampler_release(JNIEnv *env, jobject self, jlong handle) {
    ma_resampler *state = (ma_resampler *)(intptr_t)handle;
    ma_resampler_uninit(state, NULL);
    free(state);
}
