#include "tts_engine.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <iomanip>
#include <jni.h>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <sys/stat.h>
#include <vector>

namespace {

std::mutex g_engine_mutex;
std::mutex g_error_mutex;
std::unique_ptr<nexo::tts::ITtsEngine> g_active_engine;
std::string g_cached_model_path;
std::string g_cached_tokens_file;
std::string g_cached_lexicon_file;
std::string g_cached_voices_file;
std::string g_cached_espeak_dir;
std::string g_cached_codec_file;
nexo::tts::NativeEngineKind g_cached_kind = nexo::tts::NativeEngineKind::PIPER;
int g_cached_num_threads = 0;
bool g_cached_gpu = false;
float g_cached_noise_scale = 0.667f;
float g_cached_noise_scale_w = 0.8f;
ino_t g_cached_inode = 0;
off_t g_cached_size = 0;
timespec g_cached_mtime{};
std::atomic<bool> g_cancel_requested{false};
std::string g_last_error;

void setLastError(const std::string& msg) {
    std::lock_guard<std::mutex> errLock(g_error_mutex);
    g_last_error = msg;
}

std::string getLastError() {
    std::lock_guard<std::mutex> errLock(g_error_mutex);
    return g_last_error;
}

std::string toStdString(JNIEnv* env, jstring jstr) {
    if (!jstr || env->ExceptionCheck()) return "";
    const jsize len = env->GetStringLength(jstr);
    if (len <= 0) return "";
    const jchar* chars = env->GetStringChars(jstr, nullptr);
    if (!chars) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return "";
    }
    std::string out;
    out.reserve(static_cast<size_t>(len) * 2);
    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < len) {
            const uint32_t low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000u + (((cp - 0xD800u) << 10) | (low - 0xDC00u));
                ++i;
            } else {
                cp = 0xFFFDu;
            }
        } else if (cp >= 0xD800 && cp <= 0xDFFF) {
            cp = 0xFFFDu;
        }
        if (cp <= 0x7Fu) {
            out.push_back(static_cast<char>(cp));
        } else if (cp <= 0x7FFu) {
            out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        } else if (cp <= 0xFFFFu) {
            out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        } else {
            out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        }
    }
    env->ReleaseStringChars(jstr, chars);
    return out;
}

jstring newJStringFromUtf8(JNIEnv* env, const std::string& utf8) {
    static const jchar kEmptyChar = 0;
    if (utf8.empty()) {
        return env->NewString(&kEmptyChar, 0);
    }
    std::vector<jchar> utf16;
    utf16.reserve(utf8.size());
    const size_t n = utf8.size();
    size_t i = 0;
    while (i < n) {
        const uint8_t b0 = static_cast<uint8_t>(utf8[i]);
        uint32_t cp = 0xFFFDu;
        size_t seqLen = 1;
        if (b0 < 0x80u) {
            cp = b0;
            seqLen = 1;
        } else if ((b0 & 0xE0u) == 0xC0u && i + 1 < n) {
            const uint8_t b1 = static_cast<uint8_t>(utf8[i + 1]);
            if ((b1 & 0xC0u) == 0x80u) {
                const uint32_t cand = ((b0 & 0x1Fu) << 6) | (b1 & 0x3Fu);
                if (cand >= 0x80u) {
                    cp = cand;
                    seqLen = 2;
                }
            }
        } else if ((b0 & 0xF0u) == 0xE0u && i + 2 < n) {
            const uint8_t b1 = static_cast<uint8_t>(utf8[i + 1]);
            const uint8_t b2 = static_cast<uint8_t>(utf8[i + 2]);
            if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u) {
                const uint32_t cand = ((b0 & 0x0Fu) << 12) | ((b1 & 0x3Fu) << 6) | (b2 & 0x3Fu);
                if (cand >= 0x800u && (cand < 0xD800u || cand > 0xDFFFu)) {
                    cp = cand;
                    seqLen = 3;
                }
            }
        } else if ((b0 & 0xF8u) == 0xF0u && i + 3 < n) {
            const uint8_t b1 = static_cast<uint8_t>(utf8[i + 1]);
            const uint8_t b2 = static_cast<uint8_t>(utf8[i + 2]);
            const uint8_t b3 = static_cast<uint8_t>(utf8[i + 3]);
            if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u && (b3 & 0xC0u) == 0x80u) {
                const uint32_t cand = ((b0 & 0x07u) << 18) | ((b1 & 0x3Fu) << 12) | ((b2 & 0x3Fu) << 6) | (b3 & 0x3Fu);
                if (cand >= 0x10000u && cand <= 0x10FFFFu) {
                    cp = cand;
                    seqLen = 4;
                }
            }
        }
        i += seqLen;
        if (cp <= 0xFFFFu) {
            utf16.push_back(static_cast<jchar>(cp));
        } else {
            const uint32_t u = cp - 0x10000u;
            utf16.push_back(static_cast<jchar>(0xD800u | (u >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00u | (u & 0x3FFu)));
        }
    }
    return env->NewString(utf16.empty() ? &kEmptyChar : utf16.data(), static_cast<jsize>(utf16.size()));
}

std::string escapeJson(const std::string& s) {
    std::ostringstream out;
    for (unsigned char uc : s) {
        switch (uc) {
            case '"': out << "\\\""; break;
            case '\\': out << "\\\\"; break;
            case '\b': out << "\\b"; break;
            case '\f': out << "\\f"; break;
            case '\n': out << "\\n"; break;
            case '\r': out << "\\r"; break;
            case '\t': out << "\\t"; break;
            default:
                if (uc < 0x20) {
                    out << "\\u00"
                        << std::hex << std::setw(2) << std::setfill('0')
                        << static_cast<unsigned int>(uc)
                        << std::dec;
                } else {
                    out << static_cast<char>(uc);
                }
                break;
        }
    }
    return out.str();
}

void clearTtsEngineLocked() {
    g_active_engine.reset();
    g_cached_model_path.clear();
    g_cached_tokens_file.clear();
    g_cached_lexicon_file.clear();
    g_cached_voices_file.clear();
    g_cached_espeak_dir.clear();
    g_cached_codec_file.clear();
    g_cached_num_threads = 0;
    g_cached_gpu = false;
    g_cached_noise_scale = 0.667f;
    g_cached_noise_scale_w = 0.8f;
    g_cached_inode = 0;
    g_cached_size = 0;
    g_cached_mtime = {};
}

void clearEngineLocked() {
    clearTtsEngineLocked();
    nexo::tts::releaseTranslatorCache();
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeProbeHardwareJson(JNIEnv* env, jobject) {
    nexo::tts::HardwareInfo info;
    try {
        info = nexo::tts::probeHardwareCapabilities();
    } catch (...) {
        info = nexo::tts::HardwareInfo{};
    }
    std::ostringstream oss;
    oss << "{"
        << "\"totalCores\":" << info.total_cores << ","
        << "\"bigCores\":" << info.big_cores << ","
        << "\"recommendedThreads\":" << info.recommended_threads << ","
        << "\"gpuSupported\":" << (info.gpu_supported ? "true" : "false") << ","
        << "\"gpuName\":\"" << escapeJson(info.gpu_name) << "\","
        << "\"vulkanVersion\":\"" << escapeJson(info.vulkan_version) << "\""
        << "}";
    return newJStringFromUtf8(env, oss.str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeBeginSession(JNIEnv*, jobject) {
    g_cancel_requested.store(false, std::memory_order_release);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeInitModel(
    JNIEnv* env,
    jobject,
    jint engineKind,
    jstring modelDir,
    jstring modelFile,
    jstring tokensFile,
    jstring lexiconFile,
    jstring voicesFile,
    jstring espeakDataDir,
    jstring codecFile,
    jint numThreads,
    jboolean useGpu,
    jfloat noiseScale,
    jfloat noiseScaleW) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    setLastError("");

    if (engineKind < 0 || engineKind > static_cast<jint>(nexo::tts::NativeEngineKind::VIENEU_TURBO)) {
        clearTtsEngineLocked();
        setLastError("Unsupported native engine kind: " + std::to_string(engineKind));
        return JNI_FALSE;
    }

    const auto kind = static_cast<nexo::tts::NativeEngineKind>(engineKind);
    const std::string path = toStdString(env, modelFile);
    struct stat st{};
    if (path.empty() || stat(path.c_str(), &st) != 0) {
        clearTtsEngineLocked();
        setLastError("Model file does not exist: " + path);
        return JNI_FALSE;
    }

    const std::string tokensStr = toStdString(env, tokensFile);
    const std::string lexiconStr = toStdString(env, lexiconFile);
    const std::string voicesStr = toStdString(env, voicesFile);
    const std::string espeakStr = toStdString(env, espeakDataDir);
    const std::string codecStr = toStdString(env, codecFile);
    const int resolvedThreads = numThreads > 0 ? numThreads : 4;
    const bool resolvedGpu = static_cast<bool>(useGpu);
    const float resolvedNoise = std::clamp(static_cast<float>(noiseScale), 0.05f, 1.5f);
    const float resolvedNoiseW = std::clamp(static_cast<float>(noiseScaleW), 0.05f, 1.5f);
    // Only sherpa-onnx VITS/Kokoro bake noise_scale/noise_scale_w into model initialization (v1.12.10).
    // VieNeu Turbo/Nano ignore them at load time, so changing them must not trigger a full reload.
    const bool noiseAffectsLoad =
        (kind == nexo::tts::NativeEngineKind::PIPER || kind == nexo::tts::NativeEngineKind::KOKORO);

    const bool cacheHit = g_active_engine &&
        g_cached_kind == kind &&
        g_cached_gpu == resolvedGpu &&
        g_cached_num_threads == resolvedThreads &&
        (!noiseAffectsLoad || (
            std::fabs(g_cached_noise_scale - resolvedNoise) < 1e-3f &&
            std::fabs(g_cached_noise_scale_w - resolvedNoiseW) < 1e-3f)) &&
        g_cached_model_path == path &&
        g_cached_tokens_file == tokensStr &&
        g_cached_lexicon_file == lexiconStr &&
        g_cached_voices_file == voicesStr &&
        g_cached_espeak_dir == espeakStr &&
        g_cached_codec_file == codecStr &&
        g_cached_inode == st.st_ino &&
        g_cached_size == st.st_size &&
        g_cached_mtime.tv_sec == st.st_mtim.tv_sec &&
        g_cached_mtime.tv_nsec == st.st_mtim.tv_nsec;

    if (cacheHit) {
        return JNI_TRUE;
    }

    // Preserve cached GGUF translator model across TTS model switches/reloads.
    clearTtsEngineLocked();

    nexo::tts::ModelLoadConfig cfg;
    cfg.kind = kind;
    cfg.model_dir = toStdString(env, modelDir);
    cfg.model_file = path;
    cfg.tokens_file = tokensStr;
    cfg.lexicon_file = lexiconStr;
    cfg.voices_file = voicesStr;
    cfg.espeak_data_dir = espeakStr;
    cfg.codec_file = codecStr;
    cfg.num_threads = resolvedThreads;
    cfg.use_gpu = resolvedGpu;
    cfg.noise_scale = resolvedNoise;
    cfg.noise_scale_w = resolvedNoiseW;

    std::string err;
    try {
        if (kind == nexo::tts::NativeEngineKind::PIPER || kind == nexo::tts::NativeEngineKind::KOKORO) {
            g_active_engine = nexo::tts::createSherpaEngine(cfg, err);
        } else {
            g_active_engine = nexo::tts::createVieNeuEngine(cfg, err);
        }
    } catch (const std::exception& ex) {
        g_active_engine.reset();
        err = ex.what();
    } catch (...) {
        g_active_engine.reset();
        err = "Unexpected native exception while initializing TTS engine.";
    }

    if (!g_active_engine) {
        setLastError(err.empty() ? "Failed to initialize TTS engine." : err);
        return JNI_FALSE;
    }

    g_cached_kind = kind;
    g_cached_gpu = cfg.use_gpu;
    g_cached_num_threads = cfg.num_threads;
    g_cached_noise_scale = cfg.noise_scale;
    g_cached_noise_scale_w = cfg.noise_scale_w;
    g_cached_model_path = path;
    g_cached_tokens_file = tokensStr;
    g_cached_lexicon_file = lexiconStr;
    g_cached_voices_file = voicesStr;
    g_cached_espeak_dir = espeakStr;
    g_cached_codec_file = codecStr;
    g_cached_inode = st.st_ino;
    g_cached_size = st.st_size;
    g_cached_mtime = st.st_mtim;
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeSynthesizeChunk(
    JNIEnv* env,
    jobject,
    jstring text,
    jfloat speed,
    jfloat noiseScale,
    jint speakerId,
    jstring voiceKey,
    jint topK,
    jfloat topP,
    jfloat temperature,
    jstring referenceAudioPath,
    jobject sink) {
    if (g_cancel_requested.load(std::memory_order_acquire)) {
        setLastError("Synthesis cancelled.");
        return 1;
    }

    std::lock_guard<std::mutex> lock(g_engine_mutex);
    setLastError("");

    if (g_cancel_requested.load(std::memory_order_acquire)) {
        setLastError("Synthesis cancelled.");
        return 1;
    }
    if (!g_active_engine) {
        setLastError("No active native TTS model loaded.");
        return -1;
    }
    if (!sink) {
        setLastError("Audio sink cannot be null.");
        return -1;
    }

    jclass sinkClass = env->GetObjectClass(sink);
    if (!sinkClass) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        setLastError("Failed to resolve NativeAudioSink class.");
        return -1;
    }
    jmethodID onPcmMethod = env->GetMethodID(sinkClass, "onPcmChunk", "([FI)Z");
    env->DeleteLocalRef(sinkClass);
    if (!onPcmMethod || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        setLastError("Missing NativeAudioSink.onPcmChunk method.");
        return -1;
    }

    nexo::tts::SynthesisRequest req;
    req.text = toStdString(env, text);
    req.speed = speed;
    req.noise_scale = noiseScale;
    req.speaker_id = speakerId;
    req.voice_key = toStdString(env, voiceKey);
    req.top_k = topK;
    req.top_p = topP;
    req.temperature = temperature;
    req.reference_audio_path = toStdString(env, referenceAudioPath);
    req.external_cancelled = &g_cancel_requested;

    std::string err;
    bool ok = false;
    try {
        ok = g_active_engine->synthesize(
            req,
            [&](const float* samples, int32_t count, int32_t sampleRate) -> bool {
                if (!samples || count <= 0) return true;
                if (env->ExceptionCheck()) return false;
                jfloatArray arr = env->NewFloatArray(count);
                if (!arr) return false;
                env->SetFloatArrayRegion(arr, 0, count, samples);
                if (env->ExceptionCheck()) {
                    env->DeleteLocalRef(arr);
                    return false;
                }
                jboolean keep = env->CallBooleanMethod(sink, onPcmMethod, arr, sampleRate);
                env->DeleteLocalRef(arr);
                return !env->ExceptionCheck() && keep == JNI_TRUE;
            },
            err);
    } catch (const std::exception& ex) {
        ok = false;
        err = ex.what();
    } catch (...) {
        ok = false;
        err = "Unexpected native exception during TTS synthesis.";
    }

    const bool wasCancelled = req.isCancelled();
    if (!ok) {
        setLastError(err.empty() ? (wasCancelled ? "Synthesis cancelled." : "TTS synthesis failed.") : err);
        return wasCancelled ? 1 : -1;
    }
    return 0;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeSynthesizeToWav(
    JNIEnv* env,
    jobject,
    jstring text,
    jfloat speed,
    jfloat noiseScale,
    jint speakerId,
    jstring voiceKey,
    jint topK,
    jfloat topP,
    jfloat temperature,
    jstring referenceAudioPath,
    jstring outputWavPath) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    setLastError("");

    if (!g_active_engine) {
        setLastError("TTS engine is not initialized.");
        return -1L;
    }
    const std::string outPath = toStdString(env, outputWavPath);
    if (outPath.empty()) {
        setLastError("Output WAV path is empty.");
        return -1L;
    }

    FILE* fp = std::fopen(outPath.c_str(), "wb");
    if (!fp) {
        setLastError("Unable to open output WAV path: " + outPath);
        return -1L;
    }
    uint8_t zeroHeader[44] = {};
    if (std::fwrite(zeroHeader, 1, sizeof(zeroHeader), fp) != sizeof(zeroHeader)) {
        std::fclose(fp);
        std::remove(outPath.c_str());
        setLastError("Failed to write WAV header placeholder.");
        return -1L;
    }

    nexo::tts::SynthesisRequest req;
    req.text = toStdString(env, text);
    req.speed = speed;
    req.noise_scale = noiseScale;
    req.speaker_id = speakerId;
    req.voice_key = toStdString(env, voiceKey);
    req.top_k = topK;
    req.top_p = topP;
    req.temperature = temperature;
    req.reference_audio_path = toStdString(env, referenceAudioPath);
    req.external_cancelled = &g_cancel_requested;

    int32_t capturedRate = g_active_engine->sampleRate() > 0 ? g_active_engine->sampleRate() : 22050;
    int64_t totalSamples = 0;
    std::vector<int16_t> pcmScratch;
    pcmScratch.reserve(4096);
    bool writeOk = true;

    std::string err;
    bool ok = false;
    try {
        ok = g_active_engine->synthesize(
            req,
            [&](const float* samples, int32_t count, int32_t sampleRate) -> bool {
                if (!samples || count <= 0) return true;
                if (sampleRate > 0) capturedRate = sampleRate;
                pcmScratch.resize(static_cast<size_t>(count));
                for (int32_t i = 0; i < count; ++i) {
                    const float clamped = std::clamp(samples[i], -1.0f, 1.0f);
                    pcmScratch[static_cast<size_t>(i)] =
                        static_cast<int16_t>(std::lrintf(clamped * 32767.0f));
                }
                const size_t written = std::fwrite(
                    pcmScratch.data(), sizeof(int16_t), static_cast<size_t>(count), fp);
                if (written != static_cast<size_t>(count)) {
                    writeOk = false;
                    return false;
                }
                totalSamples += count;
                return true;
            },
            err);
    } catch (const std::exception& ex) {
        ok = false;
        err = ex.what();
    } catch (...) {
        ok = false;
        err = "Unexpected native exception during direct-WAV TTS synthesis.";
    }

    if (!ok || !writeOk || totalSamples <= 0) {
        std::fclose(fp);
        std::remove(outPath.c_str());
        const bool wasCancelled = req.isCancelled();
        setLastError(err.empty() ? (wasCancelled ? "Synthesis cancelled." : "TTS synthesis failed.") : err);
        return wasCancelled ? -2L : -1L;
    }

    const uint32_t dataBytes = static_cast<uint32_t>(totalSamples * 2L);
    const uint32_t riffSize = 36u + dataBytes;
    const uint32_t uRate = static_cast<uint32_t>(capturedRate);
    const uint32_t byteRate = uRate * 2u;
    auto writeLe32 = [](uint8_t* dst, uint32_t v) {
        dst[0] = static_cast<uint8_t>(v & 0xFFu);
        dst[1] = static_cast<uint8_t>((v >> 8) & 0xFFu);
        dst[2] = static_cast<uint8_t>((v >> 16) & 0xFFu);
        dst[3] = static_cast<uint8_t>((v >> 24) & 0xFFu);
    };
    auto writeLe16 = [](uint8_t* dst, uint16_t v) {
        dst[0] = static_cast<uint8_t>(v & 0xFFu);
        dst[1] = static_cast<uint8_t>((v >> 8) & 0xFFu);
    };
    uint8_t hdr[44] = {
        'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E',
        'f', 'm', 't', ' ', 16, 0, 0, 0, 1, 0, 1, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 16, 0,
        'd', 'a', 't', 'a', 0, 0, 0, 0
    };
    writeLe32(hdr + 4, riffSize);
    writeLe32(hdr + 24, uRate);
    writeLe32(hdr + 28, byteRate);
    writeLe16(hdr + 20, 1u);
    writeLe16(hdr + 22, 1u);
    writeLe16(hdr + 32, 2u);
    writeLe16(hdr + 34, 16u);
    writeLe32(hdr + 40, dataBytes);

    std::fseek(fp, 0L, SEEK_SET);
    std::fwrite(hdr, 1, sizeof(hdr), fp);
    std::fclose(fp);
    // Pack (sampleRate << 32) | durationMs into positive jlong; -1 error, -2 cancelled.
    const int64_t durationMs = (totalSamples * 1000LL) / capturedRate;
    return (static_cast<jlong>(capturedRate) << 32) | (durationMs & 0xFFFFFFFFLL);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeRunVadAsrJson(
    JNIEnv* env,
    jobject,
    jstring vadModelPath,
    jstring asrModelPath,
    jstring tokensPath,
    jstring modelKind,
    jstring languageHint,
    jstring pcm16MonoPath,
    jint sampleRate,
    jint numThreads) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    setLastError("");
    // Release any cached TTS/LLM engine before running VAD+ASR to keep peak RAM low.
    clearEngineLocked();

    std::vector<nexo::tts::AsrSegmentResult> segments;
    std::string err;
    try {
        nexo::tts::VadAsrConfig cfg;
        cfg.vad_model_path = toStdString(env, vadModelPath);
        cfg.asr_model_path = toStdString(env, asrModelPath);
        cfg.tokens_path = toStdString(env, tokensPath);
        cfg.model_kind = toStdString(env, modelKind);
        cfg.language_hint = toStdString(env, languageHint);
        cfg.pcm16_mono_path = toStdString(env, pcm16MonoPath);
        cfg.sample_rate = sampleRate;
        cfg.num_threads = numThreads;
        cfg.external_cancelled = &g_cancel_requested;

        if (!nexo::tts::runSherpaVadAsr(cfg, segments, err)) {
            setLastError(err.empty() ? "VAD/ASR failed." : err);
            return nullptr;
        }

        std::ostringstream oss;
        oss << "[";
        for (size_t i = 0; i < segments.size(); ++i) {
            if (i > 0) oss << ",";
            oss << "{\"startMs\":" << segments[i].start_ms
                << ",\"endMs\":" << segments[i].end_ms
                << ",\"text\":\"" << escapeJson(segments[i].text) << "\"";
            if (!segments[i].tokens.empty() && segments[i].tokens.size() == segments[i].timestamps_sec.size()) {
                oss << ",\"tokens\":[";
                for (size_t ti = 0; ti < segments[i].tokens.size(); ++ti) {
                    if (ti > 0) oss << ",";
                    oss << "\"" << escapeJson(segments[i].tokens[ti]) << "\"";
                }
                oss << "],\"timestamps\":[";
                for (size_t ti = 0; ti < segments[i].timestamps_sec.size(); ++ti) {
                    if (ti > 0) oss << ",";
                    oss << std::fixed << std::setprecision(3) << segments[i].timestamps_sec[ti];
                }
                oss << "]";
            }
            oss << "}";
        }
        oss << "]";
        return newJStringFromUtf8(env, oss.str());
    } catch (const std::exception& ex) {
        setLastError(std::string("Native VAD/ASR exception: ") + ex.what());
        return nullptr;
    } catch (...) {
        setLastError("Unexpected native exception during VAD/ASR.");
        return nullptr;
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeTranslateBatch(
    JNIEnv* env,
    jobject,
    jstring modelPath,
    jstring sourceLang,
    jstring targetLang,
    jobjectArray sourceTexts,
    jint numThreads,
    jboolean useGpu) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    setLastError("");
    // Release any cached TTS engine to keep peak RAM low, while keeping the GGUF translator cached across batches.
    clearTtsEngineLocked();

    jclass strClass = nullptr;
    jobjectArray outArr = nullptr;
    try {
        nexo::tts::TranslationLlmRequest req;
        req.model_path = toStdString(env, modelPath);
        req.source_language = toStdString(env, sourceLang);
        req.target_language = toStdString(env, targetLang);
        req.num_threads = numThreads;
        req.use_gpu = static_cast<bool>(useGpu);
        req.external_cancelled = &g_cancel_requested;

        const jsize count = sourceTexts ? env->GetArrayLength(sourceTexts) : 0;
        req.source_texts.reserve(static_cast<size_t>(std::max<jsize>(0, count)));
        for (jsize i = 0; i < count; ++i) {
            auto jstr = static_cast<jstring>(env->GetObjectArrayElement(sourceTexts, i));
            req.source_texts.push_back(toStdString(env, jstr));
            if (jstr) env->DeleteLocalRef(jstr);
        }

        std::vector<std::string> results;
        std::string err;
        if (!nexo::tts::translateBatchWithLlama(req, results, err)) {
            setLastError(err.empty() ? "Offline translation failed." : err);
            return nullptr;
        }

        strClass = env->FindClass("java/lang/String");
        if (!strClass) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            setLastError("Failed to locate java/lang/String class.");
            return nullptr;
        }
        outArr = env->NewObjectArray(static_cast<jsize>(results.size()), strClass, nullptr);
        if (!outArr) {
            env->DeleteLocalRef(strClass);
            strClass = nullptr;
            if (env->ExceptionCheck()) env->ExceptionClear();
            setLastError("Failed to allocate String[] translation result array.");
            return nullptr;
        }
        for (size_t i = 0; i < results.size(); ++i) {
            jstring s = newJStringFromUtf8(env, results[i]);
            if (s) {
                env->SetObjectArrayElement(outArr, static_cast<jsize>(i), s);
                env->DeleteLocalRef(s);
            }
        }
        env->DeleteLocalRef(strClass);
        return outArr;
    } catch (const std::exception& ex) {
        if (outArr) env->DeleteLocalRef(outArr);
        if (strClass) env->DeleteLocalRef(strClass);
        setLastError(std::string("Native translation exception: ") + ex.what());
        return nullptr;
    } catch (...) {
        if (outArr) env->DeleteLocalRef(outArr);
        if (strClass) env->DeleteLocalRef(strClass);
        setLastError("Unexpected native exception during offline translation.");
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeCancel(JNIEnv*, jobject) {
    g_cancel_requested.store(true, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeReleaseModel(JNIEnv*, jobject) {
    g_cancel_requested.store(true, std::memory_order_release);
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    clearEngineLocked();
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeActiveBackendName(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    const std::string name = g_active_engine ? g_active_engine->activeBackendName() : "";
    return newJStringFromUtf8(env, name);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeRunDiarizationJson(
    JNIEnv* env,
    jobject,
    jstring segmentationModelPath,
    jstring embeddingModelPath,
    jstring pcm16MonoPath,
    jint sampleRate,
    jint numThreads) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    setLastError("");
    clearEngineLocked();

    std::vector<nexo::tts::SpeakerTurnResult> turns;
    std::string err;
    try {
        nexo::tts::DiarizationConfig cfg;
        cfg.segmentation_model_path = toStdString(env, segmentationModelPath);
        cfg.embedding_model_path = toStdString(env, embeddingModelPath);
        cfg.pcm16_mono_path = toStdString(env, pcm16MonoPath);
        cfg.sample_rate = sampleRate;
        cfg.num_threads = numThreads;
        cfg.external_cancelled = &g_cancel_requested;

        if (!nexo::tts::runSherpaDiarization(cfg, turns, err)) {
            setLastError(err.empty() ? "Speaker diarization failed." : err);
            return nullptr;
        }
        std::ostringstream oss;
        oss << "[";
        for (size_t i = 0; i < turns.size(); ++i) {
            if (i > 0) oss << ",";
            oss << "{\"startMs\":" << turns[i].start_ms
                << ",\"endMs\":" << turns[i].end_ms
                << ",\"speakerLabel\":\"" << escapeJson(turns[i].speaker_label) << "\"}";
        }
        oss << "]";
        return newJStringFromUtf8(env, oss.str());
    } catch (const std::exception& ex) {
        setLastError(std::string("Native diarization exception: ") + ex.what());
        return nullptr;
    } catch (...) {
        setLastError("Unexpected native exception during speaker diarization.");
        return nullptr;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeSeparateStemsJson(
    JNIEnv* env,
    jobject,
    jstring vocalsModelPath,
    jstring accompanimentModelPath,
    jstring inputWavPath,
    jstring outputDir,
    jint numThreads) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    setLastError("");
    clearEngineLocked();

    nexo::tts::SourceSeparationResult result;
    std::string err;
    try {
        nexo::tts::SourceSeparationConfig cfg;
        cfg.vocals_model_path = toStdString(env, vocalsModelPath);
        cfg.accompaniment_model_path = toStdString(env, accompanimentModelPath);
        cfg.input_wav_path = toStdString(env, inputWavPath);
        cfg.output_dir = toStdString(env, outputDir);
        cfg.num_threads = numThreads;
        cfg.external_cancelled = &g_cancel_requested;

        if (!nexo::tts::runSherpaSourceSeparation(cfg, result, err)) {
            setLastError(err.empty() ? "Source separation failed." : err);
            return nullptr;
        }
        std::ostringstream oss;
        oss << "{\"vocalsWavPath\":\"" << escapeJson(result.vocals_wav_path)
            << "\",\"accompanimentWavPath\":\"" << escapeJson(result.accompaniment_wav_path)
            << "\",\"backendLabel\":\"" << escapeJson(result.backend_label) << "\"}";
        return newJStringFromUtf8(env, oss.str());
    } catch (const std::exception& ex) {
        setLastError(std::string("Native source separation exception: ") + ex.what());
        return nullptr;
    } catch (...) {
        setLastError("Unexpected native exception during source separation.");
        return nullptr;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeLastError(JNIEnv* env, jobject) {
    const std::string err = getLastError();
    return newJStringFromUtf8(env, err);
}
