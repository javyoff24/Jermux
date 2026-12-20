package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val JermuxDarkColorScheme = darkColorScheme(
    primary = JermuxEmerald,
    onPrimary = Color(0xFF041D11),
    primaryContainer = JermuxEmeraldDark,
    onPrimaryContainer = Color(0xFF9DF2C4),
    secondary = JermuxCyan,
    onSecondary = Color(0xFF031F29),
    secondaryContainer = JermuxCyanDark,
    onSecondaryContainer = Color(0xFFA8E8FC),
    tertiary = JermuxAmber,
    onTertiary = Color(0xFF281A04),
    tertiaryContainer = JermuxAmberDark,
    onTertiaryContainer = Color(0xFFFFDDA8),
    error = JermuxCrimson,
    onError = Color(0xFF2B0707),
    errorContainer = JermuxCrimsonDark,
    onErrorContainer = Color(0xFFFFB5B3),
    background = JermuxObsidian,
    onBackground = JermuxInkLight,
    surface = JermuxSurface,
    onSurface = JermuxInkLight,
    surfaceVariant = JermuxSurfaceHigh,
    onSurfaceVariant = JermuxInkMuted,
    surfaceContainerLowest = Color(0xFF070A0F),
    surfaceContainerLow = JermuxSurface,
    surfaceContainer = Color(0xFF141B28),
    surfaceContainerHigh = JermuxSurfaceHigh,
    surfaceContainerHighest = JermuxSurfaceHighest,
    outline = JermuxBorder,
    outlineVariant = Color(0xFF1A2434)
)

private val JermuxLightColorScheme = lightColorScheme(
    primary = JermuxLightPrimary,
    onPrimary = Color.White,
    primaryContainer = JermuxLightPrimaryContainer,
    onPrimaryContainer = Color(0xFF042F2E),
    secondary = JermuxLightSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF0C4A6E),
    tertiary = Color(0xFFB45309),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF451A03),
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    background = JermuxPaper,
    onBackground = JermuxLightInk,
    surface = JermuxLightSurface,
    onSurface = JermuxLightInk,
    surfaceVariant = JermuxLightSurfaceHigh,
    onSurfaceVariant = JermuxLightInkMuted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = Color(0xFFF1F5F9),
    surfaceContainerHigh = JermuxLightSurfaceHigh,
    surfaceContainerHighest = Color(0xFFE2E8F0),
    outline = JermuxLightBorder,
    outlineVariant = Color(0xFFE2E8F0)
)

@Composable
fun JermuxTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) JermuxDarkColorScheme else JermuxLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = JermuxTypography,
        shapes = JermuxShapes,
        content = content
    )
}
