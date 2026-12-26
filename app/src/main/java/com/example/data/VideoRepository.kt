package com.example.data

import com.squareup.moshi.Moshi
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

sealed interface ApiResult<out T> {
    data class Success<T>(val data: T) : ApiResult<T>
    data class Error(val message: String) : ApiResult<Nothing>
}

class VideoRepository(
    moshi: Moshi,
) {
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // Built lazily: BACKEND_URL is empty in on-device-only builds, and Retrofit rejects an empty
    // base URL. Callers already translate the resulting error into POLITE_ERROR_MESSAGE.
    private val api: BideoApi by lazy {
        require(BACKEND_URL.isNotBlank()) { "BACKEND_BASE_URL is not set for this build." }
        Retrofit.Builder()
            .baseUrl(BACKEND_URL.trimEnd('/') + "/")
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(BideoApi::class.java)
    }

    suspend fun startGeneration(
        deviceId: String,
        mode: GenerationMode,
        text: String,
        language: String,
        aspectRatio: String,
        style: VideoStyle = VideoStyle.CINEMATIC,
        sceneAnimation: SceneAnimation = SceneAnimation.ZOOM_IN,
        captionStyle: CaptionStyle = CaptionStyle.POP,
        textFontStyle: TextFontStyle = TextFontStyle.BOLD_IMPACT,
        voicePersona: VoicePersona = VoicePersona.STORYTELLER,
        backgroundMusic: BackgroundMusicMood = BackgroundMusicMood.CINEMATIC,
        sfxEnabled: Boolean = true,
        voicePace: VoicePace = VoicePace.NORMAL,
        videoLength: VideoLength = VideoLength.MEDIUM,
    ): ApiResult<GenerateVideoResponse> {
        return try {
            val response = api.generateVideo(
                deviceId = deviceId,
                request = GenerateVideoRequest(
                    mode = mode.apiValue,
                    text = text,
                    language = language,
                    aspectRatio = aspectRatio,
                    style = style.apiValue,
                    sceneAnimation = sceneAnimation.apiValue,
                    captionStyle = captionStyle.apiValue,
                    textStyle = textFontStyle.apiValue,
                    voicePersona = voicePersona.apiValue,
                    bgmMood = backgroundMusic.apiValue,
                    sfxEnabled = sfxEnabled,
                    voiceSpeed = voicePace.speechRate,
                    targetScenes = videoLength.sceneCount,
                ),
            )
            val body = response.body()
            if (response.isSuccessful && body != null) {
                ApiResult.Success(body)
            } else {
                ApiResult.Error(POLITE_ERROR_MESSAGE)
            }
        } catch (_: Exception) {
            ApiResult.Error(POLITE_ERROR_MESSAGE)
        }
    }

    suspend fun fetchStatus(jobId: String): ApiResult<JobStatusResponse> {
        return try {
            val response = api.getJobStatus(jobId)
            val body = response.body()
            if (response.isSuccessful && body != null) {
                ApiResult.Success(body)
            } else {
                ApiResult.Error(POLITE_ERROR_MESSAGE)
            }
        } catch (_: Exception) {
            ApiResult.Error(POLITE_ERROR_MESSAGE)
        }
    }

    companion object {
        const val POLITE_ERROR_MESSAGE = "Unable to create video right now. Please try again."
    }
}
