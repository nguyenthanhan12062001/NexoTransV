#ifndef NEXO_EDIT_WSOLA_H
#define NEXO_EDIT_WSOLA_H

#include <cstdint>
#include <vector>

namespace nexo::edit {

// Pitch-preserving WSOLA time stretch.
// speed > 1.0 shortens output (faster playback); speed < 1.0 lengthens output.
std::vector<float> timeStretchWsola(
    const std::vector<float>& interleaved,
    int32_t channels,
    int32_t sampleRate,
    double speed);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_WSOLA_H
