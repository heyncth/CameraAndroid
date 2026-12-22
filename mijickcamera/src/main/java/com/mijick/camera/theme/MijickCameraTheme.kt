package com.mijick.camera.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf

val LocalMijickColors = staticCompositionLocalOf { MijickExtendedColors() }

/**
 * Dark-only theme: the camera surface is always black in the source design
 * (`mijick-background-primary`), so a dark scheme is the faithful mapping.
 */
@Composable
fun MijickCameraTheme(content: @Composable () -> Unit) {
    val colorScheme = darkColorScheme(
        // Inverted (near-white): Material's default indigo tint leaks into every filled button.
        primary = MijickColors.BackgroundInverted,
        onPrimary = MijickColors.BackgroundPrimary,
        secondary = MijickColors.BackgroundYellow,
        onSecondary = MijickColors.BackgroundPrimary,
        background = MijickColors.BackgroundPrimary,
        onBackground = MijickColors.TextPrimary,
        surface = MijickColors.BackgroundSecondary,
        onSurface = MijickColors.TextPrimary,
        surfaceVariant = MijickColors.BackgroundSecondary,
        onSurfaceVariant = MijickColors.TextSecondary,
        error = MijickColors.BackgroundRed,
        onError = MijickColors.BackgroundInverted,
    )
    CompositionLocalProvider(LocalMijickColors provides MijickExtendedColors()) {
        MaterialTheme(colorScheme = colorScheme, content = content)
    }
}
