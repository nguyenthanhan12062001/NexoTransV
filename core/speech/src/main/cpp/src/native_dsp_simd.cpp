#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#endif

#if defined(__ANDROID__) || defined(__linux__)
#include <sched.h>
#include <sys/auxv.h>
#include <unistd.h>
#endif

#if defined(__aarch64__) && !defined(HWCAP_ASIMDHP)
#define HWCAP_ASIMDHP (1UL << 10)
#endif

namespace {

inline float dotProduct(const float* a, const float* b, int len) {
#if defined(__aarch64__)
    float32x4_t acc0 = vdupq_n_f32(0.0f);
    float32x4_t acc1 = vdupq_n_f32(0.0f);
    int i = 0;
    for (; i + 7 < len; i += 8) {
        acc0 = vfmaq_f32(acc0, vld1q_f32(a + i), vld1q_f32(b + i));
        acc1 = vfmaq_f32(acc1, vld1q_f32(a + i + 4), vld1q_f32(b + i + 4));
    }
    float sum = vaddvq_f32(vaddq_f32(acc0, acc1));
    for (; i < len; ++i) {
        sum += a[i] * b[i];
    }
    return sum;
#elif defined(__ARM_NEON)
    float32x4_t acc = vdupq_n_f32(0.0f);
    int i = 0;
    for (; i + 3 < len; i += 4) {
        acc = vmlaq_f32(acc, vld1q_f32(a + i), vld1q_f32(b + i));
    }
    float lane[4];
    vst1q_f32(lane, acc);
    float sum = lane[0] + lane[1] + lane[2] + lane[3];
    for (; i < len; ++i) {
        sum += a[i] * b[i];
    }
    return sum;
#else
    float d0 = 0.0f;
    float d1 = 0.0f;
    float d2 = 0.0f;
    float d3 = 0.0f;
    int i = 0;
    for (; i + 3 < len; i += 4) {
        d0 += a[i] * b[i];
        d1 += a[i + 1] * b[i + 1];
        d2 += a[i + 2] * b[i + 2];
        d3 += a[i + 3] * b[i + 3];
    }
    float sum = (d0 + d1) + (d2 + d3);
    for (; i < len; ++i) {
        sum += a[i] * b[i];
    }
    return sum;
#endif
}

// Portable IEEE-754 float32 <-> float16 bit conversions (no compiler flag assumptions).
inline uint16_t floatToHalfBits(float value) {
    uint32_t x = 0;
    std::memcpy(&x, &value, sizeof(x));
    const uint32_t sign = (x >> 16) & 0x8000u;
    int32_t exp = static_cast<int32_t>((x >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = x & 0x007FFFFFu;
    if (exp <= 0) {
        if (exp < -10) return static_cast<uint16_t>(sign);
        mant = (mant | 0x00800000u) >> (1 - exp);
        return static_cast<uint16_t>(sign | ((mant + 0x00001000u) >> 13));
    }
    if (exp >= 31) {
        return static_cast<uint16_t>(sign | 0x7C00u | (mant ? 0x0200u : 0u));
    }
    uint32_t half = sign | (static_cast<uint32_t>(exp) << 10) | ((mant + 0x00001000u) >> 13);
    return static_cast<uint16_t>(half);
}

inline float halfBitsToFloat(uint16_t h) {
    const uint32_t sign = (static_cast<uint32_t>(h & 0x8000u)) << 16;
    uint32_t exp = (h >> 10) & 0x1Fu;
    uint32_t mant = h & 0x03FFu;
    uint32_t out = 0;
    if (exp == 0) {
        if (mant == 0) {
            out = sign;
        } else {
            exp = 1;
            while ((mant & 0x0400u) == 0) {
                mant <<= 1;
                --exp;
            }
            mant &= 0x03FFu;
            out = sign | ((exp + 127 - 15) << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        out = sign | 0x7F800000u | (mant << 13);
    } else {
        out = sign | ((exp + 127 - 15) << 23) | (mant << 13);
    }
    float f = 0.0f;
    std::memcpy(&f, &out, sizeof(f));
    return f;
}

bool hasArmFp16Vec() {
#if defined(__aarch64__) && (defined(__ANDROID__) || defined(__linux__))
    static const bool supported = (getauxval(AT_HWCAP) & HWCAP_ASIMDHP) != 0;
    return supported;
#else
    return false;
#endif
}

struct EmbCache {
    std::mutex mu;
    std::vector<uint16_t> fp16Weights;
    std::vector<float> fp32Scratch;
    std::vector<uint16_t> fp16VecScratch;
    int nVq = 0;
    int vocab = 0;
    int hidden = 0;
    bool loaded = false;
    bool useFp16Vec = false;
};

EmbCache& embCache() {
    static EmbCache cache;
    return cache;
}

#if defined(__aarch64__) && defined(__ARM_FEATURE_FP16_VECTOR_ARITHMETIC)
inline float dotProductF16Vec(const uint16_t* wBits, const uint16_t* vBits, int len) {
    const float16_t* w = reinterpret_cast<const float16_t*>(wBits);
    const float16_t* v = reinterpret_cast<const float16_t*>(vBits);
    float16x8_t acc0 = vdupq_n_f16(0.0f);
    float16x8_t acc1 = vdupq_n_f16(0.0f);
    int i = 0;
    for (; i + 15 < len; i += 16) {
        acc0 = vfmaq_f16(acc0, vld1q_f16(w + i), vld1q_f16(v + i));
        acc1 = vfmaq_f16(acc1, vld1q_f16(w + i + 8), vld1q_f16(v + i + 8));
    }
    const float16x8_t sum16 = vaddq_f16(acc0, acc1);
    const float32x4_t lo = vcvt_f32_f16(vget_low_f16(sum16));
    const float32x4_t hi = vcvt_f32_f16(vget_high_f16(sum16));
    float sum = vaddvq_f32(vaddq_f32(lo, hi));
    for (; i < len; ++i) {
        sum += static_cast<float>(w[i]) * static_cast<float>(v[i]);
    }
    return sum;
}
#endif

inline float dotProductHalfRow(const uint16_t* wBits, const float* vFloat, const uint16_t* vHalf, int len, bool useFp16Vec) {
#if defined(__aarch64__) && defined(__ARM_FEATURE_FP16_VECTOR_ARITHMETIC)
    if (useFp16Vec && vHalf != nullptr) {
        return dotProductF16Vec(wBits, vHalf, len);
    }
#else
    (void)vHalf;
    (void)useFp16Vec;
#endif
    float sum = 0.0f;
#if defined(__aarch64__) && defined(__ARM_FEATURE_FP16_VECTOR_ARITHMETIC)
    float32x4_t acc0 = vdupq_n_f32(0.0f);
    float32x4_t acc1 = vdupq_n_f32(0.0f);
    int i = 0;
    for (; i + 7 < len; i += 8) {
        const float16x8_t wh = vld1q_f16(reinterpret_cast<const float16_t*>(wBits + i));
        acc0 = vfmaq_f32(acc0, vcvt_f32_f16(vget_low_f16(wh)), vld1q_f32(vFloat + i));
        acc1 = vfmaq_f32(acc1, vcvt_f32_f16(vget_high_f16(wh)), vld1q_f32(vFloat + i + 4));
    }
    sum = vaddvq_f32(vaddq_f32(acc0, acc1));
    for (; i < len; ++i) {
        sum += halfBitsToFloat(wBits[i]) * vFloat[i];
    }
#else
    for (int i = 0; i < len; ++i) {
        sum += halfBitsToFloat(wBits[i]) * vFloat[i];
    }
#endif
    return sum;
}

int readCpuFreqMetric(int cpuId) {
    const std::string maxFreqPath =
        "/sys/devices/system/cpu/cpu" + std::to_string(cpuId) + "/cpufreq/cpuinfo_max_freq";
    {
        std::ifstream in(maxFreqPath);
        int val = 0;
        if (in >> val && val > 0) return val;
    }
    const std::string capPath =
        "/sys/devices/system/cpu/cpu" + std::to_string(cpuId) + "/cpu_capacity";
    {
        std::ifstream in(capPath);
        int val = 0;
        if (in >> val && val > 0) return val;
    }
    return 0;
}

struct CoreScore {
    int id;
    int metric;
};

const std::vector<CoreScore>& cachedCpuTopology() {
    static std::once_flag once;
    static std::vector<CoreScore> sortedCores;
    std::call_once(once, []() {
#if defined(__ANDROID__) || defined(__linux__)
        const int total = std::max(1, static_cast<int>(std::thread::hardware_concurrency()));
        sortedCores.reserve(static_cast<size_t>(total));
        int highest = 0;
        for (int i = 0; i < total; ++i) {
            const int metric = readCpuFreqMetric(i);
            if (metric > highest) highest = metric;
            sortedCores.push_back({i, metric});
        }
        if (highest <= 0) {
            sortedCores.clear();
            return;
        }
        std::sort(sortedCores.begin(), sortedCores.end(), [](const CoreScore& a, const CoreScore& b) {
            if (a.metric != b.metric) return a.metric > b.metric;
            return a.id < b.id;
        });
#endif
    });
    return sortedCores;
}

bool pinCoresInternal(int maxThreads, bool avoidPrime) {
#if defined(__ANDROID__) || defined(__linux__)
    const auto& cores = cachedCpuTopology();
    if (cores.empty()) return false;
    const int total = static_cast<int>(cores.size());
    int startIdx = 0;
    if (avoidPrime && total >= 4 && cores[0].metric > cores[1].metric) {
        // Skip the single highest-clock Prime core (e.g., SD778G 2.4 GHz A78 Prime) to reduce heat.
        startIdx = 1;
    }
    const int avail = total - startIdx;
    const int want = std::clamp(maxThreads > 0 ? maxThreads : 2, 1, avail);
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < want; ++i) {
        CPU_SET(cores[static_cast<size_t>(startIdx + i)].id, &set);
    }
    return sched_setaffinity(0, sizeof(cpu_set_t), &set) == 0;
#else
    (void)maxThreads;
    (void)avoidPrime;
    return false;
#endif
}

bool pinLittleCoresInternal(int maxThreads) {
#if defined(__ANDROID__) || defined(__linux__)
    const auto& cores = cachedCpuTopology();
    if (cores.empty()) return false;
    const int total = static_cast<int>(cores.size());
    const int want = std::clamp(maxThreads > 0 ? maxThreads : 2, 1, total);
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < want; ++i) {
        CPU_SET(cores[static_cast<size_t>(total - 1 - i)].id, &set);
    }
    return sched_setaffinity(0, sizeof(cpu_set_t), &set) == 0;
#else
    (void)maxThreads;
    return false;
#endif
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeMatVecFloat(
    JNIEnv* env,
    jobject,
    jfloatArray weights,
    jint baseOffset,
    jfloatArray vec,
    jint rows,
    jint cols,
    jfloatArray out) {
    if (!weights || !vec || !out || baseOffset < 0 || rows <= 0 || cols <= 0) {
        return JNI_FALSE;
    }
    const jsize wLen = env->GetArrayLength(weights);
    const jsize vLen = env->GetArrayLength(vec);
    const jsize oLen = env->GetArrayLength(out);
    const int64_t required = static_cast<int64_t>(baseOffset) + static_cast<int64_t>(rows) * cols;
    if (required > wLen || cols > vLen || rows > oLen) {
        return JNI_FALSE;
    }

    jfloat* wPtr = env->GetFloatArrayElements(weights, nullptr);
    jfloat* vPtr = env->GetFloatArrayElements(vec, nullptr);
    jfloat* oPtr = env->GetFloatArrayElements(out, nullptr);
    if (!wPtr || !vPtr || !oPtr) {
        if (wPtr) env->ReleaseFloatArrayElements(weights, wPtr, JNI_ABORT);
        if (vPtr) env->ReleaseFloatArrayElements(vec, vPtr, JNI_ABORT);
        if (oPtr) env->ReleaseFloatArrayElements(out, oPtr, JNI_ABORT);
        return JNI_FALSE;
    }

    const float* base = wPtr + baseOffset;
    for (int r = 0; r < rows; ++r) {
        oPtr[r] = dotProduct(base + static_cast<int64_t>(r) * cols, vPtr, cols);
    }

    env->ReleaseFloatArrayElements(out, oPtr, 0);
    env->ReleaseFloatArrayElements(vec, vPtr, JNI_ABORT);
    env->ReleaseFloatArrayElements(weights, wPtr, JNI_ABORT);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeIsEosSpeech(
    JNIEnv* env,
    jobject,
    jfloatArray textEmb,
    jfloatArray slot0,
    jint vocabSize,
    jint hiddenSize,
    jint eosId) {
    if (!textEmb || !slot0 || vocabSize <= 0 || hiddenSize <= 0 || eosId < 0 || eosId >= vocabSize) {
        return -1;
    }
    const jsize eLen = env->GetArrayLength(textEmb);
    const jsize sLen = env->GetArrayLength(slot0);
    if (static_cast<int64_t>(vocabSize) * hiddenSize > eLen || hiddenSize > sLen) {
        return -1;
    }

    jfloat* ePtr = env->GetFloatArrayElements(textEmb, nullptr);
    jfloat* sPtr = env->GetFloatArrayElements(slot0, nullptr);
    if (!ePtr || !sPtr) {
        if (ePtr) env->ReleaseFloatArrayElements(textEmb, ePtr, JNI_ABORT);
        if (sPtr) env->ReleaseFloatArrayElements(slot0, sPtr, JNI_ABORT);
        return -1;
    }

    // Score EOS token first and exit early on the first higher-scoring token (bit-exact argmax check).
    const float eosScore = dotProduct(ePtr + static_cast<int64_t>(eosId) * hiddenSize, sPtr, hiddenSize);
    jint isEos = 1;
    for (int v = 0; v < vocabSize; ++v) {
        if (v == eosId) continue;
        const float score = dotProduct(ePtr + static_cast<int64_t>(v) * hiddenSize, sPtr, hiddenSize);
        if (score > eosScore || (score == eosScore && v < eosId)) {
            isEos = 0;
            break;
        }
    }

    env->ReleaseFloatArrayElements(slot0, sPtr, JNI_ABORT);
    env->ReleaseFloatArrayElements(textEmb, ePtr, JNI_ABORT);
    return isEos;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativePinCores(
    JNIEnv*,
    jobject,
    jint maxThreads,
    jboolean avoidPrime) {
    return pinCoresInternal(static_cast<int>(maxThreads), avoidPrime == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativePinBigCores(
    JNIEnv*,
    jobject,
    jint maxThreads) {
    return pinCoresInternal(static_cast<int>(maxThreads), false) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativePinLittleCores(
    JNIEnv*,
    jobject,
    jint maxThreads) {
    return pinLittleCoresInternal(static_cast<int>(maxThreads)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeEmbLoad(
    JNIEnv* env,
    jobject,
    jfloatArray weights,
    jint nVq,
    jint vocab,
    jint hidden) {
    if (!weights || nVq <= 0 || vocab <= 0 || hidden <= 0) {
        return JNI_FALSE;
    }
    const int64_t total = static_cast<int64_t>(nVq) * vocab * hidden;
    if (total <= 0 || total > env->GetArrayLength(weights)) {
        return JNI_FALSE;
    }
    jfloat* wPtr = env->GetFloatArrayElements(weights, nullptr);
    if (!wPtr) {
        return JNI_FALSE;
    }
    auto& cache = embCache();
    std::lock_guard<std::mutex> lock(cache.mu);
    cache.fp16Weights.resize(static_cast<size_t>(total));
    for (int64_t i = 0; i < total; ++i) {
        cache.fp16Weights[static_cast<size_t>(i)] = floatToHalfBits(wPtr[i]);
    }
    env->ReleaseFloatArrayElements(weights, wPtr, JNI_ABORT);

    cache.fp16VecScratch.resize(static_cast<size_t>(hidden));
    cache.fp32Scratch.resize(static_cast<size_t>(hidden));
    cache.nVq = static_cast<int>(nVq);
    cache.vocab = static_cast<int>(vocab);
    cache.hidden = static_cast<int>(hidden);
#if defined(__aarch64__) && defined(__ARM_FEATURE_FP16_VECTOR_ARITHMETIC)
    cache.useFp16Vec = hasArmFp16Vec();
#else
    cache.useFp16Vec = false;
#endif
    cache.loaded = true;
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeEmbMatVec(
    JNIEnv* env,
    jobject,
    jint ch,
    jfloatArray vec,
    jfloatArray out) {
    if (!vec || !out) return JNI_FALSE;
    auto& cache = embCache();
    std::lock_guard<std::mutex> lock(cache.mu);
    if (!cache.loaded || ch < 0 || ch >= cache.nVq) return JNI_FALSE;
    if (env->GetArrayLength(vec) < cache.hidden || env->GetArrayLength(out) < cache.vocab) {
        return JNI_FALSE;
    }

    jfloat* vPtr = env->GetFloatArrayElements(vec, nullptr);
    jfloat* oPtr = env->GetFloatArrayElements(out, nullptr);
    if (!vPtr || !oPtr) {
        if (vPtr) env->ReleaseFloatArrayElements(vec, vPtr, JNI_ABORT);
        if (oPtr) env->ReleaseFloatArrayElements(out, oPtr, JNI_ABORT);
        return JNI_FALSE;
    }

    const uint16_t* vHalfPtr = nullptr;
    if (cache.useFp16Vec) {
        for (int i = 0; i < cache.hidden; ++i) {
            cache.fp16VecScratch[static_cast<size_t>(i)] = floatToHalfBits(vPtr[i]);
        }
        vHalfPtr = cache.fp16VecScratch.data();
    }

    const int64_t chBase = static_cast<int64_t>(ch) * cache.vocab * cache.hidden;
    const uint16_t* base = cache.fp16Weights.data() + chBase;
    for (int r = 0; r < cache.vocab; ++r) {
        oPtr[r] = dotProductHalfRow(
            base + static_cast<int64_t>(r) * cache.hidden,
            vPtr,
            vHalfPtr,
            cache.hidden,
            cache.useFp16Vec);
    }

    env->ReleaseFloatArrayElements(out, oPtr, 0);
    env->ReleaseFloatArrayElements(vec, vPtr, JNI_ABORT);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeEmbCopyRow(
    JNIEnv* env,
    jobject,
    jint ch,
    jint code,
    jfloatArray out) {
    if (!out) return JNI_FALSE;
    auto& cache = embCache();
    std::lock_guard<std::mutex> lock(cache.mu);
    if (!cache.loaded || ch < 0 || ch >= cache.nVq || code < 0 || code >= cache.vocab) {
        return JNI_FALSE;
    }
    if (env->GetArrayLength(out) < cache.hidden) return JNI_FALSE;
    jfloat* oPtr = env->GetFloatArrayElements(out, nullptr);
    if (!oPtr) return JNI_FALSE;

    const int64_t offset = (static_cast<int64_t>(ch) * cache.vocab + code) * cache.hidden;
    const uint16_t* row = cache.fp16Weights.data() + offset;
    for (int i = 0; i < cache.hidden; ++i) {
        oPtr[i] = halfBitsToFloat(row[i]);
    }
    env->ReleaseFloatArrayElements(out, oPtr, 0);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeEmbRelease(JNIEnv*, jobject) {
    auto& cache = embCache();
    std::lock_guard<std::mutex> lock(cache.mu);
    cache.fp16Weights.clear();
    cache.fp16Weights.shrink_to_fit();
    cache.fp16VecScratch.clear();
    cache.fp16VecScratch.shrink_to_fit();
    cache.fp32Scratch.clear();
    cache.fp32Scratch.shrink_to_fit();
    cache.nVq = 0;
    cache.vocab = 0;
    cache.hidden = 0;
    cache.loaded = false;
    cache.useFp16Vec = false;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativeEmbBackendName(JNIEnv* env, jobject) {
    auto& cache = embCache();
    std::lock_guard<std::mutex> lock(cache.mu);
    const char* name = !cache.loaded
        ? "JVM-FP32"
        : (cache.useFp16Vec ? "NEON-FP16" : "Native-FP16-Store");
    return env->NewStringUTF(name);
}
