package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.TranslationContextCodec
import com.nexo.transvideo.core.model.OnlineTranslationConfig
import com.nexo.transvideo.core.model.TranslationProvider
import java.security.MessageDigest

internal object DubbingTranslationSupport {

    fun isOnlineProviderActive(
        provider: TranslationProvider?,
        hasGeminiKey: Boolean,
    ): Boolean = when (provider) {
        TranslationProvider.GEMINI_API -> hasGeminiKey
        TranslationProvider.KILO_FREE,
        TranslationProvider.AUTO_SMART,
        -> true
        TranslationProvider.OFFLINE_LLAMA,
        TranslationProvider.FIREBASE_AI_LOGIC,
        null,
        -> false
    }

    fun buildBackendLabel(
        provider: TranslationProvider,
        onlineCfg: OnlineTranslationConfig?,
        hasGeminiKey: Boolean,
        useGpu: Boolean,
    ): String = when (provider) {
        TranslationProvider.KILO_FREE ->
            "Kilo Free • ${onlineCfg?.kiloModelId ?: OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID}"
        TranslationProvider.AUTO_SMART -> if (hasGeminiKey) {
            "Auto • Gemini (${onlineCfg?.geminiModelId ?: "Online"})"
        } else {
            "Auto • Kilo Free (${onlineCfg?.kiloModelId ?: OnlineTranslationConfig.DEFAULT_KILO_MODEL_ID})"
        }
        TranslationProvider.GEMINI_API ->
            "Gemini • ${onlineCfg?.geminiModelId ?: "Online"}"
        TranslationProvider.OFFLINE_LLAMA,
        TranslationProvider.FIREBASE_AI_LOGIC,
        -> if (useGpu) "llama.cpp Vulkan" else "llama.cpp CPU"
    }

    fun buildPhase1BackendLabel(
        isOnlineActive: Boolean,
        onlineCfg: OnlineTranslationConfig?,
        hasGeminiKey: Boolean,
        useGpu: Boolean,
    ): String = if (isOnlineActive && onlineCfg != null) {
        when (onlineCfg.provider) {
            TranslationProvider.KILO_FREE -> "Kilo Free • ${onlineCfg.kiloModelId}"
            TranslationProvider.AUTO_SMART -> if (hasGeminiKey) {
                "Auto • Gemini (${onlineCfg.geminiModelId})"
            } else {
                "Auto • Kilo Free (${onlineCfg.kiloModelId})"
            }
            else -> "Gemini • ${onlineCfg.geminiModelId}"
        }
    } else if (useGpu) {
        "llama.cpp Vulkan"
    } else {
        "llama.cpp CPU"
    }

    fun buildTranslationSignature(
        isOnlineActive: Boolean,
        onlineCfg: OnlineTranslationConfig?,
        hasGeminiKey: Boolean,
        offlineModelPath: String,
    ): String = if (isOnlineActive && onlineCfg != null) {
        val modelKey = when (onlineCfg.provider) {
            TranslationProvider.KILO_FREE -> "kilo:${onlineCfg.kiloModelId}"
            TranslationProvider.AUTO_SMART -> if (hasGeminiKey) {
                "auto:gemini:${onlineCfg.geminiModelId}"
            } else {
                "auto:kilo:${onlineCfg.kiloModelId}"
            }
            else -> "gemini:${onlineCfg.geminiModelId}"
        }
        "$modelKey|${onlineCfg.stylePreset.name}|${onlineCfg.customStyleInstruction.trim()}"
    } else {
        offlineModelPath
    }

    fun buildCacheKey(
        sourceText: String,
        sourceLang: String,
        targetLang: String,
        context: TranslationContextCodec.LineContext?,
        modelPath: String,
    ): String {
        val ctxPart = TranslationContextCodec.encodeLineWithContext(sourceText, context)
        val raw = "$modelPath|$sourceLang|$targetLang|$ctxPart"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }

    fun isStrictlyShorterLine(candidate: String, original: String): Boolean {
        val candTrim = candidate.trim()
        val origTrim = original.trim()
        if (candTrim.isEmpty() || origTrim.isEmpty()) return false
        val candWords = candTrim.split(Regex("\\s+")).count { it.isNotEmpty() }
        val origWords = origTrim.split(Regex("\\s+")).count { it.isNotEmpty() }
        if (candWords < origWords) return true
        return candWords == origWords && candTrim.length < origTrim.length
    }
}
