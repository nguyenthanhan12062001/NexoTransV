#include "render/video_timeline_renderer.h"

#include <android/api-level.h>
#include <android/native_window_jni.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <media/NdkMediaFormat.h>
#include <media/NdkMediaMuxer.h>
#include <unistd.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <vector>

#include "gl/frame_compositor.h"
#include "media/media_helpers.h"
#include "plan/anim_eval.h"
#include "plan/timeline_math.h"

namespace nexo::edit {
namespace {

using CreateInputSurfaceFn = media_status_t (*)(AMediaCodec*, ANativeWindow**);
using SignalEndOfInputStreamFn = media_status_t (*)(AMediaCodec*);

bool canUsePassthrough(const EditPlanSpec& plan) {
    if (plan.video.mode == "REENCODE") return false;
    if (plan.video.codec != "H264") return false;
    if (plan.video.container != "MP4") return false;
    if (plan.clips.size() != 1) return false;
    if (!plan.overlays.empty()) return false;
    if (!plan.effects.empty()) return false;
    if (!plan.musicTracks.empty()) return false;
    if (!plan.video.audioWavOverridePath.empty()) return false;
    const auto& c = plan.clips[0];
    if (std::abs(c.speed - 1.0) > 0.005) return false;
    if (c.speedCurve.isActive() || c.reversed) return false;
    if (c.rotationDeg != 0 || c.flipH || c.flipV || c.hasCrop) return false;
    if (c.freezeAtSrcUs >= 0 && c.freezeHoldUs > 0) return false;
    if (!c.filter.isIdentity()) return false;
    if (c.transitionIn.isEnabled()) return false;
    if (!c.volumeKeyframes.empty()) return false;
    if (c.muted || std::abs(c.volume - 1.0) > 0.005 || c.fadeInUs > 0 || c.fadeOutUs > 0) return false;
    return true;
}

const SourceSpec* findSource(const EditPlanSpec& plan, const std::string& id) {
    for (const auto& s : plan.sources) {
        if (s.id == id) return &s;
    }
    return nullptr;
}

struct SurfaceTextureBridge {
    jobject globalObj = nullptr;
    jobject surfaceObj = nullptr;
    ANativeWindow* window = nullptr;
    jmethodID updateTexImage = nullptr;
    jmethodID getTransformMatrix = nullptr;
    jmethodID releaseMethod = nullptr;
    jmethodID surfaceReleaseMethod = nullptr;
    jfloatArray matrixArray = nullptr;

    bool init(JNIEnv* env, GLuint oesTexId, std::string& errorOut) {
        jclass stClass = env->FindClass("android/graphics/SurfaceTexture");
        jclass sClass = env->FindClass("android/view/Surface");
        if (!stClass || !sClass) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            errorOut = "Failed to find SurfaceTexture/Surface classes";
            return false;
        }
        jmethodID stCtor = env->GetMethodID(stClass, "<init>", "(I)V");
        updateTexImage = env->GetMethodID(stClass, "updateTexImage", "()V");
        getTransformMatrix = env->GetMethodID(stClass, "getTransformMatrix", "([F)V");
        releaseMethod = env->GetMethodID(stClass, "release", "()V");
        jmethodID sCtor = env->GetMethodID(sClass, "<init>", "(Landroid/graphics/SurfaceTexture;)V");
        surfaceReleaseMethod = env->GetMethodID(sClass, "release", "()V");

        jobject localSt = env->NewObject(stClass, stCtor, static_cast<jint>(oesTexId));
        if (!localSt || env->ExceptionCheck()) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            errorOut = "Failed to create SurfaceTexture";
            return false;
        }
        globalObj = env->NewGlobalRef(localSt);
        env->DeleteLocalRef(localSt);

        jobject localSurface = env->NewObject(sClass, sCtor, globalObj);
        if (!localSurface || env->ExceptionCheck()) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            errorOut = "Failed to create Surface from SurfaceTexture";
            return false;
        }
        surfaceObj = env->NewGlobalRef(localSurface);
        window = ANativeWindow_fromSurface(env, localSurface);
        env->DeleteLocalRef(localSurface);

        jfloatArray arr = env->NewFloatArray(16);
        matrixArray = reinterpret_cast<jfloatArray>(env->NewGlobalRef(arr));
        env->DeleteLocalRef(arr);
        return window != nullptr;
    }

    bool updateAndGetMatrix(JNIEnv* env, float outMatrix[16]) {
        env->CallVoidMethod(globalObj, updateTexImage);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        env->CallVoidMethod(globalObj, getTransformMatrix, matrixArray);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        env->GetFloatArrayRegion(matrixArray, 0, 16, outMatrix);
        return true;
    }

    void release(JNIEnv* env) {
        if (window) {
            ANativeWindow_release(window);
            window = nullptr;
        }
        if (surfaceObj) {
            if (surfaceReleaseMethod) {
                env->CallVoidMethod(surfaceObj, surfaceReleaseMethod);
                if (env->ExceptionCheck()) env->ExceptionClear();
            }
            env->DeleteGlobalRef(surfaceObj);
            surfaceObj = nullptr;
        }
        if (globalObj) {
            if (releaseMethod) {
                env->CallVoidMethod(globalObj, releaseMethod);
                if (env->ExceptionCheck()) env->ExceptionClear();
            }
            env->DeleteGlobalRef(globalObj);
            globalObj = nullptr;
        }
        if (matrixArray) {
            env->DeleteGlobalRef(matrixArray);
            matrixArray = nullptr;
        }
    }
};

void drainEncoder(
    AMediaCodec* encoder,
    AMediaMuxer* muxer,
    bool& muxerStarted,
    ssize_t& muxVideoTrack,
    bool endOfStream) {
    constexpr int64_t kTimeoutUs = 10000;
    for (int iter = 0; iter < (endOfStream ? 200 : 16); ++iter) {
        AMediaCodecBufferInfo info{};
        const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(encoder, &info, kTimeoutUs);
        if (outIdx == AMEDIACODEC_INFO_TRY_AGAIN_LATER) {
            if (!endOfStream) break;
            continue;
        } else if (outIdx == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            if (!muxerStarted) {
                AMediaFormat* fmt = AMediaCodec_getOutputFormat(encoder);
                muxVideoTrack = AMediaMuxer_addTrack(muxer, fmt);
                AMediaFormat_delete(fmt);
                if (muxVideoTrack >= 0 && AMediaMuxer_start(muxer) == AMEDIA_OK) {
                    muxerStarted = true;
                }
            }
        } else if (outIdx >= 0) {
            size_t bufSize = 0;
            uint8_t* data = AMediaCodec_getOutputBuffer(encoder, static_cast<size_t>(outIdx), &bufSize);
            if (data && info.size > 0 && muxerStarted && (info.flags & AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG) == 0) {
                AMediaMuxer_writeSampleData(muxer, static_cast<size_t>(muxVideoTrack), data, &info);
            }
            AMediaCodec_releaseOutputBuffer(encoder, static_cast<size_t>(outIdx), false);
            if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) break;
        }
    }
}

std::vector<OverlayDrawItem> collectActiveOverlays(const EditPlanSpec& plan, int64_t timelineUs) {
    std::vector<OverlayDrawItem> out;
    for (const auto& ov : plan.overlays) {
        if (ov.bitmapPath.empty() || ov.bitmapWidth <= 0 || ov.bitmapHeight <= 0) continue;
        if (timelineUs >= ov.timelineStartUs && timelineUs <= ov.timelineEndUs) {
            const int64_t localUs = timelineUs - ov.timelineStartUs;
            const int64_t durUs = std::max<int64_t>(1, ov.timelineEndUs - ov.timelineStartUs);
            const AnimTransform anim = evalItemAnimation(ov.animIn, ov.animOut, ov.animLoop, localUs, durUs);

            const double kfX = evalKeyframes(ov.keyframesX, localUs, ov.centerX);
            const double kfY = evalKeyframes(ov.keyframesY, localUs, ov.centerY);
            const double kfScale = evalKeyframes(ov.keyframesScale, localUs, ov.scale);
            const double scaleRatio = (std::abs(ov.scale) > 1e-4) ? (ov.scaleY / ov.scale) : 1.0;
            const double kfRot = evalKeyframes(ov.keyframesRotation, localUs, ov.rotationDeg);
            const double kfOpacity = evalKeyframes(ov.keyframesOpacity, localUs, ov.opacity);

            OverlayDrawItem item;
            item.id = ov.id;
            item.bitmapPath = ov.bitmapPath;
            item.width = ov.bitmapWidth;
            item.height = ov.bitmapHeight;
            item.centerX = static_cast<float>(kfX) + anim.offsetX;
            item.centerY = static_cast<float>(kfY) + anim.offsetY;
            item.scale = static_cast<float>(kfScale) * anim.scaleX;
            item.scaleY = static_cast<float>(kfScale * scaleRatio) * anim.scaleY;
            item.rotationDeg = static_cast<float>(kfRot) + anim.rotationDeg;
            item.opacity = std::clamp(static_cast<float>(kfOpacity) * anim.alpha, 0.0f, 1.0f);
            item.blendMode = ov.blendMode.empty() ? "NORMAL" : ov.blendMode;
            out.push_back(std::move(item));
        }
    }
    return out;
}

FrameDrawParams buildFrameParams(
    const EditPlanSpec& plan,
    const ClipSpec& clip,
    int32_t srcW,
    int32_t srcH,
    int32_t srcRot,
    int64_t localUs,
    int64_t timelineUs) {
    FrameDrawParams fp;
    fp.srcWidth = srcW;
    fp.srcHeight = srcH;
    fp.srcRotationDeg = srcRot;
    fp.clipRotationDeg = clip.rotationDeg;
    fp.flipH = clip.flipH;
    fp.flipV = clip.flipV;
    fp.hasCrop = clip.hasCrop;
    fp.crop = clip.crop;
    fp.canvas = plan.canvas;
    fp.filter = clip.filter;
    fp.adjustments = clip.adjustments;
    fp.mask = clip.mask;
    fp.chromaKey = clip.chromaKey;
    fp.blendMode = clip.blendMode;
    fp.opacity = static_cast<float>(clip.opacity);
    fp.transition = clip.transitionIn;
    if (clip.transitionIn.isEnabled() && localUs < clip.transitionIn.durationUs) {
        fp.transitionProgress = std::clamp(
            static_cast<float>(localUs) / static_cast<float>(clip.transitionIn.durationUs),
            0.0f, 1.0f);
    } else {
        fp.transitionProgress = 1.0f;
    }
    // Bind first active VFX effect covering this timeline timestamp.
    for (const auto& eff : plan.effects) {
        if (!eff.effectId.empty() && timelineUs >= eff.timelineStartUs && timelineUs <= eff.timelineEndUs) {
            fp.activeEffect = eff;
            fp.effectTimeSec = static_cast<float>(static_cast<double>(timelineUs - eff.timelineStartUs) / 1'000'000.0) *
                               static_cast<float>(std::max(0.1, eff.speed));
            break;
        }
    }
    fp.presentationTimeNs = timelineUs * 1000LL;
    fp.activeOverlays = collectActiveOverlays(plan, timelineUs);
    return fp;
}

}  // namespace

Status renderVideoTimeline(
    JNIEnv* env,
    const EditPlanSpec& plan,
    const std::string& outMp4Path,
    const std::function<bool()>& isCancelled,
    const std::function<void(float, const std::string&)>& onProgress,
    std::string& errorOut) {
    if (plan.clips.empty() || outMp4Path.empty()) {
        errorOut = "Invalid video render plan";
        return Status::InvalidPlan;
    }

    if (!plan.video.audioWavOverridePath.empty()) {
        errorOut = "Audio WAV override muxing deferred to Media3 fallback";
        return Status::Unsupported;
    }

    // Mode A: zero-reencode passthrough remux for clean H.264 single-clip trims.
    if (canUsePassthrough(plan)) {
        const auto& clip = plan.clips[0];
        const SourceSpec* src = findSource(plan, clip.sourceId);
        if (src) {
            int64_t off = 0, len = 0;
            const int fd = openSourceFd(src->uriString, src->fd, off, len);
            if (fd >= 0) {
                const Status pst = passthroughRemuxSingleSource(
                    fd,
                    off,
                    len,
                    clip.srcStartUs,
                    clip.srcEndUs,
                    true,
                    outMp4Path,
                    isCancelled,
                    [&onProgress](float f) {
                        if (onProgress) onProgress(f, "passthrough_remux");
                    },
                    errorOut);
                close(fd);
                if (pst == Status::Ok || pst == Status::Cancelled) {
                    return pst;
                }
            }
        }
        if (plan.video.mode == "FAST_REMUX") {
            errorOut = "Fast remux unavailable for requested edit plan";
            return Status::Unsupported;
        }
    }

    // Mode B: API 26+ GL re-encode via AMediaCodec_createInputSurface resolved dynamically for minSdk=24 safety.
    if (android_get_device_api_level() < 26) {
        errorOut = "Native GL re-encode requires Android API 26+";
        return Status::Unsupported;
    }
    auto createInputSurface = reinterpret_cast<CreateInputSurfaceFn>(
        dlsym(RTLD_DEFAULT, "AMediaCodec_createInputSurface"));
    auto signalEos = reinterpret_cast<SignalEndOfInputStreamFn>(
        dlsym(RTLD_DEFAULT, "AMediaCodec_signalEndOfInputStream"));
    if (!createInputSurface || !signalEos) {
        errorOut = "Missing API 26 MediaCodec surface symbols";
        return Status::Unsupported;
    }

    const int32_t outW = std::max(16, (plan.canvas.width / 2) * 2);
    const int32_t outH = std::max(16, (plan.canvas.height / 2) * 2);
    const int32_t fps = std::clamp(plan.video.fps, 12, 60);
    const int32_t bitrate = std::max(500'000, plan.video.bitrateBps);
    const char* videoMime = (plan.video.codec == "HEVC") ? "video/hevc" : "video/avc";

    AMediaCodec* encoder = !plan.video.codecName.empty()
        ? AMediaCodec_createCodecByName(plan.video.codecName.c_str())
        : AMediaCodec_createEncoderByType(videoMime);
    if (!encoder) {
        errorOut = std::string("Unable to create encoder for ") + videoMime;
        return Status::Unsupported;
    }

    AMediaFormat* encFmt = AMediaFormat_new();
    AMediaFormat_setString(encFmt, AMEDIAFORMAT_KEY_MIME, videoMime);
    AMediaFormat_setInt32(encFmt, AMEDIAFORMAT_KEY_WIDTH, outW);
    AMediaFormat_setInt32(encFmt, AMEDIAFORMAT_KEY_HEIGHT, outH);
    AMediaFormat_setInt32(encFmt, AMEDIAFORMAT_KEY_BIT_RATE, bitrate);
    AMediaFormat_setInt32(encFmt, AMEDIAFORMAT_KEY_FRAME_RATE, fps);
    AMediaFormat_setInt32(encFmt, AMEDIAFORMAT_KEY_I_FRAME_INTERVAL, 1);
    // COLOR_FormatSurface = 0x7F000789
    AMediaFormat_setInt32(encFmt, AMEDIAFORMAT_KEY_COLOR_FORMAT, 0x7F000789);

    if (AMediaCodec_configure(encoder, encFmt, nullptr, nullptr, AMEDIACODEC_CONFIGURE_FLAG_ENCODE) != AMEDIA_OK) {
        AMediaFormat_delete(encFmt);
        AMediaCodec_delete(encoder);
        errorOut = "Encoder configure failed";
        return Status::CodecError;
    }
    AMediaFormat_delete(encFmt);

    ANativeWindow* encoderSurface = nullptr;
    if (createInputSurface(encoder, &encoderSurface) != AMEDIA_OK || !encoderSurface) {
        AMediaCodec_delete(encoder);
        errorOut = "AMediaCodec_createInputSurface failed";
        return Status::CodecError;
    }
    if (AMediaCodec_start(encoder) != AMEDIA_OK) {
        ANativeWindow_release(encoderSurface);
        AMediaCodec_delete(encoder);
        errorOut = "Encoder start failed";
        return Status::CodecError;
    }

    FrameCompositor compositor;
    const Status glSt = compositor.initialize(encoderSurface, outW, outH, true, errorOut);
    if (glSt != Status::Ok) {
        ANativeWindow_release(encoderSurface);
        AMediaCodec_stop(encoder);
        AMediaCodec_delete(encoder);
        return glSt;
    }

    const GLuint oesTex = compositor.createExternalOesTexture();
    SurfaceTextureBridge stBridge;
    if (!stBridge.init(env, oesTex, errorOut)) {
        compositor.release();
        ANativeWindow_release(encoderSurface);
        AMediaCodec_stop(encoder);
        AMediaCodec_delete(encoder);
        return Status::GlError;
    }

    const std::string tmpPath = outMp4Path + ".tmp";
    std::remove(tmpPath.c_str());
    const int outFd = open(tmpPath.c_str(), O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (outFd < 0) {
        stBridge.release(env);
        compositor.release();
        ANativeWindow_release(encoderSurface);
        AMediaCodec_stop(encoder);
        AMediaCodec_delete(encoder);
        errorOut = "Failed to open output MP4";
        return Status::IoError;
    }
    AMediaMuxer* muxer = AMediaMuxer_new(outFd, AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4);
    close(outFd);
    if (!muxer) {
        std::remove(tmpPath.c_str());
        stBridge.release(env);
        compositor.release();
        ANativeWindow_release(encoderSurface);
        AMediaCodec_stop(encoder);
        AMediaCodec_delete(encoder);
        errorOut = "AMediaMuxer_new failed";
        return Status::CodecError;
    }

    bool muxerStarted = false;
    ssize_t muxVideoTrack = -1;
    int64_t timelineCursorUs = 0;
    const int64_t totalDurUs = std::max<int64_t>(1, plan.expectedDurationUs);
    Status failStatus = Status::CodecError;

    for (size_t ci = 0; ci < plan.clips.size(); ++ci) {
        if (isCancelled && isCancelled()) {
            errorOut = "Cancelled";
            failStatus = Status::Cancelled;
            break;
        }
        const auto& clip = plan.clips[ci];
        const SourceSpec* src = findSource(plan, clip.sourceId);
        if (!src) {
            errorOut = "Missing source for clip";
            failStatus = Status::InvalidPlan;
            break;
        }

        int64_t off = 0, len = 0;
        const int srcFd = openSourceFd(src->uriString, src->fd, off, len);
        if (srcFd < 0) {
            errorOut = "Cannot open source: " + src->uriString;
            failStatus = (src->uriString.rfind("content://", 0) == 0 && src->fd < 0)
                ? Status::Unsupported
                : Status::IoError;
            break;
        }

        std::vector<int64_t> syncPtsUs;
        if (clip.reversed) {
            std::string syncErr;
            const int syncFd = dup(srcFd);
            if (syncFd >= 0) {
                scanSyncSamplesFd(syncFd, off, len, syncPtsUs, syncErr);
                close(syncFd);
                lseek(srcFd, static_cast<off_t>(off), SEEK_SET);
            }
        }

        AMediaExtractor* extractor = AMediaExtractor_new();
        if (!extractor || AMediaExtractor_setDataSourceFd(extractor, srcFd, off, len) != AMEDIA_OK) {
            if (extractor) AMediaExtractor_delete(extractor);
            close(srcFd);
            errorOut = "Failed to open source extractor";
            break;
        }
        close(srcFd);

        int32_t videoTrack = -1;
        AMediaFormat* vFmt = nullptr;
        const char* mime = nullptr;
        const size_t trackCount = AMediaExtractor_getTrackCount(extractor);
        for (size_t i = 0; i < trackCount; ++i) {
            AMediaFormat* tf = AMediaExtractor_getTrackFormat(extractor, i);
            if (!tf) continue;
            const char* m = nullptr;
            if (AMediaFormat_getString(tf, AMEDIAFORMAT_KEY_MIME, &m) && m && std::strncmp(m, "video/", 6) == 0) {
                videoTrack = static_cast<int32_t>(i);
                vFmt = tf;
                mime = m;
                break;
            }
            AMediaFormat_delete(tf);
        }
        if (videoTrack < 0 || !vFmt || !mime) {
            if (vFmt) AMediaFormat_delete(vFmt);
            AMediaExtractor_delete(extractor);
            errorOut = "Source has no video track";
            break;
        }

        int32_t srcW = outW, srcH = outH, srcRot = 0;
        AMediaFormat_getInt32(vFmt, AMEDIAFORMAT_KEY_WIDTH, &srcW);
        AMediaFormat_getInt32(vFmt, AMEDIAFORMAT_KEY_HEIGHT, &srcH);
        AMediaFormat_getInt32(vFmt, "rotation-degrees", &srcRot);

        AMediaCodec* decoder = AMediaCodec_createDecoderByType(mime);
        if (!decoder ||
            AMediaCodec_configure(decoder, vFmt, stBridge.window, nullptr, 0) != AMEDIA_OK ||
            AMediaCodec_start(decoder) != AMEDIA_OK) {
            if (decoder) AMediaCodec_delete(decoder);
            AMediaFormat_delete(vFmt);
            AMediaExtractor_delete(extractor);
            errorOut = "Video decoder failed to start";
            break;
        }

        AMediaExtractor_selectTrack(extractor, static_cast<size_t>(videoTrack));
        const bool isFreezeHold = (clip.freezeAtSrcUs >= 0 && clip.freezeHoldUs > 0);
        const int64_t seekTargetUs = isFreezeHold ? clip.freezeAtSrcUs : clip.srcStartUs;
        if (seekTargetUs > 0) {
            AMediaExtractor_seekTo(extractor, seekTargetUs, AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC);
        }

        if (isFreezeHold) {
            bool inEos = false;
            bool outEos = false;
            bool haveFrozenFrame = false;
            float frozenMatrix[16]{};

            while (!outEos && !haveFrozenFrame) {
                if (isCancelled && isCancelled()) {
                    errorOut = "Cancelled";
                    failStatus = Status::Cancelled;
                    break;
                }
                if (!inEos) {
                    const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(decoder, 10000);
                    if (inIdx >= 0) {
                        size_t sz = 0;
                        uint8_t* buf = AMediaCodec_getInputBuffer(decoder, static_cast<size_t>(inIdx), &sz);
                        const ssize_t readSz = buf ? AMediaExtractor_readSampleData(extractor, buf, sz) : -1;
                        const int64_t pts = AMediaExtractor_getSampleTime(extractor);
                        if (readSz < 0 || pts > clip.freezeAtSrcUs + 500'000) {
                            AMediaCodec_queueInputBuffer(decoder, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                            inEos = true;
                        } else {
                            AMediaCodec_queueInputBuffer(decoder, static_cast<size_t>(inIdx), 0, static_cast<size_t>(readSz), static_cast<uint64_t>(std::max<int64_t>(0, pts)), 0);
                            AMediaExtractor_advance(extractor);
                        }
                    }
                }
                AMediaCodecBufferInfo info{};
                const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(decoder, &info, 10000);
                if (outIdx >= 0) {
                    if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outEos = true;
                    }
                    const bool targetReached = info.size > 0 && (info.presentationTimeUs >= clip.freezeAtSrcUs || outEos);
                    AMediaCodec_releaseOutputBuffer(decoder, static_cast<size_t>(outIdx), targetReached);
                    if (targetReached) {
                        haveFrozenFrame = stBridge.updateAndGetMatrix(env, frozenMatrix);
                    }
                }
            }

            if (haveFrozenFrame && errorOut.empty()) {
                const int64_t totalFreezeFrames = std::max<int64_t>(1, (clip.freezeHoldUs * fps) / 1'000'000LL);
                for (int64_t fi = 0; fi < totalFreezeFrames; ++fi) {
                    if (isCancelled && isCancelled()) {
                        errorOut = "Cancelled";
                        failStatus = Status::Cancelled;
                        break;
                    }
                    const int64_t localUs = (fi * clip.freezeHoldUs) / totalFreezeFrames;
                    const int64_t timelineUs = timelineCursorUs + localUs;
                    FrameDrawParams fp = buildFrameParams(plan, clip, srcW, srcH, srcRot, localUs, timelineUs);
                    compositor.drawFrame(oesTex, frozenMatrix, fp, errorOut);
                    if (!errorOut.empty()) break;
                    compositor.setPresentationTimeNs(fp.presentationTimeNs);
                    compositor.swapBuffers();
                    drainEncoder(encoder, muxer, muxerStarted, muxVideoTrack, false);
                    if (onProgress) {
                        onProgress(std::clamp(static_cast<float>(timelineUs) / static_cast<float>(totalDurUs), 0.0f, 0.99f), "gl_freeze");
                    }
                }
            }
        } else if (clip.reversed) {
            constexpr size_t kMaxReverseFrames = 300;
            std::vector<int64_t> framePts;
            bool inEos = false;
            bool outEos = false;
            bool limitExceeded = false;

            while (!outEos) {
                if (isCancelled && isCancelled()) {
                    errorOut = "Cancelled";
                    failStatus = Status::Cancelled;
                    break;
                }
                if (!inEos) {
                    const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(decoder, 10000);
                    if (inIdx >= 0) {
                        size_t sz = 0;
                        uint8_t* buf = AMediaCodec_getInputBuffer(decoder, static_cast<size_t>(inIdx), &sz);
                        const ssize_t readSz = buf ? AMediaExtractor_readSampleData(extractor, buf, sz) : -1;
                        const int64_t pts = AMediaExtractor_getSampleTime(extractor);
                        if (readSz < 0 || pts > clip.srcEndUs) {
                            AMediaCodec_queueInputBuffer(decoder, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                            inEos = true;
                        } else {
                            AMediaCodec_queueInputBuffer(decoder, static_cast<size_t>(inIdx), 0, static_cast<size_t>(readSz), static_cast<uint64_t>(std::max<int64_t>(0, pts)), 0);
                            AMediaExtractor_advance(extractor);
                        }
                    }
                }
                AMediaCodecBufferInfo info{};
                const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(decoder, &info, 10000);
                if (outIdx >= 0) {
                    if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outEos = true;
                    }
                    if (info.size > 0 && info.presentationTimeUs >= clip.srcStartUs && info.presentationTimeUs <= clip.srcEndUs) {
                        framePts.push_back(info.presentationTimeUs);
                        if (framePts.size() > kMaxReverseFrames) {
                            limitExceeded = true;
                            outEos = true;
                        }
                    }
                    AMediaCodec_releaseOutputBuffer(decoder, static_cast<size_t>(outIdx), false);
                }
            }

            if (errorOut.empty() && limitExceeded) {
                errorOut = "Reverse clip exceeds 300-frame native cache limit";
                failStatus = Status::Unsupported;
            } else if (errorOut.empty() && !framePts.empty()) {
                for (size_t ri = framePts.size(); ri > 0; --ri) {
                    if (isCancelled && isCancelled()) {
                        errorOut = "Cancelled";
                        failStatus = Status::Cancelled;
                        break;
                    }
                    const int64_t targetPts = framePts[ri - 1];
                    int64_t seekPts = clip.srcStartUs;
                    if (!syncPtsUs.empty()) {
                        auto it = std::upper_bound(syncPtsUs.begin(), syncPtsUs.end(), targetPts);
                        if (it != syncPtsUs.begin()) {
                            seekPts = *(--it);
                        }
                    }
                    AMediaCodec_flush(decoder);
                    AMediaExtractor_seekTo(extractor, seekPts, AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC);

                    bool fInEos = false;
                    bool fOutEos = false;
                    bool renderedFrame = false;
                    while (!fOutEos && !renderedFrame) {
                        if (!fInEos) {
                            const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(decoder, 10000);
                            if (inIdx >= 0) {
                                size_t sz = 0;
                                uint8_t* buf = AMediaCodec_getInputBuffer(decoder, static_cast<size_t>(inIdx), &sz);
                                const ssize_t readSz = buf ? AMediaExtractor_readSampleData(extractor, buf, sz) : -1;
                                const int64_t pts = AMediaExtractor_getSampleTime(extractor);
                                if (readSz < 0 || pts > targetPts + 200'000) {
                                    AMediaCodec_queueInputBuffer(decoder, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                                    fInEos = true;
                                } else {
                                    AMediaCodec_queueInputBuffer(decoder, static_cast<size_t>(inIdx), 0, static_cast<size_t>(readSz), static_cast<uint64_t>(std::max<int64_t>(0, pts)), 0);
                                    AMediaExtractor_advance(extractor);
                                }
                            }
                        }
                        AMediaCodecBufferInfo info{};
                        const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(decoder, &info, 10000);
                        if (outIdx >= 0) {
                            if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) {
                                fOutEos = true;
                            }
                            const bool match = info.size > 0 && info.presentationTimeUs >= targetPts;
                            AMediaCodec_releaseOutputBuffer(decoder, static_cast<size_t>(outIdx), match);
                            if (match) {
                                renderedFrame = true;
                                float stMatrix[16];
                                if (stBridge.updateAndGetMatrix(env, stMatrix)) {
                                    const int64_t revSrcOffset = std::max<int64_t>(0, clip.srcEndUs - targetPts);
                                    const int64_t localUs = sourceOffsetUsToTimelineUs(clip, revSrcOffset);
                                    const int64_t timelineUs = timelineCursorUs + localUs;
                                    FrameDrawParams fp = buildFrameParams(plan, clip, srcW, srcH, srcRot, localUs, timelineUs);
                                    compositor.drawFrame(oesTex, stMatrix, fp, errorOut);
                                    if (errorOut.empty()) {
                                        compositor.setPresentationTimeNs(fp.presentationTimeNs);
                                        compositor.swapBuffers();
                                        drainEncoder(encoder, muxer, muxerStarted, muxVideoTrack, false);
                                        if (onProgress) {
                                            onProgress(std::clamp(static_cast<float>(timelineUs) / static_cast<float>(totalDurUs), 0.0f, 0.99f), "gl_reverse");
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!errorOut.empty()) break;
                }
            }
        } else {
            bool inEos = false;
            bool outEos = false;

            while (!outEos) {
                if (isCancelled && isCancelled()) {
                    errorOut = "Cancelled";
                    failStatus = Status::Cancelled;
                    break;
                }
                if (!inEos) {
                    const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(decoder, 10000);
                    if (inIdx >= 0) {
                        size_t sz = 0;
                        uint8_t* buf = AMediaCodec_getInputBuffer(decoder, static_cast<size_t>(inIdx), &sz);
                        const ssize_t readSz = buf ? AMediaExtractor_readSampleData(extractor, buf, sz) : -1;
                        const int64_t pts = AMediaExtractor_getSampleTime(extractor);
                        if (readSz < 0 || pts > clip.srcEndUs) {
                            AMediaCodec_queueInputBuffer(decoder, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                            inEos = true;
                        } else {
                            AMediaCodec_queueInputBuffer(decoder, static_cast<size_t>(inIdx), 0, static_cast<size_t>(readSz), static_cast<uint64_t>(std::max<int64_t>(0, pts)), 0);
                            AMediaExtractor_advance(extractor);
                        }
                    }
                }

                AMediaCodecBufferInfo info{};
                const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(decoder, &info, 10000);
                if (outIdx >= 0) {
                    if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outEos = true;
                    }
                    const bool render = info.size > 0 && info.presentationTimeUs >= clip.srcStartUs && info.presentationTimeUs <= clip.srcEndUs;
                    AMediaCodec_releaseOutputBuffer(decoder, static_cast<size_t>(outIdx), render);
                    if (render) {
                        float stMatrix[16];
                        if (stBridge.updateAndGetMatrix(env, stMatrix)) {
                            const int64_t srcOffset = std::max<int64_t>(0, info.presentationTimeUs - clip.srcStartUs);
                            const int64_t localUs = sourceOffsetUsToTimelineUs(clip, srcOffset);
                            const int64_t timelineUs = timelineCursorUs + localUs;

                            FrameDrawParams fp = buildFrameParams(plan, clip, srcW, srcH, srcRot, localUs, timelineUs);
                            compositor.drawFrame(oesTex, stMatrix, fp, errorOut);
                            compositor.setPresentationTimeNs(fp.presentationTimeNs);
                            compositor.swapBuffers();
                            drainEncoder(encoder, muxer, muxerStarted, muxVideoTrack, false);

                            if (onProgress) {
                                onProgress(std::clamp(static_cast<float>(timelineUs) / static_cast<float>(totalDurUs), 0.0f, 0.99f), "gl_encode");
                            }
                        }
                    }
                }
            }
        }

        timelineCursorUs += clipTimelineDurationUs(clip);

        AMediaCodec_stop(decoder);
        AMediaCodec_delete(decoder);
        AMediaFormat_delete(vFmt);
        AMediaExtractor_delete(extractor);

        if (!errorOut.empty()) break;
    }

    if (errorOut.empty()) {
        signalEos(encoder);
        drainEncoder(encoder, muxer, muxerStarted, muxVideoTrack, true);
    }

    stBridge.release(env);
    compositor.release();
    AMediaCodec_stop(encoder);
    AMediaCodec_delete(encoder);
    ANativeWindow_release(encoderSurface);

    if (muxerStarted) {
        AMediaMuxer_stop(muxer);
    }
    AMediaMuxer_delete(muxer);

    if (!errorOut.empty() || !muxerStarted) {
        std::remove(tmpPath.c_str());
        if (errorOut == "Cancelled") return Status::Cancelled;
        if (errorOut.empty()) errorOut = "Encoder produced no frames";
        return failStatus;
    }

    if (!atomicRenameFile(tmpPath, outMp4Path)) {
        std::remove(tmpPath.c_str());
        errorOut = "Failed to finalize output MP4";
        return Status::IoError;
    }
    if (onProgress) onProgress(1.0f, "done");
    return Status::Ok;
}

}  // namespace nexo::edit
