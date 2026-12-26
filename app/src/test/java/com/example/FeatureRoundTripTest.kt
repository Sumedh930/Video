package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.ai.StudioAudioMixer
import com.example.ai.SynthesizedAudioClip
import com.example.data.BackgroundMusicMood
import com.example.data.CaptionPosition
import com.example.data.CaptionStyle
import com.example.data.EditableScene
import com.example.data.ExportQuality
import com.example.data.GeneratedVideo
import com.example.data.SceneAnimation
import com.example.data.SettingsStore
import com.example.data.TextFontStyle
import com.example.data.UserCreativePreferences
import com.example.data.VideoLength
import com.example.data.VideoStyle
import com.example.data.VoiceEmotion
import com.example.data.VoiceEngineMode
import com.example.data.VoicePace
import com.example.data.VoicePersona
import com.example.ui.ReelCraftViewModel
import com.example.ui.VideoCreationState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FeatureRoundTripTest {

    private val viewModels = mutableListOf<ReelCraftViewModel>()

    private fun app(): Application = ApplicationProvider.getApplicationContext()

    private fun newViewModel(): ReelCraftViewModel =
        ReelCraftViewModel(app()).also { viewModels += it }

    @After
    fun tearDown() {
        // A ViewModel left alive keeps a main-looper DataStore write pending, which
        // deadlocks the next Robolectric class: the looper thread is parked while a
        // test body runs on the sandbox thread. clear() cancels viewModelScope.
        viewModels.forEach { vm ->
            runCatching {
                androidx.lifecycle.ViewModel::class.java
                    .getDeclaredMethod("clear")
                    .apply { isAccessible = true }
                    .invoke(vm)
            }
        }
        viewModels.clear()
    }

    // ---------------------------------------------------------------- history / quick re-edit

    @Test
    fun recentVideos_surviveAnAppRestartWithTheirStoryboardIntact() = runBlocking {
        val store = SettingsStore(app())
        val scenes = listOf(
            EditableScene(
                narration = "Raam ne van mein teen bhai dekhe",
                voiceoverNarration = "Raam ne van mein teen bhai dekhe",
                visualKeyword = "forest lake",
                fallbackKeyword = "forest",
                visualPrompt = "misty forest lake at dawn",
                bgStartHex = "#101820",
                bgEndHex = "#20304A",
                visualType = "stock",
                cameraMotion = "slow_zoom_in",
                sfxKeyword = "birds",
                sfxTiming = "start",
            ),
            EditableScene(narration = "Doosra scene", visualKeyword = "mountain ridge"),
        )
        val video = GeneratedVideo(
            jobId = "job-reedit-1",
            prompt = "doremon story bnao",
            language = "Hinglish",
            aspectRatio = "9:16",
            videoUrl = "https://example.com/out/job-reedit-1.mp4",
            styleLabel = "Cinematic",
            createdAtMs = 1_700_000_000_000L,
            scenes = scenes,
        )

        store.saveRecentVideos(listOf(video))
        val reloaded = store.loadRecentVideos()

        assertEquals(1, reloaded.size)
        val restored = reloaded.first()
        assertEquals(video.jobId, restored.jobId)
        assertEquals(video.prompt, restored.prompt)
        assertEquals(video.language, restored.language)
        assertEquals(video.aspectRatio, restored.aspectRatio)
        assertEquals(video.videoUrl, restored.videoUrl)
        assertEquals(video.styleLabel, restored.styleLabel)
        assertEquals(video.createdAtMs, restored.createdAtMs)

        // Quick Re-edit is only offered when the scene list comes back, so every
        // field the renderer needs has to survive the round trip.
        assertEquals(scenes.size, restored.scenes.size)
        val s = restored.scenes.first()
        assertEquals(scenes[0].narration, s.narration)
        assertEquals(scenes[0].voiceoverNarration, s.voiceoverNarration)
        assertEquals(scenes[0].visualKeyword, s.visualKeyword)
        assertEquals(scenes[0].fallbackKeyword, s.fallbackKeyword)
        assertEquals(scenes[0].visualPrompt, s.visualPrompt)
        assertEquals(scenes[0].bgStartHex, s.bgStartHex)
        assertEquals(scenes[0].bgEndHex, s.bgEndHex)
        assertEquals(scenes[0].visualType, s.visualType)
        assertEquals(scenes[0].cameraMotion, s.cameraMotion)
        assertEquals(scenes[0].sfxKeyword, s.sfxKeyword)
        assertEquals(scenes[0].sfxTiming, s.sfxTiming)
        assertEquals("Doosra scene", restored.scenes[1].narration)
    }

    @Test
    fun recentVideos_pruneDeletedLocalFilesAndKeepRemoteOnes() = runBlocking {
        val store = SettingsStore(app())
        val live = File(app().cacheDir, "live-reel.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val gone = File(app().cacheDir, "gone-reel.mp4").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val goneUrl = "file://${gone.absolutePath}"
        gone.delete()

        store.saveRecentVideos(
            listOf(
                GeneratedVideo("k1", "p", "Hindi", "9:16", "file://${live.absolutePath}"),
                GeneratedVideo("k2", "p", "Hindi", "9:16", goneUrl),
                GeneratedVideo("k3", "p", "Hindi", "9:16", "https://cdn.example/a.mp4"),
            )
        )
        assertEquals(listOf("k1", "k3"), store.loadRecentVideos().map { it.jobId })
    }

    @Test
    fun recentVideos_areCappedSoHistoryNeverGrowsForever() = runBlocking {
        val store = SettingsStore(app())
        store.saveRecentVideos(
            (1..8).map {
                GeneratedVideo("job-$it", "prompt $it", "Hindi", "9:16", "https://cdn.example/$it.mp4")
            }
        )
        assertTrue(store.loadRecentVideos().size <= 5)
    }

    // ---------------------------------------------------------------- saved preferences

    @Test
    fun creativePreferences_roundTripEveryPickerChoice() = runBlocking {
        val store = SettingsStore(app())
        val prefs = UserCreativePreferences(
            language = "English",
            aspectRatio = "16:9",
            videoStyle = VideoStyle.NOIR,
            sceneAnimation = SceneAnimation.FLOAT_WAVE,
            captionStyle = CaptionStyle.NEON,
            captionPosition = CaptionPosition.TOP,
            textFontStyle = TextFontStyle.TYPEWRITER_MONO,
            voicePersona = VoicePersona.CINEMATIC_DEEP,
            voiceEngineMode = VoiceEngineMode.STUDIO_PRO,
            voiceEmotion = VoiceEmotion.DRAMATIC,
            backgroundMusic = BackgroundMusicMood.LOFI,
            musicVolume = 0.42f,
            sfxEnabled = false,
            sfxVolume = 0.11f,
            voicePace = VoicePace.FAST,
            videoLength = VideoLength.LONG,
            exportQuality = ExportQuality.HD,
            hookTitleEnabled = true,
            progressBarEnabled = true,
            watermarkText = "  My Channel Name That Is Way Too Long  ",
        )
        store.savePreferences(prefs)
        val back = store.loadPreferences()

        assertEquals(prefs.language, back.language)
        assertEquals(prefs.aspectRatio, back.aspectRatio)
        assertEquals(prefs.videoStyle, back.videoStyle)
        assertEquals(prefs.sceneAnimation, back.sceneAnimation)
        assertEquals(prefs.captionStyle, back.captionStyle)
        assertEquals(prefs.captionPosition, back.captionPosition)
        assertEquals(prefs.textFontStyle, back.textFontStyle)
        assertEquals(prefs.voicePersona, back.voicePersona)
        assertEquals(prefs.voiceEngineMode, back.voiceEngineMode)
        assertEquals(prefs.voiceEmotion, back.voiceEmotion)
        assertEquals(prefs.backgroundMusic, back.backgroundMusic)
        assertEquals(0.42f, back.musicVolume, 1e-4f)
        assertEquals(false, back.sfxEnabled)
        assertEquals(0.11f, back.sfxVolume, 1e-4f)
        assertEquals(prefs.voicePace, back.voicePace)
        assertEquals(prefs.videoLength, back.videoLength)
        assertEquals(prefs.exportQuality, back.exportQuality)
        assertEquals(true, back.hookTitleEnabled)
        assertEquals(true, back.progressBarEnabled)
        // Watermarks are capped so they always fit the frame.
        assertTrue(back.watermarkText.isNotBlank())
        assertTrue(back.watermarkText.length <= 28)
        assertTrue(back.watermarkText.startsWith("My Channel Name"))
    }

    @Test
    fun creativePreferences_rejectOutOfRangeVolumesInsteadOfStoringThem() = runBlocking {
        val store = SettingsStore(app())
        store.savePreferences(
            UserCreativePreferences(musicVolume = 2.5f, sfxVolume = -1f)
        )
        val back = store.loadPreferences()
        assertEquals(1f, back.musicVolume, 1e-4f)
        assertEquals(0f, back.sfxVolume, 1e-4f)
    }

    @Test
    fun deviceId_isStableAndShapedForRateLimiting() = runBlocking {
        val store = SettingsStore(app())
        val first = store.getOrCreateDeviceId()
        assertEquals(first, store.getOrCreateDeviceId())
        assertTrue(first.startsWith("bideo-"))
        assertEquals(22, first.length)
    }

    // ---------------------------------------------------------------- storyboard editor

    private fun storyboardVm(): Pair<ReelCraftViewModel, List<String>> {
        val ids = (1..4).map { "s$it" }
        val video = GeneratedVideo(
            jobId = "job-story",
            prompt = "story",
            language = "Hinglish",
            aspectRatio = "9:16",
            videoUrl = "https://cdn.example/story.mp4",
            scenes = ids.map { EditableScene(id = it, narration = "line $it", visualKeyword = "kv $it") },
        )
        val vm = newViewModel()
        vm.openRecentVideo(video)
        vm.editCompletedVideoScenes(video)
        assertTrue(vm.uiState.value.creationState is VideoCreationState.StoryboardReady)
        return vm to ids
    }

    private fun scenesOf(vm: ReelCraftViewModel): List<EditableScene> =
        (vm.uiState.value.creationState as VideoCreationState.StoryboardReady).draft.scenes

    @Test
    fun storyboard_movesScenesAndIgnoresMovesThatWouldLeaveTheList() {
        val (vm, ids) = storyboardVm()
        vm.moveScene(0, -1)
        assertEquals(ids, scenesOf(vm).map { it.id })

        vm.moveScene(1, 1)
        assertEquals(listOf("s1", "s3", "s2", "s4"), scenesOf(vm).map { it.id })

        vm.moveScene(3, 1)
        assertEquals(listOf("s1", "s3", "s2", "s4"), scenesOf(vm).map { it.id })

        vm.moveScene(99, 1)
        assertEquals(listOf("s1", "s3", "s2", "s4"), scenesOf(vm).map { it.id })
    }

    @Test
    fun storyboard_removesScenesButNeverTheLastOne() {
        val (vm, ids) = storyboardVm()
        ids.forEach { vm.removeScene(it) }
        assertEquals(1, scenesOf(vm).size)
        vm.removeScene(scenesOf(vm).first().id)
        assertEquals(1, scenesOf(vm).size)
    }

    @Test
    fun storyboard_addsBlankScenesOnlyUpToTheCap() {
        val (vm, _) = storyboardVm()
        repeat(12) { vm.addBlankScene() }
        assertEquals(12, scenesOf(vm).size)
        vm.addBlankScene()
        assertEquals(12, scenesOf(vm).size)
    }

    @Test
    fun storyboard_narrationEditInvalidatesTheStaleVoiceover() {
        val (vm, ids) = storyboardVm()
        scenesOf(vm).first { it.id == ids[0] }.let { original ->
            assertEquals("line s1", original.narration)
        }
        vm.updateSceneNarration(ids[0], "Badla hua dialogue")
        val scene = scenesOf(vm).first { it.id == ids[0] }
        assertEquals("Badla hua dialogue", scene.narration)
        assertEquals("", scene.voiceoverNarration)
    }

    @Test
    fun storyboard_visualEditRewordsKeywordFallbackAndPromptTogether() {
        val (vm, ids) = storyboardVm()
        vm.updateSceneVisual(ids[1], "rainy tokyo street")
        val scene = scenesOf(vm).first { it.id == ids[1] }
        assertEquals("rainy tokyo street", scene.visualKeyword)
        assertEquals("rainy tokyo street", scene.fallbackKeyword)
        assertEquals("rainy tokyo street", scene.visualPrompt)
    }

    @Test
    fun storyboard_refusesToRenderWhenEverySceneIsBlank() {
        val (vm, ids) = storyboardVm()
        ids.forEach { vm.updateSceneNarration(it, "   ") }
        vm.renderStoryboard()
        // Still on the editor, not a failed/half-started render.
        assertTrue(vm.uiState.value.creationState is VideoCreationState.StoryboardReady)
    }

    @Test
    fun storyboard_editCompletedVideoIsANoOpWhenScenesAreMissing() {
        val vm = newViewModel()
        val bare = GeneratedVideo("job-bare", "p", "Hindi", "9:16", "https://cdn/bare.mp4")
        vm.openRecentVideo(bare)
        vm.editCompletedVideoScenes(bare)
        assertTrue(vm.uiState.value.creationState is VideoCreationState.Completed)
    }

    // ---------------------------------------------------------------- export + audio math

    @Test
    fun exportQuality_dimensionsAreEncoderAlignedAndDistinct() {
        ExportQuality.entries.forEach { quality ->
            // Encoders need even dimensions; both tiers are also 8-aligned so the
            // landscape swap stays clean too.
            assertEquals(quality.apiValue, 0, quality.portraitWidth % 8)
            assertEquals(quality.apiValue, 0, quality.portraitHeight % 8)
            assertTrue(quality.bitRateBps > 1_000_000)
            assertTrue(quality.fps in 24..60)
        }
        assertTrue(ExportQuality.HD.portraitHeight > ExportQuality.STANDARD.portraitHeight)
    }

    @Test
    fun voicePace_andLengthChoicesMapToRendererBounds() {
        assertEquals(0.85f, VoicePace.SLOW.speechRate, 1e-4f)
        assertEquals(1.0f, VoicePace.NORMAL.speechRate, 1e-4f)
        assertTrue(VoicePace.FAST.speechRate > VoicePace.NORMAL.speechRate)
        assertTrue(VideoLength.SHORT.sceneCount < VideoLength.LONG.sceneCount)
        VideoLength.entries.forEach { assertTrue(it.sceneCount <= 12) }
    }

    @Test
    fun voiceTrack_isExactlyAsLongAsTheScenesSoAudioNeverDrifts() {
        val durations = listOf(3_000L, 2_400L, 4_600L)
        val clips = durations.map { ms ->
            val frames = (ms * StudioAudioMixer.MASTER_SAMPLE_RATE / 1000L).toInt()
            SynthesizedAudioClip(
                pcmBytes = ByteArray(frames * 2),
                sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                channelCount = 1,
                durationMs = ms,
            )
        }
        val track = StudioAudioMixer.assembleSceneVoiceTrackExact(clips, durations)
        val expectedBytes = (durations.sum() * StudioAudioMixer.MASTER_SAMPLE_RATE / 1000L * 2L).toInt()
        assertEquals(expectedBytes, track.size)
    }

    @Test
    fun voiceTrack_survivesMissingClipsAndEmptySceneList() {
        val empty = StudioAudioMixer.assembleSceneVoiceTrackExact(emptyList(), emptyList())
        assertEquals(0, empty.size)

        val gap = StudioAudioMixer.assembleSceneVoiceTrackExact(
            clips = listOf(
                SynthesizedAudioClip(null, StudioAudioMixer.MASTER_SAMPLE_RATE, 1, 2_000L),
                SynthesizedAudioClip(ByteArray(0), StudioAudioMixer.MASTER_SAMPLE_RATE, 1, 1_000L),
            ),
            exactSceneDurationsMs = listOf(2_000L, 1_000L),
        )
        assertEquals(3_000 * StudioAudioMixer.MASTER_SAMPLE_RATE / 1000 * 2, gap.size)
    }
}
