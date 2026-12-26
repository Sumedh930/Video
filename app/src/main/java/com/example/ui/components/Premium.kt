package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.example.ui.theme.EmberTint
import com.example.ui.theme.EyebrowStyle
import com.example.ui.theme.Hairline
import com.example.ui.theme.InkCanvas
import com.example.ui.theme.SurfaceBase
import com.example.ui.theme.SurfaceHighest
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
    fillWidth: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.then(if (fillWidth) Modifier.fillMaxWidth() else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (fillWidth) Arrangement.SpaceBetween else Arrangement.Start,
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
    shape: Shape = RoundedCornerShape(BideoRadii.control),
) {
    val interactionSource = remember { MutableInteractionSource() }
    val tick = rememberBideoTick()
    Box(
        modifier = modifier
            .height(height)
            .bideoPress(interactionSource, enabled)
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
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                onClick = {
                    if (enabled && !selected) tick()
                    onClick()
                },
            )
            .bideoSelected(selected),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (label.length > 9) BideoSpace.sm else BideoSpace.md),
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
    val interactionSource = remember { MutableInteractionSource() }
    val confirm = rememberBideoConfirm()
    val live = enabled && !loading
    Box(
        modifier = modifier
            .height(height)
            .bideoPress(interactionSource, live, pressedScale = 0.985f)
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
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = live,
                onClick = {
                    confirm()
                    onClick()
                },
            ),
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
    val interactionSource = remember { MutableInteractionSource() }
    val tick = rememberBideoTick()
    Box(
        modifier = modifier
            .height(height)
            .bideoPress(interactionSource, enabled)
            .clip(shape)
            .background(Brush.linearGradient(listOf(SurfaceRaised, SurfaceRaised)), shape)
            .border(1.dp, BideoGradients.Hairline, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                onClick = {
                    if (enabled) tick()
                    onClick()
                },
            ),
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
    val reduced = rememberBideoReducedMotion()
    val shape = RoundedCornerShape(BideoRadii.pill)
    val target = if (fraction == null) 0.34f else fraction.coerceIn(0.04f, 1f)
    val animated by animateFloatAsState(
        targetValue = target,
        animationSpec = if (reduced) snap() else spring(dampingRatio = 0.8f, stiffness = 190f),
        label = "bideoRail",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF1B2130), Color(0xFF1B2130))), shape),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(animated)
                .fillMaxSize()
                .shadow(
                    elevation = if (fraction == null) 6.dp else 4.dp,
                    shape = shape,
                    clip = false,
                    ambientColor = EmberFlame.copy(alpha = 0.5f),
                    spotColor = EmberFlame.copy(alpha = 0.6f),
                )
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

// ---------------------------------------------------------------------------
// Feel: motion, touch feedback, shimmer, semantics
// ---------------------------------------------------------------------------

/** True when the user turned system animations off — every decorative motion in the studio defers to it. */
@Composable
fun rememberBideoReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

/** Light tick on selection-style controls; silently ignored on devices without a vibrator. */
@Composable
fun rememberBideoTick(): () -> Unit {
    val haptics = LocalHapticFeedback.current
    return { runCatching { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) } }
}

/** Firmer confirmation for a committed action (generate, save, apply). */
@Composable
fun rememberBideoConfirm(): () -> Unit {
    val haptics = LocalHapticFeedback.current
    return { runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) } }
}

/** Spring press-scale. Pass the same interaction source the clickable uses, or nothing happens. */
@Composable
fun Modifier.bideoPress(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.972f,
): Modifier {
    val reduced = rememberBideoReducedMotion()
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && !reduced && pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 680f),
        label = "bideoPress",
    )
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

/** Tells TalkBack (and selection-pinned tests) that this node is the chosen one. */
fun Modifier.bideoSelected(selected: Boolean): Modifier = semantics { this.selected = selected }

/**
 * One-shot entrance for a screen that just replaced another one: fades up a short distance.
 * Only ever animates in, so no two screens are ever on screen at the same time.
 */
@Composable
fun Modifier.bideoEnter(
    offsetY: Dp = 20.dp,
    durationMillis: Int = 320,
): Modifier {
    val reduced = rememberBideoReducedMotion()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val alpha by animateFloatAsState(
        targetValue = if (reduced || shown) 1f else 0f,
        animationSpec = tween(durationMillis = if (reduced) 0 else durationMillis),
        label = "bideoEnterAlpha",
    )
    val shift by animateDpAsState(
        targetValue = if (reduced || shown) 0.dp else offsetY,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 320f),
        label = "bideoEnterShift",
    )
    return this.alpha(alpha).offset(y = shift)
}

/** Slow sheen that sweeps a surface while work is in flight. */
@Composable
fun BideoShimmer(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(BideoRadii.tile),
    visible: Boolean = true,
) {
    val reduced = rememberBideoReducedMotion()
    val transition = rememberInfiniteTransition(label = "shimmer")
    val shift by transition.animateFloat(
        initialValue = -1f,
        targetValue = if (reduced) -1f else 2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (reduced) 1 else 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerShift",
    )
    if (!visible) return
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.White.copy(alpha = if (reduced) 0.03f else 0.07f),
                        Color.Transparent,
                    ),
                    startX = shift * 1000f,
                    endX = shift * 1000f + 620f,
                ),
            ),
    )
}

/** Ember switch — same role as M3 Switch, tuned to the studio palette. */
@Composable
fun BideoSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tag: String? = null,
) {
    val tick = rememberBideoTick()
    Switch(
        checked = checked,
        onCheckedChange = { next ->
            if (enabled) tick()
            onCheckedChange(next)
        },
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = InkCanvas,
            checkedTrackColor = EmberFlame,
            checkedBorderColor = EmberFlame,
            uncheckedThumbColor = TextMid,
            uncheckedTrackColor = SurfaceHighest,
            uncheckedBorderColor = Hairline,
        ),
        modifier = modifier.then(if (tag != null) Modifier.testTag(tag) else Modifier),
    )
}

/** Slider skin shared by every volume, scrub and pace control. */
@Composable
fun bideoSliderColors(): SliderColors = SliderDefaults.colors(
    thumbColor = EmberAmber,
    activeTrackColor = EmberFlame,
    inactiveTrackColor = SurfaceHighest,
    disabledThumbColor = TextMid,
    disabledActiveTrackColor = SurfaceHighest,
)

/** Circular icon control with a hairline ring — player chrome, row actions, sheet corners. */
@Composable
fun BideoChromeIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 18.dp,
    accent: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val shape = CircleShape
    Box(
        modifier = modifier
            .size(size)
            .bideoPress(interactionSource)
            .clip(shape)
            .background(
                if (accent) {
                    Brush.linearGradient(listOf(EmberAmber, EmberFlame))
                } else {
                    Brush.linearGradient(listOf(SurfaceRaised, SurfaceBase))
                },
                shape,
            )
            .border(
                width = 1.dp,
                brush = BideoGradients.Hairline,
                shape = shape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (accent) InkCanvas else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(iconSize),
        )
    }
}

/** Small status pill — counts, aspect ratios, "saved", "ready". */
@Composable
fun BideoBadge(
    text: String,
    modifier: Modifier = Modifier,
    tone: Color = EmberAmber,
    container: Color = EmberTint,
    dot: Boolean = false,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(BideoRadii.pill))
            .background(container)
            .padding(horizontal = BideoSpace.sm, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(tone),
            )
            Spacer(modifier = Modifier.width(BideoSpace.hair))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = tone,
            maxLines = 1,
        )
    }
}

/** Studio snackbar: obsidian pill with an ember rule instead of the default M3 block. */
@Composable
fun BideoSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    SnackbarHost(hostState = hostState, modifier = modifier) { data ->
        val shape = RoundedCornerShape(BideoRadii.control)
        Surface(
            shape = shape,
            color = SurfaceHighest,
            border = BorderStroke(1.dp, BideoGradients.Hairline),
            modifier = Modifier.padding(horizontal = BideoSpace.lg, vertical = BideoSpace.md),
        ) {
            Row(
                modifier = Modifier.padding(start = BideoSpace.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BideoSpace.xs),
            ) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(26.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(BideoGradients.EmberSweep),
                )
                Spacer(modifier = Modifier.width(BideoSpace.sm))
                Text(
                    text = data.visuals.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = BideoSpace.md),
                )
                if (data.visuals.actionLabel != null) {
                    TextButton(onClick = data::performAction) {
                        Text(
                            text = data.visuals.actionLabel.orEmpty(),
                            style = MaterialTheme.typography.labelLarge,
                            color = EmberAmber,
                        )
                    }
                }
                IconButton(onClick = data::dismiss) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Dismiss",
                        tint = TextMid,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
