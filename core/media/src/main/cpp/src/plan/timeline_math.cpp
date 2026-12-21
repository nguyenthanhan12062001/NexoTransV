#include "plan/timeline_math.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdlib>
#include <cstring>

namespace nexo::edit {

namespace {

bool startsWithIgnoreCase(const std::string& str, const char* prefix) {
    const size_t n = std::strlen(prefix);
    if (str.size() < n) return false;
    for (size_t i = 0; i < n; ++i) {
        if (std::tolower(static_cast<unsigned char>(str[i])) !=
            std::tolower(static_cast<unsigned char>(prefix[i]))) {
            return false;
        }
    }
    return true;
}

}  // namespace

double clampSpeed(double speed) {
    if (!std::isfinite(speed) || speed <= 0.0) {
        return 1.0;
    }
    return std::clamp(speed, kMinSpeed, kMaxSpeed);
}

int64_t clipSourceDurationUs(const ClipSpec& clip) {
    return std::max<int64_t>(0, clip.srcEndUs - clip.srcStartUs);
}

int64_t clipTimelineDurationUs(const ClipSpec& clip) {
    if (clip.freezeHoldUs > 0) {
        return clip.freezeHoldUs;
    }
    const int64_t srcDur = clipSourceDurationUs(clip);
    if (srcDur <= 0) {
        return 0;
    }
    if (clip.speedCurve.isActive()) {
        const auto& samples = clip.speedCurve.bakedSpeeds;
        const size_t n = samples.size();
        const double dSrc = static_cast<double>(srcDur) / static_cast<double>(n);
        double total = 0.0;
        for (size_t i = 0; i < n; ++i) {
            total += dSrc / clampSpeed(samples[i]);
        }
        return static_cast<int64_t>(std::llround(total));
    }
    const double safe = clampSpeed(clip.speed);
    return static_cast<int64_t>(std::llround(static_cast<double>(srcDur) / safe));
}

int64_t sourceOffsetUsToTimelineUs(const ClipSpec& clip, int64_t srcOffsetUs) {
    if (clip.freezeAtSrcUs >= 0 && clip.freezeHoldUs > 0) {
        return std::clamp<int64_t>(srcOffsetUs, 0, clip.freezeHoldUs);
    }
    const int64_t srcDur = clipSourceDurationUs(clip);
    if (srcDur <= 0) {
        return 0;
    }
    const int64_t clampedSrc = std::clamp<int64_t>(srcOffsetUs, 0, srcDur);
    if (!clip.speedCurve.isActive()) {
        return static_cast<int64_t>(std::llround(static_cast<double>(clampedSrc) / clampSpeed(clip.speed)));
    }
    const auto& samples = clip.speedCurve.bakedSpeeds;
    const size_t n = samples.size();
    const double dSrc = static_cast<double>(srcDur) / static_cast<double>(n);
    const double fracPos = (static_cast<double>(clampedSrc) / static_cast<double>(srcDur)) * static_cast<double>(n);
    const size_t fullChunks = std::min(n, static_cast<size_t>(std::floor(fracPos)));
    double acc = 0.0;
    for (size_t i = 0; i < fullChunks; ++i) {
        acc += dSrc / clampSpeed(samples[i]);
    }
    if (fullChunks < n) {
        const double remFrac = fracPos - static_cast<double>(fullChunks);
        acc += (dSrc * remFrac) / clampSpeed(samples[fullChunks]);
    }
    return static_cast<int64_t>(std::llround(acc));
}

int64_t clipTransitionOverlapUs(const std::vector<ClipSpec>& clips, size_t index) {
    if (index == 0 || index >= clips.size()) return 0;
    const auto& tr = clips[index].transitionIn;
    if (!tr.isEnabled()) return 0;
    const int64_t prevDur = clipTimelineDurationUs(clips[index - 1]);
    const int64_t curDur = clipTimelineDurationUs(clips[index]);
    const int64_t maxAllow = std::min({prevDur / 2, curDur / 2, int64_t{2'000'000}});
    if (maxAllow < 100'000) return 0;
    return std::clamp<int64_t>(tr.durationUs, 100'000, maxAllow);
}

std::vector<int64_t> clipStartOffsetsUs(const std::vector<ClipSpec>& clips) {
    std::vector<int64_t> offsets;
    offsets.reserve(clips.size());
    int64_t cursor = 0;
    for (size_t i = 0; i < clips.size(); ++i) {
        if (i > 0) {
            cursor = std::max<int64_t>(offsets[i - 1], cursor - clipTransitionOverlapUs(clips, i));
        }
        offsets.push_back(cursor);
        cursor += clipTimelineDurationUs(clips[i]);
    }
    return offsets;
}

int64_t totalTimelineDurationUs(const std::vector<ClipSpec>& clips) {
    if (clips.empty()) return 0;
    const auto offsets = clipStartOffsetsUs(clips);
    return offsets.back() + clipTimelineDurationUs(clips.back());
}

bool canUsePassthrough(
    const EditPlanSpec& plan,
    int32_t srcWidth,
    int32_t srcHeight,
    int32_t srcFps) {
    if (plan.video.mode == "REENCODE") return false;
    if (plan.video.codec != "H264") return false;
    if (plan.video.container != "MP4") return false;
    if (plan.video.burnInSubtitles) return false;
    if (!plan.video.audioWavOverridePath.empty()) return false;
    if (!plan.dubWavPath.empty()) return false;

    if (plan.clips.size() != 1) return false;
    if (!plan.overlays.empty()) return false;
    if (!plan.effects.empty()) return false;
    if (!plan.musicTracks.empty()) return false;

    if (!plan.canvas.fit.empty() && plan.canvas.fit != "CONTAIN") return false;
    if (plan.canvas.bgColorArgb != 0xFF000000u) return false;
    if (plan.video.maxHeight > 0 && (srcHeight <= 0 || srcHeight > plan.video.maxHeight)) {
        return false;
    }
    if (srcWidth > 0 && srcHeight > 0) {
        if (std::abs(plan.canvas.width - srcWidth) > 1 ||
            std::abs(plan.canvas.height - srcHeight) > 1) {
            return false;
        }
    }
    if (srcFps > 0 && plan.video.fps > 0 && std::abs(plan.video.fps - srcFps) > 1) {
        return false;
    }

    const auto& c = plan.clips[0];
    for (const auto& s : plan.sources) {
        if (s.id == c.sourceId && startsWithIgnoreCase(s.mimeType, "image/")) {
            return false;
        }
    }
    if (std::abs(c.speed - 1.0) > 0.005) return false;
    if (c.speedCurve.isActive() || c.reversed || c.smoothSlowMo) return false;
    if ((c.rotationDeg % 360) != 0 || c.flipH || c.flipV || c.hasCrop) return false;
    if (c.freezeAtSrcUs >= 0 && c.freezeHoldUs > 0) return false;
    if (!c.filter.isIdentity()) return false;
    if (c.transitionIn.isEnabled()) return false;
    if (!c.blendMode.empty() && c.blendMode != "NORMAL") return false;
    if (std::abs(c.opacity - 1.0) > 0.005) return false;
    if (c.mask.isActive()) return false;
    if (c.chromaKey.enabled) return false;
    if (!c.adjustments.isIdentity()) return false;
    if (c.animIn.isEnabled() || c.animOut.isEnabled() || c.animLoop.isEnabled()) return false;
    if (std::abs(c.posX - 0.5) > 0.001 || std::abs(c.posY - 0.5) > 0.001) return false;
    if (std::abs(c.scale - 1.0) > 0.005 || std::abs(c.transformRotationDeg) > 0.05) return false;
    if (!c.keyframesX.empty() || !c.keyframesY.empty() || !c.keyframesScale.empty() ||
        !c.keyframesRotation.empty() || !c.keyframesOpacity.empty()) {
        return false;
    }
    if (!c.volumeKeyframes.empty()) return false;
    if (c.muted || std::abs(c.volume - 1.0) > 0.005 || c.fadeInUs > 0 || c.fadeOutUs > 0) {
        return false;
    }
    return true;
}

}  // namespace nexo::edit
