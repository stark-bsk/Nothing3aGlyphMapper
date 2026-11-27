package com.nothing.glyphmapper.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

val NothingBlack = Color(0xFF000000)
val NothingCard = Color(0xFF121212)
val NothingCardElevated = Color(0xFF1C1C1C)
val NothingHairline = Color(0xFF2A2A2A)
val NothingWhite = Color(0xFFF5F5F5)
val NothingMuted = Color(0xFF8E8E93)
val NothingRedFallback = Color(0xFFD71921)

private val NothingFallbackDarkColorScheme = darkColorScheme(
    primary = NothingRedFallback,
    onPrimary = NothingWhite,
    primaryContainer = NothingRedFallback.copy(alpha = 0.18f),
    onPrimaryContainer = NothingWhite,
    secondary = NothingWhite,
    onSecondary = NothingBlack,
    background = NothingBlack,
    onBackground = NothingWhite,
    surface = NothingBlack,
    onSurface = NothingWhite,
    surfaceVariant = NothingCard,
    onSurfaceVariant = NothingMuted,
    surfaceContainer = NothingCard,
    surfaceContainerHigh = NothingCardElevated,
    outline = NothingHairline,
    outlineVariant = NothingHairline
)

@Composable
fun NothingGlyphMapperTheme(
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val baseScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicDarkColorScheme(context)
    } else {
        NothingFallbackDarkColorScheme
    }

    val colorScheme = baseScheme.copy(
        background = NothingBlack,
        onBackground = NothingWhite,
        surface = NothingBlack,
        onSurface = NothingWhite,
        surfaceVariant = NothingCard,
        onSurfaceVariant = NothingMuted,
        surfaceContainer = NothingCard,
        surfaceContainerHigh = NothingCardElevated,
        outline = NothingHairline,
        outlineVariant = NothingHairline
    )

    MaterialTheme(
        colorScheme = colorScheme,
        typography = NothingTypography,
        content = content
    )
}
