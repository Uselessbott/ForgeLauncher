package dev.forge.launcher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import dev.forge.launcher.core.ThemePalette

/**
 * The active palette, published by [ForgeTheme].
 *
 * Every colour in the UI is read from here, and every value originates in the
 * Rust theme engine — the Compose layer never invents a colour of its own.
 */
val LocalForgePalette = staticCompositionLocalOf { ThemePalette.Fallback }

/**
 * Applies the engine-resolved palette plus the user's font scale.
 *
 * Scaling the [Density]'s `fontScale` scales every sp-based text style at once,
 * which keeps the setting meaningful without hand-editing a typography table.
 */
@Composable
fun ForgeTheme(
    palette: ThemePalette,
    fontScale: Float,
    content: @Composable () -> Unit,
) {
    val scheme = darkColorScheme(
        primary = palette.accent,
        onPrimary = palette.bg,
        primaryContainer = palette.accentDim,
        onPrimaryContainer = palette.text,
        secondary = palette.accentDim,
        onSecondary = palette.text,
        background = palette.bg,
        onBackground = palette.text,
        surface = palette.bg,
        onSurface = palette.text,
        surfaceVariant = palette.surfaceHigh,
        onSurfaceVariant = palette.textMuted,
        surfaceContainer = palette.surface,
        surfaceContainerHigh = palette.surfaceHigh,
        surfaceContainerHighest = palette.surfaceHigh,
        outline = palette.border,
        outlineVariant = palette.border,
        error = palette.danger,
        onError = palette.bg,
    )
    val density = LocalDensity.current
    val scaled = density.fontScale * fontScale.coerceIn(0.8f, 1.4f)
    CompositionLocalProvider(
        LocalForgePalette provides palette,
        LocalDensity provides Density(density.density, scaled),
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
