#include <jni.h>

extern "C" {

static constexpr jint kStatusUnsupported = 2;

JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCapabilitiesJson(
    JNIEnv* env,
    jobject /*thiz*/) {
    return env->NewStringUTF(
        R"({"engine":"nexo_edit","version":4,"nativeEnabled":false,"reason":"UNSUPPORTED_ABI"})");
}

JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeLastError(
    JNIEnv* env,
    jobject /*thiz*/) {
    return env->NewStringUTF("Native video edit engine is unavailable on this ABI.");
}

JNIEXPORT void JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCancel(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong /*jobId*/) {}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeValidatePlan(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jstring /*planJson*/) {
    return kStatusUnsupported;
}

JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeProbeMedia(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint /*fd*/) {
    return nullptr;
}

JNIEXPORT jlongArray JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeScanSyncSamples(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint /*fd*/) {
    return nullptr;
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeRenderAudio(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong /*jobId*/,
    jstring /*planJson*/,
    jstring /*outWavPath*/,
    jobject /*sink*/) {
    return kStatusUnsupported;
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeRenderVideo(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong /*jobId*/,
    jstring /*planJson*/,
    jstring /*outMp4Path*/,
    jobject /*sink*/) {
    return kStatusUnsupported;
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeMixDub(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong /*jobId*/,
    jstring /*planJson*/,
    jstring /*outWavPath*/,
    jobject /*sink*/) {
    return kStatusUnsupported;
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeExtractThumbStrip(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong /*jobId*/,
    jstring /*sourceId*/,
    jint /*fd*/,
    jlongArray /*timesUs*/,
    jint /*maxWidthPx*/,
    jstring /*outDir*/,
    jobject /*sink*/) {
    return kStatusUnsupported;
}

JNIEXPORT jlong JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCompositorCreate(
    JNIEnv* /*env*/,
    jobject /*thiz*/) {
    return 0L;
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCompositorAttachOutput(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong /*handle*/,
    jobject /*surface*/,
    jint /*width*/,
    jint /*height*/) {
    return kStatusUnsupported;
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCompositorSetStateJson(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong /*handle*/,
    jstring /*stateJson*/) {
    return kStatusUnsupported;
}

JNIEXPORT void JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCompositorRelease(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong /*handle*/) {}

}  // extern "C"
