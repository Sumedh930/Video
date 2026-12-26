package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MusicOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.BackgroundMusicMood
import com.example.data.VoicePersona
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Horizontal visual Studio Voice selector with stylized animated waveforms and one-tap audio preview.
 */
@Composable
internal fun StudioVoicePickerSection(
    selectedPersona: VoicePersona,
    previewingPersona: VoicePersona?,
    isPreviewLoading: Boolean,
    readyPersonas: Set<VoicePersona> = emptySet(),
    language: String,
    phaseState: State<Float>,
    onSelect: (VoicePersona) -> Unit,
    onPreviewToggle: (VoicePersona) -> Unit,
) {
    Column(
        modifier = Modifier.testTag("studio_voice_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Studio Voice",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = if (readyPersonas.isNotEmpty()) "${readyPersonas.size}/${VoicePersona.entries.size} ready" else "Tap play to hear",
                style = MaterialTheme.typography.labelSmall,
                color = if (readyPersonas.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VoicePersona.entries.forEach { persona ->
                val isSelected = selectedPersona == persona
                val isPreviewing = previewingPersona == persona
                StudioVoiceCard(
                    persona = persona,
                    language = language,
                    selected = isSelected,
                    isPreviewing = isPreviewing,
                    isLoading = isPreviewing && isPreviewLoading,
                    isReady = persona in readyPersonas,
                    phaseState = phaseState,
                    onSelect = { onSelect(persona) },
                    onPreviewToggle = { onPreviewToggle(persona) },
                    modifier = Modifier.testTag("voice_persona_${persona.apiValue}_card"),
                )
            }
        }
    }
}

@Composable
private fun StudioVoiceCard(
    persona: VoicePersona,
    language: String,
    selected: Boolean,
    isPreviewing: Boolean,
    isLoading: Boolean,
    isReady: Boolean = false,
    phaseState: State<Float>,
    onSelect: () -> Unit,
    onPreviewToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outline
    }
    val gradient = persona.swatchGradient()

    Surface(
        modifier = modifier
            .width(122.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onSelect),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, borderColor),
        shadowElevation = if (selected) 2.dp else 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Brush.linearGradient(gradient)),
            ) {
                // Stylized waveform visualization across the card banner
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 10.dp, end = 42.dp, top = 12.dp, bottom = 12.dp),
                ) {
                    val barCount = 9
                    val gap = 3.dp.toPx()
                    val barW = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(2f)
                    val phase = if (isPreviewing) phaseState.value * 4f * PI.toFloat() else 0.8f

                    for (i in 0 until barCount) {
                        val baseShape = 0.35f + 0.55f * abs(sin((i + 1) * 0.72f))
                        val animBoost = if (isPreviewing) {
                            0.45f + 0.55f * abs(sin(phase + i * 0.65f))
                        } else {
                            0.72f
                        }
                        val barH = (size.height * baseShape * animBoost).coerceIn(4f, size.height)
                        val x = i * (barW + gap)
                        val y = (size.height - barH) * 0.5f
                        drawRoundRect(
                            color = Color.White.copy(alpha = if (isPreviewing) 0.95f else 0.72f),
                            topLeft = Offset(x, y),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(barW, barW),
                        )
                    }
                }

                // Play / Stop preview control button
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 6.dp)
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.42f))
                        .clickable(onClick = onPreviewToggle)
                        .testTag("voice_preview_${persona.apiValue}_button"),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        isLoading && LocalAnimateVisualPreviews.current -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                        }

                        isPreviewing -> {
                            Icon(
                                imageVector = Icons.Filled.Stop,
                                contentDescription = "Stop ${persona.displayName(language)} voice sample",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        else -> {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = "Hear ${persona.displayName(language)} voice sample",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                if (selected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp)
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Selected voice",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(11.dp),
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
                    text = persona.displayName(language),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${persona.genderLabel} · ${persona.toneLabel}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                if (isReady && !isPreviewing) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Instant",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Clean selector for ambient ducked background music moods.
 */
@Composable
internal fun BackgroundMusicPickerSection(
    selectedMood: BackgroundMusicMood,
    onSelect: (BackgroundMusicMood) -> Unit,
) {
    Column(
        modifier = Modifier.testTag("background_music_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Background Music",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BackgroundMusicMood.entries.forEach { mood ->
                val selected = selectedMood == mood
                Surface(
                    modifier = Modifier
                        .height(48.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onSelect(mood) }
                        .testTag("bgm_${mood.apiValue}_chip"),
                    shape = RoundedCornerShape(999.dp),
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.background
                    },
                    border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = mood.icon(),
                            contentDescription = null,
                            tint = if (selected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = mood.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

private fun VoicePersona.swatchGradient(): List<Color> = when (this) {
    VoicePersona.STORYTELLER -> listOf(Color(0xFF1E293B), Color(0xFF3B82F6))
    VoicePersona.WARM_FEMALE -> listOf(Color(0xFF9D174D), Color(0xFFF472B6))
    VoicePersona.ENERGETIC -> listOf(Color(0xFFC2410C), Color(0xFFF59E0B))
    VoicePersona.CINEMATIC_DEEP -> listOf(Color(0xFF1E1B4B), Color(0xFF6366F1))
    VoicePersona.CALM_CLEAR -> listOf(Color(0xFF0F766E), Color(0xFF2DD4BF))
}

private fun BackgroundMusicMood.icon(): ImageVector = when (this) {
    BackgroundMusicMood.CINEMATIC -> Icons.Filled.MusicNote
    BackgroundMusicMood.LOFI -> Icons.Filled.Headphones
    BackgroundMusicMood.UPBEAT -> Icons.Filled.GraphicEq
    BackgroundMusicMood.NONE -> Icons.Filled.MusicOff
}
