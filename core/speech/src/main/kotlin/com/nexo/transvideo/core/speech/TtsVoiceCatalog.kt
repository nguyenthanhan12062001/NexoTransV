package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.vieneu.VieNeuVoiceStore

data class TtsVoiceOption(
    val packId: String,
    val engineKind: TtsEngineKind,
    val speakerId: Int,
    val voiceKey: String,
    val displayName: String,
    val gender: String = "",
    val region: String = "",
    val description: String = "",
    val featuredRank: Int? = null,
    val isCloned: Boolean = false,
)

/**
 * Unified catalog of selectable Vietnamese voices across all TTS model families:
 * - Piper VITS Vais1000 (`tts-piper-vi-vais1000`): 1 single-speaker voice
 * - Piper VITS VIVOS (`tts-piper-vi-vivos-x-low`): 65 voices (Speaker ID 0–64)
 * - VieNeu-TTS v3 Nano (`tts-vieneu-nano-onnx`): 11 named 24 kHz Flow-Matching presets + Nano-only cloned voices
 * - VieNeu-TTS v3 Turbo (`tts-vieneu-turbo-onnx-fp32` / `tts-vieneu-turbo-onnx-int8` / `tts-vieneu-turbo-fused-q8` / `tts-vieneu-turbo-48k`): 25 named presets
 */
object TtsVoiceCatalog {
    const val PACK_PIPER_VAIS1000 = "tts-piper-vi-vais1000"
    const val PACK_PIPER_VIVOS = "tts-piper-vi-vivos-x-low"
    const val PACK_VIENEU_NANO = "tts-vieneu-nano-onnx"
    const val PACK_VIENEU_ONNX = "tts-vieneu-turbo-onnx-fp32"
    const val PACK_VIENEU_ONNX_INT8 = "tts-vieneu-turbo-onnx-int8"
    const val PACK_VIENEU_FUSED_Q8 = "tts-vieneu-turbo-fused-q8"
    const val PACK_VIENEU_GGUF = "tts-vieneu-turbo-48k"
    const val CLONED_VOICE_KEY_PREFIX = "clone:"

    @Volatile
    private var cachedVieNeuVoices: List<TtsVoiceOption>? = null

    @Volatile
    private var cachedVieNeuNanoVoices: List<TtsVoiceOption>? = null

    fun favoriteId(packId: String, voiceKey: String): String = "$packId::$voiceKey"

    fun isClonedVoiceKey(voiceKey: String?): Boolean {
        val k = voiceKey?.trim().orEmpty()
        return k.startsWith(CLONED_VOICE_KEY_PREFIX) || k.startsWith("clone_")
    }

    fun clonedNanoVoiceOption(info: ClonedNanoVoiceInfo): TtsVoiceOption =
        TtsVoiceOption(
            packId = PACK_VIENEU_NANO,
            engineKind = TtsEngineKind.VIENEU_NANO,
            speakerId = 0,
            voiceKey = info.voiceKey,
            displayName = info.name,
            gender = normalizeGenderLabel(info.gender),
            region = "",
            description = info.description.ifBlank { "Voice Cloning · VieNeu Nano" },
            isCloned = true,
        )

    fun voicesForPack(
        packId: String,
        clonedNanoVoices: List<ClonedNanoVoiceInfo> = emptyList(),
    ): List<TtsVoiceOption> = when (packId) {
        PACK_PIPER_VAIS1000 -> listOf(
            TtsVoiceOption(
                packId = PACK_PIPER_VAIS1000,
                engineKind = TtsEngineKind.PIPER,
                speakerId = 0,
                voiceKey = "vais1000_0",
                displayName = "Vais1000 (Chuẩn)",
                gender = "Nữ",
                region = "Bắc",
                description = "Giọng đọc đơn kênh 22kHz, nhẹ và nhanh.",
            )
        )
        PACK_PIPER_VIVOS -> (0 until 65).map { id ->
            TtsVoiceOption(
                packId = PACK_PIPER_VIVOS,
                engineKind = TtsEngineKind.PIPER,
                speakerId = id,
                voiceKey = "vivos_$id",
                displayName = "VIVOS #$id",
                description = "Giọng số $id trong bộ 65 giọng Piper VIVOS (16kHz).",
            )
        }
        PACK_VIENEU_NANO -> {
            // Strictly scope cloned voices to VieNeu-TTS v3 Nano only.
            val clonedOptions = clonedNanoVoices.map(::clonedNanoVoiceOption)
            clonedOptions + loadVieNeuNanoPresets()
        }
        PACK_VIENEU_ONNX, PACK_VIENEU_ONNX_INT8, PACK_VIENEU_FUSED_Q8, PACK_VIENEU_GGUF -> loadVieNeuPresets().map { preset ->
            preset.copy(packId = packId)
        }
        else -> emptyList()
    }

    fun defaultPackForEngine(kind: TtsEngineKind): String = when (kind) {
        TtsEngineKind.PIPER -> PACK_PIPER_VAIS1000
        TtsEngineKind.VIENEU_NANO -> PACK_VIENEU_NANO
        TtsEngineKind.VIENEU_TURBO -> PACK_VIENEU_ONNX
    }

    fun engineForPack(packId: String): TtsEngineKind = when (packId) {
        PACK_VIENEU_NANO -> TtsEngineKind.VIENEU_NANO
        PACK_VIENEU_ONNX, PACK_VIENEU_ONNX_INT8, PACK_VIENEU_FUSED_Q8, PACK_VIENEU_GGUF -> TtsEngineKind.VIENEU_TURBO
        else -> TtsEngineKind.PIPER
    }

    fun shortPackLabel(packId: String, clonedNanoCount: Int = 0): String = when (packId) {
        PACK_PIPER_VAIS1000 -> "Vais1000 (1)"
        PACK_PIPER_VIVOS -> "VIVOS (65)"
        PACK_VIENEU_NANO -> if (clonedNanoCount > 0) "VieNeu Nano (11 + $clonedNanoCount)" else "VieNeu Nano (11)"
        PACK_VIENEU_ONNX -> "VieNeu ONNX (25)"
        PACK_VIENEU_ONNX_INT8 -> "VieNeu INT8 (25)"
        PACK_VIENEU_FUSED_Q8 -> "VieNeu Q8 Fused (25)"
        PACK_VIENEU_GGUF -> "VieNeu GGUF (25)"
        else -> packId
    }

    fun resolveDisplayLabel(
        engineKind: TtsEngineKind,
        packId: String?,
        speakerId: Int,
        voiceKey: String?,
        clonedNanoVoices: List<ClonedNanoVoiceInfo> = emptyList(),
    ): String {
        val effectivePack = packId?.takeIf { it.isNotBlank() } ?: defaultPackForEngine(engineKind)
        val voices = voicesForPack(effectivePack, clonedNanoVoices)
        val match = when {
            !voiceKey.isNullOrBlank() -> voices.firstOrNull { it.voiceKey == voiceKey || it.displayName == voiceKey }
            else -> voices.firstOrNull { it.speakerId == speakerId }
        } ?: voices.firstOrNull()
        return match?.let { "${shortPackLabel(effectivePack).substringBefore(" (")} · ${it.displayName}" }
            ?: "${engineKind.displayName} #$speakerId"
    }

    private fun loadVieNeuPresets(): List<TtsVoiceOption> {
        cachedVieNeuVoices?.let { return it }
        val loaded = VieNeuVoiceStore.loadTurboPresets()
        val entries = loaded.sortedEntries().mapIndexed { idx, v ->
            TtsVoiceOption(
                packId = PACK_VIENEU_ONNX,
                engineKind = TtsEngineKind.VIENEU_TURBO,
                speakerId = idx,
                voiceKey = v.name,
                displayName = v.name,
                gender = normalizeGenderLabel(v.gender),
                region = normalizeRegionLabel(v.region),
                description = v.description,
                featuredRank = v.featuredRank,
            )
        }
        val final = entries.ifEmpty {
            listOf(
                TtsVoiceOption(
                    packId = PACK_VIENEU_ONNX,
                    engineKind = TtsEngineKind.VIENEU_TURBO,
                    speakerId = 0,
                    voiceKey = "Hải Đăng",
                    displayName = "Hải Đăng",
                    gender = "Nam",
                    region = "Bắc",
                    description = "Giọng mặc định VieNeu-TTS Turbo 48kHz.",
                )
            )
        }
        cachedVieNeuVoices = final
        return final
    }

    private fun loadVieNeuNanoPresets(): List<TtsVoiceOption> {
        cachedVieNeuNanoVoices?.let { return it }
        val (defaultName, loaded) = VieNeuVoiceStore.loadNanoPresets()
        val entries = loaded.values
            .sortedWith(compareByDescending<com.nexo.transvideo.core.speech.vieneu.VieNeuVoiceData> { it.name == defaultName })
            .mapIndexed { idx, v ->
                val region = VieNeuVoiceStore.extractRegionFromDescription(v.description)
                TtsVoiceOption(
                    packId = PACK_VIENEU_NANO,
                    engineKind = TtsEngineKind.VIENEU_NANO,
                    speakerId = idx,
                    voiceKey = v.name,
                    displayName = v.name,
                    gender = normalizeGenderLabel(v.gender),
                    region = normalizeRegionLabel(region),
                    description = v.description,
                    featuredRank = if (v.name == defaultName) 1 else null,
                )
            }
        val final = entries.ifEmpty {
            listOf(
                TtsVoiceOption(
                    packId = PACK_VIENEU_NANO,
                    engineKind = TtsEngineKind.VIENEU_NANO,
                    speakerId = 0,
                    voiceKey = "Minh Quân",
                    displayName = "Minh Quân",
                    gender = "Nam",
                    region = "Bắc",
                    description = "Nam · Bắc · Phong cách tự nhiên",
                    featuredRank = 1,
                )
            )
        }
        cachedVieNeuNanoVoices = final
        return final
    }

    private fun normalizeGenderLabel(raw: String): String {
        val lower = raw.trim().lowercase()
        return when {
            lower.contains("nam") || lower == "male" -> "Nam"
            lower.contains("nữ") || lower.contains("nu") || lower == "female" -> "Nữ"
            else -> raw.trim()
        }
    }

    private fun normalizeRegionLabel(raw: String): String {
        val lower = raw.trim().lowercase()
        return when {
            lower.contains("bắc") || lower.contains("bac") || lower.contains("north") -> "Bắc"
            lower.contains("trung") || lower.contains("central") -> "Trung"
            lower.contains("nam") || lower.contains("south") -> "Nam"
            else -> raw.trim()
        }
    }
}
