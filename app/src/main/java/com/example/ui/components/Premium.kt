package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.AMBIENT_AURORA_ALPHA
import com.example.ui.theme.AMBIENT_EMBER_ALPHA
import com.example.ui.theme.AuroraViolet
import com.example.ui.theme.BideoGradients
import com.example.ui.theme.BideoRadii
import com.example.ui.theme.BideoSpace
import com.example.ui.theme.EmberAmber
import com.example.ui.theme.EmberCrimson
import com.example.ui.theme.EmberFlame
import com.example.ui.theme.EyebrowStyle
import com.example.ui.theme.Hairline
import com.example.ui.theme.SurfaceRaised
import com.example.ui.theme.TextMid

// ---------------------------------------------------------------------------
// Bideo premium primitives
// ---------------------------------------------------------------------------
// Every surface in the studio is lit the same way: an obsidian fill, a faint sheen across the top
// edge, and a gradient hairline instead of a flat 1px border. Screens compose these instead of
// restating the recipe, so retuning the look means touching one file.

private val InkFill = Color(0xFF080A0F)

/** Studio card: dark fill, top-edge sheen, gradient hairline. */
@Composable
fun BideoCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(BideoRadii.card),
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentPadding: Dp = BideoSpace.lg,
    selected: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
            .background(BideoGradients.CardSheen)
            .border(
                width = if (selected) 1.4.dp else 1.dp,
                brush = if (selected) BideoGradients.EmberBorder else BideoGradients.Hairline,
                shape = shape,
            )
            .padding(contentPadding),
        content = content,
    )
}

/** Same card, laid out as a row — used for the compact toggle and status rows. */
@Composable
fun BideoCardRow(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(BideoRadii.control),
    containerColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    contentPadding: Dp = BideoSpace.md,
    selected: Boolean = false,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
            .background(BideoGradients.CardSheen)
            .border(
                width = if (selected) 1.4.dp else 1.dp,
                brush = if (selected) BideoGradients.EmberBorder else BideoGradients.Hairline,
                shape = shape,
            )
            .padding(contentPadding),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
}

/**
 * Ambient studio backdrop: soft radial washes over the canvas so the app never shows a flat, dead
 * background. Draw behind content — it adds no semantics and never intercepts touches.
 */
@Composable
fun BideoBackdrop(
    modifier: Modifier = Modifier,
    emberAlpha: Float = AMBIENT_EMBER_ALPHA,
    auroraAlpha: Float = AMBIENT_AURORA_ALPHA,
) {
    Canvas(modifier) {
        val longest = size.maxDimension
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(EmberFlame.copy(alpha = emberAlpha), Color.Transparent),
            ),
            center = Offset(size.width * 0.88f, size.height * 0.02f),
            radius = longest * 0.62f,
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(AuroraViolet.copy(alpha = auroraAlpha), Color.Transparent),
            ),
            center = Offset(size.width * 0.02f, size.height * 0.34f),
            radius = longest * 0.5f,
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(EmberCrimson.copy(alpha = emberAlpha * 0.6f), Color.Transparent),
            ),
            center = Offset(size.width * 0.7f, size.height * 0.98f),
            radius = longest * 0.45f,
        )
    }
}

/** Tracked-out mono label that sits above a control group. */
@Composable
fun SectionEyebrow(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(width = 3.dp, height = 12.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(BideoGradients.EmberSweep),
            )
            Spacer(modifier = Modifier.width(BideoSpace.xs))
            Text(
                text = text.uppercase(),
                style = EyebrowStyle,
                color = color,
            )
        }
        trailing?.invoke()
    }
}

/** Brand lockup: the vector mark plus the gradient wordmark. */
@Composable
fun BideoWordmark(
    modifier: Modifier = Modifier,
    markSize: Dp = 32.dp,
    wordmark: String = "Bideo",
    tag: String? = null,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_bideo_mark),
            contentDescription = null,
            modifier = Modifier
                .size(markSize)
                .clip(RoundedCornerShape((markSize.value * 0.24f).dp)),
        )
        Spacer(modifier = Modifier.width(BideoSpace.sm))
        Text(
            text = wordmark,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.8).sp,
                brush = BideoGradients.Wordmark,
            ),
            modifier = tag?.let { Modifier.testTag(it) } ?: Modifier,
        )
    }
}

/** Icon inside a tinted squircle — the standard badge for section and pipeline rows. */
@Composable
fun IconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 19.dp,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    container: Color = SurfaceRaised,
    brush: Brush? = null,
    contentDescription: String? = null,
) {
    val shape = RoundedCornerShape((size.value * 0.31f).dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(brush ?: Brush.linearGradient(listOf(container, container)))
            .border(1.dp, BideoGradients.Hairline, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

/** Gradient-filled pill chip used by every segmented control in the studio. */
@Composable
fun BideoChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    maxLines: Int = 1,
) {
    val shape = RoundedCornerShape(BideoRadii.control)
    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(
                if (selected) {
                    Brush.linearGradient(
                        listOf(EmberAmber.copy(alpha = 0.22f), EmberCrimson.copy(alpha = 0.16f)),
                    )
                } else {
                    Brush.linearGradient(listOf(SurfaceRaised, SurfaceRaised))
                },
                shape,
            )
            .border(
                width = if (selected) 1.3.dp else 1.dp,
                brush = if (selected) BideoGradients.EmberBorder else BideoGradients.Hairline,
                shape = shape,
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = BideoSpace.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) EmberAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(BideoSpace.hair))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = when {
                    !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    selected -> EmberAmber
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = maxLines,
            )
        }
    }
}

/** Primary call to action: ember gradient, soft glow, optional inline spinner. */
@Composable
fun EmberButton(
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
    height: Dp = 54.dp,
) {
    val shape = RoundedCornerShape(BideoRadii.control)
    Box(
        modifier = modifier
            .height(height)
            .shadow(
                elevation = if (enabled) 16.dp else 0.dp,
                shape = shape,
                clip = false,
                ambientColor = EmberFlame.copy(alpha = 0.45f),
                spotColor = EmberFlame.copy(alpha = 0.65f),
            )
            .clip(shape)
            .background(
                if (enabled) BideoGradients.EmberSweep
                else Brush.linearGradient(listOf(SurfaceRaised, SurfaceRaised)),
                shape,
            )
            .border(1.dp, BideoGradients.Hairline, shape)
            .clickable(enabled = enabled && !loading, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(17.dp),
                    strokeWidth = 2.dp,
                    color = InkFill,
                )
                Spacer(modifier = Modifier.width(BideoSpace.sm))
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = InkFill,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(BideoSpace.xs))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.1.sp,
                ),
                color = if (enabled) InkFill else TextMid,
            )
        }
    }
}

/** Secondary action: quiet, outlined, never competes with the ember CTA. */
@Composable
fun EmberGhostButton(
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    height: Dp = 54.dp,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    val shape = RoundedCornerShape(BideoRadii.control)
    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(Brush.linearGradient(listOf(SurfaceRaised, SurfaceRaised)), shape)
            .border(1.dp, BideoGradients.Hairline, shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = BideoSpace.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = if (enabled) 1f else 0.4f),
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(BideoSpace.xs))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor.copy(alpha = if (enabled) 1f else 0.4f),
                maxLines = 1,
            )
        }
    }
}

/** Gradient progress rail; sweeps a short stub when the fraction is still unknown. */
@Composable
fun BideoProgressRail(
    fraction: Float?,
    modifier: Modifier = Modifier,
    height: Dp = 7.dp,
) {
    val shape = RoundedCornerShape(BideoRadii.pill)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF1B2130), Color(0xFF1B2130))), shape),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(if (fraction == null) 0.34f else fraction.coerceIn(0.04f, 1f))
                .fillMaxSize()
                .background(BideoGradients.EmberSweep, shape),
        )
    }
}

/** Thin luminous rule that breaks up long cards without a heavy divider. */
@Composable
fun BideoDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(
                Brush.horizontalGradient(
                    listOf(Color.Transparent, Color.White.copy(alpha = 0.09f), Color.Transparent),
                ),
            ),
    )
}

/** Shared text-field skin: sunken well, ember focus ring. */
@Composable
fun bideoFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedTextColor = MaterialTheme.colorScheme.onSurface,
    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
    focusedBorderColor = EmberFlame,
    unfocusedBorderColor = Hairline,
    cursorColor = EmberAmber,
    focusedLabelColor = EmberAmber,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
)
