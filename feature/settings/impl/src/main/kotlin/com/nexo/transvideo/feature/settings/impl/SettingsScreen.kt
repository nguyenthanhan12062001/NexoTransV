package com.nexo.transvideo.feature.settings.impl

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.clip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.transvideo.core.model.ModelReadiness
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.ui.components.NexoBrandLogoBadge
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoChip
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.settings.api.AppLanguageMode
import com.nexo.transvideo.feature.settings.api.ThemeMode
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    modelReadiness: ModelReadiness? = null,
    onManageModels: () -> Unit = {},
    onOpenWorkflowSetup: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val palette = NexoTheme.colors

    BackHandler(onBack = onBack)

    var isIgnoringBattery by remember { mutableStateOf(checkIgnoringBattery(context)) }
    var hasNotificationPerm by remember { mutableStateOf(checkPostNotifications(context)) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isIgnoringBattery = checkIgnoringBattery(context)
                hasNotificationPerm = checkPostNotifications(context)
                viewModel.onEvent(SettingsUiEvent.RefreshCacheSize)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasNotificationPerm = granted || checkPostNotifications(context)
    }

    LaunchedEffect(viewModel, context) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is SettingsEffect.ShowResourceMessage -> {
                    val text = if (effect.arg != null) {
                        context.getString(effect.resId, effect.arg)
                    } else {
                        context.getString(effect.resId)
                    }
                    snackbarHostState.showSnackbar(text)
                }
                is SettingsEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
            }
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            NexoCard(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("settings_back_button"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.settings_back_cd),
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(R.string.settings_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    NexoTonalButton(
                        onClick = { viewModel.onEvent(SettingsUiEvent.ResetDefaults) },
                        shape = NexoShapes.Pill,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.testTag("settings_reset_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Restore,
                            contentDescription = stringResource(R.string.settings_reset_cd),
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.settings_reset_button),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            val primaryCards: @Composable ColumnScope.() -> Unit = {
                    SettingsSectionCard(
                        icon = Icons.Default.Palette,
                        title = stringResource(R.string.settings_appearance_title),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_appearance_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            val modes = ThemeMode.entries
                            modes.forEachIndexed { index, mode ->
                                SegmentedButton(
                                    selected = state.settings.themeMode == mode,
                                    onClick = { viewModel.onEvent(SettingsUiEvent.SelectThemeMode(mode)) },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                                    colors = SegmentedButtonDefaults.colors(
                                        activeContainerColor = palette.activeChip.container,
                                        activeContentColor = palette.activeChip.content,
                                    ),
                                    icon = {
                                        val icon = when (mode) {
                                            ThemeMode.SYSTEM -> Icons.Default.BrightnessAuto
                                            ThemeMode.LIGHT -> Icons.Default.LightMode
                                            ThemeMode.DARK -> Icons.Default.DarkMode
                                        }
                                        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("theme_mode_${mode.name.lowercase(Locale.US)}"),
                                ) {
                                    Text(
                                        text = stringResource(mode.toLabelRes()),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    SettingsSectionCard(
                        icon = Icons.Default.Language,
                        title = stringResource(R.string.settings_language_title),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_language_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            val langs = AppLanguageMode.entries
                            langs.forEachIndexed { index, langMode ->
                                SegmentedButton(
                                    selected = state.settings.appLanguageMode == langMode,
                                    onClick = { viewModel.onEvent(SettingsUiEvent.SelectAppLanguage(langMode)) },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = langs.size),
                                    colors = SegmentedButtonDefaults.colors(
                                        activeContainerColor = palette.activeChip.container,
                                        activeContentColor = palette.activeChip.content,
                                    ),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("app_language_${langMode.name.lowercase(Locale.US)}"),
                                ) {
                                    Text(
                                        text = stringResource(langMode.toLabelRes()),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    SettingsSectionCard(
                        icon = Icons.Default.BatteryChargingFull,
                        title = stringResource(R.string.settings_bg_title),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.settings_bg_status,
                                stringResource(if (isIgnoringBattery) R.string.settings_battery_on else R.string.settings_battery_off),
                                stringResource(if (hasNotificationPerm) R.string.settings_notif_on else R.string.settings_notif_off),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        NexoTonalButton(
                            onClick = { openBatterySettings(context) },
                            shape = NexoShapes.Control,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_battery_button"),
                        ) {
                            Icon(Icons.Default.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(
                                stringResource(
                                    if (isIgnoringBattery) R.string.settings_battery_btn_granted else R.string.settings_battery_btn_request
                                )
                            )
                        }

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPerm) {
                            NexoTonalButton(
                                onClick = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                                shape = NexoShapes.Control,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_notification_button"),
                            ) {
                                Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(stringResource(R.string.settings_notif_btn_request))
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_cache_title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(R.string.settings_cache_subtitle, formatBytesMb(state.cacheSizeBytes)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            NexoTonalButton(
                                onClick = { viewModel.onEvent(SettingsUiEvent.ClearCache) },
                                enabled = !state.isClearingCache,
                                shape = NexoShapes.Control,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.testTag("settings_clear_cache_button"),
                            ) {
                                Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    text = stringResource(R.string.settings_cache_clear),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    SettingsSectionCard(
                        icon = Icons.Default.Info,
                        title = stringResource(R.string.settings_about_title),
                        cardTag = "settings_about_card",
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                NexoBrandLogoBadge(
                                    size = 28.dp,
                                    cornerRadius = 8.dp,
                                    modifier = Modifier.testTag("settings_brand_logo_badge"),
                                )
                                Text(
                                    text = state.aboutInfo.appName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            NexoChip(
                                text = stringResource(
                                    R.string.settings_about_version,
                                    state.aboutInfo.versionName,
                                    state.aboutInfo.versionCode,
                                ),
                                colors = palette.activeChip,
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = stringResource(R.string.settings_about_author_cd),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.settings_about_author, state.aboutInfo.authorName),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }

                        val cppActive = state.aboutInfo.isNativeCppActive
                        val cppStatusText = stringResource(
                            if (cppActive) R.string.settings_about_cpp_active else R.string.settings_about_cpp_inactive,
                        )
                        val cppDotCd = stringResource(
                            if (cppActive) R.string.settings_about_cpp_cd_active else R.string.settings_about_cpp_cd_inactive,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(if (cppActive) palette.fits else MaterialTheme.colorScheme.outline)
                                    .semantics { contentDescription = cppDotCd }
                                    .testTag("settings_about_cpp_status_dot"),
                            )
                            Text(
                                text = cppStatusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (cppActive) palette.fits else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Text(
                            text = stringResource(R.string.settings_about_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
            }

            val secondaryCards: @Composable ColumnScope.() -> Unit = {
                    SettingsSectionCard(
                        icon = Icons.Default.Tune,
                        title = stringResource(R.string.settings_workflow_card_title),
                        cardTag = "settings_workflow_card",
                    ) {
                        Text(
                            text = stringResource(R.string.settings_workflow_card_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        NexoTonalButton(
                            onClick = onOpenWorkflowSetup,
                            shape = NexoShapes.Control,
                            containerColor = palette.primaryFill,
                            contentColor = palette.onPrimaryFill,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_workflow_setup_button"),
                        ) {
                            Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(stringResource(R.string.settings_workflow_open_button))
                        }
                    }

                    SettingsSectionCard(
                        icon = Icons.Default.Download,
                        title = stringResource(R.string.settings_models_title),
                        cardTag = "settings_models_card",
                    ) {
                        Text(
                            text = stringResource(R.string.settings_models_group_offline),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag("settings_offline_models_group"),
                        )
                        val missingNames = remember(modelReadiness) {
                            modelReadiness?.let { missingModelNames(it) }.orEmpty()
                        }
                        val allReady = modelReadiness?.isAllReady == true
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (modelReadiness != null) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(if (allReady) palette.fits else palette.tight),
                                )
                            }
                            Text(
                                text = when {
                                    modelReadiness == null -> stringResource(R.string.settings_models_manage)
                                    allReady -> stringResource(R.string.settings_models_ready)
                                    else -> stringResource(R.string.settings_models_missing, missingNames.joinToString(", "))
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        NexoTonalButton(
                            onClick = onManageModels,
                            shape = NexoShapes.Control,
                            containerColor = palette.primaryFill,
                            contentColor = palette.onPrimaryFill,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_manage_models_button"),
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(stringResource(R.string.settings_models_manage))
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        OnlineModelsSectionContent(
                            state = state,
                            onEvent = viewModel::onEvent,
                        )
                    }

                    SettingsSectionCard(
                        icon = Icons.Default.Tune,
                        title = stringResource(R.string.settings_defaults_title),
                    ) {
                        val audioCfg = state.settings.defaultAudioConfig

                        Text(
                            text = stringResource(R.string.settings_default_source_lang),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            SourceLanguage.entries.forEach { lang ->
                                FilterChip(
                                    selected = state.settings.defaultSourceLanguage == lang,
                                    onClick = { viewModel.onEvent(SettingsUiEvent.SelectDefaultSourceLanguage(lang)) },
                                    label = {
                                        Text(
                                            text = if (lang.isReadyForMvp) {
                                                stringResource(lang.toSettingsLabelRes())
                                            } else {
                                                stringResource(R.string.settings_lang_coming_soon, lang.code.uppercase(Locale.US))
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    },
                                    modifier = Modifier.testTag("settings_lang_${lang.code}"),
                                )
                            }
                        }
                        val selectedLang = state.settings.defaultSourceLanguage
                        val asrLabel = stringResource(
                            if (selectedLang.supportsSenseVoiceAsr) R.string.settings_lang_compat_asr_ok
                            else R.string.settings_lang_compat_asr_wait
                        )
                        val ocrLabel = stringResource(
                            if (selectedLang.supportsBuiltInOcr) R.string.settings_lang_compat_ocr_ok
                            else R.string.settings_lang_compat_ocr_none
                        )
                        Text(
                            text = stringResource(R.string.settings_lang_compat_summary, asrLabel, ocrLabel),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selectedLang.supportsSenseVoiceAsr) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_lang_compat_summary"),
                        )
                        when (selectedLang) {
                            SourceLanguage.CANTONESE -> Text(
                                text = stringResource(R.string.settings_lang_compat_yue_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SourceLanguage.THAI -> Text(
                                text = stringResource(R.string.settings_lang_compat_th_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            else -> Unit
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Text(
                            text = stringResource(R.string.settings_default_tts),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            TtsEngineKind.entries.forEach { kind ->
                                FilterChip(
                                    selected = audioCfg.ttsEngineKind == kind,
                                    onClick = { viewModel.onEvent(SettingsUiEvent.SelectDefaultTtsEngine(kind)) },
                                    label = {
                                        Text(
                                            stringResource(kind.toSettingsLabelRes()),
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    },
                                    modifier = Modifier.testTag("settings_tts_${kind.name.lowercase(Locale.US)}"),
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Text(
                            text = stringResource(R.string.settings_speed_cap),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1.25f, 1.35f, 1.50f).forEach { cap ->
                                FilterChip(
                                    selected = kotlin.math.abs(audioCfg.maxSpeedCap - cap) < 0.02f,
                                    onClick = { viewModel.onEvent(SettingsUiEvent.SetMaxSpeedCap(cap)) },
                                    label = { Text("${cap}x", style = MaterialTheme.typography.labelMedium) },
                                    modifier = Modifier.testTag("settings_speed_${cap}"),
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_gpu_title),
                            subtitle = stringResource(R.string.settings_gpu_subtitle),
                            checked = audioCfg.useGpuIfAvailable,
                            onCheckedChange = { viewModel.onEvent(SettingsUiEvent.SetUseGpu(it)) },
                            testTag = "settings_switch_gpu",
                        )

                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_ducking_title),
                            subtitle = stringResource(R.string.settings_ducking_subtitle),
                            checked = audioCfg.autoDucking,
                            onCheckedChange = { viewModel.onEvent(SettingsUiEvent.SetAutoDucking(it)) },
                            testTag = "settings_switch_ducking",
                        )

                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_srt_title),
                            subtitle = stringResource(R.string.settings_srt_subtitle),
                            checked = audioCfg.exportSrt,
                            onCheckedChange = { viewModel.onEvent(SettingsUiEvent.SetExportSrt(it)) },
                            testTag = "settings_switch_srt",
                        )

                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_srt_bilingual_title),
                            subtitle = stringResource(R.string.settings_srt_bilingual_subtitle),
                            checked = audioCfg.exportSrtBilingual,
                            onCheckedChange = { viewModel.onEvent(SettingsUiEvent.SetExportSrtBilingual(it)) },
                            testTag = "settings_switch_srt_bilingual",
                        )
                    }
            }

            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val isPortrait = maxWidth < 600.dp || maxHeight > maxWidth
                if (isPortrait) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        primaryCards()
                        secondaryCards()
                        Spacer(Modifier.height(8.dp))
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(0.48f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            content = primaryCards,
                        )
                        Column(
                            modifier = Modifier
                                .weight(0.52f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            content = secondaryCards,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    icon: ImageVector,
    title: String,
    cardTag: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    NexoCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentPadding = PaddingValues(14.dp),
        modifier = if (cardTag != null) Modifier.fillMaxWidth().testTag(cardTag) else Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        content()
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    val palette = NexoTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.onPrimaryFill,
                checkedTrackColor = palette.primaryFill,
            ),
            modifier = Modifier.testTag(testTag),
        )
    }
}

@StringRes
private fun ThemeMode.toLabelRes(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.settings_theme_system
    ThemeMode.LIGHT -> R.string.settings_theme_light
    ThemeMode.DARK -> R.string.settings_theme_dark
}

@StringRes
private fun AppLanguageMode.toLabelRes(): Int = when (this) {
    AppLanguageMode.SYSTEM -> R.string.settings_lang_system
    AppLanguageMode.VIETNAMESE -> R.string.settings_lang_vi
    AppLanguageMode.ENGLISH -> R.string.settings_lang_en
}

@StringRes
private fun SourceLanguage.toSettingsLabelRes(): Int = when (this) {
    SourceLanguage.CHINESE -> R.string.settings_src_zh
    SourceLanguage.CANTONESE -> R.string.settings_src_yue
    SourceLanguage.ENGLISH -> R.string.settings_src_en
    SourceLanguage.JAPANESE -> R.string.settings_src_ja
    SourceLanguage.KOREAN -> R.string.settings_src_ko
    SourceLanguage.THAI -> R.string.settings_src_th
}

@StringRes
private fun TtsEngineKind.toSettingsLabelRes(): Int = when (this) {
    TtsEngineKind.PIPER -> R.string.settings_tts_piper
    TtsEngineKind.VIENEU_NANO -> R.string.settings_tts_vieneu_nano
    TtsEngineKind.VIENEU_TURBO -> R.string.settings_tts_vieneu
}

private fun checkIgnoringBattery(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun checkPostNotifications(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
}

@SuppressLint("BatteryLife")
private fun openBatterySettings(context: Context) {
    val direct = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(direct) }
        .onFailure { runCatching { context.startActivity(fallback) } }
}

private fun missingModelNames(readiness: ModelReadiness): List<String> = buildList {
    if (!readiness.vadReady) add("VAD")
    if (!readiness.asrReady) add("ASR")
    if (!readiness.translationReady) add("LLM")
    if (!readiness.ttsReady) add("TTS")
}

private fun formatBytesMb(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
