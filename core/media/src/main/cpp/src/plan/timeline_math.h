#ifndef NEXO_EDIT_TIMELINE_MATH_H
#define NEXO_EDIT_TIMELINE_MATH_H

#include <cstdint>
#include <vector>

#include "nexo_edit/edit_plan.h"

namespace nexo::edit {

constexpr double kMinSpeed = 0.1;
constexpr double kMaxSpeed = 10.0;
constexpr int64_t kMinClipDurationUs = 100'000;  // 100 ms
constexpr int64_t kMaxTimelineDurationUs = 30LL * 60LL * 1'000'000LL;  // 30 min

double clampSpeed(double speed);
int64_t clipSourceDurationUs(const ClipSpec& clip);
int64_t clipTimelineDurationUs(const ClipSpec& clip);
std::vector<int64_t> clipStartOffsetsUs(const std::vector<ClipSpec>& clips);
int64_t totalTimelineDurationUs(const std::vector<ClipSpec>& clips);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_TIMELINE_MATH_H
