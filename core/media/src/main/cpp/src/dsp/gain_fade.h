#ifndef NEXO_EDIT_GAIN_FADE_H
#define NEXO_EDIT_GAIN_FADE_H

#include <cstddef>
#include <cstdint>
#include <vector>

#include "nexo_edit/edit_plan.h"

namespace nexo::edit {

float evalKeyframeEnvelope(
    float baseValue,
    const std::vector<KeyframeNative>& keyframes,
    int64_t localUs);

void applyGainAndFades(
    std::vector<float>& interleaved,
    int32_t channels,
    int32_t sampleRate,
    float gain,
    bool muted,
    int64_t fadeInUs,
    int64_t fadeOutUs);

void applyGainKeyframesAndFades(
    std::vector<float>& interleaved,
    int32_t channels,
    int32_t sampleRate,
    float gain,
    const std::vector<KeyframeNative>& volumeKeyframes,
    bool muted,
    int64_t fadeInUs,
    int64_t fadeOutUs);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_GAIN_FADE_H
