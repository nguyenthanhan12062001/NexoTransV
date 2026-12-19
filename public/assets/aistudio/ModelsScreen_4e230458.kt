package com.nexo.tts.feature.models

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.tts.core.data.ModelInstallState
import com.nexo.tts.core.model.EngineType
import com.nexo.tts.core.model.ModelInstallStatus
import com.nexo.tts.core.ui.R
import com.nexo.tts.core.ui.components.NexoSearchField
import com.nexo.tts.core.ui.components.formatFileSize
import com.nexo.tts.core.ui.theme.LocalNexoColors
import com.nexo.tts.core.ui.theme.NexoMonoTextStyle
import com.nexo.tts.core.ui.theme.SpaceGroteskFontFamily
import kotlin.math.roundToInt

private enum class ModelEngineTab { PIPER, KOKORO, VIENEU }

@Composable
fun ModelsScreen(
  viewModel: ModelsViewModel,
  onNavigateBack: () -> Unit = {},
  showBackButton: Boolean = false,
  modifier: Modifier = Modifier,
) {
  if (showBackButton) {
    BackHandler(onBack = onNavigateBack)
  }

  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val snackbarHostState = remember { SnackbarHostState() }
  var importTargetModelId by remember { mutableStateOf<String?>(null) }
  var deleteTarget by remember { mutableStateOf<ModelInstallState?>(null) }
  var showSearch by rememberSaveable { mutableStateOf(false) }
  var searchQuery by rememberSaveable { mutableStateOf("") }
  var selectedTab by rememberSaveable { mutableStateOf(ModelEngineTab.PIPER) }
  var showImportTargetDialog by remember { mutableStateOf(false) }

  val modelFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
    val targetId = importTargetModelId
    if (targetId != null && uris.isNotEmpty()) {
      viewModel.importLocalFiles(targetId, uris)
    }
    importTargetModelId = null
  }

  LaunchedEffect(state.statusMessage) {
    state.statusMessage?.let {
      snackbarHostState.showSnackbar(it)
      viewModel.clearMessage()
    }
  }

  val availableModels = remember(state.models) {
    state.models.filter { it.spec.isAvailable }
  }

  val availableTabs = remember(availableModels) {
    ModelEngineTab.entries.filter { tab ->
      availableModels.any { m ->
        when (tab) {
          ModelEngineTab.PIPER -> m.spec.engine == EngineType.PIPER
          ModelEngineTab.KOKORO -> m.spec.engine == EngineType.KOKORO
          ModelEngineTab.VIENEU -> m.spec.engine == EngineType.VIENEU_NANO ||
            m.spec.engine == EngineType.VIENEU_TURBO ||
            m.spec.engine == EngineType.VIENEU_TURBO_ONNX
        }
      }
    }
  }

  val activeTab = if (selectedTab in availableTabs) selectedTab else availableTabs.firstOrNull() ?: ModelEngineTab.PIPER

  val displayedModels = remember(availableModels, activeTab, searchQuery) {
    if (searchQuery.isNotBlank()) {
      availableModels.filter {
        it.spec.name.contains(searchQuery, ignoreCase = true) ||
          it.spec.languageLabel.contains(searchQuery, ignoreCase = true) ||
          it.spec.description.contains(searchQuery, ignoreCase = true)
      }
    } else {
      availableModels.filter { m ->
        when (activeTab) {
          ModelEngineTab.PIPER -> m.spec.engine == EngineType.PIPER
          ModelEngineTab.KOKORO -> m.spec.engine == EngineType.KOKORO
          ModelEngineTab.VIENEU -> m.spec.engine == EngineType.VIENEU_NANO ||
            m.spec.engine == EngineType.VIENEU_TURBO ||
            m.spec.engine == EngineType.VIENEU_TURBO_ONNX
        }
      }
    }
  }

  val totalCount = availableModels.size
  val installedCount = availableModels.count { it.status == ModelInstallStatus.INSTALLED }
  val remainingCount = (totalCount - installedCount).coerceAtLeast(0)

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    snackbarHost = { SnackbarHost(snackbarHostState) },
    containerColor = MaterialTheme.colorScheme.background,
  ) { innerPadding ->
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .padding(innerPadding),
      contentAlignment = Alignment.TopCenter,
    ) {
      val useTwoCols = maxWidth >= 720.dp
      val horizontalPad = if (useTwoCols) 20.dp else 16.dp

      Column(
        modifier = Modifier
          .widthIn(max = 1120.dp)
          .fillMaxSize()
          .padding(horizontal = horizontalPad, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
          ) {
            if (showBackButton) {
              IconButton(
                onClick = onNavigateBack,
                modifier = Modifier.testTag("models_back_button"),
              ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
              }
            }
            Column {
              Text(
                text = stringResource(R.string.nav_models),
                style = MaterialTheme.typography.headlineSmall,
              )
              Text(
                text = stringResource(R.string.models_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = LocalNexoColors.current.mutedText,
              )
            }
          }
          IconButton(
            onClick = {
              showSearch = !showSearch
              if (!showSearch) searchQuery = ""
            },
            modifier = Modifier.testTag("models_search_button"),
          ) {
            Icon(
              imageVector = Icons.Filled.Search,
              contentDescription = stringResource(R.string.models_search_hint),
              tint = if (showSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        AnimatedVisibility(visible = showSearch) {
          NexoSearchField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = stringResource(R.string.models_search_hint),
            testTag = "models_search_input",
          )
        }

        // Segmented Engine Selector
        if (availableTabs.isNotEmpty() && searchQuery.isBlank()) {
          Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          ) {
            Row(
              modifier = Modifier.padding(4.dp),
              horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              availableTabs.forEach { tab ->
                val isSelected = tab == activeTab
                val label = when (tab) {
                  ModelEngineTab.PIPER -> stringResource(R.string.models_tab_piper)
                  ModelEngineTab.KOKORO -> stringResource(R.string.models_tab_kokoro)
                  ModelEngineTab.VIENEU -> stringResource(R.string.models_tab_vieneu)
                }
                Surface(
                  modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { selectedTab = tab }
                    .testTag("models_tab_${tab.name.lowercase()}"),
                  shape = RoundedCornerShape(12.dp),
                  color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
                  contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                  Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                    Text(
                      text = label,
                      style = MaterialTheme.typography.labelLarge,
                      maxLines = 1,
                    )
                  }
                }
              }
            }
          }
        }

        LazyColumn(
          modifier = Modifier.weight(1f).fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          if (useTwoCols) {
            val rows = displayedModels.chunked(2)
            items(rows, key = { row -> "row_" + row.joinToString("_") { it.spec.id } }) { rowItems ->
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
              ) {
                rowItems.forEach { item ->
                  ModelCard(
                    item = item,
                    fillHeight = true,
                    onDownload = { viewModel.downloadModel(item.spec.id) },
                    onCancel = { viewModel.cancelDownload(item.spec.id) },
                    onImportLocal = {
                      importTargetModelId = item.spec.id
                      modelFilePicker.launch(arrayOf("*/*"))
                    },
                    onDelete = { deleteTarget = item },
                    modifier = Modifier
                      .weight(1f)
                      .fillMaxHeight(),
                  )
                }
                if (rowItems.size == 1) {
                  Spacer(Modifier.weight(1f))
                }
              }
            }
          } else {
            items(displayedModels, key = { it.spec.id }) { item ->
              ModelCard(
                item = item,
                onDownload = { viewModel.downloadModel(item.spec.id) },
                onCancel = { viewModel.cancelDownload(item.spec.id) },
                onImportLocal = {
                  importTargetModelId = item.spec.id
                  modelFilePicker.launch(arrayOf("*/*"))
                },
                onDelete = { deleteTarget = item },
              )
            }
          }

          item(key = "import_local_cta") {
            Spacer(Modifier.height(2.dp))
            OutlinedButton(
              onClick = { showImportTargetDialog = true },
              shape = RoundedCornerShape(16.dp),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag("models_import_local_button"),
            ) {
              Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(8.dp))
              Text(stringResource(R.string.models_import_local_cta), style = MaterialTheme.typography.titleSmall)
            }
          }

          item(key = "models_summary_footer") {
            Surface(
              shape = RoundedCornerShape(16.dp),
              color = MaterialTheme.colorScheme.surfaceContainer,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
              modifier = Modifier.fillMaxWidth().testTag("models_summary_card"),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Icon(
                  imageVector = Icons.Outlined.Info,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(20.dp),
                )
                Text(
                  text = stringResource(R.string.models_summary_format, totalCount, installedCount, remainingCount),
                  style = NexoMonoTextStyle,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      }
    }
  }

  if (showImportTargetDialog) {
    AlertDialog(
      onDismissRequest = { showImportTargetDialog = false },
      title = { Text(stringResource(R.string.models_pick_target_title)) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          availableModels.forEach { entry ->
            Surface(
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable {
                  showImportTargetDialog = false
                  importTargetModelId = entry.spec.id
                  modelFilePicker.launch(arrayOf("*/*"))
                },
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
              Column(modifier = Modifier.padding(12.dp)) {
                Text(entry.spec.name, style = MaterialTheme.typography.titleSmall)
                Text(
                  text = "${entry.spec.languageLabel} · ${entry.spec.sampleRateHz / 1000}kHz",
                  style = NexoMonoTextStyle,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      },
      confirmButton = {},
      dismissButton = {
        TextButton(onClick = { showImportTargetDialog = false }) {
          Text(stringResource(R.string.action_cancel))
        }
      },
    )
  }

  deleteTarget?.let { target ->
    AlertDialog(
      onDismissRequest = { deleteTarget = null },
      title = { Text(stringResource(R.string.action_delete)) },
      text = { Text(stringResource(R.string.models_delete_confirm, target.spec.name)) },
      confirmButton = {
        Button(onClick = {
          viewModel.deleteModel(target.spec.id)
          deleteTarget = null
        }) { Text(stringResource(R.string.action_delete)) }
      },
      dismissButton = {
        TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.action_cancel)) }
      },
    )
  }
}

@Composable
private fun ModelCard(
  item: ModelInstallState,
  onDownload: () -> Unit,
  onCancel: () -> Unit,
  onImportLocal: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
  fillHeight: Boolean = false,
) {
  val nexoColors = LocalNexoColors.current
  val engineBadgeText = when (item.spec.engine) {
    EngineType.PIPER -> "P"
    EngineType.KOKORO -> "K"
    EngineType.VIENEU_NANO, EngineType.VIENEU_TURBO, EngineType.VIENEU_TURBO_ONNX -> "V"
    EngineType.ONLINE -> "O"
  }

  Surface(
    shape = RoundedCornerShape(18.dp),
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(
      width = 1.dp,
      color = if (item.status == ModelInstallStatus.INSTALLED) {
        nexoColors.success.copy(alpha = 0.45f)
      } else {
        MaterialTheme.colorScheme.outlineVariant
      },
    ),
    modifier = modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = (if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
        .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Surface(
          shape = CircleShape,
          color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
          modifier = Modifier.size(44.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Text(
              text = engineBadgeText,
              style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = SpaceGroteskFontFamily,
                fontWeight = FontWeight.Bold,
              ),
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = item.spec.name,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = "${item.spec.languageLabel} · ~${formatFileSize(item.spec.downloadSizeBytes)} · ${item.spec.sampleRateHz / 1000}kHz",
            style = NexoMonoTextStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        when (item.status) {
          ModelInstallStatus.INSTALLED -> {
            Column(horizontalAlignment = Alignment.End) {
              Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = stringResource(R.string.models_status_installed_short),
                tint = nexoColors.success,
                modifier = Modifier.size(22.dp),
              )
              Text(
                text = stringResource(R.string.models_status_installed_short),
                style = MaterialTheme.typography.labelSmall,
                color = nexoColors.success,
              )
            }
          }
          ModelInstallStatus.DOWNLOADING, ModelInstallStatus.QUEUED -> {
            Surface(
              shape = CircleShape,
              color = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(40.dp)
                .clip(CircleShape)
                .clickable(onClick = onCancel),
            ) {
              Box(contentAlignment = Alignment.Center) {
                Icon(
                  imageVector = Icons.Filled.Close,
                  contentDescription = stringResource(R.string.action_cancel),
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(20.dp),
                )
              }
            }
          }
          else -> Unit
        }
      }

      Text(
        text = item.spec.description,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      if (item.spec.requiresLocalImport && item.status != ModelInstallStatus.INSTALLED) {
        Text(
          text = stringResource(R.string.models_local_import_hint),
          style = NexoMonoTextStyle,
          color = LocalNexoColors.current.mutedText,
        )
      }

      if (item.status == ModelInstallStatus.DOWNLOADING) {
        val percent = (item.progress * 100f).roundToInt().coerceIn(0, 100)
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          LinearProgressIndicator(
            progress = { item.progress },
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.weight(1f).height(6.dp),
          )
          Text(
            text = "$percent%",
            style = NexoMonoTextStyle,
            color = MaterialTheme.colorScheme.primary,
          )
        }
        Text(
          text = stringResource(
            R.string.models_status_downloading,
            formatFileSize(item.downloadedBytes),
            formatFileSize(item.totalBytes),
          ),
          style = NexoMonoTextStyle,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      } else if (item.status == ModelInstallStatus.QUEUED || item.status == ModelInstallStatus.VERIFYING) {
        LinearProgressIndicator(
          modifier = Modifier.fillMaxWidth(),
          color = MaterialTheme.colorScheme.primary,
        )
        Text(
          text = stringResource(
            if (item.status == ModelInstallStatus.VERIFYING) R.string.models_status_verifying else R.string.models_status_queued,
          ),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.primary,
        )
      } else if (item.status == ModelInstallStatus.FAILED) {
        Text(
          text = stringResource(R.string.models_status_failed, item.errorMessage.orEmpty()),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.error,
        )
      }

      if (fillHeight) {
        Spacer(Modifier.weight(1f))
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        when (item.status) {
          ModelInstallStatus.NOT_INSTALLED, ModelInstallStatus.FAILED, ModelInstallStatus.PAUSED -> {
            if (item.spec.requiresLocalImport) {
              Button(onClick = onImportLocal, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.action_import_gguf_codec))
              }
            } else {
              Button(onClick = onDownload, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.action_download))
              }
              OutlinedButton(onClick = onImportLocal, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.action_import_files))
              }
            }
          }
          ModelInstallStatus.INSTALLED -> {
            Text(
              text = stringResource(
                R.string.models_status_installed,
                formatFileSize(item.installedBytesOnDisk.coerceAtLeast(item.spec.installedSizeBytes)),
              ),
              style = NexoMonoTextStyle,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDelete) {
              Icon(
                imageVector = Icons.Filled.DeleteOutline,
                contentDescription = stringResource(R.string.action_delete),
                tint = MaterialTheme.colorScheme.error,
              )
            }
          }
          else -> Unit
        }
      }
    }
  }
}
