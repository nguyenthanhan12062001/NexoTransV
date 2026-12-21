package com.nexo.transvideo.feature.dubbing.impl.studio

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Column
import com.nexo.transvideo.core.media.edit.EditEngineKind
import com.nexo.transvideo.core.media.edit.ExportCapabilityReport
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.AudioSettingsDialog
import com.nexo.transvideo.feature.dubbing.impl.CompletionSummaryBanner
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiEvent
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiState
import com.nexo.transvideo.feature.dubbing.impl.ProcessingOverlay
import com.nexo.transvideo.feature.dubbing.impl.QuotaExhaustedBanner
import com.nexo.transvideo.feature.dubbing.impl.QuotaRetryOrigin
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.SegmentEditDialog
import com.nexo.transvideo.feature.dubbing.impl.studio.export.NexoVideoExportScreen
import com.nexo.transvideo.feature.dubbing.impl.studio.sheets.SubtitlesExportSheet
import com.nexo.transvideo.feature.dubbing.impl.studio.sheets.VoicesAndDictSheet
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun BoxScope.StudioFloatingOverlaysAndDialogs(
    state: DubbingStudioUiState,
    project: DubbingProject,
    context: Context,
    uiScope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    showHevcOption: Boolean,
    showRetranslateDialog: Boolean,
    onShowRetranslateDialogChange: (Boolean) -> Unit,
    onUserToggledSubtitleLane: () -> Unit,
    onOpenModelsManager: () -> Unit,
    onOpenWorkflowSetup: () -> Unit,
    onOpenSrtPicker: () -> Unit,
    onLaunchWithNotificationPrompt: (DubbingStudioUiEvent) -> Unit,
    onEvent: (DubbingStudioUiEvent) -> Unit,
) {
    if (state.isRailCollapsed) {
        Surface(
            shape = RoundedCornerShape(topEnd = 12.dp, bottomEnd = 12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 2.dp,
            shadowElevation = 2.dp,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 56.dp),
        ) {
            IconButton(
                onClick = { onEvent(DubbingStudioUiEvent.ToggleRailCollapsed) },
                modifier = Modifier.testTag("studio_rail_toggle_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.dubbing_rail_expand_cd),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }

    val bannerStartPadding = if (state.isRailCollapsed) 12.dp else 66.dp

    // Floating Completion Summary Banner below top bar (never shifts layout)
    state.completionSummary?.let { summary ->
        if (state.progress == null && state.quotaNotice == null) {
            CompletionSummaryBanner(
                summary = summary,
                onJumpToReview = { onEvent(DubbingStudioUiEvent.JumpToFirstReviewSegment) },
                onPreviewNow = { onEvent(DubbingStudioUiEvent.PreviewDubbedNow) },
                onSaveGallery = { onEvent(DubbingStudioUiEvent.ExportToGallery) },
                onDismiss = { onEvent(DubbingStudioUiEvent.DismissCompletionSummary) },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 52.dp, start = bannerStartPadding, end = 12.dp),
            )
        }
    }

    // Floating Kilo Free Quota/Rate-Limit Notice Banner with quick provider switch
    state.quotaNotice?.let { notice ->
        if (state.progress == null) {
            QuotaExhaustedBanner(
                notice = notice,
                onSwitchProvider = {
                    onEvent(DubbingStudioUiEvent.DismissQuotaNotice)
                    onOpenWorkflowSetup()
                },
                onRetry = {
                    when (notice.origin) {
                        QuotaRetryOrigin.PHASE1_ANALYZE -> {
                            onEvent(DubbingStudioUiEvent.DismissQuotaNotice)
                            onLaunchWithNotificationPrompt(DubbingStudioUiEvent.StartPhase1Analyze)
                        }
                        QuotaRetryOrigin.RETRANSLATE_SELECTED -> {
                            onEvent(DubbingStudioUiEvent.DismissQuotaNotice)
                            if (state.isMultiSelectMode) {
                                onShowRetranslateDialogChange(true)
                            } else {
                                onEvent(DubbingStudioUiEvent.RetryAfterQuotaNotice)
                            }
                        }
                    }
                },
                onDismiss = { onEvent(DubbingStudioUiEvent.DismissQuotaNotice) },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 52.dp, start = bannerStartPadding, end = 12.dp),
            )
        }
    }

    // Full Processing Overlay when active and not minimized (export screen hosts its own live render monitor)
    state.progress?.let { progress ->
        if (!state.isProgressMinimized && !state.isExportScreenOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.58f)),
                contentAlignment = Alignment.Center,
            ) {
                ProcessingOverlay(
                    progress = progress,
                    onMinimize = { onEvent(DubbingStudioUiEvent.ToggleProgressMinimized) },
                    onCancel = { onEvent(DubbingStudioUiEvent.CancelPipeline) },
                )
            }
        }
    }

    state.editingSegment?.let { editing ->
        val idx = project.segments.indexOfFirst { it.id == editing.id }
        val knownSpeakers = (project.segments.map { it.speakerLabel } + project.speakerProfiles.map { it.speakerLabel }).distinct()
        SegmentEditDialog(
            segment = editing,
            availableSpeakers = knownSpeakers,
            canMergeWithNext = idx in 0 until (project.segments.size - 1),
            isAuditioning = state.isAuditioning,
            isSaving = state.isSavingSegmentEdit,
            onDismiss = { onEvent(DubbingStudioUiEvent.DismissEditSegment) },
            onAuditionTts = { onEvent(DubbingStudioUiEvent.AuditionSegmentTts(editing.id)) },
            onMergeWithNext = { onEvent(DubbingStudioUiEvent.MergeSegmentWithNext(editing.id)) },
            onSelectSpeaker = { speaker -> onEvent(DubbingStudioUiEvent.UpdateSegmentSpeaker(editing.id, speaker)) },
            onSave = { text, muted -> onEvent(DubbingStudioUiEvent.SaveSegmentEdit(editing.id, text, muted)) },
        )
    }

    if (state.isAudioSettingsOpen) {
        AudioSettingsDialog(
            initialConfig = project.audioConfig,
            ocrModelInstalled = state.ocrModelInstalled,
            onOpenModelsManager = onOpenModelsManager,
            onDismiss = { onEvent(DubbingStudioUiEvent.OpenSheetTab(null)) },
            onSave = { cfg -> onEvent(DubbingStudioUiEvent.UpdateAudioConfig(cfg)) },
        )
    }

    if (state.isSpeakerGlossaryOpen) {
        VoicesAndDictSheet(
            audioConfig = project.audioConfig,
            installedTtsPackIds = state.installedTtsPackIds,
            favoriteVoiceIds = state.favoriteVoiceIds,
            nanoClonedVoices = state.nanoClonedVoices,
            isCloningNanoVoice = state.isCloningNanoVoice,
            knownSpeakerLabels = project.segments.map { it.speakerLabel }.distinct(),
            initialProfiles = project.speakerProfiles,
            initialPronunciationDict = state.pronunciationDict,
            previewingKey = state.previewingKey,
            onDismiss = { onEvent(DubbingStudioUiEvent.OpenSheetTab(null)) },
            onToggleFavoriteVoice = { onEvent(DubbingStudioUiEvent.ToggleFavoriteVoice(it)) },
            onSelectDefaultVoice = { packId, engineKind, speakerId, voiceKey ->
                onEvent(DubbingStudioUiEvent.SelectDefaultVoice(packId, engineKind, speakerId, voiceKey))
            },
            onCloneNanoVoice = { audioFilePath, name, gender, selectAsDefault ->
                onEvent(DubbingStudioUiEvent.CloneNanoVoice(audioFilePath, name, gender, selectAsDefault))
            },
            onRenameNanoClonedVoice = { voiceId, newName ->
                onEvent(DubbingStudioUiEvent.RenameNanoClonedVoice(voiceId, newName))
            },
            onDeleteNanoClonedVoice = { voiceId ->
                onEvent(DubbingStudioUiEvent.DeleteNanoClonedVoice(voiceId))
            },
            onUpdateVoiceTuning = { onEvent(DubbingStudioUiEvent.UpdateVoiceTuning(it)) },
            onPreviewVoice = { voice, sampleText, tuning ->
                onEvent(DubbingStudioUiEvent.PreviewVoiceTts(voice, sampleText, tuning))
            },
            onPreviewPronunciation = { entry, tuning ->
                onEvent(DubbingStudioUiEvent.PreviewPronunciationTts(entry, tuning))
            },
            onSaveSpeakerProfile = { onEvent(DubbingStudioUiEvent.SaveSpeakerProfile(it)) },
            onSavePronunciationDict = { onEvent(DubbingStudioUiEvent.SavePronunciationDict(it)) },
            onImportDictionaryJson = { rawJson, merge ->
                onEvent(DubbingStudioUiEvent.ImportDictionaryJson(rawJson, merge))
            },
            onManageModels = onOpenModelsManager,
            onShowMessage = { resId ->
                uiScope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(context.getString(resId))
                }
            },
        )
    }

    if (state.isSubtitlesExportOpen) {
        SubtitlesExportSheet(
            audioConfig = project.audioConfig,
            isSubtitleLaneVisible = state.isSubtitleLaneVisible,
            hasOutputVideo = !project.outputVideoPath.isNullOrBlank() &&
                File(project.outputVideoPath!!).exists(),
            hasSegments = project.segments.isNotEmpty(),
            onToggleSubtitleLane = {
                onUserToggledSubtitleLane()
                onEvent(DubbingStudioUiEvent.ToggleSubtitleLane)
            },
            onUpdateAudioConfig = { cfg ->
                onEvent(DubbingStudioUiEvent.UpdateAudioConfig(cfg, closeSheet = false))
            },
            onSaveGallery = { onEvent(DubbingStudioUiEvent.ExportToGallery) },
            onExportSrtOnly = { onEvent(DubbingStudioUiEvent.ExportSrtToDevice()) },
            onExportSourceSrt = { onEvent(DubbingStudioUiEvent.ExportSourceSrtToDevice) },
            onImportSrt = onOpenSrtPicker,
            onShareVideo = { onEvent(DubbingStudioUiEvent.ShareOutputVideo) },
            onShareSrt = { onEvent(DubbingStudioUiEvent.ShareSrtSubtitle) },
            onDismiss = { onEvent(DubbingStudioUiEvent.OpenSheetTab(null)) },
            exportConfig = project.exportConfig,
            showHevcOption = showHevcOption,
            onUpdateExportConfig = { onEvent(DubbingStudioUiEvent.UpdateExportConfig(it)) },
            onApplyPlatformPreset = { onEvent(DubbingStudioUiEvent.ApplyExportPlatformPreset(it)) },
            onExportAudioOnly = { onEvent(DubbingStudioUiEvent.ExportEditedAudioOnly) },
            onOpenExportScreen = { onEvent(DubbingStudioUiEvent.OpenExportScreen) },
        )
    }

    if (showRetranslateDialog && state.isMultiSelectMode) {
        RetranslateSelectedDialog(
            selectedCount = state.selectedSegmentIdsForRetranslate.size,
            activeProvider = state.activeTranslationProvider,
            hasGeminiApiKey = state.hasGeminiApiKey,
            onDismiss = { onShowRetranslateDialogChange(false) },
            onConfirm = { providerOverride, customNote ->
                onShowRetranslateDialogChange(false)
                onLaunchWithNotificationPrompt(
                    DubbingStudioUiEvent.RetranslateSelectedSegments(
                        providerOverride = providerOverride,
                        customInstruction = customNote,
                    )
                )
            },
        )
    }

    if (state.isExportScreenOpen) {
        NexoVideoExportScreen(
            project = project,
            clips = state.displayVideoClips,
            thumbnails = state.thumbnails,
            sourceThumbnails = state.sourceThumbnails,
            showHevcOption = showHevcOption,
            isExportingEditedVideo = state.isExportingEditedVideo,
            progress = state.progress,
            exportCompletedSuccess = state.exportCompletedSuccess,
            exportedGalleryUri = state.exportedGalleryUri,
            onApplyPlatformPreset = { onEvent(DubbingStudioUiEvent.ApplyExportPlatformPreset(it)) },
            onUpdateExportConfig = { onEvent(DubbingStudioUiEvent.UpdateExportConfig(it)) },
            onStartExport = { onEvent(DubbingStudioUiEvent.ExportEditedVideo) },
            onExportAudioOnly = { onEvent(DubbingStudioUiEvent.ExportEditedAudioOnly) },
            onMinimize = {
                onEvent(DubbingStudioUiEvent.CloseExportScreen)
                if (!state.isProgressMinimized) {
                    onEvent(DubbingStudioUiEvent.ToggleProgressMinimized)
                }
            },
            onCancel = { onEvent(DubbingStudioUiEvent.CancelPipeline) },
            onShareVideo = { onEvent(DubbingStudioUiEvent.ShareOutputVideo) },
            onSaveGallery = { onEvent(DubbingStudioUiEvent.ExportToGallery) },
            onShareSrt = { onEvent(DubbingStudioUiEvent.ShareSrtSubtitle) },
            onClose = { onEvent(DubbingStudioUiEvent.CloseExportScreen) },
        )
    }

    state.pendingExportWarning?.let { report ->
        ExportCapabilityWarningDialog(
            report = report,
            onConfirm = { onEvent(DubbingStudioUiEvent.ConfirmExportWithWarnings) },
            onDismiss = { onEvent(DubbingStudioUiEvent.DismissExportWarning) },
        )
    }
}

@Composable
private fun ExportCapabilityWarningDialog(
    report: ExportCapabilityReport,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val engineLabel = if (report.engine == EditEngineKind.NATIVE) {
        stringResource(R.string.dubbing_export_warn_engine_native)
    } else {
        stringResource(R.string.dubbing_export_warn_engine_media3)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("export_warning_dialog"),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        icon = {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                text = stringResource(R.string.dubbing_export_warn_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = engineLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                )
                report.warnings.forEach { warn ->
                    Text(
                        text = "• ${warn.detail}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            NexoPrimaryFillButton(
                onClick = onConfirm,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("export_warning_continue"),
            ) {
                Text(stringResource(R.string.dubbing_export_warn_continue))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("export_warning_cancel"),
            ) {
                Text(stringResource(R.string.dubbing_export_warn_cancel))
            }
        },
    )
}

@Composable
internal fun SubtitlePauseActionStrip(
    hasOriginal: Boolean,
    hasImported: Boolean,
    isBusy: Boolean,
    onExportSourceSrt: () -> Unit,
    onImportSrt: () -> Unit,
    onContinue: () -> Unit,
) {
    val palette = NexoTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("subtitle_pause_action_strip"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = if (hasOriginal && hasImported) {
                stringResource(R.string.dubbing_sub_priority_hint)
            } else {
                stringResource(R.string.dubbing_sub_pause_hint)
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (hasOriginal && hasImported) palette.fits else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        NexoTonalButton(
            onClick = onExportSourceSrt,
            enabled = !isBusy && hasOriginal,
            shape = NexoShapes.Control,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier
                .height(36.dp)
                .testTag("studio_export_source_srt_button"),
        ) {
            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(stringResource(R.string.dubbing_sub_export_source_short), maxLines = 1)
        }
        NexoTonalButton(
            onClick = onImportSrt,
            enabled = !isBusy,
            shape = NexoShapes.Control,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier
                .height(36.dp)
                .testTag("studio_import_srt_button"),
        ) {
            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(stringResource(R.string.dubbing_sub_import_short), maxLines = 1)
        }
        NexoPrimaryFillButton(
            onClick = onContinue,
            enabled = !isBusy && (hasOriginal || hasImported),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            modifier = Modifier
                .height(36.dp)
                .testTag("studio_continue_banner_button"),
        ) {
            Text(stringResource(R.string.dubbing_sub_continue_cta), maxLines = 1)
        }
    }
}
