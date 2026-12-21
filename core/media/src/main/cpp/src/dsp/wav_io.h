#ifndef NEXO_EDIT_WAV_IO_H
#define NEXO_EDIT_WAV_IO_H

#include <cstdint>
#include <fstream>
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

class WavStreamWriter {
public:
    WavStreamWriter() = default;
    ~WavStreamWriter();

    WavStreamWriter(const WavStreamWriter&) = delete;
    WavStreamWriter& operator=(const WavStreamWriter&) = delete;

    bool open(const std::string& path, int32_t sampleRate, int32_t channels);
    bool writeFloats(const float* samples, size_t sampleCount);
    bool finalize();
    void abort();

    uint64_t dataBytesWritten() const { return dataBytes_; }
    bool isOpen() const { return opened_; }

private:
    std::ofstream os_;
    std::string path_;
    int32_t sampleRate_ = 0;
    int32_t channels_ = 0;
    uint64_t dataBytes_ = 0;
    bool opened_ = false;
    bool finalized_ = false;
};

bool writeWav16(const std::string& path, const WavData& wav);
bool readWav16(const std::string& path, WavData& outWav);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_WAV_IO_H
