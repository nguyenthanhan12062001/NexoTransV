package com.nexo.tts.feature.models

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.tts.core.data.ModelInstallState
import com.nexo.tts.core.model.ModelInstallStatus
import com.nexo.tts.core.model.SynthesisState
import com.nexo.tts.core.model.VoiceProfile
import com.nexo.tts.core.nativetts.PlaybackUiState
import com.nexo.tts.core.ui.R
import com.nexo.tts.core.ui.components.AcousticWaveCanvas
import com.nexo.tts.core.ui.components.NexoEmptyState
import com.nexo.tts.core.ui.components.NexoFilterPill
import com.nexo.tts.core.ui.components.NexoSearchField
import com.nexo.tts.core.ui.components.NexoVoiceAvatar
import com.nexo.tts.core.ui.theme.LocalNexoColors

private enum class VoicePickerFilter { ALL, CLONED, VIETNAM, MALE, FEMALE, FAVORITES }

@Composable
fun VoicePickerScreen(
  voices: List<VoiceProfile>,
  selectedVoiceId: String,
  modelStates: Map<String, ModelInstallState>,
  onlineConfigured: Boolean,
  synthesisState: SynthesisState,
  playback: PlaybackUiState,
  onSelectVoice: (VoiceProfile) -> Unit,
  onToggleFavorite: (String) -> Unit,
  onPreviewVoice: (VoiceProfile) -> Unit,
  onTogglePreviewPlayPause: () -> Unit,
  onOpenModels: () -> Unit,
  onOpenOnlineConfig: () -> Unit,
  onDeleteClonedVoice: ((VoiceProfile) -> Unit)? = null,
  onNavigateBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onNavigateBack)

  var search by remember { mutableStateOf("") }
  var filter by remember { mutableStateOf(VoicePickerFilter.ALL) }
  var lastPreviewVoice by remember {
    mutableStateOf<VoiceProfile?>(voices.firstOrNull { it.id == selectedVoiceId } ?: voices.firstOrNull())
  }

  val filtered = remember(voices, search, filter) {
    voices.filter { v ->
      val matchFilter = when (filter) {
        VoicePickerFilter.ALL -> true
        VoicePickerFilter.CLONED -> v.isCloned
        VoicePickerFilter.VIETNAM -> v.languageCode.equals("vi", ignoreCase = true)
        VoicePickerFilter.MALE -> v.gender.equals("Nam", ignoreCase = true)
        VoicePickerFilter.FEMALE -> v.gender.equals("Nữ", ignoreCase = true)
        VoicePickerFilter.FAVORITES -> v.isFavorite
      }
      val matchSearch = search.isBlank() ||
        v.name.contains(search, ignoreCase = true) ||
        v.languageLabel.contains(search, ignoreCase = true) ||
        v.styleTag.contains(search, ignoreCase = true)
      matchFilter && matchSearch
    }
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    containerColor = MaterialTheme.colorScheme.background,
    bottomBar = {
      VoicePickerPreviewBottomBar(
        previewVoice = lastPreviewVoice,
        synthesisState = synthesisState,
        playback = playback,
        onPlayOrPreview = {
          if (playback.currentFilePath != null) {
            onTogglePreviewPlayPause()
          } else {
            lastPreviewVoice?.let(onPreviewVoice)
          }
        },
        modifier = Modifier.navigationBarsPadding(),
      )
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .padding(innerPadding)
        .padding(horizontal = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        IconButton(
          onClick = onNavigateBack,
          modifier = Modifier.testTag("voice_picker_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(R.string.cd_back),
          )
        }
        Text(
          text = stringResource(R.string.picker_title),
          style = MaterialTheme.typography.titleLarge,
          modifier = Modifier.weight(1f),
        )
      }

      NexoSearchField(
        value = search,
        onValueChange = { search = it },
        placeholder = stringResource(R.string.picker_search_hint),
        testTag = "voice_picker_search",
      )

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        NexoFilterPill(
          selected = filter == VoicePickerFilter.ALL,
          label = stringResource(R.string.picker_filter_all),
          onClick = { filter = VoicePickerFilter.ALL },
        )
        NexoFilterPill(
          selected = filter == VoicePickerFilter.CLONED,
          label = stringResource(R.string.picker_filter_cloned),
          onClick = { filter = VoicePickerFilter.CLONED },
          modifier = Modifier.testTag("voice_picker_filter_cloned"),
        )
        NexoFilterPill(
          selected = filter == VoicePickerFilter.VIETNAM,
          label = stringResource(R.string.picker_filter_vietnam),
          onClick = { filter = VoicePickerFilter.VIETNAM },
        )
        NexoFilterPill(
          selected = filter == VoicePickerFilter.MALE,
          label = stringResource(R.string.picker_filter_male),
          onClick = { filter = VoicePickerFilter.MALE },
        )
        NexoFilterPill(
          selected = filter == VoicePickerFilter.FEMALE,
          label = stringResource(R.string.picker_filter_female),
          onClick = { filter = VoicePickerFilter.FEMALE },
        )
        NexoFilterPill(
          selected = filter == VoicePickerFilter.FAVORITES,
          label = stringResource(R.string.picker_filter_favorites),
          onClick = { filter = VoicePickerFilter.FAVORITES },
        )
      }

      if (filtered.isEmpty()) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          NexoEmptyState(
            icon = Icons.Outlined.RecordVoiceOver,
            title = stringResource(R.string.picker_title),
            body = stringResource(R.string.picker_search_hint),
          )
        }
      } else {
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
          val columns = when {
            maxWidth >= 840.dp -> 4
            maxWidth >= 600.dp -> 3
            maxWidth >= 320.dp -> 2
            else -> 1
          }
          LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            items(filtered, key = { it.id }) { voice ->
              val isSelected = voice.id == selectedVoiceId
              val isReady = if (voice.isOnline) {
                onlineConfigured
              } else {
                modelStates[voice.modelId]?.status == ModelInstallStatus.INSTALLED
              }
              VoiceGridCard(
                voice = voice,
                isSelected = isSelected,
                isReady = isReady,
                onSelect = {
                  onSelectVoice(voice)
                  onNavigateBack()
                },
                onToggleFavorite = { onToggleFavorite(voice.id) },
                onPreview = {
                  lastPreviewVoice = voice
                  onPreviewVoice(voice)
                },
                onOpenSetup = {
                  if (voice.isOnline) onOpenOnlineConfig() else onOpenModels()
                },
                onDelete = if (voice.isCloned && onDeleteClonedVoice != null) {
                  { onDeleteClonedVoice(voice) }
                } else {
                  null
                },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun VoiceGridCard(
  voice: VoiceProfile,
  isSelected: Boolean,
  isReady: Boolean,
  onSelect: () -> Unit,
  onToggleFavorite: () -> Unit,
  onPreview: () -> Unit,
  onOpenSetup: () -> Unit,
  onDelete: (() -> Unit)?,
) {
  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 186.dp)
      .clip(RoundedCornerShape(18.dp))
      .clickable(onClick = onSelect)
      .testTag("voice_card_${voice.id}"),
    shape = RoundedCornerShape(18.dp),
    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surface,
    border = BorderStroke(
      width = if (isSelected) 1.75.dp else 1.dp,
      color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
    ),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (onDelete != null) {
          IconButton(
            onClick = onDelete,
            modifier = Modifier.testTag("voice_picker_delete_${voice.id}"),
          ) {
            Icon(
              imageVector = Icons.Outlined.DeleteOutline,
              contentDescription = stringResource(R.string.action_delete),
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(18.dp),
            )
          }
        } else {
          Spacer(Modifier.size(36.dp))
        }

        IconButton(onClick = onToggleFavorite) {
          Icon(
            imageVector = if (voice.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            contentDescription = stringResource(R.string.cd_favorite),
            tint = if (voice.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
          )
        }
      }

      NexoVoiceAvatar(
        name = voice.name,
        isOnline = voice.isOnline,
        isCloned = voice.isCloned,
        size = 54.dp,
      )

      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = voice.name,
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          textAlign = TextAlign.Center,
        )
        Text(
          text = voice.languageLabel,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          textAlign = TextAlign.Center,
        )
        Text(
          text = voice.styleTag,
          style = MaterialTheme.typography.labelSmall,
          color = LocalNexoColors.current.mutedText,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          textAlign = TextAlign.Center,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (isSelected) {
          Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp),
          )
        } else if (!isReady) {
          TextButton(onClick = onOpenSetup) {
            Text(
              text = stringResource(if (voice.isOnline) R.string.picker_status_unconfigured else R.string.picker_status_missing),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.error,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        } else {
          Text(
            text = stringResource(R.string.picker_status_installed),
            style = MaterialTheme.typography.labelSmall,
            color = LocalNexoColors.current.success,
          )
        }

        if (isReady) {
          Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .size(38.dp)
              .clip(CircleShape)
              .clickable(onClick = onPreview),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = stringResource(R.string.studio_preview_voice),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun VoicePickerPreviewBottomBar(
  previewVoice: VoiceProfile?,
  synthesisState: SynthesisState,
  playback: PlaybackUiState,
  onPlayOrPreview: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val isBusy = synthesisState is SynthesisState.Preparing ||
    synthesisState is SynthesisState.Processing ||
    synthesisState is SynthesisState.Finalizing

  val statusText = when {
    isBusy -> stringResource(R.string.picker_preview_loading)
    synthesisState is SynthesisState.Failed -> synthesisState.message
    playback.isPlaying -> stringResource(R.string.picker_preview_playing, playback.title.ifBlank { previewVoice?.name.orEmpty() })
    previewVoice != null -> previewVoice.name
    else -> stringResource(R.string.picker_preview_idle)
  }

  Surface(
    modifier = modifier.fillMaxWidth(),
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        modifier = Modifier
          .size(48.dp)
          .clip(CircleShape)
          .clickable(enabled = !isBusy && previewVoice != null, onClick = onPlayOrPreview)
          .testTag("voice_picker_preview_bar_play"),
      ) {
        Box(contentAlignment = Alignment.Center) {
          if (isBusy) {
            CircularProgressIndicator(
              modifier = Modifier.size(22.dp),
              strokeWidth = 2.dp,
              color = MaterialTheme.colorScheme.onPrimary,
            )
          } else {
            Icon(
              imageVector = if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
              contentDescription = stringResource(R.string.studio_preview_voice),
              modifier = Modifier.size(26.dp),
            )
          }
        }
      }

      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
          text = stringResource(R.string.picker_preview_bar_title),
          style = MaterialTheme.typography.labelMedium,
          color = LocalNexoColors.current.mutedText,
        )
        Text(
          text = statusText,
          style = MaterialTheme.typography.bodySmall,
          color = if (synthesisState is SynthesisState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        AcousticWaveCanvas(
          isActive = isBusy || playback.isPlaying,
          barCount = 28,
          modifier = Modifier
            .fillMaxWidth()
            .height(22.dp),
        )
      }
    }
  }
}
