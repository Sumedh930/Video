package com.example

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.BackgroundMusicMood
import com.example.data.CaptionPosition
import com.example.data.CaptionStyle
import com.example.data.ExportQuality
import com.example.data.SettingsStore
import com.example.data.UserCreativePreferences
import com.example.data.VideoLength
import com.example.data.VideoStyle
import com.example.data.VoiceEmotion
import com.example.data.VoiceEngineMode
import com.example.data.VoicePace
import com.example.data.VoicePersona
import com.example.ui.ReelCraftViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Restoring saved studio settings. Isolated in its own class because the DataStore
 * delegate that SettingsStore uses is a process-wide singleton, so sharing a test
 * class with other DataStore users carries the first test's backing file over.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StudioRestoreRobolectricTest {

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

    private fun pump(rounds: Int = 60, condition: () -> Boolean = { false }) {
        repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
    }

    @Test
    fun reopeningTheStudio_restoresEverySavedChoice() = runBlocking {
        val saved = UserCreativePreferences(
            language = "English",
            aspectRatio = "16:9",
            videoStyle = VideoStyle.STORYBOOK,
            captionStyle = CaptionStyle.WAVE,
            captionPosition = CaptionPosition.CENTER,
            textFontStyle = com.example.data.TextFontStyle.EDITORIAL_SERIF,
            voicePersona = VoicePersona.WARM_FEMALE,
            voiceEngineMode = VoiceEngineMode.STUDIO_PRO,
            voiceEmotion = VoiceEmotion.INTIMATE,
            backgroundMusic = BackgroundMusicMood.UPBEAT,
            musicVolume = 0.33f,
            sfxEnabled = false,
            sfxVolume = 0.19f,
            voicePace = VoicePace.SLOW,
            videoLength = VideoLength.SHORT,
            exportQuality = ExportQuality.HD,
            hookTitleEnabled = true,
            progressBarEnabled = true,
            watermarkText = "Bideo",
        )
        SettingsStore(app()).savePreferences(saved)

        val vm = newViewModel()
        pump(300) { vm.uiState.value.selectedLanguage == saved.language }
        val s = vm.uiState.value

        assertEquals(saved.language, s.selectedLanguage)
        assertEquals(saved.aspectRatio, s.selectedAspectRatio)
        assertEquals(saved.videoStyle, s.selectedStyle)
        assertEquals(saved.captionStyle, s.selectedCaptionStyle)
        assertEquals(saved.captionPosition, s.captionPosition)
        assertEquals(saved.textFontStyle, s.selectedTextFontStyle)
        assertEquals(saved.voicePersona, s.selectedVoicePersona)
        assertEquals(saved.voiceEngineMode, s.voiceEngineMode)
        assertEquals(saved.voiceEmotion, s.voiceEmotion)
        assertEquals(saved.backgroundMusic, s.selectedBackgroundMusic)
        assertEquals(saved.musicVolume, s.musicVolume, 1e-3f)
        assertEquals(saved.sfxEnabled, s.sfxEnabled)
        assertEquals(saved.sfxVolume, s.sfxVolume, 1e-3f)
        assertEquals(saved.voicePace, s.selectedVoicePace)
        assertEquals(saved.videoLength, s.selectedVideoLength)
        assertEquals(saved.exportQuality, s.exportQuality)
        assertEquals(saved.hookTitleEnabled, s.hookTitleEnabled)
        assertEquals(saved.progressBarEnabled, s.progressBarEnabled)
        assertEquals(saved.watermarkText, s.watermarkText)
    }

    @Test
    fun changingAnOption_isWrittenThroughWithoutWaitingForTheScreenToClose() {
        val store = SettingsStore(app())
        val vm = newViewModel()
        pump(40)
        vm.selectLanguage("Tamil")
        vm.selectExportQuality(ExportQuality.HD)
        vm.setMusicVolume(0.9f)

        var stored = runBlocking { store.loadPreferences() }
        repeat(30) {
            if (stored.language == "Tamil") return@repeat
            pump(10)
            stored = runBlocking { store.loadPreferences() }
        }
        assertEquals("Tamil", stored.language)
        assertEquals(ExportQuality.HD, stored.exportQuality)
        assertEquals(0.9f, stored.musicVolume, 1e-3f)
    }
}
