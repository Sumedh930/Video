package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Bideo is a studio surface: video thumbnails, caption previews and the player all assume a dark
// canvas, so the app ships one deliberate theme instead of following the system light/dark switch.
private val BideoColorScheme = darkColorScheme(
    primary = EmberFlame,
    onPrimary = InkCanvas,
    primaryContainer = EmberTint,
    onPrimaryContainer = EmberAmber,
    inversePrimary = EmberAmber,

    secondary = AuroraViolet,
    onSecondary = InkCanvas,
    secondaryContainer = AuroraTint,
    onSecondaryContainer = Color(0xFFCFC7FF),

    tertiary = MintAccent,
    onTertiary = InkCanvas,
    tertiaryContainer = MintTint,
    onTertiaryContainer = MintAccent,

    background = InkCanvas,
    onBackground = TextHigh,

    surface = SurfaceBase,
    onSurface = TextHigh,
    surfaceVariant = SurfaceRaised,
    onSurfaceVariant = TextMid,
    surfaceTint = EmberFlame,

    surfaceContainerLowest = Color(0xFF06080C),
    surfaceContainerLow = InkCanvasRaised,
    surfaceContainer = SurfaceBase,
    surfaceContainerHigh = SurfaceRaised,
    surfaceContainerHighest = SurfaceHighest,

    outline = Hairline,
    outlineVariant = HairlineSoft,

    error = ErrorRose,
    onError = Color(0xFF2B0A10),
    errorContainer = ErrorTint,
    onErrorContainer = Color(0xFFFFC2C8),

    inverseSurface = SurfaceHighest,
    inverseOnSurface = TextHigh,

    scrim = Color(0xCC05070A),
)

private val BideoShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

@Composable
fun BideoTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = BideoColorScheme,
        typography = BideoTypography,
        shapes = BideoShapes,
        content = content,
    )
}
