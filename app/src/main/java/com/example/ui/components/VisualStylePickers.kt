package com.example.ui.components

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClosedCaptionDisabled
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.BideoGradients
import com.example.ui.theme.EmberAmber
import com.example.ui.theme.EmberFlame
import com.example.ui.theme.EyebrowStyle
import com.example.data.CaptionStyle
import com.example.data.SceneAnimation
import com.example.data.TextFontStyle
import com.example.data.VideoStyle
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

internal fun VideoStyle.previewGradientColors(): List<Color> = when (this) {
    VideoStyle.CINEMATIC -> listOf(Color(0xFF0F1B33), Color(0xFF282046), Color(0xFF141824))
    VideoStyle.STORYBOOK -> listOf(Color(0xFF4A2511), Color(0xFF8C4A1C), Color(0xFF2B180D))
    VideoStyle.MINIMAL -> listOf(Color(0xFF2B313C), Color(0xFF464E5D), Color(0xFF1E222A))
    VideoStyle.VIBRANT -> listOf(Color(0xFF0E4D64), Color(0xFFD9386A), Color(0xFF231942))
    VideoStyle.NOIR -> listOf(Color(0xFF121212), Color(0xFF3A3A3A), Color(0xFF090909))
}

internal fun TextFontStyle.toComposeTextStyle(baseSizeSp: Float): TextStyle {
    return when (this) {
        TextFontStyle.BOLD_IMPACT -> TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Black,
            fontStyle = FontStyle.Normal,
            fontSize = baseSizeSp.sp,
            letterSpacing = 0.6.sp,
        )

        TextFontStyle.EDITORIAL_SERIF -> TextStyle(
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Bold,
            fontStyle = FontStyle.Normal,
            fontSize = baseSizeSp.sp,
            letterSpacing = 0.3.sp,
        )

        TextFontStyle.PLAYFUL_ITALIC -> TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.ExtraBold,
            fontStyle = FontStyle.Italic,
            fontSize = baseSizeSp.sp,
            letterSpacing = 0.2.sp,
        )

        TextFontStyle.TYPEWRITER_MONO -> TextStyle(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontStyle = FontStyle.Normal,
            fontSize = (baseSizeSp * 0.92f).sp,
            letterSpacing = 0.1.sp,
        )

        TextFontStyle.CLEAN_LIGHT -> TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontStyle = FontStyle.Normal,
            fontSize = (baseSizeSp * 0.95f).sp,
            letterSpacing = 0.5.sp,
        )
    }
}

/**
 * Shared live stage preview that combines Visual Style + Scene Animation +
 * Caption Animation + Text Style so the user immediately sees the exact look.
 */
@Composable
internal fun CombinedLivePreviewStage(
    videoStyle: VideoStyle,
    sceneAnimation: SceneAnimation,
    captionStyle: CaptionStyle,
    textFontStyle: TextFontStyle,
    language: String,
    phaseState: State<Float>,
    activeWordTick: Int,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(112.dp)
            .clip(RoundedCornerShape(16.dp))
            .testTag("live_caption_preview_box"),
    ) {
        AnimatedSceneMiniArtwork(
            animation = sceneAnimation,
            gradientColors = videoStyle.previewGradientColors(),
            phaseState = phaseState,
            modifier = Modifier.fillMaxSize(),
        )

        // Subtle dark readability scrim at bottom
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0x20000000), Color(0x68000000)),
                    )
                ),
        )

        // Top-left compact badge showing live combination
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            PreviewMiniTag(text = "Live Preview")
            PreviewMiniTag(text = sceneAnimation.label)
        }

        // Animated caption layer
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(top = 18.dp, start = 12.dp, end = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (captionStyle == CaptionStyle.OFF) {
                Text(
                    text = "Captions Off",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.72f),
                )
            } else {
                AnimatedCaptionPreviewRow(
                    captionStyle = captionStyle,
                    textFontStyle = textFontStyle,
                    language = language,
                    activeWordTick = activeWordTick,
                    compact = false,
                )
            }
        }
    }
}

@Composable
private fun PreviewMiniTag(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xB305070A))
            .border(1.dp, BideoGradients.Hairline, RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = EyebrowStyle.copy(fontSize = 9.sp, letterSpacing = 0.9.sp),
            color = Color.White.copy(alpha = 0.92f),
        )
    }
}

/**
 * Visual animated card for each Scene Animation option (Zoom, Pan, Beat, Float, Slide, Still).
 */
@Composable
internal fun SceneAnimationVisualCard(
    animation: SceneAnimation,
    videoStyle: VideoStyle,
    selected: Boolean,
    phaseState: State<Float>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    VisualSelectableCardShell(
        width = 102.dp,
        label = animation.label,
        subtitle = animation.shortHint,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
    ) {
        AnimatedSceneMiniArtwork(
            animation = animation,
            gradientColors = videoStyle.previewGradientColors(),
            phaseState = phaseState,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * Visual animated card for each Caption Animation option (Pop, Pill, Neon, Type, Wave, Classic, Bar, Off).
 */
@Composable
internal fun CaptionAnimationVisualCard(
    captionStyle: CaptionStyle,
    textFontStyle: TextFontStyle,
    language: String,
    selected: Boolean,
    activeWordTick: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    VisualSelectableCardShell(
        width = 114.dp,
        label = captionStyle.label,
        subtitle = null,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        colors = listOf(Color(0xFF141B2D), Color(0xFF251E3C)),
                    )
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (captionStyle == CaptionStyle.OFF) {
                Icon(
                    imageVector = Icons.Filled.ClosedCaptionDisabled,
                    contentDescription = "Captions off",
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.size(22.dp),
                )
            } else {
                AnimatedCaptionPreviewRow(
                    captionStyle = captionStyle,
                    textFontStyle = textFontStyle,
                    language = language,
                    activeWordTick = activeWordTick,
                    compact = true,
                )
            }
        }
    }
}

/**
 * Visual typography specimen card for each Text Style option (Bold, Serif, Dynamic, Mono, Clean).
 */
@Composable
internal fun TextStyleVisualCard(
    fontStyle: TextFontStyle,
    language: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val specimen = if (language == "Hindi") "अA" else "Aa"
    val sampleWord = when (language) {
        "Hindi" -> "कहानी"
        "Hinglish" -> "Kahani"
        else -> "Story"
    }

    VisualSelectableCardShell(
        width = 92.dp,
        label = fontStyle.label,
        subtitle = null,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (selected) {
                        Brush.linearGradient(listOf(Color(0xFF241A12), Color(0xFF1A1420)))
                    } else {
                        Brush.linearGradient(listOf(Color(0xFF171C27), Color(0xFF12161F)))
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = specimen,
                    style = fontStyle.toComposeTextStyle(22f),
                    color = if (selected) EmberAmber else Color(0xFFDCE3EF),
                    maxLines = 1,
                )
                Text(
                    text = sampleWord,
                    style = fontStyle.toComposeTextStyle(10f),
                    color = if (selected) EmberAmber.copy(alpha = 0.8f) else Color(0xFF8A94A6),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Visual palette swatch card for each Video Style mood (Cinematic, Storybook, Minimal, Vibrant, Noir).
 */
@Composable
internal fun VideoStyleVisualCard(
    style: VideoStyle,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val staticPhase = remember { mutableFloatStateOf(0.4f) }
    VisualSelectableCardShell(
        width = 92.dp,
        label = style.label,
        subtitle = null,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
    ) {
        AnimatedSceneMiniArtwork(
            animation = SceneAnimation.STATIC,
            gradientColors = style.previewGradientColors(),
            phaseState = staticPhase,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun VisualSelectableCardShell(
    width: Dp,
    label: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    previewContent: @Composable () -> Unit,
) {
    val shellShape = RoundedCornerShape(16.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val tick = rememberBideoTick()

    Surface(
        modifier = modifier
            .width(width)
            .bideoPress(interactionSource)
            .then(
                if (selected) {
                    Modifier.shadow(
                        elevation = 12.dp,
                        shape = shellShape,
                        clip = false,
                        ambientColor = EmberFlame.copy(alpha = 0.4f),
                        spotColor = EmberFlame.copy(alpha = 0.55f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shellShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = {
                    if (!selected) tick()
                    onClick()
                },
            )
            .bideoSelected(selected),
        shape = shellShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (selected) 1.4.dp else 1.dp,
            brush = if (selected) BideoGradients.EmberBorder else BideoGradients.Hairline,
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(10.dp)),
            ) {
                previewContent()

                if (selected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(BideoGradients.EmberSweep),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Selected",
                            tint = Color(0xFF080A0F),
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Draws a stylized mini landscape (sky gradient, sun/moon orb, layered hills) and animates it
 * with the exact camera motion of [SceneAnimation] so the user immediately recognizes each motion.
 */
@Composable
private fun AnimatedSceneMiniArtwork(
    animation: SceneAnimation,
    gradientColors: List<Color>,
    phaseState: State<Float>,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(Color(0xFF0E121D))
            .graphicsLayer {
                val phase = phaseState.value
                val wave = sin(phase * 2.0 * PI).toFloat()
                val scale = when (animation) {
                    SceneAnimation.ZOOM_IN -> 1.0f + 0.24f * phase
                    SceneAnimation.PAN_DRIFT -> 1.18f
                    SceneAnimation.PULSE_BEAT -> {
                        val beat = abs(sin(phase * 4.0 * PI)).toFloat()
                        1.02f + 0.16f * beat * beat
                    }

                    SceneAnimation.FLOAT_WAVE -> 1.12f
                    SceneAnimation.SLIDE_SWIPE -> 1.06f
                    SceneAnimation.STATIC -> 1.0f
                }
                val translateXFrac = when (animation) {
                    SceneAnimation.PAN_DRIFT -> -0.09f + 0.18f * phase
                    SceneAnimation.SLIDE_SWIPE -> {
                        if (phase < 0.28f) (1f - phase / 0.28f) * 0.55f else 0f
                    }

                    else -> 0f
                }
                val translateYFrac = when (animation) {
                    SceneAnimation.FLOAT_WAVE -> wave * 0.08f
                    else -> 0f
                }
                val rotationDeg = when (animation) {
                    SceneAnimation.FLOAT_WAVE -> wave * 2.8f
                    else -> 0f
                }
                val alphaVal = when (animation) {
                    SceneAnimation.STATIC -> 0.86f + 0.14f * ((wave + 1f) / 2f)
                    SceneAnimation.SLIDE_SWIPE -> if (phase < 0.16f) 0.5f + 0.5f * (phase / 0.16f) else 1f
                    else -> 1f
                }
                scaleX = scale
                scaleY = scale
                translationX = size.width * translateXFrac
                translationY = size.height * translateYFrac
                rotationZ = rotationDeg
                alpha = alphaVal
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.linearGradient(
                    colors = gradientColors,
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
            )
            // Glowing sun/moon orb
            drawCircle(
                color = Color.White.copy(alpha = 0.28f),
                radius = size.minDimension * 0.24f,
                center = Offset(size.width * 0.72f, size.height * 0.34f),
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.75f),
                radius = size.minDimension * 0.11f,
                center = Offset(size.width * 0.72f, size.height * 0.34f),
            )
            // Back mountain ridge
            val backRidge = Path().apply {
                moveTo(0f, size.height)
                lineTo(0f, size.height * 0.68f)
                lineTo(size.width * 0.34f, size.height * 0.42f)
                lineTo(size.width * 0.68f, size.height * 0.66f)
                lineTo(size.width, size.height * 0.50f)
                lineTo(size.width, size.height)
                close()
            }
            drawPath(backRidge, color = Color.Black.copy(alpha = 0.28f))

            // Foreground silhouette ridge
            val frontRidge = Path().apply {
                moveTo(0f, size.height)
                lineTo(0f, size.height * 0.80f)
                lineTo(size.width * 0.28f, size.height * 0.62f)
                lineTo(size.width * 0.58f, size.height * 0.78f)
                lineTo(size.width * 0.86f, size.height * 0.58f)
                lineTo(size.width, size.height * 0.74f)
                lineTo(size.width, size.height)
                close()
            }
            drawPath(frontRidge, color = Color.Black.copy(alpha = 0.48f))
        }
    }
}

val LocalAnimateVisualPreviews = compositionLocalOf {
    !Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
}

@Composable
internal fun rememberPreviewAnimationPhaseState(): State<Float> {
    if (!LocalAnimateVisualPreviews.current) {
        return remember { mutableFloatStateOf(0.35f) }
    }
    val transition = rememberInfiniteTransition(label = "bideo_motion_preview")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "motion_phase",
    )
}

@Composable
internal fun rememberCaptionWordTick(): Int {
    val animate = LocalAnimateVisualPreviews.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        while (true) {
            delay(560L)
            tick = (tick + 1) % 60
        }
    }
    return tick
}

@Composable
private fun AnimatedCaptionPreviewRow(
    captionStyle: CaptionStyle,
    textFontStyle: TextFontStyle,
    language: String,
    activeWordTick: Int,
    compact: Boolean,
) {
    val words = remember(language, captionStyle, compact) {
        val raw = when {
            language == "Hindi" && compact -> listOf("जादुई", "कहानी")
            language == "Hindi" -> listOf("जादुई", "कहानी", "शुरू")
            language == "Hinglish" && compact -> listOf("Jadui", "Kahani")
            language == "Hinglish" -> listOf("Jadui", "Kahani", "Shuru")
            compact -> listOf("Watch", "magic")
            else -> listOf("Watch", "this", "magic")
        }
        if (language != "Hindi" && (captionStyle == CaptionStyle.POP || captionStyle == CaptionStyle.NEON)) {
            raw.map { it.uppercase() }
        } else {
            raw
        }
    }

    val activeIdx = activeWordTick % words.size
    val baseFontSp = when {
        compact && captionStyle == CaptionStyle.MINIMAL -> 10.5f
        compact -> 12f
        captionStyle == CaptionStyle.MINIMAL -> 14.5f
        else -> 18f
    }
    val baseTextStyle = textFontStyle.toComposeTextStyle(baseFontSp)

    val containerModifier = if (captionStyle == CaptionStyle.MINIMAL) {
        Modifier
            .clip(RoundedCornerShape(if (compact) 7.dp else 10.dp))
            .background(Color(0xC8111216))
            .padding(horizontal = if (compact) 8.dp else 14.dp, vertical = if (compact) 4.dp else 7.dp)
    } else {
        Modifier.padding(horizontal = if (compact) 4.dp else 10.dp)
    }

    Row(
        modifier = containerModifier,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        words.forEachIndexed { idx, word ->
            // In Typewriter mode, hide words after activeIdx so words appear one by one
            if (captionStyle == CaptionStyle.TYPEWRITER && idx > activeIdx) {
                return@forEachIndexed
            }

            val isActive = idx == activeIdx
            val isSpoken = idx < activeIdx
            val scale by animateFloatAsState(
                targetValue = when {
                    !isActive -> 1f
                    captionStyle == CaptionStyle.POP -> 1.15f
                    captionStyle == CaptionStyle.NEON -> 1.12f
                    captionStyle == CaptionStyle.HIGHLIGHT -> 1.07f
                    captionStyle == CaptionStyle.WAVE -> 1.10f
                    captionStyle == CaptionStyle.CLASSIC -> 1.06f
                    else -> 1f
                },
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 480f),
                label = "caption_preview_scale",
            )
            val waveOffsetY by animateFloatAsState(
                targetValue = if (captionStyle == CaptionStyle.WAVE && isActive) {
                    if (compact) -4f else -7f
                } else {
                    0f
                },
                animationSpec = spring(dampingRatio = 0.45f, stiffness = 520f),
                label = "caption_wave_y",
            )

            val wordBg = if (captionStyle == CaptionStyle.HIGHLIGHT && isActive) {
                Color(0xFF5B4BFF)
            } else {
                Color.Transparent
            }

            val wordColor = when (captionStyle) {
                CaptionStyle.POP -> if (isActive) {
                    if (idx % 2 == 0) Color(0xFFFFE600) else Color(0xFF39FF88)
                } else {
                    Color.White
                }

                CaptionStyle.HIGHLIGHT -> if (isActive) Color.White else Color.White.copy(alpha = 0.88f)
                CaptionStyle.NEON -> when {
                    isActive -> Color(0xFF00F0FF)
                    isSpoken -> Color.White
                    else -> Color.White.copy(alpha = 0.50f)
                }

                CaptionStyle.TYPEWRITER -> if (isActive) Color(0xFF7CFFCB) else Color.White
                CaptionStyle.WAVE -> if (isActive) Color(0xFFFF7AE0) else Color.White
                CaptionStyle.CLASSIC -> if (isActive) Color(0xFFFFF3B0) else Color.White
                CaptionStyle.MINIMAL -> if (idx <= activeIdx) Color.White else Color.White.copy(alpha = 0.50f)
                CaptionStyle.OFF -> Color.Transparent
            }

            val shadow = when (captionStyle) {
                CaptionStyle.NEON -> if (isActive) {
                    Shadow(color = Color(0xFF00F0FF), offset = Offset.Zero, blurRadius = 14f)
                } else {
                    Shadow(color = Color.Black, offset = Offset(0f, 2f), blurRadius = 4f)
                }

                CaptionStyle.POP, CaptionStyle.CLASSIC, CaptionStyle.WAVE -> Shadow(
                    color = Color.Black,
                    offset = Offset(0f, 2.5f),
                    blurRadius = 5f,
                )

                else -> Shadow.None
            }

            val displayText = if (captionStyle == CaptionStyle.TYPEWRITER && isActive) {
                "$word|"
            } else {
                word
            }

            Box(
                modifier = Modifier
                    .offset(y = waveOffsetY.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(RoundedCornerShape(if (compact) 5.dp else 8.dp))
                    .background(wordBg)
                    .padding(
                        horizontal = if (captionStyle == CaptionStyle.HIGHLIGHT) (if (compact) 4.dp else 7.dp) else 1.dp,
                        vertical = if (captionStyle == CaptionStyle.HIGHLIGHT) (if (compact) 2.dp else 3.dp) else 0.dp,
                    ),
            ) {
                Text(
                    text = displayText,
                    style = baseTextStyle.copy(shadow = shadow),
                    color = wordColor,
                    maxLines = 1,
                )
            }
        }
    }
}
