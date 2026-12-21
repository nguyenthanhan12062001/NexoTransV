package com.nexo.transvideo.feature.dubbing.impl.studio.export

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.ExportCodec
import com.nexo.transvideo.core.model.ExportContainer
import com.nexo.transvideo.core.model.ExportPlatformPreset
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.core.model.VideoExportMode
import com.nexo.transvideo.core.ui.components.NexoGradientButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.R

@Composable
internal fun NexoVideoExportScreen(
    project: DubbingProject,
    clips: List<VideoClip>,
    thumbnails: Map<Long, String>,
    sourceThumbnails: Map<String, String>,
    showHevcOption: Boolean,
    isExportingEditedVideo: Boolean,
    progress: PipelineProgress?,
    exportCompletedSuccess: Boolean,
    exportedGalleryUri: String?,
    onApplyPlatformPreset: (ExportPlatformPreset) -> Unit,
    onUpdateExportConfig: (VideoExportConfig) -> Unit,
    onStartExport: () -> Unit,
    onExportAudioOnly: () -> Unit,
    onMinimize: () -> Unit,
    onCancel: () -> Unit,
    onShareVideo: () -> Unit,
    onSaveGallery: () -> Unit,
    onShareSrt: () -> Unit,
    onClose: () -> Unit,
) {
    val tokens = nexoBentoTokens(NexoTheme.colors.isDark)
    val isRendering = isExportingEditedVideo ||
        (progress?.backendLabel in setOf("VideoEdit", "AudioMix"))
    val isCompleted = exportCompletedSuccess && !isRendering

    BackHandler {
        if (isRendering) onMinimize() else onClose()
    }

    val metrics = remember(
        project.id,
        project.durationMs,
        project.width,
        project.height,
        project.canvas,
        project.exportConfig,
        project.outputVideoPath,
        project.videoClips,
        project.overlays,
        project.effectClips,
        clips,
    ) {
        NexoExportEstimator.computeMetrics(project = project, clips = clips)
    }

    val coverThumbPath = remember(thumbnails, sourceThumbnails) {
        thumbnails.entries.minByOrNull { it.key }?.value ?: sourceThumbnails.values.firstOrNull()
    }

    val renderFraction = progress?.fraction?.takeIf { isRendering } ?: 0f

    Surface(
        color = tokens.bgBase,
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
            .testTag("nexo_export_screen"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            NexoExportTopBar(
                projectTitle = project.title,
                engineKind = metrics.capabilityReport.engine,
                tokens = tokens,
                canClose = true,
                onBack = { if (isRendering) onMinimize() else onClose() },
            )

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                val isWide = maxWidth >= 680.dp
                if (isWide) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(0.45f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            NexoExportHeroCard(
                                project = project,
                                metrics = metrics,
                                coverThumbPath = coverThumbPath,
                                isRendering = isRendering,
                                isCompleted = isCompleted,
                                progressFraction = renderFraction,
                                tokens = tokens,
                            )
                            NexoExportReadinessBanner(
                                report = metrics.capabilityReport,
                                tokens = tokens,
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(0.55f)
                                .fillMaxHeight(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState())
                                    .padding(vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                ExportStageBody(
                                    isRendering = isRendering,
                                    isCompleted = isCompleted,
                                    progress = progress,
                                    project = project,
                                    metrics = metrics,
                                    showHevcOption = showHevcOption,
                                    exportedGalleryUri = exportedGalleryUri,
                                    tokens = tokens,
                                    onApplyPlatformPreset = onApplyPlatformPreset,
                                    onUpdateExportConfig = onUpdateExportConfig,
                                    onMinimize = onMinimize,
                                    onCancel = onCancel,
                                    onShareVideo = onShareVideo,
                                    onSaveGallery = onSaveGallery,
                                    onShareSrt = onShareSrt,
                                    onDone = onClose,
                                )
                            }

                            if (!isRendering && !isCompleted) {
                                NexoExportBottomDock(
                                    tokens = tokens,
                                    onStartExport = onStartExport,
                                    onExportAudioOnly = onExportAudioOnly,
                                )
                            }
                        }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            NexoExportHeroCard(
                                project = project,
                                metrics = metrics,
                                coverThumbPath = coverThumbPath,
                                isRendering = isRendering,
                                isCompleted = isCompleted,
                                progressFraction = renderFraction,
                                tokens = tokens,
                            )
                            NexoExportReadinessBanner(
                                report = metrics.capabilityReport,
                                tokens = tokens,
                            )
                            ExportStageBody(
                                isRendering = isRendering,
                                isCompleted = isCompleted,
                                progress = progress,
                                project = project,
                                metrics = metrics,
                                showHevcOption = showHevcOption,
                                exportedGalleryUri = exportedGalleryUri,
                                tokens = tokens,
                                onApplyPlatformPreset = onApplyPlatformPreset,
                                onUpdateExportConfig = onUpdateExportConfig,
                                onMinimize = onMinimize,
                                onCancel = onCancel,
                                onShareVideo = onShareVideo,
                                onSaveGallery = onSaveGallery,
                                onShareSrt = onShareSrt,
                                onDone = onClose,
                            )
                        }

                        if (!isRendering && !isCompleted) {
                            NexoExportBottomDock(
                                tokens = tokens,
                                onStartExport = onStartExport,
                                onExportAudioOnly = onExportAudioOnly,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportStageBody(
    isRendering: Boolean,
    isCompleted: Boolean,
    progress: PipelineProgress?,
    project: DubbingProject,
    metrics: NexoExportMetrics,
    showHevcOption: Boolean,
    exportedGalleryUri: String?,
    tokens: NexoBentoTokens,
    onApplyPlatformPreset: (ExportPlatformPreset) -> Unit,
    onUpdateExportConfig: (VideoExportConfig) -> Unit,
    onMinimize: () -> Unit,
    onCancel: () -> Unit,
    onShareVideo: () -> Unit,
    onSaveGallery: () -> Unit,
    onShareSrt: () -> Unit,
    onDone: () -> Unit,
) {
    when {
        isRendering && progress != null -> {
            NexoRenderProgressPanel(
                progress = progress,
                tokens = tokens,
                onMinimize = onMinimize,
                onCancel = onCancel,
            )
        }
        isCompleted -> {
            NexoExportCompletedPanel(
                exportedGalleryUri = exportedGalleryUri,
                hasSegments = project.segments.isNotEmpty(),
                tokens = tokens,
                onShareVideo = onShareVideo,
                onSaveGallery = onSaveGallery,
                onShareSrt = onShareSrt,
                onDone = onDone,
            )
        }
        else -> {
            NexoExportBentoConfigGrid(
                config = project.exportConfig,
                metrics = metrics,
                hasSegments = project.segments.isNotEmpty(),
                showHevcOption = showHevcOption,
                tokens = tokens,
                onApplyPlatformPreset = onApplyPlatformPreset,
                onUpdateExportConfig = onUpdateExportConfig,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NexoExportBentoConfigGrid(
    config: VideoExportConfig,
    metrics: NexoExportMetrics,
    hasSegments: Boolean,
    showHevcOption: Boolean,
    tokens: NexoBentoTokens,
    onApplyPlatformPreset: (ExportPlatformPreset) -> Unit,
    onUpdateExportConfig: (VideoExportConfig) -> Unit,
) {
    // 1. Platform Presets Card
    BentoTile(tokens = tokens) {
        BentoCardHeader(
            title = stringResource(R.string.nexo_export_section_presets),
            icon = Icons.Default.AutoAwesome,
            gradientColors = listOf(tokens.violet, tokens.cyan),
            tokens = tokens,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ExportPlatformPreset.entries.filterNot { it == ExportPlatformPreset.CUSTOM }.forEach { preset ->
                val selected = config.maxHeight == preset.maxHeight && config.fps == preset.fps
                NexoBentoChip(
                    label = preset.displayNameVi,
                    selected = selected,
                    tokens = tokens,
                    onClick = { onApplyPlatformPreset(preset) },
                    testTag = "nexo_export_preset_${preset.name}",
                )
            }
        }
    }

    // 2. Two-Column Bento Row: Resolution & Frame Rate
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BentoTile(
            tokens = tokens,
            modifier = Modifier.weight(1f),
        ) {
            BentoCardHeader(
                title = stringResource(R.string.nexo_export_section_quality).substringBefore("&").trim(),
                icon = Icons.Default.HighQuality,
                gradientColors = listOf(tokens.cyan, tokens.teal),
                trailingBadge = metrics.resolutionLabel,
                tokens = tokens,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                listOf(
                    0 to stringResource(R.string.dubbing_export_res_orig),
                    480 to stringResource(R.string.dubbing_export_res_480),
                    720 to stringResource(R.string.dubbing_export_res_720),
                    1080 to stringResource(R.string.dubbing_export_res_1080),
                    1440 to stringResource(R.string.dubbing_export_res_2k),
                    2160 to stringResource(R.string.dubbing_export_res_4k),
                ).forEach { (height, label) ->
                    NexoBentoChip(
                        label = label,
                        selected = config.maxHeight == height,
                        tokens = tokens,
                        mono = true,
                        onClick = { onUpdateExportConfig(config.copy(maxHeight = height)) },
                        testTag = "nexo_export_height_$height",
                    )
                }
            }
        }

        BentoTile(
            tokens = tokens,
            modifier = Modifier.weight(1f),
        ) {
            BentoCardHeader(
                title = "FPS",
                icon = Icons.Default.Speed,
                gradientColors = listOf(tokens.violet, Color(0xFFA855F7)),
                trailingBadge = metrics.fpsLabel,
                tokens = tokens,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                listOf(
                    0 to stringResource(R.string.dubbing_export_fps_orig),
                    24 to stringResource(R.string.dubbing_export_fps_24),
                    30 to stringResource(R.string.dubbing_export_fps_30),
                    60 to stringResource(R.string.dubbing_export_fps_60),
                ).forEach { (fps, label) ->
                    NexoBentoChip(
                        label = label,
                        selected = config.fps == fps,
                        tokens = tokens,
                        mono = true,
                        onClick = { onUpdateExportConfig(config.copy(fps = fps)) },
                        testTag = "nexo_export_fps_$fps",
                    )
                }
            }
        }
    }

    // 3. Two-Column Bento Row: Codec & Container
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BentoTile(
            tokens = tokens,
            modifier = Modifier.weight(1f),
        ) {
            BentoCardHeader(
                title = "Codec",
                icon = Icons.Default.MovieFilter,
                gradientColors = listOf(tokens.teal, tokens.cyan),
                trailingBadge = config.codec.name,
                tokens = tokens,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                NexoBentoChip(
                    label = stringResource(R.string.dubbing_export_codec_h264),
                    selected = config.codec == ExportCodec.H264,
                    tokens = tokens,
                    mono = true,
                    onClick = { onUpdateExportConfig(config.copy(codec = ExportCodec.H264)) },
                    testTag = "nexo_export_codec_${ExportCodec.H264.name}",
                )
                if (showHevcOption) {
                    NexoBentoChip(
                        label = stringResource(R.string.dubbing_export_codec_hevc_beta),
                        selected = config.codec == ExportCodec.HEVC,
                        tokens = tokens,
                        mono = true,
                        onClick = { onUpdateExportConfig(config.copy(codec = ExportCodec.HEVC)) },
                        testTag = "nexo_export_codec_${ExportCodec.HEVC.name}",
                    )
                }
            }
        }

        BentoTile(
            tokens = tokens,
            modifier = Modifier.weight(1f),
        ) {
            BentoCardHeader(
                title = stringResource(R.string.nexo_export_section_encoding).substringAfter("&").trim(),
                icon = Icons.Default.FolderZip,
                gradientColors = listOf(Color(0xFFEC4899), tokens.violet),
                trailingBadge = config.container.name,
                tokens = tokens,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                listOf(
                    ExportContainer.MP4 to stringResource(R.string.dubbing_export_container_mp4),
                    ExportContainer.MOV to stringResource(R.string.dubbing_export_container_mov),
                ).forEach { (container, label) ->
                    NexoBentoChip(
                        label = label,
                        selected = config.container == container,
                        tokens = tokens,
                        mono = true,
                        onClick = { onUpdateExportConfig(config.copy(container = container)) },
                        testTag = "nexo_export_container_${container.name}",
                    )
                }
            }
        }
    }

    // 4. Render Mode & Subtitle Burn-In Card
    BentoTile(tokens = tokens) {
        BentoCardHeader(
            title = stringResource(R.string.nexo_export_section_extras),
            icon = Icons.Default.Tune,
            gradientColors = listOf(tokens.violet, tokens.teal),
            tokens = tokens,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(
                VideoExportMode.AUTO to stringResource(R.string.dubbing_export_mode_auto),
                VideoExportMode.FAST_REMUX to stringResource(R.string.dubbing_export_mode_fast),
                VideoExportMode.REENCODE to stringResource(R.string.dubbing_export_mode_reencode),
            ).forEach { (mode, label) ->
                NexoBentoChip(
                    label = label,
                    selected = config.mode == mode,
                    tokens = tokens,
                    onClick = { onUpdateExportConfig(config.copy(mode = mode)) },
                    testTag = "nexo_export_mode_${mode.name}",
                )
            }
        }

        if (showHevcOption && config.codec == ExportCodec.HEVC) {
            Text(
                text = stringResource(R.string.dubbing_export_codec_hevc_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider(color = tokens.hairlineBorder)

        ExportBentoSwitchRow(
            icon = Icons.Default.Subtitles,
            label = stringResource(R.string.dubbing_sub_burnin_toggle),
            checked = config.burnInSubtitles,
            enabled = hasSegments,
            onCheckedChange = { enabled ->
                onUpdateExportConfig(
                    config.copy(
                        burnInSubtitles = enabled,
                        burnInBilingual = if (enabled) config.burnInBilingual else false,
                    ),
                )
            },
            testTag = "nexo_export_burnin_switch",
        )
        ExportBentoSwitchRow(
            icon = Icons.Default.AspectRatio,
            label = stringResource(R.string.dubbing_sub_burnin_bilingual),
            checked = config.burnInBilingual,
            enabled = hasSegments && config.burnInSubtitles,
            onCheckedChange = { enabled ->
                onUpdateExportConfig(config.copy(burnInBilingual = enabled))
            },
            testTag = "nexo_export_bilingual_switch",
        )
    }
}

@Composable
private fun BentoTile(
    tokens: NexoBentoTokens,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(tokens.cardBg)
            .border(1.dp, tokens.hairlineBorder, RoundedCornerShape(18.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        content()
    }
}

@Composable
private fun NexoBentoChip(
    label: String,
    selected: Boolean,
    tokens: NexoBentoTokens,
    onClick: () -> Unit,
    testTag: String,
    mono: Boolean = false,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = if (mono) FontFamily.Monospace else MaterialTheme.typography.labelMedium.fontFamily,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        shape = RoundedCornerShape(12.dp),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = tokens.elevatedBg,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = tokens.violet.copy(alpha = 0.20f),
            selectedLabelColor = if (tokens.isDark) tokens.cyan else tokens.violet,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = tokens.hairlineBorder,
            selectedBorderColor = if (tokens.isDark) tokens.cyan else tokens.violet,
            borderWidth = 1.dp,
            selectedBorderWidth = 1.25.dp,
        ),
        modifier = Modifier.testTag(testTag),
    )
}

@Composable
private fun ExportBentoSwitchRow(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
        )
    }
}

@Composable
private fun NexoExportBottomDock(
    tokens: NexoBentoTokens,
    onStartExport: () -> Unit,
    onExportAudioOnly: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.cardBg)
            .border(1.dp, tokens.hairlineBorder)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NexoTonalButton(
                onClick = onExportAudioOnly,
                shape = RoundedCornerShape(16.dp),
                containerColor = tokens.elevatedBg,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier.testTag("export_screen_audio_only_button"),
            ) {
                Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(".WAV", maxLines = 1)
            }

            NexoGradientButton(
                onClick = onStartExport,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("export_screen_start_button"),
            ) {
                Text(
                    text = stringResource(R.string.nexo_export_cta_start),
                    maxLines = 1,
                )
            }
        }
    }
}
