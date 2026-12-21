#include <jni.h>

#include <string>
#include <vector>

#include "dsp/mixer.h"
#include "media/media_helpers.h"
#include "nexo_edit/edit_plan.h"
#include "nexo_edit/job.h"
#include "nexo_edit/status.h"
#include "render/audio_timeline_renderer.h"
#include "render/thumb_strip.h"
#include "render/video_timeline_renderer.h"

namespace {

nexo::edit::JobRegistry gRegistry;

std::string jstringToStd(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

jstring stdToJstring(JNIEnv* env, const std::string& s) {
    return env->NewStringUTF(s.c_str());
}

void setError(const std::string& msg) {
    gRegistry.setLastError(msg);
}

struct SinkAdapter {
    JNIEnv* env = nullptr;
    jobject sink = nullptr;
    jmethodID onProgressMethod = nullptr;
    jmethodID isCancelledMethod = nullptr;

    SinkAdapter(JNIEnv* e, jobject s) : env(e), sink(s) {
        if (!env || !sink) return;
        jclass cls = env->GetObjectClass(sink);
        if (cls) {
            onProgressMethod = env->GetMethodID(cls, "onProgress", "(FLjava/lang/String;)V");
            isCancelledMethod = env->GetMethodID(cls, "isCancelled", "()Z");
            env->DeleteLocalRef(cls);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    void progress(float fraction, const std::string& stage) const {
        if (!env || !sink || !onProgressMethod) return;
        jstring stageStr = env->NewStringUTF(stage.c_str());
        env->CallVoidMethod(sink, onProgressMethod, fraction, stageStr);
        env->DeleteLocalRef(stageStr);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    bool cancelled() const {
        if (!env || !sink || !isCancelledMethod) return false;
        const jboolean res = env->CallBooleanMethod(sink, isCancelledMethod);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        return res == JNI_TRUE;
    }
};

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCapabilitiesJson(
    JNIEnv* env,
    jobject /*thiz*/) {
    const std::string json =
        R"({"engine":"nexo_edit","version":4,"nativeEnabled":true,"pipelines":{"validatePlan":true,"probeMedia":true,"scanSyncSamples":true,"renderAudio":true,"renderVideo":true,"mixDub":true,"thumbStrip":true,"previewCompositor":true},"features":{"lut3d":true,"transitions":24,"vfxEffects":20,"animEval":true,"audioFx":true,"utf16Surrogates":true},"status":"V2_2_READY"})";
    return stdToJstring(env, json);
}

JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeLastError(
    JNIEnv* env,
    jobject /*thiz*/) {
    return stdToJstring(env, gRegistry.lastError());
}

JNIEXPORT void JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeCancel(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong jobId) {
    gRegistry.cancel(static_cast<int64_t>(jobId));
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeValidatePlan(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring planJson) {
    const auto res = nexo::edit::validatePlanJson(jstringToStd(env, planJson));
    setError(res.status == nexo::edit::Status::Ok ? "" : res.message);
    return static_cast<jint>(res.status);
}

JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeProbeMedia(
    JNIEnv* env,
    jobject /*thiz*/,
    jint fd) {
    nexo::edit::MediaProbeResult info;
    std::string err;
    const auto st = nexo::edit::probeMediaFd(static_cast<int>(fd), 0, 0, info, err);
    if (st != nexo::edit::Status::Ok) {
        setError(err);
        return nullptr;
    }
    setError("");
    return stdToJstring(env, nexo::edit::probeResultToJson(info));
}

JNIEXPORT jlongArray JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeScanSyncSamples(
    JNIEnv* env,
    jobject /*thiz*/,
    jint fd) {
    std::vector<int64_t> syncs;
    std::string err;
    const auto st = nexo::edit::scanSyncSamplesFd(static_cast<int>(fd), 0, 0, syncs, err);
    if (st != nexo::edit::Status::Ok) {
        setError(err);
        return nullptr;
    }
    setError("");
    jlongArray arr = env->NewLongArray(static_cast<jsize>(syncs.size()));
    if (!arr) return nullptr;
    if (!syncs.empty()) {
        std::vector<jlong> tmp(syncs.begin(), syncs.end());
        env->SetLongArrayRegion(arr, 0, static_cast<jsize>(tmp.size()), tmp.data());
    }
    return arr;
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeRenderAudio(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong jobId,
    jstring planJson,
    jstring outWavPath,
    jobject sinkObj) {
    auto token = gRegistry.start(static_cast<int64_t>(jobId));
    SinkAdapter sink(env, sinkObj);
    nexo::edit::EditPlanSpec plan;
    const auto parseRes = nexo::edit::parseEditPlanJson(jstringToStd(env, planJson), plan);
    if (parseRes.status != nexo::edit::Status::Ok) {
        setError(parseRes.message);
        gRegistry.finish(static_cast<int64_t>(jobId));
        return static_cast<jint>(parseRes.status);
    }
    const auto validRes = nexo::edit::validatePlan(plan, plan.video.fps);
    if (validRes.status != nexo::edit::Status::Ok) {
        setError(validRes.message);
        gRegistry.finish(static_cast<int64_t>(jobId));
        return static_cast<jint>(validRes.status);
    }

    std::string err;
    const auto st = nexo::edit::renderAudioTimeline(
        plan,
        jstringToStd(env, outWavPath),
        [&token, &sink]() { return token->isCancelled() || sink.cancelled(); },
        [&sink](float f, const std::string& stage) { sink.progress(f, stage); },
        err);
    setError(st == nexo::edit::Status::Ok ? "" : err);
    gRegistry.finish(static_cast<int64_t>(jobId));
    return static_cast<jint>(st);
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeRenderVideo(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong jobId,
    jstring planJson,
    jstring outMp4Path,
    jobject sinkObj) {
    auto token = gRegistry.start(static_cast<int64_t>(jobId));
    SinkAdapter sink(env, sinkObj);
    nexo::edit::EditPlanSpec plan;
    const auto parseRes = nexo::edit::parseEditPlanJson(jstringToStd(env, planJson), plan);
    if (parseRes.status != nexo::edit::Status::Ok) {
        setError(parseRes.message);
        gRegistry.finish(static_cast<int64_t>(jobId));
        return static_cast<jint>(parseRes.status);
    }
    const auto validRes = nexo::edit::validatePlan(plan, plan.video.fps);
    if (validRes.status != nexo::edit::Status::Ok) {
        setError(validRes.message);
        gRegistry.finish(static_cast<int64_t>(jobId));
        return static_cast<jint>(validRes.status);
    }

    std::string err;
    const auto st = nexo::edit::renderVideoTimeline(
        env,
        plan,
        jstringToStd(env, outMp4Path),
        [&token, &sink]() { return token->isCancelled() || sink.cancelled(); },
        [&sink](float f, const std::string& stage) { sink.progress(f, stage); },
        err);
    setError(st == nexo::edit::Status::Ok ? "" : err);
    gRegistry.finish(static_cast<int64_t>(jobId));
    return static_cast<jint>(st);
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeMixDub(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong jobId,
    jstring planJson,
    jstring outWavPath,
    jobject sinkObj) {
    auto token = gRegistry.start(static_cast<int64_t>(jobId));
    SinkAdapter sink(env, sinkObj);
    nexo::edit::EditPlanSpec plan;
    const auto parseRes = nexo::edit::parseEditPlanJson(jstringToStd(env, planJson), plan);
    if (parseRes.status != nexo::edit::Status::Ok) {
        setError(parseRes.message);
        gRegistry.finish(static_cast<int64_t>(jobId));
        return static_cast<jint>(parseRes.status);
    }
    if (plan.audioOutputWavPath.empty() || plan.dubWavPath.empty()) {
        setError("mixDub requires audioOutputWavPath and dubWavPath");
        gRegistry.finish(static_cast<int64_t>(jobId));
        return static_cast<jint>(nexo::edit::Status::Unsupported);
    }

    nexo::edit::DubPlacement placement;
    placement.wavPath = plan.dubWavPath;
    placement.startMs = 0;
    placement.dubVolume = 1.0f;

    nexo::edit::MixOptions options;
    options.stereoOutput = (plan.audioChannels >= 2);
    options.autoDucking = true;

    std::string err;
    const auto st = nexo::edit::mixDubbedTrackWav(
        plan.audioOutputWavPath,
        {placement},
        options,
        jstringToStd(env, outWavPath),
        err,
        [&token, &sink]() { return token->isCancelled() || sink.cancelled(); },
        [&sink](float f) { sink.progress(f, "mix_dub"); });
    setError(st == nexo::edit::Status::Ok ? "" : err);
    gRegistry.finish(static_cast<int64_t>(jobId));
    return static_cast<jint>(st);
}

JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_nativeExtractThumbStrip(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong jobId,
    jstring sourceId,
    jint fd,
    jlongArray timesUsArr,
    jint maxWidthPx,
    jstring outDir,
    jobject sinkObj) {
    auto token = gRegistry.start(static_cast<int64_t>(jobId));
    SinkAdapter sink(env, sinkObj);
    if (!timesUsArr) {
        setError("timesUs array is null");
        gRegistry.finish(static_cast<int64_t>(jobId));
        return static_cast<jint>(nexo::edit::Status::InvalidPlan);
    }
    const jsize count = env->GetArrayLength(timesUsArr);
    std::vector<int64_t> timesUs;
    timesUs.reserve(static_cast<size_t>(count));
    if (count > 0) {
        std::vector<jlong> raw(static_cast<size_t>(count));
        env->GetLongArrayRegion(timesUsArr, 0, count, raw.data());
        for (jlong v : raw) timesUs.push_back(static_cast<int64_t>(v));
    }

    std::vector<std::string> outPaths;
    std::string err;
    const auto st = nexo::edit::extractThumbStripFd(
        static_cast<int>(fd),
        0,
        0,
        jstringToStd(env, sourceId),
        timesUs,
        static_cast<int32_t>(maxWidthPx),
        jstringToStd(env, outDir),
        [&token, &sink]() { return token->isCancelled() || sink.cancelled(); },
        [&sink](float f, const std::string& stage) { sink.progress(f, stage); },
        outPaths,
        err);
    setError(st == nexo::edit::Status::Ok ? "" : err);
    gRegistry.finish(static_cast<int64_t>(jobId));
    return static_cast<jint>(st);
}

}  // extern "C"
