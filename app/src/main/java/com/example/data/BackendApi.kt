package com.example.data

import com.example.BuildConfig
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path

// Server pipeline endpoint, injected at build time from BACKEND_BASE_URL
// (.env, local.properties or an environment variable). Empty = on-device pipeline only.
val BACKEND_URL: String = BuildConfig.BACKEND_URL.trim()

enum class GenerationMode(val apiValue: String) {
    TEXT_TO_VIDEO("text_to_video"),
    SCRIPT_TO_VIDEO("script_to_video"),
}

@JsonClass(generateAdapter = true)
data class GenerateVideoRequest(
    @Json(name = "mode") val mode: String,
    @Json(name = "text") val text: String,
    @Json(name = "language") val language: String,
    @Json(name = "aspect_ratio") val aspectRatio: String,
    @Json(name = "style") val style: String = VideoStyle.CINEMATIC.apiValue,
    @Json(name = "scene_animation") val sceneAnimation: String = SceneAnimation.ZOOM_IN.apiValue,
    @Json(name = "caption_style") val captionStyle: String = CaptionStyle.POP.apiValue,
    @Json(name = "text_style") val textStyle: String = TextFontStyle.BOLD_IMPACT.apiValue,
    @Json(name = "voice_persona") val voicePersona: String = VoicePersona.STORYTELLER.apiValue,
    @Json(name = "bgm_mood") val bgmMood: String = BackgroundMusicMood.CINEMATIC.apiValue,
    @Json(name = "sfx_enabled") val sfxEnabled: Boolean = true,
    @Json(name = "voice_speed") val voiceSpeed: Float = VoicePace.NORMAL.speechRate,
    @Json(name = "target_scenes") val targetScenes: Int = VideoLength.MEDIUM.sceneCount,
)

@JsonClass(generateAdapter = true)
data class GenerateVideoResponse(
    @Json(name = "job_id") val jobId: String,
    @Json(name = "queue_position") val queuePosition: Int,
)

@JsonClass(generateAdapter = true)
data class JobStatusResponse(
    @Json(name = "status") val status: String,
    @Json(name = "queue_position") val queuePosition: Int,
    @Json(name = "progress_text") val progressText: String,
    @Json(name = "video_url") val videoUrl: String? = null,
    @Json(name = "error") val error: String? = null,
)

data class GeneratedVideo(
    val jobId: String,
    val prompt: String,
    val language: String,
    val aspectRatio: String,
    val videoUrl: String,
    val styleLabel: String = VideoStyle.CINEMATIC.label,
    val createdAtMs: Long = System.currentTimeMillis(),
    val scenes: List<EditableScene> = emptyList(),
)

interface BideoApi {
    @POST("generate")
    suspend fun generateVideo(
        @Header("X-Device-ID") deviceId: String,
        @Body request: GenerateVideoRequest,
    ): Response<GenerateVideoResponse>

    @GET("status/{job_id}")
    suspend fun getJobStatus(
        @Path("job_id") jobId: String,
    ): Response<JobStatusResponse>
}
