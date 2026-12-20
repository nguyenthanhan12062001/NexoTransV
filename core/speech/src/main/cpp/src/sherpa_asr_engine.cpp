#include "tts_engine.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <deque>
#include <fstream>
#include <numeric>
#include <string>
#include <sys/stat.h>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#endif

#ifdef NEXO_HAS_SHERPA
#include "sherpa-onnx/c-api/c-api.h"
#endif

#ifdef NEXO_HAS_ORT
#include "onnxruntime_c_api.h"
#endif

namespace nexo::tts {
namespace {

void logVadWarn(const std::string& msg) {
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_WARN, "NexoVadAsr", "%s", msg.c_str());
#else
    (void)msg;
#endif
}

void logVadInfo(const std::string& msg) {
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_INFO, "NexoVadAsr", "%s", msg.c_str());
#else
    (void)msg;
#endif
}

bool fileExistsNonEmpty(const std::string& path) {
    if (path.empty()) return false;
    struct stat st{};
    return stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0;
}

std::string toLowerAscii(std::string s) {
    for (char& ch : s) {
        ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
    }
    return s;
}

bool looksLikeJsonOrHtml(const std::string& path) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    std::string prefix(512, '\0');
    in.read(&prefix[0], static_cast<std::streamsize>(prefix.size()));
    prefix.resize(static_cast<size_t>(in.gcount()));
    if (prefix.size() >= 3 &&
        static_cast<unsigned char>(prefix[0]) == 0xEF &&
        static_cast<unsigned char>(prefix[1]) == 0xBB &&
        static_cast<unsigned char>(prefix[2]) == 0xBF) {
        prefix.erase(0, 3);
    }
    size_t pos = 0;
    while (pos < prefix.size() && std::isspace(static_cast<unsigned char>(prefix[pos]))) {
        ++pos;
    }
    if (pos >= prefix.size()) return false;
    const std::string trimmed = toLowerAscii(prefix.substr(pos));

    auto startsWith = [&](const char* lit) {
        const size_t len = std::strlen(lit);
        return trimmed.size() >= len && trimmed.compare(0, len, lit) == 0;
    };

    if (startsWith("<!doctype") ||
        startsWith("<!--") ||
        startsWith("<?xml") ||
        startsWith("<html") ||
        startsWith("<head") ||
        startsWith("<body") ||
        startsWith("<title") ||
        startsWith("<meta") ||
        startsWith("<script") ||
        startsWith("<style") ||
        startsWith("<link") ||
        startsWith("<div") ||
        startsWith("<pre") ||
        startsWith("<center") ||
        startsWith("<error") ||
        startsWith("<h1") ||
        startsWith("<h2") ||
        startsWith("<h3") ||
        startsWith("<p>") ||
        startsWith("<p ")) {
        return true;
    }

    if (trimmed[0] == '{' || trimmed[0] == '[') {
        size_t j = 1;
        while (j < trimmed.size() && std::isspace(static_cast<unsigned char>(trimmed[j]))) {
            ++j;
        }
        if (j < trimmed.size()) {
            const char next = trimmed[j];
            if (trimmed[0] == '{' && (next == '"' || next == '}')) {
                return true;
            }
            if (trimmed[0] == '[' && (next == '"' || next == '{' || next == '[' || next == ']')) {
                return true;
            }
        }
    }
    return false;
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

#ifdef NEXO_HAS_ORT
/**
 * Safe direct ONNX Runtime runner for Silero VAD models (v4, v5, v6, and 16k-fixed).
 * Avoids sherpa-onnx's SileroVadModel::Init calling exit(-1) on model signature variations.
 */
class DirectSileroVad {
public:
    DirectSileroVad() = default;
    ~DirectSileroVad() { release(); }

    bool init(const std::string& modelPath, int32_t sampleRate, int32_t windowSize, std::string& outError) {
        release();
        ort_ = OrtGetApiBase()->GetApi(ORT_API_VERSION);
        if (!ort_) {
            outError = "ONNX Runtime C API unavailable for Silero VAD.";
            return false;
        }
        if (!checkStatus(ort_->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "nexo_silero_vad", &env_), outError)) {
            return false;
        }

        OrtSessionOptions* opts = nullptr;
        if (!checkStatus(ort_->CreateSessionOptions(&opts), outError)) {
            release();
            return false;
        }
        if (!checkStatus(ort_->SetIntraOpNumThreads(opts, 1), outError) ||
            !checkStatus(ort_->SetInterOpNumThreads(opts, 1), outError) ||
            !checkStatus(ort_->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL), outError)) {
            ort_->ReleaseSessionOptions(opts);
            release();
            return false;
        }

        OrtStatus* sessStatus = ort_->CreateSession(env_, modelPath.c_str(), opts, &session_);
        ort_->ReleaseSessionOptions(opts);
        if (!checkStatus(sessStatus, outError)) {
            release();
            return false;
        }

        OrtAllocator* alloc = nullptr;
        if (!checkStatus(ort_->GetAllocatorWithDefaultOptions(&alloc), outError)) {
            release();
            return false;
        }

        size_t inCount = 0;
        size_t outCount = 0;
        if (!checkStatus(ort_->SessionGetInputCount(session_, &inCount), outError) ||
            !checkStatus(ort_->SessionGetOutputCount(session_, &outCount), outError) ||
            inCount < 2 || outCount < 2) {
            outError = "Unsupported Silero VAD ONNX IO count.";
            release();
            return false;
        }

        in_names_.resize(inCount);
        in_types_.assign(inCount, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT);
        in_dims_.resize(inCount);
        for (size_t i = 0; i < inCount; ++i) {
            char* rawName = nullptr;
            if (!checkStatus(ort_->SessionGetInputName(session_, i, alloc, &rawName), outError)) {
                release();
                return false;
            }
            in_names_[i] = rawName ? rawName : "";
            if (rawName) (void)ort_->AllocatorFree(alloc, rawName);

            OrtTypeInfo* typeInfo = nullptr;
            if (checkStatusNoErr(ort_->SessionGetInputTypeInfo(session_, i, &typeInfo)) && typeInfo) {
                const OrtTensorTypeAndShapeInfo* tensorInfo = nullptr;
                if (checkStatusNoErr(ort_->CastTypeInfoToTensorInfo(typeInfo, &tensorInfo)) && tensorInfo) {
                    ONNXTensorElementDataType elemType = ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT;
                    if (checkStatusNoErr(ort_->GetTensorElementType(tensorInfo, &elemType))) {
                        in_types_[i] = elemType;
                    }
                    size_t dimsCount = 0;
                    if (checkStatusNoErr(ort_->GetDimensionsCount(tensorInfo, &dimsCount)) && dimsCount > 0) {
                        in_dims_[i].assign(dimsCount, -1);
                        (void)checkStatusNoErr(ort_->GetDimensions(tensorInfo, in_dims_[i].data(), dimsCount));
                    }
                }
                ort_->ReleaseTypeInfo(typeInfo);
            }
        }

        out_names_.resize(outCount);
        for (size_t i = 0; i < outCount; ++i) {
            char* rawName = nullptr;
            if (!checkStatus(ort_->SessionGetOutputName(session_, i, alloc, &rawName), outError)) {
                release();
                return false;
            }
            out_names_[i] = rawName ? rawName : "";
            if (rawName) (void)ort_->AllocatorFree(alloc, rawName);
        }

        for (size_t i = 0; i < inCount; ++i) {
            const std::string lower = toLowerAscii(in_names_[i]);
            if (lower == "input" || lower == "x") {
                audio_in_idx_ = static_cast<int>(i);
            } else if (lower == "sr" || lower == "sample_rate") {
                sr_in_idx_ = static_cast<int>(i);
            } else if (lower == "state") {
                state_in_idx_ = static_cast<int>(i);
            } else if (lower == "h") {
                h_in_idx_ = static_cast<int>(i);
            } else if (lower == "c") {
                c_in_idx_ = static_cast<int>(i);
            }
        }
        if (audio_in_idx_ < 0) {
            for (size_t i = 0; i < inCount; ++i) {
                if (static_cast<int>(i) != sr_in_idx_ &&
                    static_cast<int>(i) != state_in_idx_ &&
                    static_cast<int>(i) != h_in_idx_ &&
                    static_cast<int>(i) != c_in_idx_ &&
                    in_types_[i] == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
                    audio_in_idx_ = static_cast<int>(i);
                    break;
                }
            }
        }

        for (size_t i = 0; i < outCount; ++i) {
            const std::string lower = toLowerAscii(out_names_[i]);
            if (lower == "output" || lower == "prob") {
                prob_out_idx_ = static_cast<int>(i);
            } else if (lower == "staten" || lower == "state_out" || lower == "state") {
                state_out_idx_ = static_cast<int>(i);
            } else if (lower == "hn") {
                hn_out_idx_ = static_cast<int>(i);
            } else if (lower == "cn") {
                cn_out_idx_ = static_cast<int>(i);
            }
        }
        if (prob_out_idx_ < 0) prob_out_idx_ = 0;

        is_v5_ = (state_in_idx_ >= 0);
        if (is_v5_) {
            if (state_out_idx_ < 0 && outCount >= 2) {
                state_out_idx_ = (prob_out_idx_ == 0) ? 1 : 0;
            }
            if (audio_in_idx_ < 0 || state_out_idx_ < 0) {
                outError = "Unsupported Silero v5/v6 tensor signature.";
                release();
                return false;
            }
            state_shape_ = resolveStateShape(in_dims_[static_cast<size_t>(state_in_idx_)], 128);
            state_.assign(productOf(state_shape_), 0.0f);
        } else {
            if (h_in_idx_ < 0 || c_in_idx_ < 0 || hn_out_idx_ < 0 || cn_out_idx_ < 0 || audio_in_idx_ < 0) {
                outError = "Unsupported Silero VAD tensor signature (expected v4 h/c or v5 state).";
                release();
                return false;
            }
            h_shape_ = resolveStateShape(in_dims_[static_cast<size_t>(h_in_idx_)], 64);
            c_shape_ = resolveStateShape(in_dims_[static_cast<size_t>(c_in_idx_)], 64);
            h_.assign(productOf(h_shape_), 0.0f);
            c_.assign(productOf(c_shape_), 0.0f);
        }

        sample_rate_ = sampleRate > 0 ? sampleRate : 16000;
        window_size_ = windowSize > 0 ? windowSize : 512;

        // Silero v5/v6 expects a trailing context prepended to each 512-sample frame (64 samples @ 16kHz),
        // unless the exported ONNX graph fixes input dim[1] == window_size_.
        const auto& audioDims = in_dims_[static_cast<size_t>(audio_in_idx_)];
        int32_t initialContext = 0;
        if (is_v5_) {
            if (audioDims.size() >= 2 && audioDims[1] == window_size_) {
                initialContext = 0;
            } else if (audioDims.size() >= 2 && audioDims[1] > window_size_) {
                initialContext = static_cast<int32_t>(audioDims[1] - window_size_);
            } else {
                initialContext = (sample_rate_ == 8000) ? 32 : 64;
            }
        }
        context_size_ = std::max<int32_t>(0, initialContext);
        context_buf_.assign(static_cast<size_t>(context_size_), 0.0f);

        // Run a 1-frame silence warm-up probe so shape incompatibilities are caught cleanly at init time.
        std::vector<float> probeFrame(static_cast<size_t>(window_size_), 0.0f);
        float probeProb = 0.0f;
        std::string probeErr;
        if (!processFrame(probeFrame.data(), probeProb, probeErr)) {
            if (is_v5_ && context_size_ > 0) {
                context_size_ = 0;
                context_buf_.clear();
                resetStates();
                probeErr.clear();
                if (!processFrame(probeFrame.data(), probeProb, probeErr)) {
                    outError = probeErr;
                    release();
                    return false;
                }
            } else {
                outError = probeErr;
                release();
                return false;
            }
        }

        resetStates();
        std::fill(context_buf_.begin(), context_buf_.end(), 0.0f);
        logVadInfo(
            std::string("Initialized DirectSileroVad (variant=") + (is_v5_ ? "v5/v6" : "v4") +
            ", ctx=" + std::to_string(context_size_) + ", sr=" + std::to_string(sample_rate_) + ")");
        return true;
    }

    bool processFrame(const float* frameSamples, float& outProb, std::string& outError) {
        if (!ort_ || !session_ || !frameSamples) {
            outError = "Silero VAD session is not initialized.";
            return false;
        }

        OrtMemoryInfo* memInfo = nullptr;
        if (!checkStatus(ort_->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &memInfo), outError)) {
            return false;
        }

        std::vector<float> audioWithCtx;
        audioWithCtx.reserve(static_cast<size_t>(context_size_ + window_size_));
        if (context_size_ > 0) {
            audioWithCtx.insert(audioWithCtx.end(), context_buf_.begin(), context_buf_.end());
        }
        audioWithCtx.insert(audioWithCtx.end(), frameSamples, frameSamples + window_size_);

        std::vector<int64_t> audioShape;
        if (in_dims_[static_cast<size_t>(audio_in_idx_)].size() == 1) {
            audioShape = {static_cast<int64_t>(audioWithCtx.size())};
        } else {
            audioShape = {1, static_cast<int64_t>(audioWithCtx.size())};
        }

        int64_t srInt64 = static_cast<int64_t>(sample_rate_);
        int32_t srInt32 = static_cast<int32_t>(sample_rate_);
        float srFloat = static_cast<float>(sample_rate_);
        std::vector<int64_t> srShape;
        if (sr_in_idx_ >= 0 && !in_dims_[static_cast<size_t>(sr_in_idx_)].empty()) {
            srShape = {1};
        }

        const size_t inCount = in_names_.size();
        const size_t outCount = out_names_.size();
        std::vector<const char*> inPtrs(inCount);
        std::vector<OrtValue*> inVals(inCount, nullptr);
        std::vector<const char*> outPtrs(outCount);
        std::vector<OrtValue*> outVals(outCount, nullptr);

        bool bindOk = true;
        for (size_t i = 0; i < inCount && bindOk; ++i) {
            inPtrs[i] = in_names_[i].c_str();
            OrtStatus* st = nullptr;
            if (static_cast<int>(i) == audio_in_idx_) {
                st = ort_->CreateTensorWithDataAsOrtValue(
                    memInfo,
                    audioWithCtx.data(),
                    audioWithCtx.size() * sizeof(float),
                    audioShape.data(),
                    audioShape.size(),
                    ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT,
                    &inVals[i]);
            } else if (static_cast<int>(i) == state_in_idx_) {
                st = ort_->CreateTensorWithDataAsOrtValue(
                    memInfo,
                    state_.data(),
                    state_.size() * sizeof(float),
                    state_shape_.data(),
                    state_shape_.size(),
                    ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT,
                    &inVals[i]);
            } else if (static_cast<int>(i) == h_in_idx_) {
                st = ort_->CreateTensorWithDataAsOrtValue(
                    memInfo,
                    h_.data(),
                    h_.size() * sizeof(float),
                    h_shape_.data(),
                    h_shape_.size(),
                    ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT,
                    &inVals[i]);
            } else if (static_cast<int>(i) == c_in_idx_) {
                st = ort_->CreateTensorWithDataAsOrtValue(
                    memInfo,
                    c_.data(),
                    c_.size() * sizeof(float),
                    c_shape_.data(),
                    c_shape_.size(),
                    ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT,
                    &inVals[i]);
            } else if (static_cast<int>(i) == sr_in_idx_) {
                const auto dtype = in_types_[i];
                if (dtype == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32) {
                    st = ort_->CreateTensorWithDataAsOrtValue(
                        memInfo, &srInt32, sizeof(int32_t),
                        srShape.empty() ? nullptr : srShape.data(), srShape.size(),
                        ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32, &inVals[i]);
                } else if (dtype == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
                    st = ort_->CreateTensorWithDataAsOrtValue(
                        memInfo, &srFloat, sizeof(float),
                        srShape.empty() ? nullptr : srShape.data(), srShape.size(),
                        ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inVals[i]);
                } else {
                    st = ort_->CreateTensorWithDataAsOrtValue(
                        memInfo, &srInt64, sizeof(int64_t),
                        srShape.empty() ? nullptr : srShape.data(), srShape.size(),
                        ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &inVals[i]);
                }
            } else {
                outError = "Unexpected Silero VAD input tensor: " + in_names_[i];
                bindOk = false;
                break;
            }
            if (!checkStatus(st, outError)) {
                bindOk = false;
            }
        }

        for (size_t i = 0; i < outCount; ++i) {
            outPtrs[i] = out_names_[i].c_str();
        }

        bool runOk = false;
        if (bindOk) {
            OrtStatus* runSt = ort_->Run(
                session_,
                nullptr,
                inPtrs.data(),
                inVals.data(),
                inCount,
                outPtrs.data(),
                outCount,
                outVals.data());
            if (checkStatus(runSt, outError)) {
                if (prob_out_idx_ >= 0 && outVals[static_cast<size_t>(prob_out_idx_)]) {
                    float* probPtr = nullptr;
                    if (checkStatus(ort_->GetTensorMutableData(
                            outVals[static_cast<size_t>(prob_out_idx_)],
                            reinterpret_cast<void**>(&probPtr)), outError) && probPtr) {
                        const float p = probPtr[0];
                        outProb = std::isfinite(p) ? std::clamp(p, 0.0f, 1.0f) : 0.0f;
                        runOk = true;
                    }
                }
                if (runOk) {
                    if (is_v5_) {
                        copyTensorFloats(outVals[static_cast<size_t>(state_out_idx_)], state_);
                    } else {
                        copyTensorFloats(outVals[static_cast<size_t>(hn_out_idx_)], h_);
                        copyTensorFloats(outVals[static_cast<size_t>(cn_out_idx_)], c_);
                    }
                    if (context_size_ > 0 && window_size_ >= context_size_) {
                        std::copy_n(
                            frameSamples + (window_size_ - context_size_),
                            context_size_,
                            context_buf_.begin());
                    }
                }
            }
        }

        for (OrtValue* v : outVals) {
            if (v) ort_->ReleaseValue(v);
        }
        for (OrtValue* v : inVals) {
            if (v) ort_->ReleaseValue(v);
        }
        if (memInfo) ort_->ReleaseMemoryInfo(memInfo);
        return runOk;
    }

    void release() {
        if (ort_) {
            if (session_) {
                ort_->ReleaseSession(session_);
                session_ = nullptr;
            }
            if (env_) {
                ort_->ReleaseEnv(env_);
                env_ = nullptr;
            }
        }
        in_names_.clear();
        in_types_.clear();
        in_dims_.clear();
        out_names_.clear();
        audio_in_idx_ = -1;
        sr_in_idx_ = -1;
        state_in_idx_ = -1;
        h_in_idx_ = -1;
        c_in_idx_ = -1;
        prob_out_idx_ = -1;
        state_out_idx_ = -1;
        hn_out_idx_ = -1;
        cn_out_idx_ = -1;
    }

private:
    static std::vector<int64_t> resolveStateShape(const std::vector<int64_t>& raw, int64_t defaultHidden) {
        if (raw.size() == 3) {
            return {
                raw[0] > 0 ? raw[0] : 2,
                raw[1] > 0 ? raw[1] : 1,
                raw[2] > 0 ? raw[2] : defaultHidden,
            };
        }
        return {2, 1, defaultHidden};
    }

    static size_t productOf(const std::vector<int64_t>& dims) {
        size_t p = 1;
        for (int64_t d : dims) {
            p *= static_cast<size_t>(std::max<int64_t>(1, d));
        }
        return p;
    }

    void resetStates() {
        std::fill(state_.begin(), state_.end(), 0.0f);
        std::fill(h_.begin(), h_.end(), 0.0f);
        std::fill(c_.begin(), c_.end(), 0.0f);
    }

    void copyTensorFloats(OrtValue* val, std::vector<float>& dst) const {
        if (!val || dst.empty()) return;
        OrtTensorTypeAndShapeInfo* info = nullptr;
        if (!checkStatusNoErr(ort_->GetTensorTypeAndShape(val, &info)) || !info) return;
        size_t count = 0;
        if (checkStatusNoErr(ort_->GetTensorShapeElementCount(info, &count)) && count > 0) {
            float* ptr = nullptr;
            if (checkStatusNoErr(ort_->GetTensorMutableData(val, reinterpret_cast<void**>(&ptr))) && ptr) {
                std::copy_n(ptr, std::min(count, dst.size()), dst.begin());
            }
        }
        ort_->ReleaseTensorTypeAndShapeInfo(info);
    }

    bool checkStatus(OrtStatus* st, std::string& outError) const {
        if (!st) return true;
        const char* msg = ort_ ? ort_->GetErrorMessage(st) : nullptr;
        outError = msg ? std::string("Silero VAD ORT error: ") + msg : "Silero VAD ORT error.";
        if (ort_) ort_->ReleaseStatus(st);
        return false;
    }

    bool checkStatusNoErr(OrtStatus* st) const {
        if (!st) return true;
        if (ort_) ort_->ReleaseStatus(st);
        return false;
    }

    const OrtApi* ort_ = nullptr;
    OrtEnv* env_ = nullptr;
    OrtSession* session_ = nullptr;

    std::vector<std::string> in_names_;
    std::vector<ONNXTensorElementDataType> in_types_;
    std::vector<std::vector<int64_t>> in_dims_;
    std::vector<std::string> out_names_;

    int audio_in_idx_ = -1;
    int sr_in_idx_ = -1;
    int state_in_idx_ = -1;
    int h_in_idx_ = -1;
    int c_in_idx_ = -1;
    int prob_out_idx_ = -1;
    int state_out_idx_ = -1;
    int hn_out_idx_ = -1;
    int cn_out_idx_ = -1;

    bool is_v5_ = false;
    int32_t sample_rate_ = 16000;
    int32_t window_size_ = 512;
    int32_t context_size_ = 0;

    std::vector<int64_t> state_shape_;
    std::vector<int64_t> h_shape_;
    std::vector<int64_t> c_shape_;
    std::vector<float> state_;
    std::vector<float> h_;
    std::vector<float> c_;
    std::vector<float> context_buf_;
};
#endif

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
    if (looksLikeJsonOrHtml(config.vad_model_path)) {
        outError = "Invalid Silero VAD model file (JSON/HTML instead of ONNX): " + config.vad_model_path;
        return false;
    }
    if (!fileExistsNonEmpty(config.asr_model_path)) {
        outError = "Missing ASR model file: " + config.asr_model_path;
        return false;
    }
    if (looksLikeJsonOrHtml(config.asr_model_path)) {
        outError = "Invalid ASR model file (JSON/HTML instead of ONNX): " + config.asr_model_path;
        return false;
    }
    if (!fileExistsNonEmpty(config.tokens_path)) {
        outError = "Missing ASR tokens.txt file: " + config.tokens_path;
        return false;
    }
    if (looksLikeJsonOrHtml(config.tokens_path)) {
        outError = "Invalid tokens file (JSON/HTML instead of tokens.txt): " + config.tokens_path;
        return false;
    }
    if (!fileExistsNonEmpty(config.pcm16_mono_path)) {
        outError = "Missing decoded 16kHz PCM audio file: " + config.pcm16_mono_path;
        return false;
    }

    const int32_t sampleRate = config.sample_rate > 0 ? config.sample_rate : 16000;
    struct stat pcmStat{};
    if (stat(config.pcm16_mono_path.c_str(), &pcmStat) != 0 || pcmStat.st_size < static_cast<off_t>(sampleRate)) {
        outError = "Decoded 16kHz PCM audio file is too short or unreadable: " + config.pcm16_mono_path;
        return false;
    }

    const int32_t threads = std::clamp(config.num_threads, 1, 6);
    constexpr int32_t kWindowSize = 512;
    const float threshold = std::clamp(config.vad_threshold, 0.1f, 0.95f);
    const size_t minSilenceSamples = static_cast<size_t>(
        std::clamp(config.min_silence_sec, 0.1f, 2.0f) * static_cast<float>(sampleRate));
    const size_t minSpeechSamples = static_cast<size_t>(
        std::clamp(config.min_speech_sec, 0.1f, 1.5f) * static_cast<float>(sampleRate));
    // Split long continuous speech at natural dips instead of feeding 20s blobs into SenseVoice.
    const size_t softMaxSpeechSamples = static_cast<size_t>(8) * static_cast<size_t>(sampleRate);
    const size_t hardMaxSpeechSamples = static_cast<size_t>(12) * static_cast<size_t>(sampleRate);
    constexpr size_t kPreRollFrames = 4;  // ~128 ms pre-roll so word onsets are preserved.

    auto normalizeSenseVoiceLang = [](const std::string& raw) -> std::string {
        const std::string lower = toLowerAscii(raw);
        if (lower == "zh" || lower == "en" || lower == "ja" || lower == "ko" || lower == "yue" || lower == "auto") {
            return lower;
        }
        return "auto";
    };
    const std::string senseVoiceLang = normalizeSenseVoiceLang(config.language_hint);

    bool useDirectSilero = false;
    std::string sileroInitErr;
#ifdef NEXO_HAS_ORT
    DirectSileroVad directVad;
    useDirectSilero = directVad.init(config.vad_model_path, sampleRate, kWindowSize, sileroInitErr);
    if (!useDirectSilero) {
        logVadWarn("Direct Silero VAD unavailable (" + sileroInitErr + "), falling back to adaptive energy VAD.");
    }
#else
    logVadWarn("NEXO_HAS_ORT disabled; using adaptive energy VAD.");
#endif
    const bool startedWithSilero = useDirectSilero;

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
        recCfg.model_config.sense_voice.language = senseVoiceLang.c_str();
        recCfg.model_config.sense_voice.use_itn = 1;
    }

    const SherpaOnnxOfflineRecognizer* recognizer =
        SherpaOnnxCreateOfflineRecognizer(&recCfg);
    if (!recognizer) {
        outError = "Failed to initialize Sherpa-ONNX offline ASR recognizer.";
        return false;
    }

    std::ifstream pcmIn(config.pcm16_mono_path, std::ios::binary);
    if (!pcmIn.is_open()) {
        SherpaOnnxDestroyOfflineRecognizer(recognizer);
        outError = "Cannot open 16kHz PCM audio stream.";
        return false;
    }

    auto decodeSegment = [&](int64_t startSample, const std::vector<float>& samples) {
        if (samples.size() < minSpeechSamples) return;
        if (config.external_cancelled != nullptr &&
            config.external_cancelled->load(std::memory_order_acquire)) {
            return;
        }
        const SherpaOnnxOfflineStream* stream = SherpaOnnxCreateOfflineStream(recognizer);
        if (!stream) return;

        SherpaOnnxAcceptWaveformOffline(
            stream, sampleRate, samples.data(), static_cast<int32_t>(samples.size()));
        SherpaOnnxDecodeOfflineStream(recognizer, stream);
        const SherpaOnnxOfflineRecognizerResult* res =
            SherpaOnnxGetOfflineStreamResult(stream);
        if (res && res->text) {
            const std::string cleanText = stripSpecialTags(res->text);
            if (!cleanText.empty()) {
                const int64_t startMs = (startSample * 1000LL) / sampleRate;
                const int64_t endMs =
                    ((startSample + static_cast<int64_t>(samples.size())) * 1000LL) / sampleRate;
                if (endMs > startMs) {
                    AsrSegmentResult seg{startMs, endMs, cleanText, {}, {}};
                    if (res->tokens_arr && res->timestamps && res->count > 0) {
                        seg.tokens.reserve(static_cast<size_t>(res->count));
                        seg.timestamps_sec.reserve(static_cast<size_t>(res->count));
                        for (int32_t ti = 0; ti < res->count; ++ti) {
                            const char* tok = res->tokens_arr[ti];
                            seg.tokens.emplace_back(tok ? tok : "");
                            seg.timestamps_sec.push_back(res->timestamps[ti]);
                        }
                    }
                    outSegments.push_back(std::move(seg));
                }
            }
        }
        if (res) SherpaOnnxDestroyOfflineRecognizerResult(res);
        SherpaOnnxDestroyOfflineStream(stream);
    };

    std::vector<int16_t> rawBuf(kWindowSize);
    std::vector<float> floatBuf(kWindowSize);
    std::deque<std::vector<float>> preRoll;
    std::vector<float> activeSamples;
    std::vector<float> activeFrameRms;
    int64_t processedSamples = 0;
    int64_t activeStartSample = 0;
    size_t trailingSilenceSamples = 0;
    size_t totalSpeechFrames = 0;
    size_t totalFrames = 0;
    float globalPeak = 0.0f;
    double globalSumSq = 0.0;
    bool inSpeech = false;
    bool cancelled = false;
    float noiseFloorRms = 0.008f;

    auto flushActiveSegment = [&](bool keepTailPad) {
        if (!inSpeech) return;
        if (!keepTailPad && trailingSilenceSamples > static_cast<size_t>(kWindowSize * 3)) {
            const size_t trim = trailingSilenceSamples - static_cast<size_t>(kWindowSize * 3);
            if (trim < activeSamples.size()) {
                activeSamples.resize(activeSamples.size() - trim);
            }
        }
        decodeSegment(activeStartSample, activeSamples);
        activeSamples.clear();
        activeFrameRms.clear();
        trailingSilenceSamples = 0;
        inSpeech = false;
    };

    // Split at the quietest frame inside the trailing 2 seconds of an overgrown segment
    // so we avoid slicing directly across syllables when music/continuous speech prevents silence.
    auto splitAtQuietestTail = [&]() {
        const size_t searchFrames = std::min(activeFrameRms.size(), static_cast<size_t>((2 * sampleRate) / kWindowSize));
        size_t splitFrame = activeFrameRms.size();
        if (searchFrames >= 4 && activeFrameRms.size() > searchFrames + 4) {
            const size_t beginIdx = activeFrameRms.size() - searchFrames;
            float bestRms = activeFrameRms[beginIdx];
            splitFrame = beginIdx;
            for (size_t i = beginIdx + 1; i < activeFrameRms.size(); ++i) {
                if (activeFrameRms[i] < bestRms) {
                    bestRms = activeFrameRms[i];
                    splitFrame = i;
                }
            }
        }
        const size_t splitSample = std::min(activeSamples.size(), splitFrame * static_cast<size_t>(kWindowSize));
        if (splitSample >= minSpeechSamples && splitSample < activeSamples.size()) {
            std::vector<float> head(activeSamples.begin(), activeSamples.begin() + static_cast<ptrdiff_t>(splitSample));
            std::vector<float> tail(activeSamples.begin() + static_cast<ptrdiff_t>(splitSample), activeSamples.end());
            decodeSegment(activeStartSample, head);
            activeStartSample += static_cast<int64_t>(splitSample);
            activeSamples = std::move(tail);
            if (splitFrame < activeFrameRms.size()) {
                activeFrameRms.erase(activeFrameRms.begin(), activeFrameRms.begin() + static_cast<ptrdiff_t>(splitFrame));
            } else {
                activeFrameRms.clear();
            }
            trailingSilenceSamples = 0;
        } else {
            flushActiveSegment(true);
        }
    };

    while (pcmIn) {
        if (config.external_cancelled != nullptr &&
            config.external_cancelled->load(std::memory_order_acquire)) {
            cancelled = true;
            break;
        }
        pcmIn.read(
            reinterpret_cast<char*>(rawBuf.data()),
            static_cast<std::streamsize>(kWindowSize * sizeof(int16_t)));
        const std::streamsize bytesRead = pcmIn.gcount();
        const int32_t samplesRead = static_cast<int32_t>(bytesRead / sizeof(int16_t));
        if (samplesRead <= 0) break;

        double sumSq = 0.0;
        for (int32_t i = 0; i < samplesRead; ++i) {
            const float s = static_cast<float>(rawBuf[i]) / 32768.0f;
            floatBuf[i] = s;
            const float a = std::fabs(s);
            if (a > globalPeak) globalPeak = a;
            sumSq += static_cast<double>(s) * static_cast<double>(s);
        }
        globalSumSq += sumSq;
        if (samplesRead < kWindowSize) {
            std::fill(floatBuf.begin() + samplesRead, floatBuf.end(), 0.0f);
        }
        const float frameRms = static_cast<float>(std::sqrt(sumSq / static_cast<double>(kWindowSize)));
        totalFrames++;

        bool isSpeechFrame = false;
        float speechProb = 0.0f;
#ifdef NEXO_HAS_ORT
        if (useDirectSilero) {
            std::string runErr;
            if (directVad.processFrame(floatBuf.data(), speechProb, runErr)) {
                isSpeechFrame = (speechProb >= threshold);
            } else {
                logVadWarn("Silero VAD frame error (" + runErr + "), switching to adaptive energy VAD.");
                useDirectSilero = false;
            }
        }
#endif
        if (!useDirectSilero) {
            const float speechTrigger = std::max(0.015f, noiseFloorRms * 2.8f);
            isSpeechFrame = (frameRms >= speechTrigger);
            if (!isSpeechFrame) {
                noiseFloorRms = std::clamp(0.94f * noiseFloorRms + 0.06f * frameRms, 0.002f, 0.08f);
            } else if (inSpeech && activeSamples.size() > static_cast<size_t>(2 * sampleRate)) {
                // Prevent background music deadlock where noiseFloorRms never rises during continuous audio.
                noiseFloorRms = std::clamp(0.992f * noiseFloorRms + 0.008f * frameRms, 0.002f, 0.12f);
            }
        }
        if (isSpeechFrame) totalSpeechFrames++;

        if (isSpeechFrame) {
            if (!inSpeech) {
                inSpeech = true;
                trailingSilenceSamples = 0;
                const int64_t preRollSamples = static_cast<int64_t>(preRoll.size()) * kWindowSize;
                activeStartSample = std::max<int64_t>(0, processedSamples - preRollSamples);
                activeSamples.clear();
                activeFrameRms.clear();
                for (const auto& pf : preRoll) {
                    activeSamples.insert(activeSamples.end(), pf.begin(), pf.end());
                    activeFrameRms.push_back(frameRms);
                }
                preRoll.clear();
            } else {
                trailingSilenceSamples = 0;
            }
            activeSamples.insert(
                activeSamples.end(),
                floatBuf.begin(),
                floatBuf.begin() + samplesRead);
            activeFrameRms.push_back(frameRms);
        } else {
            if (inSpeech) {
                activeSamples.insert(
                    activeSamples.end(),
                    floatBuf.begin(),
                    floatBuf.begin() + samplesRead);
                activeFrameRms.push_back(frameRms);
                trailingSilenceSamples += static_cast<size_t>(samplesRead);
                if (trailingSilenceSamples >= minSilenceSamples) {
                    flushActiveSegment(false);
                }
            } else {
                if (preRoll.size() >= kPreRollFrames) {
                    preRoll.pop_front();
                }
                preRoll.emplace_back(floatBuf.begin(), floatBuf.begin() + samplesRead);
            }
        }

        if (inSpeech) {
            const bool softDipSplit = activeSamples.size() >= softMaxSpeechSamples &&
                (useDirectSilero ? (speechProb < threshold * 0.85f) : (frameRms < noiseFloorRms * 1.9f));
            if (softDipSplit) {
                flushActiveSegment(true);
            } else if (activeSamples.size() >= hardMaxSpeechSamples) {
                splitAtQuietestTail();
            }
        }
        processedSamples += samplesRead;
    }

    if (!cancelled) {
        flushActiveSegment(false);
    }

    SherpaOnnxDestroyOfflineRecognizer(recognizer);

    const double globalRms = processedSamples > 0
        ? std::sqrt(globalSumSq / static_cast<double>(processedSamples))
        : 0.0;
    const double speechRatio = totalFrames > 0
        ? static_cast<double>(totalSpeechFrames) / static_cast<double>(totalFrames)
        : 0.0;
    const int64_t totalDurMs = (processedSamples * 1000LL) / sampleRate;
    logVadInfo(
        "VAD/ASR done: vad=" + std::string(startedWithSilero ? (useDirectSilero ? "silero" : "silero->energy") : "energy") +
        " lang=" + senseVoiceLang +
        " durMs=" + std::to_string(totalDurMs) +
        " peak=" + std::to_string(globalPeak) +
        " rms=" + std::to_string(globalRms) +
        " speechRatio=" + std::to_string(speechRatio) +
        " segments=" + std::to_string(outSegments.size()));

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
