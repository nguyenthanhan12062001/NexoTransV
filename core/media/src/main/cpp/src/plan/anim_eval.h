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

struct ClipVisualTransform {
    float posX = 0.5f;
    float posY = 0.5f;
    float scaleX = 1.0f;
    float scaleY = 1.0f;
    float rotationDeg = 0.0f;
    float opacity = 1.0f;
};

// Evaluates clip base transform, keyframes (X/Y/Scale/Rotation/Opacity), and animIn/Out/Loop at localUs.
ClipVisualTransform evalClipVisualTransform(
    const ClipSpec& clip,
    int64_t localUs,
    int64_t clipDurationUs
);

constexpr size_t kMaxStackedEffects = 4;

struct ActiveEffectSlot {
    std::string effectId;
    float intensity = 0.0f;
    float timeSec = 0.0f;
};

// Collects up to kMaxStackedEffects enabled effects active for activeClipId at timelineUs,
// evaluating intensityKeyframes relative to each effect's timelineStartUs.
std::vector<ActiveEffectSlot> collectActiveEffects(
    const EditPlanSpec& plan,
    const std::string& activeClipId,
    int64_t timelineUs
);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_PLAN_ANIM_EVAL_H
