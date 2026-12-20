#include "dsp/gain_fade.h"

#include <algorithm>
#include <cmath>

namespace nexo::edit {

void applyGainAndFades(
    std::vector<float>& interleaved,
    int32_t channels,
    int32_t sampleRate,
    float gain,
    bool muted,
    int64_t fadeInUs,
    int64_t fadeOutUs) {
    if (channels <= 0 || sampleRate <= 0 || interleaved.empty()) {
        return;
    }
    if (muted || gain <= 0.0f) {
        std::fill(interleaved.begin(), interleaved.end(), 0.0f);
        return;
    }

    const size_t totalFrames = interleaved.size() / static_cast<size_t>(channels);
    const size_t fadeInFrames = std::min(
        totalFrames,
        static_cast<size_t>(std::max<int64_t>(0, (fadeInUs * sampleRate) / 1'000'000LL)));
    const size_t fadeOutFrames = std::min(
        totalFrames,
        static_cast<size_t>(std::max<int64_t>(0, (fadeOutUs * sampleRate) / 1'000'000LL)));

    for (size_t f = 0; f < totalFrames; ++f) {
        float env = gain;
        if (fadeInFrames > 0 && f < fadeInFrames) {
            env *= static_cast<float>(f) / static_cast<float>(fadeInFrames);
        }
        if (fadeOutFrames > 0 && f >= totalFrames - fadeOutFrames) {
            const size_t remaining = totalFrames - 1 - f;
            env *= static_cast<float>(remaining) / static_cast<float>(fadeOutFrames);
        }
        const size_t base = f * static_cast<size_t>(channels);
        for (int32_t c = 0; c < channels; ++c) {
            interleaved[base + static_cast<size_t>(c)] *= env;
        }
    }
}

}  // namespace nexo::edit
