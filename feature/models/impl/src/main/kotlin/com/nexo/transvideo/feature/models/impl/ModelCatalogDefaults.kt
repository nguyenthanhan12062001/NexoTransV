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
    const val PACK_TTS_PIPER_VI_VIVOS = "tts-piper-vi-vivos-x-low"
    const val PACK_TTS_VIENEU_NANO = "tts-vieneu-nano-onnx"
    const val PACK_TTS_VIENEU_TURBO_ONNX = "tts-vieneu-turbo-onnx-fp32"
    const val PACK_TTS_VIENEU_TURBO_INT8 = "tts-vieneu-turbo-onnx-int8"
    const val PACK_TTS_VIENEU_TURBO_FUSED_Q8 = "tts-vieneu-turbo-fused-q8"
    const val PACK_TTS_VIENEU_TURBO = "tts-vieneu-turbo-48k"

    val ESPEAK_REQUIRED_PATHS = listOf(
        "espeak-ng-data/phontab",
        "espeak-ng-data/phonindex",
        "espeak-ng-data/phondata",
        "espeak-ng-data/intonations",
    )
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
            subtitle = "Giọng đọc tiếng Việt gọn nhẹ (22kHz), tổng hợp cực nhanh và hỗ trợ chỉnh tốc độ trực tiếp.",
            category = ModelCategory.TTS,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "1.0-medium",
            sizeMb = 72,
            recommendedForLowRam = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "vi_VN-vais1000-medium.onnx",
                    downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-vais1000-medium/resolve/main/vi_VN-vais1000-medium.onnx?download=true",
                    fallbackUrl = "https://huggingface.co/rhasspy/piper-voices/resolve/main/vi/vi_VN/vais1000/medium/vi_VN-vais1000-medium.onnx?download=true",
                    relativePath = "vi_VN-vais1000-medium.onnx",
                    expectedMinBytes = 20_000_000L,
                ),
                ModelFileSpec(
                    fileName = "tokens.txt",
                    downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-vais1000-medium/resolve/main/tokens.txt?download=true",
                    relativePath = "tokens.txt",
                    expectedMinBytes = 200L,
                ),
                ModelFileSpec(
                    fileName = "espeak-ng-data.tar.bz2",
                    downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/espeak-ng-data.tar.bz2",
                    relativePath = "espeak-ng-data.tar.bz2",
                    expectedMinBytes = 500_000L,
                    extractedMarkerPath = "espeak-ng-data/phontab",
                    extractedRequiredPaths = ESPEAK_REQUIRED_PATHS,
                ),
            ),
        ),
        ModelPack(
            id = PACK_TTS_PIPER_VI_VIVOS,
            title = "Piper VITS Tiếng Việt (VIVOS 65 giọng)",
            subtitle = "Gói giọng Việt siêu nhẹ (16kHz) gồm 65 giọng nói khác nhau (Speaker ID 0–64).",
            category = ModelCategory.TTS,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "1.0-x-low",
            sizeMb = 36,
            recommendedForLowRam = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "vi_VN-vivos-x_low.onnx",
                    downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-vivos-x_low/resolve/main/vi_VN-vivos-x_low.onnx?download=true",
                    relativePath = "vi_VN-vivos-x_low.onnx",
                    expectedMinBytes = 15_000_000L,
                ),
                ModelFileSpec(
                    fileName = "tokens.txt",
                    downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-vivos-x_low/resolve/main/tokens.txt?download=true",
                    relativePath = "tokens.txt",
                    expectedMinBytes = 200L,
                ),
                ModelFileSpec(
                    fileName = "espeak-ng-data.tar.bz2",
                    downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/espeak-ng-data.tar.bz2",
                    relativePath = "espeak-ng-data.tar.bz2",
                    expectedMinBytes = 500_000L,
                    extractedMarkerPath = "espeak-ng-data/phontab",
                    extractedRequiredPaths = ESPEAK_REQUIRED_PATHS,
                ),
            ),
        ),
        ModelPack(
            id = PACK_TTS_VIENEU_NANO,
            title = "VieNeu-TTS v3 Nano 24kHz (ONNX Flow-Matching)",
            subtitle = "Mô hình 48M siêu gọn (~427 MB), bám sát ngữ điệu & hỗ trợ nhân bản giọng (Clone) offline, gồm 11 giọng mẫu và sea-g2p.",
            category = ModelCategory.TTS,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "3.0-nano-onnx",
            sizeMb = 427,
            recommendedForLowRam = true,
            requiresLocalImport = false,
            files = listOf(
                ModelFileSpec(
                    fileName = "text_encoder.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/text_encoder.onnx?download=true",
                    relativePath = "text_encoder.onnx",
                    expectedMinBytes = 1_000_000L,
                ),
                ModelFileSpec(
                    fileName = "duration_predictor.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/duration_predictor.onnx?download=true",
                    relativePath = "duration_predictor.onnx",
                    expectedMinBytes = 100_000L,
                ),
                ModelFileSpec(
                    fileName = "vector_estimator.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/vector_estimator.onnx?download=true",
                    relativePath = "vector_estimator.onnx",
                    expectedMinBytes = 10_000_000L,
                ),
                ModelFileSpec(
                    fileName = "codec_decoder.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/codec_decoder.onnx?download=true",
                    relativePath = "codec_decoder.onnx",
                    expectedMinBytes = 10_000_000L,
                ),
                ModelFileSpec(
                    fileName = "speaker_encoder.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/speaker_encoder.onnx?download=true",
                    relativePath = "speaker_encoder.onnx",
                    expectedMinBytes = 5_000_000L,
                    optional = true,
                ),
                ModelFileSpec(
                    fileName = "codec_encoder.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/codec_encoder.onnx?download=true",
                    relativePath = "codec_encoder.onnx",
                    expectedMinBytes = 5_000_000L,
                    optional = true,
                ),
                ModelFileSpec(
                    fileName = "reference_encoder.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/reference_encoder.onnx?download=true",
                    relativePath = "reference_encoder.onnx",
                    expectedMinBytes = 1_000_000L,
                    optional = true,
                ),
                ModelFileSpec(
                    fileName = "denoiser.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/denoiser.onnx?download=true",
                    fallbackUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/denoiser.onnx?download=true",
                    relativePath = "denoiser.onnx",
                    expectedMinBytes = 5_000_000L,
                    optional = true,
                ),
                ModelFileSpec(
                    fileName = "config.json",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/config.json?download=true",
                    relativePath = "config.json",
                    expectedMinBytes = 256L,
                ),
                ModelFileSpec(
                    fileName = "constants.npz",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/constants.npz?download=true",
                    relativePath = "constants.npz",
                    expectedMinBytes = 512L,
                ),
                ModelFileSpec(
                    fileName = "voices_v3_nano.json",
                    downloadUrl = "https://raw.githubusercontent.com/pnnbao97/VieNeu-TTS/main/src/vieneu/assets/voices_v3_nano.json",
                    relativePath = "voices_v3_nano.json",
                    expectedMinBytes = 256L,
                    optional = true,
                ),
                ModelFileSpec(
                    fileName = "sea_g2p.bin",
                    downloadUrl = "https://raw.githubusercontent.com/pnnbao97/sea-g2p/main/python/sea_g2p/sea_g2p.bin",
                    relativePath = "sea_g2p.bin",
                    expectedMinBytes = 100_000L,
                ),
            ),
        ),
        ModelPack(
            id = PACK_TTS_VIENEU_TURBO_ONNX,
            title = "VieNeu-TTS v3 Turbo 48kHz (ONNX FP32)",
            subtitle = "Giọng Việt 48kHz tải trực tiếp (~790 MB), chạy thuần Kotlin + ONNX Runtime, MOSS streaming decoder, sea-g2p và 25 giọng mẫu.",
            category = ModelCategory.TTS,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "3.0-turbo-onnx-fp32",
            sizeMb = 790,
            recommendedForLowRam = false,
            requiresLocalImport = false,
            files = listOf(
                ModelFileSpec(
                    fileName = "vieneu_prefill.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_prefill.onnx?download=true",
                    relativePath = "vieneu_prefill.onnx",
                    expectedMinBytes = 100_000L,
                ),
                ModelFileSpec(
                    fileName = "vieneu_decode_step.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_decode_step.onnx?download=true",
                    relativePath = "vieneu_decode_step.onnx",
                    expectedMinBytes = 100_000L,
                ),
                ModelFileSpec(
                    fileName = "vieneu_acoustic_cached.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_acoustic_cached.onnx?download=true",
                    relativePath = "vieneu_acoustic_cached.onnx",
                    expectedMinBytes = 100_000L,
                ),
                ModelFileSpec(
                    fileName = "vieneu_backbone_shared.data",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_backbone_shared.data?download=true",
                    relativePath = "vieneu_backbone_shared.data",
                    expectedMinBytes = 100_000_000L,
                ),
                ModelFileSpec(
                    fileName = "vieneu_v3_heads.npz",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_v3_heads.npz?download=true",
                    relativePath = "vieneu_v3_heads.npz",
                    expectedMinBytes = 10_000_000L,
                ),
                ModelFileSpec(
                    fileName = "config.json",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/config.json?download=true",
                    relativePath = "config.json",
                    expectedMinBytes = 256L,
                ),
                ModelFileSpec(
                    fileName = "tokenizer.json",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/tokenizer.json?download=true",
                    relativePath = "tokenizer.json",
                    expectedMinBytes = 1_000L,
                    optional = true,
                ),
            ) + sharedVieNeuTurboSupportFiles(),
        ),
        ModelPack(
            id = PACK_TTS_VIENEU_TURBO_INT8,
            title = "VieNeu-TTS v3 Turbo 48kHz (ONNX INT8)",
            subtitle = "Bản chính thức INT8 gọn nhẹ (~165 MB core, ~320 MB gồm MOSS), dùng chung engine ONNX Split, sea-g2p và 25 giọng mẫu.",
            category = ModelCategory.TTS,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "3.0-turbo-onnx-int8",
            sizeMb = 320,
            recommendedForLowRam = true,
            requiresLocalImport = false,
            files = listOf(
                ModelFileSpec(
                    fileName = "vieneu_prefill.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_int8/vieneu_prefill.onnx?download=true",
                    relativePath = "vieneu_prefill.onnx",
                    expectedMinBytes = 100_000L,
                ),
                ModelFileSpec(
                    fileName = "vieneu_decode_step.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_int8/vieneu_decode_step.onnx?download=true",
                    relativePath = "vieneu_decode_step.onnx",
                    expectedMinBytes = 100_000L,
                ),
                ModelFileSpec(
                    fileName = "vieneu_acoustic_cached.onnx",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_int8/vieneu_acoustic_cached.onnx?download=true",
                    relativePath = "vieneu_acoustic_cached.onnx",
                    expectedMinBytes = 100_000L,
                ),
                ModelFileSpec(
                    fileName = "vieneu_backbone_shared.data",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_int8/vieneu_backbone_shared.data?download=true",
                    relativePath = "vieneu_backbone_shared.data",
                    expectedMinBytes = 50_000_000L,
                ),
                ModelFileSpec(
                    fileName = "vieneu_v3_heads.npz",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_int8/vieneu_v3_heads.npz?download=true",
                    relativePath = "vieneu_v3_heads.npz",
                    expectedMinBytes = 10_000_000L,
                ),
                ModelFileSpec(
                    fileName = "config.json",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_int8/config.json?download=true",
                    relativePath = "config.json",
                    expectedMinBytes = 256L,
                ),
                ModelFileSpec(
                    fileName = "tokenizer.json",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_int8/tokenizer.json?download=true",
                    relativePath = "tokenizer.json",
                    expectedMinBytes = 1_000L,
                    optional = true,
                ),
            ) + sharedVieNeuTurboSupportFiles(),
        ),
        ModelPack(
            id = PACK_TTS_VIENEU_TURBO_FUSED_Q8,
            title = "VieNeu-TTS v3 Turbo 48kHz (Fused 1-frame Q8)",
            subtitle = "Graph hợp nhất 1 lần gọi/frame (177.7 MB core, ~370 MB gồm xvec & MOSS), giảm mạnh overhead trên SD778G. Sampling cố định trong graph.",
            category = ModelCategory.TTS,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "3.0-turbo-fused-q8",
            sizeMb = 370,
            recommendedForLowRam = true,
            requiresLocalImport = false,
            files = listOf(
                ModelFileSpec(
                    fileName = "frame_q8.onnx",
                    downloadUrl = "https://huggingface.co/khanhphan/sonabooks-vieneu-onnx/resolve/main/turbo/frame_q8.onnx?download=true",
                    relativePath = "frame_q8.onnx",
                    expectedMinBytes = 100_000L,
                    expectedExactBytes = 134_203L,
                    sha256 = "08af776a2234a52f9277bc3d4db57d41e71b5b8551ad23f6d4f1af81169a1b98",
                ),
                ModelFileSpec(
                    fileName = "frame_q8.data0",
                    downloadUrl = "https://huggingface.co/khanhphan/sonabooks-vieneu-onnx/resolve/main/turbo/frame_q8.data0?download=true",
                    relativePath = "frame_q8.data0",
                    expectedMinBytes = 30_000_000L,
                    expectedExactBytes = 39_035_904L,
                    sha256 = "cc7d4cadec0f7f80cfcab46e354ae9f6a1df6e862bdf9f13c43340306c68965f",
                ),
                ModelFileSpec(
                    fileName = "frame_q8.data1",
                    downloadUrl = "https://huggingface.co/khanhphan/sonabooks-vieneu-onnx/resolve/main/turbo/frame_q8.data1?download=true",
                    relativePath = "frame_q8.data1",
                    expectedMinBytes = 30_000_000L,
                    expectedExactBytes = 39_725_056L,
                    sha256 = "7ae2487b9f2159de4aba11f2f99ce94a37bd7e4133bbdd6bcf1c53aeb3f2ff5e",
                ),
                ModelFileSpec(
                    fileName = "frame_q8.data2",
                    downloadUrl = "https://huggingface.co/khanhphan/sonabooks-vieneu-onnx/resolve/main/turbo/frame_q8.data2?download=true",
                    relativePath = "frame_q8.data2",
                    expectedMinBytes = 30_000_000L,
                    expectedExactBytes = 39_518_208L,
                    sha256 = "2df5618b700eedb1b968e2546ed20d8a9ee84d331b801b9dcf2c71875829aa7e",
                ),
                ModelFileSpec(
                    fileName = "frame_q8.data3",
                    downloadUrl = "https://huggingface.co/khanhphan/sonabooks-vieneu-onnx/resolve/main/turbo/frame_q8.data3?download=true",
                    relativePath = "frame_q8.data3",
                    expectedMinBytes = 30_000_000L,
                    expectedExactBytes = 38_928_384L,
                    sha256 = "081987bd37f03f1cf642834e22181f039eca434a60f2ce459bae8e89cc4a8ff4",
                ),
                ModelFileSpec(
                    fileName = "frame_q8.data4",
                    downloadUrl = "https://huggingface.co/khanhphan/sonabooks-vieneu-onnx/resolve/main/turbo/frame_q8.data4?download=true",
                    relativePath = "frame_q8.data4",
                    expectedMinBytes = 15_000_000L,
                    expectedExactBytes = 20_348_928L,
                    sha256 = "265e79a704ea9759da9e4ced72f122f4f540f96525581a6011c8b1293558b39c",
                ),
                // Needed only for xvec_* anchor projection; audio_emb is skipped at runtime.
                ModelFileSpec(
                    fileName = "vieneu_v3_heads.npz",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_v3_heads.npz?download=true",
                    relativePath = "vieneu_v3_heads.npz",
                    expectedMinBytes = 10_000_000L,
                ),
                ModelFileSpec(
                    fileName = "config.json",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/config.json?download=true",
                    relativePath = "config.json",
                    expectedMinBytes = 256L,
                ),
                ModelFileSpec(
                    fileName = "tokenizer.json",
                    downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/tokenizer.json?download=true",
                    relativePath = "tokenizer.json",
                    expectedMinBytes = 1_000L,
                    optional = true,
                ),
            ) + sharedVieNeuTurboSupportFiles(),
        ),
        ModelPack(
            id = PACK_TTS_VIENEU_TURBO,
            title = "VieNeu-TTS Turbo 48kHz (GGUF + MOSS)",
            subtitle = "Giọng Việt 48kHz chạy llama.cpp + MOSS codec. Hiện cần nhập file .gguf và MOSS .onnx cục bộ từ máy.",
            category = ModelCategory.TTS,
            supportedLanguages = SourceLanguage.entries.toSet(),
            version = "3.0-turbo",
            sizeMb = 354,
            recommendedForLowRam = false,
            requiresLocalImport = true,
            files = listOf(
                ModelFileSpec(
                    fileName = "vieneu_turbo.gguf",
                    downloadUrl = "",
                    relativePath = "vieneu_turbo.gguf",
                    expectedMinBytes = 4_096L,
                ),
                ModelFileSpec(
                    fileName = "moss_audio_tokenizer_nano_48k.onnx",
                    downloadUrl = "",
                    relativePath = "moss_audio_tokenizer_nano_48k.onnx",
                    expectedMinBytes = 4_096L,
                ),
                ModelFileSpec(
                    fileName = "voices_v3_turbo.json",
                    downloadUrl = "https://raw.githubusercontent.com/pnnbao97/VieNeu-TTS/main/src/vieneu/assets/voices_v3_turbo.json",
                    relativePath = "voices_turbo.json",
                    expectedMinBytes = 256L,
                    optional = true,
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
                    extractedMarkerPath = "sherpa-onnx-spleeter-2stems-fp16/vocals.fp16.onnx",
                    extractedRequiredPaths = listOf(
                        "sherpa-onnx-spleeter-2stems-fp16/vocals.fp16.onnx",
                        "sherpa-onnx-spleeter-2stems-fp16/accompaniment.fp16.onnx",
                    ),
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

    private fun sharedVieNeuTurboSupportFiles(): List<ModelFileSpec> = listOf(
        ModelFileSpec(
            fileName = "moss_audio_tokenizer_decode_step.onnx",
            downloadUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/moss_audio_tokenizer_decode_step.onnx?download=true",
            relativePath = "moss_audio_tokenizer_decode_step.onnx",
            expectedMinBytes = 100_000L,
        ),
        ModelFileSpec(
            fileName = "moss_audio_tokenizer_decode_shared.data",
            downloadUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/moss_audio_tokenizer_decode_shared.data?download=true",
            relativePath = "moss_audio_tokenizer_decode_shared.data",
            expectedMinBytes = 10_000_000L,
        ),
        ModelFileSpec(
            fileName = "codec_browser_onnx_meta.json",
            downloadUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/codec_browser_onnx_meta.json?download=true",
            relativePath = "codec_browser_onnx_meta.json",
            expectedMinBytes = 256L,
            optional = true,
        ),
        ModelFileSpec(
            fileName = "moss_audio_tokenizer_encode.onnx",
            downloadUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/moss_audio_tokenizer_encode.onnx?download=true",
            relativePath = "moss_audio_tokenizer_encode.onnx",
            expectedMinBytes = 100_000L,
        ),
        ModelFileSpec(
            fileName = "moss_audio_tokenizer_encode.data",
            downloadUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/moss_audio_tokenizer_encode.data?download=true",
            relativePath = "moss_audio_tokenizer_encode.data",
            expectedMinBytes = 10_000_000L,
        ),
        ModelFileSpec(
            fileName = "speaker_encoder.onnx",
            downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/speaker_encoder.onnx?download=true",
            relativePath = "speaker_encoder.onnx",
            expectedMinBytes = 5_000_000L,
        ),
        ModelFileSpec(
            fileName = "denoiser.onnx",
            downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/denoiser.onnx?download=true",
            fallbackUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/denoiser.onnx?download=true",
            relativePath = "denoiser.onnx",
            expectedMinBytes = 5_000_000L,
            optional = true,
        ),
        ModelFileSpec(
            fileName = "voices_v3_turbo.json",
            downloadUrl = "https://raw.githubusercontent.com/pnnbao97/VieNeu-TTS/main/src/vieneu/assets/voices_v3_turbo.json",
            relativePath = "voices_v3_turbo.json",
            expectedMinBytes = 256L,
            optional = true,
        ),
        ModelFileSpec(
            fileName = "sea_g2p.bin",
            downloadUrl = "https://raw.githubusercontent.com/pnnbao97/sea-g2p/main/python/sea_g2p/sea_g2p.bin",
            relativePath = "sea_g2p.bin",
            expectedMinBytes = 100_000L,
        ),
    )
}
