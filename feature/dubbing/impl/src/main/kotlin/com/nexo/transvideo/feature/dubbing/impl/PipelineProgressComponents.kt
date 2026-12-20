package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProgressLogItem
import com.nexo.transvideo.core.ui.components.NexoChip
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.components.NexoProgressBar
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun ProcessingOverlay(
    progress: PipelineProgress,
    onMinimize: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var nowMs by remember(progress.startedAtEpochMs) {
        mutableLongStateOf(
            if (progress.startedAtEpochMs > 0L) maxOf(System.currentTimeMillis(), progress.startedAtEpochMs) else 0L
        )
    }
    LaunchedEffect(progress.startedAtEpochMs) {
        if (progress.startedAtEpochMs <= 0L) return@LaunchedEffect
        while (true) {
            nowMs = maxOf(System.currentTimeMillis(), progress.startedAtEpochMs)
            delay(1_000L)
        }
    }

    val animatedFraction by animateFloatAsState(
        targetValue = progress.fraction.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 260),
        label = "pipeline_progress_fraction",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .testTag("processing_overlay"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 820.dp)
                .heightIn(max = 460.dp)
                .padding(12.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shadowElevation = 12.dp,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OverlayHeaderRow(
                    progress = progress,
                    animatedFraction = animatedFraction,
                )

                PipelinePhaseStepper(
                    phase = progress.phase,
                    fraction = animatedFraction,
                    completedItems = progress.completedItems,
                )

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                ) {
                    val isWide = maxWidth >= 560.dp
                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ProgressStatusColumn(
                                progress = progress,
                                animatedFraction = animatedFraction,
                                nowMs = nowMs,
                                modifier = Modifier.weight(0.48f),
                            )
                            LiveFeedColumn(
                                recentLogs = progress.recentLogs,
                                modifier = Modifier
                                    .weight(0.52f)
                                    .heightIn(min = 140.dp, max = 220.dp),
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ProgressStatusColumn(
                                progress = progress,
                                animatedFraction = animatedFraction,
                                nowMs = nowMs,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            LiveFeedColumn(
                                recentLogs = progress.recentLogs,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 110.dp, max = 170.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NexoTonalButton(
                        onClick = onMinimize,
                        shape = NexoShapes.Control,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.testTag("minimize_processing_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.dubbing_progress_minimize_cd),
                            modifier = Modifier.size(18.dp),
                        )
                        Text(stringResource(R.string.dubbing_progress_minimize))
                    }
                    Spacer(Modifier.width(10.dp))
                    NexoTonalButton(
                        onClick = onCancel,
                        shape = NexoShapes.Control,
                        containerColor = NexoTheme.colors.overflowChip.container,
                        contentColor = NexoTheme.colors.overflowChip.content,
                        modifier = Modifier.testTag("cancel_pipeline_button"),
                    ) {
                        Text(stringResource(R.string.dubbing_cancel))
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayHeaderRow(
    progress: PipelineProgress,
    animatedFraction: Float,
) {
    val palette = NexoTheme.colors
    val titleRow: @Composable (Modifier) -> Unit = { titleModifier ->
        Row(
            modifier = titleModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            EqualizerBars(modifier = Modifier.size(width = 24.dp, height = 18.dp))
            Text(
                text = stringResource(progress.phase.toDubbingLabelRes()),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    val badgesRow: @Composable (Modifier) -> Unit = { badgeModifier ->
        Row(
            modifier = badgeModifier,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (progress.totalItems > 0) {
                NexoChip(
                    text = stringResource(
                        R.string.dubbing_progress_done_count,
                        progress.completedItems.coerceAtMost(progress.totalItems),
                        progress.totalItems,
                    ),
                    colors = palette.activeChip,
                )
            }
            if (progress.backendLabel.isNotBlank()) {
                NexoChip(
                    text = progress.backendLabel,
                    colors = palette.mutedChip,
                )
            }
            Text(
                text = "${(animatedFraction * 100).toInt()}%",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth < 460.dp) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                titleRow(Modifier.fillMaxWidth())
                badgesRow(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                titleRow(Modifier.weight(1f))
                badgesRow(Modifier)
            }
        }
    }
}

@Composable
private fun PipelinePhaseStepper(
    phase: PipelinePhase,
    fraction: Float,
    completedItems: Int,
) {
    val palette = NexoTheme.colors
    val isPhase2 = phase == PipelinePhase.TTS_SYNTHESIS ||
        phase == PipelinePhase.TIME_ALIGN ||
        phase == PipelinePhase.AUDIO_MIX_REMUX

    val steps = if (isPhase2) {
        listOf(
            R.string.dubbing_step_p2_prepare,
            R.string.dubbing_step_p2_tts,
            R.string.dubbing_step_p2_align,
            R.string.dubbing_step_p2_mux,
        )
    } else {
        listOf(
            R.string.dubbing_step_p1_extract,
            R.string.dubbing_step_p1_asr,
            R.string.dubbing_step_p1_translate,
            R.string.dubbing_step_p1_done,
        )
    }

    val activeIndex = when (phase) {
        PipelinePhase.EXTRACT_AUDIO, PipelinePhase.VOCAL_SEPARATION -> 0
        PipelinePhase.VAD_ASR -> 1
        PipelinePhase.TRANSLATE -> if (fraction >= 0.99f) 3 else 2
        PipelinePhase.TTS_SYNTHESIS -> if (completedItems == 0 && fraction < 0.05f) 0 else 1
        PipelinePhase.TIME_ALIGN -> 2
        PipelinePhase.AUDIO_MIX_REMUX -> 3
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        steps.forEachIndexed { idx, labelRes ->
            val isDone = idx < activeIndex
            val isActive = idx == activeIndex
            val chipColor = when {
                isDone -> palette.fitsChip.container
                isActive -> palette.activeChip.container
                else -> MaterialTheme.colorScheme.surfaceContainerHigh
            }
            val textColor = when {
                isDone -> palette.fitsChip.content
                isActive -> palette.activeChip.content
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                color = chipColor,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .background(
                                color = when {
                                    isDone -> palette.fits
                                    isActive -> palette.primaryFill
                                    else -> MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isDone) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = palette.clipText,
                                modifier = Modifier.size(12.dp),
                            )
                        } else {
                            Text(
                                text = "${idx + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (isActive) palette.onPrimaryFill
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProgressStatusColumn(
    progress: PipelineProgress,
    animatedFraction: Float,
    nowMs: Long,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NexoProgressBar(
            progress = animatedFraction,
            fillColor = MaterialTheme.colorScheme.primary,
            height = 6.dp,
        )

        Text(
            text = progress.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        if (progress.startedAtEpochMs > 0L && nowMs >= progress.startedAtEpochMs) {
            val elapsedMs = (nowMs - progress.startedAtEpochMs).coerceAtLeast(0L)
            val etaMs = if (animatedFraction in 0.05f..0.98f && elapsedMs >= 2_000L) {
                ((elapsedMs / animatedFraction) - elapsedMs).toLong().coerceIn(1_000L, 3_600_000L)
            } else null

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.dubbing_progress_elapsed, formatDurationMmSs(elapsedMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (etaMs != null) {
                    Text(
                        text = stringResource(R.string.dubbing_progress_eta, formatDurationMmSs(etaMs)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        if (progress.currentSourceSnippet.isNotBlank() || progress.currentTargetSnippet.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_progress_current_line),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (progress.currentSourceSnippet.isNotBlank()) {
                        Text(
                            text = progress.currentSourceSnippet,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (progress.currentTargetSnippet.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(14.dp),
                            )
                            Text(
                                text = progress.currentTargetSnippet,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveFeedColumn(
    recentLogs: List<ProgressLogItem>,
    modifier: Modifier = Modifier,
) {
    val palette = NexoTheme.colors
    val listState = rememberLazyListState()
    LaunchedEffect(recentLogs.size, recentLogs.firstOrNull()?.title, recentLogs.firstOrNull()?.badge) {
        if (recentLogs.isNotEmpty()) {
            listState.animateScrollToItem(0)
        }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dubbing_progress_live_feed),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (recentLogs.isNotEmpty()) {
                    Text(
                        text = "${recentLogs.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            if (recentLogs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_progress_waiting_feed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(recentLogs, key = { idx, item -> "${idx}_${item.title}" }) { _, item ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (item.isWarning) {
                                palette.overflowChip.container
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Top,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (item.isWarning) palette.overflowChip.content
                                        else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (item.detail.isNotBlank()) {
                                        Text(
                                            text = item.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (item.badge.isNotBlank()) {
                                    NexoChip(
                                        text = item.badge,
                                        colors = if (item.isWarning) palette.overflowChip else palette.fitsChip,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DockedProcessingBanner(
    progress: PipelineProgress,
    onExpand: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val animatedFraction by animateFloatAsState(
        targetValue = progress.fraction.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 240),
        label = "docked_progress_fraction",
    )
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("docked_processing_banner"),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 4.dp,
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EqualizerBars(modifier = Modifier.size(width = 18.dp, height = 14.dp))
                Text(
                    text = stringResource(progress.phase.toDubbingLabelRes()),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = "${(animatedFraction * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = progress.currentTargetSnippet.ifBlank {
                        progress.currentSourceSnippet.ifBlank { progress.message }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onExpand,
                    modifier = Modifier.testTag("expand_processing_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.dubbing_progress_expand_cd),
                    )
                }
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("cancel_pipeline_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.dubbing_cancel),
                    )
                }
            }
            NexoProgressBar(
                progress = animatedFraction,
                fillColor = MaterialTheme.colorScheme.primary,
                height = 3.dp,
            )
        }
    }
}

@Composable
fun CompletionSummaryBanner(
    summary: StudioCompletionSummary,
    onJumpToReview: () -> Unit,
    onPreviewNow: () -> Unit,
    onSaveGallery: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NexoTheme.colors
    Surface(
        modifier = modifier
            .widthIn(max = 480.dp)
            .testTag("completion_summary_banner"),
        shape = NexoShapes.Card,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 8.dp,
    ) {
        val hasWarning = summary is StudioCompletionSummary.Phase1Summary && summary.reviewCount > 0
        val hasPrimaryAction = when (summary) {
            is StudioCompletionSummary.Phase1Summary -> summary.firstReviewSegmentId != null
            is StudioCompletionSummary.Phase2Summary -> true
        }
        val infoIcon: @Composable () -> Unit = {
            Icon(
                imageVector = if (hasWarning) Icons.Default.Warning else Icons.Default.CheckCircle,
                contentDescription = null,
                tint = if (hasWarning) palette.tightChip.content else palette.fits,
                modifier = Modifier.size(20.dp),
            )
        }
        val infoColumn: @Composable (Modifier) -> Unit = { colModifier ->
            Column(modifier = colModifier) {
                Text(
                    text = stringResource(
                        when (summary) {
                            is StudioCompletionSummary.Phase1Summary -> R.string.dubbing_summary_phase1_title
                            is StudioCompletionSummary.Phase2Summary -> R.string.dubbing_summary_phase2_title
                        }
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when (summary) {
                        is StudioCompletionSummary.Phase1Summary -> stringResource(
                            R.string.dubbing_summary_phase1_stats,
                            summary.totalSegments,
                            summary.speakerCount,
                            summary.reviewCount,
                        )
                        is StudioCompletionSummary.Phase2Summary -> stringResource(
                            R.string.dubbing_summary_phase2_stats,
                            summary.activeCount,
                            summary.fitCount,
                            summary.tightOrOverflowCount,
                        )
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val primaryActions: @Composable () -> Unit = {
            when (summary) {
                is StudioCompletionSummary.Phase1Summary -> {
                    if (summary.firstReviewSegmentId != null) {
                        NexoTonalButton(
                            onClick = onJumpToReview,
                            shape = NexoShapes.Control,
                            containerColor = palette.tightChip.container,
                            contentColor = palette.tightChip.content,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("summary_jump_review_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.dubbing_summary_jump_review),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                is StudioCompletionSummary.Phase2Summary -> {
                    NexoPrimaryFillButton(
                        onClick = onPreviewNow,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("summary_preview_now_button"),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(
                            text = stringResource(R.string.dubbing_summary_preview_now),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    IconButton(
                        onClick = onSaveGallery,
                        modifier = Modifier.testTag("summary_save_gallery_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.SaveAlt,
                            contentDescription = stringResource(R.string.dubbing_summary_save_gallery),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        val dismissButton: @Composable () -> Unit = {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("summary_dismiss_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.dubbing_summary_dismiss_cd),
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        BoxWithConstraints {
            if (maxWidth < 460.dp && hasPrimaryAction) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        infoIcon()
                        infoColumn(Modifier.weight(1f))
                        dismissButton()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                    ) {
                        primaryActions()
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    infoIcon()
                    infoColumn(Modifier.weight(1f, fill = false))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        primaryActions()
                        dismissButton()
                    }
                }
            }
        }
    }
}

@Composable
fun QuotaExhaustedBanner(
    notice: TranslationQuotaNotice,
    onSwitchProvider: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NexoTheme.colors
    Surface(
        modifier = modifier
            .widthIn(max = 600.dp)
            .testTag("kilo_quota_notice_banner"),
        shape = NexoShapes.Card,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, palette.overflowChip.content.copy(alpha = 0.45f)),
        shadowElevation = 8.dp,
    ) {
        val warningIcon: @Composable () -> Unit = {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = palette.overflowChip.content,
                modifier = Modifier.size(22.dp),
            )
        }
        val textColumn: @Composable (Modifier) -> Unit = { colModifier ->
            Column(
                modifier = colModifier,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(
                        if (notice.isQuotaExhausted) {
                            R.string.dubbing_quota_banner_title
                        } else {
                            R.string.dubbing_rate_limit_banner_title
                        }
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val detailText = if (notice.retryAfterSeconds != null && notice.retryAfterSeconds > 0L) {
                    stringResource(R.string.dubbing_quota_banner_retry_hint, notice.retryAfterSeconds)
                } else {
                    stringResource(R.string.dubbing_quota_banner_desc)
                }
                Text(
                    text = detailText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val actionButtons: @Composable () -> Unit = {
            NexoPrimaryFillButton(
                onClick = onSwitchProvider,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("quota_banner_switch_provider_button"),
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.dubbing_quota_banner_switch_cta),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            NexoTonalButton(
                onClick = onRetry,
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("quota_banner_retry_button"),
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                Text(
                    text = stringResource(R.string.dubbing_quota_banner_retry_cta),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        val dismissButton: @Composable () -> Unit = {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("quota_banner_dismiss_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.dubbing_summary_dismiss_cd),
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        BoxWithConstraints {
            if (maxWidth < 520.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        warningIcon()
                        textColumn(Modifier.weight(1f))
                        dismissButton()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                    ) {
                        actionButtons()
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    warningIcon()
                    textColumn(Modifier.weight(1f, fill = false))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        actionButtons()
                        dismissButton()
                    }
                }
            }
        }
    }
}

@Composable
private fun EqualizerBars(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "eq_transition")
    val bar0 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "eq_0",
    )
    val bar1 by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 0.30f,
        animationSpec = infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "eq_1",
    )
    val bar2 by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(380, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "eq_2",
    )
    val bar3 by transition.animateFloat(
        initialValue = 0.70f,
        targetValue = 0.22f,
        animationSpec = infiniteRepeatable(tween(480, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "eq_3",
    )
    val palette = NexoTheme.colors
    Canvas(modifier = modifier) {
        val heights = floatArrayOf(bar0, bar1, bar2, bar3)
        val count = heights.size
        val gap = size.width / (count * 2f)
        val barWidth = (size.width - gap * (count - 1)) / count
        for (i in 0 until count) {
            val h = size.height * heights[i]
            val x = i * (barWidth + gap)
            val y = (size.height - h) / 2f
            drawRoundRect(
                color = if (i % 2 == 0) palette.primaryFill else palette.accentGradientEnd,
                topLeft = Offset(x, y),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

private fun formatDurationMmSs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return String.format(Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L)
}
