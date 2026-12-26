package com.example

import com.example.data.GenerateVideoRequest
import com.example.data.GenerationMode
import com.example.data.JobStatusResponse
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BideoPayloadUnitTest {

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    @Test
    fun `GenerateVideoRequest serializes exact JSON for text_to_video mode`() {
        val adapter = moshi.adapter(GenerateVideoRequest::class.java)
        val json = adapter.toJson(
            GenerateVideoRequest(
                mode = GenerationMode.TEXT_TO_VIDEO.apiValue,
                text = "doremon story bnao",
                language = "Hindi",
                aspectRatio = "9:16",
            )
        )

        assertTrue(json.contains("\"mode\":\"text_to_video\""))
        assertTrue(json.contains("\"text\":\"doremon story bnao\""))
        assertTrue(json.contains("\"language\":\"Hindi\""))
        assertTrue(json.contains("\"aspect_ratio\":\"9:16\""))
    }

    @Test
    fun `GenerateVideoRequest serializes exact JSON for script_to_video mode`() {
        val adapter = moshi.adapter(GenerateVideoRequest::class.java)
        val script = "Raat ke teen baje jab shehar so raha tha, ek tara chamka."
        val json = adapter.toJson(
            GenerateVideoRequest(
                mode = GenerationMode.SCRIPT_TO_VIDEO.apiValue,
                text = script,
                language = "Hindi",
                aspectRatio = "16:9",
            )
        )

        assertTrue(json.contains("\"mode\":\"script_to_video\""))
        assertTrue(json.contains("\"text\":\"$script\""))
        assertTrue(json.contains("\"aspect_ratio\":\"16:9\""))
    }

    @Test
    fun `JobStatusResponse parses queued and completed states accurately`() {
        val adapter = moshi.adapter(JobStatusResponse::class.java)

        val queued = adapter.fromJson(
            """{"status":"queued","queue_position":3,"progress_text":"Queued at position #3","video_url":null,"error":null}"""
        )!!
        assertEquals("queued", queued.status)
        assertEquals(3, queued.queuePosition)
        assertNull(queued.videoUrl)

        val completed = adapter.fromJson(
            """{"status":"completed","queue_position":0,"progress_text":"Video ready!","video_url":"https://example.com/outputs/abc.mp4","error":null}"""
        )!!
        assertEquals("completed", completed.status)
        assertEquals(0, completed.queuePosition)
        assertEquals("https://example.com/outputs/abc.mp4", completed.videoUrl)
    }

    @Test
    fun `AnimatedCaptionEngine builds monotonic word-synced chunks for English and Hindi`() {
        val enChunks = com.example.ai.AnimatedCaptionEngine.buildSceneTimeline(
            narration = "Watch this magical story unfold under the midnight stars!",
            captionStyle = com.example.data.CaptionStyle.POP,
        )
        assertTrue(enChunks.size >= 3)
        assertEquals(0f, enChunks.first().startFrac, 0.0001f)
        assertEquals(1f, enChunks.last().endFrac, 0.001f)
        enChunks.forEach { chunk ->
            assertTrue(chunk.words.size in 1..3)
            chunk.words.forEach { w ->
                assertTrue(w.endFrac > w.startFrac)
            }
        }

        val hiChunks = com.example.ai.AnimatedCaptionEngine.buildSceneTimeline(
            narration = "एक रात आसमान में एक जादुई तारा चमका।",
            captionStyle = com.example.data.CaptionStyle.NEON,
        )
        assertTrue(hiChunks.isNotEmpty())
        assertEquals("एक", hiChunks.first().words.first().text)

        val offChunks = com.example.ai.AnimatedCaptionEngine.buildSceneTimeline(
            narration = "No captions here",
            captionStyle = com.example.data.CaptionStyle.OFF,
        )
        assertTrue(offChunks.isEmpty())
    }
}
