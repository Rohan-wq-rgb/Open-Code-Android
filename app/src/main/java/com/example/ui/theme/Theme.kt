package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val OpenCodeColorScheme = darkColorScheme(
    primary = OcAccent,
    onPrimary = Color(0xFF1A1918),
    primaryContainer = Color(0xFF3B241C),
    onPrimaryContainer = OcInk,
    secondary = OcOk,
    onSecondary = Color(0xFF1A1918),
    secondaryContainer = OcSurface,
    onSecondaryContainer = OcInk,
    tertiary = OcLink,
    onTertiary = Color(0xFF1A1918),
    background = OcBg,
    onBackground = OcInk,
    surface = OcSurface,
    onSurface = OcInk,
    surfaceVariant = OcCodeBg,
    onSurfaceVariant = OcMuted,
    outline = OcLine,
    outlineVariant = OcDim,
    error = OcError,
    onError = Color(0xFF1A1918),
)

@Composable
fun OpenCodeTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = OpenCodeColorScheme,
        typography = OpenCodeTypography,
        content = content,
    )
}
