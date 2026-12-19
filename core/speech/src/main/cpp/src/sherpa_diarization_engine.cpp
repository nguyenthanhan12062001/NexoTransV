#include "tts_engine.h"

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <string>
#include <sys/stat.h>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#endif

#if defined(NEXO_HAS_SHERPA) && defined(NEXO_HAS_SHERPA_DIARIZATION)
#include "sherpa-onnx/c-api/c-api.h"
#endif

namespace nexo::tts {
namespace {

bool fileNonEmpty(const std::string& path) {
    if (path.empty()) return false;
    struct stat st{};
    return stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0;
}

}  // namespace

bool runSherpaDiarization(
    const DiarizationConfig& config,
    std::vector<SpeakerTurnResult>& outTurns,
    std::string& outError) {
#if defined(NEXO_HAS_SHERPA) && defined(NEXO_HAS_SHERPA_DIARIZATION)
    outTurns.clear();
    if (!fileNonEmpty(config.segmentation_model_path)) {
        outError = "Missing speaker segmentation ONNX model: " + config.segmentation_model_path;
        return false;
    }
    if (!fileNonEmpty(config.embedding_model_path)) {
        outError = "Missing speaker embedding ONNX model: " + config.embedding_model_path;
        return false;
    }
    if (!fileNonEmpty(config.pcm16_mono_path)) {
        outError = "Missing 16kHz PCM audio file for diarization: " + config.pcm16_mono_path;
        return false;
    }

    const int32_t sampleRate = config.sample_rate > 0 ? config.sample_rate : 16000;
    const int32_t threads = std::clamp(config.num_threads, 1, 6);

    std::ifstream pcmIn(config.pcm16_mono_path, std::ios::binary | std::ios::ate);
    if (!pcmIn.is_open()) {
        outError = "Cannot open PCM audio file for diarization.";
        return false;
    }
    const std::streamsize byteSize = pcmIn.tellg();
    pcmIn.seekg(0, std::ios::beg);
    const size_t numSamples = static_cast<size_t>(std::max<std::streamsize>(0, byteSize / 2));
    if (numSamples < static_cast<size_t>(sampleRate / 2)) {
        outError = "Audio too short for speaker diarization.";
        return false;
    }

    std::vector<int16_t> raw(numSamples);
    pcmIn.read(reinterpret_cast<char*>(raw.data()), static_cast<std::streamsize>(numSamples * sizeof(int16_t)));
    std::vector<float> samples(numSamples);
    for (size_t i = 0; i < numSamples; ++i) {
        samples[i] = static_cast<float>(raw[i]) / 32768.0f;
    }

    SherpaOnnxOfflineSpeakerDiarizationConfig sdCfg;
    std::memset(&sdCfg, 0, sizeof(sdCfg));
    sdCfg.segmentation.pyannote.model = config.segmentation_model_path.c_str();
    sdCfg.segmentation.num_threads = threads;
    sdCfg.segmentation.provider = "cpu";
    sdCfg.embedding.model = config.embedding_model_path.c_str();
    sdCfg.embedding.num_threads = threads;
    sdCfg.embedding.provider = "cpu";
    sdCfg.clustering.num_clusters = config.num_clusters > 0 ? config.num_clusters : -1;
    sdCfg.clustering.threshold = config.clustering_threshold;
    sdCfg.min_duration_on = 0.3f;
    sdCfg.min_duration_off = 0.5f;

    const SherpaOnnxOfflineSpeakerDiarization* sd =
        SherpaOnnxCreateOfflineSpeakerDiarization(&sdCfg);
    if (!sd) {
        outError = "Failed to initialize sherpa-onnx speaker diarization engine.";
        return false;
    }

    if (config.external_cancelled && config.external_cancelled->load(std::memory_order_acquire)) {
        SherpaOnnxDestroyOfflineSpeakerDiarization(sd);
        outError = "Diarization cancelled.";
        return false;
    }

    const SherpaOnnxOfflineSpeakerDiarizationResult* res =
        SherpaOnnxOfflineSpeakerDiarizationProcess(sd, samples.data(), static_cast<int32_t>(samples.size()));
    if (!res) {
        SherpaOnnxDestroyOfflineSpeakerDiarization(sd);
        outError = "Speaker diarization returned null result.";
        return false;
    }

    const int32_t count = SherpaOnnxOfflineSpeakerDiarizationResultGetNumSegments(res);
    const SherpaOnnxOfflineSpeakerDiarizationSegment* segs =
        SherpaOnnxOfflineSpeakerDiarizationResultSortByStartTime(res);
    if (segs && count > 0) {
        outTurns.reserve(static_cast<size_t>(count));
        for (int32_t i = 0; i < count; ++i) {
            const int64_t startMs = static_cast<int64_t>(segs[i].start * 1000.0f);
            const int64_t endMs = static_cast<int64_t>(segs[i].end * 1000.0f);
            if (endMs > startMs) {
                outTurns.push_back(SpeakerTurnResult{
                    startMs,
                    endMs,
                    "SPK_" + std::to_string(std::max(0, segs[i].speaker)),
                });
            }
        }
        SherpaOnnxOfflineSpeakerDiarizationDestroySegment(segs);
    }

    SherpaOnnxOfflineSpeakerDiarizationDestroyResult(res);
    SherpaOnnxDestroyOfflineSpeakerDiarization(sd);
#ifdef __ANDROID__
    __android_log_print(
        ANDROID_LOG_INFO,
        "NexoDiar",
        "Diarization complete: sr=%d samples=%zu turns=%zu",
        sampleRate,
        numSamples,
        outTurns.size());
#endif
    return true;
#else
    (void)config;
    (void)outTurns;
    outError = "sherpa-onnx speaker diarization not compiled in this configuration.";
    return false;
#endif
}

}  // namespace nexo::tts
