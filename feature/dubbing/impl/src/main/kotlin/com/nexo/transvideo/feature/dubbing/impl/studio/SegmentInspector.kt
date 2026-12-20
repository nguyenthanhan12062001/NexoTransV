package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.DurationFitStatus
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.ui.components.FitMeter
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoChip
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.core.ui.theme.computeFitPercent
import com.nexo.transvideo.core.ui.theme.computeFitRatio
import com.nexo.transvideo.core.ui.theme.resolveSegmentVisualStyle
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioUiState
import com.nexo.transvideo.feature.dubbing.impl.InspectorTab
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.formatTimeTenths

@Composable
internal fun SegmentInspector(
    state: DubbingStudioUiState,
    project: DubbingProject,
    compact: Boolean,
    onAnalyze: () -> Unit,
    onToggleAutoTranslate: (Boolean) -> Unit = {},
    onSelectSegment: (DubSegment) -> Unit,
    onOpenEditSheet: (DubSegment) -> Unit,
    onSaveInlineEdit: (DubSegment, String) -> Unit,
    onUpdateSpeaker: (DubSegment, String) -> Unit,
    onSetSegmentSpeed: (DubSegment, Float?) -> Unit,
    onAudition: (DubSegment) -> Unit,
    onMergeWithNext: (DubSegment) -> Unit,
    onToggleMute: (DubSegment) -> Unit,
    modifier: Modifier = Modifier,
    onToggleMultiSelect: (DubSegment) -> Unit = {},
    onSelectReviewForRetranslate: () -> Unit = {},
    onSelectAllForRetranslate: () -> Unit = {},
    onClearMultiSelect: () -> Unit = {},
    onRequestRetranslateSelected: () -> Unit = {},
    fillWidth: Boolean = false,
) {
    NexoCard(
        contentPadding = PaddingValues(10.dp),
        modifier = if (fillWidth) {
            modifier.fillMaxWidth()
        } else {
            modifier
                .width(292.dp)
                .fillMaxHeight()
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (state.isMultiSelectMode && project.segments.isNotEmpty()) {
                MultiSelectActionBar(
                    selectedCount = state.selectedSegmentIdsForRetranslate.size,
                    reviewCount = project.segments.count { it.needsReview },
                    isBusy = state.progress != null,
                    onSelectReview = onSelectReviewForRetranslate,
                    onSelectAll = onSelectAllForRetranslate,
                    onClear = onClearMultiSelect,
                    onRetranslate = onRequestRetranslateSelected,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                when {
                    project.segments.isEmpty() -> {
                        EmptyInspectorState(
                            lastError = project.lastError,
                            isBusy = state.progress != null,
                            autoTranslateAfterExtract = project.audioConfig.autoTranslateAfterExtract,
                            onToggleAutoTranslate = onToggleAutoTranslate,
                            onAnalyze = onAnalyze,
                        )
                    }
                    state.inspectorTab == InspectorTab.ALL_SEGMENTS -> {
                        AllSegmentsList(
                            segments = project.segments,
                            selectedSegmentId = state.selectedSegmentId,
                            selectedSegmentIdsForRetranslate = state.selectedSegmentIdsForRetranslate,
                            playheadMs = state.playheadMs,
                            onSelectSegment = onSelectSegment,
                            onToggleMultiSelect = onToggleMultiSelect,
                        )
                    }
                    else -> {
                        val active = state.activePlayheadSegment ?: project.segments.first()
                        val segIdx = project.segments.indexOfFirst { it.id == active.id }
                        val canMerge = segIdx in 0 until project.segments.lastIndex
                        key(active.id) {
                            SelectedSegmentDetail(
                                segment = active,
                                project = project,
                                nanoClonedVoices = state.nanoClonedVoices,
                                compact = compact,
                                canMergeWithNext = canMerge,
                                isAuditioning = state.isAuditioning,
                                onOpenEditSheet = { onOpenEditSheet(active) },
                                onSaveInlineEdit = { newText -> onSaveInlineEdit(active, newText) },
                                onUpdateSpeaker = { label -> onUpdateSpeaker(active, label) },
                                onSetSpeed = { speed -> onSetSegmentSpeed(active, speed) },
                                onAudition = { onAudition(active) },
                                onMergeWithNext = { onMergeWithNext(active) },
                                onToggleMute = { onToggleMute(active) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MultiSelectActionBar(
    selectedCount: Int,
    reviewCount: Int,
    isBusy: Boolean,
    onSelectReview: () -> Unit,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onRetranslate: () -> Unit,
) {
    Surface(
        shape = NexoShapes.Control,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("inspector_multiselect_bar"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.dubbing_select_count_label, selectedCount),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.testTag("inspector_multiselect_count"),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (reviewCount > 0) {
                        TextButton(
                            onClick = onSelectReview,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.testTag("inspector_multiselect_review_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.dubbing_select_review_short),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    TextButton(
                        onClick = onSelectAll,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.testTag("inspector_multiselect_all_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.dubbing_select_all_short),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    IconButton(
                        onClick = onClear,
                        modifier = Modifier.testTag("inspector_multiselect_clear_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.dubbing_select_clear_cd),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            NexoPrimaryFillButton(
                onClick = onRetranslate,
                enabled = !isBusy && selectedCount > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("inspector_retranslate_selected_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.Translate,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.dubbing_select_retranslate_cta, selectedCount))
            }
        }
    }
}

@Composable
private fun EmptyInspectorState(
    lastError: String?,
    isBusy: Boolean,
    autoTranslateAfterExtract: Boolean,
    onToggleAutoTranslate: (Boolean) -> Unit,
    onAnalyze: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!lastError.isNullOrBlank()) {
            Text(
                text = lastError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Text(
                text = stringResource(R.string.dubbing_inspector_empty_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.dubbing_auto_translate_toggle),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Switch(
                checked = autoTranslateAfterExtract,
                onCheckedChange = onToggleAutoTranslate,
                enabled = !isBusy,
                modifier = Modifier.testTag("inspector_auto_translate_switch"),
            )
        }
        NexoPrimaryFillButton(
            onClick = onAnalyze,
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.dubbing_analyze))
        }
    }
}

@Composable
private fun SelectedSegmentDetail(
    segment: DubSegment,
    project: DubbingProject,
    nanoClonedVoices: List<com.nexo.transvideo.core.model.ClonedNanoVoiceInfo>,
    compact: Boolean,
    canMergeWithNext: Boolean,
    isAuditioning: Boolean,
    onOpenEditSheet: () -> Unit,
    onSaveInlineEdit: (String) -> Unit,
    onUpdateSpeaker: (String) -> Unit,
    onSetSpeed: (Float?) -> Unit,
    onAudition: () -> Unit,
    onMergeWithNext: () -> Unit,
    onToggleMute: () -> Unit,
) {
    val palette = NexoTheme.colors
    val visual = resolveSegmentVisualStyle(segment, palette)
    val focusManager = LocalFocusManager.current

    var draftText by remember(segment.id) { mutableStateOf(segment.translatedText) }
    var isFocused by remember(segment.id) { mutableStateOf(false) }
    var speakerMenuOpen by remember { mutableStateOf(false) }
    var speedExpanded by remember(segment.id) { mutableStateOf(false) }
    val safeMaxSpeed = project.audioConfig.maxSpeedCap.coerceIn(1.0f, 1.55f)
    var sliderSpeed by remember(segment.id, segment.speedOverride, safeMaxSpeed) {
        mutableFloatStateOf((segment.speedOverride ?: 1.0f).coerceIn(0.8f, safeMaxSpeed))
    }

    val commitTracker = remember(segment.id) { InlineCommitTracker(segment.translatedText.trim()) }
    val latestDraft by rememberUpdatedState(draftText)
    val latestOnSave by rememberUpdatedState(onSaveInlineEdit)

    fun commitInlineEdit(candidate: String = latestDraft) {
        val trimmed = candidate.trim()
        if (trimmed != commitTracker.lastCommitted) {
            commitTracker.lastCommitted = trimmed
            latestOnSave(trimmed)
        }
    }

    LaunchedEffect(segment.id, segment.translatedText) {
        commitTracker.lastCommitted = segment.translatedText.trim()
        if (!isFocused) {
            draftText = segment.translatedText
        }
    }

    DisposableEffect(segment.id) {
        onDispose {
            commitInlineEdit()
        }
    }

    val speakerOptions = remember(project.segments, project.speakerProfiles, segment.speakerLabel) {
        (project.segments.map { it.speakerLabel } +
            project.speakerProfiles.map { it.speakerLabel } +
            listOf(segment.speakerLabel, "SPK_0", "SPK_1"))
            .distinct()
            .sorted()
    }
    val activeProfile = remember(project.speakerProfiles, segment.speakerLabel) {
        project.speakerProfiles.firstOrNull { it.speakerLabel == segment.speakerLabel }
    }
    val speakerDisplay = activeProfile?.displayName?.takeIf { it.isNotBlank() && it != segment.speakerLabel }
        ?: run {
            val num = segment.speakerLabel.substringAfterLast('_').toIntOrNull()
            if (num != null) stringResource(R.string.dubbing_inspector_speaker_default, num + 1)
            else segment.speakerLabel
        }
    val effectiveEngine = activeProfile?.ttsEngineKind ?: project.audioConfig.ttsEngineKind
    val effectivePackId = activeProfile?.ttsPackId ?: project.audioConfig.ttsPackId
    val effectiveVoiceId = activeProfile?.speakerId ?: project.audioConfig.speakerId
    val effectiveVoiceKey = activeProfile?.voiceKey ?: project.audioConfig.voiceKey
    val voiceLabel = remember(effectiveEngine, effectivePackId, effectiveVoiceId, effectiveVoiceKey, nanoClonedVoices) {
        TtsVoiceCatalog.resolveDisplayLabel(
            engineKind = effectiveEngine,
            packId = effectivePackId,
            speakerId = effectiveVoiceId,
            voiceKey = effectiveVoiceKey,
            clonedNanoVoices = nanoClonedVoices,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
        ) {
            // Header row: line title + status chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        R.string.dubbing_inspector_seg_header,
                        segment.index + 1,
                        formatTimeTenths(segment.startMs),
                        formatTimeTenths(segment.endMs),
                    ),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                NexoChip(
                    text = stringResource(segment.fitChipLabelRes()),
                    colors = visual.chipColors,
                )
            }

            // Source line
            if (!compact) {
                Text(
                    text = segment.sourceText,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Inline editable translation box + expand button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(NexoShapes.Control)
                    .background(MaterialTheme.colorScheme.background)
                    .border(
                        width = if (isFocused) 1.5.dp else 1.dp,
                        color = if (isFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        shape = NexoShapes.Control,
                    )
                    .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = draftText,
                    onValueChange = { incoming ->
                        if (incoming.contains('\n') || incoming.contains('\r')) {
                            val sanitized = incoming
                                .replace("\r\n", " ")
                                .replace('\n', ' ')
                                .replace('\r', ' ')
                            val isSingleEnter = incoming.length <= draftText.length + 2 &&
                                incoming.count { it == '\n' || it == '\r' } <= 2
                            val nextText = if (isSingleEnter) sanitized.trimEnd() else sanitized
                            draftText = nextText
                            if (isSingleEnter) {
                                commitInlineEdit(nextText)
                                focusManager.clearFocus()
                            }
                        } else {
                            draftText = incoming
                        }
                    },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    maxLines = 2,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            commitInlineEdit()
                            focusManager.clearFocus()
                        }
                    ),
                    decorationBox = { inner ->
                        Box(modifier = Modifier.fillMaxWidth()) {
                            if (draftText.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.dubbing_inspector_translation_hint),
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            inner()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .onPreviewKeyEvent { keyEvent ->
                            if ((keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter) &&
                                !keyEvent.isShiftPressed
                            ) {
                                if (keyEvent.type == KeyEventType.KeyDown) {
                                    commitInlineEdit()
                                    focusManager.clearFocus()
                                }
                                true
                            } else {
                                false
                            }
                        }
                        .onFocusChanged { focus ->
                            val wasFocused = isFocused
                            isFocused = focus.isFocused
                            if (wasFocused && !focus.isFocused) {
                                commitInlineEdit()
                            }
                        }
                        .testTag("inspector_inline_text_field"),
                )
                IconButton(
                    onClick = {
                        commitInlineEdit()
                        focusManager.clearFocus()
                        onOpenEditSheet()
                    },
                    modifier = Modifier.testTag("inspector_edit_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.OpenInFull,
                        contentDescription = stringResource(R.string.dubbing_inspector_expand_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // FitMeter bar
            FitMeter(
                ratio = computeFitRatio(segment),
                fillColor = visual.clipColor,
                label = stringResource(R.string.dubbing_inspector_fit_label),
                percentText = "${computeFitPercent(segment)}%",
            )

            // Quality warning line
            if (segment.needsReview || !segment.qualityNote.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.WarningAmber,
                        contentDescription = stringResource(R.string.dubbing_inspector_review_short),
                        tint = palette.tightChip.content,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = segment.qualityNote?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.dubbing_inspector_review_short),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = palette.tightChip.content,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Speaker + Voice chips
            if (!compact) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        Surface(
                            shape = NexoShapes.Pill,
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(NexoShapes.Pill)
                                .clickable { speakerMenuOpen = true }
                                .testTag("inspector_speaker_chip"),
                        ) {
                            Text(
                                text = speakerDisplay,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = speakerMenuOpen,
                            onDismissRequest = { speakerMenuOpen = false },
                        ) {
                            speakerOptions.forEach { label ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        speakerMenuOpen = false
                                        onUpdateSpeaker(label)
                                    },
                                )
                            }
                        }
                    }

                    NexoChip(
                        text = voiceLabel,
                        colors = palette.mutedChip,
                    )
                }
            }

            // Inline expandable speed override
            AnimatedVisibility(visible = speedExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(NexoShapes.Control)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.dubbing_speed_value, sliderSpeed),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        TextButton(
                            onClick = {
                                sliderSpeed = 1.0f
                                onSetSpeed(null)
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("segment_speed_auto_button"),
                        ) {
                            Text(stringResource(R.string.dubbing_speed_auto), fontSize = 11.sp)
                        }
                    }
                    Slider(
                        value = sliderSpeed,
                        onValueChange = { sliderSpeed = it },
                        valueRange = 0.8f..safeMaxSpeed,
                        onValueChangeFinished = { onSetSpeed(sliderSpeed) },
                        modifier = Modifier.testTag("segment_speed_slider"),
                    )
                }
            }
        }

        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier.padding(top = 4.dp),
        )

        // Compact icon action bar (48dp min touch targets, low visual footprint)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onAudition,
                    enabled = !isAuditioning && segment.translatedText.isNotBlank(),
                    modifier = Modifier.testTag("inspector_audition_button"),
                ) {
                    if (isAuditioning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = stringResource(R.string.dubbing_dialog_audition),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (canMergeWithNext) {
                    IconButton(
                        onClick = onMergeWithNext,
                        modifier = Modifier.testTag("inspector_merge_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.MergeType,
                            contentDescription = stringResource(R.string.dubbing_dialog_merge),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onToggleMute,
                    modifier = Modifier.testTag("inspector_mute_button"),
                ) {
                    Icon(
                        imageVector = if (segment.isMuted) Icons.AutoMirrored.Filled.VolumeOff
                        else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = stringResource(
                            if (segment.isMuted) R.string.dubbing_inspector_unmute
                            else R.string.dubbing_inspector_mute
                        ),
                        tint = if (segment.isMuted) palette.muted else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }

            // Compact inline speed toggle button
            Surface(
                shape = NexoShapes.Pill,
                color = if (speedExpanded || segment.speedOverride != null) palette.activeChip.container
                else MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(NexoShapes.Pill)
                    .clickable { speedExpanded = !speedExpanded }
                    .testTag("studio_speed_tool_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = null,
                        tint = if (speedExpanded || segment.speedOverride != null) palette.activeChip.content
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = segment.speedOverride?.let { String.format(java.util.Locale.US, "%.2f×", it) }
                            ?: stringResource(R.string.dubbing_speed_auto),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = if (speedExpanded || segment.speedOverride != null) palette.activeChip.content
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AllSegmentsList(
    segments: List<DubSegment>,
    selectedSegmentId: String?,
    selectedSegmentIdsForRetranslate: Set<String>,
    playheadMs: Long,
    onSelectSegment: (DubSegment) -> Unit,
    onToggleMultiSelect: (DubSegment) -> Unit,
) {
    val palette = NexoTheme.colors
    val haptic = LocalHapticFeedback.current
    var reviewOnly by remember { mutableStateOf(false) }
    val reviewCount = remember(segments) { segments.count { it.needsReview } }
    val displayed = remember(segments, reviewOnly) {
        if (reviewOnly) segments.filter { it.needsReview } else segments
    }
    val inMultiSelectMode = selectedSegmentIdsForRetranslate.isNotEmpty()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = !reviewOnly,
                onClick = { reviewOnly = false },
                label = {
                    Text(
                        stringResource(R.string.dubbing_filter_all, segments.size),
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
                modifier = Modifier.testTag("inspector_filter_all"),
            )
            FilterChip(
                selected = reviewOnly,
                onClick = { reviewOnly = true },
                label = {
                    Text(
                        stringResource(R.string.dubbing_filter_review, reviewCount),
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
                modifier = Modifier.testTag("inspector_filter_review"),
            )
        }

        if (!inMultiSelectMode && segments.isNotEmpty()) {
            Text(
                text = stringResource(R.string.dubbing_select_longpress_hint),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("inspector_all_list"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(displayed, key = { it.id }) { seg ->
                val visual = resolveSegmentVisualStyle(seg, palette)
                val isActive = seg.id == selectedSegmentId || playheadMs in seg.startMs..seg.endMs
                val isMultiSelected = seg.id in selectedSegmentIdsForRetranslate
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            when {
                                isMultiSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                isActive -> MaterialTheme.colorScheme.surfaceContainerHigh
                                else -> MaterialTheme.colorScheme.surfaceContainer
                            }
                        )
                        .then(
                            if (isMultiSelected) {
                                Modifier.border(
                                    width = 1.5.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = RoundedCornerShape(8.dp),
                                )
                            } else {
                                Modifier
                            }
                        )
                        .combinedClickable(
                            onClick = {
                                if (inMultiSelectMode) {
                                    onToggleMultiSelect(seg)
                                } else {
                                    onSelectSegment(seg)
                                }
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onToggleMultiSelect(seg)
                            },
                        )
                        .padding(horizontal = 8.dp)
                        .testTag("inspector_segment_row_${seg.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (inMultiSelectMode) {
                        Icon(
                            imageVector = if (isMultiSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (isMultiSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(visual.clipColor),
                        )
                    }
                    Text(
                        text = "#${seg.index + 1}",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = seg.translatedText.ifBlank { seg.sourceText },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (seg.needsReview) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(palette.tight),
                        )
                    }
                    Text(
                        text = String.format(java.util.Locale.US, "%.1fs", seg.durationMs / 1000f),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private class InlineCommitTracker(var lastCommitted: String)

private fun DubSegment.fitChipLabelRes(): Int = when {
    isMuted -> R.string.dubbing_fit_chip_muted
    fitStatus == DurationFitStatus.FITS -> R.string.dubbing_fit_chip_fits
    fitStatus == DurationFitStatus.TIGHT -> R.string.dubbing_fit_chip_tight
    else -> R.string.dubbing_fit_chip_overflow
}
