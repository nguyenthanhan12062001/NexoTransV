#ifndef NEXO_EDIT_PLAN_ANIM_EVAL_H
#define NEXO_EDIT_PLAN_ANIM_EVAL_H

#include <cstdint>
#include <string>
#include <vector>

#include "nexo_edit/edit_plan.h"

namespace nexo::edit {

struct AnimTransform {
    float alpha = 1.0f;
    float scaleX = 1.0f;
    float scaleY = 1.0f;
    float offsetX = 0.0f;  // normalized fraction of canvas width
    float offsetY = 0.0f;  // normalized fraction of canvas height
    float rotationDeg = 0.0f;
    float visibleCharsFraction = 1.0f;
};

// Evaluates easing curve on t in [0, 1].
double evalEasing(const std::string& kind, double t);

// Evaluates a sorted or unsorted list of keyframes at tUs.
double evalKeyframes(const std::vector<KeyframeNative>& keyframes, int64_t tUs, double fallback);

// Evaluates animIn / animOut / animLoop presets on an item spanning [0, durationUs].
AnimTransform evalItemAnimation(
    const AnimSpecNative& animIn,
    const AnimSpecNative& animOut,
    const AnimSpecNative& animLoop,
    int64_t localUs,
    int64_t durationUs
);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_PLAN_ANIM_EVAL_H
