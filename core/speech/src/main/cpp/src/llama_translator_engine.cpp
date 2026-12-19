#include "tts_engine.h"

#include <algorithm>
#include <array>
#include <cctype>
#include <cstdint>
#include <cstring>
#include <string>
#include <sys/stat.h>
#include <unordered_set>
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

std::string toLowerAscii(const std::string& s) {
    std::string out;
    out.reserve(s.size());
    for (unsigned char ch : s) {
        out.push_back(static_cast<char>(std::tolower(ch)));
    }
    return out;
}

std::string trimWhitespace(const std::string& s) {
    size_t start = 0;
    while (start < s.size() && std::isspace(static_cast<unsigned char>(s[start]))) ++start;
    size_t end = s.size();
    while (end > start && std::isspace(static_cast<unsigned char>(s[end - 1]))) --end;
    return s.substr(start, end - start);
}

std::string stripSurroundingQuotes(const std::string& s) {
    std::string out = trimWhitespace(s);
    if (out.size() >= 2) {
        const char first = out.front();
        const char last = out.back();
        if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
            out = trimWhitespace(out.substr(1, out.size() - 2));
        }
    }
    return out;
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

std::string normalizeSourceLangCode(const std::string& raw) {
    const std::string lower = toLowerAscii(trimWhitespace(raw));
    if (lower == "zh" || lower == "zh-cn" || lower == "zh-tw" || lower == "chinese" || lower == "mandarin") {
        return "zh";
    }
    if (lower == "yue" || lower == "cantonese") {
        return "yue";
    }
    if (lower == "en" || lower == "english") {
        return "en";
    }
    if (lower == "ja" || lower == "jp" || lower == "japanese") {
        return "ja";
    }
    if (lower == "ko" || lower == "kr" || lower == "korean") {
        return "ko";
    }
    if (lower == "th" || lower == "thai") {
        return "th";
    }
    return lower;
}

std::string sourceLangEnglishName(const std::string& code) {
    if (code == "zh") return "Chinese";
    if (code == "yue") return "Cantonese";
    if (code == "en") return "English";
    if (code == "ja") return "Japanese";
    if (code == "ko") return "Korean";
    if (code == "th") return "Thai";
    return code;
}

bool isVietnameseTarget(const std::string& targetLang) {
    const std::string lower = toLowerAscii(targetLang);
    return targetLang.find("Việt") != std::string::npos ||
        lower.find("vietnam") != std::string::npos ||
        lower == "vi";
}

std::string targetLangZhName(const std::string& actualLang) {
    if (isVietnameseTarget(actualLang)) return "越南语";
    return actualLang;
}

std::string targetLangEnName(const std::string& actualLang) {
    if (isVietnameseTarget(actualLang)) return "Vietnamese";
    return actualLang;
}

bool decodeNextCodepoint(const std::string& s, size_t& i, uint32_t& outCp) {
    if (i >= s.size()) return false;
    const uint8_t b0 = static_cast<uint8_t>(s[i]);
    if (b0 < 0x80u) {
        outCp = b0;
        ++i;
        return true;
    }
    if ((b0 & 0xE0u) == 0xC0u && i + 1 < s.size()) {
        const uint8_t b1 = static_cast<uint8_t>(s[i + 1]);
        if ((b1 & 0xC0u) == 0x80u) {
            outCp = ((b0 & 0x1Fu) << 6) | (b1 & 0x3Fu);
            i += 2;
            return true;
        }
    }
    if ((b0 & 0xF0u) == 0xE0u && i + 2 < s.size()) {
        const uint8_t b1 = static_cast<uint8_t>(s[i + 1]);
        const uint8_t b2 = static_cast<uint8_t>(s[i + 2]);
        if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u) {
            outCp = ((b0 & 0x0Fu) << 12) | ((b1 & 0x3Fu) << 6) | (b2 & 0x3Fu);
            i += 3;
            return true;
        }
    }
    if ((b0 & 0xF8u) == 0xF0u && i + 3 < s.size()) {
        const uint8_t b1 = static_cast<uint8_t>(s[i + 1]);
        const uint8_t b2 = static_cast<uint8_t>(s[i + 2]);
        const uint8_t b3 = static_cast<uint8_t>(s[i + 3]);
        if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u && (b3 & 0xC0u) == 0x80u) {
            outCp = ((b0 & 0x07u) << 18) | ((b1 & 0x3Fu) << 12) | ((b2 & 0x3Fu) << 6) | (b3 & 0x3Fu);
            i += 4;
            return true;
        }
    }
    outCp = 0xFFFDu;
    ++i;
    return true;
}

bool containsCjk(const std::string& text) {
    size_t i = 0;
    uint32_t cp = 0;
    while (decodeNextCodepoint(text, i, cp)) {
        if ((cp >= 0x4E00u && cp <= 0x9FFFu) ||
            (cp >= 0x3400u && cp <= 0x4DBFu) ||
            (cp >= 0xF900u && cp <= 0xFAFFu)) {
            return true;
        }
    }
    return false;
}

bool hasVietnameseDiacritics(const std::string& text) {
    size_t i = 0;
    uint32_t cp = 0;
    while (decodeNextCodepoint(text, i, cp)) {
        if ((cp >= 0x00C0u && cp <= 0x024Fu) || (cp >= 0x1EA0u && cp <= 0x1EF9u)) {
            return true;
        }
    }
    return false;
}

bool looksLikeEnglishOutput(const std::string& srcPlain, const std::string& candidate, const std::string& srcCode) {
    if (candidate.empty()) return false;
    if (srcCode == "en" && toLowerAscii(candidate) == toLowerAscii(srcPlain)) {
        return true;
    }
    if (hasVietnameseDiacritics(candidate)) return false;

    static const std::unordered_set<std::string> kEnStopwords = {
        "the", "is", "are", "am", "was", "were", "be", "been", "to", "of", "and",
        "or", "in", "on", "at", "for", "with", "from", "that", "this", "it", "you",
        "we", "they", "he", "she", "my", "your", "his", "her", "our", "not", "no",
        "yes", "okay", "ok", "don't", "doesn't", "didn't", "can't", "won't",
        "i'm", "you're", "it's", "that's", "we're", "what", "why", "how", "when",
        "where", "who", "have", "has", "had", "do", "does", "did", "will", "would",
        "can", "could", "should", "just", "very", "too", "so", "but", "if",
        "because", "about", "here", "there", "now", "still", "already", "really",
        "please", "sorry", "thank", "thanks", "hello", "hey", "wait", "stop",
        "want", "know", "think", "need", "like", "make", "take", "let", "let's",
    };
    static const std::unordered_set<std::string> kViAsciiWords = {
        "anh", "em", "toi", "ban", "minh", "cau", "ong", "ba", "chu", "co",
        "khong", "chua", "roi", "duoc", "cho", "cua", "nay", "kia", "day", "sao",
        "dau", "nao", "lam", "muon", "biet", "xem", "di", "ve", "noi", "nghe",
        "an", "uong", "nha", "tien", "thoi", "nhe", "nhi", "ma",
    };

    std::vector<std::string> tokens;
    std::string cur;
    for (unsigned char ch : candidate) {
        const unsigned char low = static_cast<unsigned char>(std::tolower(ch));
        if ((low >= 'a' && low <= 'z') || low == '\'') {
            cur.push_back(static_cast<char>(low));
        } else if (!cur.empty()) {
            tokens.push_back(cur);
            cur.clear();
        }
    }
    if (!cur.empty()) tokens.push_back(cur);
    if (tokens.size() < 2) return false;

    size_t enHits = 0;
    size_t viHits = 0;
    for (const auto& tok : tokens) {
        if (kEnStopwords.count(tok)) ++enHits;
        if (kViAsciiWords.count(tok)) ++viHits;
    }
    if (viHits >= 2) return false;
    if (tokens.size() >= 4) return enHits >= 2 && enHits > viHits;
    if (tokens.size() == 3) return enHits >= 2 && viHits == 0;
    return enHits == tokens.size() && viHits == 0;
}

struct ParsedSegmentMeta {
    bool concise = false;
    std::string actualLang;
    std::string sourceText;
    std::string maxSyl;
    std::string prevCtx;
    std::string nextCtx;
    std::string glossCtx;
    std::string pronCtx;
};

ParsedSegmentMeta parseSegmentMeta(const std::string& targetLang, const std::string& rawSourceText) {
    ParsedSegmentMeta meta;
    const std::string kConcisePrefix = "__CONCISE__:";
    meta.concise = targetLang.rfind(kConcisePrefix, 0) == 0;
    meta.actualLang = meta.concise ? targetLang.substr(kConcisePrefix.size()) : targetLang;
    meta.sourceText = rawSourceText;

    const std::string kCtxPrefix = "__CTX_META__:";
    if (rawSourceText.rfind(kCtxPrefix, 0) == 0) {
        const size_t nl = rawSourceText.find('\n');
        if (nl != std::string::npos) {
            const std::string header = rawSourceText.substr(kCtxPrefix.size(), nl - kCtxPrefix.size());
            meta.sourceText = rawSourceText.substr(nl + 1);
            size_t pos = 0;
            while (pos < header.size()) {
                size_t pipe = header.find('|', pos);
                if (pipe == std::string::npos) pipe = header.size();
                const std::string token = header.substr(pos, pipe - pos);
                if (token.rfind("MAX_SYL=", 0) == 0) {
                    meta.maxSyl = token.substr(8);
                } else if (token.rfind("PREV=", 0) == 0) {
                    meta.prevCtx = token.substr(5);
                } else if (token.rfind("NEXT=", 0) == 0) {
                    meta.nextCtx = token.substr(5);
                } else if (token.rfind("GLOSS=", 0) == 0) {
                    meta.glossCtx = token.substr(6);
                } else if (token.rfind("PRON=", 0) == 0) {
                    meta.pronCtx = token.substr(5);
                }
                pos = pipe + 1;
            }
        }
    }
    return meta;
}

std::string buildGlossLines(const std::string& glossCtx, bool useZh) {
    if (glossCtx.empty()) return "";
    std::string out;
    size_t pos = 0;
    while (pos < glossCtx.size()) {
        size_t semi = glossCtx.find(';', pos);
        if (semi == std::string::npos) semi = glossCtx.size();
        const std::string entry = trimWhitespace(glossCtx.substr(pos, semi - pos));
        const size_t eq = entry.find('=');
        if (eq != std::string::npos) {
            const std::string srcTerm = trimWhitespace(entry.substr(0, eq));
            const std::string dstTerm = trimWhitespace(entry.substr(eq + 1));
            if (!srcTerm.empty() && !dstTerm.empty()) {
                if (useZh) {
                    out += srcTerm + " 翻译成 " + dstTerm + "\n";
                } else {
                    out += srcTerm + " -> " + dstTerm + "\n";
                }
            }
        }
        pos = semi + 1;
    }
    return out;
}

#ifdef NEXO_HAS_LLAMA
std::string applyChatTemplateOrFallback(
    const char* chatTemplate,
    const std::string& systemPrompt,
    const std::string& userPrompt,
    bool isHyMtModel) {
    std::vector<llama_chat_message> msgs;
    if (!systemPrompt.empty()) {
        msgs.push_back({"system", systemPrompt.c_str()});
    }
    msgs.push_back({"user", userPrompt.c_str()});

    if (chatTemplate != nullptr && chatTemplate[0] != '\0') {
        int needed = llama_chat_apply_template(chatTemplate, msgs.data(), msgs.size(), true, nullptr, 0);
        if (needed > 0) {
            std::string buf(static_cast<size_t>(needed) + 1, '\0');
            int written = llama_chat_apply_template(
                chatTemplate, msgs.data(), msgs.size(), true, &buf[0], static_cast<int>(buf.size()));
            if (written > 0) {
                buf.resize(static_cast<size_t>(written));
                return buf;
            }
        }
    }

    if (isHyMtModel) {
        return userPrompt + "\n";
    }

    std::string out;
    if (!systemPrompt.empty()) {
        out += "<|im_start|>system\n" + systemPrompt + "<|im_end|>\n";
    }
    out += "<|im_start|>user\n" + userPrompt + "<|im_end|>\n<|im_start|>assistant\n";
    return out;
}
#endif

std::string buildFormattedTranslationPrompt(
    const std::string& sourceLang,
    const std::string& targetLang,
    const std::string& rawSourceText,
    bool includeFewShot,
    bool includeContext,
    bool isHyMtModel,
    const char* chatTemplate) {
    const std::string srcCode = normalizeSourceLangCode(sourceLang);
    const std::string srcEn = sourceLangEnglishName(srcCode);
    const ParsedSegmentMeta meta = parseSegmentMeta(targetLang, rawSourceText);
    const bool isZhSource = (srcCode == "zh" || srcCode == "yue");
    const bool isViTarget = isVietnameseTarget(meta.actualLang);
    const std::string targetZh = targetLangZhName(meta.actualLang);
    const std::string targetEn = targetLangEnName(meta.actualLang);

    if (isHyMtModel) {
        // Use official Tencent HY-MT1.5 concise templates (no verbose English system prompt).
        std::string userPrompt;
        if (isZhSource) {
            if (includeContext && !meta.glossCtx.empty()) {
                const std::string glossLines = buildGlossLines(meta.glossCtx, true);
                if (!glossLines.empty()) {
                    userPrompt += "参考下面的翻译：\n" + glossLines;
                }
            }
            if (includeContext && !meta.prevCtx.empty()) {
                userPrompt += "上文参考（不要翻译上文）：" + meta.prevCtx + "\n";
            }
            if (includeContext && !meta.pronCtx.empty()) {
                userPrompt += "代词称谓保持一致：" + meta.pronCtx + "\n";
            }
            if (includeContext && !meta.prevCtx.empty()) {
                userPrompt += "参考上面的信息，把下面的文本翻译成" + targetZh +
                    "，注意不需要翻译上文，也不要额外解释";
            } else {
                userPrompt += "将以下文本翻译为" + targetZh +
                    "，注意只需要输出翻译后的结果，不要额外解释";
            }
            if (meta.concise) {
                userPrompt += "，尽量简短自然";
                if (!meta.maxSyl.empty()) {
                    userPrompt += "，约" + meta.maxSyl + "个音节以内";
                }
            }
            userPrompt += "：\n\n" + meta.sourceText;
        } else {
            if (includeContext && !meta.glossCtx.empty()) {
                const std::string glossLines = buildGlossLines(meta.glossCtx, false);
                if (!glossLines.empty()) {
                    userPrompt += "Glossary:\n" + glossLines;
                }
            }
            if (includeContext && !meta.prevCtx.empty()) {
                userPrompt += "Context (do not translate): " + meta.prevCtx + "\n";
            }
            userPrompt += "Translate the following segment into " + targetEn +
                (meta.concise ? " concisely" : "") +
                ", without additional explanation.\n\n" + meta.sourceText;
        }
#ifdef NEXO_HAS_LLAMA
        return applyChatTemplateOrFallback(chatTemplate, "", userPrompt, true);
#else
        (void)chatTemplate;
        return userPrompt;
#endif
    }

    // ChatML / Qwen2.5 Instruct fallback with concise system prompt + Vietnamese few-shot.
    std::string systemPrompt = "Translate from " + srcEn + " into natural spoken " + targetEn +
        ". Output ONLY the " + targetEn + " translation without quotes or explanation.";
    if (meta.concise) {
        systemPrompt += " Keep it as short as possible while preserving core meaning.";
    }
    if (includeContext && !meta.maxSyl.empty()) {
        systemPrompt += " Target around " + meta.maxSyl + " syllables.";
    }
    if (includeContext && !meta.pronCtx.empty()) {
        systemPrompt += " Use pronouns: " + meta.pronCtx + ".";
    }
    if (includeContext && !meta.glossCtx.empty()) {
        systemPrompt += " Glossary: " + meta.glossCtx + ".";
    }

    std::string userPrompt;
    if (includeFewShot && !meta.concise && isZhSource && isViTarget) {
        userPrompt +=
            "Ví dụ:\n"
            "Nguồn: 你怎么这么晚才回来？\nDịch: Sao giờ này cậu mới về thế?\n"
            "Nguồn: 别急，我们慢慢说。\nDịch: Đừng vội, cứ từ từ nói thôi.\n\n";
    }
    if (includeContext && !meta.prevCtx.empty()) {
        userPrompt += "Câu trước (chỉ tham khảo): " + meta.prevCtx + "\n";
    }
    if (includeContext && !meta.nextCtx.empty()) {
        userPrompt += "Câu sau (chỉ tham khảo): " + meta.nextCtx + "\n";
    }
    userPrompt += "Dịch sang " + targetEn + ":\n" + meta.sourceText;

#ifdef NEXO_HAS_LLAMA
    return applyChatTemplateOrFallback(chatTemplate, systemPrompt, userPrompt, false);
#else
    (void)chatTemplate;
    return systemPrompt + "\n\n" + userPrompt;
#endif
}

bool hasRepeatedTokenLoop(const std::string& text) {
    std::vector<std::string> words;
    size_t i = 0;
    while (i < text.size()) {
        while (i < text.size() && std::isspace(static_cast<unsigned char>(text[i]))) ++i;
        if (i >= text.size()) break;
        size_t j = i;
        while (j < text.size() && !std::isspace(static_cast<unsigned char>(text[j]))) ++j;
        words.push_back(text.substr(i, j - i));
        i = j;
    }
    if (words.size() < 6) return false;
    for (size_t n = 1; n <= 4; ++n) {
        if (words.size() < n * 3) continue;
        for (size_t start = 0; start + n * 3 <= words.size(); ++start) {
            bool match = true;
            for (size_t k = 0; k < n; ++k) {
                if (words[start + k] != words[start + n + k] ||
                    words[start + k] != words[start + 2 * n + k]) {
                    match = false;
                    break;
                }
            }
            if (match) return true;
        }
    }
    return false;
}

bool isDegenerateOutput(
    const std::string& srcPlain,
    const std::string& candidate,
    const std::string& srcCode,
    bool expectVietnamese) {
    if (candidate.empty()) return true;
    const size_t maxExpected = std::max<size_t>(64, srcPlain.size() * 6);
    if (candidate.size() > maxExpected) return true;
    if (hasRepeatedTokenLoop(candidate)) return true;
    for (unsigned char ch : candidate) {
        if (ch < 0x20 && ch != '\t' && ch != ' ') return true;
    }
    if (expectVietnamese) {
        if (containsCjk(candidate)) return true;
        if (looksLikeEnglishOutput(srcPlain, candidate, srcCode)) return true;
    }
    return false;
}

bool stripStopMarker(std::string& text) {
    static const std::array<const char*, 6> kStopMarkers = {
        "<|im_end|>",
        "<|endoftext|>",
        "<｜end▁of▁sentence｜>",
        "<|end_of_sentence|>",
        "<|eot_id|>",
        "</s>",
    };
    bool found = false;
    size_t earliest = std::string::npos;
    for (const char* marker : kStopMarkers) {
        const size_t pos = text.find(marker);
        if (pos != std::string::npos && (earliest == std::string::npos || pos < earliest)) {
            earliest = pos;
            found = true;
        }
    }
    if (found) {
        text.erase(earliest);
    }
    return found;
}

#ifdef NEXO_HAS_LLAMA
struct CachedTranslatorState {
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    std::string model_path;
    int num_threads = 0;
    bool use_gpu = false;
    int ctx_size = 0;
    std::string active_plan_label;
    bool is_hymt_model = false;
    std::string chat_template;
    ino_t inode = 0;
    off_t size = 0;
    timespec mtime{};
};

CachedTranslatorState g_translator_cache;

void freeTranslatorCacheInternal() {
    if (g_translator_cache.ctx != nullptr) {
        llama_set_abort_callback(g_translator_cache.ctx, nullptr, nullptr);
        llama_free(g_translator_cache.ctx);
        g_translator_cache.ctx = nullptr;
    }
    if (g_translator_cache.model != nullptr) {
        llama_model_free(g_translator_cache.model);
        g_translator_cache.model = nullptr;
    }
    g_translator_cache.model_path.clear();
    g_translator_cache.num_threads = 0;
    g_translator_cache.use_gpu = false;
    g_translator_cache.ctx_size = 0;
    g_translator_cache.active_plan_label.clear();
    g_translator_cache.is_hymt_model = false;
    g_translator_cache.chat_template.clear();
    g_translator_cache.inode = 0;
    g_translator_cache.size = 0;
    g_translator_cache.mtime = {};
}

bool detectHyMtModel(const llama_model* model, const std::string& modelPath) {
    const std::string lowerPath = toLowerAscii(modelPath);
    if (lowerPath.find("hy-mt") != std::string::npos ||
        lowerPath.find("hymt") != std::string::npos ||
        lowerPath.find("hunyuan") != std::string::npos) {
        return true;
    }
    if (model != nullptr) {
        char nameBuf[256] = {};
        const int len = llama_model_meta_val_str(model, "general.name", nameBuf, sizeof(nameBuf));
        if (len > 0) {
            const std::string lowerName = toLowerAscii(std::string(nameBuf));
            if (lowerName.find("hy-mt") != std::string::npos ||
                lowerName.find("hymt") != std::string::npos ||
                lowerName.find("hunyuan") != std::string::npos) {
                return true;
            }
        }
    }
    return false;
}

bool ensureTranslatorLoaded(
    const TranslationLlmRequest& request,
    const struct stat& st,
    std::string& outError) {
    const int threads = std::clamp(request.num_threads, 1, 6);
    const bool cacheHit = g_translator_cache.model != nullptr &&
        g_translator_cache.ctx != nullptr &&
        g_translator_cache.model_path == request.model_path &&
        g_translator_cache.num_threads == threads &&
        g_translator_cache.use_gpu == request.use_gpu &&
        g_translator_cache.inode == st.st_ino &&
        g_translator_cache.size == st.st_size &&
        g_translator_cache.mtime.tv_sec == st.st_mtim.tv_sec &&
        g_translator_cache.mtime.tv_nsec == st.st_mtim.tv_nsec;
    if (cacheHit) {
        return true;
    }

    freeTranslatorCacheInternal();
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

    std::vector<OffloadPlan> plans;
    if (gpuDev != nullptr) {
        plans.push_back({16, false, true, "Vulkan Hybrid 16L"});
        plans.push_back({999, true, true, "Vulkan GPU"});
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

        const int trainCtx = llama_model_n_ctx_train(candModel);
        const std::array<int, 3> candidates = {2048, 1024, 512};
        for (const int rawTryCtx : candidates) {
            const int tryCtx = trainCtx > 0 ? std::min(rawTryCtx, trainCtx) : rawTryCtx;
            if (tryCtx < 512) continue;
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

    const char* rawTemplate = llama_model_chat_template(model, nullptr);
    g_translator_cache.model = model;
    g_translator_cache.ctx = ctx;
    g_translator_cache.model_path = request.model_path;
    g_translator_cache.num_threads = threads;
    g_translator_cache.use_gpu = request.use_gpu;
    g_translator_cache.ctx_size = ctxSize;
    g_translator_cache.active_plan_label = activePlanLabel;
    g_translator_cache.is_hymt_model = detectHyMtModel(model, request.model_path);
    g_translator_cache.chat_template = rawTemplate ? std::string(rawTemplate) : "";
    g_translator_cache.inode = st.st_ino;
    g_translator_cache.size = st.st_size;
    g_translator_cache.mtime = st.st_mtim;

#ifdef __ANDROID__
    __android_log_print(
        ANDROID_LOG_INFO,
        "NexoTranslate",
        "Loaded GGUF translator (ctx=%d, threads=%d, backend=%s, hymt=%d, hasTpl=%d)",
        ctxSize,
        threads,
        activePlanLabel.c_str(),
        g_translator_cache.is_hymt_model ? 1 : 0,
        g_translator_cache.chat_template.empty() ? 0 : 1);
#endif
    return true;
}
#endif

}  // namespace

void releaseTranslatorCache() {
#ifdef NEXO_HAS_LLAMA
    freeTranslatorCacheInternal();
#endif
}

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

    if (!ensureTranslatorLoaded(request, st, outError)) {
        return false;
    }

    llama_model* model = g_translator_cache.model;
    llama_context* ctx = g_translator_cache.ctx;
    const int ctxSize = g_translator_cache.ctx_size;
    const bool isHyMtModel = g_translator_cache.is_hymt_model;
    const char* chatTemplate = g_translator_cache.chat_template.empty()
        ? nullptr
        : g_translator_cache.chat_template.c_str();

    const auto* vocab = llama_model_get_vocab(model);
    if (!vocab) {
        freeTranslatorCacheInternal();
        outError = "GGUF translation model vocabulary unavailable.";
        return false;
    }
    const int32_t nVocab = llama_vocab_n_tokens(vocab);
    const std::string srcCode = normalizeSourceLangCode(request.source_language);
    const bool expectVietnamese = isVietnameseTarget(request.target_language);

    llama_set_abort_callback(
        ctx,
        translateAbortRequested,
        const_cast<std::atomic<bool>*>(request.external_cancelled));

    outTranslations.reserve(request.source_texts.size());
    bool failed = false;
    const int maxPromptTokens = std::max(128, ctxSize - 224);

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
        const ParsedSegmentMeta meta = parseSegmentMeta(request.target_language, trimmed);
        const std::string plainSource = trimWhitespace(meta.sourceText);

        auto runGeneration = [&](const std::string& promptText,
                                 bool retrySampling,
                                 std::string& outClean,
                                 bool& outOk) -> bool {
            outClean.clear();
            outOk = false;
            llama_memory_clear(llama_get_memory(ctx), true);
            const bool addBos = chatTemplate == nullptr;
            int rawEst = llama_tokenize(
                vocab, promptText.data(), static_cast<int>(promptText.size()), nullptr, 0, addBos, true);
            int tCount = rawEst < 0 ? -rawEst : rawEst;
            if (tCount <= 0 || tCount >= maxPromptTokens) {
                return false;
            }
            std::vector<llama_token> toks(static_cast<size_t>(tCount));
            if (llama_tokenize(
                    vocab, promptText.data(), static_cast<int>(promptText.size()),
                    toks.data(), tCount, addBos, true) != tCount) {
                return false;
            }
            for (int offset = 0; offset < tCount; offset += 256) {
                const int chunk = std::min(256, tCount - offset);
                auto batch = llama_batch_get_one(toks.data() + offset, chunk);
                if (llama_decode(ctx, batch) != 0) {
                    outError = (request.external_cancelled != nullptr &&
                                request.external_cancelled->load(std::memory_order_acquire))
                        ? "Translation cancelled."
                        : "Translation prefill failed.";
                    failed = true;
                    return false;
                }
            }
            const int maxGen = std::min(220, ctxSize - tCount - 4);
            if (maxGen <= 0) return false;

            auto sparams = llama_sampler_chain_default_params();
            llama_sampler* sampler = llama_sampler_chain_init(sparams);
            if (!sampler) {
                outError = "Failed to initialize translation sampler.";
                failed = true;
                return false;
            }
            llama_sampler_chain_add(
                sampler,
                llama_sampler_init_penalties(
                    nVocab,
                    64,
                    retrySampling ? 1.15f : 1.08f,
                    0.0f,
                    0.0f));
            if (retrySampling) {
                llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.90f, 1));
                llama_sampler_chain_add(sampler, llama_sampler_init_temp(0.35f));
                llama_sampler_chain_add(sampler, llama_sampler_init_dist(42u));
            } else {
                llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
            }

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
                    if (stripStopMarker(generated)) {
                        break;
                    }
                    if (generated.size() > std::max<size_t>(160, plainSource.size() * 7)) {
                        break;
                    }
                }
                auto nextBatch = llama_batch_get_one(&nextTok, 1);
                if (llama_decode(ctx, nextBatch) != 0) break;
            }
            llama_sampler_free(sampler);
            if (failed) return false;
            (void)stripStopMarker(generated);
            outClean = stripSurroundingQuotes(sanitizeUtf8Trailing(generated));
            outOk = true;
            return true;
        };

        auto estimateTokens = [&](const std::string& text) -> int {
            const bool addBos = chatTemplate == nullptr;
            const int rawEst = llama_tokenize(
                vocab, text.data(), static_cast<int>(text.size()), nullptr, 0, addBos, true);
            return rawEst < 0 ? -rawEst : rawEst;
        };

        std::string prompt = buildFormattedTranslationPrompt(
            request.source_language, request.target_language, trimmed,
            /*includeFewShot=*/true, /*includeContext=*/true, isHyMtModel, chatTemplate);
        int tokCount = estimateTokens(prompt);
        if (tokCount >= maxPromptTokens) {
            prompt = buildFormattedTranslationPrompt(
                request.source_language, request.target_language, trimmed,
                /*includeFewShot=*/false, /*includeContext=*/true, isHyMtModel, chatTemplate);
            tokCount = estimateTokens(prompt);
        }
        if (tokCount >= maxPromptTokens && plainSource != trimmed) {
            prompt = buildFormattedTranslationPrompt(
                request.source_language, request.target_language, plainSource,
                /*includeFewShot=*/false, /*includeContext=*/false, isHyMtModel, chatTemplate);
            tokCount = estimateTokens(prompt);
        }
        if (tokCount <= 0 || tokCount >= maxPromptTokens) {
            outTranslations.push_back(plainSource);
            continue;
        }

        std::string firstOut;
        bool genOk = false;
        runGeneration(prompt, /*retrySampling=*/false, firstOut, genOk);
        if (failed) break;
        if (!genOk) {
            outTranslations.push_back(plainSource);
            continue;
        }

        if (isDegenerateOutput(plainSource, firstOut, srcCode, expectVietnamese)) {
            std::string retryOut;
            bool retryOk = false;
            // Clean retry with minimal official prompt (no context header) + slight sampling variation.
            const std::string retryPrompt = buildFormattedTranslationPrompt(
                request.source_language, meta.actualLang, plainSource,
                /*includeFewShot=*/false, /*includeContext=*/false, isHyMtModel, chatTemplate);
            runGeneration(retryPrompt, /*retrySampling=*/true, retryOut, retryOk);
            if (failed) break;
            if (retryOk && !isDegenerateOutput(plainSource, retryOut, srcCode, expectVietnamese)) {
                outTranslations.push_back(retryOut);
            } else {
                // Prefer retry output if it at least removed CJK/English compared to firstOut.
                const bool retryHasLessCjk = !retryOut.empty() && !containsCjk(retryOut) && containsCjk(firstOut);
                if (retryHasLessCjk) {
                    outTranslations.push_back(retryOut);
                } else {
                    outTranslations.push_back(!firstOut.empty() ? firstOut : (!retryOut.empty() ? retryOut : plainSource));
                }
            }
        } else {
            outTranslations.push_back(firstOut);
        }
    }

    llama_set_abort_callback(ctx, nullptr, nullptr);
    if (failed) {
        freeTranslatorCacheInternal();
    }
    return !failed;
#else
    (void)request;
    (void)outTranslations;
    outError = "llama.cpp backend not compiled in this configuration.";
    return false;
#endif
}

}  // namespace nexo::tts
