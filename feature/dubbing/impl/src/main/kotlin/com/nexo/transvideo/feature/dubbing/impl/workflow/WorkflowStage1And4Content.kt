package com.nexo.transvideo.feature.dubbing.impl.workflow

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoChip
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.R
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkflowStage1InputContent(
    state: WorkflowSetupUiState,
    onEvent: (WorkflowSetupUiEvent) -> Unit,
    onOpenModelsManager: () -> Unit,
) {
    val palette = NexoTheme.colors
    val draft = state.draft

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("wf_stage1_content"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NexoCard(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentPadding = PaddingValues(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Language,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Ngôn ngữ nguồn video",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SourceLanguage.entries.forEach { lang ->
                    FilterChip(
                        selected = draft.sourceLanguage == lang,
                        onClick = { onEvent(WorkflowSetupUiEvent.SelectSourceLanguage(lang)) },
                        label = {
                            Text(
                                text = if (lang.isReadyForMvp) {
                                    lang.displayNameVi
                                } else {
                                    "${lang.code.uppercase(Locale.US)} (Sắp có)"
                                },
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                        modifier = Modifier.testTag("wf_stage1_lang_${lang.code}"),
                    )
                }
            }
            val selectedLang = draft.sourceLanguage
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.testTag("wf_stage1_lang_compat_row"),
            ) {
                NexoChip(
                    text = if (selectedLang.supportsSenseVoiceAsr) "ASR ✓" else "ASR —",
                    colors = if (selectedLang.supportsSenseVoiceAsr) palette.activeChip else palette.mutedChip,
                )
                NexoChip(
                    text = "Dịch ✓",
                    colors = palette.activeChip,
                )
                NexoChip(
                    text = if (selectedLang.supportsBuiltInOcr) "OCR ✓" else "OCR —",
                    colors = if (selectedLang.supportsBuiltInOcr) palette.activeChip else palette.mutedChip,
                )
            }
            if (selectedLang == SourceLanguage.CANTONESE) {
                Text(
                    text = "Lưu ý: Tiếng Quảng Đông hoạt động tốt nhất với dịch Online hoặc HY-MT offline (Qwen 0.5B chưa tối ưu).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (selectedLang == SourceLanguage.THAI) {
                Text(
                    text = "Lưu ý: Tiếng Thái đang chờ gói ASR đa ngôn ngữ bổ sung.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        NexoCard(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentPadding = PaddingValues(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Subtitles,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Tách phụ đề & Kiểm soát quy trình",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                val asrReady = state.readiness.vadReady && state.readiness.asrReady
                NexoChip(
                    text = if (asrReady) "VAD + ASR ✓" else "Thiếu VAD/ASR",
                    colors = if (asrReady) palette.activeChip else palette.mutedChip,
                )
            }

            WorkflowSwitchRow(
                title = "Tạm dừng sau khi tách phụ đề gốc",
                subtitle = "Dừng lại ở bước phụ đề gốc để bạn xuất .SRT, nhập phụ đề ngoài hoặc rà thoại trước khi dịch.",
                checked = draft.pauseAfterSubtitles,
                onCheckedChange = { onEvent(WorkflowSetupUiEvent.SetPauseAfterSubtitles(it)) },
                testTag = "wf_stage1_pause_switch",
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            val ocrSupportedForLang = draft.sourceLanguage.supportsBuiltInOcr
            WorkflowSwitchRow(
                title = stringResource(R.string.dubbing_audio_ocr_title),
                subtitle = when {
                    !ocrSupportedForLang -> stringResource(
                        R.string.dubbing_audio_ocr_lang_unsupported,
                        draft.sourceLanguage.displayNameVi,
                    )
                    state.ocrModelInstalled -> stringResource(R.string.dubbing_audio_ocr_ready)
                    else -> stringResource(R.string.dubbing_audio_ocr_missing)
                },
                checked = ocrSupportedForLang && draft.enableHardcodedSubtitleOcr,
                onCheckedChange = {
                    if (ocrSupportedForLang) {
                        onEvent(WorkflowSetupUiEvent.SetEnableOcr(it))
                    }
                },
                testTag = "wf_stage1_ocr_switch",
            )
            if (ocrSupportedForLang && draft.enableHardcodedSubtitleOcr && !state.ocrModelInstalled) {
                NexoTonalButton(
                    onClick = onOpenModelsManager,
                    shape = NexoShapes.Control,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wf_stage1_download_ocr_button"),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.dubbing_audio_ocr_download))
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            WorkflowSwitchRow(
                title = "Tăng tốc GPU / Vulkan (khi khả dụng)",
                subtitle = "Tăng tốc xử lý AI cục bộ trên thiết bị hỗ trợ Vulkan.",
                checked = draft.useGpuIfAvailable,
                onCheckedChange = { onEvent(WorkflowSetupUiEvent.SetUseGpu(it)) },
                testTag = "wf_stage1_gpu_switch",
            )
        }
    }
}

@Composable
internal fun WorkflowStage4ExportContent(
    state: WorkflowSetupUiState,
    onEvent: (WorkflowSetupUiEvent) -> Unit,
) {
    val draft = state.draft
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("wf_stage4_content"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NexoCard(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentPadding = PaddingValues(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Subtitles,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Tệp phụ đề & Đầu ra",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }

            WorkflowSwitchRow(
                title = "Xuất kèm tệp phụ đề .SRT",
                subtitle = "Tự động tạo file .SRT Tiếng Việt cạnh video MP4 đầu ra.",
                checked = draft.exportSrt,
                onCheckedChange = { onEvent(WorkflowSetupUiEvent.SetExportSrt(it)) },
                testTag = "wf_stage4_export_srt_switch",
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            WorkflowSwitchRow(
                title = stringResource(R.string.dubbing_sub_srt_bilingual),
                subtitle = "Hiển thị cả câu gốc phía trên bản dịch Tiếng Việt trong tệp .SRT.",
                checked = draft.exportSrtBilingual,
                enabled = draft.exportSrt,
                onCheckedChange = { onEvent(WorkflowSetupUiEvent.SetExportSrtBilingual(it)) },
                testTag = "wf_stage4_bilingual_switch",
            )
        }

        NexoCard(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentPadding = PaddingValues(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Thư mục xuất bản mặc định",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Video MP4 và phụ đề .SRT được lưu tại Movies/NexoTransV/ trong Thư viện thiết bị.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.dubbing_sub_burnin_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun WorkflowSwitchRow(
    title: String,
    subtitle: String,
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
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(4.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
        )
    }
}
