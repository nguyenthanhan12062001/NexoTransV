#include "dsp/resampler.h"

#include <algorithm>
#include <cmath>

namespace nexo::edit {

std::vector<float> resampleLinear(
    const std::vector<float>& interleaved,
    int32_t channels,
    int32_t srcRate,
    int32_t dstRate) {
    if (channels <= 0 || srcRate <= 0 || dstRate <= 0 || interleaved.empty()) {
        return {};
    }
    if (srcRate == dstRate) {
        return interleaved;
    }

    const size_t srcFrames = interleaved.size() / static_cast<size_t>(channels);
    if (srcFrames == 0) {
        return {};
    }
    const double ratio = static_cast<double>(dstRate) / static_cast<double>(srcRate);
    const size_t dstFrames = std::max<size_t>(
        1, static_cast<size_t>(std::llround(static_cast<double>(srcFrames) * ratio)));

    std::vector<float> out(dstFrames * static_cast<size_t>(channels), 0.0f);
    for (size_t i = 0; i < dstFrames; ++i) {
        const double srcPos = static_cast<double>(i) / ratio;
        const size_t idx0 = std::min(static_cast<size_t>(std::floor(srcPos)), srcFrames - 1);
        const size_t idx1 = std::min(idx0 + 1, srcFrames - 1);
        const float frac = static_cast<float>(srcPos - static_cast<double>(idx0));
        const size_t base0 = idx0 * static_cast<size_t>(channels);
        const size_t base1 = idx1 * static_cast<size_t>(channels);
        const size_t dstBase = i * static_cast<size_t>(channels);
        for (int32_t c = 0; c < channels; ++c) {
            const float s0 = interleaved[base0 + static_cast<size_t>(c)];
            const float s1 = interleaved[base1 + static_cast<size_t>(c)];
            out[dstBase + static_cast<size_t>(c)] = s0 + (s1 - s0) * frac;
        }
    }
    return out;
}

}  // namespace nexo::edit
