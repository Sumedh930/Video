package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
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
import com.example.ui.components.LocalAnimateVisualPreviews
import com.example.ui.theme.EmeraldDeep
import com.example.ui.theme.SoftMintBg
import com.example.ui.theme.SoftMintBorder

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
            .background(MaterialTheme.colorScheme.surface)
            .testTag("generating_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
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
                Text(
                    text = stringResource(R.string.generating_screen_title),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 21.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("generating_header_title"),
                )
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
                    fontSize = 29.sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("creating_video_heading"),
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Mint green badge: "⚡ Runs safely in background"
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = SoftMintBg,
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
                        tint = EmeraldDeep,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = stringResource(R.string.runs_safely_in_background),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                        ),
                        color = EmeraldDeep,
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
            Text(
                text = "${state.percent}% completed",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("generation_percent_text"),
            )

            Spacer(modifier = Modifier.height(10.dp))

            LinearProgressIndicator(
                progress = { displayProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .testTag("generation_progress_bar"),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                strokeCap = StrokeCap.Round,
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
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("generation_steps_card"),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shadowElevation = 1.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 6.dp),
                ) {
                    PipelineStepRow(
                        label = stringResource(R.string.step_analyze_script_scenes),
                        icon = Icons.Filled.AutoAwesome,
                        status = state.scriptStatus,
                        tag = "step_analyze_script",
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                    PipelineStepRow(
                        label = stringResource(R.string.step_generate_voiceover_audio),
                        icon = Icons.Filled.GraphicEq,
                        status = state.voiceoverStatus,
                        tag = "step_generate_voiceover",
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                    PipelineStepRow(
                        label = stringResource(R.string.step_download_visual_clips),
                        icon = Icons.Filled.Movie,
                        status = state.visualsStatus,
                        tag = "step_download_visuals",
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val circleBg = when (status) {
            GenerationStepStatus.DONE -> SoftMintBg
            GenerationStepStatus.IN_PROGRESS -> MaterialTheme.colorScheme.primary
            GenerationStepStatus.PENDING -> MaterialTheme.colorScheme.surfaceVariant
        }
        val iconTint = when (status) {
            GenerationStepStatus.DONE -> EmeraldDeep
            GenerationStepStatus.IN_PROGRESS -> MaterialTheme.colorScheme.onPrimary
            GenerationStepStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
        }

        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(circleBg),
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

        if (status == GenerationStepStatus.IN_PROGRESS && LocalAnimateVisualPreviews.current) {
            Spacer(modifier = Modifier.width(10.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
