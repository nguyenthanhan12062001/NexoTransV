package com.nexo.tts.feature.models

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.tts.core.data.ModelInstallState
import com.nexo.tts.core.model.ModelInstallStatus
import com.nexo.tts.core.model.VoiceProfile
import com.nexo.tts.core.ui.R

private enum class VoiceGenderFilter { ALL, FEMALE, MALE, FAVORITES }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePickerBottomSheet(
  voices: List<VoiceProfile>,
  selectedVoiceId: String,
  modelStates: Map<String, ModelInstallState>,
  onlineConfigured: Boolean,
  onSelectVoice: (VoiceProfile) -> Unit,
  onToggleFavorite: (String) -> Unit,
  onPreviewVoice: (VoiceProfile) -> Unit,
  onOpenModels: () -> Unit,
  onOpenOnlineConfig: () -> Unit,
  onDismiss: () -> Unit,
  onDeleteClonedVoice: ((VoiceProfile) -> Unit)? = null,
) {
  var search by remember { mutableStateOf("") }
  var filter by remember { mutableStateOf(VoiceGenderFilter.ALL) }

  val filtered = remember(voices, search, filter) {
    voices.filter { v ->
      val matchFilter = when (filter) {
        VoiceGenderFilter.ALL -> true
        VoiceGenderFilter.FEMALE -> v.gender.equals("Nữ", ignoreCase = true)
        VoiceGenderFilter.MALE -> v.gender.equals("Nam", ignoreCase = true)
        VoiceGenderFilter.FAVORITES -> v.isFavorite
      }
      val matchSearch = search.isBlank() ||
        v.name.contains(search, ignoreCase = true) ||
        v.languageLabel.contains(search, ignoreCase = true) ||
        v.styleTag.contains(search, ignoreCase = true)
      matchFilter && matchSearch
    }
  }

  ModalBottomSheet(onDismissRequest = onDismiss) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(stringResource(R.string.picker_title), style = MaterialTheme.typography.titleMedium)

      OutlinedTextField(
        value = search,
        onValueChange = { search = it },
        placeholder = { Text(stringResource(R.string.picker_search_hint)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("voice_picker_search"),
      )

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
          selected = filter == VoiceGenderFilter.ALL,
          onClick = { filter = VoiceGenderFilter.ALL },
          label = { Text(stringResource(R.string.picker_filter_all)) },
        )
        FilterChip(
          selected = filter == VoiceGenderFilter.FEMALE,
          onClick = { filter = VoiceGenderFilter.FEMALE },
          label = { Text(stringResource(R.string.picker_filter_female)) },
        )
        FilterChip(
          selected = filter == VoiceGenderFilter.MALE,
          onClick = { filter = VoiceGenderFilter.MALE },
          label = { Text(stringResource(R.string.picker_filter_male)) },
        )
        FilterChip(
          selected = filter == VoiceGenderFilter.FAVORITES,
          onClick = { filter = VoiceGenderFilter.FAVORITES },
          label = { Text(stringResource(R.string.picker_filter_favorites)) },
        )
      }

      LazyColumn(
        modifier = Modifier.fillMaxWidth().height(360.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        items(filtered, key = { it.id }) { voice ->
          val isSelected = voice.id == selectedVoiceId
          val isReady = if (voice.isOnline) {
            onlineConfigured
          } else {
            modelStates[voice.modelId]?.status == ModelInstallStatus.INSTALLED
          }

          Surface(
            modifier = Modifier
              .fillMaxWidth()
              .clickable {
                onSelectVoice(voice)
                onDismiss()
              },
            shape = RoundedCornerShape(14.dp),
            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(voice.name, style = MaterialTheme.typography.titleSmall)
                Text(
                  text = "${voice.languageLabel} · ${voice.styleTag}",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val statusText = when {
                  isReady -> stringResource(R.string.picker_status_installed)
                  voice.isOnline -> stringResource(R.string.picker_status_unconfigured)
                  else -> stringResource(R.string.picker_status_missing)
                }
                Text(
                  text = statusText,
                  style = MaterialTheme.typography.labelMedium,
                  color = if (isReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
              }

              if (!isReady) {
                TextButton(
                  onClick = {
                    onDismiss()
                    if (voice.isOnline) onOpenOnlineConfig() else onOpenModels()
                  },
                ) {
                  Text(
                    stringResource(
                      if (voice.isOnline) R.string.action_configure_online else R.string.action_open_models,
                    ),
                  )
                }
              } else {
                OutlinedButton(onClick = { onPreviewVoice(voice) }) {
                  Text(stringResource(R.string.studio_preview_voice))
                }
              }

              if (voice.isCloned && onDeleteClonedVoice != null) {
                IconButton(
                  onClick = { onDeleteClonedVoice(voice) },
                  modifier = Modifier.testTag("voice_picker_delete_${voice.id}"),
                ) {
                  Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(R.string.action_delete),
                    tint = MaterialTheme.colorScheme.error,
                  )
                }
              }

              IconButton(onClick = { onToggleFavorite(voice.id) }) {
                Icon(
                  imageVector = if (voice.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                  contentDescription = stringResource(R.string.cd_favorite),
                  tint = if (voice.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }

              if (isSelected) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
              }
            }
          }
        }
      }
      Spacer(Modifier.height(12.dp))
    }
  }
}
