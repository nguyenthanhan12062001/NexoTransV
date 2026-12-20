#include "plan/timeline_math.h"

#include <algorithm>
#include <cmath>

namespace nexo::edit {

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

std::vector<int64_t> clipStartOffsetsUs(const std::vector<ClipSpec>& clips) {
    std::vector<int64_t> offsets;
    offsets.reserve(clips.size());
    int64_t cursor = 0;
    for (const auto& clip : clips) {
        offsets.push_back(cursor);
        cursor += clipTimelineDurationUs(clip);
    }
    return offsets;
}

int64_t totalTimelineDurationUs(const std::vector<ClipSpec>& clips) {
    int64_t total = 0;
    for (const auto& clip : clips) {
        total += clipTimelineDurationUs(clip);
    }
    return total;
}

}  // namespace nexo::edit
