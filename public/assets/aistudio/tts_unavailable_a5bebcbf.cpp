#include <jni.h>

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_tts_core_nativetts_NativeTtsBridge_nativeProbeHardwareJson(JNIEnv* env, jobject) {
    return env->NewStringUTF(
        "{\"totalCores\":1,\"bigCores\":1,\"recommendedThreads\":1,"
        "\"gpuSupported\":false,\"gpuName\":\"\",\"vulkanVersion\":\"unsupported-32bit\"}");
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_tts_core_nativetts_NativeTtsBridge_nativeBeginSession(JNIEnv*, jobject) {}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_tts_core_nativetts_NativeTtsBridge_nativeInitModel(
    JNIEnv*, jobject, jint, jstring, jstring, jstring, jstring, jstring, jstring, jstring, jint, jboolean, jfloat) {
    return JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_tts_core_nativetts_NativeTtsBridge_nativeSynthesizeChunk(
    JNIEnv*, jobject, jstring, jfloat, jfloat, jint, jstring, jobject) {
    return -1;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_tts_core_nativetts_NativeTtsBridge_nativeCancel(JNIEnv*, jobject) {}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_tts_core_nativetts_NativeTtsBridge_nativeReleaseModel(JNIEnv*, jobject) {}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_tts_core_nativetts_NativeTtsBridge_nativeActiveBackendName(JNIEnv* env, jobject) {
    return env->NewStringUTF("");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_tts_core_nativetts_NativeTtsBridge_nativeLastError(JNIEnv* env, jobject) {
    return env->NewStringUTF("64-bit ARM64/x86_64 device required for offline neural TTS engines.");
}
