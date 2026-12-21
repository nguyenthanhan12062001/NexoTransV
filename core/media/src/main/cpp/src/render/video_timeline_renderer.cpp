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
#include <cctype>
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

bool isImageMime(const std::string& mime) {
    if (mime.size() < 6) return false;
    const char* prefix = "image/";
    for (size_t i = 0; i < 6; ++i) {
        if (std::tolower(static_cast<unsigned char>(mime[i])) != prefix[i]) {
            return false;
        }
    }
    return true;
}

bool probeSourceVideoFormat(
    int fd,
    int64_t offset,
    int64_t length,
    int32_t& outWidth,
    int32_t& outHeight,
    int32_t& outFps) {
    outWidth = 0;
    outHeight = 0;
    outFps = 0;
    AMediaExtractor* ex = AMediaExtractor_new();
    if (!ex) return false;
    const media_status_t st = (length > 0)
        ? AMediaExtractor_setDataSourceFd(ex, fd, offset, length)
        : AMediaExtractor_setDataSourceFd(ex, fd, offset, 0x7FFFFFFFFFFFFFFLL);
    bool found = false;
    if (st == AMEDIA_OK) {
        const size_t trackCount = AMediaExtractor_getTrackCount(ex);
        for (size_t i = 0; i < trackCount; ++i) {
            AMediaFormat* fmt = AMediaExtractor_getTrackFormat(ex, i);
            const char* mime = nullptr;
            if (fmt && AMediaFormat_getString(fmt, AMEDIAFORMAT_KEY_MIME, &mime) &&
                mime && std::strncmp(mime, "video/", 6) == 0) {
                AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_WIDTH, &outWidth);
                AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_HEIGHT, &outHeight);
                AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_FRAME_RATE, &outFps);
                found = true;
                AMediaFormat_delete(fmt);
                break;
            }
            if (fmt) AMediaFormat_delete(fmt);
        }
    }
    AMediaExtractor_delete(ex);
    return found;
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
    jmethodID setDefaultBufferSizeMethod = nullptr;
    jmethodID releaseMethod = nullptr;
    jmethodID lockCanvasMethod = nullptr;
    jmethodID unlockCanvasMethod = nullptr;
    jmethodID surfaceReleaseMethod = nullptr;
    jfloatArray matrixArray = nullptr;

    bool init(JNIEnv* env, GLuint oesTexId, std::string& errorOut) {
        jclass stClass = env->FindClass("android/graphics/SurfaceTexture");
        jclass sClass = env->FindClass("android/view/Surface");
        if (!stClass || !sClass) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (stClass) env->DeleteLocalRef(stClass);
            if (sClass) env->DeleteLocalRef(sClass);
            errorOut = "Failed to find SurfaceTexture/Surface classes";
            return false;
        }
        jmethodID stCtor = env->GetMethodID(stClass, "<init>", "(I)V");
        updateTexImage = env->GetMethodID(stClass, "updateTexImage", "()V");
        getTransformMatrix = env->GetMethodID(stClass, "getTransformMatrix", "([F)V");
        setDefaultBufferSizeMethod = env->GetMethodID(stClass, "setDefaultBufferSize", "(II)V");
        releaseMethod = env->GetMethodID(stClass, "release", "()V");
        jmethodID sCtor = env->GetMethodID(sClass, "<init>", "(Landroid/graphics/SurfaceTexture;)V");
        lockCanvasMethod = env->GetMethodID(sClass, "lockCanvas", "(Landroid/graphics/Rect;)Landroid/graphics/Canvas;");
        unlockCanvasMethod = env->GetMethodID(sClass, "unlockCanvasAndPost", "(Landroid/graphics/Canvas;)V");
        surfaceReleaseMethod = env->GetMethodID(sClass, "release", "()V");
        if (!stCtor || !updateTexImage || !getTransformMatrix || !setDefaultBufferSizeMethod ||
            !releaseMethod || !sCtor || !lockCanvasMethod || !unlockCanvasMethod ||
            !surfaceReleaseMethod) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->DeleteLocalRef(stClass);
            env->DeleteLocalRef(sClass);
            errorOut = "Failed to resolve SurfaceTexture/Surface JNI methods";
            return false;
        }

        jobject localSt = env->NewObject(stClass, stCtor, static_cast<jint>(oesTexId));
        env->DeleteLocalRef(stClass);
        if (!localSt || env->ExceptionCheck()) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (localSt) env->DeleteLocalRef(localSt);
            env->DeleteLocalRef(sClass);
            errorOut = "Failed to create SurfaceTexture";
            return false;
        }
        globalObj = env->NewGlobalRef(localSt);
        env->DeleteLocalRef(localSt);

        jobject localSurface = env->NewObject(sClass, sCtor, globalObj);
        env->DeleteLocalRef(sClass);
        if (!localSurface || env->ExceptionCheck()) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (localSurface) env->DeleteLocalRef(localSurface);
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

    bool renderBitmapFrame(
        JNIEnv* env,
        jobject bitmap,
        int32_t width,
        int32_t height,
        float outMatrix[16],
        std::string& errorOut) {
        if (!env || !globalObj || !surfaceObj || !bitmap || width <= 0 || height <= 0) {
            errorOut = "Invalid SurfaceTextureBridge state for bitmap upload";
            return false;
        }
        env->CallVoidMethod(
            globalObj,
            setDefaultBufferSizeMethod,
            static_cast<jint>(width),
            static_cast<jint>(height));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            errorOut = "SurfaceTexture.setDefaultBufferSize failed";
            return false;
        }
        jobject canvas = env->CallObjectMethod(surfaceObj, lockCanvasMethod, nullptr);
        if (!canvas || env->ExceptionCheck()) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (canvas) env->DeleteLocalRef(canvas);
            errorOut = "Surface.lockCanvas failed for image clip";
            return false;
        }
        jclass canvasCls = env->FindClass("android/graphics/Canvas");
        jmethodID drawBitmap = canvasCls
            ? env->GetMethodID(canvasCls, "drawBitmap", "(Landroid/graphics/Bitmap;FFLandroid/graphics/Paint;)V")
            : nullptr;
        bool drew = false;
        if (drawBitmap) {
            env->CallVoidMethod(canvas, drawBitmap, bitmap, 0.0f, 0.0f, nullptr);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
            } else {
                drew = true;
            }
        } else if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        if (canvasCls) env->DeleteLocalRef(canvasCls);
        env->CallVoidMethod(surfaceObj, unlockCanvasMethod, canvas);
        env->DeleteLocalRef(canvas);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            errorOut = "Surface.unlockCanvasAndPost failed for image clip";
            return false;
        }
        if (!drew) {
            errorOut = "Canvas.drawBitmap failed for image clip";
            return false;
        }
        if (!updateAndGetMatrix(env, outMatrix)) {
            errorOut = "SurfaceTexture.updateTexImage failed for image clip";
            return false;
        }
        return true;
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
        const bool isAdj = (ov.kind == "ADJUSTMENT");
        const bool isPip = (ov.kind == "PIP_VIDEO");
        if (!isAdj && !isPip) {
            if (ov.bitmapPath.empty() || ov.bitmapWidth <= 0 || ov.bitmapHeight <= 0) continue;
        }
        if (isPip && ov.sourceId.empty()) continue;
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
            item.kind = ov.kind.empty() ? "TEXT" : ov.kind;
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
            item.mask = ov.mask;
            item.chromaKey = ov.chromaKey;
            item.adjustments = ov.adjustments;
            item.hasAdjustments = !ov.adjustments.isIdentity();
            item.zIndex = ov.zIndex;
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
    int64_t timelineUs,
    float transitionProgress) {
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
    const ClipVisualTransform clipTf = evalClipVisualTransform(
        clip, localUs, std::max<int64_t>(1, clipTimelineDurationUs(clip)));
    fp.posX = clipTf.posX;
    fp.posY = clipTf.posY;
    fp.scaleX = clipTf.scaleX;
    fp.scaleY = clipTf.scaleY;
    fp.transformRotationDeg = clipTf.rotationDeg;
    fp.opacity = clipTf.opacity;
    fp.transition = clip.transitionIn;
    fp.transitionProgress = std::clamp(transitionProgress, 0.0f, 1.0f);
    fp.activeEffects = collectActiveEffects(plan, clip.id, timelineUs);
    fp.presentationTimeNs = timelineUs * 1000LL;
    fp.activeOverlays = collectActiveOverlays(plan, timelineUs);
    return fp;
}

class ClipSession {
public:
    GLuint oesTex = 0;
    SurfaceTextureBridge* bridge = nullptr;
    int32_t srcW = 0;
    int32_t srcH = 0;
    int32_t srcRot = 0;
    float lastMatrix[16]{};
    int64_t lastLocalUs = 0;
    bool hasFrame = false;
    bool finished = false;

    bool isOpen() const { return open_; }

    bool open(
        JNIEnv* env,
        const EditPlanSpec& plan,
        const ClipSpec& clip,
        int32_t outW,
        int32_t outH,
        int32_t fps,
        const std::function<bool()>& isCancelled,
        Status& failStatus,
        std::string& errorOut) {
        close();
        clip_ = clip;
        fps_ = fps;
        env_ = env;
        isCancelled_ = isCancelled;
        lastLocalUs = 0;
        hasFrame = false;
        finished = false;
        freezeIdx_ = 0;
        totalFreezeFrames_ = 0;
        revNextIndex_ = 0;
        inEos_ = false;
        outEos_ = false;

        const SourceSpec* src = findSource(plan, clip.sourceId);
        if (!src) {
            errorOut = "Missing source for clip";
            failStatus = Status::InvalidPlan;
            return false;
        }

        int64_t off = 0, len = 0;
        const int srcFd = openSourceFd(src->uriString, src->fd, off, len);
        if (srcFd < 0) {
            errorOut = "Cannot open source: " + src->uriString;
            failStatus = (src->uriString.rfind("content://", 0) == 0 && src->fd < 0)
                ? Status::Unsupported
                : Status::IoError;
            return false;
        }

        if (isImageMime(src->mimeType)) {
            if (off > 0) {
                lseek(srcFd, static_cast<off_t>(off), SEEK_SET);
            }
            const bool loaded = openStaticImageFromFd(srcFd, off, failStatus, errorOut);
            if (!loaded) {
                close();
            }
            return loaded;
        }

        if (clip.reversed) {
            std::string syncErr;
            const int syncFd = dup(srcFd);
            if (syncFd >= 0) {
                scanSyncSamplesFd(syncFd, off, len, syncPtsUs_, syncErr);
                ::close(syncFd);
                lseek(srcFd, static_cast<off_t>(off), SEEK_SET);
            }
        }

        extractor_ = AMediaExtractor_new();
        if (!extractor_ || AMediaExtractor_setDataSourceFd(extractor_, srcFd, off, len) != AMEDIA_OK) {
            ::close(srcFd);
            close();
            errorOut = "Failed to open source extractor";
            failStatus = Status::IoError;
            return false;
        }
        ::close(srcFd);

        int32_t videoTrack = -1;
        const char* mime = nullptr;
        const size_t trackCount = AMediaExtractor_getTrackCount(extractor_);
        for (size_t i = 0; i < trackCount; ++i) {
            AMediaFormat* tf = AMediaExtractor_getTrackFormat(extractor_, i);
            if (!tf) continue;
            const char* m = nullptr;
            if (AMediaFormat_getString(tf, AMEDIAFORMAT_KEY_MIME, &m) && m && std::strncmp(m, "video/", 6) == 0) {
                videoTrack = static_cast<int32_t>(i);
                vFmt_ = tf;
                mime = m;
                break;
            }
            AMediaFormat_delete(tf);
        }
        if (videoTrack < 0 || !vFmt_ || !mime) {
            close();
            errorOut = "Source has no video track";
            failStatus = Status::InvalidPlan;
            return false;
        }

        srcW = outW;
        srcH = outH;
        srcRot = 0;
        AMediaFormat_getInt32(vFmt_, AMEDIAFORMAT_KEY_WIDTH, &srcW);
        AMediaFormat_getInt32(vFmt_, AMEDIAFORMAT_KEY_HEIGHT, &srcH);
        AMediaFormat_getInt32(vFmt_, "rotation-degrees", &srcRot);

        decoder_ = AMediaCodec_createDecoderByType(mime);
        if (!decoder_ ||
            AMediaCodec_configure(decoder_, vFmt_, bridge->window, nullptr, 0) != AMEDIA_OK ||
            AMediaCodec_start(decoder_) != AMEDIA_OK) {
            close();
            errorOut = "Video decoder failed to start";
            failStatus = Status::CodecError;
            return false;
        }

        AMediaExtractor_selectTrack(extractor_, static_cast<size_t>(videoTrack));
        isFreezeHold_ = (clip.freezeAtSrcUs >= 0 && clip.freezeHoldUs > 0);
        const int64_t seekTargetUs = isFreezeHold_ ? clip.freezeAtSrcUs : clip.srcStartUs;
        if (seekTargetUs > 0) {
            AMediaExtractor_seekTo(extractor_, seekTargetUs, AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC);
        }
        open_ = true;

        if (isFreezeHold_) {
            bool fInEos = false;
            bool fOutEos = false;
            bool grabbed = false;
            while (!fOutEos && !grabbed) {
                if (isCancelled_ && isCancelled_()) {
                    errorOut = "Cancelled";
                    failStatus = Status::Cancelled;
                    close();
                    return false;
                }
                if (!fInEos) {
                    const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(decoder_, 10000);
                    if (inIdx >= 0) {
                        size_t sz = 0;
                        uint8_t* buf = AMediaCodec_getInputBuffer(decoder_, static_cast<size_t>(inIdx), &sz);
                        const ssize_t readSz = buf ? AMediaExtractor_readSampleData(extractor_, buf, sz) : -1;
                        const int64_t pts = AMediaExtractor_getSampleTime(extractor_);
                        if (readSz < 0 || pts > clip_.freezeAtSrcUs + 500'000) {
                            AMediaCodec_queueInputBuffer(decoder_, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                            fInEos = true;
                        } else {
                            AMediaCodec_queueInputBuffer(decoder_, static_cast<size_t>(inIdx), 0, static_cast<size_t>(readSz), static_cast<uint64_t>(std::max<int64_t>(0, pts)), 0);
                            AMediaExtractor_advance(extractor_);
                        }
                    }
                }
                AMediaCodecBufferInfo info{};
                const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(decoder_, &info, 10000);
                if (outIdx >= 0) {
                    if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) fOutEos = true;
                    const bool targetReached = info.size > 0 && (info.presentationTimeUs >= clip_.freezeAtSrcUs || fOutEos);
                    AMediaCodec_releaseOutputBuffer(decoder_, static_cast<size_t>(outIdx), targetReached);
                    if (targetReached) {
                        grabbed = bridge->updateAndGetMatrix(env_, lastMatrix);
                    }
                }
            }
            // Frozen frame is now latched on oesTex; free hardware codec slot immediately.
            releaseMedia();
            hasFrame = grabbed;
            totalFreezeFrames_ = std::max<int64_t>(1, (clip_.freezeHoldUs * fps_) / 1'000'000LL);
            finished = !grabbed;
        } else if (clip.reversed) {
            constexpr size_t kMaxReverseFrames = 300;
            bool limitExceeded = false;
            while (!outEos_) {
                if (isCancelled_ && isCancelled_()) {
                    errorOut = "Cancelled";
                    failStatus = Status::Cancelled;
                    close();
                    return false;
                }
                if (!inEos_) {
                    const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(decoder_, 10000);
                    if (inIdx >= 0) {
                        size_t sz = 0;
                        uint8_t* buf = AMediaCodec_getInputBuffer(decoder_, static_cast<size_t>(inIdx), &sz);
                        const ssize_t readSz = buf ? AMediaExtractor_readSampleData(extractor_, buf, sz) : -1;
                        const int64_t pts = AMediaExtractor_getSampleTime(extractor_);
                        if (readSz < 0 || pts > clip_.srcEndUs) {
                            AMediaCodec_queueInputBuffer(decoder_, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                            inEos_ = true;
                        } else {
                            AMediaCodec_queueInputBuffer(decoder_, static_cast<size_t>(inIdx), 0, static_cast<size_t>(readSz), static_cast<uint64_t>(std::max<int64_t>(0, pts)), 0);
                            AMediaExtractor_advance(extractor_);
                        }
                    }
                }
                AMediaCodecBufferInfo info{};
                const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(decoder_, &info, 10000);
                if (outIdx >= 0) {
                    if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) outEos_ = true;
                    if (info.size > 0 && info.presentationTimeUs >= clip_.srcStartUs && info.presentationTimeUs <= clip_.srcEndUs) {
                        revPts_.push_back(info.presentationTimeUs);
                        if (revPts_.size() > kMaxReverseFrames) {
                            limitExceeded = true;
                            outEos_ = true;
                        }
                    }
                    AMediaCodec_releaseOutputBuffer(decoder_, static_cast<size_t>(outIdx), false);
                }
            }
            if (limitExceeded) {
                errorOut = "Reverse clip exceeds 300-frame native cache limit";
                failStatus = Status::Unsupported;
                close();
                return false;
            }
            revNextIndex_ = revPts_.size();
            finished = revPts_.empty();
        }
        return true;
    }

    bool nextFrame(int64_t& outLocalUs, Status& failStatus, std::string& errorOut) {
        if (!open_ || finished) return false;
        if (isCancelled_ && isCancelled_()) {
            errorOut = "Cancelled";
            failStatus = Status::Cancelled;
            finished = true;
            return false;
        }
        if (isFreezeHold_) {
            if (!hasFrame || freezeIdx_ >= totalFreezeFrames_) {
                finished = true;
                return false;
            }
            lastLocalUs = (freezeIdx_ * clip_.freezeHoldUs) / totalFreezeFrames_;
            outLocalUs = lastLocalUs;
            ++freezeIdx_;
            if (freezeIdx_ >= totalFreezeFrames_) finished = true;
            return true;
        }
        if (isStaticImage_) {
            if (!hasFrame || staticIdx_ >= totalStaticFrames_) {
                finished = true;
                return false;
            }
            const int64_t clipDurUs = std::max<int64_t>(1, clipTimelineDurationUs(clip_));
            lastLocalUs = (staticIdx_ * clipDurUs) / totalStaticFrames_;
            outLocalUs = lastLocalUs;
            ++staticIdx_;
            if (staticIdx_ >= totalStaticFrames_) finished = true;
            return true;
        }
        if (clip_.reversed) {
            if (revNextIndex_ == 0) {
                finished = true;
                return false;
            }
            const int64_t targetPts = revPts_[--revNextIndex_];
            int64_t seekPts = clip_.srcStartUs;
            if (!syncPtsUs_.empty()) {
                auto it = std::upper_bound(syncPtsUs_.begin(), syncPtsUs_.end(), targetPts);
                if (it != syncPtsUs_.begin()) seekPts = *(--it);
            }
            AMediaCodec_flush(decoder_);
            AMediaExtractor_seekTo(extractor_, seekPts, AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC);
            bool fInEos = false;
            bool fOutEos = false;
            bool rendered = false;
            while (!fOutEos && !rendered) {
                if (isCancelled_ && isCancelled_()) {
                    errorOut = "Cancelled";
                    failStatus = Status::Cancelled;
                    finished = true;
                    return false;
                }
                if (!fInEos) {
                    const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(decoder_, 10000);
                    if (inIdx >= 0) {
                        size_t sz = 0;
                        uint8_t* buf = AMediaCodec_getInputBuffer(decoder_, static_cast<size_t>(inIdx), &sz);
                        const ssize_t readSz = buf ? AMediaExtractor_readSampleData(extractor_, buf, sz) : -1;
                        const int64_t pts = AMediaExtractor_getSampleTime(extractor_);
                        if (readSz < 0 || pts > targetPts + 200'000) {
                            AMediaCodec_queueInputBuffer(decoder_, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                            fInEos = true;
                        } else {
                            AMediaCodec_queueInputBuffer(decoder_, static_cast<size_t>(inIdx), 0, static_cast<size_t>(readSz), static_cast<uint64_t>(std::max<int64_t>(0, pts)), 0);
                            AMediaExtractor_advance(extractor_);
                        }
                    }
                }
                AMediaCodecBufferInfo info{};
                const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(decoder_, &info, 10000);
                if (outIdx >= 0) {
                    if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) fOutEos = true;
                    const bool match = info.size > 0 && info.presentationTimeUs >= targetPts;
                    AMediaCodec_releaseOutputBuffer(decoder_, static_cast<size_t>(outIdx), match);
                    if (match && bridge->updateAndGetMatrix(env_, lastMatrix)) {
                        rendered = true;
                        hasFrame = true;
                        const int64_t revSrcOffset = std::max<int64_t>(0, clip_.srcEndUs - targetPts);
                        lastLocalUs = sourceOffsetUsToTimelineUs(clip_, revSrcOffset);
                        outLocalUs = lastLocalUs;
                    }
                }
            }
            if (revNextIndex_ == 0) finished = true;
            return rendered;
        }

        // Forward clip decoding
        while (!outEos_) {
            if (isCancelled_ && isCancelled_()) {
                errorOut = "Cancelled";
                failStatus = Status::Cancelled;
                finished = true;
                return false;
            }
            if (!inEos_) {
                const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(decoder_, 10000);
                if (inIdx >= 0) {
                    size_t sz = 0;
                    uint8_t* buf = AMediaCodec_getInputBuffer(decoder_, static_cast<size_t>(inIdx), &sz);
                    const ssize_t readSz = buf ? AMediaExtractor_readSampleData(extractor_, buf, sz) : -1;
                    const int64_t pts = AMediaExtractor_getSampleTime(extractor_);
                    if (readSz < 0 || pts > clip_.srcEndUs) {
                        AMediaCodec_queueInputBuffer(decoder_, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                        inEos_ = true;
                    } else {
                        AMediaCodec_queueInputBuffer(decoder_, static_cast<size_t>(inIdx), 0, static_cast<size_t>(readSz), static_cast<uint64_t>(std::max<int64_t>(0, pts)), 0);
                        AMediaExtractor_advance(extractor_);
                    }
                }
            }
            AMediaCodecBufferInfo info{};
            const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(decoder_, &info, 10000);
            if (outIdx >= 0) {
                if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) outEos_ = true;
                const bool render = info.size > 0 && info.presentationTimeUs >= clip_.srcStartUs && info.presentationTimeUs <= clip_.srcEndUs;
                AMediaCodec_releaseOutputBuffer(decoder_, static_cast<size_t>(outIdx), render);
                if (render && bridge->updateAndGetMatrix(env_, lastMatrix)) {
                    hasFrame = true;
                    const int64_t srcOffset = std::max<int64_t>(0, info.presentationTimeUs - clip_.srcStartUs);
                    lastLocalUs = sourceOffsetUsToTimelineUs(clip_, srcOffset);
                    outLocalUs = lastLocalUs;
                    return true;
                }
            }
        }
        finished = true;
        return false;
    }

    void advanceToOrPast(int64_t targetLocalUs, Status& failStatus, std::string& errorOut) {
        if (!open_ || finished) return;
        if (isFreezeHold_ || isStaticImage_) {
            lastLocalUs = targetLocalUs;
            return;
        }
        while (!finished && (!hasFrame || lastLocalUs < targetLocalUs)) {
            int64_t nextUs = 0;
            if (!nextFrame(nextUs, failStatus, errorOut)) break;
        }
    }

    void close() {
        releaseMedia();
        revPts_.clear();
        syncPtsUs_.clear();
        open_ = false;
        isFreezeHold_ = false;
        isStaticImage_ = false;
        staticIdx_ = 0;
        totalStaticFrames_ = 0;
        hasFrame = false;
        finished = false;
    }

private:
    bool openStaticImageFromFd(
        int srcFd,
        int64_t off,
        Status& failStatus,
        std::string& errorOut) {
        if (!env_ || !bridge) {
            ::close(srcFd);
            failStatus = Status::GlError;
            errorOut = "Missing JNIEnv or SurfaceTextureBridge for image clip";
            return false;
        }

        jclass pfdCls = env_->FindClass("android/os/ParcelFileDescriptor");
        jclass bfCls = env_->FindClass("android/graphics/BitmapFactory");
        jclass optsCls = env_->FindClass("android/graphics/BitmapFactory$Options");
        jclass bmpCls = env_->FindClass("android/graphics/Bitmap");
        jclass matCls = env_->FindClass("android/graphics/Matrix");
        jclass exifCls = env_->FindClass("android/media/ExifInterface");
        if (!pfdCls || !bfCls || !optsCls || !bmpCls || !matCls) {
            if (env_->ExceptionCheck()) env_->ExceptionClear();
            if (pfdCls) env_->DeleteLocalRef(pfdCls);
            if (bfCls) env_->DeleteLocalRef(bfCls);
            if (optsCls) env_->DeleteLocalRef(optsCls);
            if (bmpCls) env_->DeleteLocalRef(bmpCls);
            if (matCls) env_->DeleteLocalRef(matCls);
            if (exifCls) env_->DeleteLocalRef(exifCls);
            ::close(srcFd);
            failStatus = Status::Unsupported;
            errorOut = "Missing Android Bitmap/PFD classes for image clip";
            return false;
        }

        jmethodID adoptFd = env_->GetStaticMethodID(pfdCls, "adoptFd", "(I)Landroid/os/ParcelFileDescriptor;");
        jmethodID getFileDesc = env_->GetMethodID(pfdCls, "getFileDescriptor", "()Ljava/io/FileDescriptor;");
        jmethodID closePfd = env_->GetMethodID(pfdCls, "close", "()V");
        jobject pfd = adoptFd ? env_->CallStaticObjectMethod(pfdCls, adoptFd, static_cast<jint>(srcFd)) : nullptr;
        if (!pfd || env_->ExceptionCheck()) {
            if (env_->ExceptionCheck()) env_->ExceptionClear();
            if (pfd) env_->DeleteLocalRef(pfd);
            ::close(srcFd);
            env_->DeleteLocalRef(pfdCls);
            env_->DeleteLocalRef(bfCls);
            env_->DeleteLocalRef(optsCls);
            env_->DeleteLocalRef(bmpCls);
            env_->DeleteLocalRef(matCls);
            if (exifCls) env_->DeleteLocalRef(exifCls);
            failStatus = Status::IoError;
            errorOut = "ParcelFileDescriptor.adoptFd failed for image clip";
            return false;
        }

        auto releasePfd = [&]() {
            if (pfd && closePfd) {
                env_->CallVoidMethod(pfd, closePfd);
                if (env_->ExceptionCheck()) env_->ExceptionClear();
            }
            if (pfd) {
                env_->DeleteLocalRef(pfd);
                pfd = nullptr;
            }
        };

        jobject fileDesc = env_->CallObjectMethod(pfd, getFileDesc);
        if (!fileDesc || env_->ExceptionCheck()) {
            if (env_->ExceptionCheck()) env_->ExceptionClear();
            if (fileDesc) env_->DeleteLocalRef(fileDesc);
            releasePfd();
            env_->DeleteLocalRef(pfdCls);
            env_->DeleteLocalRef(bfCls);
            env_->DeleteLocalRef(optsCls);
            env_->DeleteLocalRef(bmpCls);
            env_->DeleteLocalRef(matCls);
            if (exifCls) env_->DeleteLocalRef(exifCls);
            failStatus = Status::IoError;
            errorOut = "getFileDescriptor failed for image clip";
            return false;
        }

        int32_t exifOrientation = 1;
        if (exifCls) {
            jmethodID exifCtor = env_->GetMethodID(exifCls, "<init>", "(Ljava/io/FileDescriptor;)V");
            jmethodID getAttrInt = env_->GetMethodID(exifCls, "getAttributeInt", "(Ljava/lang/String;I)I");
            if (exifCtor && getAttrInt) {
                jobject exifObj = env_->NewObject(exifCls, exifCtor, fileDesc);
                if (exifObj && !env_->ExceptionCheck()) {
                    jstring tagOrient = env_->NewStringUTF("Orientation");
                    exifOrientation = env_->CallIntMethod(exifObj, getAttrInt, tagOrient, static_cast<jint>(1));
                    if (env_->ExceptionCheck()) {
                        env_->ExceptionClear();
                        exifOrientation = 1;
                    }
                    env_->DeleteLocalRef(tagOrient);
                    env_->DeleteLocalRef(exifObj);
                } else {
                    if (env_->ExceptionCheck()) env_->ExceptionClear();
                    if (exifObj) env_->DeleteLocalRef(exifObj);
                }
            }
            env_->DeleteLocalRef(exifCls);
            exifCls = nullptr;
        }

        jmethodID optsCtor = env_->GetMethodID(optsCls, "<init>", "()V");
        jfieldID inJustBoundsField = env_->GetFieldID(optsCls, "inJustDecodeBounds", "Z");
        jfieldID inSampleSizeField = env_->GetFieldID(optsCls, "inSampleSize", "I");
        jfieldID outWidthField = env_->GetFieldID(optsCls, "outWidth", "I");
        jfieldID outHeightField = env_->GetFieldID(optsCls, "outHeight", "I");
        jmethodID decodeFdMethod = env_->GetStaticMethodID(
            bfCls,
            "decodeFileDescriptor",
            "(Ljava/io/FileDescriptor;Landroid/graphics/Rect;Landroid/graphics/BitmapFactory$Options;)Landroid/graphics/Bitmap;");

        jobject opts = env_->NewObject(optsCls, optsCtor);
        env_->SetBooleanField(opts, inJustBoundsField, JNI_TRUE);
        lseek(srcFd, static_cast<off_t>(off), SEEK_SET);
        jobject boundsUnused = env_->CallStaticObjectMethod(bfCls, decodeFdMethod, fileDesc, nullptr, opts);
        if (env_->ExceptionCheck()) env_->ExceptionClear();
        if (boundsUnused) env_->DeleteLocalRef(boundsUnused);

        const int32_t rawW = env_->GetIntField(opts, outWidthField);
        const int32_t rawH = env_->GetIntField(opts, outHeightField);
        int32_t sampleSize = 1;
        constexpr int32_t kMaxDim = 2048;
        if (rawW > kMaxDim || rawH > kMaxDim) {
            int32_t halfW = rawW / 2;
            int32_t halfH = rawH / 2;
            while ((halfW / sampleSize) >= kMaxDim || (halfH / sampleSize) >= kMaxDim) {
                sampleSize *= 2;
            }
        }
        env_->SetBooleanField(opts, inJustBoundsField, JNI_FALSE);
        env_->SetIntField(opts, inSampleSizeField, static_cast<jint>(sampleSize));
        lseek(srcFd, static_cast<off_t>(off), SEEK_SET);
        jobject bitmap = env_->CallStaticObjectMethod(bfCls, decodeFdMethod, fileDesc, nullptr, opts);
        if (env_->ExceptionCheck()) {
            env_->ExceptionClear();
            if (bitmap) env_->DeleteLocalRef(bitmap);
            bitmap = nullptr;
        }
        env_->DeleteLocalRef(opts);
        env_->DeleteLocalRef(fileDesc);
        releasePfd();
        env_->DeleteLocalRef(pfdCls);
        env_->DeleteLocalRef(bfCls);
        env_->DeleteLocalRef(optsCls);

        if (!bitmap) {
            env_->DeleteLocalRef(bmpCls);
            env_->DeleteLocalRef(matCls);
            failStatus = Status::IoError;
            errorOut = "BitmapFactory failed to decode image clip";
            return false;
        }

        jmethodID getWidth = env_->GetMethodID(bmpCls, "getWidth", "()I");
        jmethodID getHeight = env_->GetMethodID(bmpCls, "getHeight", "()I");
        jmethodID recycleBmp = env_->GetMethodID(bmpCls, "recycle", "()V");
        jmethodID createBitmap = env_->GetStaticMethodID(
            bmpCls,
            "createBitmap",
            "(Landroid/graphics/Bitmap;IIIILandroid/graphics/Matrix;Z)Landroid/graphics/Bitmap;");
        jmethodID createScaled = env_->GetStaticMethodID(
            bmpCls,
            "createScaledBitmap",
            "(Landroid/graphics/Bitmap;IIZ)Landroid/graphics/Bitmap;");

        if (exifOrientation != 1 && exifOrientation != 0 && createBitmap) {
            jmethodID matCtor = env_->GetMethodID(matCls, "<init>", "()V");
            jmethodID postRotate = env_->GetMethodID(matCls, "postRotate", "(F)Z");
            jmethodID postScale = env_->GetMethodID(matCls, "postScale", "(FF)Z");
            jobject matrix = env_->NewObject(matCls, matCtor);
            bool hasTransform = false;
            switch (exifOrientation) {
                case 2: env_->CallBooleanMethod(matrix, postScale, -1.0f, 1.0f); hasTransform = true; break;
                case 3: env_->CallBooleanMethod(matrix, postRotate, 180.0f); hasTransform = true; break;
                case 4: env_->CallBooleanMethod(matrix, postScale, 1.0f, -1.0f); hasTransform = true; break;
                case 5:
                    env_->CallBooleanMethod(matrix, postRotate, 90.0f);
                    env_->CallBooleanMethod(matrix, postScale, -1.0f, 1.0f);
                    hasTransform = true;
                    break;
                case 6: env_->CallBooleanMethod(matrix, postRotate, 90.0f); hasTransform = true; break;
                case 7:
                    env_->CallBooleanMethod(matrix, postRotate, -90.0f);
                    env_->CallBooleanMethod(matrix, postScale, -1.0f, 1.0f);
                    hasTransform = true;
                    break;
                case 8: env_->CallBooleanMethod(matrix, postRotate, -90.0f); hasTransform = true; break;
                default: break;
            }
            if (hasTransform) {
                const jint bw = env_->CallIntMethod(bitmap, getWidth);
                const jint bh = env_->CallIntMethod(bitmap, getHeight);
                jobject oriented = env_->CallStaticObjectMethod(
                    bmpCls, createBitmap, bitmap, 0, 0, bw, bh, matrix, JNI_TRUE);
                if (oriented && !env_->ExceptionCheck()) {
                    if (!env_->IsSameObject(oriented, bitmap)) {
                        env_->CallVoidMethod(bitmap, recycleBmp);
                    }
                    env_->DeleteLocalRef(bitmap);
                    bitmap = oriented;
                } else {
                    if (env_->ExceptionCheck()) env_->ExceptionClear();
                    if (oriented) env_->DeleteLocalRef(oriented);
                }
            }
            env_->DeleteLocalRef(matrix);
        }
        env_->DeleteLocalRef(matCls);

        int32_t bmpW = env_->CallIntMethod(bitmap, getWidth);
        int32_t bmpH = env_->CallIntMethod(bitmap, getHeight);
        if ((bmpW > kMaxDim || bmpH > kMaxDim) && createScaled && bmpW > 0 && bmpH > 0) {
            const float scale = std::min(
                static_cast<float>(kMaxDim) / static_cast<float>(bmpW),
                static_cast<float>(kMaxDim) / static_cast<float>(bmpH));
            const int32_t dstW = std::max(2, static_cast<int32_t>(std::lround(bmpW * scale)));
            const int32_t dstH = std::max(2, static_cast<int32_t>(std::lround(bmpH * scale)));
            jobject scaled = env_->CallStaticObjectMethod(bmpCls, createScaled, bitmap, dstW, dstH, JNI_TRUE);
            if (scaled && !env_->ExceptionCheck()) {
                if (!env_->IsSameObject(scaled, bitmap)) {
                    env_->CallVoidMethod(bitmap, recycleBmp);
                }
                env_->DeleteLocalRef(bitmap);
                bitmap = scaled;
                bmpW = env_->CallIntMethod(bitmap, getWidth);
                bmpH = env_->CallIntMethod(bitmap, getHeight);
            } else {
                if (env_->ExceptionCheck()) env_->ExceptionClear();
                if (scaled) env_->DeleteLocalRef(scaled);
            }
        }

        const bool grabbed = bridge->renderBitmapFrame(env_, bitmap, bmpW, bmpH, lastMatrix, errorOut);
        env_->CallVoidMethod(bitmap, recycleBmp);
        if (env_->ExceptionCheck()) env_->ExceptionClear();
        env_->DeleteLocalRef(bitmap);
        env_->DeleteLocalRef(bmpCls);

        if (!grabbed) {
            failStatus = Status::GlError;
            return false;
        }

        srcW = bmpW;
        srcH = bmpH;
        srcRot = 0;
        isStaticImage_ = true;
        isFreezeHold_ = false;
        staticIdx_ = 0;
        const int64_t clipDurUs = std::max<int64_t>(1, clipTimelineDurationUs(clip_));
        totalStaticFrames_ = std::max<int64_t>(1, (clipDurUs * fps_ + 500'000LL) / 1'000'000LL);
        hasFrame = true;
        finished = false;
        open_ = true;
        return true;
    }

    void releaseMedia() {
        if (decoder_) {
            AMediaCodec_stop(decoder_);
            AMediaCodec_delete(decoder_);
            decoder_ = nullptr;
        }
        if (vFmt_) {
            AMediaFormat_delete(vFmt_);
            vFmt_ = nullptr;
        }
        if (extractor_) {
            AMediaExtractor_delete(extractor_);
            extractor_ = nullptr;
        }
    }

    ClipSpec clip_{};
    int32_t fps_ = 30;
    JNIEnv* env_ = nullptr;
    std::function<bool()> isCancelled_;
    AMediaExtractor* extractor_ = nullptr;
    AMediaFormat* vFmt_ = nullptr;
    AMediaCodec* decoder_ = nullptr;
    bool open_ = false;
    bool isFreezeHold_ = false;
    bool isStaticImage_ = false;
    int64_t freezeIdx_ = 0;
    int64_t totalFreezeFrames_ = 0;
    int64_t staticIdx_ = 0;
    int64_t totalStaticFrames_ = 0;
    std::vector<int64_t> syncPtsUs_;
    std::vector<int64_t> revPts_;
    size_t revNextIndex_ = 0;
    bool inEos_ = false;
    bool outEos_ = false;
};

constexpr size_t kMaxConcurrentPip = 2;

struct PipOverlaySlot {
    GLuint oesTex = 0;
    SurfaceTextureBridge bridge{};
    bool bridgeReady = false;
    ClipSession session{};
    std::string overlayId;
    bool openFailed = false;

    void closeSession() {
        session.close();
        overlayId.clear();
        openFailed = false;
    }

    void releaseAll(JNIEnv* env) {
        closeSession();
        if (bridgeReady) {
            bridge.release(env);
            bridgeReady = false;
        }
    }
};

const OverlaySpec* findOverlaySpecById(const EditPlanSpec& plan, const std::string& id) {
    for (const auto& ov : plan.overlays) {
        if (ov.id == id) return &ov;
    }
    return nullptr;
}

void resolvePipSlotsForTimelineUs(
    JNIEnv* env,
    FrameCompositor& compositor,
    const EditPlanSpec& plan,
    int32_t outW,
    int32_t outH,
    int32_t fps,
    int64_t timelineUs,
    std::vector<PipOverlaySlot>& pipSlots,
    const std::function<bool()>& isCancelled,
    std::vector<OverlayDrawItem>& activeOverlays) {
    if (pipSlots.empty()) return;

    // Close slots whose overlay is no longer active at timelineUs.
    for (auto& slot : pipSlots) {
        if (slot.overlayId.empty()) continue;
        bool stillActive = false;
        for (const auto& item : activeOverlays) {
            if (item.kind == "PIP_VIDEO" && item.id == slot.overlayId) {
                stillActive = true;
                break;
            }
        }
        if (!stillActive) {
            slot.closeSession();
        }
    }

    for (auto& item : activeOverlays) {
        if (item.kind != "PIP_VIDEO") continue;
        const OverlaySpec* spec = findOverlaySpecById(plan, item.id);
        if (!spec || spec->sourceId.empty()) continue;

        PipOverlaySlot* target = nullptr;
        for (auto& slot : pipSlots) {
            if (slot.overlayId == item.id) {
                target = &slot;
                break;
            }
        }
        if (!target) {
            for (auto& slot : pipSlots) {
                if (slot.overlayId.empty()) {
                    target = &slot;
                    break;
                }
            }
        }
        if (!target) continue;  // Exceeds kMaxConcurrentPip concurrent decoders.

        if (!target->bridgeReady) {
            std::string bridgeErr;
            target->oesTex = compositor.createExternalOesTexture();
            if (!target->bridge.init(env, target->oesTex, bridgeErr)) {
                target->openFailed = true;
                target->overlayId = item.id;
                continue;
            }
            target->bridgeReady = true;
            target->session.oesTex = target->oesTex;
            target->session.bridge = &target->bridge;
        }

        if (!target->session.isOpen() && !target->openFailed) {
            ClipSpec syn{};
            syn.id = "pip_" + spec->id;
            syn.sourceId = spec->sourceId;
            syn.speed = std::clamp(spec->speed, 0.1, 10.0);
            const int64_t ovDurUs = std::max<int64_t>(1, spec->timelineEndUs - spec->timelineStartUs);
            syn.srcStartUs = std::max<int64_t>(0, spec->srcStartUs);
            const int64_t minSrcEndUs = syn.srcStartUs + static_cast<int64_t>(std::llround(ovDurUs * syn.speed));
            syn.srcEndUs = (spec->srcEndUs > syn.srcStartUs) ? spec->srcEndUs : minSrcEndUs;

            Status pipFail = Status::Ok;
            std::string pipErr;
            target->overlayId = item.id;
            if (!target->session.open(env, plan, syn, outW, outH, fps, isCancelled, pipFail, pipErr)) {
                target->session.close();
                target->openFailed = true;
                continue;
            }
        }

        if (target->session.isOpen()) {
            const int64_t localUs = std::max<int64_t>(0, timelineUs - spec->timelineStartUs);
            Status pipFail = Status::Ok;
            std::string pipErr;
            target->session.advanceToOrPast(localUs, pipFail, pipErr);
            if (target->session.hasFrame) {
                item.oesTex = target->session.oesTex;
                item.srcWidth = target->session.srcW;
                item.srcHeight = target->session.srcH;
                item.srcRotationDeg = target->session.srcRot;
                for (int m = 0; m < 16; ++m) {
                    item.stMatrix[m] = target->session.lastMatrix[m];
                }
            }
        }
    }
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

    // Mode A: zero-reencode passthrough remux only when EVERY visual/audio/canvas/fps field matches source.
    if (plan.clips.size() == 1 && plan.video.mode != "REENCODE") {
        const auto& clip = plan.clips[0];
        const SourceSpec* src = findSource(plan, clip.sourceId);
        if (src && !isImageMime(src->mimeType)) {
            int64_t off = 0, len = 0;
            const int fd = openSourceFd(src->uriString, src->fd, off, len);
            if (fd >= 0) {
                int32_t srcW = 0, srcH = 0, srcFps = 0;
                probeSourceVideoFormat(fd, off, len, srcW, srcH, srcFps);
                if (canUsePassthrough(plan, srcW, srcH, srcFps)) {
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
                } else {
                    close(fd);
                }
            }
        }
    }
    if (plan.video.mode == "FAST_REMUX") {
        errorOut = "Fast remux unavailable for requested edit plan";
        return Status::Unsupported;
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

    bool hasAnyTransition = false;
    for (size_t i = 1; i < plan.clips.size(); ++i) {
        if (clipTransitionOverlapUs(plan.clips, i) > 0) {
            hasAnyTransition = true;
            break;
        }
    }

    GLuint oesTex[2]{0, 0};
    SurfaceTextureBridge stBridge[2]{};
    oesTex[0] = compositor.createExternalOesTexture();
    if (!stBridge[0].init(env, oesTex[0], errorOut)) {
        compositor.release();
        ANativeWindow_release(encoderSurface);
        AMediaCodec_stop(encoder);
        AMediaCodec_delete(encoder);
        return Status::GlError;
    }
    if (hasAnyTransition) {
        oesTex[1] = compositor.createExternalOesTexture();
        if (!stBridge[1].init(env, oesTex[1], errorOut)) {
            stBridge[0].release(env);
            compositor.release();
            ANativeWindow_release(encoderSurface);
            AMediaCodec_stop(encoder);
            AMediaCodec_delete(encoder);
            return Status::GlError;
        }
    }

    const std::string tmpPath = outMp4Path + ".tmp";
    std::remove(tmpPath.c_str());
    const int outFd = open(tmpPath.c_str(), O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (outFd < 0) {
        stBridge[0].release(env);
        stBridge[1].release(env);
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
        stBridge[0].release(env);
        stBridge[1].release(env);
        compositor.release();
        ANativeWindow_release(encoderSurface);
        AMediaCodec_stop(encoder);
        AMediaCodec_delete(encoder);
        errorOut = "AMediaMuxer_new failed";
        return Status::CodecError;
    }

    bool muxerStarted = false;
    ssize_t muxVideoTrack = -1;
    const std::vector<int64_t> offsetsUs = clipStartOffsetsUs(plan.clips);
    const int64_t computedTotalUs = totalTimelineDurationUs(plan.clips);
    const int64_t totalDurUs = std::max<int64_t>(1, plan.expectedDurationUs > 0 ? plan.expectedDurationUs : computedTotalUs);
    Status failStatus = Status::CodecError;

    ClipSession sessions[2];
    sessions[0].oesTex = oesTex[0];
    sessions[0].bridge = &stBridge[0];
    sessions[1].oesTex = oesTex[1];
    sessions[1].bridge = &stBridge[1];

    bool hasAnyPipOverlay = false;
    for (const auto& ov : plan.overlays) {
        if (ov.kind == "PIP_VIDEO" && !ov.sourceId.empty()) {
            hasAnyPipOverlay = true;
            break;
        }
    }
    std::vector<PipOverlaySlot> pipSlots;
    if (hasAnyPipOverlay) {
        pipSlots.resize(kMaxConcurrentPip);
    }

    int curSlot = 0;
    bool hasCarryFrame = false;
    if (!sessions[0].open(env, plan, plan.clips[0], outW, outH, fps, isCancelled, failStatus, errorOut)) {
        // failStatus and errorOut already populated
    } else {
        for (size_t ci = 0; ci < plan.clips.size(); ++ci) {
            if (isCancelled && isCancelled()) {
                errorOut = "Cancelled";
                failStatus = Status::Cancelled;
                break;
            }
            ClipSession& cur = sessions[curSlot];
            const auto& clip = plan.clips[ci];
            const int64_t clipDurUs = clipTimelineDurationUs(clip);
            const int64_t overlapNextUs = (ci + 1 < plan.clips.size()) ? clipTransitionOverlapUs(plan.clips, ci + 1) : 0;
            const int64_t soloEndUs = std::max<int64_t>(0, clipDurUs - overlapNextUs);
            bool capturedBoundary = false;

            auto emitOrCaptureSolo = [&](int64_t localUs) -> bool {
                const int64_t timelineUs = offsetsUs[ci] + localUs;
                FrameDrawParams fp = buildFrameParams(plan, clip, cur.srcW, cur.srcH, cur.srcRot, localUs, timelineUs, 1.0f);
                if (overlapNextUs > 0 && localUs >= soloEndUs) {
                    compositor.renderClipToFromFbo(cur.oesTex, cur.lastMatrix, fp, errorOut);
                    capturedBoundary = true;
                    return false;
                }
                resolvePipSlotsForTimelineUs(
                    env, compositor, plan, outW, outH, fps, timelineUs, pipSlots, isCancelled, fp.activeOverlays);
                compositor.drawFrame(cur.oesTex, cur.lastMatrix, fp, errorOut);
                if (!errorOut.empty()) return false;
                compositor.setPresentationTimeNs(fp.presentationTimeNs);
                compositor.swapBuffers();
                drainEncoder(encoder, muxer, muxerStarted, muxVideoTrack, false);
                if (onProgress) {
                    onProgress(std::clamp(static_cast<float>(timelineUs) / static_cast<float>(totalDurUs), 0.0f, 0.99f), "gl_encode");
                }
                return true;
            };

            bool keepDecodingSolo = true;
            if (hasCarryFrame) {
                hasCarryFrame = false;
                if (cur.hasFrame) {
                    keepDecodingSolo = emitOrCaptureSolo(cur.lastLocalUs);
                }
            }
            while (keepDecodingSolo && !cur.finished && errorOut.empty()) {
                int64_t localUs = 0;
                if (!cur.nextFrame(localUs, failStatus, errorOut)) break;
                keepDecodingSolo = emitOrCaptureSolo(localUs);
            }
            if (!errorOut.empty()) break;

            if (overlapNextUs > 0 && !capturedBoundary && cur.hasFrame) {
                const int64_t boundaryTimelineUs = offsetsUs[ci] + cur.lastLocalUs;
                FrameDrawParams bfp = buildFrameParams(plan, clip, cur.srcW, cur.srcH, cur.srcRot, cur.lastLocalUs, boundaryTimelineUs, 1.0f);
                compositor.renderClipToFromFbo(cur.oesTex, cur.lastMatrix, bfp, errorOut);
                if (!errorOut.empty()) break;
                capturedBoundary = true;
            }

            if (ci + 1 < plan.clips.size()) {
                const auto& nextClip = plan.clips[ci + 1];
                if (overlapNextUs > 0 && oesTex[1] != 0) {
                    const int nextSlot = 1 - curSlot;
                    ClipSession& nxt = sessions[nextSlot];
                    if (!nxt.open(env, plan, nextClip, outW, outH, fps, isCancelled, failStatus, errorOut)) {
                        // Release outgoing decoder (fromFbo_ preserves its last frame) and retry incoming on codec-constrained SoCs.
                        cur.close();
                        if (failStatus == Status::CodecError) {
                            errorOut.clear();
                            if (!nxt.open(env, plan, nextClip, outW, outH, fps, isCancelled, failStatus, errorOut)) {
                                break;
                            }
                        } else {
                            break;
                        }
                    }

                    while (!nxt.finished && errorOut.empty()) {
                        int64_t localUsB = 0;
                        if (!nxt.nextFrame(localUsB, failStatus, errorOut)) break;
                        if (localUsB < overlapNextUs) {
                            const int64_t timelineUs = offsetsUs[ci + 1] + localUsB;
                            const float progress = std::clamp(
                                static_cast<float>(localUsB) / static_cast<float>(overlapNextUs), 0.0f, 1.0f);
                            FrameDrawParams toFp = buildFrameParams(
                                plan, nextClip, nxt.srcW, nxt.srcH, nxt.srcRot, localUsB, timelineUs, 1.0f);
                            if (cur.isOpen()) {
                                const int64_t targetLocalUsA = soloEndUs + localUsB;
                                cur.advanceToOrPast(targetLocalUsA, failStatus, errorOut);
                                if (!errorOut.empty()) break;
                            }
                            resolvePipSlotsForTimelineUs(
                                env, compositor, plan, outW, outH, fps, timelineUs, pipSlots, isCancelled, toFp.activeOverlays);
                            if (cur.isOpen() && cur.hasFrame) {
                                const int64_t localUsA = soloEndUs + localUsB;
                                FrameDrawParams fromFp = buildFrameParams(
                                    plan, clip, cur.srcW, cur.srcH, cur.srcRot, localUsA, timelineUs, 1.0f);
                                compositor.renderTransition(
                                    cur.oesTex, cur.lastMatrix, &fromFp,
                                    nxt.oesTex, nxt.lastMatrix, toFp,
                                    nextClip.transitionIn, progress,
                                    static_cast<float>(timelineUs) / 1'000'000.0f, errorOut);
                            } else {
                                compositor.renderTransition(
                                    0, nullptr, nullptr,
                                    nxt.oesTex, nxt.lastMatrix, toFp,
                                    nextClip.transitionIn, progress,
                                    static_cast<float>(timelineUs) / 1'000'000.0f, errorOut);
                            }
                            if (!errorOut.empty()) break;
                            compositor.setPresentationTimeNs(toFp.presentationTimeNs);
                            compositor.swapBuffers();
                            drainEncoder(encoder, muxer, muxerStarted, muxVideoTrack, false);
                            if (onProgress) {
                                onProgress(std::clamp(static_cast<float>(timelineUs) / static_cast<float>(totalDurUs), 0.0f, 0.99f), "gl_transition");
                            }
                        } else {
                            hasCarryFrame = true;
                            break;
                        }
                    }
                    cur.close();
                    curSlot = nextSlot;
                    if (!errorOut.empty()) break;
                } else {
                    cur.close();
                    if (!sessions[curSlot].open(env, plan, nextClip, outW, outH, fps, isCancelled, failStatus, errorOut)) {
                        break;
                    }
                }
            } else {
                cur.close();
            }
        }
    }

    sessions[0].close();
    sessions[1].close();

    if (errorOut.empty()) {
        signalEos(encoder);
        drainEncoder(encoder, muxer, muxerStarted, muxVideoTrack, true);
    }

    for (auto& slot : pipSlots) {
        slot.releaseAll(env);
    }
    pipSlots.clear();
    stBridge[0].release(env);
    stBridge[1].release(env);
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
