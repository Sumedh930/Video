package com.example

import android.media.MediaCodec
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import com.example.ai.OnDeviceMp4Renderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OnDeviceMp4MuxerTest {

    // Minimal valid Baseline H.264 SPS & PPS NAL units with Annex-B start codes
    private val sampleSps = byteArrayOf(
        0x00, 0x00, 0x00, 0x01,
        0x67, 0x42, 0xC0.toByte(), 0x1E, 0xD9.toByte(), 0x00, 0xF0.toByte(), 0x2D, 0x88.toByte(),
    )
    private val samplePps = byteArrayOf(
        0x00, 0x00, 0x00, 0x01,
        0x68, 0xCE.toByte(), 0x38, 0x80.toByte(),
    )
    private val sampleIdrFrame = byteArrayOf(
        0x00, 0x00, 0x00, 0x01,
        0x65, 0x88.toByte(), 0x84.toByte(), 0x00, 0x33, 0xFF.toByte(),
    )
    private val samplePFrame = byteArrayOf(
        0x00, 0x00, 0x00, 0x01,
        0x41, 0x9A.toByte(), 0x24, 0x6C, 0x41,
    )
    // AAC-LC 44.1kHz stereo AudioSpecificConfig
    private val sampleAacAsc = byteArrayOf(0x12, 0x10)
    private val sampleAacFrame = byteArrayOf(0x21, 0x10, 0x04, 0x60, 0x8C.toByte(), 0x1C)

    @Test
    fun normalizeAvcInitData_splitsCombinedAnnexBSpsPps() {
        val renderer = OnDeviceMp4Renderer()
        val combined = sampleSps + samplePps
        val split = renderer.normalizeAvcInitData(listOf(combined))

        assertEquals(2, split.size)
        assertTrue(split[0].contentEquals(sampleSps))
        assertTrue(split[1].contentEquals(samplePps))
    }

    @Test
    fun muxTracksWithMedia3_writesValidPlayableMp4WithVideoAndAudio() {
        val renderer = OnDeviceMp4Renderer()
        val outFile = File.createTempFile("bideo_media3_mux_test_", ".mp4")
        try {
            val videoFormat = Format.Builder()
                .setSampleMimeType(MimeTypes.VIDEO_H264)
                .setWidth(480)
                .setHeight(848)
                .setFrameRate(20f)
                .setInitializationData(listOf(sampleSps, samplePps))
                .build()

            val audioFormat = Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setSampleRate(44100)
                .setChannelCount(2)
                .setInitializationData(listOf(sampleAacAsc))
                .build()

            val videoPackets = listOf(
                OnDeviceMp4Renderer.EncodedPacket(sampleIdrFrame, 0L, MediaCodec.BUFFER_FLAG_KEY_FRAME),
                OnDeviceMp4Renderer.EncodedPacket(samplePFrame, 50_000L, 0),
                OnDeviceMp4Renderer.EncodedPacket(samplePFrame, 100_000L, 0),
            )
            val audioPackets = listOf(
                OnDeviceMp4Renderer.EncodedPacket(sampleAacFrame, 0L, MediaCodec.BUFFER_FLAG_KEY_FRAME),
                OnDeviceMp4Renderer.EncodedPacket(sampleAacFrame, 23_219L, MediaCodec.BUFFER_FLAG_KEY_FRAME),
                OnDeviceMp4Renderer.EncodedPacket(sampleAacFrame, 46_439L, MediaCodec.BUFFER_FLAG_KEY_FRAME),
            )

            renderer.muxTracksWithMedia3(
                outputFile = outFile,
                videoFormat = videoFormat,
                videoPackets = videoPackets,
                audioTrack = OnDeviceMp4Renderer.EncodedAudioTrack(audioFormat, audioPackets),
            )

            assertTrue("MP4 output must exist and be non-empty", outFile.exists() && outFile.length() > 200)
            val bytes = outFile.readBytes()
            val ascii = String(bytes, Charsets.ISO_8859_1)
            assertTrue("MP4 must contain ftyp header box", ascii.contains("ftyp"))
            assertTrue("MP4 must contain moov metadata box", ascii.contains("moov"))
            assertTrue("MP4 must contain mdat media box", ascii.contains("mdat"))
            assertTrue("MP4 must contain H.264 avcC box", ascii.contains("avcC"))
            assertTrue("MP4 must contain AAC esds box", ascii.contains("esds"))
        } finally {
            outFile.delete()
        }
    }

    @Test
    fun muxTracksWithMedia3_writesValidVideoOnlyMp4() {
        val renderer = OnDeviceMp4Renderer()
        val outFile = File.createTempFile("bideo_media3_video_only_", ".mp4")
        try {
            val videoFormat = Format.Builder()
                .setSampleMimeType(MimeTypes.VIDEO_H264)
                .setWidth(480)
                .setHeight(848)
                .setFrameRate(20f)
                .setInitializationData(listOf(sampleSps, samplePps))
                .build()

            val videoPackets = listOf(
                OnDeviceMp4Renderer.EncodedPacket(sampleIdrFrame, 0L, MediaCodec.BUFFER_FLAG_KEY_FRAME),
                OnDeviceMp4Renderer.EncodedPacket(samplePFrame, 50_000L, 0),
            )

            renderer.muxTracksWithMedia3(
                outputFile = outFile,
                videoFormat = videoFormat,
                videoPackets = videoPackets,
                audioTrack = null,
            )

            assertTrue(outFile.exists() && outFile.length() > 150)
            val ascii = String(outFile.readBytes(), Charsets.ISO_8859_1)
            assertTrue(ascii.contains("ftyp"))
            assertTrue(ascii.contains("moov"))
            assertTrue(ascii.contains("mdat"))
            assertTrue(ascii.contains("avcC"))
        } finally {
            outFile.delete()
        }
    }
}
