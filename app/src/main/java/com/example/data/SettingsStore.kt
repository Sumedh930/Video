package com.example.data

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

private val Context.bideoPrefs: DataStore<Preferences> by preferencesDataStore(
    name = "bideo_prefs"
)

class SettingsStore(
    private val context: Context,
) {
    private val deviceIdKey = stringPreferencesKey("device_id")
    private val languageKey = stringPreferencesKey("pref_language")
    private val aspectRatioKey = stringPreferencesKey("pref_aspect_ratio")
    private val videoStyleKey = stringPreferencesKey("pref_video_style")
    private val sceneAnimationKey = stringPreferencesKey("pref_scene_animation")
    private val captionStyleKey = stringPreferencesKey("pref_caption_style")
    private val captionPositionKey = stringPreferencesKey("pref_caption_position")
    private val textFontStyleKey = stringPreferencesKey("pref_text_font_style")
    private val voicePersonaKey = stringPreferencesKey("pref_voice_persona")
    private val voiceEngineModeKey = stringPreferencesKey("pref_voice_engine_mode_v2")
    private val voiceEmotionKey = stringPreferencesKey("pref_voice_emotion")
    private val backgroundMusicKey = stringPreferencesKey("pref_background_music")
    private val musicVolumeKey = floatPreferencesKey("pref_music_volume")
    private val sfxEnabledKey = booleanPreferencesKey("pref_sfx_enabled")
    private val sfxVolumeKey = floatPreferencesKey("pref_sfx_volume")
    private val voicePaceKey = stringPreferencesKey("pref_voice_pace")
    private val videoLengthKey = stringPreferencesKey("pref_video_length")
    private val exportQualityKey = stringPreferencesKey("pref_export_quality")
    private val hookTitleEnabledKey = booleanPreferencesKey("pref_hook_title_enabled")
    private val progressBarEnabledKey = booleanPreferencesKey("pref_progress_bar_enabled")
    private val watermarkTextKey = stringPreferencesKey("pref_watermark_text")
    private val recentVideosKey = stringPreferencesKey("recent_videos_json")

    suspend fun getOrCreateDeviceId(): String {
        val current = context.bideoPrefs.data.first()[deviceIdKey]
        if (!current.isNullOrBlank()) return current
        val generated = "bideo-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        context.bideoPrefs.edit { it[deviceIdKey] = generated }
        return generated
    }

    suspend fun loadPreferences(): UserCreativePreferences {
        val prefs = context.bideoPrefs.data.first()
        return UserCreativePreferences(
            language = prefs[languageKey] ?: "Hindi",
            aspectRatio = prefs[aspectRatioKey] ?: "9:16",
            videoStyle = VideoStyle.fromApi(prefs[videoStyleKey]),
            sceneAnimation = SceneAnimation.fromApi(prefs[sceneAnimationKey]),
            captionStyle = CaptionStyle.fromApi(prefs[captionStyleKey]),
            captionPosition = CaptionPosition.fromApi(prefs[captionPositionKey]),
            textFontStyle = TextFontStyle.fromApi(prefs[textFontStyleKey]),
            voicePersona = VoicePersona.fromApi(prefs[voicePersonaKey]),
            voiceEngineMode = VoiceEngineMode.fromApi(prefs[voiceEngineModeKey]),
            voiceEmotion = VoiceEmotion.fromApi(prefs[voiceEmotionKey]),
            backgroundMusic = BackgroundMusicMood.fromApi(prefs[backgroundMusicKey]),
            musicVolume = (prefs[musicVolumeKey] ?: 0.70f).coerceIn(0f, 1f),
            sfxEnabled = prefs[sfxEnabledKey] ?: true,
            sfxVolume = (prefs[sfxVolumeKey] ?: 0.75f).coerceIn(0f, 1f),
            voicePace = VoicePace.fromApi(prefs[voicePaceKey]),
            videoLength = VideoLength.fromApi(prefs[videoLengthKey]),
            exportQuality = ExportQuality.fromApi(prefs[exportQualityKey]),
            hookTitleEnabled = prefs[hookTitleEnabledKey] ?: false,
            progressBarEnabled = prefs[progressBarEnabledKey] ?: false,
            watermarkText = prefs[watermarkTextKey].orEmpty(),
        )
    }

    suspend fun savePreferences(prefs: UserCreativePreferences) {
        context.bideoPrefs.edit {
            it[languageKey] = prefs.language
            it[aspectRatioKey] = prefs.aspectRatio
            it[videoStyleKey] = prefs.videoStyle.apiValue
            it[sceneAnimationKey] = prefs.sceneAnimation.apiValue
            it[captionStyleKey] = prefs.captionStyle.apiValue
            it[captionPositionKey] = prefs.captionPosition.apiValue
            it[textFontStyleKey] = prefs.textFontStyle.apiValue
            it[voicePersonaKey] = prefs.voicePersona.apiValue
            it[voiceEngineModeKey] = prefs.voiceEngineMode.apiValue
            it[voiceEmotionKey] = prefs.voiceEmotion.apiValue
            it[backgroundMusicKey] = prefs.backgroundMusic.apiValue
            it[musicVolumeKey] = prefs.musicVolume.coerceIn(0f, 1f)
            it[sfxEnabledKey] = prefs.sfxEnabled
            it[sfxVolumeKey] = prefs.sfxVolume.coerceIn(0f, 1f)
            it[voicePaceKey] = prefs.voicePace.apiValue
            it[videoLengthKey] = prefs.videoLength.apiValue
            it[exportQualityKey] = prefs.exportQuality.apiValue
            it[hookTitleEnabledKey] = prefs.hookTitleEnabled
            it[progressBarEnabledKey] = prefs.progressBarEnabled
            it[watermarkTextKey] = prefs.watermarkText.trim().take(28)
        }
    }

    suspend fun loadRecentVideos(): List<GeneratedVideo> {
        val raw = context.bideoPrefs.data.first()[recentVideosKey].orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val videoUrl = obj.optString("videoUrl", "")
                    if (videoUrl.isBlank()) continue
                    if (videoUrl.startsWith("file://")) {
                        val path = Uri.parse(videoUrl).path
                        if (path == null || !File(path).exists()) continue
                    }
                    add(
                        GeneratedVideo(
                            jobId = obj.optString("jobId", UUID.randomUUID().toString().take(8)),
                            prompt = obj.optString("prompt", "Untitled Video"),
                            language = obj.optString("language", "Hindi"),
                            aspectRatio = obj.optString("aspectRatio", "9:16"),
                            videoUrl = videoUrl,
                            styleLabel = obj.optString("styleLabel", VideoStyle.CINEMATIC.label),
                            createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun saveRecentVideos(videos: List<GeneratedVideo>) {
        val arr = JSONArray()
        videos.take(5).forEach { v ->
            val obj = JSONObject().apply {
                put("jobId", v.jobId)
                put("prompt", v.prompt)
                put("language", v.language)
                put("aspectRatio", v.aspectRatio)
                put("videoUrl", v.videoUrl)
                put("styleLabel", v.styleLabel)
                put("createdAtMs", v.createdAtMs)
            }
            arr.put(obj)
        }
        context.bideoPrefs.edit { it[recentVideosKey] = arr.toString() }
    }
}
