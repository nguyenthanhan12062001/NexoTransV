#ifndef NEXO_EDIT_WAV_IO_H
#define NEXO_EDIT_WAV_IO_H

#include <cstdint>
#include <string>
#include <vector>

namespace nexo::edit {

struct WavData {
    int32_t sampleRate = 48000;
    int32_t channels = 2;
    std::vector<float> samples;  // Interleaved [-1.0, 1.0]

    size_t frameCount() const {
        return channels > 0 ? (samples.size() / static_cast<size_t>(channels)) : 0;
    }
};

bool writeWav16(const std::string& path, const WavData& wav);
bool readWav16(const std::string& path, WavData& outWav);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_WAV_IO_H
