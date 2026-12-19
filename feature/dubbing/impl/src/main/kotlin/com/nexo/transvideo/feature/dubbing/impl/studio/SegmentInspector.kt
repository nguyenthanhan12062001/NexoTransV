package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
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
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.ui.components.FitMeter
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoChip
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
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
    onSelectSegment: (DubSegment) -> Unit,
    onOpenEditSheet: (DubSegment) -> Unit,
    onSaveInlineEdit: (DubSegment, String) -> Unit,
    onUpdateSpeaker: (DubSegment, String) -> Unit,
    onSetSegmentSpeed: (DubSegment, Float?) -> Unit,
    onAudition: (DubSegment) -> Unit,
    onMergeWithNext: (DubSegment) -> Unit,
    onToggleMute: (DubSegment) -> Unit,
    modifier: Modifier = Modifier,
) {
    NexoCard(
        contentPadding = PaddingValues(10.dp),
        modifier = modifier
            .width(292.dp)
            .fillMaxHeight(),
    ) {
        when {
            project.segments.isEmpty() -> {
                EmptyInspectorState(
                    lastError = project.lastError,
                    isBusy = state.progress != null,
                    onAnalyze = onAnalyze,
                )
            }
            state.isSpeedPanelOpen -> {
                SpeedInspectorPanel(
                    segment = state.activePlayheadSegment,
                    maxSpeedCap = project.audioConfig.maxSpeedCap,
                    onSetSpeed = onSetSegmentSpeed,
                )
            }
            state.inspectorTab == InspectorTab.ALL_SEGMENTS -> {
                AllSegmentsList(
                    segments = project.segments,
                    selectedSegmentId = state.selectedSegmentId,
                    playheadMs = state.playheadMs,
                    onSelectSegment = onSelectSegment,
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
                        compact = compact,
                        canMergeWithNext = canMerge,
                        isAuditioning = state.isAuditioning,
                        onOpenEditSheet = { onOpenEditSheet(active) },
                        onSaveInlineEdit = { newText -> onSaveInlineEdit(active, newText) },
                        onUpdateSpeaker = { label -> onUpdateSpeaker(active, label) },
                        onAudition = { onAudition(active) },
                        onMergeWithNext = { onMergeWithNext(active) },
                        onToggleMute = { onToggleMute(active) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyInspectorState(
    lastError: String?,
    isBusy: Boolean,
    onAnalyze: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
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
    compact: Boolean,
    canMergeWithNext: Boolean,
    isAuditioning: Boolean,
    onOpenEditSheet: () -> Unit,
    onSaveInlineEdit: (String) -> Unit,
    onUpdateSpeaker: (String) -> Unit,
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
    val effectiveVoiceId = activeProfile?.speakerId ?: project.audioConfig.speakerId
    val voiceLabel = stringResource(
        if (effectiveEngine == TtsEngineKind.VIENEU_TURBO) R.string.dubbing_inspector_voice_vieneu
        else R.string.dubbing_inspector_voice_piper,
        effectiveVoiceId,
    )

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
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 7.dp),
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

            // Inline editable translation box + expand button to full edit sheet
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
        }

        // Bottom 3 equal 48dp action buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            NexoPrimaryFillButton(
                onClick = onAudition,
                loading = isAuditioning,
                enabled = !isAuditioning && segment.translatedText.isNotBlank(),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("inspector_audition_button"),
            ) {
                Text(
                    text = stringResource(R.string.dubbing_dialog_audition),
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (canMergeWithNext) {
                NexoTonalButton(
                    onClick = onMergeWithNext,
                    shape = NexoShapes.Control,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("inspector_merge_button"),
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_dialog_merge),
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            NexoTonalButton(
                onClick = onToggleMute,
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("inspector_mute_button"),
            ) {
                Text(
                    text = stringResource(
                        if (segment.isMuted) R.string.dubbing_inspector_unmute
                        else R.string.dubbing_inspector_mute
                    ),
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SpeedInspectorPanel(
    segment: DubSegment?,
    maxSpeedCap: Float,
    onSetSpeed: (DubSegment, Float?) -> Unit,
) {
    if (segment == null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.dubbing_speed_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val safeMax = maxSpeedCap.coerceIn(1.0f, 1.55f)
    var sliderVal by remember(segment.id, segment.speedOverride, safeMax) {
        mutableFloatStateOf((segment.speedOverride ?: 1.0f).coerceIn(0.8f, safeMax))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.dubbing_speed_title, segment.index + 1),
            style = MaterialTheme.typography.titleSmall.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.dubbing_speed_value, sliderVal),
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
            color = MaterialTheme.colorScheme.primary,
        )
        Slider(
            value = sliderVal,
            onValueChange = { sliderVal = it },
            valueRange = 0.8f..safeMax,
            onValueChangeFinished = { onSetSpeed(segment, sliderVal) },
            modifier = Modifier.testTag("segment_speed_slider"),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NexoTonalButton(
                onClick = {
                    sliderVal = 1.0f
                    onSetSpeed(segment, null)
                },
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .weight(1f)
                    .testTag("segment_speed_auto_button"),
            ) {
                Text(stringResource(R.string.dubbing_speed_auto), fontSize = 12.sp)
            }
            NexoPrimaryFillButton(
                onClick = { onSetSpeed(segment, sliderVal) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("segment_speed_apply_button"),
            ) {
                Text(stringResource(R.string.dubbing_apply), fontSize = 12.sp)
            }
        }
        Text(
            text = stringResource(R.string.dubbing_speed_note),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AllSegmentsList(
    segments: List<DubSegment>,
    selectedSegmentId: String?,
    playheadMs: Long,
    onSelectSegment: (DubSegment) -> Unit,
) {
    val palette = NexoTheme.colors
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .testTag("inspector_all_list"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(segments, key = { it.id }) { seg ->
            val visual = resolveSegmentVisualStyle(seg, palette)
            val isActive = seg.id == selectedSegmentId || playheadMs in seg.startMs..seg.endMs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (isActive) MaterialTheme.colorScheme.surfaceContainerHigh
                        else MaterialTheme.colorScheme.surfaceContainer
                    )
                    .clickable { onSelectSegment(seg) }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(visual.clipColor),
                )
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

private class InlineCommitTracker(var lastCommitted: String)

private fun DubSegment.fitChipLabelRes(): Int = when {
    isMuted -> R.string.dubbing_fit_chip_muted
    fitStatus == DurationFitStatus.FITS -> R.string.dubbing_fit_chip_fits
    fitStatus == DurationFitStatus.TIGHT -> R.string.dubbing_fit_chip_tight
    else -> R.string.dubbing_fit_chip_overflow
}
