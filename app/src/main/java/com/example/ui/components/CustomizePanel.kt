package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesomeMotion
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MusicOff
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SubtitlesOff
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ai.OfflineVoicePackState
import com.example.data.BackgroundMusicMood
import com.example.data.CaptionPosition
import com.example.data.CaptionStyle
import com.example.data.ExportQuality
import com.example.data.GenerationMode
import com.example.data.SceneAnimation
import com.example.data.TextFontStyle
import com.example.data.VideoLength
import com.example.data.VideoStyle
import com.example.data.VoiceEmotion
import com.example.data.VoiceEngineMode
import com.example.data.VoicePace
import com.example.data.VoicePersona

private enum class CustomizeGroup(
    val tag: String,
    val icon: ImageVector,
) {
    AUDIO(tag = "customize_group_audio", icon = Icons.Filled.GraphicEq),
    VISUALS(tag = "customize_group_visuals", icon = Icons.Filled.AutoAwesomeMotion),
    CAPTIONS(tag = "customize_group_captions", icon = Icons.Filled.Subtitles),
}

@Composable
fun CustomizePanel(
    mode: GenerationMode,
    selectedLanguage: String,
    selectedStyle: VideoStyle,
    selectedSceneAnimation: SceneAnimation,
    selectedCaptionStyle: CaptionStyle,
    selectedCaptionPosition: CaptionPosition = CaptionPosition.BOTTOM,
    selectedTextFontStyle: TextFontStyle,
    selectedVoicePersona: VoicePersona,
    selectedVoiceEngineMode: VoiceEngineMode = VoiceEngineMode.OPEN_SOURCE,
    selectedVoiceEmotion: VoiceEmotion = VoiceEmotion.AUTO,
    selectedBackgroundMusic: BackgroundMusicMood,
    musicVolume: Float = 0.70f,
    sfxEnabled: Boolean = true,
    sfxVolume: Float = 0.75f,
    previewingVoicePersona: VoicePersona?,
    isVoicePreviewLoading: Boolean,
    readyPreviewPersonas: Set<VoicePersona> = emptySet(),
    offlineVoicePackState: OfflineVoicePackState = OfflineVoicePackState.NotInstalled,
    selectedVoicePace: VoicePace,
    selectedVideoLength: VideoLength,
    exportQuality: ExportQuality = ExportQuality.STANDARD,
    hookTitleEnabled: Boolean = false,
    progressBarEnabled: Boolean = false,
    watermarkText: String = "",
    onStyleSelect: (VideoStyle) -> Unit,
    onSceneAnimationSelect: (SceneAnimation) -> Unit,
    onCaptionStyleSelect: (CaptionStyle) -> Unit,
    onCaptionPositionSelect: (CaptionPosition) -> Unit = {},
    onTextFontStyleSelect: (TextFontStyle) -> Unit,
    onVoicePersonaSelect: (VoicePersona) -> Unit,
    onVoiceEngineModeSelect: (VoiceEngineMode) -> Unit = {},
    onVoiceEmotionSelect: (VoiceEmotion) -> Unit = {},
    onVoicePreviewToggle: (VoicePersona) -> Unit,
    onDownloadOfflineVoicePack: () -> Unit = {},
    onCancelOfflineVoicePackDownload: () -> Unit = {},
    onRemoveOfflineVoicePack: () -> Unit = {},
    onBackgroundMusicSelect: (BackgroundMusicMood) -> Unit,
    onMusicVolumeChange: (Float) -> Unit = {},
    onSfxEnabledChange: (Boolean) -> Unit = {},
    onSfxVolumeChange: (Float) -> Unit = {},
    onVoicePaceSelect: (VoicePace) -> Unit,
    onVideoLengthSelect: (VideoLength) -> Unit,
    onExportQualitySelect: (ExportQuality) -> Unit = {},
    onHookTitleEnabledChange: (Boolean) -> Unit = {},
    onProgressBarEnabledChange: (Boolean) -> Unit = {},
    onWatermarkTextChange: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    var activeGroup by rememberSaveable { mutableStateOf(CustomizeGroup.AUDIO) }

    val summaryText = buildString {
        append(selectedVoicePersona.displayName(selectedLanguage))
        append(" · ")
        append(selectedStyle.label)
        append(" · ")
        append(if (selectedCaptionStyle == CaptionStyle.OFF) "Off" else selectedCaptionStyle.label)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp)
                    .testTag("customize_toggle_row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.customize_studio_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Hide studio options" else "Show studio options",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn() + expandVertically(animationSpec = spring()),
                exit = fadeOut() + shrinkVertically(animationSpec = spring()),
            ) {
                // Single shared clocks drive all live visual previews smoothly with zero recomposition jank.
                val motionPhaseState = rememberPreviewAnimationPhaseState()
                val captionTick = rememberCaptionWordTick()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                    // Combined Live Preview Stage stays pinned above the 3 compact category tabs
                    CombinedLivePreviewStage(
                        videoStyle = selectedStyle,
                        sceneAnimation = selectedSceneAnimation,
                        captionStyle = selectedCaptionStyle,
                        textFontStyle = selectedTextFontStyle,
                        language = selectedLanguage,
                        phaseState = motionPhaseState,
                        activeWordTick = captionTick,
                    )

                    // 3-Group Segmented Bar (Audio · Visuals · Captions) — eliminates long vertical scroll
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            CustomizeGroup.entries.forEach { group ->
                                val label = when (group) {
                                    CustomizeGroup.AUDIO -> stringResource(R.string.group_audio)
                                    CustomizeGroup.VISUALS -> stringResource(R.string.group_visuals)
                                    CustomizeGroup.CAPTIONS -> stringResource(R.string.group_captions)
                                }
                                GroupTabChip(
                                    label = label,
                                    icon = group.icon,
                                    selected = activeGroup == group,
                                    onClick = { activeGroup = group },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag(group.tag),
                                )
                            }
                        }
                    }

                    // Active Group Content (only 2-3 focused controls visible at a time)
                    AnimatedContent(
                        targetState = activeGroup,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "customize_group_content",
                    ) { group ->
                        when (group) {
                            CustomizeGroup.AUDIO -> {
                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    // Studio Voice (Visual waveform cards with instant audio preview)
                                    StudioVoicePickerSection(
                                        selectedPersona = selectedVoicePersona,
                                        previewingPersona = previewingVoicePersona,
                                        isPreviewLoading = isVoicePreviewLoading,
                                        readyPersonas = readyPreviewPersonas,
                                        language = selectedLanguage,
                                        phaseState = motionPhaseState,
                                        onSelect = onVoicePersonaSelect,
                                        onPreviewToggle = onVoicePreviewToggle,
                                    )

                                    // Voice Quality Engine (Studio Pro default vs Open-Source)
                                    Column(
                                        modifier = Modifier.testTag("voice_quality_section"),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.voice_quality_label),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            VoiceEngineMode.entries.forEach { engine ->
                                                val label = when (engine) {
                                                    VoiceEngineMode.STUDIO_PRO -> stringResource(R.string.voice_engine_studio_pro)
                                                    VoiceEngineMode.OPEN_SOURCE -> stringResource(R.string.voice_engine_open_source)
                                                }
                                                CompactOptionChip(
                                                    label = label,
                                                    selected = selectedVoiceEngineMode == engine,
                                                    onClick = { onVoiceEngineModeSelect(engine) },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .testTag("voice_engine_${engine.apiValue}_chip"),
                                                )
                                            }
                                        }
                                        if (selectedVoiceEngineMode == VoiceEngineMode.OPEN_SOURCE) {
                                            OfflineVoicePackCard(
                                                state = offlineVoicePackState,
                                                onDownload = onDownloadOfflineVoicePack,
                                                onCancel = onCancelOfflineVoicePackDownload,
                                                onRemove = onRemoveOfflineVoicePack,
                                            )
                                        }
                                    }

                                    // Voice Mood / Delivery (steers actor direction & expression)
                                    Column(
                                        modifier = Modifier.testTag("voice_mood_section"),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.voice_delivery_label),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            VoiceEmotion.entries.forEach { emotion ->
                                                CompactOptionChip(
                                                    label = emotion.label,
                                                    selected = selectedVoiceEmotion == emotion,
                                                    onClick = { onVoiceEmotionSelect(emotion) },
                                                    modifier = Modifier.testTag("voice_emotion_${emotion.apiValue}_chip"),
                                                )
                                            }
                                        }
                                    }

                                    // Background Music + Volume
                                    BackgroundMusicPickerSection(
                                        selectedMood = selectedBackgroundMusic,
                                        onSelect = onBackgroundMusicSelect,
                                    )
                                    if (selectedBackgroundMusic != BackgroundMusicMood.NONE) {
                                        LabeledVolumeSlider(
                                            label = stringResource(R.string.music_volume_label),
                                            value = musicVolume,
                                            onValueChange = onMusicVolumeChange,
                                            tag = "music_volume_slider",
                                        )
                                    }

                                    // Sound Effects (SFX) On / Off
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable { onSfxEnabledChange(!sfxEnabled) }
                                            .testTag("sfx_toggle_row"),
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.background,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Row(
                                                modifier = Modifier.weight(1f),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                Icon(
                                                    imageVector = if (sfxEnabled) {
                                                        Icons.AutoMirrored.Filled.VolumeUp
                                                    } else {
                                                        Icons.AutoMirrored.Filled.VolumeOff
                                                    },
                                                    contentDescription = null,
                                                    tint = if (sfxEnabled) {
                                                        MaterialTheme.colorScheme.onSurface
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                    modifier = Modifier.size(20.dp),
                                                )
                                                Column {
                                                    Text(
                                                        text = stringResource(R.string.sound_effects_label),
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                    )
                                                    Text(
                                                        text = stringResource(R.string.sound_effects_subtitle),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Switch(
                                                checked = sfxEnabled,
                                                onCheckedChange = onSfxEnabledChange,
                                                colors = SwitchDefaults.colors(
                                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                                                ),
                                                modifier = Modifier.testTag("sfx_toggle_switch"),
                                            )
                                        }
                                    }
                                    if (sfxEnabled) {
                                        LabeledVolumeSlider(
                                            label = stringResource(R.string.sfx_volume_label),
                                            value = sfxVolume,
                                            onValueChange = onSfxVolumeChange,
                                            tag = "sfx_volume_slider",
                                        )
                                    }

                                    // Voice Pace
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = "Voice Pace",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            VoicePace.entries.forEach { pace ->
                                                CompactOptionChip(
                                                    label = pace.label,
                                                    selected = selectedVoicePace == pace,
                                                    onClick = { onVoicePaceSelect(pace) },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .testTag("pace_${pace.apiValue}_chip"),
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            CustomizeGroup.VISUALS -> {
                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    // Scene Animation (Visual live-motion cards)
                                    Column(
                                        modifier = Modifier.testTag("scene_animation_section"),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = "Scene Animation",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            SceneAnimation.entries.forEach { anim ->
                                                SceneAnimationVisualCard(
                                                    animation = anim,
                                                    videoStyle = selectedStyle,
                                                    selected = selectedSceneAnimation == anim,
                                                    phaseState = motionPhaseState,
                                                    onClick = { onSceneAnimationSelect(anim) },
                                                    modifier = Modifier.testTag("scene_anim_${anim.apiValue}_card"),
                                                )
                                            }
                                        }
                                    }

                                    // Visual Mood (Visual palette swatch cards)
                                    Column(
                                        modifier = Modifier.testTag("visual_mood_section"),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = "Visual Mood",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            VideoStyle.entries.forEach { style ->
                                                VideoStyleVisualCard(
                                                    style = style,
                                                    selected = selectedStyle == style,
                                                    onClick = { onStyleSelect(style) },
                                                    modifier = Modifier.testTag("style_${style.apiValue}_chip"),
                                                )
                                            }
                                        }
                                    }

                                    // Video Length (only in Text to Video mode)
                                    if (mode == GenerationMode.TEXT_TO_VIDEO) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                text = "Video Length",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                VideoLength.entries.forEach { len ->
                                                    CompactOptionChip(
                                                        label = "${len.label} (${len.badge})",
                                                        selected = selectedVideoLength == len,
                                                        onClick = { onVideoLengthSelect(len) },
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .testTag("length_${len.apiValue}_chip"),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    // Export Quality (720p Fast vs 1080p HD)
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = stringResource(R.string.export_quality_label),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            ExportQuality.entries.forEach { q ->
                                                CompactOptionChip(
                                                    label = "${q.label} · ${q.shortBadge}",
                                                    selected = exportQuality == q,
                                                    onClick = { onExportQualitySelect(q) },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .testTag("quality_${q.apiValue}_chip"),
                                                )
                                            }
                                        }
                                    }

                                    // Video Look Extras: Hook Title + Progress Bar
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CompactOptionChip(
                                            label = if (hookTitleEnabled) "Hook Title: On" else "Hook Title: Off",
                                            selected = hookTitleEnabled,
                                            onClick = { onHookTitleEnabledChange(!hookTitleEnabled) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("hook_title_toggle_chip"),
                                        )
                                        CompactOptionChip(
                                            label = if (progressBarEnabled) "Timeline Bar: On" else "Timeline Bar: Off",
                                            selected = progressBarEnabled,
                                            onClick = { onProgressBarEnabledChange(!progressBarEnabled) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("progress_bar_toggle_chip"),
                                        )
                                    }

                                    // Optional Channel Handle / Watermark
                                    OutlinedTextField(
                                        value = watermarkText,
                                        onValueChange = { onWatermarkTextChange(it.take(28)) },
                                        label = { Text(stringResource(R.string.watermark_label)) },
                                        placeholder = { Text(stringResource(R.string.watermark_placeholder)) },
                                        singleLine = true,
                                        shape = RoundedCornerShape(12.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = MaterialTheme.colorScheme.background,
                                            unfocusedContainerColor = MaterialTheme.colorScheme.background,
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("watermark_input"),
                                    )
                                }
                            }

                            CustomizeGroup.CAPTIONS -> {
                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    // Caption Animation (Visual live-caption cards)
                                    Column(
                                        modifier = Modifier.testTag("caption_animation_section"),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = "Caption Animation",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            CaptionStyle.entries.forEach { cap ->
                                                CaptionAnimationVisualCard(
                                                    captionStyle = cap,
                                                    textFontStyle = selectedTextFontStyle,
                                                    language = selectedLanguage,
                                                    selected = selectedCaptionStyle == cap,
                                                    activeWordTick = captionTick,
                                                    onClick = { onCaptionStyleSelect(cap) },
                                                    modifier = Modifier.testTag("caption_${cap.apiValue}_chip"),
                                                )
                                            }
                                        }
                                    }

                                    // Text Style (Visual font specimen cards)
                                    if (selectedCaptionStyle != CaptionStyle.OFF) {
                                        Column(
                                            modifier = Modifier.testTag("text_style_section"),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = "Text Style",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                TextFontStyle.entries.forEach { font ->
                                                    TextStyleVisualCard(
                                                        fontStyle = font,
                                                        language = selectedLanguage,
                                                        selected = selectedTextFontStyle == font,
                                                        onClick = { onTextFontStyleSelect(font) },
                                                        modifier = Modifier.testTag("text_style_${font.apiValue}_card"),
                                                    )
                                                }
                                            }
                                        }

                                        // Caption Position (Safe zone: Top · Center · Bottom)
                                        Column(
                                            modifier = Modifier.testTag("caption_position_section"),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.caption_position_label),
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                CaptionPosition.entries.forEach { pos ->
                                                    CompactOptionChip(
                                                        label = pos.label,
                                                        selected = selectedCaptionPosition == pos,
                                                        onClick = { onCaptionPositionSelect(pos) },
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .testTag("caption_pos_${pos.apiValue}_chip"),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineVoicePackCard(
    state: OfflineVoicePackState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("offline_voice_pack_card"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(
            width = 1.dp,
            color = if (state is OfflineVoicePackState.Ready) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outline
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (state is OfflineVoicePackState.Ready) {
                            Icons.Filled.CheckCircle
                        } else {
                            Icons.Filled.Download
                        },
                        contentDescription = null,
                        tint = if (state is OfflineVoicePackState.Ready) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp),
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.offline_voice_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val subtitle = when (state) {
                            OfflineVoicePackState.NotInstalled ->
                                stringResource(R.string.offline_voice_subtitle_not_installed)
                            is OfflineVoicePackState.Downloading ->
                                "${state.percent}% · ${state.downloadedMb} / ${state.totalMb} MB"
                            OfflineVoicePackState.Installing ->
                                stringResource(R.string.offline_voice_subtitle_installing)
                            is OfflineVoicePackState.Ready ->
                                stringResource(R.string.offline_voice_subtitle_ready, state.sizeMb)
                            is OfflineVoicePackState.Error -> state.message
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = when (state) {
                                is OfflineVoicePackState.Error -> MaterialTheme.colorScheme.error
                                is OfflineVoicePackState.Ready -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                when (state) {
                    OfflineVoicePackState.NotInstalled,
                    is OfflineVoicePackState.Error -> {
                        Surface(
                            modifier = Modifier
                                .height(48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onDownload)
                                .testTag("offline_voice_download_button"),
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primary,
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.offline_voice_download_cta),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            }
                        }
                    }
                    is OfflineVoicePackState.Downloading -> {
                        TextButton(
                            onClick = onCancel,
                            modifier = Modifier.testTag("offline_voice_cancel_button"),
                        ) {
                            Text(text = stringResource(R.string.cancel_cta))
                        }
                    }
                    OfflineVoicePackState.Installing -> Unit
                    is OfflineVoicePackState.Ready -> {
                        IconButton(
                            onClick = onRemove,
                            modifier = Modifier.testTag("offline_voice_remove_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = stringResource(R.string.offline_voice_remove_cta),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            when (state) {
                is OfflineVoicePackState.Downloading -> {
                    LinearProgressIndicator(
                        progress = { (state.percent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp)),
                    )
                }
                OfflineVoicePackState.Installing -> {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp)),
                    )
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun GroupTabChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        shadowElevation = if (selected) 2.dp else 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CompactOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.background
        },
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = if (label.length > 9) 8.dp else 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = if (label.length > 9) {
                    MaterialTheme.typography.labelMedium
                } else {
                    MaterialTheme.typography.labelLarge
                },
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Always-visible 3-pill strip right before generating/rendering so creators can quickly flip
 * Background Music, Sound Effects (SFX), and Captions On or Off in one tap.
 */
@Composable
fun AudioCaptionQuickTogglesRow(
    musicEnabled: Boolean,
    sfxEnabled: Boolean,
    captionsEnabled: Boolean,
    onToggleMusic: () -> Unit,
    onToggleSfx: () -> Unit,
    onToggleCaptions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("quick_toggles_row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        QuickTogglePill(
            label = stringResource(R.string.toggle_music_label),
            enabled = musicEnabled,
            activeIcon = Icons.Filled.MusicNote,
            inactiveIcon = Icons.Filled.MusicOff,
            onClick = onToggleMusic,
            modifier = Modifier
                .weight(1f)
                .testTag("quick_toggle_music"),
        )
        QuickTogglePill(
            label = stringResource(R.string.toggle_sfx_label),
            enabled = sfxEnabled,
            activeIcon = Icons.AutoMirrored.Filled.VolumeUp,
            inactiveIcon = Icons.AutoMirrored.Filled.VolumeOff,
            onClick = onToggleSfx,
            modifier = Modifier
                .weight(1f)
                .testTag("quick_toggle_sfx"),
        )
        QuickTogglePill(
            label = stringResource(R.string.toggle_captions_label),
            enabled = captionsEnabled,
            activeIcon = Icons.Filled.Subtitles,
            inactiveIcon = Icons.Filled.SubtitlesOff,
            onClick = onToggleCaptions,
            modifier = Modifier
                .weight(1f)
                .testTag("quick_toggle_captions"),
        )
    }
}

@Composable
private fun QuickTogglePill(
    label: String,
    enabled: Boolean,
    activeIcon: ImageVector,
    inactiveIcon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentColor = if (enabled) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (enabled) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = if (enabled) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = if (enabled) activeIcon else inactiveIcon,
                contentDescription = if (enabled) "$label on" else "$label off",
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Column(horizontalAlignment = Alignment.Start) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = contentColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (enabled) "On" else "Off",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (enabled) {
                        contentColor.copy(alpha = 0.80f)
                    } else {
                        contentColor.copy(alpha = 0.72f)
                    },
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
