package com.nexo.transvideo.feature.dubbing.impl.studio.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.ExportCodec
import com.nexo.transvideo.core.model.ExportContainer
import com.nexo.transvideo.core.model.ExportPlatformPreset
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.core.model.VideoExportMode
import com.nexo.transvideo.core.ui.components.NexoGradientButton
import com.nexo.transvideo.core.ui.components.NexoPrimaryFillButton
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.feature.dubbing.impl.R

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitlesExportSheet(
    audioConfig: DubbingAudioConfig,
    isSubtitleLaneVisible: Boolean,
    hasOutputVideo: Boolean,
    hasSegments: Boolean,
    onToggleSubtitleLane: () -> Unit,
    onUpdateAudioConfig: (DubbingAudioConfig) -> Unit,
    onSaveGallery: () -> Unit,
    onExportSrtOnly: () -> Unit,
    onExportSourceSrt: () -> Unit = {},
    onImportSrt: () -> Unit = {},
    onShareVideo: () -> Unit,
    onShareSrt: () -> Unit,
    onDismiss: () -> Unit,
    exportConfig: VideoExportConfig = VideoExportConfig(),
    showHevcOption: Boolean = false,
    onUpdateExportConfig: (VideoExportConfig) -> Unit = {},
    onApplyPlatformPreset: (ExportPlatformPreset) -> Unit = {},
    onExportAudioOnly: () -> Unit = {},
    onOpenExportScreen: () -> Unit = {},
) {
    StudioRightSheet(
        title = stringResource(R.string.dubbing_sub_export_title),
        sheetTestTag = "subtitles_export_dialog",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text(stringResource(R.string.dubbing_cancel))
            }
        },
    ) {
        SubExportSwitchRow(
            label = stringResource(R.string.dubbing_sub_lane_toggle),
            checked = isSubtitleLaneVisible,
            onCheckedChange = { onToggleSubtitleLane() },
            testTag = "studio_subtitle_lane_toggle",
        )
        SubExportSwitchRow(
            label = stringResource(R.string.dubbing_audio_srt),
            checked = audioConfig.exportSrt,
            onCheckedChange = { enabled ->
                onUpdateAudioConfig(audioConfig.copy(exportSrt = enabled))
            },
            testTag = "export_srt_switch",
        )
        SubExportSwitchRow(
            label = stringResource(R.string.dubbing_auto_translate_toggle),
            checked = audioConfig.autoTranslateAfterExtract,
            onCheckedChange = { enabled ->
                onUpdateAudioConfig(audioConfig.copy(autoTranslateAfterExtract = enabled))
            },
            testTag = "sub_auto_translate_switch",
        )
        SubExportSwitchRow(
            label = stringResource(R.string.dubbing_sub_srt_bilingual),
            checked = audioConfig.exportSrtBilingual,
            onCheckedChange = { enabled ->
                onUpdateAudioConfig(audioConfig.copy(exportSrtBilingual = enabled))
            },
            testTag = "export_srt_bilingual_switch",
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NexoTonalButton(
                onClick = onExportSourceSrt,
                enabled = hasSegments,
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .weight(1f)
                    .testTag("export_source_srt_button"),
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.dubbing_sub_export_source_short), maxLines = 1)
            }
            NexoTonalButton(
                onClick = onImportSrt,
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .weight(1f)
                    .testTag("import_srt_button"),
            ) {
                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.dubbing_sub_import_short), maxLines = 1)
            }
        }

        SubExportSwitchRow(
            label = stringResource(R.string.dubbing_sub_burnin_toggle),
            checked = exportConfig.burnInSubtitles,
            enabled = hasSegments,
            onCheckedChange = { enabled ->
                onUpdateExportConfig(
                    exportConfig.copy(
                        burnInSubtitles = enabled,
                        burnInBilingual = if (enabled) exportConfig.burnInBilingual else false,
                    )
                )
            },
            testTag = "burn_in_subtitles_switch",
        )
        SubExportSwitchRow(
            label = stringResource(R.string.dubbing_sub_burnin_bilingual),
            checked = exportConfig.burnInBilingual,
            enabled = hasSegments && exportConfig.burnInSubtitles,
            onCheckedChange = { enabled ->
                onUpdateExportConfig(exportConfig.copy(burnInBilingual = enabled))
            },
            testTag = "burn_in_bilingual_switch",
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Text(
            text = stringResource(R.string.dubbing_export_video_section),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )

        NexoGradientButton(
            onClick = {
                onDismiss()
                onOpenExportScreen()
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("open_nexo_export_screen_button"),
        ) {
            Icon(Icons.Default.MovieFilter, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.nexo_export_cta_open_studio), maxLines = 1)
        }

        Text(
            text = stringResource(R.string.dubbing_edit_preset_export_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ExportPlatformPreset.entries.filterNot { it == ExportPlatformPreset.CUSTOM }.forEach { preset ->
                FilterChip(
                    selected = exportConfig.maxHeight == preset.maxHeight && exportConfig.fps == preset.fps,
                    onClick = { onApplyPlatformPreset(preset) },
                    label = { Text(preset.displayNameVi, maxLines = 1) },
                    shape = NexoShapes.Control,
                    modifier = Modifier.testTag("export_preset_${preset.name}"),
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(
                VideoExportMode.AUTO to stringResource(R.string.dubbing_export_mode_auto),
                VideoExportMode.FAST_REMUX to stringResource(R.string.dubbing_export_mode_fast),
                VideoExportMode.REENCODE to stringResource(R.string.dubbing_export_mode_reencode),
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = exportConfig.mode == mode,
                    onClick = { onUpdateExportConfig(exportConfig.copy(mode = mode)) },
                    label = { Text(label, maxLines = 1) },
                    shape = NexoShapes.Control,
                    modifier = Modifier.testTag("export_mode_${mode.name}"),
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(
                0 to stringResource(R.string.dubbing_export_res_orig),
                480 to stringResource(R.string.dubbing_export_res_480),
                720 to stringResource(R.string.dubbing_export_res_720),
                1080 to stringResource(R.string.dubbing_export_res_1080),
                1440 to stringResource(R.string.dubbing_export_res_2k),
                2160 to stringResource(R.string.dubbing_export_res_4k),
            ).forEach { (height, label) ->
                FilterChip(
                    selected = exportConfig.maxHeight == height,
                    onClick = { onUpdateExportConfig(exportConfig.copy(maxHeight = height)) },
                    label = { Text(label, maxLines = 1) },
                    shape = NexoShapes.Control,
                    modifier = Modifier.testTag("export_height_$height"),
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(
                0 to stringResource(R.string.dubbing_export_fps_orig),
                24 to stringResource(R.string.dubbing_export_fps_24),
                30 to stringResource(R.string.dubbing_export_fps_30),
                60 to stringResource(R.string.dubbing_export_fps_60),
            ).forEach { (fps, label) ->
                FilterChip(
                    selected = exportConfig.fps == fps,
                    onClick = { onUpdateExportConfig(exportConfig.copy(fps = fps)) },
                    label = { Text(label, maxLines = 1) },
                    shape = NexoShapes.Control,
                    modifier = Modifier.testTag("export_fps_$fps"),
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = exportConfig.codec == ExportCodec.H264,
                onClick = { onUpdateExportConfig(exportConfig.copy(codec = ExportCodec.H264)) },
                label = { Text(stringResource(R.string.dubbing_export_codec_h264), maxLines = 1) },
                shape = NexoShapes.Control,
                modifier = Modifier.testTag("export_codec_${ExportCodec.H264.name}"),
            )
            if (showHevcOption) {
                FilterChip(
                    selected = exportConfig.codec == ExportCodec.HEVC,
                    onClick = { onUpdateExportConfig(exportConfig.copy(codec = ExportCodec.HEVC)) },
                    label = { Text(stringResource(R.string.dubbing_export_codec_hevc_beta), maxLines = 1) },
                    shape = NexoShapes.Control,
                    modifier = Modifier.testTag("export_codec_${ExportCodec.HEVC.name}"),
                )
            }
            listOf(
                ExportContainer.MP4 to stringResource(R.string.dubbing_export_container_mp4),
                ExportContainer.MOV to stringResource(R.string.dubbing_export_container_mov),
            ).forEach { (container, label) ->
                FilterChip(
                    selected = exportConfig.container == container,
                    onClick = { onUpdateExportConfig(exportConfig.copy(container = container)) },
                    label = { Text(label, maxLines = 1) },
                    shape = NexoShapes.Control,
                    modifier = Modifier.testTag("export_container_${container.name}"),
                )
            }
        }

        if (showHevcOption && exportConfig.codec == ExportCodec.HEVC) {
            Text(
                text = stringResource(R.string.dubbing_export_codec_hevc_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NexoPrimaryFillButton(
                onClick = onSaveGallery,
                enabled = hasOutputVideo,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("export_save_video_button"),
            ) {
                Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.dubbing_export_save_video))
            }

            NexoTonalButton(
                onClick = onExportSrtOnly,
                enabled = hasSegments,
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("export_srt_now_button"),
            ) {
                Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.dubbing_export_save_srt))
            }

            NexoTonalButton(
                onClick = onExportAudioOnly,
                shape = NexoShapes.Control,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("export_audio_only_button"),
            ) {
                Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.dubbing_export_audio_only))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NexoTonalButton(
                    onClick = onShareVideo,
                    enabled = hasOutputVideo,
                    shape = NexoShapes.Control,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("export_share_video_button"),
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.dubbing_export_share_video), maxLines = 1)
                }
                NexoTonalButton(
                    onClick = onShareSrt,
                    enabled = hasSegments,
                    shape = NexoShapes.Control,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("export_share_srt_button"),
                ) {
                    Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.dubbing_export_share_srt), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SubExportSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
        )
    }
}
