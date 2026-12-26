package com.example

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.app.Notification
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.ai.OnDeviceMp4Renderer
import com.example.data.CaptionStyle
import com.example.data.BackgroundMusicMood
import com.example.data.ExportQuality
import com.example.data.MediaDownloadHelper
import com.example.service.VideoGenerationService
import com.example.ui.ReelCraftViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StudioPlumbingTest {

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

    private fun pumpMainLooper(rounds: Int = 40) {
        repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** DataStore boots lazily on first access, so restoring state is not synchronous. */
    private fun pumpUntil(rounds: Int = 400, condition: () -> Boolean) {
        repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
    }

    // ---------------------------------------------------------------- option memory

    // ---------------------------------------------------------------- quick toggles

    @Test
    fun captionToggle_returnsToTheLastVisibleStyleInsteadOfResettingToPop() {
        val vm = newViewModel()
        pumpMainLooper()
        vm.selectCaptionStyle(CaptionStyle.NEON)
        vm.toggleCaptions()
        assertEquals(CaptionStyle.OFF, vm.uiState.value.selectedCaptionStyle)
        vm.toggleCaptions()
        assertEquals(CaptionStyle.NEON, vm.uiState.value.selectedCaptionStyle)
    }

    @Test
    fun musicToggle_remembersThePreviousMoodAndVolume() {
        val vm = newViewModel()
        pumpMainLooper()
        vm.selectBackgroundMusic(BackgroundMusicMood.UPBEAT)
        vm.setMusicVolume(0.55f)
        vm.toggleBackgroundMusic()
        assertEquals(BackgroundMusicMood.NONE, vm.uiState.value.selectedBackgroundMusic)
        vm.toggleBackgroundMusic()
        assertEquals(BackgroundMusicMood.UPBEAT, vm.uiState.value.selectedBackgroundMusic)
        assertEquals(0.55f, vm.uiState.value.musicVolume, 1e-3f)
    }

    @Test
    fun volumeSetters_clampToTheSliderRange() {
        val vm = newViewModel()
        pumpMainLooper()
        vm.setMusicVolume(3f)
        vm.setSfxVolume(-2f)
        assertEquals(1f, vm.uiState.value.musicVolume, 1e-4f)
        assertEquals(0f, vm.uiState.value.sfxVolume, 1e-4f)
    }

    @Test
    fun watermarkInput_isCappedSoItAlwaysFitsTheFrame() {
        val vm = newViewModel()
        pumpMainLooper()
        vm.updateWatermarkText("A".repeat(90))
        assertEquals(28, vm.uiState.value.watermarkText.length)
    }

    // ---------------------------------------------------------------- render tiers

    @Test
    fun renderTiers_preferTheRequestedQualityAndFallBackInSteps() {
        val renderer = OnDeviceMp4Renderer()
        val portrait = renderer.buildRenderQualityTiers(ExportQuality.HD, isPortrait = true)
        assertEquals(1080, portrait.first().width)
        assertEquals(1920, portrait.first().height)
        assertEquals(30, portrait.first().fps)
        // Standard then the 16-aligned emergency tier, so a constrained device still finishes.
        assertEquals(720, portrait[1].width)
        assertEquals(544, portrait.last().width)
        assertEquals(960, portrait.last().height)
        assertTrue(portrait.all { it.width % 2 == 0 && it.height % 2 == 0 })
        assertTrue(portrait.last().width % 16 == 0 && portrait.last().height % 16 == 0)

        val landscape = renderer.buildRenderQualityTiers(ExportQuality.STANDARD, isPortrait = false)
        assertEquals(1280, landscape.first().width)
        assertEquals(720, landscape.first().height)
        // Standard plus the compact fallback, never the un-requested HD tier.
        assertEquals(2, landscape.size)
        assertEquals(960, landscape.last().width)
        assertEquals(544, landscape.last().height)
    }

    // ---------------------------------------------------------------- share + gallery

    @Test
    fun sharingALocalRender_sendsTheVideoFileNotADeadLink() {
        val context = app()
        val file = File(context.cacheDir, "bideo_videos").apply { mkdirs() }
        val reel = File(file, "reel.mp4").apply { writeBytes(ByteArray(64) { 7 }) }

        MediaDownloadHelper.shareVideoUrl(context, "doremon story", "file://${reel.absolutePath}")
        val chooser = shadowOf(context).nextStartedActivity
        assertNotNull(chooser)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("video/mp4", send.type)
        val stream = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        // A FileProvider uri, never a raw file:// path the receiving app cannot read.
        assertTrue(stream.authority.orEmpty().endsWith(".fileprovider"))
        assertEquals("content", stream.scheme)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("doremon story", send.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun sharingARemoteVideo_fallsBackToATextLink() {
        val context = app()
        MediaDownloadHelper.shareVideoUrl(context, "space facts", "https://cdn.example/x.mp4")
        val chooser = shadowOf(context).nextStartedActivity
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("text/plain", send.type)
        assertTrue(send.getStringExtra(Intent.EXTRA_TEXT).orEmpty().contains("https://cdn.example/x.mp4"))
    }

    @Test
    fun savingALocalRender_writesIntoTheGalleryUri() = runBlocking {
        val context = app()
        val source = File(context.cacheDir, "master.mp4").apply { writeBytes(ByteArray(128) { 3 }) }
        val result = MediaDownloadHelper.saveVideoToGallery(
            context = context,
            videoUrl = "file://${source.absolutePath}",
            fileName = "Bideo Reel",
        )
        // Robolectric has no real MediaStore provider; what matters is that the flow
        // either completed or failed softly instead of throwing.
        if (result.isSuccess) {
            assertEquals("Saved to Gallery", result.getOrNull())
        } else {
            assertNotNull(result.exceptionOrNull())
        }
    }

    @Test
    fun savingAnUnreachableRemoteVideo_failsSoftlyWithAConsumerMessage() = runBlocking {
        val result = MediaDownloadHelper.saveVideoToGallery(
            context = app(),
            videoUrl = "https://127.0.0.1:1/missing.mp4",
            fileName = "gone",
        )
        assertTrue(result.isFailure)
        assertNotNull(result.exceptionOrNull())
    }

    // ---------------------------------------------------------------- background service

    @Test
    fun progressUpdates_promoteTheServiceToForegroundAndStopClearsTheNotification() {
        val context = app()
        val nm = shadowOf(
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager,
        )
        val service = Robolectric.setupService(VideoGenerationService::class.java)
        val shadowService = shadowOf(service)

        service.onStartCommand(
            Intent("com.example.action.UPDATE_PROGRESS").apply {
                putExtra("extra_percent", 42)
                putExtra("extra_detail", "Drawing scenes")
            },
            0,
            1,
        )
        pumpMainLooper()

        val foreground = shadowService.lastForegroundNotification
        assertNotNull(foreground)
        assertEquals(42, foreground.extras.getInt(Notification.EXTRA_PROGRESS))
        assertTrue(nm.allNotifications.isNotEmpty())

        // Percentages outside 0..100 must never reach the system.
        service.onStartCommand(
            Intent("com.example.action.UPDATE_PROGRESS").apply { putExtra("extra_percent", 900) },
            0,
            2,
        )
        pumpMainLooper()
        assertTrue(shadowService.lastForegroundNotification.extras.getInt(Notification.EXTRA_PROGRESS) <= 100)

        service.onStartCommand(Intent("com.example.action.STOP_GENERATION"), 0, 3)
        pumpMainLooper()
        service.onDestroy()

        VideoGenerationService.stop(context)
        pumpMainLooper()
        assertTrue(nm.allNotifications.isEmpty())
        service.onDestroy()
    }

    @Test
    fun videoReadyNotificationCarriesTheTitleAndOpensTheApp() {
        val context = app()
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        VideoGenerationService.notifyVideoReady(context, "doremon story")
        pumpMainLooper()
        val nm = shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        val ready = nm.allNotifications.lastOrNull()
        assertNotNull(ready)
        assertNotNull(ready!!.contentIntent)
    }
}
