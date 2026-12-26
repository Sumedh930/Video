package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AiStoryService
import com.example.ai.OfflineVoicePackState
import com.example.ai.OnDeviceMp4Renderer
import com.example.ai.ProBgmEngine
import com.example.ai.ProSfxEngine
import com.example.ai.RenderedSceneInput
import com.example.ai.SceneMediaFetcher
import com.example.ai.SynthesizedAudioClip
import com.example.ai.VoiceoverSynthesizer
import com.example.data.ApiResult
import com.example.data.BACKEND_URL
import com.example.data.BackgroundMusicMood
import com.example.data.CaptionPosition
import com.example.data.CaptionStyle
import com.example.data.EditableScene
import com.example.data.EditingBlueprint
import com.example.data.ExportQuality
import com.example.data.GeneratedVideo
import com.example.data.GenerationMode
import com.example.data.MediaDownloadHelper
import com.example.data.SceneAnimation
import com.example.data.SettingsStore
import com.example.data.StoryboardDraft
import com.example.data.TextFontStyle
import com.example.data.UserCreativePreferences
import com.example.data.VideoLength
import com.example.data.VideoRepository
import com.example.data.VideoStyle
import com.example.data.VoiceEmotion
import com.example.data.VoiceEngineMode
import com.example.data.VoicePace
import com.example.data.VoicePersona
import com.example.diagnostics.BideoDiagnostics
import com.example.service.VideoGenerationService
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

private const val TAG = "BideoViewModel"
private const val PLACEHOLDER_BACKEND_URL = "https://your-server-url.com"

enum class GenerationStepStatus {
    PENDING,
    IN_PROGRESS,
    DONE,
}

sealed interface VideoCreationState {
    data object Idle : VideoCreationState
    data class Loading(
        val statusMessage: String,
        val progress: Float? = null,
        val percent: Int = ((progress ?: 0f) * 100f).toInt().coerceIn(0, 100),
        val scriptStatus: GenerationStepStatus = GenerationStepStatus.IN_PROGRESS,
        val voiceoverStatus: GenerationStepStatus = GenerationStepStatus.PENDING,
        val visualsStatus: GenerationStepStatus = GenerationStepStatus.PENDING,
        val renderingStatus: GenerationStepStatus = GenerationStepStatus.PENDING,
        val isFullScreen: Boolean = true,
    ) : VideoCreationState
    data class StoryboardReady(val draft: StoryboardDraft) : VideoCreationState
    data class Completed(val video: GeneratedVideo) : VideoCreationState
    data class Error(val message: String) : VideoCreationState
}

data class BideoUiState(
    val mode: GenerationMode = GenerationMode.TEXT_TO_VIDEO,
    val topicText: String = "",
    val scriptText: String = "",
    val scriptWordCount: Int = 0,
    val selectedLanguage: String = "Hindi",
    val selectedAspectRatio: String = "9:16",
    val selectedStyle: VideoStyle = VideoStyle.CINEMATIC,
    val selectedSceneAnimation: SceneAnimation = SceneAnimation.ZOOM_IN,
    val selectedCaptionStyle: CaptionStyle = CaptionStyle.POP,
    val lastActiveCaptionStyle: CaptionStyle = CaptionStyle.POP,
    val captionPosition: CaptionPosition = CaptionPosition.BOTTOM,
    val selectedTextFontStyle: TextFontStyle = TextFontStyle.BOLD_IMPACT,
    val selectedVoicePersona: VoicePersona = VoicePersona.STORYTELLER,
    val voiceEngineMode: VoiceEngineMode = VoiceEngineMode.OPEN_SOURCE,
    val voiceEmotion: VoiceEmotion = VoiceEmotion.AUTO,
    val selectedBackgroundMusic: BackgroundMusicMood = BackgroundMusicMood.CINEMATIC,
    val lastActiveBackgroundMusic: BackgroundMusicMood = BackgroundMusicMood.CINEMATIC,
    val musicVolume: Float = 0.70f,
    val sfxEnabled: Boolean = true,
    val sfxVolume: Float = 0.75f,
    val previewingVoicePersona: VoicePersona? = null,
    val isVoicePreviewLoading: Boolean = false,
    val readyPreviewPersonas: Set<VoicePersona> = emptySet(),
    val offlineVoicePackState: OfflineVoicePackState = OfflineVoicePackState.NotInstalled,
    val selectedVoicePace: VoicePace = VoicePace.NORMAL,
    val selectedVideoLength: VideoLength = VideoLength.MEDIUM,
    val exportQuality: ExportQuality = ExportQuality.STANDARD,
    val hookTitleEnabled: Boolean = false,
    val progressBarEnabled: Boolean = false,
    val watermarkText: String = "",
    val canInstantReedit: Boolean = false,
    val isAssistBusy: Boolean = false,
    val creationState: VideoCreationState = VideoCreationState.Idle,
    val recentVideos: List<GeneratedVideo> = emptyList(),
    val isSaving: Boolean = false,
) {
    val activeText: String
        get() = when (mode) {
            GenerationMode.TEXT_TO_VIDEO -> topicText
            GenerationMode.SCRIPT_TO_VIDEO -> scriptText
        }
}

class ReelCraftViewModel(application: Application) : AndroidViewModel(application) {

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val settingsStore = SettingsStore(application.applicationContext)
    private val repository = VideoRepository(moshi)
    private val storyService = AiStoryService()
    private val mediaFetcher = SceneMediaFetcher()
    private val proSfxEngine = ProSfxEngine(application.applicationContext.cacheDir)
    private val proBgmEngine = ProBgmEngine(application.applicationContext.cacheDir)
    private val voiceSynthesizer = VoiceoverSynthesizer(application.applicationContext)
    private val mp4Renderer = OnDeviceMp4Renderer()

    private val _uiState = MutableStateFlow(BideoUiState())
    val uiState: StateFlow<BideoUiState> = _uiState.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private var activeJob: Job? = null
    private var assistJob: Job? = null
    private var voicePreviewJob: Job? = null
    private var previewPrewarmJob: Job? = null
    private var offlinePackJob: Job? = null
    private var cachedSession: CachedRenderSession? = null

    init {
        viewModelScope.launch {
            voiceSynthesizer.offlineVoicePackState.collect { packState ->
                _uiState.update { it.copy(offlineVoicePackState = packState) }
            }
        }
        viewModelScope.launch {
            runCatching {
                val prefs = settingsStore.loadPreferences()
                val recents = settingsStore.loadRecentVideos()
                _uiState.update { state ->
                    state.copy(
                        selectedLanguage = prefs.language,
                        selectedAspectRatio = prefs.aspectRatio,
                        selectedStyle = prefs.videoStyle,
                        selectedSceneAnimation = prefs.sceneAnimation,
                        selectedCaptionStyle = prefs.captionStyle,
                        lastActiveCaptionStyle = if (prefs.captionStyle != CaptionStyle.OFF) {
                            prefs.captionStyle
                        } else {
                            state.lastActiveCaptionStyle
                        },
                        captionPosition = prefs.captionPosition,
                        selectedTextFontStyle = prefs.textFontStyle,
                        selectedVoicePersona = prefs.voicePersona,
                        voiceEngineMode = prefs.voiceEngineMode,
                        voiceEmotion = prefs.voiceEmotion,
                        selectedBackgroundMusic = prefs.backgroundMusic,
                        lastActiveBackgroundMusic = if (prefs.backgroundMusic != BackgroundMusicMood.NONE) {
                            prefs.backgroundMusic
                        } else {
                            state.lastActiveBackgroundMusic
                        },
                        musicVolume = prefs.musicVolume,
                        sfxEnabled = prefs.sfxEnabled,
                        sfxVolume = prefs.sfxVolume,
                        selectedVoicePace = prefs.voicePace,
                        selectedVideoLength = prefs.videoLength,
                        exportQuality = prefs.exportQuality,
                        hookTitleEnabled = prefs.hookTitleEnabled,
                        progressBarEnabled = prefs.progressBarEnabled,
                        watermarkText = prefs.watermarkText,
                        recentVideos = recents,
                    )
                }
                schedulePreviewPrewarm()
            }
        }
    }

    fun selectMode(mode: GenerationMode) {
        _uiState.update { state ->
            state.copy(
                mode = mode,
                creationState = if (state.creationState is VideoCreationState.Error) {
                    VideoCreationState.Idle
                } else {
                    state.creationState
                },
            )
        }
    }

    fun updateActiveText(value: String) {
        val currentMode = _uiState.value.mode
        when (currentMode) {
            GenerationMode.TEXT_TO_VIDEO -> {
                if (value.length <= MAX_TOPIC_CHARS || value.length < _uiState.value.topicText.length) {
                    _uiState.update { state ->
                        state.copy(
                            topicText = value,
                            creationState = if (state.creationState is VideoCreationState.Error) {
                                VideoCreationState.Idle
                            } else {
                                state.creationState
                            },
                        )
                    }
                }
            }

            GenerationMode.SCRIPT_TO_VIDEO -> {
                val words = countWords(value)
                if (words <= MAX_SCRIPT_WORDS || value.length < _uiState.value.scriptText.length) {
                    _uiState.update { state ->
                        state.copy(
                            scriptText = value,
                            scriptWordCount = words,
                            creationState = if (state.creationState is VideoCreationState.Error) {
                                VideoCreationState.Idle
                            } else {
                                state.creationState
                            },
                        )
                    }
                }
            }
        }
    }

    fun applyQuickIdea(idea: String) {
        _uiState.update { state ->
            state.copy(
                mode = GenerationMode.TEXT_TO_VIDEO,
                topicText = idea.take(MAX_TOPIC_CHARS),
                creationState = if (state.creationState is VideoCreationState.Error) {
                    VideoCreationState.Idle
                } else {
                    state.creationState
                },
            )
        }
    }

    fun clearActiveText() {
        updateActiveText("")
    }

    fun selectLanguage(language: String) {
        _uiState.update { it.copy(selectedLanguage = language) }
        persistPreferences()
        schedulePreviewPrewarm()
    }

    fun selectAspectRatio(aspectRatio: String) {
        _uiState.update { it.copy(selectedAspectRatio = aspectRatio) }
        persistPreferences()
    }

    fun selectStyle(style: VideoStyle) {
        _uiState.update { it.copy(selectedStyle = style) }
        persistPreferences()
    }

    fun selectSceneAnimation(sceneAnimation: SceneAnimation) {
        _uiState.update { it.copy(selectedSceneAnimation = sceneAnimation) }
        persistPreferences()
    }

    fun selectCaptionStyle(captionStyle: CaptionStyle) {
        _uiState.update { state ->
            state.copy(
                selectedCaptionStyle = captionStyle,
                lastActiveCaptionStyle = if (captionStyle != CaptionStyle.OFF) {
                    captionStyle
                } else {
                    state.lastActiveCaptionStyle
                },
            )
        }
        persistPreferences()
    }

    fun toggleCaptions() {
        _uiState.update { state ->
            val next = if (state.selectedCaptionStyle == CaptionStyle.OFF) {
                state.lastActiveCaptionStyle.takeIf { it != CaptionStyle.OFF } ?: CaptionStyle.POP
            } else {
                CaptionStyle.OFF
            }
            state.copy(selectedCaptionStyle = next)
        }
        persistPreferences()
    }

    fun selectTextFontStyle(textFontStyle: TextFontStyle) {
        _uiState.update { it.copy(selectedTextFontStyle = textFontStyle) }
        persistPreferences()
    }

    fun selectVoicePersona(voicePersona: VoicePersona) {
        _uiState.update { it.copy(selectedVoicePersona = voicePersona) }
        persistPreferences()
    }

    fun selectBackgroundMusic(mood: BackgroundMusicMood) {
        _uiState.update { state ->
            state.copy(
                selectedBackgroundMusic = mood,
                lastActiveBackgroundMusic = if (mood != BackgroundMusicMood.NONE) {
                    mood
                } else {
                    state.lastActiveBackgroundMusic
                },
            )
        }
        persistPreferences()
    }

    fun toggleBackgroundMusic() {
        _uiState.update { state ->
            val next = if (state.selectedBackgroundMusic == BackgroundMusicMood.NONE) {
                state.lastActiveBackgroundMusic.takeIf { it != BackgroundMusicMood.NONE }
                    ?: BackgroundMusicMood.CINEMATIC
            } else {
                BackgroundMusicMood.NONE
            }
            state.copy(selectedBackgroundMusic = next)
        }
        persistPreferences()
    }

    fun setSfxEnabled(enabled: Boolean) {
        _uiState.update { it.copy(sfxEnabled = enabled) }
        persistPreferences()
    }

    fun toggleSfxEnabled() {
        _uiState.update { it.copy(sfxEnabled = !it.sfxEnabled) }
        persistPreferences()
    }

    fun setMusicVolume(volume: Float) {
        _uiState.update { it.copy(musicVolume = volume.coerceIn(0f, 1f)) }
        persistPreferences()
    }

    fun setSfxVolume(volume: Float) {
        _uiState.update { it.copy(sfxVolume = volume.coerceIn(0f, 1f)) }
        persistPreferences()
    }

    fun selectCaptionPosition(position: CaptionPosition) {
        _uiState.update { it.copy(captionPosition = position) }
        persistPreferences()
    }

    fun selectExportQuality(quality: ExportQuality) {
        _uiState.update { it.copy(exportQuality = quality) }
        persistPreferences()
    }

    fun setHookTitleEnabled(enabled: Boolean) {
        _uiState.update { it.copy(hookTitleEnabled = enabled) }
        persistPreferences()
    }

    fun setProgressBarEnabled(enabled: Boolean) {
        _uiState.update { it.copy(progressBarEnabled = enabled) }
        persistPreferences()
    }

    fun updateWatermarkText(text: String) {
        _uiState.update { it.copy(watermarkText = text.take(28)) }
        persistPreferences()
    }

    fun toggleVoicePreview(persona: VoicePersona) {
        val current = _uiState.value.previewingVoicePersona
        previewPrewarmJob?.cancel()
        voicePreviewJob?.cancel()
        voiceSynthesizer.stopPreview()

        if (current == persona) {
            _uiState.update {
                it.copy(previewingVoicePersona = null, isVoicePreviewLoading = false)
            }
            return
        }

        val snapshot = _uiState.value
        val alreadyReady = voiceSynthesizer.hasCachedPreview(
            persona = persona,
            language = snapshot.selectedLanguage,
            engineMode = snapshot.voiceEngineMode,
        )
        _uiState.update {
            it.copy(
                selectedVoicePersona = persona,
                previewingVoicePersona = persona,
                isVoicePreviewLoading = !alreadyReady,
            )
        }
        persistPreferences()

        voicePreviewJob = viewModelScope.launch {
            try {
                val clip = voiceSynthesizer.synthesizeVoicePreview(
                    persona = persona,
                    language = snapshot.selectedLanguage,
                    speechRate = snapshot.selectedVoicePace.speechRate,
                    engineMode = snapshot.voiceEngineMode,
                    emotion = snapshot.voiceEmotion,
                )
                if (clip != null) {
                    _uiState.update {
                        it.copy(
                            isVoicePreviewLoading = false,
                            readyPreviewPersonas = it.readyPreviewPersonas + persona,
                        )
                    }
                    voiceSynthesizer.playPreviewClip(clip)
                } else {
                    _snackbarEvents.tryEmit("Voice preview unavailable right now.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Voice preview playback failed", e)
            } finally {
                _uiState.update { state ->
                    if (state.previewingVoicePersona == persona) {
                        state.copy(previewingVoicePersona = null, isVoicePreviewLoading = false)
                    } else {
                        state
                    }
                }
            }
        }
    }

    private fun schedulePreviewPrewarm() {
        previewPrewarmJob?.cancel()
        val snapshot = _uiState.value
        val language = snapshot.selectedLanguage
        val engineMode = snapshot.voiceEngineMode
        val orderedPersonas = buildList {
            add(snapshot.selectedVoicePersona)
            VoicePersona.entries.forEach { if (it != snapshot.selectedVoicePersona) add(it) }
        }
        previewPrewarmJob = viewModelScope.launch {
            val cachedNow = voiceSynthesizer.getCachedReadyPersonas(language, engineMode)
            _uiState.update { it.copy(readyPreviewPersonas = cachedNow) }
            val missing = orderedPersonas.filterNot { it in cachedNow }
            if (missing.isEmpty()) return@launch
            delay(650L)
            for (persona in missing) {
                if (!isActive || _uiState.value.creationState is VideoCreationState.Loading) break
                val current = _uiState.value
                if (current.selectedLanguage != language || current.voiceEngineMode != engineMode) break
                val clip = runCatching {
                    voiceSynthesizer.synthesizeVoicePreview(
                        persona = persona,
                        language = language,
                        engineMode = engineMode,
                    )
                }.getOrNull()
                if (clip != null) {
                    _uiState.update { state ->
                        if (state.selectedLanguage == language && state.voiceEngineMode == engineMode) {
                            state.copy(readyPreviewPersonas = state.readyPreviewPersonas + persona)
                        } else {
                            state
                        }
                    }
                }
                delay(450L)
            }
        }
    }

    fun selectVoiceEngineMode(engineMode: VoiceEngineMode) {
        if (_uiState.value.voiceEngineMode == engineMode) return
        previewPrewarmJob?.cancel()
        voicePreviewJob?.cancel()
        voiceSynthesizer.stopPreview()
        _uiState.update {
            it.copy(
                voiceEngineMode = engineMode,
                previewingVoicePersona = null,
                isVoicePreviewLoading = false,
            )
        }
        persistPreferences()
        schedulePreviewPrewarm()
    }

    fun downloadOfflineVoicePack() {
        if (offlinePackJob?.isActive == true) return
        offlinePackJob = viewModelScope.launch {
            val installed = voiceSynthesizer.offlineKokoro.downloadAndInstall()
            if (installed) {
                _snackbarEvents.tryEmit("Offline Kokoro-82M voice ready — 100% unlimited!")
                if (_uiState.value.voiceEngineMode == VoiceEngineMode.OPEN_SOURCE) {
                    schedulePreviewPrewarm()
                }
            }
        }
    }

    fun cancelOfflineVoicePackDownload() {
        offlinePackJob?.cancel()
        offlinePackJob = null
    }

    fun removeOfflineVoicePack() {
        offlinePackJob?.cancel()
        offlinePackJob = null
        viewModelScope.launch {
            voiceSynthesizer.offlineKokoro.removeModel()
            _snackbarEvents.tryEmit("Offline voice pack removed")
        }
    }

    fun selectVoiceEmotion(emotion: VoiceEmotion) {
        if (_uiState.value.voiceEmotion == emotion) return
        voicePreviewJob?.cancel()
        voiceSynthesizer.stopPreview()
        _uiState.update {
            it.copy(
                voiceEmotion = emotion,
                previewingVoicePersona = null,
                isVoicePreviewLoading = false,
            )
        }
        persistPreferences()
    }

    fun selectVoicePace(voicePace: VoicePace) {
        _uiState.update { it.copy(selectedVoicePace = voicePace) }
        persistPreferences()
    }

    fun selectVideoLength(videoLength: VideoLength) {
        _uiState.update { it.copy(selectedVideoLength = videoLength) }
        persistPreferences()
    }

    fun runMagicAssist() {
        val snapshot = _uiState.value
        if (snapshot.isAssistBusy) return

        assistJob?.cancel()
        assistJob = viewModelScope.launch {
            _uiState.update { it.copy(isAssistBusy = true) }
            try {
                when (snapshot.mode) {
                    GenerationMode.TEXT_TO_VIDEO -> {
                        val idea = runCatching {
                            storyService.generateSurpriseTopic(snapshot.selectedLanguage)
                        }.getOrElse {
                            fallbackSurpriseTopic(snapshot.selectedLanguage)
                        }
                        updateActiveText(idea.take(MAX_TOPIC_CHARS))
                    }

                    GenerationMode.SCRIPT_TO_VIDEO -> {
                        val current = snapshot.scriptText.trim()
                        if (current.length < 4) {
                            _snackbarEvents.tryEmit("Paste your script first to polish it.")
                        } else {
                            val polished = storyService.polishScript(current, snapshot.selectedLanguage)
                            val capped = capToMaxWords(polished, MAX_SCRIPT_WORDS)
                            _uiState.update {
                                it.copy(
                                    scriptText = capped,
                                    scriptWordCount = countWords(capped),
                                )
                            }
                            _snackbarEvents.tryEmit("Script polished")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Magic assist failed", e)
                if (snapshot.mode == GenerationMode.TEXT_TO_VIDEO) {
                    updateActiveText(fallbackSurpriseTopic(snapshot.selectedLanguage))
                } else {
                    _snackbarEvents.tryEmit("Could not polish right now. Please try again.")
                }
            } finally {
                _uiState.update { it.copy(isAssistBusy = false) }
            }
        }
    }

    fun previewStoryboard() {
        val snapshot = _uiState.value
        val cleanedText = snapshot.activeText.trim()
        if (cleanedText.length < 2) {
            emitMissingInputHint(snapshot.mode)
            return
        }

        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val label = if (snapshot.mode == GenerationMode.SCRIPT_TO_VIDEO) {
                "Organizing your script into scenes…"
            } else {
                "Drafting your story scenes…"
            }
            _uiState.update {
                it.copy(
                    creationState = VideoCreationState.Loading(
                        statusMessage = label,
                        percent = 12,
                        scriptStatus = GenerationStepStatus.IN_PROGRESS,
                        isFullScreen = false,
                    )
                )
            }
            try {
                val story = storyService.generateStory(
                    mode = snapshot.mode,
                    text = cleanedText,
                    language = snapshot.selectedLanguage,
                    aspectRatio = snapshot.selectedAspectRatio,
                    style = snapshot.selectedStyle,
                    videoLength = snapshot.selectedVideoLength,
                )
                val editableScenes = story.scenes.map { scene ->
                    EditableScene(
                        narration = scene.narration,
                        voiceoverNarration = scene.voiceoverNarration,
                        visualKeyword = scene.visualKeyword,
                        fallbackKeyword = scene.fallbackKeyword,
                        visualPrompt = scene.visualPrompt,
                        bgStartHex = scene.bgStartHex,
                        bgEndHex = scene.bgEndHex,
                        visualType = scene.visualType,
                        cameraMotion = scene.cameraMotion,
                        sfxKeyword = scene.sfxKeyword,
                        sfxTiming = scene.sfxTiming,
                    )
                }
                _uiState.update {
                    it.copy(
                        creationState = VideoCreationState.StoryboardReady(
                            StoryboardDraft(
                                title = story.title,
                                scenes = editableScenes,
                                editingBlueprint = story.editingBlueprint,
                            )
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Storyboard preview failed", e)
                BideoDiagnostics.recordError("Storyboard", e)
                _uiState.update {
                    it.copy(creationState = VideoCreationState.Error(friendlyPipelineErrorMessage(e)))
                }
            }
        }
    }

    fun updateSceneNarration(sceneId: String, narration: String) {
        updateStoryboard { draft ->
            draft.copy(
                scenes = draft.scenes.map { scene ->
                    if (scene.id == sceneId) {
                        scene.copy(
                            narration = narration,
                            voiceoverNarration = "",
                        )
                    } else {
                        scene
                    }
                }
            )
        }
    }

    fun updateSceneVisual(sceneId: String, visualKeyword: String) {
        updateStoryboard { draft ->
            draft.copy(
                scenes = draft.scenes.map { scene ->
                    if (scene.id == sceneId) {
                        scene.copy(
                            visualKeyword = visualKeyword,
                            fallbackKeyword = visualKeyword,
                            visualPrompt = visualKeyword,
                        )
                    } else {
                        scene
                    }
                }
            )
        }
    }

    fun moveScene(index: Int, delta: Int) {
        updateStoryboard { draft ->
            val target = index + delta
            if (index !in draft.scenes.indices || target !in draft.scenes.indices) {
                draft
            } else {
                val mutable = draft.scenes.toMutableList()
                val item = mutable.removeAt(index)
                mutable.add(target, item)
                draft.copy(scenes = mutable)
            }
        }
    }

    fun removeScene(sceneId: String) {
        updateStoryboard { draft ->
            if (draft.scenes.size <= 1) draft
            else draft.copy(scenes = draft.scenes.filterNot { it.id == sceneId })
        }
    }

    fun addBlankScene() {
        updateStoryboard { draft ->
            if (draft.scenes.size >= 12) draft
            else draft.copy(
                scenes = draft.scenes + EditableScene(
                    narration = "",
                    visualKeyword = "cinematic landscape",
                )
            )
        }
    }

    fun renderStoryboard() {
        val currentState = _uiState.value.creationState
        val draft = (currentState as? VideoCreationState.StoryboardReady)?.draft ?: return
        val validScenes = draft.scenes.filter { it.narration.isNotBlank() }
        if (validScenes.isEmpty()) {
            _snackbarEvents.tryEmit("Add text to at least one scene first.")
            return
        }
        val snapshot = _uiState.value
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            renderScenesToMp4(
                title = draft.title,
                scenes = validScenes,
                language = snapshot.selectedLanguage,
                aspectRatio = snapshot.selectedAspectRatio,
                style = snapshot.selectedStyle,
                sceneAnimation = snapshot.selectedSceneAnimation,
                captionStyle = snapshot.selectedCaptionStyle,
                textFontStyle = snapshot.selectedTextFontStyle,
                voicePersona = snapshot.selectedVoicePersona,
                voiceEngineMode = snapshot.voiceEngineMode,
                voiceEmotion = snapshot.voiceEmotion,
                backgroundMusic = snapshot.selectedBackgroundMusic,
                sfxEnabled = snapshot.sfxEnabled,
                voicePace = snapshot.selectedVoicePace,
                editingBlueprint = draft.editingBlueprint,
            )
        }
    }

    fun editCompletedVideoScenes(video: GeneratedVideo) {
        if (video.scenes.isEmpty()) return
        _uiState.update {
            it.copy(
                creationState = VideoCreationState.StoryboardReady(
                    StoryboardDraft(
                        title = video.prompt,
                        scenes = video.scenes,
                    )
                )
            )
        }
    }

    fun generateVideo() {
        val snapshot = _uiState.value
        val cleanedText = snapshot.activeText.trim()
        if (cleanedText.length < 2) {
            emitMissingInputHint(snapshot.mode)
            return
        }

        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val useRemoteBackend = BACKEND_URL.isNotBlank() &&
                !BACKEND_URL.equals(PLACEHOLDER_BACKEND_URL, ignoreCase = true)

            if (useRemoteBackend) {
                runRemoteBackendPipeline(snapshot, cleanedText)
            } else {
                runBuiltInAiVideoPipeline(snapshot, cleanedText)
            }
        }
    }

    private suspend fun runBuiltInAiVideoPipeline(
        snapshot: BideoUiState,
        text: String,
    ) {
        val appContext = getApplication<Application>().applicationContext
        try {
            val stepOneLabel = if (snapshot.mode == GenerationMode.SCRIPT_TO_VIDEO) {
                "Analyzing your script & scenes…"
            } else {
                "Writing your story & scenes…"
            }
            updateGenerationProgress(
                statusMessage = stepOneLabel,
                percent = 8,
                scriptStatus = GenerationStepStatus.IN_PROGRESS,
                voiceoverStatus = GenerationStepStatus.PENDING,
                visualsStatus = GenerationStepStatus.PENDING,
                renderingStatus = GenerationStepStatus.PENDING,
            )
            val story = storyService.generateStory(
                mode = snapshot.mode,
                text = text,
                language = snapshot.selectedLanguage,
                aspectRatio = snapshot.selectedAspectRatio,
                style = snapshot.selectedStyle,
                videoLength = snapshot.selectedVideoLength,
            )
            updateGenerationProgress(
                statusMessage = "Script ready — starting voiceover & visuals…",
                percent = 20,
                scriptStatus = GenerationStepStatus.DONE,
                voiceoverStatus = GenerationStepStatus.IN_PROGRESS,
                visualsStatus = GenerationStepStatus.PENDING,
                renderingStatus = GenerationStepStatus.PENDING,
            )
            val editableScenes = story.scenes.map { scene ->
                EditableScene(
                    narration = scene.narration,
                    voiceoverNarration = scene.voiceoverNarration,
                    visualKeyword = scene.visualKeyword,
                    fallbackKeyword = scene.fallbackKeyword,
                    visualPrompt = scene.visualPrompt,
                    bgStartHex = scene.bgStartHex,
                    bgEndHex = scene.bgEndHex,
                    visualType = scene.visualType,
                    cameraMotion = scene.cameraMotion,
                    sfxKeyword = scene.sfxKeyword,
                    sfxTiming = scene.sfxTiming,
                )
            }
            renderScenesToMp4(
                title = story.title.ifBlank { text.take(48) },
                scenes = editableScenes,
                language = snapshot.selectedLanguage,
                aspectRatio = snapshot.selectedAspectRatio,
                style = snapshot.selectedStyle,
                sceneAnimation = snapshot.selectedSceneAnimation,
                captionStyle = snapshot.selectedCaptionStyle,
                textFontStyle = snapshot.selectedTextFontStyle,
                voicePersona = snapshot.selectedVoicePersona,
                voiceEngineMode = snapshot.voiceEngineMode,
                voiceEmotion = snapshot.voiceEmotion,
                backgroundMusic = snapshot.selectedBackgroundMusic,
                sfxEnabled = snapshot.sfxEnabled,
                voicePace = snapshot.selectedVoicePace,
                editingBlueprint = story.editingBlueprint,
            )
        } catch (e: CancellationException) {
            VideoGenerationService.stop(appContext)
            throw e
        } catch (e: Exception) {
            VideoGenerationService.stop(appContext)
            Log.e(TAG, "Video generation failed", e)
            BideoDiagnostics.recordError("Pipeline", e)
            _uiState.update {
                it.copy(
                    creationState = VideoCreationState.Error(friendlyPipelineErrorMessage(e))
                )
            }
        }
    }

    private suspend fun renderScenesToMp4(
        title: String,
        scenes: List<EditableScene>,
        language: String,
        aspectRatio: String,
        style: VideoStyle,
        sceneAnimation: SceneAnimation,
        captionStyle: CaptionStyle,
        textFontStyle: TextFontStyle,
        voicePersona: VoicePersona,
        voiceEngineMode: VoiceEngineMode = VoiceEngineMode.OPEN_SOURCE,
        voiceEmotion: VoiceEmotion = VoiceEmotion.AUTO,
        backgroundMusic: BackgroundMusicMood,
        sfxEnabled: Boolean = true,
        voicePace: VoicePace,
        editingBlueprint: EditingBlueprint? = null,
    ) {
        val context = getApplication<Application>().applicationContext
        val outputDir = File(context.cacheDir, "bideo_videos").apply { mkdirs() }
        pruneOldCachedVideos(outputDir, keepLatest = 5)
        val jobId = UUID.randomUUID().toString().replace("-", "").take(12)
        val workDir = File(outputDir, "work_$jobId").apply { mkdirs() }
        val bitmapsToRecycle = mutableListOf<android.graphics.Bitmap>()

        try {
            previewPrewarmJob?.cancel()
            voicePreviewJob?.cancel()
            voiceSynthesizer.stopPreview()
            _uiState.update {
                it.copy(
                    previewingVoicePersona = null,
                    isVoicePreviewLoading = false,
                )
            }
            updateGenerationProgress(
                statusMessage = "Generating studio voiceover…",
                percent = 22,
                scriptStatus = GenerationStepStatus.DONE,
                voiceoverStatus = GenerationStepStatus.IN_PROGRESS,
                visualsStatus = GenerationStepStatus.PENDING,
                renderingStatus = GenerationStepStatus.PENDING,
            )
            var voiceoverDone = false
            var visualsDoneCount = 0
            val totalVisualScenes = scenes.size.coerceAtLeast(1)
            var bgmPcmBytes: ByteArray? = null
            val (sceneVisuals, audioClips, sfxPcmMap) = coroutineScope {
                val visualsDeferred = async {
                    mediaFetcher.fetchSceneVisuals(
                        scenes = scenes,
                        storyTitle = title,
                        aspectRatio = aspectRatio,
                        style = style,
                        workDir = workDir,
                        characterAnchor = editingBlueprint?.characterAnchor.orEmpty(),
                        onSceneCompleted = { done, total ->
                            visualsDoneCount = done
                            val visualFrac = done.toFloat() / total.coerceAtLeast(1)
                            val pct = if (voiceoverDone) {
                                (36 + (visualFrac * 24f).toInt()).coerceIn(36, 60)
                            } else {
                                (24 + (visualFrac * 18f).toInt()).coerceIn(24, 42)
                            }
                            updateGenerationProgress(
                                statusMessage = "Searching candidate footage ($done/$total)…",
                                percent = pct,
                                scriptStatus = GenerationStepStatus.DONE,
                                voiceoverStatus = if (voiceoverDone) {
                                    GenerationStepStatus.DONE
                                } else {
                                    GenerationStepStatus.IN_PROGRESS
                                },
                                visualsStatus = GenerationStepStatus.IN_PROGRESS,
                                renderingStatus = GenerationStepStatus.PENDING,
                                notifyService = done == 1 || done == total,
                            )
                        },
                    )
                }
                val audioDeferred = async {
                    val isHinglish = language.equals("Hinglish", ignoreCase = true)
                    val audioLanguage = if (isHinglish) "Hindi" else language
                    val spokenNarrations = if (isHinglish) {
                        val baseLines = scenes.map { it.resolvedSpokenNarration(language) }.toMutableList()
                        val missingIdx = baseLines.indices.filter { idx ->
                            !com.example.ai.AiStoryService.containsDevanagari(baseLines[idx])
                        }
                        if (missingIdx.isNotEmpty()) {
                            val converted = runCatching {
                                storyService.transliterateHinglishLinesToHindi(missingIdx.map { scenes[it].narration })
                            }.getOrNull()
                            if (converted != null) {
                                missingIdx.forEachIndexed { pos, sceneIdx ->
                                    val hindiLine = converted.getOrNull(pos)?.trim().orEmpty()
                                    if (hindiLine.isNotBlank()) {
                                        baseLines[sceneIdx] = hindiLine
                                    }
                                }
                            }
                        }
                        baseLines
                    } else {
                        scenes.map { it.narration }
                    }
                    val clips = voiceSynthesizer.synthesizeScenes(
                        narrations = spokenNarrations,
                        language = audioLanguage,
                        workDir = workDir,
                        speechRate = voicePace.speechRate,
                        persona = voicePersona,
                        genre = editingBlueprint?.genre,
                        engineMode = voiceEngineMode,
                        emotion = voiceEmotion,
                    )
                    voiceoverDone = true
                    val visualFrac = visualsDoneCount.toFloat() / totalVisualScenes
                    val pct = (38 + (visualFrac * 22f).toInt()).coerceIn(38, 60)
                    updateGenerationProgress(
                        statusMessage = if (visualsDoneCount >= totalVisualScenes) {
                            "Preparing scenes for rendering…"
                        } else {
                            "Searching candidate footage…"
                        },
                        percent = pct,
                        scriptStatus = GenerationStepStatus.DONE,
                        voiceoverStatus = GenerationStepStatus.DONE,
                        visualsStatus = if (visualsDoneCount >= totalVisualScenes) {
                            GenerationStepStatus.DONE
                        } else {
                            GenerationStepStatus.IN_PROGRESS
                        },
                        renderingStatus = GenerationStepStatus.PENDING,
                    )
                    clips
                }
                val sfxDeferred = async {
                    if (!sfxEnabled) {
                        emptyMap()
                    } else {
                        runCatching {
                            proSfxEngine.fetchSfxClipsForKeywords(
                                keywords = scenes.mapNotNull { it.sfxKeyword },
                                genre = editingBlueprint?.genre,
                            )
                        }.getOrDefault(emptyMap())
                    }
                }
                val bgmDeferred = async {
                    if (backgroundMusic == BackgroundMusicMood.NONE) {
                        null
                    } else {
                        runCatching {
                            proBgmEngine.fetchTopicBgmPcm(
                                mood = backgroundMusic,
                                genre = editingBlueprint?.genre,
                                bgmKeyword = editingBlueprint?.bgmMoodHint,
                            )
                        }.getOrNull()
                    }
                }
                val fetchedVisuals = visualsDeferred.await()
                val clips = audioDeferred.await()
                val sfxClips = sfxDeferred.await()
                bgmPcmBytes = bgmDeferred.await()
                Triple(fetchedVisuals, clips, sfxClips)
            }

            sceneVisuals.mapNotNull { it.bitmap }.forEach { bitmapsToRecycle.add(it) }

            val renderedInputs = scenes.mapIndexed { idx, scene ->
                val visual = sceneVisuals.getOrNull(idx)
                val sfxKey = scene.sfxKeyword?.trim()?.lowercase()
                val sfxClip = sfxKey?.let { sfxPcmMap[it] }
                RenderedSceneInput(
                    narration = scene.narration,
                    bitmap = visual?.bitmap,
                    bgStartHex = scene.bgStartHex,
                    bgEndHex = scene.bgEndHex,
                    audio = audioClips.getOrElse(idx) {
                        com.example.ai.SynthesizedAudioClip(
                            pcmBytes = null,
                            sampleRate = 24_000,
                            channelCount = 1,
                            durationMs = 2_400L,
                        )
                    },
                    videoFile = visual?.videoFile,
                    videoRotationDegrees = visual?.videoRotationDegrees ?: 0,
                    cameraMotion = scene.cameraMotion,
                    sfxKeyword = if (sfxEnabled) scene.sfxKeyword else null,
                    sfxTiming = scene.sfxTiming,
                    sfxPcmBytes = if (sfxEnabled) sfxClip?.pcmBytes else null,
                    sfxSyncAtMs = if (sfxEnabled) (sfxClip?.syncAtMs ?: 0L) else 0L,
                    sfxGainLinear = sfxClip?.gainLinear ?: 0.30f,
                )
            }

            val currentPrefs = _uiState.value
            val cachedAssets = persistSessionAssets(
                context = context,
                sceneVisuals = sceneVisuals,
                audioClips = audioClips,
            )
            cachedSession = CachedRenderSession(
                title = title,
                scenes = scenes,
                language = language,
                aspectRatio = aspectRatio,
                style = style,
                editingBlueprint = editingBlueprint,
                sceneAssets = cachedAssets,
                bgmPcmBytes = bgmPcmBytes,
                sfxPcmMap = sfxPcmMap,
                videoJobId = jobId,
            )

            updateGenerationProgress(
                statusMessage = "Rendering video frames & audio…",
                percent = 64,
                scriptStatus = GenerationStepStatus.DONE,
                voiceoverStatus = GenerationStepStatus.DONE,
                visualsStatus = GenerationStepStatus.DONE,
                renderingStatus = GenerationStepStatus.IN_PROGRESS,
            )
            var lastNotifiedPct = 64
            val outMp4 = File(outputDir, "bideo_$jobId.mp4")
            mp4Renderer.renderToMp4(
                scenes = renderedInputs,
                aspectRatio = aspectRatio,
                outputFile = outMp4,
                videoStyle = style,
                sceneAnimation = sceneAnimation,
                captionStyle = captionStyle,
                captionPosition = currentPrefs.captionPosition,
                textFontStyle = textFontStyle,
                backgroundMusic = backgroundMusic,
                musicVolume = currentPrefs.musicVolume,
                sfxVolume = currentPrefs.sfxVolume,
                exportQuality = currentPrefs.exportQuality,
                hookTitleText = if (currentPrefs.hookTitleEnabled) title else null,
                showProgressBar = currentPrefs.progressBarEnabled,
                watermarkText = currentPrefs.watermarkText.trim().ifBlank { null },
                editingBlueprint = editingBlueprint,
                bgmPcmBytes = bgmPcmBytes,
                onProgress = { pct ->
                    val renderPct = (64 + (pct.coerceIn(0f, 1f) * 35f).toInt()).coerceIn(64, 99)
                    val shouldNotify = renderPct - lastNotifiedPct >= 8 || renderPct >= 99
                    if (shouldNotify) lastNotifiedPct = renderPct
                    updateGenerationProgress(
                        statusMessage = "Rendering video · ${(pct * 100).toInt().coerceIn(0, 100)}%",
                        percent = renderPct,
                        scriptStatus = GenerationStepStatus.DONE,
                        voiceoverStatus = GenerationStepStatus.DONE,
                        visualsStatus = GenerationStepStatus.DONE,
                        renderingStatus = GenerationStepStatus.IN_PROGRESS,
                        notifyService = shouldNotify,
                    )
                },
            )

            val video = GeneratedVideo(
                jobId = jobId,
                prompt = title,
                language = language,
                aspectRatio = aspectRatio,
                videoUrl = Uri.fromFile(outMp4).toString(),
                styleLabel = style.label,
                createdAtMs = System.currentTimeMillis(),
                scenes = scenes,
            )
            recordRecentVideo(video)
            VideoGenerationService.notifyVideoReady(context, title)
            _uiState.update {
                it.copy(
                    creationState = VideoCreationState.Completed(video),
                    canInstantReedit = true,
                )
            }
        } catch (e: CancellationException) {
            VideoGenerationService.stop(context)
            throw e
        } catch (e: Exception) {
            VideoGenerationService.stop(context)
            Log.e(TAG, "MP4 render failed", e)
            BideoDiagnostics.recordError("Render", e)
            _uiState.update {
                it.copy(
                    creationState = VideoCreationState.Error(friendlyPipelineErrorMessage(e))
                )
            }
        } finally {
            bitmapsToRecycle.forEach { bmp -> runCatching { bmp.recycle() } }
            runCatching { workDir.deleteRecursively() }
        }
    }

    private suspend fun runRemoteBackendPipeline(
        snapshot: BideoUiState,
        text: String,
    ) {
        val deviceId = settingsStore.getOrCreateDeviceId()
        _uiState.update {
            it.copy(creationState = VideoCreationState.Loading("Starting your video…"))
        }

        when (
            val submitResult = repository.startGeneration(
                deviceId = deviceId,
                mode = snapshot.mode,
                text = text,
                language = snapshot.selectedLanguage,
                aspectRatio = snapshot.selectedAspectRatio,
                style = snapshot.selectedStyle,
                sceneAnimation = snapshot.selectedSceneAnimation,
                captionStyle = snapshot.selectedCaptionStyle,
                textFontStyle = snapshot.selectedTextFontStyle,
                voicePersona = snapshot.selectedVoicePersona,
                backgroundMusic = snapshot.selectedBackgroundMusic,
                sfxEnabled = snapshot.sfxEnabled,
                voicePace = snapshot.selectedVoicePace,
                videoLength = snapshot.selectedVideoLength,
            )
        ) {
            is ApiResult.Error -> {
                _uiState.update {
                    it.copy(creationState = VideoCreationState.Error(VideoRepository.POLITE_ERROR_MESSAGE))
                }
                return
            }

            is ApiResult.Success -> {
                val jobId = submitResult.data.jobId
                val pos = submitResult.data.queuePosition
                val queueLabel = if (pos > 1) "In line (#$pos)…" else "Preparing your video…"
                _uiState.update {
                    it.copy(creationState = VideoCreationState.Loading(queueLabel))
                }
                pollRemoteJobUntilDone(
                    jobId = jobId,
                    text = text,
                    language = snapshot.selectedLanguage,
                    aspectRatio = snapshot.selectedAspectRatio,
                    styleLabel = snapshot.selectedStyle.label,
                )
            }
        }
    }

    private suspend fun pollRemoteJobUntilDone(
        jobId: String,
        text: String,
        language: String,
        aspectRatio: String,
        styleLabel: String,
    ) {
        var consecutiveErrors = 0
        while (viewModelScope.isActive) {
            delay(1800L)
            when (val statusResult = repository.fetchStatus(jobId)) {
                is ApiResult.Error -> {
                    consecutiveErrors++
                    if (consecutiveErrors >= 4) {
                        _uiState.update {
                            it.copy(creationState = VideoCreationState.Error(VideoRepository.POLITE_ERROR_MESSAGE))
                        }
                        return
                    }
                }

                is ApiResult.Success -> {
                    consecutiveErrors = 0
                    val data = statusResult.data
                    when (data.status) {
                        "queued" -> {
                            val label = if (data.queuePosition > 1) {
                                "In line (#${data.queuePosition})…"
                            } else {
                                "Almost your turn…"
                            }
                            _uiState.update { it.copy(creationState = VideoCreationState.Loading(label)) }
                        }

                        "processing" -> {
                            _uiState.update {
                                it.copy(
                                    creationState = VideoCreationState.Loading(
                                        friendlyProgressLabel(data.progressText)
                                    )
                                )
                            }
                        }

                        "completed" -> {
                            val rawUrl = data.videoUrl.orEmpty()
                            val resolvedUrl = if (rawUrl.startsWith("http")) {
                                rawUrl
                            } else {
                                "${BACKEND_URL.trimEnd('/')}/${rawUrl.trimStart('/')}"
                            }
                            val video = GeneratedVideo(
                                jobId = jobId,
                                prompt = text.take(48),
                                language = language,
                                aspectRatio = aspectRatio,
                                videoUrl = resolvedUrl,
                                styleLabel = styleLabel,
                            )
                            recordRecentVideo(video)
                            _uiState.update { it.copy(creationState = VideoCreationState.Completed(video)) }
                            return
                        }

                        "failed" -> {
                            _uiState.update {
                                it.copy(creationState = VideoCreationState.Error(VideoRepository.POLITE_ERROR_MESSAGE))
                            }
                            return
                        }
                    }
                }
            }
        }
    }

    fun instantReeditCurrentVideo() {
        val session = cachedSession ?: run {
            _snackbarEvents.tryEmit("Generate a fresh video first to quick-edit.")
            return
        }
        val snapshot = _uiState.value
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val context = getApplication<Application>().applicationContext
            val outputDir = File(context.cacheDir, "bideo_videos").apply { mkdirs() }
            val newJobId = UUID.randomUUID().toString().replace("-", "").take(12)
            val loadedBitmaps = mutableListOf<Bitmap>()
            try {
                updateGenerationProgress(
                    statusMessage = "Applying your changes…",
                    percent = 18,
                    scriptStatus = GenerationStepStatus.DONE,
                    voiceoverStatus = GenerationStepStatus.DONE,
                    visualsStatus = GenerationStepStatus.DONE,
                    renderingStatus = GenerationStepStatus.IN_PROGRESS,
                )

                val bgmPcm = when {
                    snapshot.selectedBackgroundMusic == BackgroundMusicMood.NONE -> null
                    session.bgmPcmBytes != null -> session.bgmPcmBytes
                    else -> runCatching {
                        proBgmEngine.fetchTopicBgmPcm(
                            mood = snapshot.selectedBackgroundMusic,
                            genre = session.editingBlueprint?.genre,
                            bgmKeyword = session.editingBlueprint?.bgmMoodHint,
                        )
                    }.getOrNull()
                }
                val sfxMap = when {
                    !snapshot.sfxEnabled -> emptyMap()
                    session.sfxPcmMap.isNotEmpty() -> session.sfxPcmMap
                    else -> runCatching {
                        proSfxEngine.fetchSfxClipsForKeywords(
                            keywords = session.scenes.mapNotNull { it.sfxKeyword },
                            genre = session.editingBlueprint?.genre,
                        )
                    }.getOrDefault(emptyMap())
                }
                cachedSession = session.copy(
                    bgmPcmBytes = bgmPcm ?: session.bgmPcmBytes,
                    sfxPcmMap = if (sfxMap.isNotEmpty()) sfxMap else session.sfxPcmMap,
                    videoJobId = newJobId,
                )

                val renderedInputs = session.scenes.mapIndexed { idx, scene ->
                    val asset = session.sceneAssets.getOrNull(idx)
                    val bitmap = asset?.imageFile?.takeIf { it.exists() }?.let { file ->
                        BitmapFactory.decodeFile(file.absolutePath)?.also { loadedBitmaps.add(it) }
                    }
                    val sfxKey = scene.sfxKeyword?.trim()?.lowercase()
                    val sfxClip = sfxKey?.let { sfxMap[it] }
                    RenderedSceneInput(
                        narration = scene.narration,
                        bitmap = bitmap,
                        bgStartHex = scene.bgStartHex,
                        bgEndHex = scene.bgEndHex,
                        audio = asset?.audio ?: SynthesizedAudioClip(
                            pcmBytes = null,
                            sampleRate = 24_000,
                            channelCount = 1,
                            durationMs = 2_400L,
                        ),
                        videoFile = asset?.videoFile?.takeIf { it.exists() },
                        videoRotationDegrees = asset?.videoRotationDegrees ?: 0,
                        cameraMotion = scene.cameraMotion,
                        sfxKeyword = if (snapshot.sfxEnabled) scene.sfxKeyword else null,
                        sfxTiming = scene.sfxTiming,
                        sfxPcmBytes = if (snapshot.sfxEnabled) sfxClip?.pcmBytes else null,
                        sfxSyncAtMs = if (snapshot.sfxEnabled) (sfxClip?.syncAtMs ?: 0L) else 0L,
                        sfxGainLinear = sfxClip?.gainLinear ?: 0.30f,
                    )
                }

                val outMp4 = File(outputDir, "bideo_$newJobId.mp4")
                mp4Renderer.renderToMp4(
                    scenes = renderedInputs,
                    aspectRatio = session.aspectRatio,
                    outputFile = outMp4,
                    videoStyle = snapshot.selectedStyle,
                    sceneAnimation = snapshot.selectedSceneAnimation,
                    captionStyle = snapshot.selectedCaptionStyle,
                    captionPosition = snapshot.captionPosition,
                    textFontStyle = snapshot.selectedTextFontStyle,
                    backgroundMusic = snapshot.selectedBackgroundMusic,
                    musicVolume = snapshot.musicVolume,
                    sfxVolume = snapshot.sfxVolume,
                    exportQuality = snapshot.exportQuality,
                    hookTitleText = if (snapshot.hookTitleEnabled) session.title else null,
                    showProgressBar = snapshot.progressBarEnabled,
                    watermarkText = snapshot.watermarkText.trim().ifBlank { null },
                    editingBlueprint = session.editingBlueprint,
                    bgmPcmBytes = bgmPcm,
                    onProgress = { pct ->
                        val renderPct = (20 + (pct.coerceIn(0f, 1f) * 79f).toInt()).coerceIn(20, 99)
                        updateGenerationProgress(
                            statusMessage = "Re-rendering video · ${(pct * 100).toInt().coerceIn(0, 100)}%",
                            percent = renderPct,
                            scriptStatus = GenerationStepStatus.DONE,
                            voiceoverStatus = GenerationStepStatus.DONE,
                            visualsStatus = GenerationStepStatus.DONE,
                            renderingStatus = GenerationStepStatus.IN_PROGRESS,
                            notifyService = false,
                        )
                    },
                )

                val updatedVideo = GeneratedVideo(
                    jobId = newJobId,
                    prompt = session.title,
                    language = session.language,
                    aspectRatio = session.aspectRatio,
                    videoUrl = Uri.fromFile(outMp4).toString(),
                    styleLabel = snapshot.selectedStyle.label,
                    createdAtMs = System.currentTimeMillis(),
                    scenes = session.scenes,
                )
                recordRecentVideo(updatedVideo)
                _uiState.update {
                    it.copy(
                        creationState = VideoCreationState.Completed(updatedVideo),
                        canInstantReedit = true,
                    )
                }
                _snackbarEvents.tryEmit("Updated video ready!")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Instant re-edit failed", e)
                BideoDiagnostics.recordError("Reedit", e)
                _uiState.update {
                    it.copy(creationState = VideoCreationState.Error(friendlyPipelineErrorMessage(e)))
                }
            } finally {
                loadedBitmaps.forEach { runCatching { it.recycle() } }
            }
        }
    }

    private fun persistSessionAssets(
        context: android.content.Context,
        sceneVisuals: List<com.example.ai.SceneVisualMedia>,
        audioClips: List<SynthesizedAudioClip>,
    ): List<CachedSceneAsset> {
        val sessionDir = File(context.cacheDir, "bideo_videos/reedit_session")
        runCatching {
            if (sessionDir.exists()) sessionDir.deleteRecursively()
            sessionDir.mkdirs()
        }
        return sceneVisuals.mapIndexed { idx, visual ->
            val savedVideo = visual.videoFile?.takeIf { it.exists() && it.length() > 0L }?.let { src ->
                val dst = File(sessionDir, "scene_$idx.mp4")
                runCatching { src.copyTo(dst, overwrite = true) }.getOrNull()
            }
            val savedImg = visual.bitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                val dst = File(sessionDir, "scene_$idx.jpg")
                runCatching {
                    dst.outputStream().use { out ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    }
                    dst
                }.getOrNull()
            }
            CachedSceneAsset(
                imageFile = savedImg,
                videoFile = savedVideo,
                videoRotationDegrees = visual.videoRotationDegrees,
                audio = audioClips.getOrElse(idx) {
                    SynthesizedAudioClip(
                        pcmBytes = null,
                        sampleRate = 24_000,
                        channelCount = 1,
                        durationMs = 2_400L,
                    )
                },
            )
        }
    }

    fun openRecentVideo(video: GeneratedVideo) {
        activeJob?.cancel()
        val hasCache = cachedSession?.videoJobId == video.jobId
        _uiState.update {
            it.copy(
                creationState = VideoCreationState.Completed(video),
                canInstantReedit = hasCache,
            )
        }
    }

    fun deleteRecentVideo(jobId: String) {
        val target = _uiState.value.recentVideos.firstOrNull { it.jobId == jobId }
        val updated = _uiState.value.recentVideos.filterNot { it.jobId == jobId }
        _uiState.update { state ->
            val nextCreation = if (state.creationState is VideoCreationState.Completed &&
                state.creationState.video.jobId == jobId
            ) {
                VideoCreationState.Idle
            } else {
                state.creationState
            }
            state.copy(recentVideos = updated, creationState = nextCreation)
        }
        viewModelScope.launch {
            runCatching {
                if (target?.videoUrl?.startsWith("file://") == true) {
                    Uri.parse(target.videoUrl).path?.let { File(it).delete() }
                }
                settingsStore.saveRecentVideos(updated)
            }
        }
    }

    fun resetState() {
        activeJob?.cancel()
        VideoGenerationService.stop(getApplication())
        _uiState.update { it.copy(creationState = VideoCreationState.Idle) }
    }

    fun cancelGeneration() {
        activeJob?.cancel()
        activeJob = null
        VideoGenerationService.stop(getApplication())
        _uiState.update { it.copy(creationState = VideoCreationState.Idle) }
        _snackbarEvents.tryEmit("Video creation canceled")
    }

    fun submitVideoFeedback(
        video: GeneratedVideo,
        rating: Int,
        tags: List<String>,
        note: String,
    ) {
        Log.i(TAG, "User feedback for ${video.jobId}: rating=$rating, tags=$tags, note=${note.take(120)}")
        _snackbarEvents.tryEmit("Thanks for your feedback!")
    }

    fun reportOffensiveContent(
        video: GeneratedVideo,
        reason: String,
    ) {
        Log.w(TAG, "User reported AI content for ${video.jobId}: reason=$reason")
        _snackbarEvents.tryEmit("Report received. Thank you for helping keep Bideo safe.")
    }

    private fun updateGenerationProgress(
        statusMessage: String,
        percent: Int,
        scriptStatus: GenerationStepStatus,
        voiceoverStatus: GenerationStepStatus,
        visualsStatus: GenerationStepStatus,
        renderingStatus: GenerationStepStatus,
        notifyService: Boolean = true,
    ) {
        val clamped = percent.coerceIn(0, 100)
        _uiState.update { state ->
            state.copy(
                creationState = VideoCreationState.Loading(
                    statusMessage = statusMessage,
                    progress = clamped / 100f,
                    percent = clamped,
                    scriptStatus = scriptStatus,
                    voiceoverStatus = voiceoverStatus,
                    visualsStatus = visualsStatus,
                    renderingStatus = renderingStatus,
                    isFullScreen = true,
                )
            )
        }
        if (notifyService) {
            VideoGenerationService.startOrUpdateProgress(
                context = getApplication(),
                percent = clamped,
                detail = statusMessage,
            )
        }
    }

    fun saveVideoToGallery(video: GeneratedVideo) {
        if (_uiState.value.isSaving) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val result = MediaDownloadHelper.saveVideoToGallery(
                context = getApplication(),
                videoUrl = video.videoUrl,
                fileName = "bideo_${video.jobId.take(8)}.mp4",
            )
            _uiState.update { it.copy(isSaving = false) }
            result.fold(
                onSuccess = { msg -> _snackbarEvents.tryEmit(msg) },
                onFailure = { _snackbarEvents.tryEmit(VideoRepository.POLITE_ERROR_MESSAGE) },
            )
        }
    }

    fun notifyMessage(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    private fun friendlyPipelineErrorMessage(e: Exception): String =
        formatFriendlyPipelineError(e)

    private fun updateStoryboard(transform: (StoryboardDraft) -> StoryboardDraft) {
        _uiState.update { state ->
            val current = state.creationState as? VideoCreationState.StoryboardReady ?: return@update state
            state.copy(creationState = VideoCreationState.StoryboardReady(transform(current.draft)))
        }
    }

    private fun recordRecentVideo(video: GeneratedVideo) {
        val updated = (listOf(video) + _uiState.value.recentVideos.filterNot { it.jobId == video.jobId })
            .take(5)
        _uiState.update { it.copy(recentVideos = updated) }
        viewModelScope.launch {
            runCatching { settingsStore.saveRecentVideos(updated) }
        }
    }

    private fun persistPreferences() {
        val state = _uiState.value
        val prefs = UserCreativePreferences(
            language = state.selectedLanguage,
            aspectRatio = state.selectedAspectRatio,
            videoStyle = state.selectedStyle,
            sceneAnimation = state.selectedSceneAnimation,
            captionStyle = state.selectedCaptionStyle,
            captionPosition = state.captionPosition,
            textFontStyle = state.selectedTextFontStyle,
            voicePersona = state.selectedVoicePersona,
            voiceEngineMode = state.voiceEngineMode,
            voiceEmotion = state.voiceEmotion,
            backgroundMusic = state.selectedBackgroundMusic,
            musicVolume = state.musicVolume,
            sfxEnabled = state.sfxEnabled,
            sfxVolume = state.sfxVolume,
            voicePace = state.selectedVoicePace,
            videoLength = state.selectedVideoLength,
            exportQuality = state.exportQuality,
            hookTitleEnabled = state.hookTitleEnabled,
            progressBarEnabled = state.progressBarEnabled,
            watermarkText = state.watermarkText,
        )
        viewModelScope.launch {
            runCatching { settingsStore.savePreferences(prefs) }
        }
    }

    private fun emitMissingInputHint(mode: GenerationMode) {
        val hint = if (mode == GenerationMode.TEXT_TO_VIDEO) {
            "Please enter a short topic first."
        } else {
            "Please paste your script first."
        }
        _snackbarEvents.tryEmit(hint)
    }

    private fun pruneOldCachedVideos(outputDir: File, keepLatest: Int) {
        runCatching {
            val mp4Files = outputDir.listFiles { f -> f.isFile && f.name.endsWith(".mp4") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            mp4Files.drop(keepLatest).forEach { it.delete() }
        }
    }

    private fun friendlyProgressLabel(raw: String): String {
        val lower = raw.lowercase()
        return when {
            "split" in lower -> "Preparing scenes from your script…"
            "script" in lower || "story" in lower -> "Writing your story…"
            "voice" in lower || "audio" in lower -> "Creating voiceover…"
            "visual" in lower || "fetch" in lower -> "Selecting scenes…"
            "render" in lower || "scene" in lower -> "Building your video…"
            "stitch" in lower || "merg" in lower -> "Adding finishing touches…"
            else -> "Creating your video…"
        }
    }

    private fun fallbackSurpriseTopic(language: String): String {
        val ideas = if (language.equals("English", ignoreCase = true)) {
            listOf(
                "Secrets hidden under the ocean",
                "A cozy rainy night in Tokyo",
                "3 mind-blowing space facts",
                "Why mornings change your whole life",
                "The lost city beneath the desert",
            )
        } else {
            listOf(
                "Raat ke 3 baje ka rahasya",
                "Doraemon ki jadui kahani",
                "Samudra ki gehrai ka raaz",
                "Subah ki 5 minute motivation",
                "Antariksh ke 3 chaukane wale facts",
            )
        }
        return ideas.random()
    }

    private fun capToMaxWords(text: String, maxWords: Int): String {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        return if (words.size <= maxWords) text.trim() else words.take(maxWords).joinToString(" ")
    }

    private fun countWords(text: String): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0
        return trimmed.split(Regex("\\s+")).size
    }

    override fun onCleared() {
        super.onCleared()
        activeJob?.cancel()
        assistJob?.cancel()
        previewPrewarmJob?.cancel()
        offlinePackJob?.cancel()
        voicePreviewJob?.cancel()
        voiceSynthesizer.stopPreview()
        voiceSynthesizer.offlineKokoro.release()
        VideoGenerationService.stop(getApplication())
    }

    companion object {
        const val MAX_TOPIC_CHARS = 150
        const val MAX_SCRIPT_WORDS = 250

        internal fun formatFriendlyPipelineError(e: Exception): String {
            val raw = e.message.orEmpty()
            val low = raw.lowercase()
            return when {
                e is kotlinx.coroutines.TimeoutCancellationException || "timed out" in low || "timeout" in low ->
                    "Generation timed out. Please tap Retry."
                "app check" in low || Regex("\\b(?:401|403)\\b").containsMatchIn(low) ||
                    "permission_denied" in low || "unauthenticated" in low ->
                    "App verification failed. Please reopen Bideo and tap Retry."
                "voiceover" in low || "studio voice" in low || Regex("\\btts\\b").containsMatchIn(low) ->
                    "Voiceover service is temporarily busy. Please tap Retry."
                "out of memory" in low || "outofmemory" in low || Regex("\\boom\\b").containsMatchIn(low) ->
                    "Not enough memory to render right now. Try 720p Fast and tap Retry."
                "enospc" in low || "no space" in low || "disk full" in low ->
                    "Device storage is low. Free a little space and tap Retry."
                "video encoding" in low || "mediacodec" in low || "encoder" in low || "codec" in low || "mux" in low ->
                    "Video encoder on this device was busy. Please tap Retry."
                e is org.json.JSONException || "empty response" in low || "no scenes" in low ||
                    "story generator" in low || "incomplete" in low || "json" in low ->
                    "Could not finish writing the scenes. Please tap Retry."
                "unable to resolve host" in low || "unknownhost" in low || "network" in low ||
                    "connect" in low || "socket" in low ->
                    "No internet connection detected. Check your network and tap Retry."
                "quota" in low || Regex("\\b(?:429|503|504)\\b").containsMatchIn(low) ||
                    "overloaded" in low || "high demand" in low || "resource_exhausted" in low ->
                    "AI servers are busy right now. Please wait a moment and tap Retry."
                else -> {
                    val tag = e::class.simpleName?.takeIf { it.isNotBlank() } ?: "Error"
                    "Unable to create video right now ($tag). Please tap Retry."
                }
            }
        }
    }
}

private data class CachedSceneAsset(
    val imageFile: File?,
    val videoFile: File?,
    val videoRotationDegrees: Int,
    val audio: SynthesizedAudioClip,
)

private data class CachedRenderSession(
    val title: String,
    val scenes: List<EditableScene>,
    val language: String,
    val aspectRatio: String,
    val style: VideoStyle,
    val editingBlueprint: EditingBlueprint?,
    val sceneAssets: List<CachedSceneAsset>,
    val bgmPcmBytes: ByteArray?,
    val sfxPcmMap: Map<String, com.example.ai.DecodedSfxClip>,
    val videoJobId: String,
)
