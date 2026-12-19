package com.nexo.transvideo.feature.dubbing.impl.workflow

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.TranslationStylePreset
import com.nexo.transvideo.core.model.WorkflowOnlineProvider
import com.nexo.transvideo.core.model.WorkflowTranslationMode
import com.nexo.transvideo.core.ui.components.NexoChip
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.R
import java.util.Locale

/**
 * Stage 2 (Translation): Clean 3-option expandable group:
 * 1. Online -> expands to show Kilo Free (No API Key) / Gemini API (BYOK) / Firebase AI Beta (disabled), model pickers, style & fallback.
 * 2. Offline -> expands to show local GGUF readiness, style & custom instruction.
 * 3. Smart Auto -> includes Smart Auto switch + concise routing explanation & style.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun WorkflowStage2TranslationContent(
    state: WorkflowSetupUiState,
    onEvent: (WorkflowSetupUiEvent) -> Unit,
    onOpenModelsManager: () -> Unit,
) {
    val draft = state.draft
    val palette = NexoTheme.colors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("wf_stage2_content"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. ONLINE accordion card
        TranslationModeAccordionCard(
            icon = Icons.Default.Cloud,
            title = stringResource(R.string.wf_mode_online_title),
            subtitle = stringResource(R.string.wf_mode_online_desc),
            badge = if (draft.onlineProvider == WorkflowOnlineProvider.KILO_FREE) "Kilo Free" else "Gemini API",
            selected = draft.translationMode == WorkflowTranslationMode.ONLINE,
            headerTag = "wf_stage2_mode_online",
            onSelect = { onEvent(WorkflowSetupUiEvent.SelectTranslationMode(WorkflowTranslationMode.ONLINE)) },
        ) {
            OnlineModeExpandedBody(
                state = state,
                onEvent = onEvent,
            )
        }

        // 2. OFFLINE accordion card
        TranslationModeAccordionCard(
            icon = Icons.Default.Memory,
            title = stringResource(R.string.wf_mode_offline_title),
            subtitle = stringResource(R.string.wf_mode_offline_desc),
            badge = if (state.readiness.translationReady) "GGUF ✓" else "Chưa tải GGUF",
            selected = draft.translationMode == WorkflowTranslationMode.OFFLINE,
            headerTag = "wf_stage2_mode_offline",
            onSelect = { onEvent(WorkflowSetupUiEvent.SelectTranslationMode(WorkflowTranslationMode.OFFLINE)) },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wf_stage2_offline_panel"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (state.readiness.translationReady) {
                            "Đã có model AI dịch GGUF cục bộ (HY-MT / Qwen) sẵn sàng chạy offline."
                        } else {
                            "Chưa tải model AI dịch offline (GGUF). Hãy tải từ Kho mô hình."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (!state.readiness.translationReady) {
                        Spacer(Modifier.width(8.dp))
                        NexoTonalButton(
                            onClick = onOpenModelsManager,
                            shape = NexoShapes.Control,
                            modifier = Modifier.testTag("wf_stage2_download_offline_btn"),
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(stringResource(R.string.wf_open_models_hub))
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TranslationStyleSelectorBlock(
                    selectedPreset = draft.stylePreset,
                    customInstruction = draft.customStyleInstruction,
                    onSelectPreset = { onEvent(WorkflowSetupUiEvent.SelectStylePreset(it)) },
                    onUpdateCustom = { onEvent(WorkflowSetupUiEvent.UpdateCustomStyleInstruction(it)) },
                    tagPrefix = "wf_stage2_offline",
                )
            }
        }

        // 3. SMART AUTO accordion card with dedicated Smart Auto toggle switch
        val isAutoSelected = draft.translationMode == WorkflowTranslationMode.AUTO_SMART
        Surface(
            shape = NexoShapes.Card,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                width = if (isAutoSelected) 1.5.dp else 1.dp,
                color = if (isAutoSelected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onEvent(WorkflowSetupUiEvent.SelectTranslationMode(WorkflowTranslationMode.AUTO_SMART)) }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("wf_stage2_mode_auto_smart"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (isAutoSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.wf_mode_auto_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(R.string.wf_mode_auto_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = isAutoSelected,
                        onCheckedChange = { onEvent(WorkflowSetupUiEvent.ToggleSmartAuto(it)) },
                        modifier = Modifier.testTag("wf_stage2_smart_auto_switch"),
                    )
                }

                AnimatedVisibility(visible = isAutoSelected) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                            .testTag("wf_stage2_auto_panel"),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val routeOrder = buildString {
                            if (state.hasGeminiApiKey || state.geminiApiKeyInput.isNotBlank()) {
                                append("1. Gemini API (đã có Key) → ")
                            }
                            append("Kilo Free (không cần Key)")
                            if (state.readiness.translationReady) {
                                append(" → Offline GGUF (dự phòng)")
                            }
                        }
                        Surface(
                            shape = NexoShapes.Control,
                            color = palette.activeChip.container.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Thứ tự định tuyến thông minh: $routeOrder",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                        TranslationStyleSelectorBlock(
                            selectedPreset = draft.stylePreset,
                            customInstruction = draft.customStyleInstruction,
                            onSelectPreset = { onEvent(WorkflowSetupUiEvent.SelectStylePreset(it)) },
                            onUpdateCustom = { onEvent(WorkflowSetupUiEvent.UpdateCustomStyleInstruction(it)) },
                            tagPrefix = "wf_stage2_auto",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationModeAccordionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String,
    selected: Boolean,
    headerTag: String,
    onSelect: () -> Unit,
    expandedContent: @Composable () -> Unit,
) {
    val palette = NexoTheme.colors
    Surface(
        shape = NexoShapes.Card,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onSelect)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag(headerTag),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RadioButton(
                    selected = selected,
                    onClick = onSelect,
                )
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                NexoChip(
                    text = badge,
                    colors = if (selected) palette.activeChip else palette.mutedChip,
                )
                Icon(
                    imageVector = if (selected) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = selected) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    expandedContent()
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun OnlineModeExpandedBody(
    state: WorkflowSetupUiState,
    onEvent: (WorkflowSetupUiEvent) -> Unit,
) {
    val draft = state.draft
    val palette = NexoTheme.colors
    var kiloExpanded by remember { mutableStateOf(false) }
    var geminiExpanded by remember { mutableStateOf(false) }
    var showKey by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("wf_stage2_online_panel"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Chọn nhà cung cấp Online",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = draft.onlineProvider == WorkflowOnlineProvider.KILO_FREE,
                onClick = { onEvent(WorkflowSetupUiEvent.SelectOnlineProvider(WorkflowOnlineProvider.KILO_FREE)) },
                leadingIcon = { Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text("Kilo Free (No Key)") },
                modifier = Modifier.testTag("wf_stage2_online_kilo"),
            )
            FilterChip(
                selected = draft.onlineProvider == WorkflowOnlineProvider.GEMINI_API,
                onClick = { onEvent(WorkflowSetupUiEvent.SelectOnlineProvider(WorkflowOnlineProvider.GEMINI_API)) },
                leadingIcon = { Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text("Gemini API (BYOK)") },
                modifier = Modifier.testTag("wf_stage2_online_gemini"),
            )
        }

        if (draft.onlineProvider == WorkflowOnlineProvider.KILO_FREE) {
            Surface(
                shape = NexoShapes.Control,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wf_stage2_kilo_config"),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Kilo Free · ~200 req/giờ · Không cần API Key",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        NexoTonalButton(
                            onClick = { onEvent(WorkflowSetupUiEvent.LoadKiloModels) },
                            enabled = !state.isLoadingKiloModels,
                            shape = NexoShapes.Control,
                            modifier = Modifier.testTag("wf_stage2_kilo_refresh_btn"),
                        ) {
                            if (state.isLoadingKiloModels) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Text("Tải model Free")
                        }
                    }
                    if (!state.kiloError.isNullOrBlank()) {
                        Text(
                            text = state.kiloError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    val selectedKilo = state.cachedKiloModels.firstOrNull { it.modelId == draft.kiloModelId }
                    val kiloLabel = selectedKilo?.let { "${it.displayName} (${it.modelId})" } ?: draft.kiloModelId
                    ExposedDropdownMenuBox(
                        expanded = kiloExpanded,
                        onExpandedChange = { kiloExpanded = it },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedTextField(
                            value = kiloLabel,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Model Kilo Free") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = kiloExpanded) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                .testTag("wf_stage2_kilo_dropdown"),
                        )
                        ExposedDropdownMenu(
                            expanded = kiloExpanded,
                            onDismissRequest = { kiloExpanded = false },
                        ) {
                            state.cachedKiloModels.forEach { opt ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(opt.displayName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(opt.modelId, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    },
                                    onClick = {
                                        kiloExpanded = false
                                        onEvent(WorkflowSetupUiEvent.SelectKiloModel(opt.modelId))
                                    },
                                    modifier = Modifier.testTag("wf_stage2_kilo_item_${opt.modelId}"),
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Surface(
                shape = NexoShapes.Control,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wf_stage2_gemini_config"),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = state.geminiApiKeyInput,
                        onValueChange = { onEvent(WorkflowSetupUiEvent.UpdateGeminiApiKeyInput(it)) },
                        label = { Text("Gemini API Key") },
                        placeholder = { Text("Dán API Key từ Google AI Studio…") },
                        singleLine = true,
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(
                                    imageVector = if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showKey) "Ẩn API Key" else "Hiện API Key",
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("wf_stage2_gemini_key_input"),
                    )
                    NexoTonalButton(
                        onClick = { onEvent(WorkflowSetupUiEvent.SaveAndLoadGeminiModels) },
                        enabled = !state.isLoadingGeminiModels && state.geminiApiKeyInput.isNotBlank(),
                        shape = NexoShapes.Control,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("wf_stage2_gemini_load_btn"),
                    ) {
                        if (state.isLoadingGeminiModels) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Text("Lưu Key & tải model Free")
                    }
                    if (!state.geminiError.isNullOrBlank()) {
                        Text(
                            text = state.geminiError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    val gModels = state.cachedGeminiModels
                    val selectedG = gModels.firstOrNull { it.modelId == draft.geminiModelId }
                    val gLabel = selectedG?.let { "${it.displayName} (${it.modelId})" }
                        ?: if (gModels.isEmpty()) draft.geminiModelId else draft.geminiModelId
                    ExposedDropdownMenuBox(
                        expanded = geminiExpanded && gModels.isNotEmpty(),
                        onExpandedChange = { if (gModels.isNotEmpty()) geminiExpanded = it },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedTextField(
                            value = gLabel,
                            onValueChange = {},
                            readOnly = true,
                            enabled = gModels.isNotEmpty(),
                            label = { Text("Model Gemini") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = geminiExpanded && gModels.isNotEmpty()) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = gModels.isNotEmpty())
                                .testTag("wf_stage2_gemini_dropdown"),
                        )
                        ExposedDropdownMenu(
                            expanded = geminiExpanded && gModels.isNotEmpty(),
                            onDismissRequest = { geminiExpanded = false },
                        ) {
                            gModels.forEach { opt ->
                                DropdownMenuItem(
                                    text = { Text("${opt.displayName} (${opt.modelId})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = {
                                        geminiExpanded = false
                                        onEvent(WorkflowSetupUiEvent.SelectGeminiModel(opt.modelId))
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // Disabled greyed-out Firebase AI Logic Beta scaffold
        Surface(
            shape = NexoShapes.Control,
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            modifier = Modifier
                .fillMaxWidth()
                .alpha(0.55f)
                .testTag("wf_stage2_firebase_beta_card"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = "Firebase AI Logic (App Check)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                NexoChip(text = "Beta", colors = palette.mutedChip)
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        TranslationStyleSelectorBlock(
            selectedPreset = draft.stylePreset,
            customInstruction = draft.customStyleInstruction,
            onSelectPreset = { onEvent(WorkflowSetupUiEvent.SelectStylePreset(it)) },
            onUpdateCustom = { onEvent(WorkflowSetupUiEvent.UpdateCustomStyleInstruction(it)) },
            tagPrefix = "wf_stage2_online",
        )

        WorkflowSwitchRow(
            title = "Tự chuyển về Offline nếu lỗi mạng / hết quota",
            subtitle = "Dùng model GGUF cục bộ nếu đã tải sẵn khi kết nối online gặp lỗi.",
            checked = draft.fallbackToOfflineOnError,
            onCheckedChange = { onEvent(WorkflowSetupUiEvent.SetFallbackToOffline(it)) },
            testTag = "wf_stage2_fallback_switch",
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranslationStyleSelectorBlock(
    selectedPreset: TranslationStylePreset,
    customInstruction: String,
    onSelectPreset: (TranslationStylePreset) -> Unit,
    onUpdateCustom: (String) -> Unit,
    tagPrefix: String,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Phong cách dịch phụ đề",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TranslationStylePreset.entries.forEach { preset ->
                FilterChip(
                    selected = selectedPreset == preset,
                    onClick = { onSelectPreset(preset) },
                    label = { Text(preset.toVietnameseLabel(), style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.testTag("${tagPrefix}_style_${preset.name.lowercase(Locale.US)}"),
                )
            }
        }
        OutlinedTextField(
            value = customInstruction,
            onValueChange = onUpdateCustom,
            label = { Text("Ghi chú phong cách tùy chỉnh (tùy chọn)") },
            placeholder = { Text("VD: Xưng ta - ngươi, gọn lời, văn nói tự nhiên…") },
            minLines = 2,
            maxLines = 3,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${tagPrefix}_custom_style_input"),
        )
    }
}

private fun TranslationStylePreset.toVietnameseLabel(): String = when (this) {
    TranslationStylePreset.NATURAL -> "Tự nhiên"
    TranslationStylePreset.STORYTELLING -> "Kể chuyện"
    TranslationStylePreset.HISTORICAL -> "Cổ trang"
    TranslationStylePreset.DRAMATIC -> "Phim ảnh"
    TranslationStylePreset.FORMAL -> "Trang trọng"
    TranslationStylePreset.CUSTOM -> "Tùy chỉnh"
}
