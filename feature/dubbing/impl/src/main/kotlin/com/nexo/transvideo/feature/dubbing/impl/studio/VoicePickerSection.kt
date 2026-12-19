package com.nexo.transvideo.feature.dubbing.impl.studio

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.speech.TtsVoiceCatalog
import com.nexo.transvideo.core.speech.TtsVoiceOption
import com.nexo.transvideo.core.ui.components.NexoCard
import com.nexo.transvideo.core.ui.components.NexoTonalButton
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.NexoTheme
import com.nexo.transvideo.feature.dubbing.impl.R

private val SUPPORTED_TTS_PACKS = listOf(
    TtsVoiceCatalog.PACK_PIPER_VAIS1000,
    TtsVoiceCatalog.PACK_PIPER_VIVOS,
    TtsVoiceCatalog.PACK_VIENEU_NANO,
    TtsVoiceCatalog.PACK_VIENEU_ONNX,
    TtsVoiceCatalog.PACK_VIENEU_GGUF,
)

/**
 * Reusable multi-model voice picker supporting:
 * - Piper Vais1000 (1 voice)
 * - Piper VIVOS (65 voices: ID 0..64)
 * - VieNeu-TTS v3 Nano (11 named 24 kHz Flow-Matching presets)
 * - VieNeu-TTS v3 Turbo ONNX / GGUF (25 named presets with gender & region filters)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoicePickerSection(
    installedPackIds: Set<String>,
    selectedEngine: TtsEngineKind,
    selectedPackId: String?,
    selectedSpeakerId: Int,
    selectedVoiceKey: String?,
    onSelectVoice: (TtsVoiceOption) -> Unit,
    favoriteVoiceIds: Set<String> = emptySet(),
    onToggleFavoriteVoice: ((String) -> Unit)? = null,
    onPreviewVoice: ((TtsVoiceOption) -> Unit)? = null,
    previewingKey: String? = null,
    onManageModels: () -> Unit,
    testTagPrefix: String = "voice_picker",
    modifier: Modifier = Modifier,
) {
    val palette = NexoTheme.colors
    val visiblePacks = remember(installedPackIds) {
        SUPPORTED_TTS_PACKS.filter { it in installedPackIds }
    }
    val hasMissingPacks = visiblePacks.size < SUPPORTED_TTS_PACKS.size

    val initialPack = remember(visiblePacks, selectedPackId, selectedEngine) {
        when {
            !selectedPackId.isNullOrBlank() && selectedPackId in visiblePacks -> selectedPackId
            visiblePacks.isNotEmpty() -> {
                val defaultForEngine = TtsVoiceCatalog.defaultPackForEngine(selectedEngine)
                if (defaultForEngine in visiblePacks) defaultForEngine else visiblePacks.first()
            }
            else -> TtsVoiceCatalog.defaultPackForEngine(selectedEngine)
        }
    }
    var activePackId by remember(visiblePacks, selectedPackId) { mutableStateOf(initialPack) }
    var searchQuery by remember(activePackId) { mutableStateOf("") }
    var genderFilter by remember(activePackId) { mutableStateOf("") }
    var regionFilter by remember(activePackId) { mutableStateOf("") }
    var favoritesOnly by remember(activePackId) { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (visiblePacks.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                visiblePacks.forEach { packId ->
                    FilterChip(
                        selected = activePackId == packId,
                        onClick = { activePackId = packId },
                        label = {
                            Text(
                                text = TtsVoiceCatalog.shortPackLabel(packId),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                            )
                        },
                        modifier = Modifier.testTag("${testTagPrefix}_pack_$packId"),
                    )
                }
            }
        } else {
            NexoCard(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentPadding = PaddingValues(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.dubbing_voice_none_installed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TtsEngineKind.entries.forEach { kind ->
                        FilterChip(
                            selected = selectedEngine == kind,
                            onClick = {
                                val fallbackPack = TtsVoiceCatalog.defaultPackForEngine(kind)
                                activePackId = fallbackPack
                                TtsVoiceCatalog.voicesForPack(fallbackPack).firstOrNull()?.let(onSelectVoice)
                            },
                            label = { Text(kind.displayName, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("${testTagPrefix}_fallback_${kind.name.lowercase()}"),
                        )
                    }
                }
            }
        }

        val allVoices = remember(activePackId) { TtsVoiceCatalog.voicesForPack(activePackId) }
        val isVieNeu = activePackId == TtsVoiceCatalog.PACK_VIENEU_NANO ||
            activePackId == TtsVoiceCatalog.PACK_VIENEU_ONNX ||
            activePackId == TtsVoiceCatalog.PACK_VIENEU_GGUF
        val isVivos = activePackId == TtsVoiceCatalog.PACK_PIPER_VIVOS

        if (isVivos || isVieNeu) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                placeholder = { Text(stringResource(R.string.dubbing_voice_search_hint)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${testTagPrefix}_search"),
            )
        }

        val favoriteCountInPack = remember(allVoices, favoriteVoiceIds) {
            allVoices.count { TtsVoiceCatalog.favoriteId(it.packId, it.voiceKey) in favoriteVoiceIds }
        }

        if (isVivos && (onToggleFavoriteVoice != null || favoriteCountInPack > 0)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = favoritesOnly,
                    onClick = { favoritesOnly = !favoritesOnly },
                    leadingIcon = {
                        Icon(
                            imageVector = if (favoritesOnly) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                    },
                    label = {
                        Text(
                            text = if (favoriteCountInPack > 0) {
                                stringResource(R.string.dubbing_voice_filter_favorites_count, favoriteCountInPack)
                            } else {
                                stringResource(R.string.dubbing_voice_filter_favorites)
                            },
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier.testTag("${testTagPrefix}_filter_favorites"),
                )
            }
        }

        if (isVieNeu) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (onToggleFavoriteVoice != null || favoriteCountInPack > 0) {
                    FilterChip(
                        selected = favoritesOnly,
                        onClick = { favoritesOnly = !favoritesOnly },
                        leadingIcon = {
                            Icon(
                                imageVector = if (favoritesOnly) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                        },
                        label = {
                            Text(
                                text = if (favoriteCountInPack > 0) {
                                    stringResource(R.string.dubbing_voice_filter_favorites_count, favoriteCountInPack)
                                } else {
                                    stringResource(R.string.dubbing_voice_filter_favorites)
                                },
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                        modifier = Modifier.testTag("${testTagPrefix}_filter_favorites"),
                    )
                }
                listOf(
                    "" to R.string.dubbing_voice_filter_all,
                    "Nam" to R.string.dubbing_voice_filter_male,
                    "Nữ" to R.string.dubbing_voice_filter_female,
                ).forEach { (value, labelRes) ->
                    FilterChip(
                        selected = genderFilter == value,
                        onClick = { genderFilter = value },
                        label = { Text(stringResource(labelRes), style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(
                    "" to R.string.dubbing_voice_filter_all,
                    "Bắc" to R.string.dubbing_voice_region_north,
                    "Trung" to R.string.dubbing_voice_region_central,
                    "Nam" to R.string.dubbing_voice_region_south,
                ).forEach { (value, labelRes) ->
                    FilterChip(
                        selected = regionFilter == value,
                        onClick = { regionFilter = value },
                        label = { Text(stringResource(labelRes), style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
        }

        val filteredVoices = remember(allVoices, searchQuery, genderFilter, regionFilter, favoritesOnly, favoriteVoiceIds) {
            val q = searchQuery.trim().lowercase()
            filterAndSortVoices(
                voices = allVoices,
                query = q,
                genderFilter = genderFilter,
                regionFilter = regionFilter,
                favoritesOnly = favoritesOnly,
                favoriteVoiceIds = favoriteVoiceIds,
            )
        }

        if (filteredVoices.isEmpty()) {
            Text(
                text = stringResource(R.string.dubbing_voice_empty_filter),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                filteredVoices.forEach { voice ->
                    val isSelected = isVoiceSelected(voice, selectedEngine, selectedPackId, selectedSpeakerId, selectedVoiceKey)
                    val favId = TtsVoiceCatalog.favoriteId(voice.packId, voice.voiceKey)
                    val isFavorite = favId in favoriteVoiceIds
                    val rowPreviewKey = "voice:${voice.packId}:${voice.voiceKey}"
                    val isThisPreviewing = previewingKey == rowPreviewKey
                    Surface(
                        shape = NexoShapes.Control,
                        color = if (isSelected) palette.activeChip.container else MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = if (isSelected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(NexoShapes.Control)
                            .clickable { onSelectVoice(voice) }
                            .testTag("${testTagPrefix}_voice_${voice.voiceKey}"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                val meta = listOf(voice.gender, voice.region).filter { it.isNotBlank() }.joinToString(" · ")
                                Text(
                                    text = if (meta.isNotBlank()) "${voice.displayName}  ($meta)" else voice.displayName,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                    ),
                                    color = if (isSelected) palette.activeChip.content else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (voice.description.isNotBlank()) {
                                    Text(
                                        text = voice.description,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            if (onToggleFavoriteVoice != null) {
                                IconButton(
                                    onClick = { onToggleFavoriteVoice(favId) },
                                    modifier = Modifier.testTag("${testTagPrefix}_fav_${voice.voiceKey}"),
                                ) {
                                    Icon(
                                        imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                        contentDescription = stringResource(
                                            if (isFavorite) {
                                                R.string.dubbing_voice_fav_remove_cd
                                            } else {
                                                R.string.dubbing_voice_fav_add_cd
                                            },
                                            voice.displayName,
                                        ),
                                        tint = if (isFavorite) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            if (onPreviewVoice != null) {
                                IconButton(
                                    onClick = { onPreviewVoice(voice) },
                                    enabled = previewingKey == null || isThisPreviewing,
                                    modifier = Modifier.testTag("${testTagPrefix}_preview_${voice.voiceKey}"),
                                ) {
                                    if (isThisPreviewing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                            contentDescription = stringResource(
                                                R.string.dubbing_voice_preview_cd,
                                                voice.displayName,
                                            ),
                                            tint = if (isSelected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (hasMissingPacks) {
            NexoCard(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentPadding = PaddingValues(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.dubbing_voice_more_banner),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    NexoTonalButton(
                        onClick = onManageModels,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("${testTagPrefix}_manage_models_button"),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                        Text(
                            text = stringResource(R.string.dubbing_voice_manage_models),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

private fun isVoiceSelected(
    voice: TtsVoiceOption,
    selectedEngine: TtsEngineKind,
    selectedPackId: String?,
    selectedSpeakerId: Int,
    selectedVoiceKey: String?,
): Boolean {
    val packMatch = if (!selectedPackId.isNullOrBlank()) {
        voice.packId == selectedPackId
    } else {
        voice.engineKind == selectedEngine
    }
    if (!packMatch) return false
    return if (!selectedVoiceKey.isNullOrBlank()) {
        voice.voiceKey == selectedVoiceKey || voice.displayName == selectedVoiceKey
    } else {
        voice.speakerId == selectedSpeakerId
    }
}

internal fun filterAndSortVoices(
    voices: List<TtsVoiceOption>,
    query: String,
    genderFilter: String,
    regionFilter: String,
    favoritesOnly: Boolean,
    favoriteVoiceIds: Set<String>,
): List<TtsVoiceOption> {
    val q = query.trim().lowercase()
    return voices
        .filter { v ->
            val matchesQuery = q.isEmpty() ||
                v.displayName.lowercase().contains(q) ||
                v.speakerId.toString() == q ||
                v.description.lowercase().contains(q)
            val matchesGender = genderFilter.isEmpty() || v.gender.equals(genderFilter, ignoreCase = true)
            val matchesRegion = regionFilter.isEmpty() || v.region.equals(regionFilter, ignoreCase = true)
            val matchesFav = !favoritesOnly || TtsVoiceCatalog.favoriteId(v.packId, v.voiceKey) in favoriteVoiceIds
            matchesQuery && matchesGender && matchesRegion && matchesFav
        }
        // Kotlin's sortedByDescending is stable, keeping featured/ID order within each group.
        .sortedByDescending { TtsVoiceCatalog.favoriteId(it.packId, it.voiceKey) in favoriteVoiceIds }
}
