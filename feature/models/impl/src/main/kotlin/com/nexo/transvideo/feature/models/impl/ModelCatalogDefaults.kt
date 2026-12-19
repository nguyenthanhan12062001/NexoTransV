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
    const val PACK_SEP_SPLEETER_FP16 = "sep-spleeter-2stems-fp16"
    const val PACK_DIAR_PYANNOTE_3DSPEAKER = "diar-pyannote-3dspeaker"
    const val PACK_OCR_PADDLE_V4 = "ocr-paddle-v4-zh"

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
                    expectedExactBytes = 2_313_101L,
                    sha256 = "6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396",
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
                    sha256 = "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51",
                ),
                ModelFileSpec(
                    fileName = "tokens.txt",
                    downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/tokens.txt",
                    relativePath = "tokens.txt",
                    expectedMinBytes = 10_000L,
                    expectedExactBytes = 315_894L,
                    sha256 = "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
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
                    sha256 = "4383ac0c3c8e476de98ff979c2a3f069f8c4fb385e7860cf2d28da896cc477c7",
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
                    sha256 = "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",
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
            sizeMb = 82,
            recommendedForLowRam = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "vi_VN-vais1000-medium.onnx",
                    downloadUrl = "https://huggingface.co/rhasspy/piper-voices/resolve/main/vi/vi_VN/vais1000/medium/vi_VN-vais1000-medium.onnx",
                    relativePath = "vi_VN-vais1000-medium.onnx",
                    expectedMinBytes = 20_000_000L,
                    sha256 = "ec7c89e2c85f4d1edc24b6120c18aaf1bda614f06b511567eb9c7c0de15e2dab",
                ),
                ModelFileSpec(
                    fileName = "tokens.txt",
                    downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-vais1000-medium/resolve/main/tokens.txt",
                    relativePath = "tokens.txt",
                    expectedMinBytes = 500L,
                    expectedExactBytes = 921L,
                    sha256 = "87c8ef66eae5473ed0cc0366b3964c736ca6c5f676c979522ea31234e47430b9",
                ),
                ModelFileSpec(
                    fileName = "espeak-ng-data.tar.bz2",
                    downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/espeak-ng-data.tar.bz2",
                    relativePath = "espeak-ng-data.tar.bz2",
                    expectedMinBytes = 500_000L,
                    extractedMarkerPath = "espeak-ng-data/phontab",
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
        ModelPack(
            id = PACK_SEP_SPLEETER_FP16,
            title = "Spleeter 2-Stems FP16 (sherpa-onnx)",
            subtitle = "Tách giọng nói và nhạc nền/SFX offline qua sherpa-onnx v1.12.10 để lồng tiếng giữ nguyên BGM.",
            category = ModelCategory.VOCAL_SEPARATION,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "fp16",
            sizeMb = 40,
            recommendedForLowRam = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "sherpa-onnx-spleeter-2stems-fp16.tar.bz2",
                    downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/sherpa-onnx-spleeter-2stems-fp16.tar.bz2",
                    relativePath = "sherpa-onnx-spleeter-2stems-fp16.tar.bz2",
                    expectedMinBytes = 5_000_000L,
                    extractedMarkerPath = "sherpa-onnx-spleeter-2stems-fp16/vocals.onnx",
                ),
            ),
        ),
        ModelPack(
            id = PACK_DIAR_PYANNOTE_3DSPEAKER,
            title = "Pyannote 3.0 + 3D-Speaker (sherpa-onnx)",
            subtitle = "Phân tách nhiều nhân vật nói chuyện (segmentation + embedding) để gán giọng riêng từng người.",
            category = ModelCategory.DIARIZATION,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "3.0",
            sizeMb = 45,
            recommendedForLowRam = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "sherpa-onnx-pyannote-segmentation-3-0.tar.bz2",
                    downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2",
                    relativePath = "sherpa-onnx-pyannote-segmentation-3-0.tar.bz2",
                    expectedMinBytes = 1_000_000L,
                    extractedMarkerPath = "sherpa-onnx-pyannote-segmentation-3-0/model.onnx",
                ),
                ModelFileSpec(
                    fileName = "3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx",
                    // Note: upstream GitHub release tag retains original spelling "recongition".
                    downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx",
                    relativePath = "3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx",
                    expectedMinBytes = 5_000_000L,
                ),
            ),
        ),
        ModelPack(
            id = PACK_OCR_PADDLE_V4,
            title = "PaddleOCR PP-OCRv4 (ONNX)",
            subtitle = "Nhận dạng phụ đề cứng tiếng Trung/Anh offline qua ONNX Runtime, không cần Google Play Services.",
            category = ModelCategory.OCR,
            supportedLanguages = setOf(
                SourceLanguage.CHINESE,
                SourceLanguage.CANTONESE,
                SourceLanguage.ENGLISH,
            ),
            version = "v4",
            sizeMb = 16,
            recommendedForLowRam = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "ch_PP-OCRv4_det_infer.onnx",
                    downloadUrl = "https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_det_infer.onnx",
                    relativePath = "ch_PP-OCRv4_det_infer.onnx",
                    expectedMinBytes = 1_000_000L,
                ),
                ModelFileSpec(
                    fileName = "ch_PP-OCRv4_rec_infer.onnx",
                    downloadUrl = "https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_rec_infer.onnx",
                    relativePath = "ch_PP-OCRv4_rec_infer.onnx",
                    expectedMinBytes = 2_000_000L,
                ),
                ModelFileSpec(
                    fileName = "ppocr_keys_v1.txt",
                    downloadUrl = "https://raw.githubusercontent.com/PaddlePaddle/PaddleOCR/main/ppocr/utils/ppocr_keys_v1.txt",
                    relativePath = "ppocr_keys_v1.txt",
                    expectedMinBytes = 10_000L,
                ),
            ),
        ),
    )
}
