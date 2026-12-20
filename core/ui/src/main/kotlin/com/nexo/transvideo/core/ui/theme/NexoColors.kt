package com.nexo.transvideo.core.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// --- Dark Neutral Editor Palette (from mockup) ---
val NexoDarkBackground = Color(0xFF0D0E12)
val NexoDarkSurfaceLowest = Color(0xFF090A0D)
val NexoDarkSurfaceLow = Color(0xFF121318)
val NexoDarkSurface = Color(0xFF17181E)
val NexoDarkSurfaceHigh = Color(0xFF1C1E26)
val NexoDarkSurfaceHighest = Color(0xFF262933)
val NexoDarkOutlineVariant = Color(0xFF1E2028)
val NexoDarkOutline = Color(0xFF3E4454)
val NexoDarkOnSurface = Color(0xFFE8EAF0)
val NexoDarkOnSurfaceVariant = Color(0xFFA3AABB)

val NexoPrimaryCyan = Color(0xFF2DE2E6)
val NexoOnPrimaryDark = Color(0xFF05161A)
val NexoAccentGradientEnd = Color(0xFF7C6BFF)

val NexoDarkPrimaryContainer = Color(0xFF0F3B4D)
val NexoDarkOnPrimaryContainer = Color(0xFF9DF6F8)
val NexoMint = Color(0xFF3DDCB0)
val NexoAmber = Color(0xFFF5B83D)
val NexoCoral = Color(0xFFFF7A7A)
val NexoMutedClip = Color(0xFF4A5160)
val NexoClipTextDark = Color(0xFF07201F)
val NexoMutedClipText = Color(0xFFC9CEDA)

val NexoDarkFitsChipBg = Color(0xFF173F36)
val NexoDarkFitsChipFg = Color(0xFF6FF0CB)
val NexoDarkTightChipBg = Color(0xFF3A2F12)
val NexoDarkTightChipFg = Color(0xFFF5B83D)
val NexoDarkOverflowChipBg = Color(0xFF421C20)
val NexoDarkOverflowChipFg = Color(0xFFFF7A7A)
val NexoDarkMutedChipBg = Color(0xFF262933)
val NexoDarkMutedChipFg = Color(0xFFC9CEDA)
val NexoDarkReviewBlueBg = Color(0xFF172D45)
val NexoDarkReviewBlueFg = Color(0xFF7FC4FF)

// --- Light Studio Palette (spec section 3.1b) ---
val NexoLightBackground = Color(0xFFF4F5F8)
val NexoLightSurfaceLowest = Color(0xFFFFFFFF)
val NexoLightSurfaceLow = Color(0xFFECEEF3)
val NexoLightSurface = Color(0xFFFFFFFF)
val NexoLightSurfaceHigh = Color(0xFFE6E9EF)
val NexoLightSurfaceHighest = Color(0xFFDADEE7)
val NexoLightOutlineVariant = Color(0xFFD5D9E2)
val NexoLightOutline = Color(0xFF7B8498)
val NexoLightOnSurface = Color(0xFF12141A)
val NexoLightOnSurfaceVariant = Color(0xFF4B5263)

val NexoLightPrimaryText = Color(0xFF00727A)
val NexoLightPrimaryContainer = Color(0xFFC8F3F5)
val NexoLightOnPrimaryContainer = Color(0xFF002D31)

val NexoLightFitsChipBg = Color(0xFFD3F5EA)
val NexoLightFitsChipFg = Color(0xFF0B5E49)
val NexoLightTightChipBg = Color(0xFFFCEBC4)
val NexoLightTightChipFg = Color(0xFF7A4D00)
val NexoLightOverflowChipBg = Color(0xFFFFDADA)
val NexoLightOverflowChipFg = Color(0xFFA12020)
val NexoLightMutedChipBg = Color(0xFFE6E9EF)
val NexoLightMutedChipFg = Color(0xFF4B5263)
val NexoLightReviewBlueBg = Color(0xFFD9ECFF)
val NexoLightReviewBlueFg = Color(0xFF0D4E8A)

val NexoPreviewBlack = Color(0xFF000000)
val NexoSubtitleScrim = Color(0x9E000000)

@Immutable
data class ChipColors(
    val container: Color,
    val content: Color,
)

@Immutable
data class NexoExtendedColors(
    val isDark: Boolean,
    val fits: Color,
    val tight: Color,
    val overflow: Color,
    val muted: Color,
    val clipText: Color,
    val mutedClipText: Color,
    val fitsChip: ChipColors,
    val tightChip: ChipColors,
    val overflowChip: ChipColors,
    val mutedChip: ChipColors,
    val activeChip: ChipColors,
    val reviewInfoChip: ChipColors,
    val playhead: Color,
    val waveOriginal: Color,
    val primaryFill: Color,
    val onPrimaryFill: Color,
    val accentGradientEnd: Color,
    val previewBackground: Color,
    val subtitleOverlayBg: Color,
    val subtitleOverlayFg: Color,
    val reviewDot: Color,
    val progressTrack: Color,
    val videoClipFill: Color,
) {
    fun accentGradientBrush(): Brush =
        Brush.linearGradient(colors = listOf(primaryFill, accentGradientEnd))
}

val NexoDarkExtendedColors = NexoExtendedColors(
    isDark = true,
    fits = NexoMint,
    tight = NexoAmber,
    overflow = NexoCoral,
    muted = NexoMutedClip,
    clipText = NexoClipTextDark,
    mutedClipText = NexoMutedClipText,
    fitsChip = ChipColors(NexoDarkFitsChipBg, NexoDarkFitsChipFg),
    tightChip = ChipColors(NexoDarkTightChipBg, NexoDarkTightChipFg),
    overflowChip = ChipColors(NexoDarkOverflowChipBg, NexoDarkOverflowChipFg),
    mutedChip = ChipColors(NexoDarkMutedChipBg, NexoDarkMutedChipFg),
    activeChip = ChipColors(NexoDarkPrimaryContainer, NexoPrimaryCyan),
    reviewInfoChip = ChipColors(NexoDarkReviewBlueBg, NexoDarkReviewBlueFg),
    playhead = Color.White,
    waveOriginal = Color(0x8C7F8799),
    primaryFill = NexoPrimaryCyan,
    onPrimaryFill = NexoOnPrimaryDark,
    accentGradientEnd = NexoAccentGradientEnd,
    previewBackground = NexoPreviewBlack,
    subtitleOverlayBg = NexoSubtitleScrim,
    subtitleOverlayFg = Color.White,
    reviewDot = Color.White,
    progressTrack = NexoDarkSurfaceHighest,
    videoClipFill = Color(0xFF8EA0C8),
)

val NexoLightExtendedColors = NexoExtendedColors(
    isDark = false,
    fits = NexoMint,
    tight = NexoAmber,
    overflow = NexoCoral,
    muted = Color(0xFF9AA2B2),
    clipText = NexoClipTextDark,
    mutedClipText = Color(0xFF1F2430),
    fitsChip = ChipColors(NexoLightFitsChipBg, NexoLightFitsChipFg),
    tightChip = ChipColors(NexoLightTightChipBg, NexoLightTightChipFg),
    overflowChip = ChipColors(NexoLightOverflowChipBg, NexoLightOverflowChipFg),
    mutedChip = ChipColors(NexoLightMutedChipBg, NexoLightMutedChipFg),
    activeChip = ChipColors(NexoLightPrimaryContainer, NexoLightPrimaryText),
    reviewInfoChip = ChipColors(NexoLightReviewBlueBg, NexoLightReviewBlueFg),
    playhead = NexoLightOnSurface,
    waveOriginal = Color(0xB38A93A6),
    primaryFill = NexoPrimaryCyan,
    onPrimaryFill = NexoOnPrimaryDark,
    accentGradientEnd = NexoAccentGradientEnd,
    previewBackground = NexoPreviewBlack,
    subtitleOverlayBg = NexoSubtitleScrim,
    subtitleOverlayFg = Color.White,
    reviewDot = Color.White,
    progressTrack = NexoLightSurfaceHighest,
    videoClipFill = Color(0xFF475B8A),
)

val NexoDarkColorScheme: ColorScheme = darkColorScheme(
    primary = NexoPrimaryCyan,
    onPrimary = NexoOnPrimaryDark,
    primaryContainer = NexoDarkPrimaryContainer,
    onPrimaryContainer = NexoDarkOnPrimaryContainer,
    secondary = NexoMint,
    onSecondary = NexoClipTextDark,
    secondaryContainer = NexoDarkFitsChipBg,
    onSecondaryContainer = NexoDarkFitsChipFg,
    tertiary = NexoAmber,
    onTertiary = NexoClipTextDark,
    tertiaryContainer = NexoDarkTightChipBg,
    onTertiaryContainer = NexoDarkTightChipFg,
    error = NexoCoral,
    onError = Color(0xFF2B070A),
    errorContainer = NexoDarkOverflowChipBg,
    onErrorContainer = NexoDarkOverflowChipFg,
    background = NexoDarkBackground,
    onBackground = NexoDarkOnSurface,
    surface = NexoDarkSurface,
    onSurface = NexoDarkOnSurface,
    surfaceVariant = NexoDarkSurfaceHigh,
    onSurfaceVariant = NexoDarkOnSurfaceVariant,
    surfaceContainerLowest = NexoDarkSurfaceLowest,
    surfaceContainerLow = NexoDarkSurfaceLow,
    surfaceContainer = NexoDarkSurface,
    surfaceContainerHigh = NexoDarkSurfaceHigh,
    surfaceContainerHighest = NexoDarkSurfaceHighest,
    outline = NexoDarkOutline,
    outlineVariant = NexoDarkOutlineVariant,
    scrim = Color(0xFF050608),
)

val NexoLightColorScheme: ColorScheme = lightColorScheme(
    primary = NexoLightPrimaryText,
    onPrimary = Color.White,
    primaryContainer = NexoLightPrimaryContainer,
    onPrimaryContainer = NexoLightOnPrimaryContainer,
    secondary = NexoLightFitsChipFg,
    onSecondary = Color.White,
    secondaryContainer = NexoLightFitsChipBg,
    onSecondaryContainer = NexoLightFitsChipFg,
    tertiary = NexoLightTightChipFg,
    onTertiary = Color.White,
    tertiaryContainer = NexoLightTightChipBg,
    onTertiaryContainer = NexoLightTightChipFg,
    error = NexoLightOverflowChipFg,
    onError = Color.White,
    errorContainer = NexoLightOverflowChipBg,
    onErrorContainer = NexoLightOverflowChipFg,
    background = NexoLightBackground,
    onBackground = NexoLightOnSurface,
    surface = NexoLightSurface,
    onSurface = NexoLightOnSurface,
    surfaceVariant = NexoLightSurfaceHigh,
    onSurfaceVariant = NexoLightOnSurfaceVariant,
    surfaceContainerLowest = NexoLightSurfaceLowest,
    surfaceContainerLow = NexoLightSurfaceLow,
    surfaceContainer = NexoLightSurface,
    surfaceContainerHigh = NexoLightSurfaceHigh,
    surfaceContainerHighest = NexoLightSurfaceHighest,
    outline = NexoLightOutline,
    outlineVariant = NexoLightOutlineVariant,
    scrim = Color(0xFF12141A),
)

val LocalNexoColors = staticCompositionLocalOf { NexoDarkExtendedColors }

object NexoTheme {
    val colors: NexoExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalNexoColors.current
}

@Composable
fun ProvideNexoColors(
    isDark: Boolean,
    content: @Composable () -> Unit,
) {
    val extended = if (isDark) NexoDarkExtendedColors else NexoLightExtendedColors
    CompositionLocalProvider(LocalNexoColors provides extended, content = content)
}
