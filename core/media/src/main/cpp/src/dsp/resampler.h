#ifndef NEXO_EDIT_RESAMPLER_H
#define NEXO_EDIT_RESAMPLER_H

#include <cstdint>
#include <vector>

namespace nexo::edit {

std::vector<float> resampleLinear(
    const std::vector<float>& interleaved,
    int32_t channels,
    int32_t srcRate,
    int32_t dstRate);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_RESAMPLER_H
