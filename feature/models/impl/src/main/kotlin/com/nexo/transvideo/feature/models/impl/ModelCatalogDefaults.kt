package com.nexo.transvideo.feature.models.impl

import com.nexo.transvideo.core.model.ModelCategory
import com.nexo.transvideo.core.model.ModelFileSpec
import com.nexo.transvideo.core.model.ModelPack
import com.nexo.transvideo.core.model.SourceLanguage

object ModelCatalogDefaults {

    const val PACK_VAD_SILERO = "vad-silero-v5"
    const val PACK_ASR_SENSEVOICE_MULTI = "asr-sensevoice-multi"
    const val PACK_MT_HYMT_1_8B = "mt-hymt-1.5-1.8b-q4"
    const val PACK_MT_QWEN2_5_0_5B = "mt-qwen2.5-0.5b-q4"
    const val PACK_TTS_PIPER_VI = "tts-piper-vi-vais1000"
    const val PACK_TTS_VIENEU_TURBO = "tts-vieneu-turbo-48k"

    fun initialCatalog(): List<ModelPack> = listOf(
        ModelPack(
            id = PACK_VAD_SILERO,
            title = "Silero VAD v5",
            subtitle = "Phát hiện đoạn có giọng nói chính xác, loại bỏ nhạc nền trước khi nhận dạng.",
            category = ModelCategory.VAD,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "5.0",
            sizeMb = 2,
            recommendedForLowRam = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "silero_vad_v5.onnx",
                    downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad_v5.onnx",
                    relativePath = "silero_vad_v5.onnx",
                    expectedMinBytes = 1_500_000L,
                )
            ),
        ),
        ModelPack(
            id = PACK_ASR_SENSEVOICE_MULTI,
            title = "SenseVoice Multilingual (Int8)",
            subtitle = "Nhận dạng tiếng Trung, Quảng Đông, Anh, Nhật, Hàn kèm dấu câu & timestamp qua Sherpa-ONNX.",
            category = ModelCategory.ASR,
            supportedLanguages = setOf(
                SourceLanguage.CHINESE,
                SourceLanguage.CANTONESE,
                SourceLanguage.ENGLISH,
                SourceLanguage.JAPANESE,
                SourceLanguage.KOREAN,
            ),
            version = "2024-07-17",
            sizeMb = 230,
            recommendedForLowRam = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "model.int8.onnx",
                    downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/model.int8.onnx",
                    relativePath = "model.int8.onnx",
                    expectedMinBytes = 50_000_000L,
                ),
                ModelFileSpec(
                    fileName = "tokens.txt",
                    downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/tokens.txt",
                    relativePath = "tokens.txt",
                    expectedMinBytes = 10_000L,
                ),
            ),
        ),
        ModelPack(
            id = PACK_MT_HYMT_1_8B,
            title = "HY-MT1.5 1.8B (GGUF Q4_K_M)",
            subtitle = "AI chuyên dịch đa ngôn ngữ (Trung/Nhật/Hàn/Anh → Việt) trực tiếp, mượt khẩu ngữ.",
            category = ModelCategory.TRANSLATION,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "1.5-Q4_K_M",
            sizeMb = 1120,
            recommendedForLowRam = false,
            files = listOf(
                ModelFileSpec(
                    fileName = "HY-MT1.5-1.8B-Q4_K_M.gguf",
                    downloadUrl = "https://huggingface.co/tencent/HY-MT1.5-1.8B-GGUF/resolve/main/HY-MT1.5-1.8B-Q4_K_M.gguf",
                    relativePath = "HY-MT1.5-1.8B-Q4_K_M.gguf",
                    expectedMinBytes = 300_000_000L,
                )
            ),
        ),
        ModelPack(
            id = PACK_MT_QWEN2_5_0_5B,
            title = "Qwen2.5 0.5B Instruct (GGUF Q4_K_M)",
            subtitle = "AI dịch thuật siêu nhẹ cho máy RAM 4GB, tốc độ dịch câu nhanh.",
            category = ModelCategory.TRANSLATION,
            supportedLanguages = setOf(
                SourceLanguage.CHINESE,
                SourceLanguage.ENGLISH,
                SourceLanguage.JAPANESE,
                SourceLanguage.KOREAN,
            ),
            version = "0.5B-Q4_K_M",
            sizeMb = 398,
            recommendedForLowRam = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
                    downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
                    relativePath = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
                    expectedMinBytes = 150_000_000L,
                )
            ),
        ),
        ModelPack(
            id = PACK_TTS_PIPER_VI,
            title = "Piper VITS Tiếng Việt (Vais1000)",
            subtitle = "Giọng đọc tiếng Việt gọn nhẹ, tổng hợp cực nhanh và hỗ trợ chỉnh tốc độ trực tiếp.",
            category = ModelCategory.TTS,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "1.0-medium",
            sizeMb = 68,
            recommendedForLowRam = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "vi_VN-vais1000-medium.onnx",
                    downloadUrl = "https://huggingface.co/rhasspy/piper-voices/resolve/main/vi/vi_VN/vais1000/medium/vi_VN-vais1000-medium.onnx",
                    relativePath = "vi_VN-vais1000-medium.onnx",
                    expectedMinBytes = 20_000_000L,
                ),
                ModelFileSpec(
                    fileName = "tokens.txt",
                    downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-vais1000-medium/resolve/main/tokens.txt",
                    relativePath = "tokens.txt",
                    expectedMinBytes = 500L,
                ),
            ),
        ),
        ModelPack(
            id = PACK_TTS_VIENEU_TURBO,
            title = "VieNeu-TTS Turbo 48kHz (GGUF + MOSS)",
            subtitle = "Giọng Việt tự nhiên độ trung thực cao 48kHz, hỗ trợ tăng tốc Vulkan GPU.",
            category = ModelCategory.TTS,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "3.0-turbo",
            sizeMb = 580,
            recommendedForLowRam = false,
            files = listOf(
                ModelFileSpec(
                    fileName = "vieneu_turbo.gguf",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-Turbo/resolve/main/vieneu_turbo.gguf",
                    relativePath = "vieneu_turbo.gguf",
                    expectedMinBytes = 100_000_000L,
                ),
                ModelFileSpec(
                    fileName = "moss_audio_tokenizer_nano_48k.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-Turbo/resolve/main/moss_audio_tokenizer_nano_48k.onnx",
                    relativePath = "moss_audio_tokenizer_nano_48k.onnx",
                    expectedMinBytes = 10_000_000L,
                ),
                ModelFileSpec(
                    fileName = "voices_turbo.json",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-Turbo/resolve/main/voices_turbo.json",
                    relativePath = "voices_turbo.json",
                    expectedMinBytes = 256L,
                ),
            ),
        ),
    )
}
