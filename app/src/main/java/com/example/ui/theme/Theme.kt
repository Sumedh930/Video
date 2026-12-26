package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val BideoLightColorScheme = lightColorScheme(
    primary = InkBlack,
    onPrimary = CardPureWhite,
    primaryContainer = SoftSurfaceTint,
    onPrimaryContainer = InkBlack,
    secondary = InkCharcoal,
    onSecondary = CardPureWhite,
    secondaryContainer = SoftSurfaceTint,
    onSecondaryContainer = InkBlack,
    background = CanvasOffWhite,
    onBackground = InkBlack,
    surface = CardPureWhite,
    onSurface = InkBlack,
    surfaceVariant = SoftSurfaceTint,
    onSurfaceVariant = MutedSlate,
    surfaceContainerLowest = CardPureWhite,
    surfaceContainerLow = CanvasOffWhite,
    surfaceContainer = SoftSurfaceTint,
    surfaceContainerHigh = HairlineBorder,
    outline = HairlineBorder,
    outlineVariant = SoftSurfaceTint,
    error = SoftErrorText,
    onError = CardPureWhite,
    errorContainer = SoftErrorBg,
    onErrorContainer = SoftErrorText,
)

private val BideoShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun BideoTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = BideoLightColorScheme,
        typography = Typography,
        shapes = BideoShapes,
        content = content,
    )
}
