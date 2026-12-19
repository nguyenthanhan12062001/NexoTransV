#include "tts_engine.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <string>
#include <sys/stat.h>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#endif

#if defined(NEXO_HAS_SHERPA) && defined(NEXO_HAS_SHERPA_SOURCE_SEP)
#include "sherpa-onnx/c-api/c-api.h"
#endif

namespace nexo::tts {
namespace {

bool fileNonEmpty(const std::string& path) {
    if (path.empty()) return false;
    struct stat st{};
    return stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0;
}

bool readPcm16Wav(
    const std::string& path,
    std::vector<std::vector<float>>& outChannels,
    int32_t& outSampleRate,
    std::string& outError) {
    std::ifstream in(path, std::ios::binary);
    if (!in.is_open()) {
        outError = "Cannot open input WAV for source separation: " + path;
        return false;
    }
    char header[12]{};
    in.read(header, 12);
    if (std::memcmp(header, "RIFF", 4) != 0 || std::memcmp(header + 8, "WAVE", 4) != 0) {
        outError = "Unsupported input WAV header.";
        return false;
    }

    uint16_t audioFormat = 0;
    uint16_t numChannels = 0;
    uint32_t sampleRate = 0;
    uint16_t bitsPerSample = 0;
    std::vector<int16_t> interleaved;

    while (in) {
        char chunkId[4]{};
        uint32_t chunkSize = 0;
        in.read(chunkId, 4);
        in.read(reinterpret_cast<char*>(&chunkSize), 4);
        if (!in) break;

        if (std::memcmp(chunkId, "fmt ", 4) == 0 && chunkSize >= 16) {
            in.read(reinterpret_cast<char*>(&audioFormat), 2);
            in.read(reinterpret_cast<char*>(&numChannels), 2);
            in.read(reinterpret_cast<char*>(&sampleRate), 4);
            in.ignore(6);  // byteRate + blockAlign
            in.read(reinterpret_cast<char*>(&bitsPerSample), 2);
            if (chunkSize > 16) in.ignore(chunkSize - 16);
        } else if (std::memcmp(chunkId, "data", 4) == 0) {
            const size_t sampleCount = chunkSize / sizeof(int16_t);
            interleaved.resize(sampleCount);
            in.read(reinterpret_cast<char*>(interleaved.data()), static_cast<std::streamsize>(sampleCount * sizeof(int16_t)));
        } else {
            in.ignore(chunkSize + (chunkSize & 1u));
        }
    }

    if (audioFormat != 1 || bitsPerSample != 16 || numChannels == 0 || sampleRate == 0 || interleaved.empty()) {
        outError = "Input WAV must be non-empty 16-bit PCM.";
        return false;
    }

    const size_t frames = interleaved.size() / numChannels;
    outChannels.assign(numChannels, std::vector<float>(frames));
    for (size_t f = 0; f < frames; ++f) {
        for (uint16_t c = 0; c < numChannels; ++c) {
            outChannels[c][f] = static_cast<float>(interleaved[f * numChannels + c]) / 32768.0f;
        }
    }
    outSampleRate = static_cast<int32_t>(sampleRate);
    return true;
}

bool writePcm16WavStem(
    const std::string& path,
    float* const* channels,
    int32_t numChannels,
    int32_t numSamples,
    int32_t sampleRate) {
    if (!channels || numChannels <= 0 || numSamples <= 0 || sampleRate <= 0) return false;
    std::ofstream out(path, std::ios::binary);
    if (!out.is_open()) return false;

    const uint16_t ch = static_cast<uint16_t>(std::min(numChannels, 2));
    const uint32_t dataBytes = static_cast<uint32_t>(numSamples) * ch * 2u;
    const uint32_t riffSize = 36u + dataBytes;
    const uint32_t byteRate = static_cast<uint32_t>(sampleRate) * ch * 2u;
    const uint16_t blockAlign = ch * 2u;
    const uint16_t pcmFmt = 1u;
    const uint16_t bits = 16u;
    const uint32_t fmtSize = 16u;

    out.write("RIFF", 4);
    out.write(reinterpret_cast<const char*>(&riffSize), 4);
    out.write("WAVEfmt ", 8);
    out.write(reinterpret_cast<const char*>(&fmtSize), 4);
    out.write(reinterpret_cast<const char*>(&pcmFmt), 2);
    out.write(reinterpret_cast<const char*>(&ch), 2);
    out.write(reinterpret_cast<const char*>(&sampleRate), 4);
    out.write(reinterpret_cast<const char*>(&byteRate), 4);
    out.write(reinterpret_cast<const char*>(&blockAlign), 2);
    out.write(reinterpret_cast<const char*>(&bits), 2);
    out.write("data", 4);
    out.write(reinterpret_cast<const char*>(&dataBytes), 4);

    std::vector<int16_t> buf(static_cast<size_t>(std::min(numSamples, 4096)) * ch);
    for (int32_t offset = 0; offset < numSamples; offset += 4096) {
        const int32_t chunk = std::min(4096, numSamples - offset);
        for (int32_t i = 0; i < chunk; ++i) {
            for (uint16_t c = 0; c < ch; ++c) {
                const float v = std::clamp(channels[c][offset + i], -1.0f, 1.0f);
                buf[static_cast<size_t>(i) * ch + c] = static_cast<int16_t>(std::lround(v * 32767.0f));
            }
        }
        out.write(reinterpret_cast<const char*>(buf.data()), static_cast<std::streamsize>(chunk * ch * 2));
    }
    return out.good();
}

}  // namespace

bool runSherpaSourceSeparation(
    const SourceSeparationConfig& config,
    SourceSeparationResult& outResult,
    std::string& outError) {
#if defined(NEXO_HAS_SHERPA) && defined(NEXO_HAS_SHERPA_SOURCE_SEP)
    outResult = {};
    if (!fileNonEmpty(config.input_wav_path)) {
        outError = "Missing input WAV for source separation: " + config.input_wav_path;
        return false;
    }

    std::string vocalsModel;
    std::string accompanimentModel;
    std::string uvrModel;

    // Support both Spleeter 2-stems directory layout (vocals.onnx + accompaniment.onnx) and single UVR model.
    if (fileNonEmpty(config.vocals_model_path) && fileNonEmpty(config.accompaniment_model_path)) {
        vocalsModel = config.vocals_model_path;
        accompanimentModel = config.accompaniment_model_path;
    } else if (fileNonEmpty(config.vocals_model_path)) {
        uvrModel = config.vocals_model_path;
    } else {
        outError = "Missing source separation ONNX model files.";
        return false;
    }

    std::vector<std::vector<float>> channels;
    int32_t sampleRate = 0;
    if (!readPcm16Wav(config.input_wav_path, channels, sampleRate, outError)) {
        return false;
    }

    std::vector<const float*> chPtrs;
    chPtrs.reserve(channels.size());
    for (const auto& ch : channels) {
        chPtrs.push_back(ch.data());
    }

    SherpaOnnxOfflineSourceSeparationConfig ssCfg;
    std::memset(&ssCfg, 0, sizeof(ssCfg));
    if (!uvrModel.empty()) {
        ssCfg.model.uvr.model = uvrModel.c_str();
    } else {
        ssCfg.model.spleeter.vocals = vocalsModel.c_str();
        ssCfg.model.spleeter.accompaniment = accompanimentModel.c_str();
    }
    ssCfg.model.num_threads = std::clamp(config.num_threads, 1, 6);
    ssCfg.model.provider = "cpu";
    ssCfg.model.debug = 0;

    const SherpaOnnxOfflineSourceSeparation* ss =
        SherpaOnnxCreateOfflineSourceSeparation(&ssCfg);
    if (!ss) {
        outError = "Failed to initialize sherpa-onnx source separation engine.";
        return false;
    }

    const SherpaOnnxSourceSeparationOutput* out =
        SherpaOnnxOfflineSourceSeparationProcess(
            ss,
            chPtrs.data(),
            static_cast<int32_t>(chPtrs.size()),
            static_cast<int32_t>(channels[0].size()),
            sampleRate);
    if (!out || out->num_stems < 2 || !out->stems) {
        if (out) SherpaOnnxDestroySourceSeparationOutput(out);
        SherpaOnnxDestroyOfflineSourceSeparation(ss);
        outError = "Source separation returned fewer than 2 stems.";
        return false;
    }

    const std::string vocalsOut = config.output_dir + "/vocals.wav";
    const std::string bgmOut = config.output_dir + "/accompaniment.wav";
    const bool okVoc = writePcm16WavStem(
        vocalsOut, out->stems[0].samples, out->stems[0].num_channels, out->stems[0].n, out->sample_rate);
    const bool okBgm = writePcm16WavStem(
        bgmOut, out->stems[1].samples, out->stems[1].num_channels, out->stems[1].n, out->sample_rate);

    SherpaOnnxDestroySourceSeparationOutput(out);
    SherpaOnnxDestroyOfflineSourceSeparation(ss);

    if (!okVoc || !okBgm) {
        outError = "Failed to write separated vocal/accompaniment WAV files.";
        return false;
    }

    outResult.vocals_wav_path = vocalsOut;
    outResult.accompaniment_wav_path = bgmOut;
    outResult.backend_label = uvrModel.empty() ? "sherpa-onnx Spleeter" : "sherpa-onnx UVR";
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_INFO, "NexoSep", "Source separation succeeded (%s)", outResult.backend_label.c_str());
#endif
    return true;
#else
    (void)config;
    (void)outResult;
    outError = "sherpa-onnx source separation not compiled in this configuration.";
    return false;
#endif
}

}  // namespace nexo::tts
