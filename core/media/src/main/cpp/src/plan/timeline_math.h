#ifndef NEXO_EDIT_TIMELINE_MATH_H
#define NEXO_EDIT_TIMELINE_MATH_H

#include <cstdint>
#include <limits>
#include <vector>

#include "nexo_edit/edit_plan.h"

namespace nexo::edit {

constexpr double kMinSpeed = 0.1;
constexpr double kMaxSpeed = 10.0;
constexpr int64_t kMinClipDurationUs = 100'000;  // 100 ms
constexpr int64_t kMaxTimelineDurationUs = std::numeric_limits<int64_t>::max();  // unbounded

double clampSpeed(double speed);
int64_t clipSourceDurationUs(const ClipSpec& clip);
int64_t clipTimelineDurationUs(const ClipSpec& clip);
int64_t sourceOffsetUsToTimelineUs(const ClipSpec& clip, int64_t srcOffsetUs);
int64_t clipTransitionOverlapUs(const std::vector<ClipSpec>& clips, size_t index);
std::vector<int64_t> clipStartOffsetsUs(const std::vector<ClipSpec>& clips);
int64_t totalTimelineDurationUs(const std::vector<ClipSpec>& clips);

// Strict whitelist check: returns true only when every visual, transform, color,
// animation, audio, canvas, resolution, and fps setting matches the untouched source.
bool canUsePassthrough(
    const EditPlanSpec& plan,
    int32_t srcWidth = 0,
    int32_t srcHeight = 0,
    int32_t srcFps = 0);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_TIMELINE_MATH_H
