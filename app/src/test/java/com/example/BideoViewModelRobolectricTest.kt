package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.GenerationMode
import com.example.ui.ReelCraftViewModel
import com.example.ui.VideoCreationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BideoViewModelRobolectricTest {

    @Test
    fun `MainActivity launches cleanly without crashes`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertTrue(!activity.isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun `ViewModel enforces 150-char topic limit and 250-word script limit independently`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = ReelCraftViewModel(app)

        // Default mode is TEXT_TO_VIDEO
        assertEquals(GenerationMode.TEXT_TO_VIDEO, vm.uiState.value.mode)

        val validTopic = "a".repeat(150)
        vm.updateActiveText(validTopic)
        assertEquals(150, vm.uiState.value.topicText.length)

        // Attempt to exceed 150 chars is rejected
        vm.updateActiveText("a".repeat(151))
        assertEquals(150, vm.uiState.value.topicText.length)

        // Switch to SCRIPT_TO_VIDEO
        vm.selectMode(GenerationMode.SCRIPT_TO_VIDEO)
        assertEquals(GenerationMode.SCRIPT_TO_VIDEO, vm.uiState.value.mode)

        val script250 = (1..250).joinToString(" ") { "word$it" }
        vm.updateActiveText(script250)
        assertEquals(250, vm.uiState.value.scriptWordCount)

        // Attempt to exceed 250 words is rejected
        val script251 = "$script250 extra"
        vm.updateActiveText(script251)
        assertEquals(250, vm.uiState.value.scriptWordCount)

        // Original topic draft remains untouched when switching back
        vm.selectMode(GenerationMode.TEXT_TO_VIDEO)
        assertEquals(150, vm.uiState.value.topicText.length)

        // Language, format, and resetState work cleanly
        vm.selectLanguage("English")
        vm.selectAspectRatio("16:9")
        assertEquals("English", vm.uiState.value.selectedLanguage)
        assertEquals("16:9", vm.uiState.value.selectedAspectRatio)

        vm.resetState()
        assertEquals(VideoCreationState.Idle, vm.uiState.value.creationState)
    }

    @Test
    fun `ViewModel updates creative customization options and quick ideas cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = ReelCraftViewModel(app)

        vm.applyQuickIdea("Space ke 3 facts")
        assertEquals("Space ke 3 facts", vm.uiState.value.topicText)

        vm.selectStyle(com.example.data.VideoStyle.VIBRANT)
        vm.selectCaptionStyle(com.example.data.CaptionStyle.MINIMAL)
        vm.selectVoicePace(com.example.data.VoicePace.SLOW)
        vm.selectVideoLength(com.example.data.VideoLength.SHORT)

        assertEquals(com.example.data.VideoStyle.VIBRANT, vm.uiState.value.selectedStyle)
        assertEquals(com.example.data.CaptionStyle.MINIMAL, vm.uiState.value.selectedCaptionStyle)
        assertEquals(com.example.data.VoicePace.SLOW, vm.uiState.value.selectedVoicePace)
        assertEquals(com.example.data.VideoLength.SHORT, vm.uiState.value.selectedVideoLength)

        vm.clearActiveText()
        assertEquals("", vm.uiState.value.activeText)
    }
}
