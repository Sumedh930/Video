package com.example

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.EditableScene
import com.example.data.GeneratedVideo
import com.example.data.GenerationMode
import com.example.diagnostics.BideoDiagnostics
import com.example.ui.ReelCraftViewModel
import com.example.ui.VideoCreationState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Feedback the user actually sees: hints for bad input, cancel, retry, delete and the
 * diagnostic log that gets copied when a render fails.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FeedbackFlowTest {

    private val viewModels = mutableListOf<ReelCraftViewModel>()
    private val scope = CoroutineScope(Job() + Dispatchers.Default)

    private fun app(): Application = ApplicationProvider.getApplicationContext()

    private fun newViewModel(): ReelCraftViewModel =
        ReelCraftViewModel(app()).also { viewModels += it }

    @After
    fun tearDown() {
        // Cancels viewModelScope so a queued main-looper DataStore write cannot outlive
        // the class and deadlock the next Robolectric sandbox.
        viewModels.forEach { vm ->
            runCatching {
                androidx.lifecycle.ViewModel::class.java
                    .getDeclaredMethod("clear")
                    .apply { isAccessible = true }
                    .invoke(vm)
            }
        }
        viewModels.clear()
        scope.coroutineContext[Job]?.cancel()
    }

    private fun pump(rounds: Int = 40) {
        repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** Subscribes before the action runs, because the event stream has no replay. */
    private fun collectSnackbar(vm: ReelCraftViewModel): Channel<String> {
        val received = Channel<String>(Channel.UNLIMITED)
        scope.launch { vm.snackbarEvents.collect { received.send(it) } }
        Thread.sleep(150)
        return received
    }

    private fun Channel<String>.await(timeoutMs: Long = 3_000): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val result = tryReceive()
            if (result.isSuccess) return result.getOrNull()
            Thread.sleep(25)
        }
        return null
    }

    @Test
    fun emptyTopic_getsAHintInsteadOfStartingARender() {
        val vm = newViewModel()
        pump()
        val snack = collectSnackbar(vm)
        vm.updateActiveText("")
        vm.generateVideo()
        pump()
        assertEquals("Please enter a short topic first.", snack.await())
        assertEquals(VideoCreationState.Idle, vm.uiState.value.creationState)
    }

    @Test
    fun scriptMode_getsItsOwnHint() {
        val vm = newViewModel()
        pump()
        vm.selectMode(GenerationMode.SCRIPT_TO_VIDEO)
        val snack = collectSnackbar(vm)
        vm.generateVideo()
        pump()
        assertEquals("Please paste your script first.", snack.await())
    }

    @Test
    fun cancelling_aGeneration_leavesTheStudioIdleAndSaysSo() {
        val vm = newViewModel()
        pump()
        val snack = collectSnackbar(vm)
        vm.cancelGeneration()
        pump()
        assertEquals("Video creation canceled", snack.await())
        assertEquals(VideoCreationState.Idle, vm.uiState.value.creationState)
    }

    @Test
    fun quickReedit_withoutRenderCache_tellsTheUserInsteadOfFailingSilently() {
        val vm = newViewModel()
        pump()
        val snack = collectSnackbar(vm)
        vm.instantReeditCurrentVideo()
        pump()
        assertEquals("Generate a fresh video first to quick-edit.", snack.await())
    }

    @Test
    fun blankStoryboard_getsAHintAndStaysOpen() {
        val video = GeneratedVideo(
            jobId = "job-blank",
            prompt = "p",
            language = "Hindi",
            aspectRatio = "9:16",
            videoUrl = "https://cdn/x.mp4",
            scenes = listOf(EditableScene(id = "s1", narration = "line", visualKeyword = "k")),
        )
        val vm = newViewModel()
        pump()
        vm.openRecentVideo(video)
        vm.editCompletedVideoScenes(video)
        vm.updateSceneNarration("s1", "")
        val snack = collectSnackbar(vm)
        vm.renderStoryboard()
        pump()
        assertEquals("Add text to at least one scene first.", snack.await())
        assertTrue(vm.uiState.value.creationState is VideoCreationState.StoryboardReady)
    }

    @Test
    fun deletingARecentVideo_removesItsLocalFileAndTheHistoryRow() = runBlocking {
        val context = app()
        val outputDir = File(context.cacheDir, "bideo_videos").apply { mkdirs() }
        val reel = File(outputDir, "bideo_gone.mp4").apply { writeBytes(ByteArray(32)) }
        val video = GeneratedVideo(
            jobId = "job-gone",
            prompt = "gone",
            language = "Hindi",
            aspectRatio = "9:16",
            videoUrl = "file://${reel.absolutePath}",
        )
        val store = com.example.data.SettingsStore(context)
        store.saveRecentVideos(listOf(video))
        pump()

        val vm = newViewModel()
        pump(80)
        assertTrue(vm.uiState.value.recentVideos.any { it.jobId == "job-gone" })
        vm.deleteRecentVideo("job-gone")
        pump(80)

        assertFalse(vm.uiState.value.recentVideos.any { it.jobId == "job-gone" })
        assertFalse(reel.exists())
        assertEquals(VideoCreationState.Idle, vm.uiState.value.creationState)
        assertTrue(runBlocking { store.loadRecentVideos() }.none { it.jobId == "job-gone" })
    }

    @Test
    fun deletingTheOpenVideo_clearsThePreviewButKeepingOtherHistory() = runBlocking {
        val context = app()
        val store = com.example.data.SettingsStore(context)
        store.saveRecentVideos(
            listOf(
                GeneratedVideo("job-a", "a", "Hindi", "9:16", "https://cdn/a.mp4"),
                GeneratedVideo("job-b", "b", "Hindi", "9:16", "https://cdn/b.mp4"),
            )
        )
        val vm = newViewModel()
        pump(80)
        val kept = vm.uiState.value.recentVideos.map { it.jobId }
        assertTrue(kept.containsAll(listOf("job-a", "job-b")))

        vm.openRecentVideo(vm.uiState.value.recentVideos.first { it.jobId == "job-a" })
        vm.deleteRecentVideo("job-a")
        pump(80)
        assertEquals(VideoCreationState.Idle, vm.uiState.value.creationState)
        assertEquals(listOf("job-b"), vm.uiState.value.recentVideos.map { it.jobId })
    }

    @Test
    fun thankingTheUser_andAcknowledgingAReport_areBothConfirmedOnScreen() {
        val vm = newViewModel()
        pump()
        val snack = collectSnackbar(vm)
        val video = GeneratedVideo("job-f", "f", "Hindi", "9:16", "https://cdn/f.mp4")
        vm.submitVideoFeedback(video, rating = 4, tags = listOf("voice"), note = "nice")
        pump()
        assertEquals("Thanks for your feedback!", snack.await())

        vm.reportOffensiveContent(video, reason = "violence")
        pump()
        assertEquals("Report received. Thank you for helping keep Bideo safe.", snack.await())
    }

    @Test
    fun diagnosticReport_listsStagesInOrderAndCanBeCopied() {
        BideoDiagnostics.clear()
        BideoDiagnostics.record("VisualMatch", "photo rejected score=12")
        BideoDiagnostics.record("Voice", "supertonic sid=8 lang=hi")
        val text = BideoDiagnostics.buildReportText()
        assertTrue(text.contains("VisualMatch"))
        assertTrue(text.contains("supertonic sid=8 lang=hi"))
        // Newest first, so the copy-to-clipboard dump reads like a stack trace.
        assertTrue(text.indexOf("Voice") < text.indexOf("VisualMatch"))

        val clipboard = app().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Bideo", text))
        assertEquals(text, clipboard.primaryClip?.getItemAt(0)?.coerceToText(app()).toString())
    }

    @Test
    fun aFailedStage_isRecordedWithItsCauseAndDetail() {
        BideoDiagnostics.clear()
        BideoDiagnostics.recordError("Storyboard", IllegalStateException("incomplete story json"))
        val text = BideoDiagnostics.buildReportText()
        assertTrue(text.contains("Storyboard"))
        assertTrue(text.contains("incomplete story json"))
        assertTrue(text.contains("IllegalStateException"))
    }

    @Test
    fun diagnosticBuffer_staysBoundedSoTheLogNeverBloats() {
        BideoDiagnostics.clear()
        repeat(60) { BideoDiagnostics.record("Noise", "entry $it") }
        assertTrue(BideoDiagnostics.getRecentEntries().size <= 30)
        assertEquals("entry 59", BideoDiagnostics.getRecentEntries().first().message)
    }
}
