package com.nexo.tts.core.data

import com.nexo.tts.core.model.EngineType
import com.nexo.tts.core.model.ModelArtifactFile
import com.nexo.tts.core.model.TtsModelSpec
import com.nexo.tts.core.model.VieNeuDialect
import com.nexo.tts.core.model.VoiceProfile
import com.nexo.tts.core.nativetts.VieNeuVoiceStore
import java.text.Normalizer

object ModelCatalog {
  val offlineModels: List<TtsModelSpec> = listOf(
    TtsModelSpec(
      id = "piper-vi-vais1000-medium",
      name = "Piper Vietnamese (Vais1000)",
      engine = EngineType.PIPER,
      languageCode = "vi",
      languageLabel = "Tiếng Việt",
      description = "Fast VITS neural voice optimized for Vietnamese CPU inference (k2-fsa packaged).",
      downloadSizeBytes = 63_500_000L,
      installedSizeBytes = 72_000_000L,
      sampleRateHz = 22050,
      supportsNoiseControl = true,
      files = listOf(
        ModelArtifactFile(
          relativePath = "vi_VN-vais1000-medium.onnx",
          downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-vais1000-medium/resolve/main/vi_VN-vais1000-medium.onnx?download=true",
          sha256 = "",
          bytes = 63_200_000L,
        ),
        ModelArtifactFile(
          relativePath = "tokens.txt",
          downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-vais1000-medium/resolve/main/tokens.txt?download=true",
          sha256 = "",
          bytes = 5_000L,
        ),
      ),
      defaultVoices = listOf(
        VoiceProfile(
          id = "piper_vi_female",
          modelId = "piper-vi-vais1000-medium",
          name = "Vais1000 Nữ (Miền Nam)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nữ",
          styleTag = "Nhanh · Rõ ràng",
          engine = EngineType.PIPER,
          speakerId = 0,
        ),
      ),
    ),
    TtsModelSpec(
      id = "piper-vi-vivos-x-low",
      name = "Piper Vietnamese (VIVOS 65 giọng)",
      engine = EngineType.PIPER,
      languageCode = "vi",
      languageLabel = "Tiếng Việt (65 giọng)",
      description = "Compact 65-speaker Vietnamese VITS model (VIVOS corpus, 16kHz, CC-BY-NC-SA 4.0). Adjust Speaker ID 0–64 in Studio.",
      downloadSizeBytes = 27_800_000L,
      installedSizeBytes = 32_000_000L,
      sampleRateHz = 16000,
      supportsNoiseControl = true,
      supportsStyleSpeaker = true,
      maxSpeakerId = 64,
      files = listOf(
        ModelArtifactFile(
          relativePath = "vi_VN-vivos-x_low.onnx",
          downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-vivos-x_low/resolve/main/vi_VN-vivos-x_low.onnx?download=true",
          sha256 = "",
          bytes = 27_789_413L,
        ),
        ModelArtifactFile(
          relativePath = "tokens.txt",
          downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-vivos-x_low/resolve/main/tokens.txt?download=true",
          sha256 = "",
          bytes = 5_000L,
        ),
      ),
      defaultVoices = listOf(0, 1, 6, 12, 18, 24, 30, 36, 42, 48, 54, 60, 64).map { sid ->
        val gender = if (sid <= 1) "Nữ" else "Đa dạng"
        val label = if (sid <= 1) "VIVOS Giọng #$sid (Nữ)" else "VIVOS Giọng #$sid"
        VoiceProfile(
          id = "piper_vi_vivos_$sid",
          modelId = "piper-vi-vivos-x-low",
          name = label,
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = gender,
          styleTag = "VIVOS · 65 giọng (ID $sid)",
          engine = EngineType.PIPER,
          speakerId = sid,
        )
      },
    ),
    TtsModelSpec(
      id = "piper-en-lessac-medium",
      name = "Piper English US (Lessac)",
      engine = EngineType.PIPER,
      languageCode = "en",
      languageLabel = "English (US)",
      description = "Lightweight English VITS model for rapid offline reading (k2-fsa packaged).",
      downloadSizeBytes = 63_500_000L,
      installedSizeBytes = 70_000_000L,
      sampleRateHz = 22050,
      supportsNoiseControl = true,
      files = listOf(
        ModelArtifactFile(
          relativePath = "en_US-lessac-medium.onnx",
          downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-en_US-lessac-medium/resolve/main/en_US-lessac-medium.onnx?download=true",
          sha256 = "",
          bytes = 63_200_000L,
        ),
        ModelArtifactFile(
          relativePath = "tokens.txt",
          downloadUrl = "https://huggingface.co/csukuangfj/vits-piper-en_US-lessac-medium/resolve/main/tokens.txt?download=true",
          sha256 = "",
          bytes = 5_000L,
        ),
      ),
      defaultVoices = listOf(
        VoiceProfile(
          id = "piper_en_lessac",
          modelId = "piper-en-lessac-medium",
          name = "Lessac (US)",
          languageCode = "en",
          languageLabel = "English (US)",
          gender = "Nữ",
          styleTag = "Nhẹ · Nhanh",
          engine = EngineType.PIPER,
          speakerId = 0,
        ),
      ),
    ),
    TtsModelSpec(
      id = "kokoro-multi-lang-v1_0",
      name = "Kokoro v1.0 Multi-Speaker (INT8)",
      engine = EngineType.KOKORO,
      languageCode = "en",
      languageLabel = "English & Multi-lang (53 voices)",
      description = "Expressive Kokoro-82M INT8 multi-speaker model (53 verified voices, Speaker ID 0–52) via sherpa-onnx.",
      downloadSizeBytes = 167_000_000L,
      installedSizeBytes = 175_000_000L,
      sampleRateHz = 24000,
      supportsStyleSpeaker = true,
      maxSpeakerId = 52,
      files = listOf(
        ModelArtifactFile(
          relativePath = "model.int8.onnx",
          downloadUrl = "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/main/model.int8.onnx?download=true",
          sha256 = "",
          bytes = 131_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "tokens.txt",
          downloadUrl = "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/main/tokens.txt?download=true",
          sha256 = "",
          bytes = 2_000L,
        ),
        ModelArtifactFile(
          relativePath = "voices.bin",
          downloadUrl = "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/main/voices.bin?download=true",
          sha256 = "",
          bytes = 28_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "lexicon-us-en.txt",
          downloadUrl = "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/main/lexicon-us-en.txt?download=true",
          sha256 = "",
          bytes = 4_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "lexicon-gb-en.txt",
          downloadUrl = "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/main/lexicon-gb-en.txt?download=true",
          sha256 = "",
          bytes = 4_000_000L,
        ),
      ),
      defaultVoices = buildKokoroMultiLangVoices(),
    ),
    TtsModelSpec(
      id = "vieneu-v3-nano",
      name = "VieNeu-TTS v3 Nano",
      engine = EngineType.VIENEU_NANO,
      languageCode = "vi",
      languageLabel = "Tiếng Việt / EN",
      description = "48M Flow-Matching model with 24kHz output, sea-g2p normalization, 11 preset voices, and offline Voice Cloning.",
      downloadSizeBytes = 427_185_354L,
      installedSizeBytes = 450_000_000L,
      sampleRateHz = 24000,
      supportsStyleSpeaker = true,
      supportsVoiceCloning = true,
      isAvailable = true,
      files = listOf(
        ModelArtifactFile(
          relativePath = "text_encoder.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/text_encoder.onnx?download=true",
          sha256 = "",
          bytes = 26_519_943L,
        ),
        ModelArtifactFile(
          relativePath = "duration_predictor.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/duration_predictor.onnx?download=true",
          sha256 = "",
          bytes = 727_809L,
        ),
        ModelArtifactFile(
          relativePath = "vector_estimator.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/vector_estimator.onnx?download=true",
          sha256 = "",
          bytes = 155_132_418L,
        ),
        ModelArtifactFile(
          relativePath = "codec_decoder.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/codec_decoder.onnx?download=true",
          sha256 = "",
          bytes = 99_319_941L,
        ),
        ModelArtifactFile(
          relativePath = "speaker_encoder.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/speaker_encoder.onnx?download=true",
          sha256 = "",
          bytes = 28_303_423L,
        ),
        ModelArtifactFile(
          relativePath = "codec_encoder.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/codec_encoder.onnx?download=true",
          sha256 = "",
          bytes = 56_419_417L,
        ),
        ModelArtifactFile(
          relativePath = "reference_encoder.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/reference_encoder.onnx?download=true",
          sha256 = "",
          bytes = 10_778_145L,
        ),
        ModelArtifactFile(
          relativePath = "denoiser.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/denoiser.onnx?download=true",
          sha256 = "",
          bytes = 42_661_414L,
          optional = true,
          fallbackUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/denoiser.onnx?download=true",
        ),
        ModelArtifactFile(
          relativePath = "config.json",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/config.json?download=true",
          sha256 = "",
          bytes = 2_927L,
        ),
        ModelArtifactFile(
          relativePath = "constants.npz",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/constants.npz?download=true",
          sha256 = "",
          bytes = 10_000L,
        ),
        ModelArtifactFile(
          relativePath = "voices_v3_nano.json",
          downloadUrl = "https://raw.githubusercontent.com/pnnbao97/VieNeu-TTS/main/src/vieneu/assets/voices_v3_nano.json",
          sha256 = "",
          bytes = 2_316_799L,
        ),
        ModelArtifactFile(
          relativePath = "sea_g2p.bin",
          downloadUrl = "https://raw.githubusercontent.com/pnnbao97/sea-g2p/main/python/sea_g2p/sea_g2p.bin",
          sha256 = "",
          bytes = 5_000_000L,
        ),
      ),
      defaultVoices = listOf(
        VoiceProfile(
          id = "vieneu_nano_minhquan",
          modelId = "vieneu-v3-nano",
          name = "Minh Quân (Nam)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nam",
          styleTag = "Bắc · Tự nhiên",
          engine = EngineType.VIENEU_NANO,
          speakerId = 9,
          presetKey = "Minh Quân",
          dialect = VieNeuDialect.NORTH,
        ),
        VoiceProfile(
          id = "vieneu_nano_adam",
          modelId = "vieneu-v3-nano",
          name = "Adam (Nam)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nam",
          styleTag = "Miền Nam · Tự nhiên",
          engine = EngineType.VIENEU_NANO,
          speakerId = 0,
          presetKey = "Adam",
          dialect = VieNeuDialect.SOUTH,
        ),
        VoiceProfile(
          id = "vieneu_nano_aihan",
          modelId = "vieneu-v3-nano",
          name = "Ái Hân (Nữ)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nữ",
          styleTag = "Miền Nam · Tin tức",
          engine = EngineType.VIENEU_NANO,
          speakerId = 1,
          presetKey = "Ái Hân",
          dialect = VieNeuDialect.SOUTH,
        ),
        VoiceProfile(
          id = "vieneu_nano_myduyen",
          modelId = "vieneu-v3-nano",
          name = "Mỹ Duyên (Nữ)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nữ",
          styleTag = "Bắc · Đọc truyện",
          engine = EngineType.VIENEU_NANO,
          speakerId = 2,
          presetKey = "Mỹ Duyên",
          dialect = VieNeuDialect.NORTH,
        ),
        VoiceProfile(
          id = "vieneu_nano_ductri",
          modelId = "vieneu-v3-nano",
          name = "Đức Trí (Nam)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nam",
          styleTag = "Bắc · Đọc truyện",
          engine = EngineType.VIENEU_NANO,
          speakerId = 3,
          presetKey = "Đức Trí",
          dialect = VieNeuDialect.NORTH,
        ),
        VoiceProfile(
          id = "vieneu_nano_huuquan",
          modelId = "vieneu-v3-nano",
          name = "Hữu Quân (Nam)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nam",
          styleTag = "Bắc · Tin tức",
          engine = EngineType.VIENEU_NANO,
          speakerId = 4,
          presetKey = "Hữu Quân",
          dialect = VieNeuDialect.NORTH,
        ),
        VoiceProfile(
          id = "vieneu_nano_xuantien",
          modelId = "vieneu-v3-nano",
          name = "Xuân Tiên (Nữ)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nữ",
          styleTag = "Bắc · Tin tức",
          engine = EngineType.VIENEU_NANO,
          speakerId = 5,
          presetKey = "Xuân Tiên",
          dialect = VieNeuDialect.NORTH,
        ),
        VoiceProfile(
          id = "vieneu_nano_maianh",
          modelId = "vieneu-v3-nano",
          name = "Mai Anh (Nữ)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nữ",
          styleTag = "Bắc · Tin tức",
          engine = EngineType.VIENEU_NANO,
          speakerId = 6,
          presetKey = "Mai Anh",
          dialect = VieNeuDialect.NORTH,
        ),
        VoiceProfile(
          id = "vieneu_nano_trucly",
          modelId = "vieneu-v3-nano",
          name = "Trúc Ly (Nữ)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nữ",
          styleTag = "Bắc · Tự nhiên",
          engine = EngineType.VIENEU_NANO,
          speakerId = 7,
          presetKey = "Trúc Ly",
          dialect = VieNeuDialect.NORTH,
        ),
        VoiceProfile(
          id = "vieneu_nano_anhkhoi",
          modelId = "vieneu-v3-nano",
          name = "Anh Khôi (Nam)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nam",
          styleTag = "Bắc · Kể chuyện",
          engine = EngineType.VIENEU_NANO,
          speakerId = 8,
          presetKey = "Anh Khôi",
          dialect = VieNeuDialect.NORTH,
        ),
        VoiceProfile(
          id = "vieneu_nano_manhdung",
          modelId = "vieneu-v3-nano",
          name = "Mạnh Dũng (Nam)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt",
          gender = "Nam",
          styleTag = "Bắc · Tự nhiên",
          engine = EngineType.VIENEU_NANO,
          speakerId = 10,
          presetKey = "Mạnh Dũng",
          dialect = VieNeuDialect.NORTH,
        ),
      ),
    ),
    TtsModelSpec(
      id = "vieneu-v3-turbo-onnx-fp32",
      name = "VieNeu-TTS v3 Turbo 48kHz (ONNX FP32)",
      engine = EngineType.VIENEU_TURBO_ONNX,
      languageCode = "vi",
      languageLabel = "Tiếng Việt / EN",
      description = "Full-precision FP32 ONNX backbone (~650 MB) + MOSS Audio Tokenizer Nano 48kHz codec (streaming 25-frame decode <= 2GB RAM), sea-g2p + emotion cues, 25 curated presets, and offline Voice Cloning.",
      downloadSizeBytes = 790_000_000L,
      installedSizeBytes = 840_000_000L,
      sampleRateHz = 48000,
      supportsVoiceCloning = true,
      supportsStyleSpeaker = true,
      maxSpeakerId = 24,
      isAvailable = true,
      requiresLocalImport = false,
      files = listOf(
        ModelArtifactFile(
          relativePath = "vieneu_prefill.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_prefill.onnx?download=true",
          sha256 = "",
          bytes = 1_500_000L,
        ),
        ModelArtifactFile(
          relativePath = "vieneu_decode_step.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_decode_step.onnx?download=true",
          sha256 = "",
          bytes = 1_500_000L,
        ),
        ModelArtifactFile(
          relativePath = "vieneu_acoustic_cached.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_acoustic_cached.onnx?download=true",
          sha256 = "",
          bytes = 500_000L,
        ),
        ModelArtifactFile(
          relativePath = "vieneu_backbone_shared.data",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_backbone_shared.data?download=true",
          sha256 = "",
          bytes = 530_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "vieneu_v3_heads.npz",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/vieneu_v3_heads.npz?download=true",
          sha256 = "",
          bytes = 55_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "config.json",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/config.json?download=true",
          sha256 = "",
          bytes = 2_200L,
        ),
        ModelArtifactFile(
          relativePath = "tokenizer.json",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/onnx_update/tokenizer.json?download=true",
          sha256 = "",
          bytes = 16_000L,
          optional = true,
        ),
        ModelArtifactFile(
          relativePath = "moss_audio_tokenizer_decode_step.onnx",
          downloadUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/moss_audio_tokenizer_decode_step.onnx?download=true",
          sha256 = "",
          bytes = 4_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "moss_audio_tokenizer_decode_shared.data",
          downloadUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/moss_audio_tokenizer_decode_shared.data?download=true",
          sha256 = "",
          bytes = 55_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "codec_browser_onnx_meta.json",
          downloadUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/codec_browser_onnx_meta.json?download=true",
          sha256 = "",
          bytes = 8_000L,
          optional = true,
        ),
        ModelArtifactFile(
          relativePath = "moss_audio_tokenizer_encode.onnx",
          downloadUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/moss_audio_tokenizer_encode.onnx?download=true",
          sha256 = "",
          bytes = 3_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "moss_audio_tokenizer_encode.data",
          downloadUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/moss_audio_tokenizer_encode.data?download=true",
          sha256 = "",
          bytes = 55_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "speaker_encoder.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/speaker_encoder.onnx?download=true",
          sha256 = "",
          bytes = 28_303_423L,
        ),
        ModelArtifactFile(
          relativePath = "denoiser.onnx",
          downloadUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main/denoiser.onnx?download=true",
          sha256 = "",
          bytes = 42_661_414L,
          optional = true,
          fallbackUrl = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/denoiser.onnx?download=true",
        ),
        ModelArtifactFile(
          relativePath = "voices_v3_turbo.json",
          downloadUrl = "https://raw.githubusercontent.com/pnnbao97/VieNeu-TTS/main/src/vieneu/assets/voices_v3_turbo.json",
          sha256 = "",
          bytes = 200_000L,
          optional = true,
        ),
        ModelArtifactFile(
          relativePath = "sea_g2p.bin",
          downloadUrl = "https://raw.githubusercontent.com/pnnbao97/sea-g2p/main/python/sea_g2p/sea_g2p.bin",
          sha256 = "",
          bytes = 5_000_000L,
        ),
      ),
      defaultVoices = buildTurboOnnxPresetVoices(),
    ),
    TtsModelSpec(
      id = "vieneu-v3-turbo",
      name = "VieNeu-TTS v3 Turbo (GGUF BF16 · Vulkan)",
      engine = EngineType.VIENEU_TURBO,
      languageCode = "vi",
      languageLabel = "Tiếng Việt / EN",
      description = "131M Qwen GGUF BF16 (~292 MB) + MOSS Audio Tokenizer Nano 48kHz codec, sea-g2p normalization, mmap loading & Vulkan GPU offload. Import local .gguf + codec .onnx files (cloning via .json ref_codes).",
      downloadSizeBytes = 354_000_000L,
      installedSizeBytes = 385_000_000L,
      sampleRateHz = 48000,
      supportsVoiceCloning = true,
      supportsStyleSpeaker = true,
      maxSpeakerId = 10,
      isAvailable = true,
      requiresLocalImport = true,
      files = listOf(
        ModelArtifactFile(
          relativePath = "vieneu-v3-turbo-bf16.gguf",
          downloadUrl = "",
          sha256 = "",
          bytes = 292_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "moss_audio_tokenizer_nano_codec.onnx",
          downloadUrl = "",
          sha256 = "",
          bytes = 57_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "sea_g2p.bin",
          downloadUrl = "https://raw.githubusercontent.com/pnnbao97/sea-g2p/main/python/sea_g2p/sea_g2p.bin",
          sha256 = "",
          bytes = 5_000_000L,
          optional = true,
        ),
        ModelArtifactFile(
          relativePath = "voices_turbo.json",
          downloadUrl = "",
          sha256 = "",
          bytes = 1_000_000L,
          optional = true,
        ),
        ModelArtifactFile(
          relativePath = "denoiser.onnx",
          downloadUrl = "",
          sha256 = "",
          bytes = 42_661_414L,
          optional = true,
        ),
      ),
      defaultVoices = listOf(
        VoiceProfile(
          id = "vieneu_turbo_studio",
          modelId = "vieneu-v3-turbo",
          name = "VieNeu Turbo BF16 (48kHz)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt / EN",
          gender = "Nữ",
          styleTag = "48kHz · BF16 · MOSS · Vulkan",
          engine = EngineType.VIENEU_TURBO,
          speakerId = 0,
        ),
      ),
    ),
    TtsModelSpec(
      id = "vieneu-v3-600m-gguf",
      name = "VieNeu-TTS Large ~600MB (GGUF · Vulkan)",
      engine = EngineType.VIENEU_TURBO,
      languageCode = "vi",
      languageLabel = "Tiếng Việt / EN",
      description = "High-capacity ~600 MB GGUF (Q8_0/BF16) + MOSS 48kHz codec foundation with mmap streaming, progressive Vulkan layer offload & KV speaker prefix reuse. Import local .gguf + codec .onnx (cloning via .json ref_codes).",
      downloadSizeBytes = 662_000_000L,
      installedSizeBytes = 710_000_000L,
      sampleRateHz = 48000,
      supportsVoiceCloning = true,
      supportsStyleSpeaker = true,
      maxSpeakerId = 10,
      isAvailable = true,
      requiresLocalImport = true,
      files = listOf(
        ModelArtifactFile(
          relativePath = "model.gguf",
          downloadUrl = "",
          sha256 = "",
          bytes = 600_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "moss_audio_tokenizer_nano_codec.onnx",
          downloadUrl = "",
          sha256 = "",
          bytes = 57_000_000L,
        ),
        ModelArtifactFile(
          relativePath = "sea_g2p.bin",
          downloadUrl = "https://raw.githubusercontent.com/pnnbao97/sea-g2p/main/python/sea_g2p/sea_g2p.bin",
          sha256 = "",
          bytes = 5_000_000L,
          optional = true,
        ),
        ModelArtifactFile(
          relativePath = "voices_turbo.json",
          downloadUrl = "",
          sha256 = "",
          bytes = 1_000_000L,
          optional = true,
        ),
      ),
      defaultVoices = listOf(
        VoiceProfile(
          id = "vieneu_600m_studio",
          modelId = "vieneu-v3-600m-gguf",
          name = "VieNeu Large 600MB (48kHz)",
          languageCode = "vi",
          languageLabel = "Tiếng Việt / EN",
          gender = "Nữ",
          styleTag = "48kHz · 600MB GGUF · Vulkan",
          engine = EngineType.VIENEU_TURBO,
          speakerId = 0,
        ),
      ),
    ),
  )

  val onlineVoices: List<VoiceProfile> = listOf(
    VoiceProfile(
      id = "online_openai_nova",
      modelId = "openai-tts-1",
      name = "OpenAI Nova",
      languageCode = "multi",
      languageLabel = "Đa ngôn ngữ · Beta",
      gender = "Nữ",
      styleTag = "Beta · Cloud · Tự nhiên",
      engine = EngineType.ONLINE,
      isOnline = true,
    ),
    VoiceProfile(
      id = "online_openai_onyx",
      modelId = "openai-tts-1",
      name = "OpenAI Onyx",
      languageCode = "multi",
      languageLabel = "Đa ngôn ngữ · Beta",
      gender = "Nam",
      styleTag = "Beta · Cloud · Trầm",
      engine = EngineType.ONLINE,
      isOnline = true,
    ),
    VoiceProfile(
      id = "online_gcloud_vi_a",
      modelId = "google-cloud-tts",
      name = "Google Cloud Tiếng Việt A",
      languageCode = "vi",
      languageLabel = "Tiếng Việt · Beta",
      gender = "Nữ",
      styleTag = "Beta · WaveNet",
      engine = EngineType.ONLINE,
      isOnline = true,
    ),
  )

  fun availableOfflineModels(): List<TtsModelSpec> = offlineModels.filter { it.isAvailable }

  fun allVoices(includeUnavailable: Boolean = false): List<VoiceProfile> {
    val models = if (includeUnavailable) offlineModels else availableOfflineModels()
    return models.flatMap { it.defaultVoices } + onlineVoices
  }

  fun findModel(modelId: String): TtsModelSpec? = offlineModels.firstOrNull { it.id == modelId }

  private fun buildTurboOnnxPresetVoices(): List<VoiceProfile> {
    val loaded = VieNeuVoiceStore.loadTurboPresets()
    val sorted = loaded.sortedEntries()
    if (sorted.isEmpty()) {
      return listOf(
        VoiceProfile(
          id = "vieneu_turbo_onnx_hai_dang",
          modelId = "vieneu-v3-turbo-onnx-fp32",
          name = "⭐ Hải Đăng",
          languageCode = "vi",
          languageLabel = "Tiếng Việt · 48kHz",
          gender = "Nam",
          styleTag = "Nam · Bắc · Phong cách tự nhiên",
          engine = EngineType.VIENEU_TURBO_ONNX,
          speakerId = 0,
          presetKey = "Hải Đăng",
        ),
      )
    }
    return sorted.mapIndexed { idx, entry ->
      val genderLabel = when (entry.gender.lowercase()) {
        "male", "nam" -> "Nam"
        "female", "nữ", "nu" -> "Nữ"
        else -> "Đa dạng"
      }
      val displayName = if (entry.featuredRank != null) "⭐ ${entry.name}" else entry.name
      val tag = entry.description.ifBlank {
        listOfNotNull(genderLabel, entry.region.takeIf { it.isNotBlank() }, "ONNX FP32 48kHz")
          .joinToString(" · ")
      }
      VoiceProfile(
        id = "vieneu_turbo_onnx_${slugifyVoiceName(entry.name)}",
        modelId = "vieneu-v3-turbo-onnx-fp32",
        name = displayName,
        languageCode = "vi",
        languageLabel = "Tiếng Việt · 48kHz",
        gender = genderLabel,
        styleTag = tag,
        engine = EngineType.VIENEU_TURBO_ONNX,
        speakerId = idx,
        presetKey = entry.name,
        dialect = entry.dialect,
      )
    }
  }

  private fun slugifyVoiceName(name: String): String {
    val noDiacritics = Normalizer.normalize(name, Normalizer.Form.NFD)
      .replace(Regex("""\p{InCombiningDiacriticalMarks}+"""), "")
      .replace('đ', 'd')
      .replace('Đ', 'd')
      .lowercase()
    return noDiacritics.replace(Regex("""[^a-z0-9]+"""), "_").trim('_').ifEmpty { "voice" }
  }

  private fun buildKokoroMultiLangVoices(): List<VoiceProfile> {
    data class KokoroEntry(
      val key: String,
      val sid: Int,
      val displayName: String,
      val langCode: String,
      val langLabel: String,
      val gender: String,
      val style: String,
    )

    // Complete verified speaker table (IDs 0..52) for sherpa-onnx kokoro-int8-multi-lang-v1_0.
    // Popular US/UK voices are listed first for quick discovery while keeping exact speaker IDs.
    val entries = listOf(
      KokoroEntry("af_heart", 3, "Kokoro Heart (US)", "en", "English (US)", "Nữ", "Tự nhiên · Truyền cảm"),
      KokoroEntry("af_bella", 2, "Kokoro Bella (US)", "en", "English (US)", "Nữ", "Ấm áp · Rõ ràng"),
      KokoroEntry("af_nova", 7, "Kokoro Nova (US)", "en", "English (US)", "Nữ", "Tươi sáng · Hiện đại"),
      KokoroEntry("af_sarah", 9, "Kokoro Sarah (US)", "en", "English (US)", "Nữ", "Nhẹ nhàng"),
      KokoroEntry("af_sky", 10, "Kokoro Sky (US)", "en", "English (US)", "Nữ", "Trẻ trung"),
      KokoroEntry("am_adam", 11, "Kokoro Adam (US)", "en", "English (US)", "Nam", "Trầm ấm"),
      KokoroEntry("am_michael", 16, "Kokoro Michael (US)", "en", "English (US)", "Nam", "Chuyên nghiệp"),
      KokoroEntry("am_onyx", 17, "Kokoro Onyx (US)", "en", "English (US)", "Nam", "Mạnh mẽ"),
      KokoroEntry("bf_emma", 21, "Kokoro Emma (UK)", "en", "English (UK)", "Nữ", "Thanh lịch · Anh-Anh"),
      KokoroEntry("bm_george", 26, "Kokoro George (UK)", "en", "English (UK)", "Nam", "Cổ điển · Anh-Anh"),
      KokoroEntry("bm_lewis", 27, "Kokoro Lewis (UK)", "en", "English (UK)", "Nam", "Tự tin · Anh-Anh"),
      // Remaining US English female & male
      KokoroEntry("af_alloy", 0, "Kokoro Alloy (US)", "en", "English (US)", "Nữ", "Cân bằng · ID 0"),
      KokoroEntry("af_aoede", 1, "Kokoro Aoede (US)", "en", "English (US)", "Nữ", "Êm ái · ID 1"),
      KokoroEntry("af_jessica", 4, "Kokoro Jessica (US)", "en", "English (US)", "Nữ", "Sáng rõ · ID 4"),
      KokoroEntry("af_kore", 5, "Kokoro Kore (US)", "en", "English (US)", "Nữ", "Tự nhiên · ID 5"),
      KokoroEntry("af_nicole", 6, "Kokoro Nicole (US)", "en", "English (US)", "Nữ", "Thì thầm · ID 6"),
      KokoroEntry("af_river", 8, "Kokoro River (US)", "en", "English (US)", "Nữ", "Điềm tĩnh · ID 8"),
      KokoroEntry("am_echo", 12, "Kokoro Echo (US)", "en", "English (US)", "Nam", "Vang rõ · ID 12"),
      KokoroEntry("am_eric", 13, "Kokoro Eric (US)", "en", "English (US)", "Nam", "Điềm đạm · ID 13"),
      KokoroEntry("am_fenrir", 14, "Kokoro Fenrir (US)", "en", "English (US)", "Nam", "Mạnh mẽ · ID 14"),
      KokoroEntry("am_liam", 15, "Kokoro Liam (US)", "en", "English (US)", "Nam", "Trẻ trung · ID 15"),
      KokoroEntry("am_puck", 18, "Kokoro Puck (US)", "en", "English (US)", "Nam", "Sinh động · ID 18"),
      KokoroEntry("am_santa", 19, "Kokoro Santa (US)", "en", "English (US)", "Nam", "Trầm ấm · ID 19"),
      // Remaining UK English
      KokoroEntry("bf_alice", 20, "Kokoro Alice (UK)", "en", "English (UK)", "Nữ", "Anh-Anh · ID 20"),
      KokoroEntry("bf_isabella", 22, "Kokoro Isabella (UK)", "en", "English (UK)", "Nữ", "Anh-Anh · ID 22"),
      KokoroEntry("bf_lily", 23, "Kokoro Lily (UK)", "en", "English (UK)", "Nữ", "Anh-Anh · ID 23"),
      KokoroEntry("bm_daniel", 24, "Kokoro Daniel (UK)", "en", "English (UK)", "Nam", "Anh-Anh · ID 24"),
      KokoroEntry("bm_fable", 25, "Kokoro Fable (UK)", "en", "English (UK)", "Nam", "Kể chuyện · ID 25"),
      // Spanish, French, Hindi, Italian, Japanese, Portuguese, Mandarin
      KokoroEntry("ef_dora", 28, "Kokoro Dora (ES)", "es", "Español", "Nữ", "Tây Ban Nha · ID 28"),
      KokoroEntry("em_alex", 29, "Kokoro Alex (ES)", "es", "Español", "Nam", "Tây Ban Nha · ID 29"),
      KokoroEntry("ff_siwis", 30, "Kokoro Siwis (FR)", "fr", "Français", "Nữ", "Tiếng Pháp · ID 30"),
      KokoroEntry("hf_alpha", 31, "Kokoro Alpha (HI)", "hi", "हिन्दी", "Nữ", "Tiếng Hindi · ID 31"),
      KokoroEntry("hf_beta", 32, "Kokoro Beta (HI)", "hi", "हिन्दी", "Nữ", "Tiếng Hindi · ID 32"),
      KokoroEntry("hm_omega", 33, "Kokoro Omega (HI)", "hi", "हिन्दी", "Nam", "Tiếng Hindi · ID 33"),
      KokoroEntry("hm_psi", 34, "Kokoro Psi (HI)", "hi", "हिन्दी", "Nam", "Tiếng Hindi · ID 34"),
      KokoroEntry("if_sara", 35, "Kokoro Sara (IT)", "it", "Italiano", "Nữ", "Tiếng Ý · ID 35"),
      KokoroEntry("im_nicola", 36, "Kokoro Nicola (IT)", "it", "Italiano", "Nam", "Tiếng Ý · ID 36"),
      KokoroEntry("jf_alpha", 37, "Kokoro Alpha (JA)", "ja", "日本語", "Nữ", "Tiếng Nhật · ID 37"),
      KokoroEntry("jf_gongitsune", 38, "Kokoro Gongitsune (JA)", "ja", "日本語", "Nữ", "Tiếng Nhật · ID 38"),
      KokoroEntry("jf_nezumi", 39, "Kokoro Nezumi (JA)", "ja", "日本語", "Nữ", "Tiếng Nhật · ID 39"),
      KokoroEntry("jf_tebukuro", 40, "Kokoro Tebukuro (JA)", "ja", "日本語", "Nữ", "Tiếng Nhật · ID 40"),
      KokoroEntry("jm_kumo", 41, "Kokoro Kumo (JA)", "ja", "日本語", "Nam", "Tiếng Nhật · ID 41"),
      KokoroEntry("pf_dora", 42, "Kokoro Dora (PT)", "pt", "Português", "Nữ", "Tiếng Bồ Đào Nha · ID 42"),
      KokoroEntry("pm_alex", 43, "Kokoro Alex (PT)", "pt", "Português", "Nam", "Tiếng Bồ Đào Nha · ID 43"),
      KokoroEntry("pm_santa", 44, "Kokoro Santa (PT)", "pt", "Português", "Nam", "Tiếng Bồ Đào Nha · ID 44"),
      KokoroEntry("zf_xiaobei", 45, "Kokoro Xiaobei (ZH)", "zh", "中文", "Nữ", "Tiếng Trung · ID 45"),
      KokoroEntry("zf_xiaoni", 46, "Kokoro Xiaoni (ZH)", "zh", "中文", "Nữ", "Tiếng Trung · ID 46"),
      KokoroEntry("zf_xiaoxiao", 47, "Kokoro Xiaoxiao (ZH)", "zh", "中文", "Nữ", "Tiếng Trung · ID 47"),
      KokoroEntry("zf_xiaoyi", 48, "Kokoro Xiaoyi (ZH)", "zh", "中文", "Nữ", "Tiếng Trung · ID 48"),
      KokoroEntry("zm_yunjian", 49, "Kokoro Yunjian (ZH)", "zh", "中文", "Nam", "Tiếng Trung · ID 49"),
      KokoroEntry("zm_yunxi", 50, "Kokoro Yunxi (ZH)", "zh", "中文", "Nam", "Tiếng Trung · ID 50"),
      KokoroEntry("zm_yunxia", 51, "Kokoro Yunxia (ZH)", "zh", "中文", "Nam", "Tiếng Trung · ID 51"),
      KokoroEntry("zm_yunyang", 52, "Kokoro Yunyang (ZH)", "zh", "中文", "Nam", "Tiếng Trung · ID 52"),
    )
    return entries.map { e ->
      VoiceProfile(
        id = "kokoro_${e.key}",
        modelId = "kokoro-multi-lang-v1_0",
        name = e.displayName,
        languageCode = e.langCode,
        languageLabel = e.langLabel,
        gender = e.gender,
        styleTag = e.style,
        engine = EngineType.KOKORO,
        speakerId = e.sid,
      )
    }
  }
}
