#include "dsp/peaks.h"

#include <algorithm>
#include <cmath>

namespace nexo::edit {

std::vector<float> computePeaks(
    const std::vector<float>& interleaved,
    int32_t channels,
    size_t bucketCount) {
    if (bucketCount == 0) {
        return {};
    }
    std::vector<float> peaks(bucketCount, 0.0f);
    if (channels <= 0 || interleaved.empty()) {
        return peaks;
    }

    const size_t ch = static_cast<size_t>(channels);
    const size_t frames = interleaved.size() / ch;
    if (frames == 0) {
        return peaks;
    }

    for (size_t b = 0; b < bucketCount; ++b) {
        const size_t start = (b * frames) / bucketCount;
        const size_t end = std::max(start + 1, ((b + 1) * frames) / bucketCount);
        const size_t clampedEnd = std::min(end, frames);
        float maxAmp = 0.0f;
        for (size_t f = start; f < clampedEnd; ++f) {
            float mono = 0.0f;
            for (size_t c = 0; c < ch; ++c) {
                mono += std::fabs(interleaved[f * ch + c]);
            }
            mono /= static_cast<float>(ch);
            if (mono > maxAmp) {
                maxAmp = mono;
            }
        }
        peaks[b] = std::clamp(maxAmp, 0.0f, 1.0f);
    }
    return peaks;
}

}  // namespace nexo::edit
