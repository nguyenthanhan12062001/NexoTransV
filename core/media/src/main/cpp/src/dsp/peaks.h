#ifndef NEXO_EDIT_PEAKS_H
#define NEXO_EDIT_PEAKS_H

#include <cstddef>
#include <cstdint>
#include <vector>

namespace nexo::edit {

std::vector<float> computePeaks(
    const std::vector<float>& interleaved,
    int32_t channels,
    size_t bucketCount = 160);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_PEAKS_H
