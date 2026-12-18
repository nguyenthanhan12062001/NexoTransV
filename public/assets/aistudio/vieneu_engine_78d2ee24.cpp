#include "tts_engine.h"

#include <algorithm>
#include <cctype>
#include <climits>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <memory>
#include <sstream>
#include <string>
#include <sys/stat.h>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#endif

#ifdef NEXO_HAS_LLAMA
#include "ggml-backend.h"
#include "llama.h"
#endif

#ifdef NEXO_HAS_ORT
#include "onnxruntime_c_api.h"
#endif

namespace nexo::tts {
namespace {

constexpr int32_t kTurboSampleRate = 48000;
constexpr int32_t kNanoSampleRate = 24000;
constexpr int kDefaultTurboCtx = 2048;
constexpr int kDefaultBatch = 256;
constexpr int kMaxSpeechFrames = 1024;
constexpr int64_t kEncoderPadCode = 455;

bool abortRequested(void* userData) {
    auto* req = static_cast<const SynthesisRequest*>(userData);
    return req != nullptr && req->isCancelled();
}

long readAvailableRamMb() {
    std::ifstream in("/proc/meminfo");
    if (!in.is_open()) return 0L;
    std::string key;
    long valueKb = 0L;
    std::string unit;
    while (in >> key >> valueKb >> unit) {
        if (key == "MemAvailable:") {
            return valueKb / 1024L;
        }
    }
    return 0L;
}

int chooseTurboContextSize(int trainCtx, int64_t modelBytes, long availRamMb) {
    int cap = kDefaultTurboCtx;
    if (modelBytes >= 480LL * 1024LL * 1024LL) {
        if (availRamMb > 0 && availRamMb < 1400L) {
            cap = 1024;
        } else if (availRamMb > 0 && availRamMb < 2200L) {
            cap = 1536;
        }
    } else if (availRamMb > 0 && availRamMb < 1000L) {
        cap = 1024;
    }
    if (trainCtx > 0) {
        cap = std::min(cap, trainCtx);
    }
    return std::max(512, cap);
}

struct TurboSpeakerReference {
    std::string ref_text;
    std::vector<int64_t> ref_codes;
};

void skipJsonWs(const std::string& s, size_t& pos) {
    while (pos < s.size() && std::isspace(static_cast<unsigned char>(s[pos]))) {
        ++pos;
    }
}

bool parseJsonStringAt(const std::string& s, size_t& pos, std::string& out) {
    skipJsonWs(s, pos);
    if (pos >= s.size() || s[pos] != '"') return false;
    ++pos;
    out.clear();
    while (pos < s.size()) {
        const char ch = s[pos++];
        if (ch == '"') return true;
        if (ch == '\\' && pos < s.size()) {
            const char esc = s[pos++];
            switch (esc) {
                case '"': out.push_back('"'); break;
                case '\\': out.push_back('\\'); break;
                case '/': out.push_back('/'); break;
                case 'b': out.push_back('\b'); break;
                case 'f': out.push_back('\f'); break;
                case 'n': out.push_back('\n'); break;
                case 'r': out.push_back('\r'); break;
                case 't': out.push_back('\t'); break;
                default: out.push_back(esc); break;
            }
        } else {
            out.push_back(ch);
        }
    }
    return false;
}

void skipJsonValueAt(const std::string& s, size_t& pos);

void skipJsonArrayOrObject(const std::string& s, size_t& pos, char openCh, char closeCh) {
    if (pos >= s.size() || s[pos] != openCh) return;
    ++pos;
    int depth = 1;
    while (pos < s.size() && depth > 0) {
        const char ch = s[pos];
        if (ch == '"') {
            std::string ignored;
            if (!parseJsonStringAt(s, pos, ignored)) break;
            continue;
        }
        if (ch == openCh) ++depth;
        else if (ch == closeCh) --depth;
        ++pos;
    }
}

void skipJsonValueAt(const std::string& s, size_t& pos) {
    skipJsonWs(s, pos);
    if (pos >= s.size()) return;
    const char ch = s[pos];
    if (ch == '"') {
        std::string ignored;
        parseJsonStringAt(s, pos, ignored);
    } else if (ch == '{') {
        skipJsonArrayOrObject(s, pos, '{', '}');
    } else if (ch == '[') {
        skipJsonArrayOrObject(s, pos, '[', ']');
    } else {
        while (pos < s.size() && s[pos] != ',' && s[pos] != '}' && s[pos] != ']') {
            ++pos;
        }
    }
}

void parseIntArrayRecursive(const std::string& s, size_t& pos, std::vector<int64_t>& out) {
    skipJsonWs(s, pos);
    if (pos >= s.size() || s[pos] != '[') return;
    ++pos;
    while (pos < s.size()) {
        skipJsonWs(s, pos);
        if (pos >= s.size()) break;
        if (s[pos] == ']') {
            ++pos;
            return;
        }
        if (s[pos] == ',') {
            ++pos;
            continue;
        }
        if (s[pos] == '[') {
            parseIntArrayRecursive(s, pos, out);
            continue;
        }
        char* endPtr = nullptr;
        const long long val = std::strtoll(s.c_str() + pos, &endPtr, 10);
        if (endPtr != s.c_str() + pos) {
            if (val >= 0) out.push_back(static_cast<int64_t>(val));
            pos = static_cast<size_t>(endPtr - s.c_str());
        } else {
            ++pos;
        }
    }
}

bool extractRefFromObjectSpan(
    const std::string& jsonText,
    size_t objStart,
    size_t objEnd,
    TurboSpeakerReference& outRef) {
    if (objStart >= objEnd || objEnd > jsonText.size()) return false;
    size_t pos = objStart;
    skipJsonWs(jsonText, pos);
    if (pos >= objEnd || jsonText[pos] != '{') return false;
    ++pos;

    std::string refText;
    std::vector<int64_t> refCodes;

    while (pos < objEnd) {
        skipJsonWs(jsonText, pos);
        if (pos >= objEnd || jsonText[pos] == '}') break;
        if (jsonText[pos] == ',') {
            ++pos;
            continue;
        }
        std::string key;
        if (!parseJsonStringAt(jsonText, pos, key)) break;
        skipJsonWs(jsonText, pos);
        if (pos >= objEnd || jsonText[pos] != ':') break;
        ++pos;
        skipJsonWs(jsonText, pos);

        if ((key == "ref_text" || key == "text") && pos < objEnd && jsonText[pos] == '"') {
            parseJsonStringAt(jsonText, pos, refText);
        } else if ((key == "ref_codes" || key == "codes" || key == "speech_codes") &&
                   pos < objEnd && jsonText[pos] == '[') {
            refCodes.clear();
            parseIntArrayRecursive(jsonText, pos, refCodes);
        } else {
            skipJsonValueAt(jsonText, pos);
        }
    }

    if (refCodes.empty()) return false;
    outRef.ref_text = refText;
    outRef.ref_codes = std::move(refCodes);
    return true;
}

bool extractNthOrNamedPreset(
    const std::string& jsonText,
    size_t mapStart,
    int targetIdx,
    const std::string& preferredKey,
    TurboSpeakerReference& outRef) {
    size_t pos = mapStart;
    skipJsonWs(jsonText, pos);
    if (pos >= jsonText.size() || jsonText[pos] != '{') return false;
    ++pos;

    int idx = 0;
    TurboSpeakerReference firstValid;
    bool hasFirstValid = false;

    while (pos < jsonText.size()) {
        skipJsonWs(jsonText, pos);
        if (pos >= jsonText.size() || jsonText[pos] == '}') break;
        if (jsonText[pos] == ',') {
            ++pos;
            continue;
        }
        std::string key;
        if (!parseJsonStringAt(jsonText, pos, key)) break;
        skipJsonWs(jsonText, pos);
        if (pos >= jsonText.size() || jsonText[pos] != ':') break;
        ++pos;
        skipJsonWs(jsonText, pos);

        if (pos < jsonText.size() && jsonText[pos] == '{') {
            const size_t subStart = pos;
            skipJsonArrayOrObject(jsonText, pos, '{', '}');
            const size_t subEnd = pos;
            TurboSpeakerReference cand;
            if (extractRefFromObjectSpan(jsonText, subStart, subEnd, cand)) {
                if (!hasFirstValid) {
                    firstValid = cand;
                    hasFirstValid = true;
                }
                if ((!preferredKey.empty() && key == preferredKey) ||
                    idx == targetIdx ||
                    key == std::to_string(targetIdx)) {
                    outRef = std::move(cand);
                    return true;
                }
                ++idx;
            }
        } else {
            skipJsonValueAt(jsonText, pos);
        }
    }

    if (hasFirstValid) {
        outRef = std::move(firstValid);
        return true;
    }
    return false;
}

TurboSpeakerReference loadTurboSpeakerReference(
    const std::string& modelDir,
    const std::string& voicesFile,
    const std::string& refAudioOrJsonPath,
    int speakerId) {
    TurboSpeakerReference result;
    std::vector<std::string> candidates;
    if (refAudioOrJsonPath.size() > 5 &&
        refAudioOrJsonPath.compare(refAudioOrJsonPath.size() - 5, 5, ".json") == 0) {
        candidates.push_back(refAudioOrJsonPath);
    }
    if (!voicesFile.empty()) candidates.push_back(voicesFile);
    if (!modelDir.empty()) {
        candidates.push_back(modelDir + "/voices_turbo.json");
        candidates.push_back(modelDir + "/voices.json");
    }

    for (const auto& path : candidates) {
        struct stat st{};
        if (path.empty() || stat(path.c_str(), &st) != 0 || st.st_size <= 2 || st.st_size > 16 * 1024 * 1024) {
            continue;
        }
        std::ifstream in(path);
        if (!in.is_open()) continue;
        std::ostringstream ss;
        ss << in.rdbuf();
        const std::string content = ss.str();

        // 1) Direct { "ref_text": ..., "ref_codes": [...] }
        if (extractRefFromObjectSpan(content, 0, content.size(), result)) {
            return result;
        }

        // 2) Preset bundle { "default_voice": "...", "presets": { ... } }
        const size_t presetsKeyPos = content.find("\"presets\"");
        if (presetsKeyPos != std::string::npos) {
            const size_t bracePos = content.find('{', presetsKeyPos);
            if (bracePos != std::string::npos &&
                extractNthOrNamedPreset(content, bracePos, std::max(0, speakerId), "", result)) {
                return result;
            }
        }

        // 3) Flat map { "0": { ... }, "1": { ... } }
        if (extractNthOrNamedPreset(content, 0, std::max(0, speakerId), "", result)) {
            return result;
        }
    }
    return result;
}

std::string buildTurboPrompt(const std::string& inputText, const TurboSpeakerReference& ref) {
    if (inputText.find("<|TEXT_PROMPT_START|>") != std::string::npos) {
        if (inputText.find("<|SPEECH_GENERATION_START|>") != std::string::npos) {
            return inputText;
        }
        return inputText + "<|SPEECH_GENERATION_START|>";
    }

    std::string prompt = "user: Convert the text to speech:<|TEXT_PROMPT_START|>";
    if (!ref.ref_text.empty()) {
        prompt += ref.ref_text;
        prompt.push_back(' ');
    }
    prompt += inputText;
    prompt += "<|TEXT_PROMPT_END|>\nassistant:<|SPEECH_GENERATION_START|>";
    for (int64_t code : ref.ref_codes) {
        if (code >= 0) {
            prompt += "<|speech_";
            prompt += std::to_string(code);
            prompt += "|>";
        }
    }
    return prompt;
}

bool parseSpeechTokenId(const std::string& piece, int64_t& outCode) {
    const char* kPrefix = "<|speech_";
    constexpr size_t kPrefixLen = 9;
    if (piece.size() <= kPrefixLen + 2) return false;
    if (piece.compare(0, kPrefixLen, kPrefix) != 0) return false;
    const size_t closePos = piece.find("|>", kPrefixLen);
    if (closePos == std::string::npos || closePos == kPrefixLen) return false;
    char* endPtr = nullptr;
    const std::string numStr = piece.substr(kPrefixLen, closePos - kPrefixLen);
    const long long val = std::strtoll(numStr.c_str(), &endPtr, 10);
    if (endPtr == numStr.c_str() || *endPtr != '\0' || val < 0) return false;
    outCode = static_cast<int64_t>(val);
    return true;
}

size_t effectivePhonemeChars(const std::string& text) {
    size_t count = 0;
    size_t i = 0;
    while (i < text.size()) {
        if (text[i] == '<') {
            const size_t close = text.find('>', i + 1);
            if (close != std::string::npos && close - i < 24) {
                i = close + 1;
                continue;
            }
        }
        ++count;
        ++i;
    }
    return count;
}

int computeTurboSpeechBudget(const std::string& inputText, int numCodebooks, int ctxSize, int promptTokens) {
    const int availCtx = std::max(0, ctxSize - promptTokens - 4);
    const int vq = std::max(1, numCodebooks);
    const size_t effLen = effectivePhonemeChars(inputText);
    const int frameCap = std::min(kMaxSpeechFrames, 24 + static_cast<int>(std::ceil(2.2 * static_cast<double>(effLen))));
    const int desiredTokens = std::max(32, frameCap * vq + 16);
    return std::min(availCtx, std::min(kMaxSpeechFrames * vq, desiredTokens));
}

void applyEdgeFade(std::vector<float>& pcm, int32_t sampleRate) {
    if (pcm.empty() || sampleRate <= 0) return;
    const size_t fadeSamples = std::min<size_t>(pcm.size() / 4, static_cast<size_t>(sampleRate / 250));
    for (size_t i = 0; i < fadeSamples; ++i) {
        const float gain = static_cast<float>(i + 1) / static_cast<float>(fadeSamples);
        pcm[i] *= gain;
        pcm[pcm.size() - 1 - i] *= gain;
    }
}

#ifdef NEXO_HAS_ORT
class MossCodecDecoder {
public:
    MossCodecDecoder() = default;
    ~MossCodecDecoder() { release(); }

    int numCodebooks() const { return std::max(1, num_codebooks_); }

    bool init(const std::string& codecPath, int numThreads, std::string& outError) {
        ort_ = OrtGetApiBase()->GetApi(ORT_API_VERSION);
        if (!ort_) {
            outError = "ONNX Runtime C API unavailable for MOSS Audio Tokenizer Nano codec.";
            return false;
        }
        struct stat st{};
        if (codecPath.empty() || stat(codecPath.c_str(), &st) != 0 || st.st_size < 4096) {
            outError = "Missing MOSS Audio Tokenizer Nano 48kHz codec ONNX file: " + codecPath;
            return false;
        }

        if (!checkStatus(ort_->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "nexo_moss_codec", &env_), outError)) {
            return false;
        }

        OrtSessionOptions* opts = nullptr;
        if (!checkStatus(ort_->CreateSessionOptions(&opts), outError)) {
            release();
            return false;
        }
        if (!checkStatus(ort_->SetIntraOpNumThreads(opts, std::clamp(numThreads, 1, 8)), outError) ||
            !checkStatus(ort_->SetInterOpNumThreads(opts, 1), outError) ||
            !checkStatus(ort_->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL), outError)) {
            ort_->ReleaseSessionOptions(opts);
            release();
            return false;
        }

        OrtStatus* sessStatus = ort_->CreateSession(env_, codecPath.c_str(), opts, &session_);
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
            inCount < 1 || outCount < 1) {
            outError = "Invalid MOSS codec ONNX IO signature.";
            release();
            return false;
        }

        char* rawInName = nullptr;
        char* rawOutName = nullptr;
        if (!checkStatus(ort_->SessionGetInputName(session_, 0, alloc, &rawInName), outError) ||
            !checkStatus(ort_->SessionGetOutputName(session_, 0, alloc, &rawOutName), outError)) {
            if (rawInName) (void)ort_->AllocatorFree(alloc, rawInName);
            if (rawOutName) (void)ort_->AllocatorFree(alloc, rawOutName);
            release();
            return false;
        }
        input_name_ = rawInName;
        output_name_ = rawOutName;
        (void)ort_->AllocatorFree(alloc, rawInName);
        (void)ort_->AllocatorFree(alloc, rawOutName);

        OrtTypeInfo* typeInfo = nullptr;
        if (checkStatus(ort_->SessionGetInputTypeInfo(session_, 0, &typeInfo), outError) && typeInfo) {
            const OrtTensorTypeAndShapeInfo* tensorInfo = nullptr;
            std::string ignoreErr;
            if (checkStatus(ort_->CastTypeInfoToTensorInfo(typeInfo, &tensorInfo), ignoreErr) && tensorInfo) {
                ONNXTensorElementDataType elemType = ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64;
                if (checkStatus(ort_->GetTensorElementType(tensorInfo, &elemType), ignoreErr)) {
                    input_elem_type_ = elemType;
                }
                size_t dims = 0;
                if (checkStatus(ort_->GetDimensionsCount(tensorInfo, &dims), ignoreErr) && dims > 0) {
                    input_rank_ = static_cast<int>(dims);
                    input_dims_.assign(dims, -1);
                    (void)checkStatus(ort_->GetDimensions(tensorInfo, input_dims_.data(), dims), ignoreErr);
                }
            }
            ort_->ReleaseTypeInfo(typeInfo);
        }

        // Infer codebook layout from static axis: (1, n_vq, T) vs (1, T, n_vq) vs (1, 1, T).
        num_codebooks_ = 1;
        time_last_axis_ = true;
        if (input_rank_ == 3 && input_dims_.size() == 3) {
            if (input_dims_[1] > 1 && input_dims_[2] <= 0) {
                num_codebooks_ = static_cast<int>(input_dims_[1]);
                time_last_axis_ = true;
            } else if (input_dims_[2] > 1 && input_dims_[1] <= 0) {
                num_codebooks_ = static_cast<int>(input_dims_[2]);
                time_last_axis_ = false;
            }
        } else if (input_rank_ == 2 && input_dims_.size() == 2) {
            if (input_dims_[1] > 1 && input_dims_[0] <= 0) {
                num_codebooks_ = static_cast<int>(input_dims_[1]);
                time_last_axis_ = false;
            } else if (input_dims_[0] > 1 && input_dims_[1] <= 0) {
                num_codebooks_ = static_cast<int>(input_dims_[0]);
                time_last_axis_ = true;
            }
        }
        return true;
    }

    bool decode(const std::vector<int64_t>& rawSpeechCodes, std::vector<float>& outPcm, std::string& outError) const {
        if (!ort_ || !session_) {
            outError = "MOSS codec session is not initialized.";
            return false;
        }
        if (rawSpeechCodes.empty()) {
            outError = "No speech tokens generated for MOSS 48kHz codec.";
            return false;
        }

        const int vq = std::max(1, num_codebooks_);
        size_t totalFrames = rawSpeechCodes.size() / static_cast<size_t>(vq);
        if (totalFrames == 0) {
            outError = "Incomplete MOSS speech token frame generated.";
            return false;
        }

        // Strip trailing MOSS encoder pad frame (codebook-0 == 455) if there is more than one frame.
        if (totalFrames > 1 && rawSpeechCodes[(totalFrames - 1) * static_cast<size_t>(vq)] == kEncoderPadCode) {
            --totalFrames;
        }

        std::vector<int64_t> codes64(totalFrames * static_cast<size_t>(vq), 0);
        if (vq == 1 || !time_last_axis_) {
            std::copy_n(rawSpeechCodes.begin(), totalFrames * static_cast<size_t>(vq), codes64.begin());
        } else {
            // Transpose interleaved (T, n_vq) -> (n_vq, T)
            for (size_t t = 0; t < totalFrames; ++t) {
                for (int q = 0; q < vq; ++q) {
                    codes64[static_cast<size_t>(q) * totalFrames + t] =
                        rawSpeechCodes[t * static_cast<size_t>(vq) + static_cast<size_t>(q)];
                }
            }
        }

        std::vector<int64_t> shape;
        if (input_rank_ == 3) {
            shape = time_last_axis_
                ? std::vector<int64_t>{1, static_cast<int64_t>(vq), static_cast<int64_t>(totalFrames)}
                : std::vector<int64_t>{1, static_cast<int64_t>(totalFrames), static_cast<int64_t>(vq)};
        } else if (input_rank_ == 1) {
            shape = {static_cast<int64_t>(codes64.size())};
        } else {
            if (vq > 1) {
                shape = time_last_axis_
                    ? std::vector<int64_t>{static_cast<int64_t>(vq), static_cast<int64_t>(totalFrames)}
                    : std::vector<int64_t>{static_cast<int64_t>(totalFrames), static_cast<int64_t>(vq)};
            } else {
                shape = {1, static_cast<int64_t>(totalFrames)};
            }
        }

        OrtMemoryInfo* memInfo = nullptr;
        if (!checkStatus(ort_->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &memInfo), outError)) {
            return false;
        }

        OrtValue* inTensor = nullptr;
        OrtValue* outTensor = nullptr;
        bool ok = false;
        std::vector<int32_t> codes32;
        OrtStatus* st = nullptr;

        if (input_elem_type_ == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32) {
            codes32.resize(codes64.size());
            for (size_t i = 0; i < codes64.size(); ++i) {
                codes32[i] = static_cast<int32_t>(std::clamp<int64_t>(codes64[i], INT32_MIN, INT32_MAX));
            }
            st = ort_->CreateTensorWithDataAsOrtValue(
                memInfo,
                codes32.data(),
                codes32.size() * sizeof(int32_t),
                shape.data(),
                shape.size(),
                ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32,
                &inTensor);
        } else {
            st = ort_->CreateTensorWithDataAsOrtValue(
                memInfo,
                codes64.data(),
                codes64.size() * sizeof(int64_t),
                shape.data(),
                shape.size(),
                ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64,
                &inTensor);
        }

        if (checkStatus(st, outError)) {
            const char* inNames[1] = {input_name_.c_str()};
            const char* outNames[1] = {output_name_.c_str()};
            st = ort_->Run(session_, nullptr, inNames, &inTensor, 1, outNames, 1, &outTensor);
            if (checkStatus(st, outError) && outTensor) {
                OrtTensorTypeAndShapeInfo* outInfo = nullptr;
                if (checkStatus(ort_->GetTensorTypeAndShape(outTensor, &outInfo), outError) && outInfo) {
                    size_t elemCount = 0;
                    if (checkStatus(ort_->GetTensorShapeElementCount(outInfo, &elemCount), outError) && elemCount > 0) {
                        float* rawData = nullptr;
                        if (checkStatus(ort_->GetTensorMutableData(outTensor, reinterpret_cast<void**>(&rawData)), outError) && rawData) {
                            outPcm.resize(elemCount);
                            for (size_t i = 0; i < elemCount; ++i) {
                                const float s = rawData[i];
                                outPcm[i] = std::isfinite(s) ? std::clamp(s, -1.0f, 1.0f) : 0.0f;
                            }
                            ok = true;
                        }
                    } else if (outError.empty()) {
                        outError = "MOSS codec returned empty audio waveform.";
                    }
                    ort_->ReleaseTensorTypeAndShapeInfo(outInfo);
                }
            }
        }

        if (outTensor) ort_->ReleaseValue(outTensor);
        if (inTensor) ort_->ReleaseValue(inTensor);
        if (memInfo) ort_->ReleaseMemoryInfo(memInfo);
        return ok;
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
    }

private:
    bool checkStatus(OrtStatus* status, std::string& outError) const {
        if (!status) return true;
        const char* msg = ort_ ? ort_->GetErrorMessage(status) : nullptr;
        outError = msg ? std::string("MOSS codec ORT error: ") + msg : "MOSS codec ORT error.";
        if (ort_) ort_->ReleaseStatus(status);
        return false;
    }

    const OrtApi* ort_ = nullptr;
    OrtEnv* env_ = nullptr;
    OrtSession* session_ = nullptr;
    std::string input_name_;
    std::string output_name_;
    ONNXTensorElementDataType input_elem_type_ = ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64;
    int input_rank_ = 3;
    std::vector<int64_t> input_dims_;
    int num_codebooks_ = 1;
    bool time_last_axis_ = true;
};
#endif

class VieNeuTtsEngine final : public ITtsEngine {
public:
    VieNeuTtsEngine(const ModelLoadConfig& config, std::string& outError)
        : config_(config),
          sample_rate_(config.kind == NativeEngineKind::VIENEU_TURBO ? kTurboSampleRate : kNanoSampleRate) {
        if (config.kind != NativeEngineKind::VIENEU_TURBO &&
            config.kind != NativeEngineKind::VIENEU_NANO) {
            outError = "Unsupported engine kind for VieNeu engine.";
            return;
        }

        struct stat st{};
        if (config.model_file.empty() || stat(config.model_file.c_str(), &st) != 0 || st.st_size < 4096) {
            outError = "VieNeu model file missing or invalid: " + config.model_file;
            return;
        }

        if (config.kind == NativeEngineKind::VIENEU_TURBO) {
#ifdef NEXO_HAS_LLAMA
            ensureLlamaBackendInitialized();

            struct OffloadPlan {
                int n_gpu_layers;
                bool offload_kqv;
                bool op_offload;
                std::string label;
            };

            std::vector<OffloadPlan> plans;
            ggml_backend_dev_t gpuDev = nullptr;
            std::string gpuDesc;
            if (config.use_gpu) {
                for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
                    auto dev = ggml_backend_dev_get(i);
                    const auto t = ggml_backend_dev_type(dev);
                    if (t == GGML_BACKEND_DEVICE_TYPE_GPU || t == GGML_BACKEND_DEVICE_TYPE_IGPU) {
                        gpuDev = dev;
                        const char* desc = ggml_backend_dev_description(dev);
                        gpuDesc = desc ? std::string(desc) : "Vulkan GPU";
                        if (gpuDesc.size() > 28) gpuDesc.resize(28);
                        break;
                    }
                }
                if (!gpuDev) {
                    outError = "No Vulkan GPU device found for VieNeu-TTS GGUF.";
                    return;
                }
                // Progressive Vulkan offload ladder so ~600 MB GGUF models cleanly adapt to device VRAM/RAM.
                plans.push_back({999, true, true, "Vulkan GPU (" + gpuDesc + ")"});
                plans.push_back({16, false, true, "Vulkan Hybrid 16L (" + gpuDesc + ")"});
                plans.push_back({8, false, true, "Vulkan Hybrid 8L (" + gpuDesc + ")"});
                plans.push_back({0, false, false, "CPU (" + std::to_string(std::max(1, config.num_threads)) + "T)"});
            } else {
                plans.push_back({0, false, false, "CPU (" + std::to_string(std::max(1, config.num_threads)) + "T)"});
            }

            const long availRamMb = readAvailableRamMb();
            const int threads = config.num_threads > 0 ? config.num_threads : 4;
            std::string lastPlanError;

            for (const auto& plan : plans) {
                auto mp = llama_model_default_params();
                mp.load_mode = LLAMA_LOAD_MODE_MMAP;
                ggml_backend_dev_t devs[2] = {nullptr, nullptr};
                if (plan.n_gpu_layers > 0 && gpuDev) {
                    devs[0] = gpuDev;
                    mp.devices = devs;
                    mp.n_gpu_layers = plan.n_gpu_layers;
                } else {
                    mp.n_gpu_layers = 0;
                }

                llama_model* candModel = llama_model_load_from_file(config.model_file.c_str(), mp);
                if (!candModel) {
                    lastPlanError = "Model load failed for " + plan.label;
                    continue;
                }

                const int trainCtx = llama_model_n_ctx_train(candModel);
                int targetCtx = chooseTurboContextSize(trainCtx, static_cast<int64_t>(st.st_size), availRamMb);

                llama_context* candCtx = nullptr;
                for (const int ctxTry : {targetCtx, std::min(targetCtx, 1024)}) {
                    if (ctxTry < 512) continue;
                    auto cp = llama_context_default_params();
                    cp.n_ctx = static_cast<uint32_t>(ctxTry);
                    cp.n_batch = kDefaultBatch;
                    cp.n_ubatch = kDefaultBatch;
                    cp.n_threads = threads;
                    cp.n_threads_batch = threads;
                    cp.offload_kqv = plan.offload_kqv;
                    cp.op_offload = plan.op_offload;

                    candCtx = llama_init_from_model(candModel, cp);
                    if (candCtx) {
                        ctx_size_ = ctxTry;
                        break;
                    }
                    if (ctxTry <= 1024) break;
                }

                if (candCtx) {
                    model_ = candModel;
                    ctx_ = candCtx;
                    backend_name_ = plan.label + " + MOSS 48kHz";
                    break;
                }

                lastPlanError = "Context allocation failed for " + plan.label;
                llama_model_free(candModel);
            }

            if (!model_ || !ctx_) {
                outError = lastPlanError.empty()
                    ? "Could not load VieNeu GGUF backbone or allocate context."
                    : lastPlanError;
                return;
            }

#ifdef NEXO_HAS_ORT
            if (!config.codec_file.empty()) {
                std::string codecErr;
                if (!codec_decoder_.init(config.codec_file, threads, codecErr)) {
                    outError = codecErr;
                    llama_free(ctx_);
                    ctx_ = nullptr;
                    llama_model_free(model_);
                    model_ = nullptr;
                    return;
                }
                codec_ready_ = true;
            }
#endif
#ifdef __ANDROID__
            __android_log_print(
                ANDROID_LOG_INFO,
                "NexoVieNeu",
                "Loaded VieNeu GGUF (size=%lld MB, availRam=%ld MB, ctx=%d, threads=%d, backend=%s, codec=%d)",
                static_cast<long long>(st.st_size / (1024LL * 1024LL)),
                availRamMb,
                ctx_size_,
                threads,
                backend_name_.c_str(),
                codec_ready_ ? 1 : 0);
#endif
            initialized_ = true;
#else
            outError = "llama.cpp backend not compiled in this configuration.";
#endif
        } else {
            // VieNeu-TTS v3 Nano executes via VieNeuNanoEngine in Kotlin ORT.
            backend_name_ = "ONNX Runtime (VieNeu v3 Nano CPU)";
            initialized_ = true;
        }
    }

    ~VieNeuTtsEngine() override {
#ifdef NEXO_HAS_ORT
        codec_decoder_.release();
#endif
#ifdef NEXO_HAS_LLAMA
        cached_prompt_tokens_.clear();
        if (ctx_) {
            llama_free(ctx_);
            ctx_ = nullptr;
        }
        if (model_) {
            llama_model_free(model_);
            model_ = nullptr;
        }
#endif
    }

    bool isValid() const { return initialized_; }
    int32_t sampleRate() const override { return sample_rate_; }
    std::string activeBackendName() const override { return backend_name_; }

    bool synthesize(SynthesisRequest& request, const AudioChunkCallback& onChunk, std::string& outError) override {
        if (!initialized_) {
            outError = "VieNeu engine is not initialized.";
            return false;
        }
        if (request.isCancelled()) {
            outError = "Synthesis cancelled.";
            return false;
        }
        if (config_.kind == NativeEngineKind::VIENEU_TURBO) {
#ifdef NEXO_HAS_LLAMA
            if (!model_ || !ctx_) {
                outError = "VieNeu GGUF context is not initialized.";
                return false;
            }
            if (!codec_ready_) {
                outError = "Missing MOSS Audio Tokenizer Nano 48kHz codec ONNX session.";
                return false;
            }
            if (request.text.empty()) {
                return true;
            }
            if (request.text.size() > static_cast<size_t>(INT_MAX)) {
                outError = "Input prompt exceeds maximum length.";
                return false;
            }

            const auto* vocab = llama_model_get_vocab(model_);
            if (!vocab) {
                outError = "VieNeu GGUF model vocabulary is unavailable.";
                return false;
            }

            const TurboSpeakerReference speakerRef = loadTurboSpeakerReference(
                config_.model_dir,
                config_.voices_file,
                request.reference_audio_path,
                request.speaker_id);
            const std::string prompt = buildTurboPrompt(request.text, speakerRef);

            const int rawEstimate = llama_tokenize(
                vocab, prompt.data(), static_cast<int>(prompt.size()), nullptr, 0, true, true);
            const int tokenEstimate = rawEstimate < 0 ? -rawEstimate : rawEstimate;
            if (tokenEstimate <= 0 || tokenEstimate >= ctx_size_ - 20) {
                outError = "VieNeu-TTS prompt exceeds context window.";
                return false;
            }

            std::vector<llama_token> tokens(static_cast<size_t>(tokenEstimate));
            const int tokenized = llama_tokenize(
                vocab,
                prompt.data(),
                static_cast<int>(prompt.size()),
                tokens.data(),
                tokenEstimate,
                true,
                true);
            if (tokenized <= 0) {
                outError = "Could not tokenize VieNeu-TTS prompt.";
                return false;
            }
            tokens.resize(static_cast<size_t>(tokenized));

            // Reuse shared speaker/system KV cache prefix across chunks to cut prefill latency.
            size_t reused = 0;
            const size_t overlap = std::min(cached_prompt_tokens_.size(), tokens.size());
            while (reused < overlap && cached_prompt_tokens_[reused] == tokens[reused]) {
                ++reused;
            }
            if (reused == tokens.size() && reused > 0) {
                --reused;
            }
            if (reused > 0) {
                if (!llama_memory_seq_rm(llama_get_memory(ctx_), 0, static_cast<llama_pos>(reused), -1)) {
                    llama_memory_clear(llama_get_memory(ctx_), true);
                    reused = 0;
                }
            } else {
                llama_memory_clear(llama_get_memory(ctx_), true);
            }
            cached_prompt_tokens_.clear();

            llama_set_abort_callback(ctx_, abortRequested, &request);

            for (int offset = static_cast<int>(reused); offset < tokenized; offset += kDefaultBatch) {
                if (request.isCancelled()) {
                    llama_set_abort_callback(ctx_, nullptr, nullptr);
                    outError = "Synthesis cancelled.";
                    return false;
                }
                const int chunkCount = std::min(kDefaultBatch, tokenized - offset);
                auto batch = llama_batch_get_one(tokens.data() + offset, chunkCount);
                if (llama_decode(ctx_, batch) != 0 || request.isCancelled()) {
                    llama_memory_clear(llama_get_memory(ctx_), true);
                    llama_set_abort_callback(ctx_, nullptr, nullptr);
                    outError = request.isCancelled()
                        ? "Synthesis cancelled."
                        : "VieNeu GGUF prefill decoding failed.";
                    return false;
                }
            }

            auto sparams = llama_sampler_chain_default_params();
            std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
                llama_sampler_chain_init(sparams), &llama_sampler_free);
            if (!sampler) {
                llama_memory_clear(llama_get_memory(ctx_), true);
                llama_set_abort_callback(ctx_, nullptr, nullptr);
                outError = "Could not initialize VieNeu Turbo sampler.";
                return false;
            }
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(50));
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.95f, 1));
            llama_sampler_chain_add(
                sampler.get(),
                llama_sampler_init_temp(std::clamp(request.noise_scale, 0.05f, 1.35f)));
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(1234));

            int numCodebooks = 1;
#ifdef NEXO_HAS_ORT
            numCodebooks = codec_decoder_.numCodebooks();
#endif
            const int budget = computeTurboSpeechBudget(request.text, numCodebooks, ctx_size_, tokenized);
            std::vector<int64_t> speechCodes;
            speechCodes.reserve(static_cast<size_t>(std::min(budget, 512)));
            std::vector<char> pieceBuf(128);

            int64_t prevCode1 = -1;
            int64_t prevCode2 = -1;
            int sameRun = 0;
            int twoCycleRun = 0;

            for (int step = 0; step < budget; ++step) {
                if (request.isCancelled()) {
                    llama_memory_clear(llama_get_memory(ctx_), true);
                    llama_set_abort_callback(ctx_, nullptr, nullptr);
                    outError = "Synthesis cancelled.";
                    return false;
                }
                llama_token nextTok = llama_sampler_sample(sampler.get(), ctx_, -1);
                if (llama_vocab_is_eog(vocab, nextTok)) {
                    break;
                }
                llama_sampler_accept(sampler.get(), nextTok);

                int pieceLen = llama_token_to_piece(
                    vocab, nextTok, pieceBuf.data(), static_cast<int>(pieceBuf.size()), 0, true);
                if (pieceLen < 0) {
                    pieceBuf.resize(static_cast<size_t>(-pieceLen));
                    pieceLen = llama_token_to_piece(
                        vocab, nextTok, pieceBuf.data(), static_cast<int>(pieceBuf.size()), 0, true);
                }
                if (pieceLen > 0) {
                    const std::string piece(pieceBuf.data(), static_cast<size_t>(pieceLen));
                    if (piece.find("<|SPEECH_GENERATION_END|>") != std::string::npos) {
                        break;
                    }
                    int64_t codeId = -1;
                    if (parseSpeechTokenId(piece, codeId)) {
                        if (codeId == prevCode1) {
                            ++sameRun;
                        } else {
                            sameRun = 1;
                        }
                        if (prevCode2 >= 0 && codeId == prevCode2 && prevCode1 != codeId) {
                            ++twoCycleRun;
                        } else if (codeId != prevCode1) {
                            twoCycleRun = 0;
                        }
                        prevCode2 = prevCode1;
                        prevCode1 = codeId;

                        // Abort degenerate repetition / oscillation loops before codec decode.
                        if (sameRun >= 18 || twoCycleRun >= 14) {
                            break;
                        }
                        speechCodes.push_back(codeId);
                    }
                }

                auto nextBatch = llama_batch_get_one(&nextTok, 1);
                if (llama_decode(ctx_, nextBatch) != 0 || request.isCancelled()) {
                    llama_memory_clear(llama_get_memory(ctx_), true);
                    llama_set_abort_callback(ctx_, nullptr, nullptr);
                    outError = request.isCancelled()
                        ? "Synthesis cancelled."
                        : "VieNeu GGUF generation decoding failed.";
                    return false;
                }
            }

            llama_synchronize(ctx_);
            llama_set_abort_callback(ctx_, nullptr, nullptr);
            // Save original prompt tokens so the next chunk can reuse the speaker KV prefix cleanly.
            cached_prompt_tokens_ = std::move(tokens);

#ifdef NEXO_HAS_ORT
            std::vector<float> pcm48k;
            if (!codec_decoder_.decode(speechCodes, pcm48k, outError)) {
                return false;
            }
            applyEdgeFade(pcm48k, kTurboSampleRate);
            if (!onChunk(pcm48k.data(), static_cast<int32_t>(pcm48k.size()), kTurboSampleRate)) {
                outError = request.isCancelled() ? "Synthesis cancelled." : "Audio sink aborted.";
                return false;
            }
            return true;
#else
            (void)onChunk;
            outError = "ONNX Runtime C API not compiled in this configuration.";
            return false;
#endif
#else
            (void)onChunk;
            outError = "llama.cpp backend unavailable.";
            return false;
#endif
        } else {
            (void)onChunk;
            outError = "VieNeu-TTS v3 Nano executes via ONNX Runtime Kotlin pipeline.";
            return false;
        }
    }

private:
    ModelLoadConfig config_;
    int32_t sample_rate_ = kNanoSampleRate;
    std::string backend_name_;
    bool initialized_ = false;
    bool codec_ready_ = false;
    int ctx_size_ = kDefaultTurboCtx;
#ifdef NEXO_HAS_LLAMA
    llama_model* model_ = nullptr;
    llama_context* ctx_ = nullptr;
    std::vector<llama_token> cached_prompt_tokens_;
#endif
#ifdef NEXO_HAS_ORT
    MossCodecDecoder codec_decoder_;
#endif
};

}  // namespace

std::unique_ptr<ITtsEngine> createVieNeuEngine(const ModelLoadConfig& config, std::string& outError) {
    auto engine = std::make_unique<VieNeuTtsEngine>(config, outError);
    if (!engine->isValid()) return nullptr;
    return engine;
}

}  // namespace nexo::tts
