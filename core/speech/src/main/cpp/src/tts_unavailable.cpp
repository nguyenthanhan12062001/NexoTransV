#include <jni.h>

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeProbeHardwareJson(JNIEnv* env, jobject) {
    return env->NewStringUTF(
        "{\"totalCores\":1,\"bigCores\":1,\"recommendedThreads\":1,"
        "\"gpuSupported\":false,\"gpuName\":\"\",\"vulkanVersion\":\"unsupported-32bit\"}");
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeBeginSession(JNIEnv*, jobject) {}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeInitModel(
    JNIEnv*, jobject, jint, jstring, jstring, jstring, jstring, jstring, jstring, jstring, jint, jboolean, jfloat, jfloat) {
    return JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeSynthesizeChunk(
    JNIEnv*, jobject, jstring, jfloat, jfloat, jint, jstring, jint, jfloat, jfloat, jstring, jobject) {
    return -1;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeRunVadAsrJson(
    JNIEnv*, jobject, jstring, jstring, jstring, jstring, jstring, jstring, jint, jint) {
    return nullptr;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeTranslateBatch(
    JNIEnv*, jobject, jstring, jstring, jstring, jobjectArray, jint, jboolean) {
    return nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeCancel(JNIEnv*, jobject) {}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeReleaseModel(JNIEnv*, jobject) {}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeActiveBackendName(JNIEnv* env, jobject) {
    return env->NewStringUTF("");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeRunDiarizationJson(
    JNIEnv*, jobject, jstring, jstring, jstring, jint, jint) {
    return nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeSeparateStemsJson(
    JNIEnv*, jobject, jstring, jstring, jstring, jstring, jint) {
    return nullptr;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeSynthesizeToWav(
    JNIEnv*, jobject, jstring, jfloat, jfloat, jint, jstring, jint, jfloat, jfloat, jstring, jstring) {
    return -1L;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeMatVecFloat(
    JNIEnv*, jobject, jfloatArray, jint, jfloatArray, jint, jint, jfloatArray) {
    return JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeIsEosSpeech(
    JNIEnv*, jobject, jfloatArray, jfloatArray, jint, jint, jint) {
    return -1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativePinBigCores(
    JNIEnv*, jobject, jint) {
    return JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeLastError(JNIEnv* env, jobject) {
    return env->NewStringUTF("64-bit ARM64/x86_64 device required for offline neural ASR/MT/TTS engines.");
}
