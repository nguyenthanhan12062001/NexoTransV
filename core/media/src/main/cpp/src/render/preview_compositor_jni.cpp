#include <android/native_window_jni.h>
#include <jni.h>

#include <memory>
#include <mutex>
#include <string>

#include "gl/frame_compositor.h"
#include "nexo_edit/edit_plan.h"
#include "nexo_edit/status.h"

namespace {

struct PreviewCompositorHandle {
    std::mutex mutex;
    nexo::edit::FrameCompositor compositor;
    nexo::edit::EditPlanSpec parsedPlan;
    bool hasValidPlan = false;
    ANativeWindow* window = nullptr;
    std::string stateJson;

    ~PreviewCompositorHandle() {
        compositor.release();
        if (window) {
            ANativeWindow_release(window);
            window = nullptr;
        }
    }
};

std::string jstringToStd(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCompositorCreate(
    JNIEnv* /*env*/,
    jobject /*thiz*/) {
    auto* handle = new PreviewCompositorHandle();
    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCompositorAttachOutput(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handlePtr,
    jobject surface,
    jint width,
    jint height) {
    if (!handlePtr) return static_cast<jint>(nexo::edit::Status::InvalidPlan);
    auto* handle = reinterpret_cast<PreviewCompositorHandle*>(handlePtr);
    std::lock_guard<std::mutex> lock(handle->mutex);
    if (handle->window) {
        ANativeWindow_release(handle->window);
        handle->window = nullptr;
    }
    if (surface) {
        handle->window = ANativeWindow_fromSurface(env, surface);
        if (!handle->window) {
            return static_cast<jint>(nexo::edit::Status::GlError);
        }
    }
    std::string err;
    const auto st = handle->compositor.attachWindow(
        handle->window,
        static_cast<int32_t>(width),
        static_cast<int32_t>(height),
        err);
    return static_cast<jint>(st);
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCompositorSetStateJson(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handlePtr,
    jstring stateJson) {
    if (!handlePtr) return static_cast<jint>(nexo::edit::Status::InvalidPlan);
    auto* handle = reinterpret_cast<PreviewCompositorHandle*>(handlePtr);
    std::lock_guard<std::mutex> lock(handle->mutex);
    const std::string json = jstringToStd(env, stateJson);
    nexo::edit::EditPlanSpec parsed;
    const auto res = nexo::edit::parseEditPlanJson(json, parsed);
    if (res.status != nexo::edit::Status::Ok) {
        return static_cast<jint>(res.status);
    }
    handle->stateJson = json;
    handle->parsedPlan = std::move(parsed);
    handle->hasValidPlan = true;
    return static_cast<jint>(nexo::edit::Status::Ok);
}

JNIEXPORT void JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCompositorRelease(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handlePtr) {
    if (!handlePtr) return;
    auto* handle = reinterpret_cast<PreviewCompositorHandle*>(handlePtr);
    delete handle;
}

}  // extern "C"
