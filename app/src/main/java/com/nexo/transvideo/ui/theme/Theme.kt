package com.nexo.transvideo.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.nexo.transvideo.core.ui.theme.NexoDarkColorScheme
import com.nexo.transvideo.core.ui.theme.NexoLightColorScheme
import com.nexo.transvideo.core.ui.theme.NexoShapes
import com.nexo.transvideo.core.ui.theme.ProvideNexoColors
import com.nexo.transvideo.feature.settings.api.ThemeMode

@Composable
fun NexoTransVTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val useDarkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colorScheme = if (useDarkTheme) NexoDarkColorScheme else NexoLightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !useDarkTheme
                    isAppearanceLightNavigationBars = !useDarkTheme
                }
            }
        }
    }

    ProvideNexoColors(isDark = useDarkTheme) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = NexoTypography,
            shapes = NexoShapes.MaterialShapes,
            content = content,
        )
    }
}
