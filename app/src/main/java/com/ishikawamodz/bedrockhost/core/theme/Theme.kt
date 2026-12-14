package com.ishikawamodz.bedrockhost.core.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

val SoftGraphiteColorScheme = darkColorScheme(
    primary = BedrockColors.CobaltAccent,
    onPrimary = BedrockColors.TextPrimary,
    primaryContainer = BedrockColors.CobaltMuted,
    onPrimaryContainer = BedrockColors.TextPrimary,
    secondary = BedrockColors.CobaltAccent,
    onSecondary = BedrockColors.TextPrimary,
    secondaryContainer = BedrockColors.GraphiteElevated,
    onSecondaryContainer = BedrockColors.TextPrimary,
    tertiary = BedrockColors.StatusOnline,
    onTertiary = BedrockColors.GraphiteBase,
    background = BedrockColors.GraphiteBase,
    onBackground = BedrockColors.TextPrimary,
    surface = BedrockColors.GraphiteSurface,
    onSurface = BedrockColors.TextPrimary,
    surfaceVariant = BedrockColors.GraphiteElevated,
    onSurfaceVariant = BedrockColors.TextSecondary,
    surfaceContainerLowest = BedrockColors.GraphiteBase,
    surfaceContainerLow = BedrockColors.GraphiteSurface,
    surfaceContainer = BedrockColors.GraphiteSurface,
    surfaceContainerHigh = BedrockColors.GraphiteElevated,
    surfaceContainerHighest = BedrockColors.GraphiteBorder,
    outline = BedrockColors.GraphiteBorder,
    outlineVariant = BedrockColors.GraphiteBorder,
    error = BedrockColors.StatusError,
    onError = BedrockColors.TextPrimary,
    errorContainer = BedrockColors.StatusErrorContainer,
    onErrorContainer = BedrockColors.TextPrimary,
)

@Composable
fun BedrockHostTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = SoftGraphiteColorScheme,
        typography = BedrockHostTypography,
        content = content,
    )
}
