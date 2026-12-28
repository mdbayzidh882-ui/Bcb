package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val AutoCaptionColorScheme =
  darkColorScheme(
    primary = CyanPrimary,
    onPrimary = OnCyanPrimary,
    secondary = VioletSecondary,
    onSecondary = OnVioletSecondary,
    background = ObsidianBg,
    onBackground = SoftInk,
    surface = ObsidianSurface,
    onSurface = SoftInk,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = MutedInk,
    outline = CosmicOutline,
    error = RoseError,
    onError = ObsidianBg,
  )

@Composable
fun MyApplicationTheme(
  content: @Composable () -> Unit,
) {
  MaterialTheme(
    colorScheme = AutoCaptionColorScheme,
    typography = Typography,
    content = content,
  )
}
