package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.feature.dubbing.impl.R
import com.nexo.transvideo.feature.dubbing.impl.studio.sheets.StudioRightSheet

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RetranslateSelectedDialog(
    selectedCount: Int,
    activeProvider: TranslationProvider,
    hasGeminiApiKey: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (providerOverride: TranslationProvider?, customInstruction: String?) -> Unit,
) {
    var selectedOverride by remember { mutableStateOf<TranslationProvider?>(null) }
    var customNote by remember { mutableStateOf("") }

    StudioRightSheet(
        title = stringResource(R.string.dubbing_retranslate_dialog_title, selectedCount),
        sheetTestTag = "retranslate_selected_dialog",
        onDismiss = onDismiss,
        footer = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("retranslate_cancel_button"),
                ) {
                    Text(stringResource(R.string.dubbing_cancel))
                }
                Spacer(Modifier.width(4.dp))
                Button(
                    onClick = {
                        onConfirm(selectedOverride, customNote.trim().ifBlank { null })
                    },
                    modifier = Modifier.testTag("retranslate_confirm_button"),
                ) {
                    Text(stringResource(R.string.dubbing_retranslate_confirm))
                }
            }
        },
    ) {
        Text(
            text = stringResource(R.string.dubbing_retranslate_dialog_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text(
            text = stringResource(R.string.dubbing_retranslate_provider_label),
            style = MaterialTheme.typography.labelMedium,
        )

        val defaultSuffix = when (activeProvider) {
            TranslationProvider.GEMINI_API -> " (Gemini)"
            TranslationProvider.KILO_FREE -> " (Kilo Free)"
            TranslationProvider.AUTO_SMART -> " (Tự động)"
            else -> " (Offline)"
        }
        val options = listOf(
            Triple<TranslationProvider?, String, Pair<Boolean, String>>(
                null,
                stringResource(R.string.dubbing_retranslate_provider_default) + defaultSuffix,
                true to "retranslate_provider_default",
            ),
            Triple(
                TranslationProvider.KILO_FREE,
                stringResource(R.string.dubbing_retranslate_provider_kilo),
                true to "retranslate_provider_kilo",
            ),
            Triple(
                TranslationProvider.GEMINI_API,
                stringResource(R.string.dubbing_retranslate_provider_gemini),
                hasGeminiApiKey to "retranslate_provider_gemini",
            ),
            Triple(
                TranslationProvider.OFFLINE_LLAMA,
                stringResource(R.string.dubbing_retranslate_provider_offline),
                true to "retranslate_provider_offline",
            ),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEach { (provider, label, enabledAndTag) ->
                val (isEnabled, tag) = enabledAndTag
                FilterChip(
                    selected = selectedOverride == provider,
                    onClick = { selectedOverride = provider },
                    enabled = isEnabled,
                    label = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier.testTag(tag),
                )
            }
        }

        OutlinedTextField(
            value = customNote,
            onValueChange = { if (it.length <= 240) customNote = it },
            label = { Text(stringResource(R.string.dubbing_retranslate_note_label)) },
            placeholder = { Text(stringResource(R.string.dubbing_retranslate_note_hint)) },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("retranslate_note_input"),
        )
    }
}
