package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.VideoSettings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.GenerationStepStatus
import com.example.ui.VideoCreationState
import com.example.ui.components.BideoBackdrop
import com.example.ui.components.BideoBadge
import com.example.ui.components.BideoCard
import com.example.ui.components.BideoDivider
import com.example.ui.components.BideoProgressRail
import com.example.ui.components.LocalAnimateVisualPreviews
import com.example.ui.components.bideoEnter
import com.example.ui.components.rememberBideoReducedMotion
import com.example.ui.theme.AuroraCyan
import com.example.ui.theme.BideoGradients
import com.example.ui.theme.BideoRadii
import com.example.ui.theme.BideoSpace
import com.example.ui.theme.EmberAmber
import com.example.ui.theme.EmberFlame
import com.example.ui.theme.EyebrowStyle
import com.example.ui.theme.MintAccent
import com.example.ui.theme.MintTint
import com.example.ui.theme.SoftMintBorder
import com.example.ui.theme.TextMid

@Composable
fun GeneratingScreen(
    state: VideoCreationState.Loading,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler { onCancel() }

    val targetFraction = (state.percent / 100f).coerceIn(0.02f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = 360),
        label = "generation_progress_bar",
    )
    val displayProgress = if (LocalAnimateVisualPreviews.current) animatedProgress else targetFraction

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("generating_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        BideoBackdrop(
            modifier = Modifier.matchParentSize(),
            emberAlpha = 0.20f,
            auroraAlpha = 0.14f,
        )
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
                .bideoEnter(offsetY = 26.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 12.dp),
        ) {
            // Top bar: "Generating" on left, "Cancel" on right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(EmberFlame),
                    )
                    Spacer(modifier = Modifier.width(BideoSpace.sm))
                    Text(
                        text = stringResource(R.string.generating_screen_title),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("generating_header_title"),
                    )
                }
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("cancel_generation_button"),
                ) {
                    Text(
                        text = stringResource(R.string.cancel_cta),
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            // Headline: "Creating Video"
            Text(
                text = stringResource(R.string.creating_video_title),
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontWeight = FontWeight.Bold,
                    brush = BideoGradients.EmberSweep,
                ),
                modifier = Modifier.testTag("creating_video_heading"),
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Mint green badge: "⚡ Runs safely in background"
            Surface(
                shape = RoundedCornerShape(BideoRadii.pill),
                color = MintTint,
                border = BorderStroke(1.dp, SoftMintBorder),
                modifier = Modifier.testTag("background_safe_badge"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Bolt,
                        contentDescription = null,
                        tint = MintAccent,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = stringResource(R.string.runs_safely_in_background),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MintAccent,
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Helper copy
            Text(
                text = stringResource(R.string.background_helper_copy),
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(28.dp))

            // Percentage + crisp black linear bar + sub-status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = "${state.percent}% completed",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("generation_percent_text"),
                )
                Text(
                    text = "Rendering in background",
                    style = EyebrowStyle.copy(fontSize = 9.5.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(BideoSpace.sm))

            BideoProgressRail(
                fraction = displayProgress,
                height = 8.dp,
                modifier = Modifier.testTag("generation_progress_bar"),
            )

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = state.statusMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("generation_status_subtitle"),
            )

            Spacer(modifier = Modifier.height(28.dp))

            // 4-step live checklist card
            BideoCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("generation_steps_card"),
                contentPadding = BideoSpace.md,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    PipelineStepRow(
                        label = stringResource(R.string.step_analyze_script_scenes),
                        icon = Icons.Filled.AutoAwesome,
                        status = state.scriptStatus,
                        tag = "step_analyze_script",
                    )
                    BideoDivider()
                    PipelineStepRow(
                        label = stringResource(R.string.step_generate_voiceover_audio),
                        icon = Icons.Filled.GraphicEq,
                        status = state.voiceoverStatus,
                        tag = "step_generate_voiceover",
                    )
                    BideoDivider()
                    PipelineStepRow(
                        label = stringResource(R.string.step_download_visual_clips),
                        icon = Icons.Filled.Movie,
                        status = state.visualsStatus,
                        tag = "step_download_visuals",
                    )
                    BideoDivider()
                    PipelineStepRow(
                        label = stringResource(R.string.step_rendering),
                        icon = Icons.Filled.VideoSettings,
                        status = state.renderingStatus,
                        tag = "step_rendering",
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun PipelineStepRow(
    label: String,
    icon: ImageVector,
    status: GenerationStepStatus,
    tag: String,
) {
    // Active step breathes slowly so the checklist feels alive without spinning extra widgets.
    val reduced = rememberBideoReducedMotion()
    val animate = status == GenerationStepStatus.IN_PROGRESS && !reduced && LocalAnimateVisualPreviews.current
    val stepTransition = rememberInfiniteTransition(label = "stepPulse")
    val pulse by stepTransition.animateFloat(
        initialValue = 0f,
        targetValue = if (animate) 1f else 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "stepPulseValue",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val circleBrush = when (status) {
            GenerationStepStatus.DONE -> Brush.linearGradient(listOf(MintAccent, AuroraCyan))
            GenerationStepStatus.IN_PROGRESS -> BideoGradients.EmberSweep
            GenerationStepStatus.PENDING -> Brush.linearGradient(
                listOf(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.colorScheme.surfaceContainerLow),
            )
        }
        val iconTint = when (status) {
            GenerationStepStatus.DONE, GenerationStepStatus.IN_PROGRESS -> Color(0xFF080A0F)
            GenerationStepStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
        }

        Box(
            modifier = Modifier
                .size(40.dp)
                .then(
                    if (status == GenerationStepStatus.IN_PROGRESS) {
                        Modifier.shadow(
                            elevation = (10f + pulse * 6f).dp,
                            shape = CircleShape,
                            clip = false,
                            ambientColor = EmberFlame.copy(alpha = 0.5f),
                            spotColor = EmberFlame.copy(alpha = 0.7f),
                        )
                    } else {
                        Modifier
                    },
                )
                .graphicsLayer {
                    val s = if (status == GenerationStepStatus.IN_PROGRESS) 1f + pulse * 0.045f else 1f
                    scaleX = s
                    scaleY = s
                }
                .clip(CircleShape)
                .background(circleBrush),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (status == GenerationStepStatus.DONE) Icons.Filled.Check else icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = if (status == GenerationStepStatus.PENDING) FontWeight.Normal else FontWeight.Medium,
                fontSize = 16.sp,
            ),
            color = if (status == GenerationStepStatus.PENDING) {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.weight(1f),
        )

        Spacer(modifier = Modifier.width(BideoSpace.sm))

        when (status) {
            GenerationStepStatus.DONE -> BideoBadge(
                text = "Done",
                tone = MintAccent,
                container = MintTint,
            )

            GenerationStepStatus.IN_PROGRESS -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BideoSpace.hair),
            ) {
                if (LocalAnimateVisualPreviews.current) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 1.8.dp,
                        color = EmberAmber,
                    )
                }
                BideoBadge(text = "Working")
            }

            GenerationStepStatus.PENDING -> BideoBadge(
                text = "Queued",
                tone = TextMid,
                container = Color(0xFF1A202C),
            )
        }
    }
}
