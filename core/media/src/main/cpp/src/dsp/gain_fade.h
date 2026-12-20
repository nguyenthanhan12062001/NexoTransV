#ifndef NEXO_EDIT_GAIN_FADE_H
#define NEXO_EDIT_GAIN_FADE_H

#include <cstddef>
#include <cstdint>
#include <vector>

namespace nexo::edit {

void applyGainAndFades(
    std::vector<float>& interleaved,
    int32_t channels,
    int32_t sampleRate,
    float gain,
    bool muted,
    int64_t fadeInUs,
    int64_t fadeOutUs);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_GAIN_FADE_H
