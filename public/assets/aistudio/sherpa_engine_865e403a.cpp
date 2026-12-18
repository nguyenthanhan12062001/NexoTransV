#include "tts_engine.h"

#include <algorithm>
#include <cctype>
#include <cstring>
#include <fstream>
#include <sys/stat.h>

#ifdef NEXO_HAS_SHERPA
#include "sherpa-onnx/c-api/c-api.h"
#endif

namespace nexo::tts {
namespace {

bool isRegularNonEmptyFile(const std::string& path) {
    if (path.empty()) return false;
    struct stat st{};
    if (stat(path.c_str(), &st) != 0) return false;
    return S_ISREG(st.st_mode) && st.st_size > 0;
}

bool isValidEspeakDataDir(const std::string& dir) {
    if (dir.empty()) return false;
    static const char* kRequired[] = {"phontab", "phonindex", "phondata", "intonations"};
    for (const char* name : kRequired) {
        if (!isRegularNonEmptyFile(dir + "/" + name)) {
            return false;
        }
    }
    return true;
}

bool looksLikeJsonOrHtml(const std::string& path) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    char ch = 0;
    while (in.get(ch)) {
        if (!std::isspace(static_cast<unsigned char>(ch))) {
            return ch == '{' || ch == '<';
        }
    }
    return false;
}

class SherpaTtsEngine final : public ITtsEngine {
public:
    SherpaTtsEngine(const ModelLoadConfig& config, std::string& outError)
        : config_(config) {
#ifdef NEXO_HAS_SHERPA
        if (config.kind != NativeEngineKind::PIPER && config.kind != NativeEngineKind::KOKORO) {
            outError = "Unsupported engine kind for sherpa-onnx.";
            return;
        }
        if (!isRegularNonEmptyFile(config.model_file)) {
            outError = "Missing or empty ONNX model file: " + config.model_file;
            return;
        }
        if (!isRegularNonEmptyFile(config.tokens_file)) {
            outError = "Missing or empty tokens.txt file: " + config.tokens_file;
            return;
        }
        if (looksLikeJsonOrHtml(config.tokens_file)) {
            outError = "Invalid tokens file (expected tokens.txt, not JSON/HTML): " + config.tokens_file;
            return;
        }

        SherpaOnnxOfflineTtsConfig ttsCfg;
        std::memset(&ttsCfg, 0, sizeof(ttsCfg));

        if (config.kind == NativeEngineKind::PIPER) {
            if (config.espeak_data_dir.empty() && !isRegularNonEmptyFile(config.lexicon_file)) {
                outError = "Missing espeak-ng-data directory for Piper TTS.";
                return;
            }
            if (!config.espeak_data_dir.empty() && !isValidEspeakDataDir(config.espeak_data_dir)) {
                outError = "Incomplete or invalid espeak-ng-data directory: " + config.espeak_data_dir;
                return;
            }
            ttsCfg.model.vits.model = config.model_file.c_str();
            ttsCfg.model.vits.lexicon = config.lexicon_file.c_str();
            ttsCfg.model.vits.tokens = config.tokens_file.c_str();
            ttsCfg.model.vits.data_dir = config.espeak_data_dir.c_str();
            ttsCfg.model.vits.noise_scale = std::clamp(config.noise_scale, 0.05f, 1.5f);
            ttsCfg.model.vits.noise_scale_w = std::clamp(config.noise_scale_w, 0.05f, 1.5f);
            ttsCfg.model.vits.length_scale = 1.0f;
        } else {
            if (!isRegularNonEmptyFile(config.voices_file)) {
                outError = "Missing or empty Kokoro voices.bin file: " + config.voices_file;
                return;
            }
            if (!config.espeak_data_dir.empty() && !isValidEspeakDataDir(config.espeak_data_dir)) {
                outError = "Incomplete or invalid espeak-ng-data directory: " + config.espeak_data_dir;
                return;
            }
            ttsCfg.model.kokoro.model = config.model_file.c_str();
            ttsCfg.model.kokoro.voices = config.voices_file.c_str();
            ttsCfg.model.kokoro.tokens = config.tokens_file.c_str();
            ttsCfg.model.kokoro.data_dir = config.espeak_data_dir.c_str();
            ttsCfg.model.kokoro.dict_dir = "";
            ttsCfg.model.kokoro.lexicon = config.lexicon_file.c_str();
            // sherpa-onnx v1.11.5 Kokoro C API does not include `lang` (added in v1.12.2+);
            // lexicon (us-en/gb-en) + espeak-ng-data handle Kokoro v1.0 multi-speaker English.
            ttsCfg.model.kokoro.length_scale = 1.0f;
        }

        ttsCfg.model.num_threads = config.num_threads > 0 ? config.num_threads : 4;
#ifdef NDEBUG
        ttsCfg.model.debug = 0;
#else
        ttsCfg.model.debug = 1;
#endif
        // Prebuilt Android ORT static archive runs on CPU EP; avoid NNAPI crashes on VITS/Kokoro dynamic shapes.
        ttsCfg.model.provider = "cpu";
        ttsCfg.max_num_sentences = 1;
        ttsCfg.silence_scale = 1.0f;

        tts_ = SherpaOnnxCreateOfflineTts(&ttsCfg);
        if (!tts_) {
            outError = "Failed to initialize sherpa-onnx TTS session for model: " + config.model_file;
            return;
        }
        const int32_t reportedRate = SherpaOnnxOfflineTtsSampleRate(tts_);
        sample_rate_ = reportedRate > 0 ? reportedRate : 22050;
        backend_name_ = "sherpa-onnx (CPU)";
#else
        (void)config;
        outError = "sherpa-onnx native library not compiled in this configuration.";
#endif
    }

    ~SherpaTtsEngine() override {
#ifdef NEXO_HAS_SHERPA
        if (tts_) {
            SherpaOnnxDestroyOfflineTts(tts_);
            tts_ = nullptr;
        }
#endif
    }

    bool isValid() const {
#ifdef NEXO_HAS_SHERPA
        return tts_ != nullptr;
#else
        return false;
#endif
    }

    int32_t sampleRate() const override { return sample_rate_; }
    std::string activeBackendName() const override { return backend_name_; }

    bool synthesize(SynthesisRequest& request, const AudioChunkCallback& onChunk, std::string& outError) override {
#ifdef NEXO_HAS_SHERPA
        if (!tts_) {
            outError = "Engine is not initialized.";
            return false;
        }
        if (request.isCancelled()) {
            outError = "Synthesis cancelled.";
            return false;
        }
        if (request.text.empty()) {
            return true;
        }

        struct CallbackCtx {
            SynthesisRequest* req;
            const AudioChunkCallback* cb;
            int32_t rate;
            bool aborted = false;
        } ctx{&request, &onChunk, sample_rate_, false};

        auto trampoline = [](const float* samples, int32_t n, void* arg) -> int32_t {
            auto* c = static_cast<CallbackCtx*>(arg);
            if (c->req->isCancelled()) {
                c->aborted = true;
                return 0;
            }
            if (samples && n > 0) {
                if (!(*(c->cb))(samples, n, c->rate)) {
                    c->aborted = true;
                    return 0;
                }
            }
            return 1;
        };

        const float clampedSpeed = std::clamp(request.speed, 0.25f, 4.0f);
        const int32_t speakerId = std::max(0, request.speaker_id);
        const SherpaOnnxGeneratedAudio* audio = SherpaOnnxOfflineTtsGenerateWithCallbackWithArg(
            tts_,
            request.text.c_str(),
            speakerId,
            clampedSpeed,
            trampoline,
            &ctx);

        if (audio) {
            SherpaOnnxDestroyOfflineTtsGeneratedAudio(audio);
        } else if (!ctx.aborted && !request.isCancelled()) {
            outError = "sherpa-onnx failed to generate audio for input text.";
            return false;
        }
        if (ctx.aborted || request.isCancelled()) {
            outError = "Synthesis cancelled.";
            return false;
        }
        return true;
#else
        (void)request;
        (void)onChunk;
        outError = "sherpa-onnx not enabled.";
        return false;
#endif
    }

private:
    ModelLoadConfig config_;
    int32_t sample_rate_ = 22050;
    std::string backend_name_ = "CPU";
#ifdef NEXO_HAS_SHERPA
    const SherpaOnnxOfflineTts* tts_ = nullptr;
#endif
};

}  // namespace

std::unique_ptr<ITtsEngine> createSherpaEngine(const ModelLoadConfig& config, std::string& outError) {
    auto engine = std::make_unique<SherpaTtsEngine>(config, outError);
    if (!engine->isValid()) return nullptr;
    return engine;
}

}  // namespace nexo::tts
