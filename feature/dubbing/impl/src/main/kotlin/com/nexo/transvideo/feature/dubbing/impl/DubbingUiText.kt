package com.nexo.transvideo.feature.dubbing.impl

import android.content.Context
import androidx.annotation.StringRes
import com.nexo.transvideo.core.model.AppErrorCode
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.appErrorCodeOrNull

sealed interface DubbingUiText {
    data class Resource(@StringRes val resId: Int, val args: List<Any> = emptyList()) : DubbingUiText
    data class Dynamic(val value: String) : DubbingUiText

    fun resolve(context: Context): String = when (this) {
        is Resource -> if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args.toTypedArray())
        is Dynamic -> value
    }
}

@StringRes
fun AppErrorCode.toDubbingStringRes(): Int = when (this) {
    AppErrorCode.MODEL_MISSING -> R.string.dubbing_err_model_missing
    AppErrorCode.UNSUPPORTED_VIDEO_DURATION -> R.string.dubbing_err_unsupported_duration
    AppErrorCode.AUDIO_EXTRACTION_FAILED -> R.string.dubbing_err_audio_extract
    AppErrorCode.NATIVE_ENGINE_ERROR -> R.string.dubbing_err_native_engine
    AppErrorCode.NATIVE_PROCESS_CRASHED -> R.string.dubbing_err_native_crash
    AppErrorCode.TRANSLATION_FAILED -> R.string.dubbing_err_translation
    AppErrorCode.EXPORT_FAILED -> R.string.dubbing_err_export
    AppErrorCode.STORAGE_ERROR -> R.string.dubbing_err_storage
    AppErrorCode.CANCELLED -> R.string.dubbing_err_cancelled
}

fun Throwable.toDubbingUiText(@StringRes fallbackResId: Int): DubbingUiText {
    val code = appErrorCodeOrNull()
    return when {
        code != null -> DubbingUiText.Resource(code.toDubbingStringRes())
        !message.isNullOrBlank() -> DubbingUiText.Dynamic(message!!)
        else -> DubbingUiText.Resource(fallbackResId)
    }
}

@StringRes
fun SourceLanguage.toDubbingLabelRes(): Int = when (this) {
    SourceLanguage.CHINESE -> R.string.dubbing_src_zh
    SourceLanguage.CANTONESE -> R.string.dubbing_src_yue
    SourceLanguage.ENGLISH -> R.string.dubbing_src_en
    SourceLanguage.JAPANESE -> R.string.dubbing_src_ja
    SourceLanguage.KOREAN -> R.string.dubbing_src_ko
    SourceLanguage.THAI -> R.string.dubbing_src_th
}

@StringRes
fun TtsEngineKind.toDubbingLabelRes(): Int = when (this) {
    TtsEngineKind.PIPER -> R.string.dubbing_tts_piper
    TtsEngineKind.VIENEU_NANO -> R.string.dubbing_tts_vieneu_nano
    TtsEngineKind.VIENEU_TURBO -> R.string.dubbing_tts_vieneu
}

@StringRes
fun ProjectStage.toDubbingLabelRes(): Int = when (this) {
    ProjectStage.CREATED -> R.string.dubbing_stage_created
    ProjectStage.ANALYZING -> R.string.dubbing_stage_analyzing
    ProjectStage.SUBTITLES_READY -> R.string.dubbing_stage_subtitles_ready
    ProjectStage.REVIEW_READY -> R.string.dubbing_stage_review
    ProjectStage.DUBBING -> R.string.dubbing_stage_dubbing
    ProjectStage.COMPLETED -> R.string.dubbing_stage_completed
    ProjectStage.FAILED -> R.string.dubbing_stage_failed
    ProjectStage.CANCELLED -> R.string.dubbing_stage_cancelled
}

@StringRes
fun PipelinePhase.toDubbingLabelRes(): Int = when (this) {
    PipelinePhase.EXTRACT_AUDIO -> R.string.dubbing_phase_extract
    PipelinePhase.VOCAL_SEPARATION -> R.string.dubbing_phase_vocal_sep
    PipelinePhase.VAD_ASR -> R.string.dubbing_phase_vad_asr
    PipelinePhase.TRANSLATE -> R.string.dubbing_phase_translate
    PipelinePhase.TTS_SYNTHESIS -> R.string.dubbing_phase_tts
    PipelinePhase.TIME_ALIGN -> R.string.dubbing_phase_align
    PipelinePhase.AUDIO_MIX_REMUX -> R.string.dubbing_phase_mux
}
