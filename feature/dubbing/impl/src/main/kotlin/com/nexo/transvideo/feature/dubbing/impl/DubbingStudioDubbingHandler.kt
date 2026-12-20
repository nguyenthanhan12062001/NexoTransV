package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.DictionaryJsonCodec
import com.nexo.transvideo.core.common.ImportedDictionary
import com.nexo.transvideo.core.common.SrtExporter
import com.nexo.transvideo.core.model.DurationFitStatus
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SubtitleLane
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.translate.KiloApiException
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Handles dubbing pipeline execution (Phase 1/2), segment editing, SRT import/export,
 * voice/glossary/pronunciation management, and translation quota notices inside Studio.
 */
internal class DubbingStudioDubbingHandler(
    private val projectId: String,
    private val dubbingRepository: DubbingRepository,
    private val settingsRepository: SettingsRepository?,
    private val scope: CoroutineScope,
    private val localState: MutableStateFlow<LocalStudioState>,
    private val currentState: () -> DubbingStudioUiState,
    private val sendEffect: (DubbingStudioEffect) -> Unit,
) {
    fun handleEvent(event: DubbingStudioUiEvent): Boolean {
        when (event) {
            DubbingStudioUiEvent.StartPhase1Analyze -> launchPhase1()
            DubbingStudioUiEvent.StartPhase2DubAndExport -> launchPhase2()
            DubbingStudioUiEvent.CancelPipeline -> dubbingRepository.cancelActivePipeline(projectId)
            is DubbingStudioUiEvent.SelectSegment -> {
                localState.update {
                    it.copy(
                        studioMode = StudioMode.DUB,
                        selectedClipId = null,
                        activeClipTool = null,
                        isReorderMode = false,
                        selectedSegmentId = event.segmentId,
                    )
                }
                if (event.seekToSegment) {
                    val seg = currentState().project?.segments?.firstOrNull { it.id == event.segmentId }
                    if (seg != null) {
                        localState.update { it.copy(playheadMs = seg.startMs) }
                        sendEffect(DubbingStudioEffect.SeekPlayer(seg.startMs))
                    }
                }
            }
            is DubbingStudioUiEvent.OpenEditSegment -> {
                localState.update { it.copy(selectedSegmentId = event.segmentId, editingSegmentId = event.segmentId) }
            }
            DubbingStudioUiEvent.DismissEditSegment -> localState.update { it.copy(editingSegmentId = null) }
            is DubbingStudioUiEvent.SaveSegmentEdit -> saveSegmentEdit(event)
            is DubbingStudioUiEvent.UpdateSegmentSpeaker -> scope.launch {
                dubbingRepository.updateSegmentSpeaker(projectId, event.segmentId, event.speakerLabel)
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_segment_save_err))) }
            }
            is DubbingStudioUiEvent.ToggleMuteSegment -> scope.launch {
                dubbingRepository.updateSegment(projectId, event.segment.id, event.segment.translatedText, !event.segment.isMuted)
            }
            is DubbingStudioUiEvent.MergeSegmentWithNext -> scope.launch {
                dubbingRepository.mergeWithNextSegment(projectId, event.segmentId)
                    .onSuccess {
                        localState.update { it.copy(editingSegmentId = null) }
                        sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_merged)))
                    }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_merge_err))) }
            }
            is DubbingStudioUiEvent.AuditionSegmentTts -> auditionSegment(event.segmentId)
            is DubbingStudioUiEvent.SaveSpeakerProfile -> scope.launch {
                dubbingRepository.updateSpeakerVoiceProfile(projectId, event.profile)
                    .onSuccess { sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_speaker_saved))) }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_audio_save_err))) }
            }
            is DubbingStudioUiEvent.SaveGlossary -> scope.launch {
                dubbingRepository.updateGlossary(projectId, event.entries)
                    .onSuccess { sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_glossary_saved))) }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_audio_save_err))) }
            }
            is DubbingStudioUiEvent.SavePronunciationDict -> scope.launch {
                dubbingRepository.updatePronunciationDict(event.entries)
                    .onSuccess { sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_pron_saved))) }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_audio_save_err))) }
            }
            is DubbingStudioUiEvent.ImportDictionaryJson -> importDictionaryJson(event)
            is DubbingStudioUiEvent.SelectDefaultVoice -> selectDefaultVoice(event)
            is DubbingStudioUiEvent.ToggleFavoriteVoice -> scope.launch { settingsRepository?.toggleFavoriteVoice(event.voiceId) }
            is DubbingStudioUiEvent.CloneNanoVoice -> cloneNanoVoice(event)
            is DubbingStudioUiEvent.RenameNanoClonedVoice -> scope.launch {
                dubbingRepository.renameNanoClonedVoice(event.voiceId, event.newName)
                    .onSuccess {
                        sendEffect(
                            DubbingStudioEffect.ShowMessage(
                                DubbingUiText.Resource(R.string.dubbing_msg_nano_rename_ok, listOf(event.newName.trim()))
                            )
                        )
                    }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_nano_rename_err))) }
            }
            is DubbingStudioUiEvent.DeleteNanoClonedVoice -> scope.launch {
                dubbingRepository.deleteNanoClonedVoice(event.voiceId)
                    .onSuccess { sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_nano_delete_ok))) }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_nano_delete_err))) }
            }
            is DubbingStudioUiEvent.UpdateVoiceTuning -> {
                val proj = currentState().project ?: return true
                val updatedCfg = proj.audioConfig.copy(voiceTuning = event.tuning)
                scope.launch {
                    dubbingRepository.updateAudioConfig(projectId, updatedCfg)
                        .onSuccess { sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_vt_saved))) }
                        .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_audio_save_err))) }
                }
            }
            is DubbingStudioUiEvent.PreviewVoiceTts -> previewVoiceTts(event)
            is DubbingStudioUiEvent.PreviewPronunciationTts -> previewPronunciationTts(event)
            is DubbingStudioUiEvent.UpdateAudioConfig -> scope.launch {
                dubbingRepository.updateAudioConfig(projectId, event.config)
                    .onSuccess {
                        if (event.closeSheet) localState.update { it.copy(activeSheet = null) }
                        sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_audio_saved)))
                    }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_audio_save_err))) }
            }
            DubbingStudioUiEvent.ExportToGallery -> scope.launch {
                dubbingRepository.exportToGallery(projectId)
                    .onSuccess { uri ->
                        sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_export_ok, listOf(uri))))
                    }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_export_err))) }
            }
            is DubbingStudioUiEvent.ExportSrtToDevice -> scope.launch {
                dubbingRepository.exportSrtToDevice(projectId, event.bilingual)
                    .onSuccess { uri ->
                        sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_srt_exported, listOf(uri))))
                    }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_srt_export_err))) }
            }
            DubbingStudioUiEvent.ExportSourceSrtToDevice -> scope.launch {
                dubbingRepository.exportSourceSrtToDevice(projectId)
                    .onSuccess { uri ->
                        sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_source_srt_exported, listOf(uri))))
                    }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_srt_export_err))) }
            }
            is DubbingStudioUiEvent.ImportSubtitlesSrt -> scope.launch {
                dubbingRepository.importSubtitlesFromSrt(projectId, event.srtContent)
                    .onSuccess { updated ->
                        sendEffect(
                            DubbingStudioEffect.ShowMessage(
                                DubbingUiText.Resource(R.string.dubbing_msg_srt_imported, listOf(updated.importedSegments.size))
                            )
                        )
                    }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_srt_import_err))) }
            }
            is DubbingStudioUiEvent.ClearSubtitleLane -> clearSubtitleLane(event.lane)
            DubbingStudioUiEvent.ContinueFromSubtitles -> continueFromSubtitles()
            is DubbingStudioUiEvent.ToggleAutoTranslate -> {
                val proj = currentState().project ?: return true
                val updatedCfg = proj.audioConfig.copy(autoTranslateAfterExtract = event.enabled)
                scope.launch {
                    dubbingRepository.updateAudioConfig(projectId, updatedCfg)
                        .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_audio_save_err))) }
                }
            }
            DubbingStudioUiEvent.ShareOutputVideo -> shareOutputVideo()
            DubbingStudioUiEvent.ShareSrtSubtitle -> shareSrtSubtitle()
            is DubbingStudioUiEvent.SetSegmentSpeed -> scope.launch {
                dubbingRepository.updateSegmentSpeed(projectId, event.segmentId, event.speed)
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_segment_save_err))) }
            }
            is DubbingStudioUiEvent.ToggleSegmentMultiSelect -> localState.update { current ->
                val next = if (event.segmentId in current.selectedSegmentIdsForRetranslate) {
                    current.selectedSegmentIdsForRetranslate - event.segmentId
                } else {
                    current.selectedSegmentIdsForRetranslate + event.segmentId
                }
                current.copy(selectedSegmentId = event.segmentId, selectedSegmentIdsForRetranslate = next)
            }
            DubbingStudioUiEvent.SelectReviewSegmentsForRetranslate -> {
                val reviewIds = currentState().project?.segments?.filter { it.needsReview }?.map { it.id }?.toSet().orEmpty()
                if (reviewIds.isNotEmpty()) {
                    localState.update { it.copy(selectedSegmentIdsForRetranslate = reviewIds) }
                }
            }
            DubbingStudioUiEvent.SelectAllSegmentsForRetranslate -> {
                val allIds = currentState().project?.segments?.map { it.id }?.toSet().orEmpty()
                if (allIds.isNotEmpty()) {
                    localState.update { it.copy(selectedSegmentIdsForRetranslate = allIds) }
                }
            }
            DubbingStudioUiEvent.ClearSegmentMultiSelect -> localState.update { it.copy(selectedSegmentIdsForRetranslate = emptySet()) }
            is DubbingStudioUiEvent.RetranslateSelectedSegments ->
                launchRetranslateSelected(event.providerOverride, event.customInstruction)
            DubbingStudioUiEvent.DismissQuotaNotice -> localState.update { it.copy(quotaNotice = null) }
            DubbingStudioUiEvent.RetryAfterQuotaNotice -> {
                val origin = localState.value.quotaNotice?.origin
                localState.update { it.copy(quotaNotice = null) }
                when (origin) {
                    QuotaRetryOrigin.PHASE1_ANALYZE -> launchPhase1()
                    QuotaRetryOrigin.RETRANSLATE_SELECTED -> launchRetranslateSelected(null, null)
                    null -> Unit
                }
            }
            else -> return false
        }
        return true
    }

    private fun saveSegmentEdit(event: DubbingStudioUiEvent.SaveSegmentEdit) {
        scope.launch {
            localState.update { it.copy(isSavingSegmentEdit = true) }
            try {
                dubbingRepository.updateSegment(projectId, event.segmentId, event.translatedText, event.isMuted)
                    .onSuccess {
                        if (event.closeEditSheet) localState.update { it.copy(editingSegmentId = null) }
                        sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_segment_saved)))
                    }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_segment_save_err))) }
            } finally {
                localState.update { it.copy(isSavingSegmentEdit = false) }
            }
        }
    }

    private fun auditionSegment(segmentId: String) {
        if (localState.value.isAuditioning) return
        scope.launch {
            localState.update { it.copy(isAuditioning = true) }
            val res = dubbingRepository.previewSegmentTts(projectId, segmentId)
            localState.update { it.copy(isAuditioning = false) }
            res.onSuccess { sendEffect(DubbingStudioEffect.PlayAuditionWav(it)) }
                .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_audition_err))) }
        }
    }

    private fun importDictionaryJson(event: DubbingStudioUiEvent.ImportDictionaryJson) {
        scope.launch {
            DictionaryJsonCodec.decodeAuto(event.rawJson).onSuccess { imported ->
                when (imported) {
                    is ImportedDictionary.Pronunciation -> {
                        val next = if (event.merge) {
                            DictionaryJsonCodec.mergePronunciationDict(currentState().pronunciationDict, imported.entries)
                        } else {
                            imported.entries
                        }
                        dubbingRepository.updatePronunciationDict(next)
                            .onSuccess {
                                sendEffect(
                                    DubbingStudioEffect.ShowMessage(
                                        DubbingUiText.Resource(R.string.dubbing_msg_dict_imported, listOf(imported.entries.size))
                                    )
                                )
                            }
                            .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_dict_err))) }
                    }
                    is ImportedDictionary.Glossary -> {
                        sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_dict_pron_only_err)))
                    }
                }
            }.onFailure {
                sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_dict_err)))
            }
        }
    }

    private fun selectDefaultVoice(event: DubbingStudioUiEvent.SelectDefaultVoice) {
        val proj = currentState().project ?: return
        val updatedCfg = proj.audioConfig.copy(
            ttsEngineKind = event.engineKind,
            ttsPackId = event.packId,
            speakerId = event.speakerId,
            voiceKey = event.voiceKey,
        )
        scope.launch {
            dubbingRepository.updateAudioConfig(projectId, updatedCfg)
                .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_audio_save_err))) }
        }
    }

    private fun cloneNanoVoice(event: DubbingStudioUiEvent.CloneNanoVoice) {
        if (localState.value.isCloningNanoVoice) return
        scope.launch {
            localState.update { it.copy(isCloningNanoVoice = true) }
            try {
                dubbingRepository.enrollNanoClonedVoice(
                    audioFilePath = event.audioFilePath,
                    name = event.name,
                    gender = event.gender,
                ).onSuccess { cloned ->
                    if (event.selectAsDefault) {
                        currentState().project?.let { proj ->
                            val updatedCfg = proj.audioConfig.copy(
                                ttsEngineKind = TtsEngineKind.VIENEU_NANO,
                                ttsPackId = TtsVoiceCatalog.PACK_VIENEU_NANO,
                                speakerId = 0,
                                voiceKey = cloned.voiceKey,
                            )
                            dubbingRepository.updateAudioConfig(projectId, updatedCfg)
                        }
                    }
                    sendEffect(
                        DubbingStudioEffect.ShowMessage(
                            DubbingUiText.Resource(R.string.dubbing_msg_nano_clone_ok, listOf(cloned.name))
                        )
                    )
                }.onFailure {
                    sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_nano_clone_err)))
                }
            } finally {
                localState.update { it.copy(isCloningNanoVoice = false) }
                runCatching {
                    val f = File(event.audioFilePath)
                    if (f.parentFile?.name == "clone_import") f.delete()
                }
            }
        }
    }

    private fun previewVoiceTts(event: DubbingStudioUiEvent.PreviewVoiceTts) {
        val proj = currentState().project ?: return
        if (localState.value.previewingKey != null) return
        val key = "voice:${event.voice.packId}:${event.voice.voiceKey}"
        val cfg = proj.audioConfig.copy(
            ttsEngineKind = event.voice.engineKind,
            ttsPackId = event.voice.packId,
            speakerId = event.voice.speakerId,
            voiceKey = event.voice.voiceKey,
            voiceTuning = event.tuning,
        )
        scope.launch {
            localState.update { it.copy(previewingKey = key, isAuditioning = true) }
            val res = dubbingRepository.previewVoiceTts(
                projectId = projectId,
                packId = event.voice.packId,
                engineKind = event.voice.engineKind,
                speakerId = event.voice.speakerId,
                voiceKey = event.voice.voiceKey,
                sampleText = event.sampleText,
                audioConfig = cfg,
            )
            localState.update { it.copy(previewingKey = null, isAuditioning = false) }
            res.onSuccess { sendEffect(DubbingStudioEffect.PlayAuditionWav(it)) }
                .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_audition_err))) }
        }
    }

    private fun previewPronunciationTts(event: DubbingStudioUiEvent.PreviewPronunciationTts) {
        val proj = currentState().project ?: return
        if (localState.value.previewingKey != null) return
        val key = "pron:${event.entry.id}"
        val cfg = proj.audioConfig.copy(voiceTuning = event.tuning)
        scope.launch {
            localState.update { it.copy(previewingKey = key, isAuditioning = true) }
            val res = dubbingRepository.previewPronunciationTts(
                projectId = projectId,
                sourceText = event.entry.source,
                replacementText = event.entry.replacement,
                audioConfig = cfg,
            )
            localState.update { it.copy(previewingKey = null, isAuditioning = false) }
            res.onSuccess { sendEffect(DubbingStudioEffect.PlayAuditionWav(it)) }
                .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_audition_err))) }
        }
    }

    private fun clearSubtitleLane(lane: SubtitleLane) {
        scope.launch {
            dubbingRepository.clearSubtitleLane(projectId, lane)
                .onSuccess {
                    if (lane == SubtitleLane.ORIGINAL) {
                        localState.update { it.copy(selectedSegmentId = null, editingSegmentId = null) }
                    }
                    val msgRes = if (lane == SubtitleLane.ORIGINAL) {
                        R.string.dubbing_msg_orig_sub_cleared
                    } else {
                        R.string.dubbing_msg_imported_sub_cleared
                    }
                    sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(msgRes)))
                }
                .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_segment_save_err))) }
        }
    }

    private fun continueFromSubtitles() {
        val proj = currentState().project ?: return
        if (proj.importedSegments.isNotEmpty()) {
            scope.launch {
                dubbingRepository.commitPrimarySubtitleLane(projectId)
                    .onSuccess { updated ->
                        localState.update { it.copy(selectedSegmentId = updated.segments.firstOrNull()?.id) }
                        sendEffect(
                            DubbingStudioEffect.ShowMessage(
                                DubbingUiText.Resource(R.string.dubbing_msg_imported_sub_prioritized, listOf(updated.segments.size))
                            )
                        )
                    }
                    .onFailure { sendEffect(DubbingStudioEffect.ShowMessage(it.toDubbingUiText(R.string.dubbing_msg_segment_save_err))) }
            }
        } else if (proj.segments.isNotEmpty()) {
            launchPhase1()
        } else {
            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_no_sub_to_continue)))
        }
    }

    private fun shareOutputVideo() {
        val mp4 = currentState().project?.outputVideoPath
        if (mp4.isNullOrBlank()) {
            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_no_video)))
        } else {
            sendEffect(DubbingStudioEffect.ShareFile(mp4, "video/mp4", R.string.dubbing_msg_share_video_title))
        }
    }

    private fun shareSrtSubtitle() {
        val proj = currentState().project
        if (proj == null || proj.segments.isEmpty()) {
            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_no_srt)))
            return
        }
        val content = SrtExporter.toSrt(proj.segments, proj.audioConfig.exportSrtBilingual)
        if (content.isBlank()) {
            val fallback = proj.outputSrtPath
            if (fallback.isNullOrBlank()) {
                sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_no_srt)))
            } else {
                sendEffect(DubbingStudioEffect.ShareFile(fallback, "application/x-subrip", R.string.dubbing_msg_share_srt_title))
            }
        } else {
            val safeName = proj.title.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "subtitles" }
            sendEffect(DubbingStudioEffect.ShareGeneratedSrt("$safeName.srt", content))
        }
    }

    private fun launchRetranslateSelected(providerOverride: TranslationProvider?, customInstruction: String?) {
        val selectedIds = currentState().selectedSegmentIdsForRetranslate
        if (selectedIds.isEmpty()) return
        localState.update { it.copy(isProgressMinimized = false, quotaNotice = null) }
        scope.launch {
            dubbingRepository.retranslateSegments(
                projectId = projectId,
                segmentIds = selectedIds,
                providerOverride = providerOverride,
                customInstruction = customInstruction,
            ).onSuccess {
                localState.update {
                    it.copy(selectedSegmentIdsForRetranslate = emptySet(), isProgressMinimized = false, quotaNotice = null)
                }
                sendEffect(DubbingStudioEffect.TriggerHaptic)
                sendEffect(
                    DubbingStudioEffect.ShowMessage(
                        DubbingUiText.Resource(R.string.dubbing_msg_retranslate_done, listOf(selectedIds.size))
                    )
                )
            }.onFailure { err ->
                val quotaNotice = err.toKiloQuotaNotice(QuotaRetryOrigin.RETRANSLATE_SELECTED)
                if (quotaNotice != null) {
                    localState.update { it.copy(isProgressMinimized = false, completionSummary = null, quotaNotice = quotaNotice) }
                } else {
                    localState.update { it.copy(isProgressMinimized = false) }
                    sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_retranslate_err)))
                }
            }
        }
    }

    private fun launchPhase1() {
        val state = currentState()
        val onlineProviderReady = when (state.activeTranslationProvider) {
            TranslationProvider.GEMINI_API -> state.hasGeminiApiKey
            TranslationProvider.KILO_FREE,
            TranslationProvider.AUTO_SMART,
            -> true
            TranslationProvider.OFFLINE_LLAMA,
            TranslationProvider.FIREBASE_AI_LOGIC,
            -> false
        }
        val onlineReady = onlineProviderReady && state.readiness.vadReady && state.readiness.asrReady
        if (!state.readiness.isPhase1Ready && !onlineReady) {
            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_need_phase1_models)))
            sendEffect(DubbingStudioEffect.OpenModelsManager)
            return
        }
        localState.update { it.copy(isProgressMinimized = false, completionSummary = null, quotaNotice = null) }
        scope.launch {
            dubbingRepository.runPhase1AnalyzeAndTranslate(projectId)
                .onSuccess { updated ->
                    val firstId = updated.segments.firstOrNull()?.id
                    if (updated.stage == ProjectStage.SUBTITLES_READY) {
                        localState.update {
                            it.copy(selectedSegmentId = firstId, isProgressMinimized = false, completionSummary = null, quotaNotice = null)
                        }
                        sendEffect(DubbingStudioEffect.TriggerHaptic)
                        sendEffect(
                            DubbingStudioEffect.ShowMessage(
                                DubbingUiText.Resource(R.string.dubbing_msg_subtitles_ready, listOf(updated.segments.size))
                            )
                        )
                    } else {
                        val reviewSegments = updated.segments.filter { it.needsReview }
                        val summary = StudioCompletionSummary.Phase1Summary(
                            totalSegments = updated.segments.size,
                            speakerCount = updated.segments.map { it.speakerLabel }.distinct().size,
                            reviewCount = reviewSegments.size,
                            firstReviewSegmentId = reviewSegments.firstOrNull()?.id,
                        )
                        localState.update {
                            it.copy(selectedSegmentId = firstId, isProgressMinimized = false, completionSummary = summary, quotaNotice = null)
                        }
                        sendEffect(DubbingStudioEffect.TriggerHaptic)
                        sendEffect(
                            DubbingStudioEffect.ShowMessage(
                                DubbingUiText.Resource(R.string.dubbing_msg_phase1_done, listOf(updated.segments.size))
                            )
                        )
                    }
                }
                .onFailure { err ->
                    val quotaNotice = err.toKiloQuotaNotice(QuotaRetryOrigin.PHASE1_ANALYZE)
                    if (quotaNotice != null) {
                        localState.update { it.copy(isProgressMinimized = false, completionSummary = null, quotaNotice = quotaNotice) }
                    } else {
                        localState.update { it.copy(isProgressMinimized = false) }
                        sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_phase1_err)))
                    }
                }
        }
    }

    private fun launchPhase2() {
        val state = currentState()
        if (!state.readiness.ttsReady) {
            sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_need_tts_model)))
            sendEffect(DubbingStudioEffect.OpenModelsManager)
            return
        }
        localState.update { it.copy(isProgressMinimized = false, completionSummary = null, quotaNotice = null) }
        scope.launch {
            dubbingRepository.runPhase2DubAndRemux(projectId)
                .onSuccess { updated ->
                    val active = updated.segments.filterNot { it.isMuted }
                    val fits = active.count { it.fitStatus == DurationFitStatus.FITS }
                    localState.update {
                        it.copy(
                            previewMode = PreviewAudioMode.DUBBED_IF_AVAILABLE,
                            isProgressMinimized = false,
                            lastExportedEditRevision = updated.editRevision,
                            completionSummary = StudioCompletionSummary.Phase2Summary(
                                activeCount = active.size,
                                fitCount = fits,
                                tightOrOverflowCount = active.size - fits,
                            ),
                        )
                    }
                    sendEffect(DubbingStudioEffect.TriggerHaptic)
                    sendEffect(DubbingStudioEffect.ShowMessage(DubbingUiText.Resource(R.string.dubbing_msg_phase2_done)))
                }
                .onFailure { err ->
                    localState.update { it.copy(isProgressMinimized = false) }
                    sendEffect(DubbingStudioEffect.ShowMessage(err.toDubbingUiText(R.string.dubbing_msg_phase2_err)))
                }
        }
    }

    private fun Throwable.toKiloQuotaNotice(origin: QuotaRetryOrigin): TranslationQuotaNotice? {
        var cursor: Throwable? = this
        var depth = 0
        while (cursor != null && depth < 6) {
            if (cursor is KiloApiException &&
                (cursor.isQuotaExhausted ||
                    cursor.httpCode == 429 ||
                    cursor.errorCode == "kilo_free_quota_exhausted" ||
                    cursor.errorCode == "kilo_free_rate_limited")
            ) {
                return TranslationQuotaNotice(
                    message = cursor.message,
                    retryAfterSeconds = cursor.retryAfterSeconds,
                    origin = origin,
                    isQuotaExhausted = cursor.isQuotaExhausted || cursor.errorCode == "kilo_free_quota_exhausted",
                )
            }
            cursor = cursor.cause
            depth++
        }
        val msg = message.orEmpty()
        if (msg.contains("hết hạn mức miễn phí", ignoreCase = true) ||
            msg.contains("kilo_free_quota_exhausted", ignoreCase = true) ||
            msg.contains("PROMOTION_MODEL_LIMIT_REACHED", ignoreCase = true)
        ) {
            return TranslationQuotaNotice(
                message = msg,
                retryAfterSeconds = null,
                origin = origin,
                isQuotaExhausted = true,
            )
        }
        return null
    }
}
