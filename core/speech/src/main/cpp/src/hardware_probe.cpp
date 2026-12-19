#include "tts_engine.h"

#include <algorithm>
#include <cstdio>
#include <dlfcn.h>
#include <fstream>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifdef NEXO_HAS_LLAMA
#include "ggml-backend.h"
#include "llama.h"
#endif

namespace nexo::tts {
namespace {

#ifdef NEXO_HAS_LLAMA
std::once_flag g_llama_init_once;
#endif

int readIntFile(const std::string& path) {
    std::ifstream in(path);
    int value = 0;
    if (in >> value) {
        return value;
    }
    return 0;
}

void detectCpuTopology(HardwareInfo& info) {
    const int total = std::max(1, static_cast<int>(std::thread::hardware_concurrency()));
    info.total_cores = total;

    std::vector<int> metrics;
    metrics.reserve(total);
    int highestMetric = 0;
    for (int i = 0; i < total; ++i) {
        const std::string path = "/sys/devices/system/cpu/cpu" + std::to_string(i) + "/cpufreq/cpuinfo_max_freq";
        int val = readIntFile(path);
        if (val <= 0) {
            const std::string capPath = "/sys/devices/system/cpu/cpu" + std::to_string(i) + "/cpu_capacity";
            val = readIntFile(capPath);
        }
        metrics.push_back(val);
        if (val > highestMetric) highestMetric = val;
    }

    if (highestMetric > 0) {
        std::vector<int> uniqueDesc;
        for (int v : metrics) {
            if (v > 0 && std::find(uniqueDesc.begin(), uniqueDesc.end(), v) == uniqueDesc.end()) {
                uniqueDesc.push_back(v);
            }
        }
        std::sort(uniqueDesc.begin(), uniqueDesc.end(), std::greater<int>());

        int threshold = highestMetric;
        if (uniqueDesc.size() >= 2) {
            const int lowest = uniqueDesc.back();
            const double spread = static_cast<double>(highestMetric - lowest) / static_cast<double>(highestMetric);
            if (spread > 0.10) {
                double maxDrop = -1.0;
                for (size_t i = 0; i + 1 < uniqueDesc.size(); ++i) {
                    const double drop = static_cast<double>(uniqueDesc[i] - uniqueDesc[i + 1]) /
                        static_cast<double>(uniqueDesc[i]);
                    if (drop >= maxDrop) {
                        maxDrop = drop;
                        threshold = uniqueDesc[i];
                    }
                }
            } else {
                threshold = lowest;
            }
        }

        int bigCount = 0;
        for (int v : metrics) {
            if (v >= threshold) {
                ++bigCount;
            }
        }
        info.big_cores = std::max(1, bigCount);
    } else {
        info.big_cores = std::max(1, total / 2);
    }
    info.recommended_threads = std::clamp(info.big_cores, 1, 4);
}

void detectVulkanGpu(HardwareInfo& info) {
    bool hasVulkan11Plus = false;
    bool hasGetFeatures2 = false;

    void* vkLib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (vkLib) {
        using PFN_vkEnumerateInstanceVersion = int32_t (*)(uint32_t*);
        auto enumVer = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
            dlsym(vkLib, "vkEnumerateInstanceVersion"));
        if (enumVer) {
            uint32_t ver = 0;
            if (enumVer(&ver) == 0) {
                const uint32_t major = (ver >> 22) & 0x7FU;
                const uint32_t minor = (ver >> 12) & 0x3FFU;
                const uint32_t patch = ver & 0xFFFU;
                info.vulkan_version = std::to_string(major) + "." + std::to_string(minor) + "." + std::to_string(patch);
                hasVulkan11Plus = (major > 1) || (major == 1 && minor >= 1);
            }
        } else {
            info.vulkan_version = "1.0.0";
        }
        hasGetFeatures2 = dlsym(vkLib, "vkGetPhysicalDeviceFeatures2") != nullptr;
        dlclose(vkLib);
    }

    info.gpu_supported = false;
    if (hasVulkan11Plus && hasGetFeatures2) {
#ifdef NEXO_HAS_LLAMA
        ensureLlamaBackendInitialized();
        for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
            auto dev = ggml_backend_dev_get(i);
            const auto t = ggml_backend_dev_type(dev);
            if (t == GGML_BACKEND_DEVICE_TYPE_GPU || t == GGML_BACKEND_DEVICE_TYPE_IGPU) {
                info.gpu_supported = true;
                const char* desc = ggml_backend_dev_description(dev);
                info.gpu_name = (desc && desc[0] != '\0')
                    ? std::string(desc)
                    : ("System Vulkan " + info.vulkan_version);
                break;
            }
        }
#else
        info.gpu_supported = true;
        info.gpu_name = "System Vulkan " + info.vulkan_version;
#endif
    }
}

}  // namespace

void ensureLlamaBackendInitialized() {
#ifdef NEXO_HAS_LLAMA
    std::call_once(g_llama_init_once, []() {
        try {
            llama_backend_init();
        } catch (...) {
        }
    });
#endif
}

HardwareInfo probeHardwareCapabilities() {
    HardwareInfo info;
    detectCpuTopology(info);
    detectVulkanGpu(info);
    return info;
}

}  // namespace nexo::tts
