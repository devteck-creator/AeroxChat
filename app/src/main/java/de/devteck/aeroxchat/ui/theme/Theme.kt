package de.devteck.aeroxchat.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import de.devteck.aeroxchat.util.AppSettings

/** Setzt die Material-Farben aus den Paletten in Color.kt. Wird bei jedem Moduswechsel neu aufgebaut. */
private fun scheme(dark: Boolean) =
    if (dark) darkColorScheme(
        primary = AppAccentFill, onPrimary = AppOnAccent,
        primaryContainer = AppAccentContainer, onPrimaryContainer = AppOnAccentContainer,
        secondary = AppAccent, onSecondary = AppOnAccent,
        background = AppBackground, onBackground = AppOnBackground,
        surface = AppSurface, onSurface = AppOnSurface,
        surfaceVariant = AppSurfaceVariant, onSurfaceVariant = AppTextMuted,
        surfaceContainer = AppSurface, surfaceContainerHigh = AppSurfaceVariant, surfaceContainerHighest = AppSurfaceHigh,
        outline = AppBorder, outlineVariant = AppDivider,
        error = AppError, onError = AppOnAccent, errorContainer = AppErrorContainer, onErrorContainer = AppError
    ) else lightColorScheme(
        primary = AppAccentFill, onPrimary = AppOnAccent,
        primaryContainer = AppAccentContainer, onPrimaryContainer = AppOnAccentContainer,
        secondary = AppAccent, onSecondary = AppOnAccent,
        background = AppBackground, onBackground = AppOnBackground,
        surface = AppSurface, onSurface = AppOnSurface,
        surfaceVariant = AppSurfaceVariant, onSurfaceVariant = AppTextMuted,
        surfaceContainer = AppSurface, surfaceContainerHigh = AppSurfaceVariant, surfaceContainerHighest = AppSurfaceHigh,
        outline = AppBorder, outlineVariant = AppDivider,
        error = AppError, onError = androidx.compose.ui.graphics.Color.White, errorContainer = AppErrorContainer, onErrorContainer = AppError
    )

@Composable
fun TrivorTheme(
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val dark = AppSettings.isDark(AppSettings.values.themeMode, systemDark)
    // Muss vor dem Lesen der Farben gesetzt sein, deshalb hier und nicht in einem SideEffect.
    if (ThemeState.dark != dark) ThemeState.dark = dark

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            // Bars are transparent (edge-to-edge); only the icon contrast is set here.
            val window = (view.context as Activity).window
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }

    MaterialTheme(
        colorScheme = scheme(dark),
        typography = Typography,
        shapes = AppShapes,
        content = content
    )
}
