package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.TipsAndUpdates
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.BackgroundMusicMood
import com.example.data.CaptionPosition
import com.example.data.CaptionStyle
import com.example.data.ExportQuality
import com.example.data.GeneratedVideo
import com.example.data.GenerationMode
import com.example.data.SceneAnimation
import com.example.data.TextFontStyle
import com.example.data.VideoLength
import com.example.data.VideoStyle
import com.example.data.VoicePace
import com.example.data.VoicePersona
import com.example.diagnostics.BideoDiagnostics
import com.example.ui.BideoUiState
import com.example.ui.ReelCraftViewModel
import com.example.ui.VideoCreationState
import com.example.ui.components.AudioCaptionQuickTogglesRow
import com.example.ui.components.BideoBackdrop
import com.example.ui.components.BideoBadge
import com.example.ui.components.BideoCard
import com.example.ui.components.BideoCardRow
import com.example.ui.components.BideoChip
import com.example.ui.components.BideoDivider
import com.example.ui.components.BideoProgressRail
import com.example.ui.components.BideoWordmark
import com.example.ui.components.CustomizePanel
import com.example.ui.components.EmberButton
import com.example.ui.components.EmberGhostButton
import com.example.ui.components.IconBadge
import com.example.ui.components.RecentVideosStrip
import com.example.ui.components.SectionEyebrow
import com.example.ui.components.StoryboardEditorCard
import com.example.ui.components.VideoPlayerCard
import com.example.ui.components.bideoPress
import com.example.ui.components.bideoSelected
import com.example.ui.components.rememberBideoTick
import com.example.ui.theme.BideoGradients
import com.example.ui.theme.BideoRadii
import com.example.ui.theme.EmberAmber
import com.example.ui.theme.EmberFlame
import com.example.ui.theme.BideoSpace
import com.example.ui.theme.EyebrowStyle
import com.example.ui.theme.Hairline
import com.example.ui.theme.MintAccent
import com.example.ui.theme.MintTint
import com.example.ui.theme.SoftErrorBorder
import com.example.ui.theme.SurfaceRaised
import com.example.ui.theme.TextFaint
import com.example.ui.theme.TextMid

private val QUICK_IDEAS_HINDI = listOf(
    "Doraemon ki kahani",
    "Raat ke 3 baje ka raaz",
    "Space ke 3 facts",
    "Subah ki motivation",
)

private val QUICK_IDEAS_ENGLISH = listOf(
    "Deep ocean mystery",
    "3 space facts",
    "Morning mindset",
    "Rainy night story",
)

@Composable
fun StudioScreen(
    uiState: BideoUiState,
    onModeSelect: (GenerationMode) -> Unit,
    onTextChange: (String) -> Unit,
    onQuickIdeaSelect: (String) -> Unit,
    onClearText: () -> Unit,
    onMagicAssistClick: () -> Unit,
    onLanguageSelect: (String) -> Unit,
    onAspectRatioSelect: (String) -> Unit,
    onStyleSelect: (VideoStyle) -> Unit,
    onSceneAnimationSelect: (SceneAnimation) -> Unit,
    onCaptionStyleSelect: (CaptionStyle) -> Unit,
    onCaptionPositionSelect: (CaptionPosition) -> Unit = {},
    onTextFontStyleSelect: (TextFontStyle) -> Unit,
    onVoicePersonaSelect: (VoicePersona) -> Unit = {},
    onVoiceEngineModeSelect: (com.example.data.VoiceEngineMode) -> Unit = {},
    onVoiceEmotionSelect: (com.example.data.VoiceEmotion) -> Unit = {},
    onVoicePreviewToggle: (VoicePersona) -> Unit = {},
    onRetryOfflineVoicePack: () -> Unit = {},
    onBackgroundMusicSelect: (BackgroundMusicMood) -> Unit = {},
    onToggleBackgroundMusic: () -> Unit = {},
    onMusicVolumeChange: (Float) -> Unit = {},
    onSfxEnabledChange: (Boolean) -> Unit = {},
    onSfxVolumeChange: (Float) -> Unit = {},
    onToggleSfx: () -> Unit = {},
    onToggleCaptions: () -> Unit = {},
    onVoicePaceSelect: (VoicePace) -> Unit,
    onVideoLengthSelect: (VideoLength) -> Unit,
    onExportQualitySelect: (ExportQuality) -> Unit = {},
    onHookTitleEnabledChange: (Boolean) -> Unit = {},
    onProgressBarEnabledChange: (Boolean) -> Unit = {},
    onWatermarkTextChange: (String) -> Unit = {},
    onInstantReeditClick: () -> Unit = {},
    onGenerateClick: () -> Unit,
    onPreviewStoryboardClick: () -> Unit,
    onSceneNarrationChange: (String, String) -> Unit,
    onSceneVisualChange: (String, String) -> Unit,
    onMoveScene: (Int, Int) -> Unit,
    onRemoveScene: (String) -> Unit,
    onAddScene: () -> Unit,
    onRenderStoryboardClick: () -> Unit,
    onEditCompletedScenes: (GeneratedVideo) -> Unit,
    onOpenRecentVideo: (GeneratedVideo) -> Unit,
    onDeleteRecentVideo: (String) -> Unit,
    onResetState: () -> Unit,
    onCancelGeneration: () -> Unit = onResetState,
    onSaveVideo: (GeneratedVideo) -> Unit,
    onSubmitFeedback: (GeneratedVideo, Int, List<String>, String) -> Unit = { _, _, _, _ -> },
    onReportContent: (GeneratedVideo, String) -> Unit = { _, _ -> },
    onNotifyMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val activeCreation = uiState.creationState
    if (activeCreation is VideoCreationState.Loading && activeCreation.isFullScreen) {
        GeneratingScreen(
            state = activeCreation,
            onCancel = onCancelGeneration,
            modifier = modifier,
        )
        return
    }
    if (activeCreation is VideoCreationState.Completed) {
        VideoPreviewScreen(
            video = activeCreation.video,
            isSaving = uiState.isSaving,
            onBack = onResetState,
            onCreateNew = onResetState,
            onSaveToGallery = { onSaveVideo(activeCreation.video) },
            onEditScenes = if (activeCreation.video.scenes.isNotEmpty()) {
                { onEditCompletedScenes(activeCreation.video) }
            } else {
                null
            },
            uiState = uiState,
            onBackgroundMusicSelect = onBackgroundMusicSelect,
            onMusicVolumeChange = onMusicVolumeChange,
            onSfxEnabledChange = onSfxEnabledChange,
            onSfxVolumeChange = onSfxVolumeChange,
            onCaptionStyleSelect = onCaptionStyleSelect,
            onCaptionPositionSelect = onCaptionPositionSelect,
            onTextFontStyleSelect = onTextFontStyleSelect,
            onExportQualitySelect = onExportQualitySelect,
            onHookTitleEnabledChange = onHookTitleEnabledChange,
            onProgressBarEnabledChange = onProgressBarEnabledChange,
            onWatermarkTextChange = onWatermarkTextChange,
            onInstantReedit = onInstantReeditClick,
            onSubmitFeedback = { rating, tags, note ->
                onSubmitFeedback(activeCreation.video, rating, tags, note)
            },
            onReportContent = { reason ->
                onReportContent(activeCreation.video, reason)
            },
            onShareError = onNotifyMessage,
            modifier = modifier,
        )
        return
    }

    val isLoading = uiState.creationState is VideoCreationState.Loading
    val keyboardController = LocalSoftwareKeyboardController.current
    val isScriptMode = uiState.mode == GenerationMode.SCRIPT_TO_VIDEO
    val scrollState = rememberScrollState()
    val hasValidInput = uiState.activeText.trim().length >= 2

    val inputBoxHeight by animateDpAsState(
        targetValue = if (isScriptMode) 160.dp else 88.dp,
        animationSpec = spring(),
        label = "input_height",
    )

    LaunchedEffect(uiState.creationState::class) {
        if (uiState.creationState !is VideoCreationState.Idle) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        BideoBackdrop(modifier = Modifier.matchParentSize())
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1. Header: brand lockup on the left, live status pill on the right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BideoWordmark(tag = "app_header_title")
                BideoBadge(
                    text = if (hasValidInput) "Ready" else "Draft",
                    tone = if (hasValidInput) MintAccent else TextMid,
                    container = if (hasValidInput) MintTint else SurfaceRaised,
                    dot = true,
                )
            }

            // 2. Mode Switcher (Segmented Control / 2 Tabs)
            ModeSegmentedControl(
                selectedMode = uiState.mode,
                onModeSelect = onModeSelect,
            )

            // 3. Dynamic Input Card
            BideoCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = BideoSpace.md,
            ) {
                AnimatedContent(
                    targetState = uiState.mode,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "helper_label_transition",
                ) { mode ->
                    Text(
                        text = if (mode == GenerationMode.TEXT_TO_VIDEO) {
                            stringResource(R.string.helper_text_to_video)
                        } else {
                            stringResource(R.string.helper_script_to_video)
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("mode_helper_label"),
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(inputBoxHeight)
                        .clip(RoundedCornerShape(BideoRadii.control))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .border(1.dp, BideoGradients.Hairline, RoundedCornerShape(BideoRadii.control)),
                ) {
                    if (uiState.activeText.isEmpty()) {
                        Text(
                            text = if (isScriptMode) {
                                stringResource(R.string.placeholder_script_to_video)
                            } else {
                                stringResource(R.string.placeholder_text_to_video)
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
                        )
                    }
                    BasicTextField(
                        value = uiState.activeText,
                        onValueChange = onTextChange,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                            lineHeight = 22.sp,
                        ),
                        cursorBrush = SolidColor(EmberFlame),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 13.dp, vertical = 12.dp)
                            .testTag("prompt_input_field"),
                    )
                }

                val assistSource = remember { MutableInteractionSource() }
                val assistTick = rememberBideoTick()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(BideoSpace.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BideoCardRow(
                            modifier = Modifier
                                .height(34.dp)
                                .bideoPress(assistSource, enabled = !uiState.isAssistBusy)
                                .clip(RoundedCornerShape(BideoRadii.pill))
                                .clickable(
                                    interactionSource = assistSource,
                                    indication = LocalIndication.current,
                                    enabled = !uiState.isAssistBusy,
                                ) {
                                    assistTick()
                                    onMagicAssistClick()
                                }
                                .testTag("magic_assist_button"),
                            shape = RoundedCornerShape(BideoRadii.pill),
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentPadding = BideoSpace.md,
                            selected = uiState.isAssistBusy,
                        ) {
                            if (uiState.isAssistBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(13.dp),
                                    strokeWidth = 1.8.dp,
                                    color = EmberAmber,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = EmberFlame,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = if (isScriptMode) "Polish" else "Surprise Me",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }

                        if (uiState.activeText.isNotEmpty()) {
                            Text(
                                text = "Clear",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(BideoRadii.pill))
                                    .clickable { onClearText() }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                                    .testTag("clear_input_button"),
                            )
                        }
                    }

                    val counterText = if (isScriptMode) {
                        "${uiState.scriptWordCount} / ${ReelCraftViewModel.MAX_SCRIPT_WORDS} words"
                    } else {
                        "${uiState.topicText.length} / ${ReelCraftViewModel.MAX_TOPIC_CHARS}"
                    }
                    Box(
                        modifier = Modifier
                            .height(26.dp)
                            .clip(RoundedCornerShape(BideoRadii.pill))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .border(1.dp, BideoGradients.Hairline, RoundedCornerShape(BideoRadii.pill)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = counterText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(horizontal = BideoSpace.sm)
                                .testTag("input_counter_text"),
                        )
                    }
                }
            }

            // Quick Idea Chips (only in Text to Video mode when input is blank)
            if (!isScriptMode && uiState.topicText.isBlank()) {
                val ideas = if (uiState.selectedLanguage.equals("English", ignoreCase = true)) {
                    QUICK_IDEAS_ENGLISH
                } else {
                    QUICK_IDEAS_HINDI
                }
                Column(verticalArrangement = Arrangement.spacedBy(BideoSpace.xs)) {
                    SectionEyebrow(text = "Try one of these")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(BideoSpace.xs),
                    ) {
                        ideas.forEach { idea ->
                            Box(
                                modifier = Modifier
                                    .height(34.dp)
                                    .clip(RoundedCornerShape(BideoRadii.pill))
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))
                                    .border(1.dp, BideoGradients.Hairline, RoundedCornerShape(BideoRadii.pill))
                                    .clickable { onQuickIdeaSelect(idea) }
                                    .padding(horizontal = BideoSpace.lg),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = idea,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            // 4. Compact Grouped Essentials Row: Voice Language (Hindi · Hinglish · English) + Format (9:16 · 16:9)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CompactSegmentedOptionGroup(
                    title = stringResource(R.string.voice_language_label),
                    options = listOf(
                        CompactSegmentOption(
                            label = "Hindi",
                            selected = uiState.selectedLanguage == "Hindi",
                            tag = "language_hindi_button",
                            onClick = { onLanguageSelect("Hindi") },
                        ),
                        CompactSegmentOption(
                            label = stringResource(R.string.language_hinglish),
                            selected = uiState.selectedLanguage == "Hinglish",
                            tag = "language_hinglish_button",
                            onClick = { onLanguageSelect("Hinglish") },
                        ),
                        CompactSegmentOption(
                            label = "English",
                            selected = uiState.selectedLanguage == "English",
                            tag = "language_english_button",
                            onClick = { onLanguageSelect("English") },
                        ),
                    ),
                    modifier = Modifier.weight(1.62f),
                )
                CompactSegmentedOptionGroup(
                    title = stringResource(R.string.format_label),
                    options = listOf(
                        CompactSegmentOption(
                            label = stringResource(R.string.format_vertical_short),
                            selected = uiState.selectedAspectRatio == "9:16",
                            tag = "aspect_9_16_button",
                            onClick = { onAspectRatioSelect("9:16") },
                        ),
                        CompactSegmentOption(
                            label = stringResource(R.string.format_landscape_short),
                            selected = uiState.selectedAspectRatio == "16:9",
                            tag = "aspect_16_9_button",
                            onClick = { onAspectRatioSelect("16:9") },
                        ),
                    ),
                    modifier = Modifier.weight(1f),
                )
            }

            // 6. Visual Animations, Text Styles & Customization Panel
            CustomizePanel(
                mode = uiState.mode,
                selectedLanguage = uiState.selectedLanguage,
                selectedStyle = uiState.selectedStyle,
                selectedSceneAnimation = uiState.selectedSceneAnimation,
                selectedCaptionStyle = uiState.selectedCaptionStyle,
                selectedCaptionPosition = uiState.captionPosition,
                selectedTextFontStyle = uiState.selectedTextFontStyle,
                selectedVoicePersona = uiState.selectedVoicePersona,
                selectedVoiceEngineMode = uiState.voiceEngineMode,
                selectedVoiceEmotion = uiState.voiceEmotion,
                selectedBackgroundMusic = uiState.selectedBackgroundMusic,
                musicVolume = uiState.musicVolume,
                sfxEnabled = uiState.sfxEnabled,
                sfxVolume = uiState.sfxVolume,
                previewingVoicePersona = uiState.previewingVoicePersona,
                isVoicePreviewLoading = uiState.isVoicePreviewLoading,
                readyPreviewPersonas = uiState.readyPreviewPersonas,
                offlineVoicePackState = uiState.offlineVoicePackState,
                selectedVoicePace = uiState.selectedVoicePace,
                selectedVideoLength = uiState.selectedVideoLength,
                exportQuality = uiState.exportQuality,
                hookTitleEnabled = uiState.hookTitleEnabled,
                progressBarEnabled = uiState.progressBarEnabled,
                watermarkText = uiState.watermarkText,
                onStyleSelect = onStyleSelect,
                onSceneAnimationSelect = onSceneAnimationSelect,
                onCaptionStyleSelect = onCaptionStyleSelect,
                onCaptionPositionSelect = onCaptionPositionSelect,
                onTextFontStyleSelect = onTextFontStyleSelect,
                onVoicePersonaSelect = onVoicePersonaSelect,
                onVoiceEngineModeSelect = onVoiceEngineModeSelect,
                onVoiceEmotionSelect = onVoiceEmotionSelect,
                onVoicePreviewToggle = onVoicePreviewToggle,
                onRetryOfflineVoicePack = onRetryOfflineVoicePack,
                onBackgroundMusicSelect = onBackgroundMusicSelect,
                onMusicVolumeChange = onMusicVolumeChange,
                onSfxEnabledChange = onSfxEnabledChange,
                onSfxVolumeChange = onSfxVolumeChange,
                onVoicePaceSelect = onVoicePaceSelect,
                onVideoLengthSelect = onVideoLengthSelect,
                onExportQualitySelect = onExportQualitySelect,
                onHookTitleEnabledChange = onHookTitleEnabledChange,
                onProgressBarEnabledChange = onProgressBarEnabledChange,
                onWatermarkTextChange = onWatermarkTextChange,
            )

            // 6b. Always-visible Quick Toggles (Music · SFX · Captions) right before generating
            AudioCaptionQuickTogglesRow(
                musicEnabled = uiState.selectedBackgroundMusic != BackgroundMusicMood.NONE,
                sfxEnabled = uiState.sfxEnabled,
                captionsEnabled = uiState.selectedCaptionStyle != CaptionStyle.OFF,
                onToggleMusic = onToggleBackgroundMusic,
                onToggleSfx = onToggleSfx,
                onToggleCaptions = onToggleCaptions,
            )

            // 7. Primary ember CTA + storyboard shortcut
            Column(verticalArrangement = Arrangement.spacedBy(BideoSpace.sm)) {
                EmberButton(
                    onClick = {
                        keyboardController?.hide()
                        onGenerateClick()
                    },
                    label = if (isLoading) {
                        stringResource(R.string.generating_video_cta)
                    } else {
                        stringResource(R.string.generate_video_cta)
                    },
                    enabled = !isLoading && hasValidInput,
                    loading = isLoading,
                    icon = Icons.Filled.Bolt,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("generate_video_button"),
                )
                EmberGhostButton(
                    onClick = {
                        keyboardController?.hide()
                        onPreviewStoryboardClick()
                    },
                    label = "Plan scenes first",
                    icon = Icons.Filled.EditNote,
                    enabled = !isLoading && hasValidInput,
                    height = 46.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("preview_scenes_button"),
                )
            }

            // Loading / Storyboard / Completed / Friendly Error Section
            AnimatedVisibility(
                visible = uiState.creationState !is VideoCreationState.Idle,
                enter = fadeIn() + expandVertically(animationSpec = spring()),
            ) {
                when (val state = uiState.creationState) {
                    VideoCreationState.Idle -> Unit

                    is VideoCreationState.Loading -> {
                        BideoCard(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = BideoSpace.lg,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(BideoSpace.sm),
                            ) {
                                IconBadge(
                                    icon = Icons.Filled.Movie,
                                    size = 34.dp,
                                    iconSize = 17.dp,
                                    tint = EmberAmber,
                                    container = MaterialTheme.colorScheme.surfaceContainerLow,
                                )
                                Text(
                                    text = state.statusMessage,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Spacer(modifier = Modifier.height(BideoSpace.sm))
                            BideoProgressRail(
                                fraction = state.progress?.coerceIn(0f, 1f),
                            )
                        }
                    }

                    is VideoCreationState.StoryboardReady -> {
                        StoryboardEditorCard(
                            draft = state.draft,
                            onNarrationChange = onSceneNarrationChange,
                            onVisualChange = onSceneVisualChange,
                            onMoveScene = onMoveScene,
                            onRemoveScene = onRemoveScene,
                            onAddScene = onAddScene,
                            onRenderFinalVideo = {
                                keyboardController?.hide()
                                onRenderStoryboardClick()
                            },
                            onDismiss = onResetState,
                            musicEnabled = uiState.selectedBackgroundMusic != BackgroundMusicMood.NONE,
                            sfxEnabled = uiState.sfxEnabled,
                            captionsEnabled = uiState.selectedCaptionStyle != CaptionStyle.OFF,
                            onToggleMusic = onToggleBackgroundMusic,
                            onToggleSfx = onToggleSfx,
                            onToggleCaptions = onToggleCaptions,
                        )
                    }

                    is VideoCreationState.Completed -> {
                        VideoPlayerCard(
                            video = state.video,
                            isSaving = uiState.isSaving,
                            onSaveToGallery = { onSaveVideo(state.video) },
                            onCreateAnother = onResetState,
                            onEditScenes = if (state.video.scenes.isNotEmpty()) {
                                { onEditCompletedScenes(state.video) }
                            } else {
                                null
                            },
                            onShareError = onNotifyMessage,
                        )
                    }

                    is VideoCreationState.Error -> {
                        val context = LocalContext.current
                        var showDiagnosticsDialog by remember { mutableStateOf(false) }
                        var diagnosticsReport by remember { mutableStateOf("") }
                        val copiedMsg = stringResource(R.string.diagnostics_copied_msg)

                        BideoCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentPadding = BideoSpace.lg,
                        ) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(BideoSpace.sm),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = state.message,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("error_message_text"),
                                )
                            }
                            BideoDivider()
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(BideoSpace.sm),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                EmberButton(
                                    onClick = {
                                        keyboardController?.hide()
                                        onGenerateClick()
                                    },
                                    label = stringResource(R.string.retry_cta),
                                    icon = Icons.Filled.Refresh,
                                    height = 46.dp,
                                    modifier = Modifier.testTag("retry_button"),
                                )
                                EmberGhostButton(
                                    onClick = {
                                        diagnosticsReport = BideoDiagnostics.buildReportText()
                                        showDiagnosticsDialog = true
                                    },
                                    label = stringResource(R.string.error_details_cta),
                                    height = 46.dp,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.testTag("error_details_button"),
                                )
                            }
                        }

                        if (showDiagnosticsDialog) {
                            AlertDialog(
                                onDismissRequest = { showDiagnosticsDialog = false },
                                title = { Text(stringResource(R.string.diagnostics_title)) },
                                text = {
                                    Surface(
                                        shape = RoundedCornerShape(BideoRadii.control),
                                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                        border = BorderStroke(1.dp, Hairline),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 100.dp, max = 320.dp),
                                    ) {
                                        Text(
                                            text = diagnosticsReport,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .verticalScroll(rememberScrollState())
                                                .padding(12.dp)
                                                .testTag("diagnostics_log_text"),
                                        )
                                    }
                                },
                                confirmButton = {
                                    Button(
                                        onClick = {
                                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            clipboard?.setPrimaryClip(
                                                ClipData.newPlainText("Bideo Diagnostics", diagnosticsReport)
                                            )
                                            onNotifyMessage(copiedMsg)
                                        },
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("diagnostics_copy_button"),
                                    ) {
                                        Text(stringResource(R.string.diagnostics_copy_cta))
                                    }
                                },
                                dismissButton = {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(
                                            onClick = {
                                                BideoDiagnostics.clear()
                                                diagnosticsReport = BideoDiagnostics.buildReportText()
                                            },
                                            modifier = Modifier
                                                .height(48.dp)
                                                .testTag("diagnostics_clear_button"),
                                        ) {
                                            Text(stringResource(R.string.diagnostics_clear_cta))
                                        }
                                        TextButton(
                                            onClick = { showDiagnosticsDialog = false },
                                            modifier = Modifier
                                                .height(48.dp)
                                                .testTag("diagnostics_close_button"),
                                        ) {
                                            Text(stringResource(R.string.diagnostics_close_cta))
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }

            // Recent Videos Strip (only visible once at least 1 video exists)
            val activeCompletedId = (uiState.creationState as? VideoCreationState.Completed)?.video?.jobId
            RecentVideosStrip(
                videos = uiState.recentVideos,
                activeJobId = activeCompletedId,
                onOpenVideo = onOpenRecentVideo,
                onDeleteVideo = onDeleteRecentVideo,
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ModeSegmentedControl(
    selectedMode: GenerationMode,
    onModeSelect: (GenerationMode) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(BideoSpace.xs)) {
        SectionEyebrow(text = "Creation mode")
        BideoCardRow(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(BideoRadii.control),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentPadding = BideoSpace.xxs,
            horizontalArrangement = Arrangement.spacedBy(BideoSpace.xxs),
        ) {
            ModeTabItem(
                label = stringResource(R.string.mode_text_to_video),
                icon = Icons.Filled.TipsAndUpdates,
                selected = selectedMode == GenerationMode.TEXT_TO_VIDEO,
                onClick = { onModeSelect(GenerationMode.TEXT_TO_VIDEO) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("mode_tab_text_to_video"),
            )
            ModeTabItem(
                label = stringResource(R.string.mode_script_to_video),
                icon = Icons.Outlined.Article,
                selected = selectedMode == GenerationMode.SCRIPT_TO_VIDEO,
                onClick = { onModeSelect(GenerationMode.SCRIPT_TO_VIDEO) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("mode_tab_script_to_video"),
            )
        }
    }
}

@Composable
private fun ModeTabItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(BideoRadii.tile)
    val interactionSource = remember { MutableInteractionSource() }
    val tick = rememberBideoTick()
    Box(
        modifier = modifier
            .height(46.dp)
            .bideoPress(interactionSource)
            .clip(shape)
            .background(
                if (selected) {
                    Brush.linearGradient(listOf(EmberFlame.copy(alpha = 0.20f), Color(0xFFF2445A).copy(alpha = 0.14f)))
                } else {
                    Brush.linearGradient(listOf(Color.Transparent, Color.Transparent))
                },
                shape,
            )
            .then(
                if (selected) {
                    Modifier.border(1.dp, BideoGradients.EmberBorder, shape)
                } else {
                    Modifier
                },
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = {
                    if (!selected) tick()
                    onClick()
                },
            )
            .bideoSelected(selected)
            .semantics { role = Role.Tab },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BideoSpace.xs),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) EmberAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) EmberAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private data class CompactSegmentOption(
    val label: String,
    val selected: Boolean,
    val tag: String,
    val onClick: () -> Unit,
)

@Composable
private fun CompactSegmentedOptionGroup(
    title: String,
    options: List<CompactSegmentOption>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(BideoSpace.xs),
    ) {
        SectionEyebrow(text = title)
        BideoCardRow(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(BideoRadii.control),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentPadding = BideoSpace.hair,
            horizontalArrangement = Arrangement.spacedBy(BideoSpace.hair),
        ) {
            options.forEach { opt ->
                BideoChip(
                    label = opt.label,
                    selected = opt.selected,
                    onClick = opt.onClick,
                    height = 40.dp,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(opt.tag),
                )
            }
        }
    }
}
