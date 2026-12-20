#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace nexo::tts {

enum class NativeEngineKind : int32_t {
    PIPER = 0,
    KOKORO = 1,
    VIENEU_TURBO = 2,
    VIENEU_NANO = 3,
};

struct HardwareInfo {
    int total_cores = 1;
    int big_cores = 1;
    int recommended_threads = 2;
    bool gpu_supported = false;
    std::string gpu_name;
    std::string vulkan_version = "unknown";
};

struct ModelLoadConfig {
    NativeEngineKind kind = NativeEngineKind::PIPER;
    std::string model_dir;
    std::string model_file;
    std::string tokens_file;
    std::string lexicon_file;
    std::string voices_file;
    std::string espeak_data_dir;
    std::string codec_file;
    int num_threads = 4;
    bool use_gpu = false;
    float noise_scale = 0.667f;
    float noise_scale_w = 0.8f;
};

struct SynthesisRequest {
    std::string text;
    float speed = 1.0f;
    float noise_scale = 0.667f;
    int32_t speaker_id = 0;
    std::string voice_key;
    int32_t top_k = 50;
    float top_p = 0.95f;
    float temperature = 0.8f;
    std::string reference_audio_path;
    const std::atomic<bool>* external_cancelled = nullptr;

    bool isCancelled() const {
        return external_cancelled != nullptr &&
               external_cancelled->load(std::memory_order_acquire);
    }
};

using AudioChunkCallback = std::function<bool(const float* samples, int32_t count, int32_t sampleRate)>;

class ITtsEngine {
public:
    virtual ~ITtsEngine() = default;
    virtual int32_t sampleRate() const = 0;
    virtual std::string activeBackendName() const = 0;
    virtual bool synthesize(
        SynthesisRequest& request,
        const AudioChunkCallback& onChunk,
        std::string& outError) = 0;
};

struct VadAsrConfig {
    std::string vad_model_path;
    std::string asr_model_path;
    std::string tokens_path;
    std::string model_kind = "sensevoice";  // "sensevoice" or "paraformer"
    std::string language_hint = "zh";
    std::string pcm16_mono_path;
    int32_t sample_rate = 16000;
    int32_t num_threads = 4;
    float vad_threshold = 0.50f;
    float min_silence_sec = 0.45f;
    float min_speech_sec = 0.25f;
    const std::atomic<bool>* external_cancelled = nullptr;
};

struct AsrSegmentResult {
    int64_t start_ms = 0;
    int64_t end_ms = 0;
    std::string text;
    std::vector<std::string> tokens;
    std::vector<float> timestamps_sec;
};

struct TranslationLlmRequest {
    std::string model_path;
    std::string source_language = "Chinese";
    std::string target_language = "Vietnamese";
    std::vector<std::string> source_texts;
    int32_t num_threads = 4;
    bool use_gpu = false;
    const std::atomic<bool>* external_cancelled = nullptr;
};

HardwareInfo probeHardwareCapabilities();
void ensureLlamaBackendInitialized();

std::unique_ptr<ITtsEngine> createSherpaEngine(const ModelLoadConfig& config, std::string& outError);
std::unique_ptr<ITtsEngine> createVieNeuEngine(const ModelLoadConfig& config, std::string& outError);

bool runSherpaVadAsr(
    const VadAsrConfig& config,
    std::vector<AsrSegmentResult>& outSegments,
    std::string& outError);

bool translateBatchWithLlama(
    const TranslationLlmRequest& request,
    std::vector<std::string>& outTranslations,
    std::string& outError);

void releaseTranslatorCache();

struct DiarizationConfig {
    std::string segmentation_model_path;
    std::string embedding_model_path;
    std::string pcm16_mono_path;
    int32_t sample_rate = 16000;
    int32_t num_threads = 4;
    int32_t num_clusters = -1;
    float clustering_threshold = 0.5f;
    const std::atomic<bool>* external_cancelled = nullptr;
};

struct SpeakerTurnResult {
    int64_t start_ms = 0;
    int64_t end_ms = 0;
    std::string speaker_label;
};

struct SourceSeparationConfig {
    std::string vocals_model_path;
    std::string accompaniment_model_path;
    std::string input_wav_path;
    std::string output_dir;
    int32_t num_threads = 4;
    const std::atomic<bool>* external_cancelled = nullptr;
};

struct SourceSeparationResult {
    std::string vocals_wav_path;
    std::string accompaniment_wav_path;
    std::string backend_label;
};

bool runSherpaDiarization(
    const DiarizationConfig& config,
    std::vector<SpeakerTurnResult>& outTurns,
    std::string& outError);

bool runSherpaSourceSeparation(
    const SourceSeparationConfig& config,
    SourceSeparationResult& outResult,
    std::string& outError);

}  // namespace nexo::tts
