package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = EmeraldPrimary,
    onPrimary = SlateObsidian,
    primaryContainer = EmeraldDeep,
    onPrimaryContainer = ChalkWhite,
    secondary = LaserCyan,
    onSecondary = SlateObsidian,
    secondaryContainer = SlateSurfaceHigh,
    onSecondaryContainer = LaserCyan,
    tertiary = GhostAmber,
    onTertiary = SlateObsidian,
    background = SlateObsidian,
    onBackground = ChalkWhite,
    surface = SlateSurface,
    onSurface = ChalkWhite,
    surfaceVariant = SlateSurfaceHigh,
    onSurfaceVariant = ChalkMuted,
    outline = SlateOutline,
    error = HazardCoral,
    onError = SlateObsidian,
)

private val LightColorScheme = lightColorScheme(
    primary = ClubEmeraldPrimary,
    onPrimary = ClubSurface,
    primaryContainer = ClubSurfaceVariant,
    onPrimaryContainer = ClubSlateText,
    secondary = ColorTokens.CyanAccentLight,
    onSecondary = ClubSurface,
    tertiary = GhostAmber,
    onTertiary = ClubSlateText,
    background = ClubIvory,
    onBackground = ClubSlateText,
    surface = ClubSurface,
    onSurface = ClubSlateText,
    surfaceVariant = ClubSurfaceVariant,
    onSurfaceVariant = ClubMutedText,
    outline = ColorTokens.OutlineLight,
    error = HazardCoral,
    onError = ClubSurface,
)

private object ColorTokens {
    val CyanAccentLight = androidx.compose.ui.graphics.Color(0xFF008394)
    val OutlineLight = androidx.compose.ui.graphics.Color(0xFFB5C7C0)
}

val CueSightShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
)

@Composable
fun CueSightTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = CueSightTypography,
        shapes = CueSightShapes,
        content = content,
    )
}
