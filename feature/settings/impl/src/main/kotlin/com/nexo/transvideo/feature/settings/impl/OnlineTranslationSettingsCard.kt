package com.nexo.transvideo.feature.settings.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.OnlineGeminiModelOption
import com.nexo.transvideo.core.model.OnlineKiloModelOption
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TranslationStylePreset
import com.nexo.transvideo.core.translate.OkHttpKiloModelCatalogGateway
import com.nexo.transvideo.core.ui.components.NexoChip
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun OnlineModelsSectionContent(
    state: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit,
) {
    val palette = NexoTheme.colors
    val onlineCfg = state.settings.onlineTranslation
    var showApiKey by remember { mutableStateOf(false) }
    var modelDropdownExpanded by remember { mutableStateOf(false) }
    var kiloDropdownExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_online_models_group"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Cloud,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.settings_models_group_online),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        // Translation provider selector (Offline, Kilo Free, Gemini API, Auto Smart)
        Text(
            text = stringResource(R.string.settings_translation_source_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val activeProviders = listOf(
                Triple(TranslationProvider.OFFLINE_LLAMA, R.string.settings_provider_offline, Icons.Default.Memory),
                Triple(TranslationProvider.KILO_FREE, R.string.settings_provider_kilo, Icons.Default.Bolt),
                Triple(TranslationProvider.GEMINI_API, R.string.settings_provider_gemini, Icons.Default.Cloud),
                Triple(TranslationProvider.AUTO_SMART, R.string.settings_provider_auto, Icons.Default.AutoAwesome),
            )
            activeProviders.forEach { (provider, labelRes, icon) ->
                FilterChip(
                    selected = onlineCfg.provider == provider,
                    onClick = { onEvent(SettingsUiEvent.SelectTranslationProvider(provider)) },
                    leadingIcon = {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier.testTag("settings_provider_${provider.name.lowercase(Locale.US)}"),
                )
            }
        }

        // Option K: Kilo Free (No API Key)
        Surface(
            shape = NexoShapes.Control,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(
                width = 1.dp,
                color = if (onlineCfg.provider == TranslationProvider.KILO_FREE) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_kilo_free_card"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Bolt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.settings_kilo_section_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    NexoChip(
                        text = stringResource(R.string.settings_kilo_badge_free),
                        colors = palette.activeChip,
                    )
                }
                Text(
                    text = stringResource(R.string.settings_kilo_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                NexoTonalButton(
                    onClick = { onEvent(SettingsUiEvent.LoadKiloModels) },
                    enabled = !state.isLoadingKiloModels,
                    shape = NexoShapes.Control,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_kilo_load_models_button"),
                ) {
                    if (state.isLoadingKiloModels) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_kilo_loading_models))
                    } else {
                        Icon(
                            imageVector = Icons.Default.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_kilo_load_models))
                    }
                }
                if (!state.kiloModelsError.isNullOrBlank()) {
                    Text(
                        text = state.kiloModelsError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("settings_kilo_error_text"),
                    )
                }
                val kiloModels: List<OnlineKiloModelOption> =
                    onlineCfg.cachedKiloModels.ifEmpty { OkHttpKiloModelCatalogGateway.FALLBACK_MODELS }
                val selectedKilo = kiloModels.firstOrNull { it.modelId == onlineCfg.kiloModelId }
                val kiloDisplay = selectedKilo?.let { "${it.displayName} (${it.modelId})" } ?: onlineCfg.kiloModelId
                ExposedDropdownMenuBox(
                    expanded = kiloDropdownExpanded,
                    onExpandedChange = { kiloDropdownExpanded = it },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = kiloDisplay,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.settings_kilo_model_dropdown_label)) },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = kiloDropdownExpanded)
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                            .testTag("settings_kilo_model_dropdown"),
                    )
                    ExposedDropdownMenu(
                        expanded = kiloDropdownExpanded,
                        onDismissRequest = { kiloDropdownExpanded = false },
                    ) {
                        kiloModels.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = option.displayName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = option.modelId,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                },
                                onClick = {
                                    kiloDropdownExpanded = false
                                    onEvent(SettingsUiEvent.SelectKiloModel(option.modelId))
                                },
                                modifier = Modifier.testTag("settings_kilo_model_item_${option.modelId}"),
                            )
                        }
                    }
                }
            }
        }

        // Option A: Gemini API (BYOK)
        Surface(
            shape = NexoShapes.Control,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(
                width = 1.dp,
                color = if (onlineCfg.provider == TranslationProvider.GEMINI_API) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_gemini_byok_card"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.settings_gemini_section_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.settings.hasGeminiApiKey) {
                        NexoChip(
                            text = "Key ✓",
                            colors = palette.activeChip,
                        )
                    }
                }

                OutlinedTextField(
                    value = state.geminiApiKeyInput,
                    onValueChange = { onEvent(SettingsUiEvent.UpdateGeminiApiKeyInput(it)) },
                    label = { Text(stringResource(R.string.settings_gemini_key_label)) },
                    placeholder = { Text(stringResource(R.string.settings_gemini_key_placeholder)) },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { showApiKey = !showApiKey },
                                modifier = Modifier.testTag("settings_gemini_key_toggle_visibility"),
                            ) {
                                Icon(
                                    imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = stringResource(
                                        if (showApiKey) R.string.settings_gemini_key_hide_cd
                                        else R.string.settings_gemini_key_show_cd
                                    ),
                                )
                            }
                            if (state.geminiApiKeyInput.isNotBlank() || state.settings.hasGeminiApiKey) {
                                IconButton(
                                    onClick = { onEvent(SettingsUiEvent.ClearGeminiApiKey) },
                                    modifier = Modifier.testTag("settings_gemini_key_clear_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = stringResource(R.string.settings_gemini_key_clear_cd),
                                    )
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_gemini_api_key_input"),
                )

                NexoTonalButton(
                    onClick = { onEvent(SettingsUiEvent.SaveAndLoadGeminiModels) },
                    enabled = !state.isLoadingGeminiModels && state.geminiApiKeyInput.isNotBlank(),
                    shape = NexoShapes.Control,
                    containerColor = palette.primaryFill,
                    contentColor = palette.onPrimaryFill,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_gemini_load_models_button"),
                ) {
                    if (state.isLoadingGeminiModels) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = palette.onPrimaryFill,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_gemini_loading_models))
                    } else {
                        Icon(
                            imageVector = Icons.Default.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_gemini_load_models))
                    }
                }

                if (!state.geminiModelsError.isNullOrBlank()) {
                    Text(
                        text = state.geminiModelsError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("settings_gemini_error_text"),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_gemini_only_free_title),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.settings_gemini_only_free_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = onlineCfg.onlyFreeModels,
                        onCheckedChange = { onEvent(SettingsUiEvent.SetOnlyFreeGeminiModels(it)) },
                        modifier = Modifier.testTag("settings_gemini_only_free_switch"),
                    )
                }

                // Dynamic dropdown for loaded Gemini free models
                val modelsList: List<OnlineGeminiModelOption> = onlineCfg.cachedGeminiModels
                val selectedOption = modelsList.firstOrNull { it.modelId == onlineCfg.geminiModelId }
                val dropdownDisplayText = selectedOption?.let {
                    "${it.displayName} (${it.modelId})"
                } ?: if (modelsList.isEmpty()) {
                    stringResource(R.string.settings_gemini_model_empty_hint)
                } else {
                    onlineCfg.geminiModelId
                }

                ExposedDropdownMenuBox(
                    expanded = modelDropdownExpanded && modelsList.isNotEmpty(),
                    onExpandedChange = { expand ->
                        if (modelsList.isNotEmpty()) {
                            modelDropdownExpanded = expand
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = dropdownDisplayText,
                        onValueChange = {},
                        readOnly = true,
                        enabled = modelsList.isNotEmpty(),
                        label = { Text(stringResource(R.string.settings_gemini_model_dropdown_label)) },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(
                                expanded = modelDropdownExpanded && modelsList.isNotEmpty(),
                            )
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = modelsList.isNotEmpty())
                            .testTag("settings_gemini_model_dropdown"),
                    )
                    ExposedDropdownMenu(
                        expanded = modelDropdownExpanded && modelsList.isNotEmpty(),
                        onDismissRequest = { modelDropdownExpanded = false },
                    ) {
                        modelsList.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = option.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = option.modelId,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (option.isFreeTierFriendly) {
                                            NexoChip(
                                                text = stringResource(R.string.settings_gemini_model_free_badge),
                                                colors = palette.activeChip,
                                            )
                                        }
                                    }
                                },
                                onClick = {
                                    modelDropdownExpanded = false
                                    onEvent(SettingsUiEvent.SelectGeminiModel(option.modelId))
                                },
                                modifier = Modifier.testTag("settings_gemini_model_item_${option.modelId}"),
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Translation style customization (presets + custom instruction)
                Text(
                    text = stringResource(R.string.settings_style_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TranslationStylePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = onlineCfg.stylePreset == preset,
                            onClick = { onEvent(SettingsUiEvent.SelectTranslationStyle(preset)) },
                            label = {
                                Text(
                                    text = stringResource(preset.toLabelRes()),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            modifier = Modifier.testTag("settings_style_${preset.name.lowercase(Locale.US)}"),
                        )
                    }
                }

                OutlinedTextField(
                    value = onlineCfg.customStyleInstruction,
                    onValueChange = { onEvent(SettingsUiEvent.UpdateCustomStyleInstruction(it)) },
                    label = { Text(stringResource(R.string.settings_style_custom_label)) },
                    placeholder = { Text(stringResource(R.string.settings_style_custom_placeholder)) },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_style_custom_input"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_gemini_fallback_title),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.settings_gemini_fallback_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = onlineCfg.fallbackToOfflineOnError,
                        onCheckedChange = { onEvent(SettingsUiEvent.SetFallbackToOfflineOnError(it)) },
                        modifier = Modifier.testTag("settings_gemini_fallback_switch"),
                    )
                }
            }
        }

        // Option B: Firebase AI Logic scaffold (greyed out, disabled, Beta badge)
        Surface(
            shape = NexoShapes.Control,
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier
                .fillMaxWidth()
                .alpha(0.55f)
                .testTag("settings_firebase_ai_beta_card"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.settings_firebase_ai_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    NexoChip(
                        text = stringResource(R.string.settings_firebase_ai_beta_badge),
                        colors = palette.mutedChip,
                        modifier = Modifier.testTag("settings_firebase_ai_beta_badge"),
                    )
                }
                Text(
                    text = stringResource(R.string.settings_firebase_ai_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.settings_firebase_ai_title),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                    )
                    Switch(
                        checked = false,
                        onCheckedChange = {},
                        enabled = false,
                        modifier = Modifier.testTag("settings_firebase_ai_beta_switch"),
                    )
                }
            }
        }
    }
}

@StringRes
private fun TranslationStylePreset.toLabelRes(): Int = when (this) {
    TranslationStylePreset.NATURAL -> R.string.settings_style_natural
    TranslationStylePreset.STORYTELLING -> R.string.settings_style_storytelling
    TranslationStylePreset.HISTORICAL -> R.string.settings_style_historical
    TranslationStylePreset.DRAMATIC -> R.string.settings_style_dramatic
    TranslationStylePreset.FORMAL -> R.string.settings_style_formal
    TranslationStylePreset.CUSTOM -> R.string.settings_style_custom
}
