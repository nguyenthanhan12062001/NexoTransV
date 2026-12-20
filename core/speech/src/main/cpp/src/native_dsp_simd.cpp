#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <string>
#include <thread>
#include <vector>

#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#endif

#if defined(__ANDROID__) || defined(__linux__)
#include <sched.h>
#include <unistd.h>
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
Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_nativePinBigCores(
    JNIEnv*,
    jobject,
    jint maxThreads) {
#if defined(__ANDROID__) || defined(__linux__)
    const int total = std::max(1, static_cast<int>(std::thread::hardware_concurrency()));
    struct CoreScore {
        int id;
        int metric;
    };
    std::vector<CoreScore> cores;
    cores.reserve(static_cast<size_t>(total));
    int highest = 0;
    for (int i = 0; i < total; ++i) {
        const int metric = readCpuFreqMetric(i);
        if (metric > highest) highest = metric;
        cores.push_back({i, metric});
    }
    if (highest <= 0) {
        return JNI_FALSE;
    }
    std::sort(cores.begin(), cores.end(), [](const CoreScore& a, const CoreScore& b) {
        if (a.metric != b.metric) return a.metric > b.metric;
        return a.id < b.id;
    });
    const int want = std::clamp(maxThreads > 0 ? static_cast<int>(maxThreads) : 2, 1, total);
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < want; ++i) {
        CPU_SET(cores[static_cast<size_t>(i)].id, &set);
    }
    return sched_setaffinity(0, sizeof(cpu_set_t), &set) == 0 ? JNI_TRUE : JNI_FALSE;
#else
    (void)maxThreads;
    return JNI_FALSE;
#endif
}
