package com.nexo.transvideo.feature.dubbing.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.PipelinePhase
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.TtsEngineKind
import java.util.Locale

@Composable
fun SegmentEditDialog(
    segment: DubSegment,
    canMergeWithNext: Boolean,
    isAuditioning: Boolean,
    onDismiss: () -> Unit,
    onAuditionTts: () -> Unit,
    onMergeWithNext: () -> Unit,
    onSave: (translatedText: String, isMuted: Boolean) -> Unit,
) {
    var draftText by remember(segment.id) { mutableStateOf(segment.translatedText) }
    var muted by remember(segment.id) { mutableStateOf(segment.isMuted) }
    val estimatedMs = remember(draftText) { AnchorTimeAligner.estimateVietnameseTtsDurationMs(draftText) }
    val slotMs = segment.durationMs

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 820.dp)
                .testTag("segment_edit_dialog"),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Chỉnh sửa câu #${segment.index + 1} (${formatRange(segment.startMs, segment.endMs)})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Ước tính đọc: ${String.format(Locale.US, "%.1fs", estimatedMs / 1000f)} / khung ${String.format(Locale.US, "%.1fs", slotMs / 1000f)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (estimatedMs <= slotMs) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                    )
                }

                // Original source sentence
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = "Lời thoại gốc",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = segment.sourceText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    label = { Text("Bản dịch Tiếng Việt (dùng để đọc TTS)") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_segment_text_field"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Switch(
                            checked = muted,
                            onCheckedChange = { muted = it },
                            modifier = Modifier.testTag("edit_segment_mute_switch"),
                        )
                        Text(
                            text = "Tắt tiếng câu này (giữ âm thanh gốc)",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onAuditionTts,
                            enabled = !isAuditioning && draftText.isNotBlank(),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("edit_segment_audition_button"),
                        ) {
                            if (isAuditioning) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.PlayArrow, contentDescription = "Nghe thử TTS", modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("Nghe thử")
                        }

                        if (canMergeWithNext) {
                            OutlinedButton(
                                onClick = onMergeWithNext,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("edit_segment_merge_button"),
                            ) {
                                Icon(Icons.Default.MergeType, contentDescription = "Gộp câu kế tiếp", modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Gộp câu sau")
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text("Hủy")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onSave(draftText.trim(), muted) },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("edit_segment_save_button"),
                    ) {
                        Icon(Icons.Default.Check, contentDescription = "Lưu bản dịch", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Lưu chỉnh sửa")
                    }
                }
            }
        }
    }
}

@Composable
fun AudioSettingsDialog(
    initialConfig: DubbingAudioConfig,
    onDismiss: () -> Unit,
    onSave: (DubbingAudioConfig) -> Unit,
) {
    var ttsEngine by remember(initialConfig) { mutableStateOf(initialConfig.ttsEngineKind) }
    var dubVol by remember(initialConfig) { mutableFloatStateOf(initialConfig.dubVolume) }
    var origVol by remember(initialConfig) { mutableFloatStateOf(initialConfig.originalVolume) }
    var maxSpeed by remember(initialConfig) { mutableFloatStateOf(initialConfig.maxSpeedCap) }
    var autoDuck by remember(initialConfig) { mutableStateOf(initialConfig.autoDucking) }
    var useGpu by remember(initialConfig) { mutableStateOf(initialConfig.useGpuIfAvailable) }
    var exportSrt by remember(initialConfig) { mutableStateOf(initialConfig.exportSrt) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .widthIn(max = 780.dp)
                .testTag("audio_settings_dialog"),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Cài đặt Giọng đọc & Trộn âm thanh",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Left column: TTS engine & toggles
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Bộ tổng hợp giọng nói Việt (TTS)",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        TtsEngineKind.entries.forEach { kind ->
                            FilterChip(
                                selected = ttsEngine == kind,
                                onClick = { ttsEngine = kind },
                                label = { Text(kind.displayName, style = MaterialTheme.typography.labelMedium) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("tts_engine_${kind.name.lowercase()}"),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Auto-Ducking (tự nhỏ nhạc nền khi đọc)", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = autoDuck, onCheckedChange = { autoDuck = it })
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Dùng GPU Vulkan (nếu máy hỗ trợ)", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = useGpu, onCheckedChange = { useGpu = it })
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Xuất kèm tệp phụ đề .srt", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = exportSrt, onCheckedChange = { exportSrt = it })
                        }
                    }

                    // Right column: Sliders
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Âm lượng giọng lồng tiếng: ${(dubVol * 100).toInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Slider(
                            value = dubVol,
                            onValueChange = { dubVol = it },
                            valueRange = 0.2f..1.5f,
                        )

                        Text(
                            text = "Âm lượng tiếng gốc (nền): ${(origVol * 100).toInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Slider(
                            value = origVol,
                            onValueChange = { origVol = it },
                            valueRange = 0.0f..1.0f,
                        )

                        Text(
                            text = "Tốc độ tua tối đa khi câu dài: ${String.format(Locale.US, "%.2fx", maxSpeed)}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Slider(
                            value = maxSpeed,
                            onValueChange = { maxSpeed = it },
                            valueRange = 1.0f..1.55f,
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                        Text("Hủy")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onSave(
                                initialConfig.copy(
                                    ttsEngineKind = ttsEngine,
                                    dubVolume = dubVol,
                                    originalVolume = origVol,
                                    autoDucking = autoDuck,
                                    maxSpeedCap = maxSpeed,
                                    useGpuIfAvailable = useGpu,
                                    exportSrt = exportSrt,
                                )
                            )
                        },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("audio_settings_save_button"),
                    ) {
                        Text("Áp dụng")
                    }
                }
            }
        }
    }
}

@Composable
fun ProcessingOverlay(
    progress: PipelineProgress,
    onCancel: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("processing_overlay"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.75f)
                .widthIn(max = 560.dp)
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = phaseTitleVi(progress.phase),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    if (progress.backendLabel.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = progress.backendLabel,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                LinearProgressIndicator(
                    progress = { progress.fraction.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = progress.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("cancel_pipeline_button"),
                    ) {
                        Text("Hủy")
                    }
                }
            }
        }
    }
}

private fun phaseTitleVi(phase: PipelinePhase): String = when (phase) {
    PipelinePhase.EXTRACT_AUDIO -> "Bước 1/3: Tách âm thanh & Waveform"
    PipelinePhase.VAD_ASR -> "Bước 2/3: Tách thoại & Nhận dạng giọng nói"
    PipelinePhase.TRANSLATE -> "Bước 3/3: AI Dịch sang Tiếng Việt"
    PipelinePhase.TTS_SYNTHESIS -> "Bước 1/3: Tổng hợp giọng Việt (TTS)"
    PipelinePhase.TIME_ALIGN -> "Bước 2/3: Căn chỉnh thời lượng"
    PipelinePhase.AUDIO_MIX_REMUX -> "Bước 3/3: Trộn âm & Đóng gói MP4"
}

private fun formatRange(startMs: Long, endMs: Long): String {
    fun fmt(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L)
    }
    return "${fmt(startMs)} - ${fmt(endMs)}"
}
