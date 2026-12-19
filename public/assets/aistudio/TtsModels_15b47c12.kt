package com.nexo.tts.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class EngineType {
  PIPER,
  KOKORO,
  VIENEU_NANO,
  VIENEU_TURBO,
  VIENEU_TURBO_ONNX,
  ONLINE,
}

enum class ModelInstallStatus {
  NOT_INSTALLED,
  QUEUED,
  DOWNLOADING,
  PAUSED,
  VERIFYING,
  INSTALLED,
  FAILED,
}

@Serializable
data class ModelArtifactFile(
  val relativePath: String,
  val downloadUrl: String,
  val sha256: String,
  val bytes: Long,
  val optional: Boolean = false,
  val fallbackUrl: String? = null,
)

@Serializable
data class TtsModelSpec(
  val id: String,
  val name: String,
  val engine: EngineType,
  val languageCode: String,
  val languageLabel: String,
  val description: String,
  val downloadSizeBytes: Long,
  val installedSizeBytes: Long,
  val sampleRateHz: Int,
  val supportsVoiceCloning: Boolean = false,
  val supportsNoiseControl: Boolean = false,
  val supportsStyleSpeaker: Boolean = false,
  val maxSpeakerId: Int = 0,
  val isAvailable: Boolean = true,
  val requiresLocalImport: Boolean = false,
  val files: List<ModelArtifactFile> = emptyList(),
  val defaultVoices: List<VoiceProfile> = emptyList(),
)

@Serializable
enum class VieNeuDialect {
  AUTO,
  NORTH,
  CENTRAL,
  SOUTH,
}

@Serializable
enum class CloneTuningPreset {
  ORIGINAL_PROSODY,
  BALANCED,
  CLEAR_STABLE,
  CUSTOM,
}

@Serializable
data class ClonedVoiceTuning(
  val preset: CloneTuningPreset = CloneTuningPreset.ORIGINAL_PROSODY,
  val speed: Float = 1.0f,
  val steps: Int = 16,
  val cfg: Float = 3.5f,
  val sway: Float = 0.0f,
  val noiseScale: Float = 0.58f,
  val dialect: VieNeuDialect = VieNeuDialect.AUTO,
  val topK: Int = 25,
  val topP: Float = 0.95f,
  val repetitionPenalty: Float = 1.2f,
  val useRefCodes: Boolean = true,
  val seed: Long = 1234L,
) {
  companion object {
    fun forPreset(
      preset: CloneTuningPreset,
      engine: EngineType,
      dialect: VieNeuDialect = VieNeuDialect.AUTO,
    ): ClonedVoiceTuning = when (preset) {
      CloneTuningPreset.ORIGINAL_PROSODY -> if (engine == EngineType.VIENEU_NANO) {
        ClonedVoiceTuning(
          preset = preset,
          speed = 1.0f,
          steps = 24,
          cfg = 3.5f,
          sway = 0.0f,
          noiseScale = 0.667f,
          dialect = dialect,
        )
      } else {
        ClonedVoiceTuning(
          preset = preset,
          speed = 1.0f,
          steps = 16,
          cfg = 3.0f,
          sway = 0.0f,
          noiseScale = 0.55f,
          dialect = dialect,
          topK = 25,
          topP = 0.95f,
          repetitionPenalty = 1.2f,
          useRefCodes = true,
        )
      }
      CloneTuningPreset.BALANCED -> ClonedVoiceTuning(
        preset = preset,
        speed = 1.0f,
        steps = 16,
        cfg = 3.0f,
        sway = 0.0f,
        noiseScale = 0.667f,
        dialect = dialect,
        topK = 25,
        topP = 0.95f,
        repetitionPenalty = 1.2f,
        useRefCodes = true,
      )
      CloneTuningPreset.CLEAR_STABLE -> if (engine == EngineType.VIENEU_NANO) {
        ClonedVoiceTuning(
          preset = preset,
          speed = 0.95f,
          steps = 24,
          cfg = 2.5f,
          sway = -0.25f,
          noiseScale = 0.667f,
          dialect = dialect,
        )
      } else {
        ClonedVoiceTuning(
          preset = preset,
          speed = 0.95f,
          steps = 16,
          cfg = 3.0f,
          sway = 0.0f,
          noiseScale = 0.45f,
          dialect = dialect,
          topK = 15,
          topP = 0.90f,
          repetitionPenalty = 1.25f,
          useRefCodes = true,
        )
      }
      CloneTuningPreset.CUSTOM -> ClonedVoiceTuning(
        preset = preset,
        dialect = dialect,
      )
    }
  }
}

@Serializable
data class VoiceProfile(
  val id: String,
  val modelId: String,
  val name: String,
  val languageCode: String,
  val languageLabel: String,
  val gender: String,
  val styleTag: String,
  val engine: EngineType,
  val speakerId: Int = 0,
  val isOnline: Boolean = false,
  val isFavorite: Boolean = false,
  val presetKey: String? = null,
  val isCloned: Boolean = false,
  val dialect: VieNeuDialect = VieNeuDialect.AUTO,
  val cloneTuning: ClonedVoiceTuning? = null,
)

@Serializable
data class TtsSynthesisParams(
  val speed: Float = 1.0f,
  val volume: Float = 1.0f,
  val pauseMs: Int = 220,
  val noiseScale: Float = 0.667f,
  val noiseScaleW: Float = 0.8f,
  val speakerId: Int = 0,
  val referenceAudioPath: String? = null,
  val voicePresetKey: String? = null,
  val steps: Int = 16,
  val cfg: Float = 3.0f,
  val sway: Float = 0.0f,
  val vieNeuDialect: VieNeuDialect = VieNeuDialect.AUTO,
  val seed: Long = 1234L,
  val turboTopK: Int = 25,
  val turboTopP: Float = 0.95f,
  val turboRepetitionPenalty: Float = 1.2f,
  val turboUseRefCodes: Boolean = true,
  val streamWhileGenerating: Boolean = false,
  val normalizeLoudness: Boolean = false,
)

data class TextChunk(
  val index: Int,
  val text: String,
  val estimatedTokens: Int,
)

data class TokenEstimate(
  val characters: Int,
  val words: Int,
  val estimatedTokens: Int,
  val chunkCount: Int,
  val billingUnitLabel: String,
)

sealed interface SynthesisState {
  data object Ready : SynthesisState
  data object Preparing : SynthesisState
  data class Processing(
    val completedChunks: Int,
    val totalChunks: Int,
    val activeBackend: String,
  ) : SynthesisState {
    val progress: Float?
      get() = if (totalChunks > 0) (completedChunks.toFloat() / totalChunks).coerceIn(0f, 1f) else null
  }
  data object Finalizing : SynthesisState
  data class Success(
    val outputPath: String,
    val durationMs: Long,
    val tokensProcessed: Int,
    val elapsedMs: Long,
    val backendUsed: String,
  ) : SynthesisState
  data class Failed(val message: String, val recoverableAction: String? = null) : SynthesisState
  data object Cancelled : SynthesisState
}
