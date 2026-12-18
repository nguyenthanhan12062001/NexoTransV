#include "tts_engine.h"

#include <algorithm>
#include <cctype>
#include <string>
#include <sys/stat.h>
#include <vector>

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

std::string buildTranslationPrompt(
    const std::string& sourceLang,
    const std::string& targetLang,
    const std::string& sourceText) {
    // Works cleanly with both HY-MT1.5 / Hunyuan-MT and Qwen2.5/Qwen3 ChatML templates.
    return "<|im_start|>system\n"
           "You are a concise subtitle translator for video dubbing. "
           "Translate from " + sourceLang + " to natural spoken " + targetLang + ". "
           "Output ONLY the translated Vietnamese line without quotes, explanations, or notes.<|im_end|>\n"
           "<|im_start|>user\n"
           "Translate the following segment into " + targetLang + ":\n" +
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

    auto mp = llama_model_default_params();
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;
    ggml_backend_dev_t devs[2] = {nullptr, nullptr};
    bool gpuActive = false;
    if (request.use_gpu) {
        for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
            auto dev = ggml_backend_dev_get(i);
            const auto t = ggml_backend_dev_type(dev);
            if (t == GGML_BACKEND_DEVICE_TYPE_GPU || t == GGML_BACKEND_DEVICE_TYPE_IGPU) {
                devs[0] = dev;
                mp.devices = devs;
                mp.n_gpu_layers = 999;
                gpuActive = true;
                break;
            }
        }
    }
    if (!gpuActive) {
        mp.n_gpu_layers = 0;
    }

    llama_model* model = llama_model_load_from_file(request.model_path.c_str(), mp);
    if (!model && gpuActive) {
        mp.devices = nullptr;
        mp.n_gpu_layers = 0;
        gpuActive = false;
        model = llama_model_load_from_file(request.model_path.c_str(), mp);
    }
    if (!model) {
        outError = "Failed to load GGUF translation model: " + request.model_path;
        return false;
    }

    const int threads = std::clamp(request.num_threads, 1, 6);
    auto cp = llama_context_default_params();
    cp.n_ctx = 1024;
    cp.n_batch = 256;
    cp.n_ubatch = 128;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    cp.offload_kqv = gpuActive;
    cp.op_offload = gpuActive;

    llama_context* ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        llama_model_free(model);
        outError = "Failed to allocate context for offline translation model.";
        return false;
    }

    const auto* vocab = llama_model_get_vocab(model);
    if (!vocab) {
        llama_free(ctx);
        llama_model_free(model);
        outError = "GGUF translation model vocabulary unavailable.";
        return false;
    }

    llama_set_abort_callback(ctx, translateAbortRequested, const_cast<std::atomic<bool>*>(request.external_cancelled));

    outTranslations.reserve(request.source_texts.size());
    bool failed = false;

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

        llama_memory_clear(llama_get_memory(ctx), true);
        const std::string prompt = buildTranslationPrompt(
            request.source_language, request.target_language, trimmed);

        int tokCount = -llama_tokenize(
            vocab, prompt.data(), static_cast<int>(prompt.size()), nullptr, 0, true, true);
        if (tokCount <= 0 || tokCount >= 768) {
            outTranslations.push_back(trimmed);
            continue;
        }

        std::vector<llama_token> tokens(static_cast<size_t>(tokCount));
        if (llama_tokenize(
                vocab, prompt.data(), static_cast<int>(prompt.size()),
                tokens.data(), tokCount, true, true) != tokCount) {
            outTranslations.push_back(trimmed);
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
            outError = "Translation prefill failed or cancelled.";
            failed = true;
            break;
        }

        auto sparams = llama_sampler_chain_default_params();
        llama_sampler* sampler = llama_sampler_chain_init(sparams);
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());

        std::string generated;
        std::vector<char> pieceBuf(128);
        const int maxGen = std::min(220, 1024 - tokCount - 4);
        for (int step = 0; step < maxGen; ++step) {
            if (request.external_cancelled != nullptr &&
                request.external_cancelled->load(std::memory_order_acquire)) {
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
                if (generated.find("<|im_end|>") != std::string::npos) {
                    generated.erase(generated.find("<|im_end|>"));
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
        const std::string cleanOut = trimWhitespace(generated);
        outTranslations.push_back(cleanOut.empty() ? trimmed : cleanOut);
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
