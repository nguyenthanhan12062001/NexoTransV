#include "dsp/wav_io.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>

namespace nexo::edit {

namespace {

void writeLeU16(std::ostream& os, uint16_t v) {
    const char buf[2] = {
        static_cast<char>(v & 0xFFu),
        static_cast<char>((v >> 8) & 0xFFu),
    };
    os.write(buf, 2);
}

void writeLeU32(std::ostream& os, uint32_t v) {
    const char buf[4] = {
        static_cast<char>(v & 0xFFu),
        static_cast<char>((v >> 8) & 0xFFu),
        static_cast<char>((v >> 16) & 0xFFu),
        static_cast<char>((v >> 24) & 0xFFu),
    };
    os.write(buf, 4);
}

uint16_t readLeU16(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

uint32_t readLeU32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

}  // namespace

bool writeWav16(const std::string& path, const WavData& wav) {
    if (wav.sampleRate <= 0 || (wav.channels != 1 && wav.channels != 2)) {
        return false;
    }
    std::ofstream os(path, std::ios::binary | std::ios::trunc);
    if (!os.is_open()) {
        return false;
    }

    const uint16_t ch = static_cast<uint16_t>(wav.channels);
    const uint32_t sr = static_cast<uint32_t>(wav.sampleRate);
    const uint16_t bitsPerSample = 16;
    const uint16_t blockAlign = static_cast<uint16_t>(ch * (bitsPerSample / 8));
    const uint32_t byteRate = sr * blockAlign;
    const uint64_t dataBytes64 = static_cast<uint64_t>(wav.samples.size()) * 2ULL;
    if (dataBytes64 > 0xFFFFFF00ULL) {
        return false;
    }
    const uint32_t dataBytes = static_cast<uint32_t>(dataBytes64);

    os.write("RIFF", 4);
    writeLeU32(os, 36u + dataBytes);
    os.write("WAVE", 4);
    os.write("fmt ", 4);
    writeLeU32(os, 16u);
    writeLeU16(os, 1u);  // PCM
    writeLeU16(os, ch);
    writeLeU32(os, sr);
    writeLeU32(os, byteRate);
    writeLeU16(os, blockAlign);
    writeLeU16(os, bitsPerSample);
    os.write("data", 4);
    writeLeU32(os, dataBytes);

    std::vector<int16_t> pcm(wav.samples.size());
    for (size_t i = 0; i < wav.samples.size(); ++i) {
        const float clamped = std::clamp(wav.samples[i], -1.0f, 1.0f);
        pcm[i] = static_cast<int16_t>(std::lrintf(clamped * 32767.0f));
    }
    if (!pcm.empty()) {
        os.write(reinterpret_cast<const char*>(pcm.data()),
                 static_cast<std::streamsize>(pcm.size() * sizeof(int16_t)));
    }
    return os.good();
}

bool readWav16(const std::string& path, WavData& outWav) {
    std::ifstream is(path, std::ios::binary);
    if (!is.is_open()) {
        return false;
    }

    uint8_t riff[12]{};
    if (!is.read(reinterpret_cast<char*>(riff), 12)) {
        return false;
    }
    if (std::memcmp(riff, "RIFF", 4) != 0 || std::memcmp(riff + 8, "WAVE", 4) != 0) {
        return false;
    }

    bool foundFmt = false;
    bool foundData = false;
    uint16_t audioFormat = 0;
    uint16_t channels = 0;
    uint32_t sampleRate = 0;
    uint16_t bitsPerSample = 0;
    std::vector<int16_t> pcm;

    while (is.good() && !(foundFmt && foundData)) {
        uint8_t header[8]{};
        if (!is.read(reinterpret_cast<char*>(header), 8)) {
            break;
        }
        const uint32_t chunkSize = readLeU32(header + 4);
        if (std::memcmp(header, "fmt ", 4) == 0 && chunkSize >= 16) {
            std::vector<uint8_t> fmt(chunkSize);
            if (!is.read(reinterpret_cast<char*>(fmt.data()), chunkSize)) {
                return false;
            }
            audioFormat = readLeU16(fmt.data());
            channels = readLeU16(fmt.data() + 2);
            sampleRate = readLeU32(fmt.data() + 4);
            bitsPerSample = readLeU16(fmt.data() + 14);
            foundFmt = true;
        } else if (std::memcmp(header, "data", 4) == 0) {
            if ((chunkSize % 2) != 0) {
                return false;
            }
            pcm.resize(chunkSize / 2);
            if (chunkSize > 0 && !is.read(reinterpret_cast<char*>(pcm.data()), chunkSize)) {
                return false;
            }
            foundData = true;
        } else {
            is.seekg(chunkSize, std::ios::cur);
        }
        if ((chunkSize & 1u) != 0) {
            is.seekg(1, std::ios::cur);
        }
    }

    if (!foundFmt || !foundData || audioFormat != 1 || bitsPerSample != 16 ||
        sampleRate == 0 || (channels != 1 && channels != 2)) {
        return false;
    }

    outWav.sampleRate = static_cast<int32_t>(sampleRate);
    outWav.channels = static_cast<int32_t>(channels);
    outWav.samples.resize(pcm.size());
    constexpr float kInv32768 = 1.0f / 32768.0f;
    for (size_t i = 0; i < pcm.size(); ++i) {
        outWav.samples[i] = static_cast<float>(pcm[i]) * kInv32768;
    }
    return true;
}

WavStreamWriter::~WavStreamWriter() {
    if (opened_ && !finalized_) {
        abort();
    }
}

bool WavStreamWriter::open(const std::string& path, int32_t sampleRate, int32_t channels) {
    abort();
    if (path.empty() || sampleRate <= 0 || (channels != 1 && channels != 2)) {
        return false;
    }
    os_.open(path, std::ios::binary | std::ios::trunc);
    if (!os_.is_open()) {
        return false;
    }
    path_ = path;
    sampleRate_ = sampleRate;
    channels_ = channels;
    dataBytes_ = 0;
    finalized_ = false;

    const uint16_t ch = static_cast<uint16_t>(channels);
    const uint32_t sr = static_cast<uint32_t>(sampleRate);
    const uint16_t bitsPerSample = 16;
    const uint16_t blockAlign = static_cast<uint16_t>(ch * (bitsPerSample / 8));
    const uint32_t byteRate = sr * blockAlign;

    os_.write("RIFF", 4);
    writeLeU32(os_, 36u);
    os_.write("WAVE", 4);
    os_.write("fmt ", 4);
    writeLeU32(os_, 16u);
    writeLeU16(os_, 1u);
    writeLeU16(os_, ch);
    writeLeU32(os_, sr);
    writeLeU32(os_, byteRate);
    writeLeU16(os_, blockAlign);
    writeLeU16(os_, bitsPerSample);
    os_.write("data", 4);
    writeLeU32(os_, 0u);
    if (!os_.good()) {
        os_.close();
        std::remove(path_.c_str());
        path_.clear();
        return false;
    }
    opened_ = true;
    return true;
}

bool WavStreamWriter::writeFloats(const float* samples, size_t sampleCount) {
    if (!opened_ || finalized_) return false;
    if (sampleCount == 0) return true;
    if (!samples) return false;
    const uint64_t addedBytes = static_cast<uint64_t>(sampleCount) * sizeof(int16_t);
    if (dataBytes_ + addedBytes > 0xFFFFFF00ULL) {
        return false;
    }
    constexpr size_t kBatch = 8192;
    int16_t pcm[kBatch];
    size_t offset = 0;
    while (offset < sampleCount) {
        const size_t n = std::min(kBatch, sampleCount - offset);
        for (size_t i = 0; i < n; ++i) {
            const float clamped = std::clamp(samples[offset + i], -1.0f, 1.0f);
            pcm[i] = static_cast<int16_t>(std::lrintf(clamped * 32767.0f));
        }
        os_.write(reinterpret_cast<const char*>(pcm), static_cast<std::streamsize>(n * sizeof(int16_t)));
        if (!os_.good()) return false;
        offset += n;
    }
    dataBytes_ += addedBytes;
    return true;
}

bool WavStreamWriter::finalize() {
    if (!opened_) return false;
    if (finalized_) return true;
    if (dataBytes_ > 0xFFFFFF00ULL || !os_.good()) {
        abort();
        return false;
    }
    const uint32_t dataSize = static_cast<uint32_t>(dataBytes_);
    os_.flush();
    os_.seekp(4, std::ios::beg);
    writeLeU32(os_, 36u + dataSize);
    os_.seekp(40, std::ios::beg);
    writeLeU32(os_, dataSize);
    os_.flush();
    const bool ok = os_.good();
    os_.close();
    finalized_ = ok;
    opened_ = false;
    if (!ok && !path_.empty()) {
        std::remove(path_.c_str());
    }
    return ok;
}

void WavStreamWriter::abort() {
    if (os_.is_open()) {
        os_.close();
    }
    if (opened_ && !finalized_ && !path_.empty()) {
        std::remove(path_.c_str());
    }
    path_.clear();
    dataBytes_ = 0;
    opened_ = false;
    finalized_ = false;
}

}  // namespace nexo::edit
