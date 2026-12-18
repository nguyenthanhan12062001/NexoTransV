#include "tts_engine.h"

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <string>
#include <sys/stat.h>
#include <vector>

#ifdef NEXO_HAS_SHERPA
#include "sherpa-onnx/c-api/c-api.h"
#endif

namespace nexo::tts {
namespace {

bool fileExistsNonEmpty(const std::string& path) {
    if (path.empty()) return false;
    struct stat st{};
    return stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0;
}

std::string stripSpecialTags(const std::string& raw) {
    std::string out;
    out.reserve(raw.size());
    size_t i = 0;
    while (i < raw.size()) {
        if (raw[i] == '<' && i + 1 < raw.size() && raw[i + 1] == '|') {
            const size_t close = raw.find("|>", i + 2);
            if (close != std::string::npos) {
                i = close + 2;
                continue;
            }
        }
        out.push_back(raw[i]);
        ++i;
    }
    size_t start = 0;
    while (start < out.size() && std::isspace(static_cast<unsigned char>(out[start]))) ++start;
    size_t end = out.size();
    while (end > start && std::isspace(static_cast<unsigned char>(out[end - 1]))) --end;
    return out.substr(start, end - start);
}

}  // namespace

bool runSherpaVadAsr(
    const VadAsrConfig& config,
    std::vector<AsrSegmentResult>& outSegments,
    std::string& outError) {
#ifdef NEXO_HAS_SHERPA
    outSegments.clear();
    if (!fileExistsNonEmpty(config.vad_model_path)) {
        outError = "Missing Silero VAD model file: " + config.vad_model_path;
        return false;
    }
    if (!fileExistsNonEmpty(config.asr_model_path)) {
        outError = "Missing ASR model file: " + config.asr_model_path;
        return false;
    }
    if (!fileExistsNonEmpty(config.tokens_path)) {
        outError = "Missing ASR tokens.txt file: " + config.tokens_path;
        return false;
    }
    if (!fileExistsNonEmpty(config.pcm16_mono_path)) {
        outError = "Missing decoded 16kHz PCM audio file: " + config.pcm16_mono_path;
        return false;
    }

    const int32_t sampleRate = config.sample_rate > 0 ? config.sample_rate : 16000;
    const int32_t threads = std::clamp(config.num_threads, 1, 6);
    constexpr int32_t kWindowSize = 512;

    SherpaOnnxVadModelConfig vadCfg;
    std::memset(&vadCfg, 0, sizeof(vadCfg));
    vadCfg.silero_vad.model = config.vad_model_path.c_str();
    vadCfg.silero_vad.threshold = std::clamp(config.vad_threshold, 0.1f, 0.95f);
    vadCfg.silero_vad.min_silence_duration = std::clamp(config.min_silence_sec, 0.1f, 2.0f);
    vadCfg.silero_vad.min_speech_duration = std::clamp(config.min_speech_sec, 0.1f, 1.5f);
    vadCfg.silero_vad.window_size = kWindowSize;
    vadCfg.sample_rate = sampleRate;
    vadCfg.num_threads = 1;
    vadCfg.provider = "cpu";
    vadCfg.debug = 0;

    const SherpaOnnxVoiceActivityDetector* vad =
        SherpaOnnxCreateVoiceActivityDetector(&vadCfg, 30.0f);
    if (!vad) {
        outError = "Failed to initialize Silero VAD detector.";
        return false;
    }

    SherpaOnnxOfflineRecognizerConfig recCfg;
    std::memset(&recCfg, 0, sizeof(recCfg));
    recCfg.feat_config.sample_rate = sampleRate;
    recCfg.feat_config.feature_dim = 80;
    recCfg.model_config.tokens = config.tokens_path.c_str();
    recCfg.model_config.num_threads = threads;
    recCfg.model_config.provider = "cpu";
    recCfg.model_config.debug = 0;
    recCfg.decoding_method = "greedy_search";

    if (config.model_kind == "paraformer") {
        recCfg.model_config.paraformer.model = config.asr_model_path.c_str();
    } else {
        recCfg.model_config.sense_voice.model = config.asr_model_path.c_str();
        recCfg.model_config.sense_voice.language = config.language_hint.c_str();
        recCfg.model_config.sense_voice.use_itn = 1;
    }

    const SherpaOnnxOfflineRecognizer* recognizer =
        SherpaOnnxCreateOfflineRecognizer(&recCfg);
    if (!recognizer) {
        SherpaOnnxDestroyVoiceActivityDetector(vad);
        outError = "Failed to initialize Sherpa-ONNX offline ASR recognizer.";
        return false;
    }

    auto drainVadSegments = [&]() {
        while (!SherpaOnnxVoiceActivityDetectorEmpty(vad)) {
            if (config.external_cancelled != nullptr &&
                config.external_cancelled->load(std::memory_order_acquire)) {
                return;
            }
            const SherpaOnnxSpeechSegment* seg = SherpaOnnxVoiceActivityDetectorFront(vad);
            if (!seg) break;

            if (seg->samples && seg->n > 0) {
                const SherpaOnnxOfflineStream* stream = SherpaOnnxCreateOfflineStream(recognizer);
                if (stream) {
                    SherpaOnnxAcceptWaveformOffline(stream, sampleRate, seg->samples, seg->n);
                    SherpaOnnxDecodeOfflineStream(recognizer, stream);
                    const SherpaOnnxOfflineRecognizerResult* res =
                        SherpaOnnxGetOfflineStreamResult(stream);
                    if (res && res->text) {
                        const std::string cleanText = stripSpecialTags(res->text);
                        if (!cleanText.empty()) {
                            const int64_t startMs =
                                (static_cast<int64_t>(seg->start) * 1000LL) / sampleRate;
                            const int64_t endMs =
                                (static_cast<int64_t>(seg->start + seg->n) * 1000LL) / sampleRate;
                            outSegments.push_back(AsrSegmentResult{startMs, endMs, cleanText});
                        }
                    }
                    if (res) SherpaOnnxDestroyOfflineRecognizerResult(res);
                    SherpaOnnxDestroyOfflineStream(stream);
                }
            }
            SherpaOnnxDestroySpeechSegment(seg);
            SherpaOnnxVoiceActivityDetectorPop(vad);
        }
    };

    std::ifstream pcmIn(config.pcm16_mono_path, std::ios::binary);
    if (!pcmIn.is_open()) {
        SherpaOnnxDestroyOfflineRecognizer(recognizer);
        SherpaOnnxDestroyVoiceActivityDetector(vad);
        outError = "Cannot open 16kHz PCM audio stream.";
        return false;
    }

    std::vector<int16_t> rawBuf(kWindowSize);
    std::vector<float> floatBuf(kWindowSize);
    bool cancelled = false;

    while (pcmIn) {
        if (config.external_cancelled != nullptr &&
            config.external_cancelled->load(std::memory_order_acquire)) {
            cancelled = true;
            break;
        }
        pcmIn.read(reinterpret_cast<char*>(rawBuf.data()), static_cast<std::streamsize>(kWindowSize * sizeof(int16_t)));
        const std::streamsize bytesRead = pcmIn.gcount();
        const int32_t samplesRead = static_cast<int32_t>(bytesRead / sizeof(int16_t));
        if (samplesRead <= 0) break;

        for (int32_t i = 0; i < samplesRead; ++i) {
            floatBuf[i] = static_cast<float>(rawBuf[i]) / 32768.0f;
        }
        if (samplesRead < kWindowSize) {
            std::fill(floatBuf.begin() + samplesRead, floatBuf.end(), 0.0f);
        }
        SherpaOnnxVoiceActivityDetectorAcceptWaveform(vad, floatBuf.data(), kWindowSize);
        drainVadSegments();
    }

    if (!cancelled) {
        SherpaOnnxVoiceActivityDetectorFlush(vad);
        drainVadSegments();
    }

    SherpaOnnxDestroyOfflineRecognizer(recognizer);
    SherpaOnnxDestroyVoiceActivityDetector(vad);

    if (cancelled) {
        outError = "VAD/ASR cancelled.";
        return false;
    }
    return true;
#else
    (void)config;
    (void)outSegments;
    outError = "sherpa-onnx native library not compiled in this configuration.";
    return false;
#endif
}

}  // namespace nexo::tts
