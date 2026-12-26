package com.example

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.example.data.BackgroundMusicMood
import com.example.data.CaptionStyle
import com.example.data.EditableScene
import com.example.data.GeneratedVideo
import com.example.data.GenerationMode
import com.example.data.SceneAnimation
import com.example.data.StoryboardDraft
import com.example.data.TextFontStyle
import com.example.data.VideoLength
import com.example.data.VideoRepository
import com.example.data.VideoStyle
import com.example.data.VoicePace
import com.example.data.VoicePersona
import com.example.ui.BideoUiState
import com.example.ui.GenerationStepStatus
import com.example.ui.VideoCreationState
import com.example.ui.components.LocalAnimateVisualPreviews
import com.example.ui.screens.StudioScreen
import com.example.ui.theme.BideoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class BideoAppRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Composable
    private fun TestStudio(
        uiState: BideoUiState,
        onModeSelect: (GenerationMode) -> Unit = {},
        onTextChange: (String) -> Unit = {},
        onQuickIdeaSelect: (String) -> Unit = {},
        onClearText: () -> Unit = {},
        onMagicAssistClick: () -> Unit = {},
        onLanguageSelect: (String) -> Unit = {},
        onAspectRatioSelect: (String) -> Unit = {},
        onStyleSelect: (VideoStyle) -> Unit = {},
        onSceneAnimationSelect: (SceneAnimation) -> Unit = {},
        onCaptionStyleSelect: (CaptionStyle) -> Unit = {},
        onTextFontStyleSelect: (TextFontStyle) -> Unit = {},
        onVoicePersonaSelect: (VoicePersona) -> Unit = {},
        onVoicePreviewToggle: (VoicePersona) -> Unit = {},
        onBackgroundMusicSelect: (BackgroundMusicMood) -> Unit = {},
        onToggleBackgroundMusic: () -> Unit = {},
        onSfxEnabledChange: (Boolean) -> Unit = {},
        onToggleSfx: () -> Unit = {},
        onToggleCaptions: () -> Unit = {},
        onVoicePaceSelect: (VoicePace) -> Unit = {},
        onVideoLengthSelect: (VideoLength) -> Unit = {},
        onGenerateClick: () -> Unit = {},
        onPreviewStoryboardClick: () -> Unit = {},
        onSceneNarrationChange: (String, String) -> Unit = { _, _ -> },
        onSceneVisualChange: (String, String) -> Unit = { _, _ -> },
        onMoveScene: (Int, Int) -> Unit = { _, _ -> },
        onRemoveScene: (String) -> Unit = {},
        onAddScene: () -> Unit = {},
        onRenderStoryboardClick: () -> Unit = {},
        onEditCompletedScenes: (GeneratedVideo) -> Unit = {},
        onOpenRecentVideo: (GeneratedVideo) -> Unit = {},
        onDeleteRecentVideo: (String) -> Unit = {},
        onResetState: () -> Unit = {},
        onCancelGeneration: () -> Unit = onResetState,
        onSaveVideo: (GeneratedVideo) -> Unit = {},
        onSubmitFeedback: (GeneratedVideo, Int, List<String>, String) -> Unit = { _, _, _, _ -> },
        onReportContent: (GeneratedVideo, String) -> Unit = { _, _ -> },
    ) {
        BideoTheme {
            CompositionLocalProvider(LocalAnimateVisualPreviews provides false) {
                StudioScreen(
                    uiState = uiState,
                    onModeSelect = onModeSelect,
                    onTextChange = onTextChange,
                    onQuickIdeaSelect = onQuickIdeaSelect,
                    onClearText = onClearText,
                    onMagicAssistClick = onMagicAssistClick,
                    onLanguageSelect = onLanguageSelect,
                    onAspectRatioSelect = onAspectRatioSelect,
                    onStyleSelect = onStyleSelect,
                    onSceneAnimationSelect = onSceneAnimationSelect,
                    onCaptionStyleSelect = onCaptionStyleSelect,
                    onTextFontStyleSelect = onTextFontStyleSelect,
                    onVoicePersonaSelect = onVoicePersonaSelect,
                    onVoicePreviewToggle = onVoicePreviewToggle,
                    onBackgroundMusicSelect = onBackgroundMusicSelect,
                    onToggleBackgroundMusic = onToggleBackgroundMusic,
                    onSfxEnabledChange = onSfxEnabledChange,
                    onToggleSfx = onToggleSfx,
                    onToggleCaptions = onToggleCaptions,
                    onVoicePaceSelect = onVoicePaceSelect,
                    onVideoLengthSelect = onVideoLengthSelect,
                    onGenerateClick = onGenerateClick,
                    onPreviewStoryboardClick = onPreviewStoryboardClick,
                    onSceneNarrationChange = onSceneNarrationChange,
                    onSceneVisualChange = onSceneVisualChange,
                    onMoveScene = onMoveScene,
                    onRemoveScene = onRemoveScene,
                    onAddScene = onAddScene,
                    onRenderStoryboardClick = onRenderStoryboardClick,
                    onEditCompletedScenes = onEditCompletedScenes,
                    onOpenRecentVideo = onOpenRecentVideo,
                    onDeleteRecentVideo = onDeleteRecentVideo,
                    onResetState = onResetState,
                    onCancelGeneration = onCancelGeneration,
                    onSaveVideo = onSaveVideo,
                    onSubmitFeedback = onSubmitFeedback,
                    onReportContent = onReportContent,
                )
            }
        }
    }

    @Test
    fun `initial light mode screen shows Bideo header, dual tabs, visual animation previews, and zero jargon`() {
        composeTestRule.setContent {
            TestStudio(uiState = BideoUiState())
        }

        composeTestRule.onNodeWithTag("app_header_title").assertIsDisplayed().assertTextContains("Bideo")
        composeTestRule.onNodeWithTag("mode_tab_text_to_video").assertIsDisplayed()
        composeTestRule.onNodeWithTag("mode_tab_script_to_video").assertIsDisplayed()
        composeTestRule.onNodeWithTag("mode_helper_label")
            .assertIsDisplayed()
            .assertTextContains("Enter a short topic—AI will write the story & make the video")
        composeTestRule.onNodeWithTag("input_counter_text")
            .assertIsDisplayed()
            .assertTextContains("0 / 150")
        composeTestRule.onNodeWithTag("language_hindi_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("language_hinglish_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("language_english_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("aspect_9_16_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("aspect_16_9_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("customize_toggle_row").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_caption_preview_box").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("generate_video_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        composeTestRule.onNodeWithTag("preview_scenes_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()

        // Confirm zero developer jargon or removed bottom tabs appear anywhere
        composeTestRule.onNodeWithText("Server Setup", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("Edge TTS", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("720x1280", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("Python", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("Library").assertDoesNotExist()
        composeTestRule.onNodeWithText("Server").assertDoesNotExist()
    }

    @Test
    fun `mode switcher transitions smoothly between Text to Video and Script to Video preserving drafts`() {
        var state by mutableStateOf(BideoUiState())

        composeTestRule.setContent {
            TestStudio(
                uiState = state,
                onModeSelect = { mode -> state = state.copy(mode = mode) },
                onTextChange = { text ->
                    state = if (state.mode == GenerationMode.TEXT_TO_VIDEO) {
                        state.copy(topicText = text.take(150))
                    } else {
                        val words = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
                        state.copy(scriptText = text, scriptWordCount = words)
                    }
                },
            )
        }

        composeTestRule.onNodeWithTag("prompt_input_field").performTextInput("doremon story bnao")

        composeTestRule.onNodeWithTag("input_counter_text").assertTextContains("18 / 150")
        composeTestRule.onNodeWithTag("generate_video_button").performScrollTo().assertIsEnabled()

        composeTestRule.onNodeWithTag("mode_tab_script_to_video").performScrollTo().performClick()

        composeTestRule.onNodeWithTag("mode_helper_label")
            .assertTextContains("Paste your full script—we will turn your exact words into a video")
        composeTestRule.onNodeWithTag("input_counter_text").assertTextContains("0 / 250 words")
        composeTestRule.onNodeWithTag("generate_video_button").performScrollTo().assertIsNotEnabled()

        composeTestRule.onNodeWithTag("prompt_input_field")
            .performScrollTo()
            .performTextInput("Ek raat aasmaan mein ek chhota tara chamka.")

        composeTestRule.onNodeWithTag("input_counter_text").assertTextContains("8 / 250 words")
        composeTestRule.onNodeWithTag("generate_video_button").performScrollTo().assertIsEnabled()

        composeTestRule.onNodeWithTag("mode_tab_text_to_video").performScrollTo().performClick()

        composeTestRule.onNodeWithTag("input_counter_text").assertTextContains("18 / 150")
    }

    @Test
    fun `visual animation and text style pickers update scene motion, captions, font, style, pace, and length`() {
        var state by mutableStateOf(BideoUiState(topicText = "facts about space"))
        var previewToggledPersona: VoicePersona? = null

        composeTestRule.setContent {
            TestStudio(
                uiState = state,
                onLanguageSelect = { state = state.copy(selectedLanguage = it) },
                onStyleSelect = { state = state.copy(selectedStyle = it) },
                onSceneAnimationSelect = { state = state.copy(selectedSceneAnimation = it) },
                onCaptionStyleSelect = { state = state.copy(selectedCaptionStyle = it) },
                onTextFontStyleSelect = { state = state.copy(selectedTextFontStyle = it) },
                onVoicePersonaSelect = { state = state.copy(selectedVoicePersona = it) },
                onVoicePreviewToggle = { previewToggledPersona = it },
                onBackgroundMusicSelect = { state = state.copy(selectedBackgroundMusic = it) },
                onVoicePaceSelect = { state = state.copy(selectedVoicePace = it) },
                onVideoLengthSelect = { state = state.copy(selectedVideoLength = it) },
            )
        }

        composeTestRule.onNodeWithTag("language_hinglish_button").performScrollTo().performClick()
        assertEquals("Hinglish", state.selectedLanguage)

        composeTestRule.onNodeWithTag("live_caption_preview_box").performScrollTo().assertIsDisplayed()

        // Group 1: Audio (default active tab — Studio Voice, Background Music, Voice Pace)
        composeTestRule.onNodeWithTag("customize_group_audio").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("studio_voice_section").performScrollTo()
        composeTestRule.onNodeWithTag("voice_persona_warm_female_card").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("voice_preview_warm_female_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("background_music_section").performScrollTo()
        composeTestRule.onNodeWithTag("bgm_lofi_chip").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("pace_fast_chip").performScrollTo().performClick()

        // Group 2: Visuals (Scene Animation, Visual Mood, Video Length)
        composeTestRule.onNodeWithTag("customize_group_visuals").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("scene_animation_section").performScrollTo()
        composeTestRule.onNodeWithTag("scene_anim_beat_card").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("visual_mood_section").performScrollTo()
        composeTestRule.onNodeWithTag("style_noir_chip").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("length_long_chip").performScrollTo().performClick()

        // Group 3: Captions (Caption Animation, Text Style)
        composeTestRule.onNodeWithTag("customize_group_captions").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("caption_animation_section").performScrollTo()
        composeTestRule.onNodeWithTag("caption_wave_chip").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("text_style_section").performScrollTo()
        composeTestRule.onNodeWithTag("text_style_serif_card").performScrollTo().performClick()

        assertEquals(VoicePersona.WARM_FEMALE, state.selectedVoicePersona)
        assertEquals(VoicePersona.WARM_FEMALE, previewToggledPersona)
        assertEquals(SceneAnimation.PULSE_BEAT, state.selectedSceneAnimation)
        assertEquals(CaptionStyle.WAVE, state.selectedCaptionStyle)
        assertEquals(TextFontStyle.EDITORIAL_SERIF, state.selectedTextFontStyle)
        assertEquals(VideoStyle.NOIR, state.selectedStyle)
        assertEquals(BackgroundMusicMood.LOFI, state.selectedBackgroundMusic)
        assertEquals(VoicePace.FAST, state.selectedVoicePace)
        assertEquals(VideoLength.LONG, state.selectedVideoLength)
    }

    @Test
    fun `storyboard editor renders scenes and triggers final video creation`() {
        var rendered = false
        var added = false
        val draft = StoryboardDraft(
            title = "Space Wonders",
            scenes = listOf(
                EditableScene(id = "s1", narration = "Look up at the stars tonight.", visualKeyword = "starry night sky"),
                EditableScene(id = "s2", narration = "Millions of galaxies shine far away.", visualKeyword = "spiral galaxy space"),
            ),
        )

        composeTestRule.setContent {
            TestStudio(
                uiState = BideoUiState(
                    topicText = "space",
                    creationState = VideoCreationState.StoryboardReady(draft),
                ),
                onAddScene = { added = true },
                onRenderStoryboardClick = { rendered = true },
            )
        }

        composeTestRule.onNodeWithTag("storyboard_editor_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("add_scene_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("render_storyboard_button").performScrollTo().performClick()

        assertTrue(added)
        assertTrue(rendered)
    }

    @Test
    fun `error state shows exact polite consumer message and clickable Retry button`() {
        var retried = false
        val errorState = BideoUiState(
            topicText = "doremon story bnao",
            creationState = VideoCreationState.Error(VideoRepository.POLITE_ERROR_MESSAGE),
        )

        composeTestRule.setContent {
            TestStudio(
                uiState = errorState,
                onGenerateClick = { retried = true },
            )
        }

        composeTestRule.onNodeWithTag("error_message_text")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Unable to create video right now. Please try again.")

        composeTestRule.onNodeWithTag("retry_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        assertTrue("Clicking Retry should trigger generation retry", retried)
    }

    @Test
    fun `generating screen shows background badge, percentage progress, 4-step checklist, and Cancel`() {
        var canceled = false
        val loadingState = BideoUiState(
            topicText = "doremon story bnao",
            creationState = VideoCreationState.Loading(
                statusMessage = "Searching candidate footage…",
                progress = 0.40f,
                percent = 40,
                scriptStatus = GenerationStepStatus.DONE,
                voiceoverStatus = GenerationStepStatus.DONE,
                visualsStatus = GenerationStepStatus.IN_PROGRESS,
                renderingStatus = GenerationStepStatus.PENDING,
                isFullScreen = true,
            ),
        )

        composeTestRule.setContent {
            TestStudio(
                uiState = loadingState,
                onCancelGeneration = { canceled = true },
            )
        }

        composeTestRule.onNodeWithTag("generating_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("generating_header_title").assertTextContains("Generating")
        composeTestRule.onNodeWithTag("creating_video_heading").assertTextContains("Creating Video")
        composeTestRule.onNodeWithTag("background_safe_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("generation_percent_text").assertTextContains("40% completed")
        composeTestRule.onNodeWithTag("generation_status_subtitle").assertTextContains("Searching candidate footage…")
        composeTestRule.onNodeWithTag("step_analyze_script").assertIsDisplayed()
        composeTestRule.onNodeWithTag("step_generate_voiceover").assertIsDisplayed()
        composeTestRule.onNodeWithTag("step_download_visuals").assertIsDisplayed()
        composeTestRule.onNodeWithTag("step_rendering").assertIsDisplayed()

        composeTestRule.onNodeWithTag("cancel_generation_button").assertIsDisplayed().performClick()
        assertTrue("Clicking Cancel should trigger onCancelGeneration", canceled)
    }

    @Test
    fun `preview screen wires Save, Feedback dialog, Report dialog, Share, Edit Scenes, and Back`() {
        val sampleVideo = GeneratedVideo(
            jobId = "abc123def456",
            prompt = "Doraemon's Midnight Gadget",
            language = "Hindi",
            aspectRatio = "9:16",
            videoUrl = "file:///tmp/bideo_test.mp4",
            styleLabel = "Storybook",
            scenes = listOf(EditableScene(narration = "Ek raat Doraemon ne pocket khola.", visualKeyword = "night bedroom")),
        )
        var savedTriggered = false
        var editScenesTriggered = false
        var feedbackSubmitted = false
        var reportSubmitted = false

        composeTestRule.setContent {
            TestStudio(
                uiState = BideoUiState(
                    topicText = "doremon story bnao",
                    creationState = VideoCreationState.Completed(sampleVideo),
                    recentVideos = listOf(sampleVideo),
                ),
                onSaveVideo = { savedTriggered = true },
                onEditCompletedScenes = { editScenesTriggered = true },
                onSubmitFeedback = { _, _, _, _ -> feedbackSubmitted = true },
                onReportContent = { _, _ -> reportSubmitted = true },
            )
        }

        composeTestRule.onNodeWithTag("video_preview_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("preview_header_title").assertTextContains("Preview")
        composeTestRule.onNodeWithTag("preview_progress_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("save_video_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("share_video_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("edit_video_scenes_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("media_credits_text").assertIsDisplayed()

        // Feedback flow
        composeTestRule.onNodeWithTag("feedback_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("feedback_submit_button").assertIsDisplayed().performClick()

        // Report offensive AI content flow
        composeTestRule.onNodeWithTag("report_content_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("report_submit_button").assertIsDisplayed().performClick()

        assertTrue(savedTriggered)
        assertTrue(editScenesTriggered)
        assertTrue(feedbackSubmitted)
        assertTrue(reportSubmitted)
    }

    @Test
    fun `recent videos strip opens saved video on studio screen`() {
        val sampleVideo = GeneratedVideo(
            jobId = "abc123def456",
            prompt = "Doraemon's Midnight Gadget",
            language = "Hindi",
            aspectRatio = "9:16",
            videoUrl = "file:///tmp/bideo_test.mp4",
            styleLabel = "Storybook",
        )
        var openedRecent = false

        composeTestRule.setContent {
            TestStudio(
                uiState = BideoUiState(
                    topicText = "doremon story bnao",
                    creationState = VideoCreationState.Idle,
                    recentVideos = listOf(sampleVideo),
                ),
                onOpenRecentVideo = { openedRecent = true },
            )
        }

        composeTestRule.onNodeWithTag("recent_videos_section").performScrollTo()
        composeTestRule.onNodeWithTag("recent_video_abc123def456").performScrollTo().assertIsDisplayed().performClick()

        assertTrue(openedRecent)
    }

    @Test
    fun `music sfx and captions quick toggles work before generation and restore previous selections`() {
        var state by mutableStateOf(
            BideoUiState(
                topicText = "space facts",
                selectedBackgroundMusic = BackgroundMusicMood.LOFI,
                lastActiveBackgroundMusic = BackgroundMusicMood.LOFI,
                selectedCaptionStyle = CaptionStyle.NEON,
                lastActiveCaptionStyle = CaptionStyle.NEON,
                sfxEnabled = true,
            )
        )

        composeTestRule.setContent {
            TestStudio(
                uiState = state,
                onToggleBackgroundMusic = {
                    state = if (state.selectedBackgroundMusic == BackgroundMusicMood.NONE) {
                        state.copy(selectedBackgroundMusic = state.lastActiveBackgroundMusic)
                    } else {
                        state.copy(
                            lastActiveBackgroundMusic = state.selectedBackgroundMusic,
                            selectedBackgroundMusic = BackgroundMusicMood.NONE,
                        )
                    }
                },
                onToggleSfx = {
                    state = state.copy(sfxEnabled = !state.sfxEnabled)
                },
                onToggleCaptions = {
                    state = if (state.selectedCaptionStyle == CaptionStyle.OFF) {
                        state.copy(selectedCaptionStyle = state.lastActiveCaptionStyle)
                    } else {
                        state.copy(
                            lastActiveCaptionStyle = state.selectedCaptionStyle,
                            selectedCaptionStyle = CaptionStyle.OFF,
                        )
                    }
                },
                onSfxEnabledChange = { enabled ->
                    state = state.copy(sfxEnabled = enabled)
                },
            )
        }

        // Quick toggles visible right above Generate Video
        composeTestRule.onNodeWithTag("quick_toggle_music").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(BackgroundMusicMood.NONE, state.selectedBackgroundMusic)
        composeTestRule.onNodeWithTag("quick_toggle_music").performClick()
        assertEquals(BackgroundMusicMood.LOFI, state.selectedBackgroundMusic)

        composeTestRule.onNodeWithTag("quick_toggle_sfx").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(false, state.sfxEnabled)
        composeTestRule.onNodeWithTag("quick_toggle_sfx").performClick()
        assertEquals(true, state.sfxEnabled)

        composeTestRule.onNodeWithTag("quick_toggle_captions").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(CaptionStyle.OFF, state.selectedCaptionStyle)
        composeTestRule.onNodeWithTag("quick_toggle_captions").performClick()
        assertEquals(CaptionStyle.NEON, state.selectedCaptionStyle)

        // SFX switch inside Audio tab also toggles cleanly
        composeTestRule.onNodeWithTag("sfx_toggle_switch").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(false, state.sfxEnabled)
    }

    @Test
    fun `preview screen shows Loop Speed and Quick Edit controls when instant reedit is available`() {
        val sampleVideo = GeneratedVideo(
            jobId = "reedit123",
            prompt = "Space Mystery",
            language = "Hinglish",
            aspectRatio = "9:16",
            videoUrl = "file:///tmp/bideo_reedit.mp4",
            styleLabel = "Cinematic",
            scenes = listOf(EditableScene(narration = "Raat ko stars chamke.", visualKeyword = "night stars")),
        )
        val state = BideoUiState(
            topicText = "Space Mystery",
            creationState = VideoCreationState.Completed(sampleVideo),
            canInstantReedit = true,
        )

        composeTestRule.setContent {
            TestStudio(uiState = state)
        }

        composeTestRule.onNodeWithTag("preview_loop_toggle").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("preview_speed_toggle").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("preview_quick_edit_cta").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("quick_reedit_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("apply_reedit_button").assertIsDisplayed()
    }
}
