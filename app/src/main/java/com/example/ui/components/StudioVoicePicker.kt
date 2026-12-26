package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
import com.example.ui.theme.BideoGradients
import com.example.ui.theme.BideoRadii
import com.example.ui.theme.BideoSpace
import com.example.ui.theme.EmberFlame
import com.example.ui.theme.EmberTint
import com.example.ui.theme.MintAccent
import com.example.ui.theme.SurfaceRaised
import com.example.ui.theme.TextMid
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
        verticalArrangement = Arrangement.spacedBy(BideoSpace.sm),
    ) {
        SectionEyebrow(
            text = "Studio Voice",
            trailing = {
                val ready = readyPersonas.isNotEmpty()
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(BideoRadii.pill))
                        .background(if (ready) EmberTint else SurfaceRaised)
                        .padding(horizontal = BideoSpace.sm, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(if (ready) MintAccent else TextMid),
                    )
                    Spacer(modifier = Modifier.width(BideoSpace.xs))
                    Text(
                        text = if (ready) "${readyPersonas.size}/${VoicePersona.entries.size} ready" else "Tap play to hear",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ready) MintAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )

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
    val gradient = persona.swatchGradient()
    val cardShape = RoundedCornerShape(BideoRadii.cardTight)
    val voicePreviewInteraction = remember { MutableInteractionSource() }
    val voicePreviewTick = rememberBideoTick()
    val selectInteraction = remember { MutableInteractionSource() }
    val selectTick = rememberBideoTick()

    Box(
        modifier = modifier
            .width(122.dp)
            .shadow(
                elevation = if (selected) 14.dp else 0.dp,
                shape = cardShape,
                clip = false,
                ambientColor = EmberFlame.copy(alpha = 0.35f),
                spotColor = EmberFlame.copy(alpha = 0.55f),
            )
            .bideoPress(selectInteraction)
            .clip(cardShape)
            .background(SurfaceRaised)
            .background(BideoGradients.CardSheen)
            .border(
                width = if (selected) 1.4.dp else 1.dp,
                brush = if (selected) BideoGradients.EmberBorder else BideoGradients.Hairline,
                shape = cardShape,
            )
            .bideoSelected(selected)
            .clickable(
                interactionSource = selectInteraction,
                indication = LocalIndication.current,
                onClick = {
                    selectTick()
                    onSelect()
                },
            ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(BideoSpace.xs)
                    .clip(RoundedCornerShape(BideoRadii.tile))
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
                        .padding(end = 4.dp)
                        .size(44.dp)
                        .bideoPress(voicePreviewInteraction)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = voicePreviewInteraction,
                            indication = LocalIndication.current,
                            onClick = {
                                voicePreviewTick()
                                onPreviewToggle()
                            },
                        )
                        .testTag("voice_preview_${persona.apiValue}_button"),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.42f))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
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
                }

                if (selected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(BideoSpace.xs)
                            .size(17.dp)
                            .clip(CircleShape)
                            .background(BideoGradients.EmberSweep)
                            .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape),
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
                    Spacer(modifier = Modifier.height(3.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(MintAccent),
                        )
                        Spacer(modifier = Modifier.width(BideoSpace.hair))
                        Text(
                            text = "Instant",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = MintAccent,
                            maxLines = 1,
                        )
                    }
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
        verticalArrangement = Arrangement.spacedBy(BideoSpace.sm),
    ) {
        SectionEyebrow(text = "Background Music")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(BideoSpace.sm),
        ) {
            BackgroundMusicMood.entries.forEach { mood ->
                BideoChip(
                    label = mood.label,
                    selected = selectedMood == mood,
                    onClick = { onSelect(mood) },
                    icon = mood.icon(),
                    height = 40.dp,
                    modifier = Modifier.testTag("bgm_${mood.apiValue}_chip"),
                )
            }
        }
    }
}

private fun VoicePersona.swatchGradient(): List<Color> = when (this) {
    VoicePersona.STORYTELLER -> listOf(Color(0xFF131A2A), Color(0xFF4C8DF6))
    VoicePersona.WARM_FEMALE -> listOf(Color(0xFF3A1230), Color(0xFFF06AA8))
    VoicePersona.ENERGETIC -> listOf(Color(0xFF3A1608), Color(0xFFFFB85C))
    VoicePersona.CINEMATIC_DEEP -> listOf(Color(0xFF141233), Color(0xFF8A7BFF))
    VoicePersona.CALM_CLEAR -> listOf(Color(0xFF082A26), Color(0xFF4FD8E8))
}

private fun BackgroundMusicMood.icon(): ImageVector = when (this) {
    BackgroundMusicMood.CINEMATIC -> Icons.Filled.MusicNote
    BackgroundMusicMood.LOFI -> Icons.Filled.Headphones
    BackgroundMusicMood.UPBEAT -> Icons.Filled.GraphicEq
    BackgroundMusicMood.NONE -> Icons.Filled.MusicOff
}
