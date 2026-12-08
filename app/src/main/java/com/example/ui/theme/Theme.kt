package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class FastShareExtendedColors(
    val card: Color,
    val cardHigh: Color,
    val subtleOutline: Color,
    val innerOutline: Color,
    val cardBorderWidth: Dp,
    val cardShadowElevation: Dp,
    val pill: Color,
    val onPill: Color,
    val avatarBg: Color,
    val avatarFg: Color,
    val success: Color
)

val LocalFastShareColors = staticCompositionLocalOf {
    FastShareExtendedColors(
        card = DarkCard,
        cardHigh = DarkCardHigh,
        subtleOutline = DarkOutline,
        innerOutline = DarkInnerOutline,
        cardBorderWidth = 1.dp,
        cardShadowElevation = 0.dp,
        pill = DarkPill,
        onPill = DarkOnPill,
        avatarBg = DarkOnPill,
        avatarFg = DarkOnPrimary,
        success = DarkSuccess
    )
}

private val FastShareDarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPill,
    onPrimaryContainer = DarkOnPill,
    secondary = DarkPrimary,
    onSecondary = DarkOnPrimary,
    secondaryContainer = DarkPill,
    onSecondaryContainer = DarkOnPill,
    background = DarkBg,
    onBackground = DarkText,
    surface = DarkSurface,
    onSurface = DarkText,
    surfaceVariant = DarkCard,
    onSurfaceVariant = DarkMuted,
    surfaceContainerLowest = DarkBg,
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkCard,
    surfaceContainerHigh = DarkCardHigh,
    surfaceContainerHighest = DarkCardHigh,
    outline = DarkOutlineStrong,
    outlineVariant = DarkOutline,
    error = DarkError,
    onError = DarkOnError
)

private val FastShareLightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPill,
    onPrimaryContainer = LightOnPill,
    secondary = LightPrimary,
    onSecondary = LightOnPrimary,
    secondaryContainer = LightPill,
    onSecondaryContainer = LightOnPill,
    background = LightBg,
    onBackground = LightText,
    surface = LightSurface,
    onSurface = LightText,
    surfaceVariant = LightCard,
    onSurfaceVariant = LightMuted,
    surfaceContainerLowest = LightBg,
    surfaceContainerLow = LightSurface,
    surfaceContainer = LightCard,
    surfaceContainerHigh = LightCardHigh,
    surfaceContainerHighest = LightCardHigh,
    outline = LightOutlineStrong,
    outlineVariant = LightCardBorder,
    error = LightError,
    onError = LightOnError
)

@Composable
fun FastShareTheme(
    darkTheme: Boolean,
    isGujarati: Boolean,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) FastShareDarkColorScheme else FastShareLightColorScheme
    val extendedColors = if (darkTheme) {
        FastShareExtendedColors(
            card = DarkCard,
            cardHigh = DarkCardHigh,
            subtleOutline = DarkOutline,
            innerOutline = DarkInnerOutline,
            cardBorderWidth = 1.dp,
            cardShadowElevation = 0.dp,
            pill = DarkPill,
            onPill = DarkOnPill,
            avatarBg = DarkOnPill,
            avatarFg = DarkOnPrimary,
            success = DarkSuccess
        )
    } else {
        FastShareExtendedColors(
            card = LightCard,
            cardHigh = LightCardHigh,
            subtleOutline = LightCardBorder,
            innerOutline = LightInnerBorder,
            cardBorderWidth = 1.25.dp,
            cardShadowElevation = 3.dp,
            pill = LightPill,
            onPill = LightOnPill,
            avatarBg = LightPill,
            avatarFg = LightOnPill,
            success = LightSuccess
        )
    }

    CompositionLocalProvider(LocalFastShareColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = fastShareTypography(isGujarati = isGujarati),
            content = content
        )
    }
}
