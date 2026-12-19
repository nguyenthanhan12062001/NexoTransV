#include "tts_engine.h"

#include <algorithm>
#include <cctype>
#include <cstdint>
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

namespace nexo::tts {
namespace {

bool translateAbortRequested(void* userData) {
    auto* flag = static_cast<const std::atomic<bool>*>(userData);
    return flag != nullptr && flag->load(std::memory_order_acquire);
}

std::string trimWhitespace(const std::string& s) {
    size_t start = 0;
    while (start < s.size() && std::isspace(static_cast<unsigned char>(s[start]))) ++start;
    size_t end = s.size();
    while (end > start && std::isspace(static_cast<unsigned char>(s[end - 1]))) --end;
    return s.substr(start, end - start);
}

std::string sanitizeUtf8Trailing(const std::string& s) {
    if (s.empty()) return s;
    size_t end = s.size();
    size_t cont = 0;
    while (end > 0 && cont < 3 && (static_cast<uint8_t>(s[end - 1]) & 0xC0u) == 0x80u) {
        --end;
        ++cont;
    }
    if (end > 0) {
        const uint8_t lead = static_cast<uint8_t>(s[end - 1]);
        size_t expectedLen = 1;
        if ((lead & 0x80u) == 0) {
            expectedLen = 1;
        } else if ((lead & 0xE0u) == 0xC0u) {
            expectedLen = 2;
        } else if ((lead & 0xF0u) == 0xE0u) {
            expectedLen = 3;
        } else if ((lead & 0xF8u) == 0xF0u) {
            expectedLen = 4;
        } else {
            return s.substr(0, end - 1);
        }
        if (cont + 1 < expectedLen) {
            return s.substr(0, end - 1);
        }
    }
    return s;
}

std::string buildTranslationPrompt(
    const std::string& sourceLang,
    const std::string& targetLang,
    const std::string& rawSourceText) {
    // Works cleanly with both HY-MT1.5 / Hunyuan-MT and Qwen2.5/Qwen3 ChatML templates.
    const std::string kConcisePrefix = "__CONCISE__:";
    const bool concise = targetLang.rfind(kConcisePrefix, 0) == 0;
    const std::string actualLang = concise ? targetLang.substr(kConcisePrefix.size()) : targetLang;

    const std::string kCtxPrefix = "__CTX_META__:";
    std::string sourceText = rawSourceText;
    std::string maxSyl;
    std::string prevCtx;
    std::string nextCtx;
    std::string glossCtx;

    if (rawSourceText.rfind(kCtxPrefix, 0) == 0) {
        const size_t nl = rawSourceText.find('\n');
        if (nl != std::string::npos) {
            const std::string header = rawSourceText.substr(kCtxPrefix.size(), nl - kCtxPrefix.size());
            sourceText = rawSourceText.substr(nl + 1);
            size_t pos = 0;
            while (pos < header.size()) {
                size_t pipe = header.find('|', pos);
                if (pipe == std::string::npos) pipe = header.size();
                const std::string token = header.substr(pos, pipe - pos);
                if (token.rfind("MAX_SYL=", 0) == 0) {
                    maxSyl = token.substr(8);
                } else if (token.rfind("PREV=", 0) == 0) {
                    prevCtx = token.substr(5);
                } else if (token.rfind("NEXT=", 0) == 0) {
                    nextCtx = token.substr(5);
                } else if (token.rfind("GLOSS=", 0) == 0) {
                    glossCtx = token.substr(6);
                }
                pos = pipe + 1;
            }
        }
    }

    std::string constraints;
    if (!maxSyl.empty()) {
        constraints += " Keep the translation within approximately " + maxSyl + " syllables.";
    }
    if (concise) {
        constraints += " Preserve only the core meaning using as few syllables as possible for a tight speaking window.";
    }
    if (!glossCtx.empty()) {
        constraints += " Use these exact glossary translations when applicable: " + glossCtx + ".";
    }

    std::string contextBlock;
    if (!prevCtx.empty()) {
        contextBlock += "Previous line (context only, do not translate): " + prevCtx + "\n";
    }
    if (!nextCtx.empty()) {
        contextBlock += "Next line (context only, do not translate): " + nextCtx + "\n";
    }

    return "<|im_start|>system\n"
           "You are a concise subtitle translator for video dubbing. "
           "Translate from " + sourceLang + " to natural spoken " + actualLang + "." +
           constraints +
           " Output ONLY the translated " + actualLang + " line without quotes, explanations, or notes.<|im_end|>\n"
           "<|im_start|>user\n" +
           contextBlock +
           (concise ? "Translate concisely into " : "Translate the following segment into ") +
           actualLang + ":\n" +
           sourceText + "<|im_end|>\n"
           "<|im_start|>assistant\n";
}

}  // namespace

bool translateBatchWithLlama(
    const TranslationLlmRequest& request,
    std::vector<std::string>& outTranslations,
    std::string& outError) {
#ifdef NEXO_HAS_LLAMA
    outTranslations.clear();
    struct stat st{};
    if (request.model_path.empty() || stat(request.model_path.c_str(), &st) != 0 || st.st_size < 4096) {
        outError = "Missing offline translation GGUF model: " + request.model_path;
        return false;
    }

    ensureLlamaBackendInitialized();

    struct OffloadPlan {
        int n_gpu_layers;
        bool offload_kqv;
        bool op_offload;
        std::string label;
    };

    ggml_backend_dev_t gpuDev = nullptr;
    if (request.use_gpu) {
        for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
            auto dev = ggml_backend_dev_get(i);
            const auto t = ggml_backend_dev_type(dev);
            if (t == GGML_BACKEND_DEVICE_TYPE_GPU || t == GGML_BACKEND_DEVICE_TYPE_IGPU) {
                gpuDev = dev;
                break;
            }
        }
    }

    const int threads = std::clamp(request.num_threads, 1, 6);
    std::vector<OffloadPlan> plans;
    if (gpuDev != nullptr) {
        plans.push_back({999, true, true, "Vulkan GPU"});
        plans.push_back({12, false, true, "Vulkan Hybrid 12L"});
    }
    plans.push_back({0, false, false, "CPU (" + std::to_string(threads) + "T)"});

    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    int ctxSize = 1024;
    std::string activePlanLabel;
    std::string lastPlanError;

    for (const auto& plan : plans) {
        auto mp = llama_model_default_params();
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        ggml_backend_dev_t devs[2] = {nullptr, nullptr};
        if (plan.n_gpu_layers > 0 && gpuDev != nullptr) {
            devs[0] = gpuDev;
            mp.devices = devs;
            mp.n_gpu_layers = plan.n_gpu_layers;
        } else {
            mp.n_gpu_layers = 0;
        }

        llama_model* candModel = llama_model_load_from_file(request.model_path.c_str(), mp);
        if (!candModel) {
            lastPlanError = "Model load failed for " + plan.label;
            continue;
        }

        for (const int tryCtx : {1024, 512}) {
            auto cp = llama_context_default_params();
            cp.n_ctx = static_cast<uint32_t>(tryCtx);
            cp.n_batch = 256;
            cp.n_ubatch = 128;
            cp.n_threads = threads;
            cp.n_threads_batch = threads;
            cp.offload_kqv = plan.offload_kqv;
            cp.op_offload = plan.op_offload;

            llama_context* candCtx = llama_init_from_model(candModel, cp);
            if (candCtx) {
                model = candModel;
                ctx = candCtx;
                ctxSize = tryCtx;
                activePlanLabel = plan.label;
                break;
            }
        }

        if (ctx != nullptr) {
            break;
        }
        lastPlanError = "Context allocation failed for " + plan.label;
        llama_model_free(candModel);
    }

    if (!model || !ctx) {
        outError = lastPlanError.empty()
            ? ("Failed to initialize offline translation model: " + request.model_path)
            : lastPlanError;
        return false;
    }

#ifdef __ANDROID__
    __android_log_print(
        ANDROID_LOG_INFO,
        "NexoTranslate",
        "Loaded GGUF translator (ctx=%d, threads=%d, backend=%s)",
        ctxSize,
        threads,
        activePlanLabel.c_str());
#else
    (void)activePlanLabel;
#endif

    const auto* vocab = llama_model_get_vocab(model);
    if (!vocab) {
        llama_free(ctx);
        llama_model_free(model);
        outError = "GGUF translation model vocabulary unavailable.";
        return false;
    }

    llama_set_abort_callback(
        ctx,
        translateAbortRequested,
        const_cast<std::atomic<bool>*>(request.external_cancelled));

    outTranslations.reserve(request.source_texts.size());
    bool failed = false;
    const int maxPromptTokens = std::max(128, ctxSize - 192);

    for (const auto& src : request.source_texts) {
        if (request.external_cancelled != nullptr &&
            request.external_cancelled->load(std::memory_order_acquire)) {
            outError = "Translation cancelled.";
            failed = true;
            break;
        }
        const std::string trimmed = trimWhitespace(src);
        if (trimmed.empty()) {
            outTranslations.push_back("");
            continue;
        }
        const std::string kCtxPrefix = "__CTX_META__:";
        std::string plainSource = trimmed;
        if (trimmed.rfind(kCtxPrefix, 0) == 0) {
            const size_t nl = trimmed.find('\n');
            if (nl != std::string::npos && nl + 1 < trimmed.size()) {
                plainSource = trimWhitespace(trimmed.substr(nl + 1));
            }
        }

        llama_memory_clear(llama_get_memory(ctx), true);
        std::string prompt = buildTranslationPrompt(
            request.source_language, request.target_language, trimmed);

        int rawEstimate = llama_tokenize(
            vocab, prompt.data(), static_cast<int>(prompt.size()), nullptr, 0, true, true);
        int tokCount = rawEstimate < 0 ? -rawEstimate : rawEstimate;
        if (tokCount >= maxPromptTokens && plainSource != trimmed) {
            // Retry without optional previous/next/glossary context header when segment is long.
            prompt = buildTranslationPrompt(
                request.source_language, request.target_language, plainSource);
            rawEstimate = llama_tokenize(
                vocab, prompt.data(), static_cast<int>(prompt.size()), nullptr, 0, true, true);
            tokCount = rawEstimate < 0 ? -rawEstimate : rawEstimate;
        }
        if (tokCount <= 0 || tokCount >= maxPromptTokens) {
            outTranslations.push_back(plainSource);
            continue;
        }

        std::vector<llama_token> tokens(static_cast<size_t>(tokCount));
        if (llama_tokenize(
                vocab, prompt.data(), static_cast<int>(prompt.size()),
                tokens.data(), tokCount, true, true) != tokCount) {
            outTranslations.push_back(plainSource);
            continue;
        }

        bool prefillOk = true;
        for (int offset = 0; offset < tokCount; offset += 256) {
            const int chunk = std::min(256, tokCount - offset);
            auto batch = llama_batch_get_one(tokens.data() + offset, chunk);
            if (llama_decode(ctx, batch) != 0) {
                prefillOk = false;
                break;
            }
        }
        if (!prefillOk) {
            outError = (request.external_cancelled != nullptr &&
                        request.external_cancelled->load(std::memory_order_acquire))
                ? "Translation cancelled."
                : "Translation prefill failed.";
            failed = true;
            break;
        }

        const int maxGen = std::min(220, ctxSize - tokCount - 4);
        if (maxGen <= 0) {
            outTranslations.push_back(plainSource);
            continue;
        }

        auto sparams = llama_sampler_chain_default_params();
        llama_sampler* sampler = llama_sampler_chain_init(sparams);
        if (!sampler) {
            outError = "Failed to initialize translation sampler.";
            failed = true;
            break;
        }
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());

        std::string generated;
        std::vector<char> pieceBuf(128);
        for (int step = 0; step < maxGen; ++step) {
            if (request.external_cancelled != nullptr &&
                request.external_cancelled->load(std::memory_order_acquire)) {
                outError = "Translation cancelled.";
                failed = true;
                break;
            }
            llama_token nextTok = llama_sampler_sample(sampler, ctx, -1);
            if (llama_vocab_is_eog(vocab, nextTok)) break;
            llama_sampler_accept(sampler, nextTok);

            int pieceLen = llama_token_to_piece(
                vocab, nextTok, pieceBuf.data(), static_cast<int>(pieceBuf.size()), 0, true);
            if (pieceLen < 0) {
                pieceBuf.resize(static_cast<size_t>(-pieceLen));
                pieceLen = llama_token_to_piece(
                    vocab, nextTok, pieceBuf.data(), static_cast<int>(pieceBuf.size()), 0, true);
            }
            if (pieceLen > 0) {
                generated.append(pieceBuf.data(), static_cast<size_t>(pieceLen));
                const size_t imEndPos = generated.find("<|im_end|>");
                if (imEndPos != std::string::npos) {
                    generated.erase(imEndPos);
                    break;
                }
            }

            auto nextBatch = llama_batch_get_one(&nextTok, 1);
            if (llama_decode(ctx, nextBatch) != 0) {
                break;
            }
        }

        llama_sampler_free(sampler);
        if (failed) break;
        const std::string cleanOut = trimWhitespace(sanitizeUtf8Trailing(generated));
        outTranslations.push_back(cleanOut.empty() ? plainSource : cleanOut);
    }

    llama_set_abort_callback(ctx, nullptr, nullptr);
    llama_free(ctx);
    llama_model_free(model);
    return !failed;
#else
    (void)request;
    (void)outTranslations;
    outError = "llama.cpp backend not compiled in this configuration.";
    return false;
#endif
}

}  // namespace nexo::tts
