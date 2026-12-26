package com.example.ai

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.example.diagnostics.BideoDiagnostics
import com.example.data.VoiceEmotion
import com.example.data.VoiceEngineMode
import com.example.data.VoicePersona
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private const val TAG = "VoiceoverSynthesizer"
// gemini-3.1-flash-tts-preview was retired on Dec 18, 2026; prefer Gemini 3.8 Flash TTS with graceful failover.
internal val TTS_MODEL_CANDIDATES = listOf(
    "gemini-3.8-flash-tts",
    "gemini-3.8-flash-lite-tts",
    "gemini-3.1-flash-tts-preview",
)
private const val SINGLE_TAKE_TIMEOUT_MS = 52_000L
private const val SCENE_TTS_TIMEOUT_MS = 30_000L
private const val GEMINI_DEFAULT_PCM_RATE = 24_000
private const val MAX_SINGLE_TAKE_WORDS = 130

private val PCM_RATE_REGEX = Regex("rate=(\\d+)", RegexOption.IGNORE_CASE)
private val TRANSIENT_HTTP_REGEX = Regex("\\b(?:429|500|502|503|504)\\b")

data class SynthesizedAudioClip(
    val pcmBytes: ByteArray?,
    val sampleRate: Int,
    val channelCount: Int,
    val durationMs: Long,
)

/**
 * Cinema-grade ElevenLabs-class voice actor synthesis engine (ZERO ElevenLabs key, ZERO robotic TTS):
 * 1. Tier 1 (Open-Source GitHub ElevenLabs Competitors): Streams studio narration from GitHub
 *    `resemble-ai/chatterbox` (Chatterbox Multilingual 500M) and `hexgrad/kokoro` (Kokoro-82M)
 *    in ONE continuous performance, sliced cleanly at natural breath/pause valleys with
 *    close-mic studio condenser EQ mastering.
 * 2. Tier 2 (Built-in Single-Take Expressive Studio Actor Backup): Records the script in ONE
 *    continuous emotional performance via `gemini-3.1-flash-tts-preview` if public GPU Spaces
 *    are temporarily sleeping or busy.
 *
 * Never falls back to robotic Android `TextToSpeech` or flat newsreader TTS engines.
 */
class VoiceoverSynthesizer(private val context: Context) {

    @Volatile
    private var activePreviewTrack: AudioTrack? = null

    private val openSourceTtsClient = OpenSourceStudioTtsClient(context.applicationContext.cacheDir)
    /** On-device Supertonic 3 studio voice: unlimited, offline, already inside the installed APK. */
    val offlineVoice = OfflineSupertonicTtsEngine(context.applicationContext)
    val offlineVoicePackState: kotlinx.coroutines.flow.StateFlow<OfflineVoicePackState>
        get() = offlineVoice.packState
    private val previewCache = mutableMapOf<String, SynthesizedAudioClip>()
    private val previewDiskDir: File
        get() = File(context.applicationContext.filesDir, "voice_previews").apply { mkdirs() }
    private val neuralModelCache = mutableMapOf<String, GenerativeModel>()
    @Volatile
    private var lastTtsError: Exception? = null
    @Volatile
    private var preferredTtsModelIndex: Int = 0

    suspend fun synthesizeScenes(
        narrations: List<String>,
        language: String,
        workDir: File,
        speechRate: Float = 1.0f,
        persona: VoicePersona = VoicePersona.STORYTELLER,
        genre: String? = null,
        engineMode: VoiceEngineMode = VoiceEngineMode.OPEN_SOURCE,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): List<SynthesizedAudioClip> = withContext(Dispatchers.IO) {
        if (narrations.isEmpty()) return@withContext emptyList()
        lastTtsError = null
        val clampedRate = speechRate.coerceIn(0.75f, 1.35f)
        val cleanedScenes = narrations.map {
            normalizeScriptPunctuationForActing(sanitizeSpokenNarration(it).ifBlank { it.trim() })
        }
        val totalWords = cleanedScenes.sumOf { countWords(it) }

        val effectiveAudioLanguage = if (language.equals("Hinglish", ignoreCase = true)) {
            "Hindi"
        } else {
            language
        }

        suspend fun tryOpenSourceLocked(timeoutMs: Long): List<SynthesizedAudioClip>? {
            val osClips = withTimeoutOrNull(timeoutMs) {
                openSourceTtsClient.synthesizeScenesWithLockedSpace(
                    sceneTexts = cleanedScenes,
                    language = effectiveAudioLanguage,
                    persona = persona,
                    speechRate = clampedRate,
                    genre = genre,
                    emotion = emotion,
                )
            }
            return osClips?.takeIf { it.size == cleanedScenes.size }
        }

        suspend fun tryStudioProContinuous(): List<SynthesizedAudioClip>? {
            // 1. Single continuous emotional take (preferred for cohesive storytelling arcs & breathing)
            if (cleanedScenes.size > 1 && totalWords <= MAX_SINGLE_TAKE_WORDS) {
                val singleTake = synthesizeContinuousBatch(
                    sceneTexts = cleanedScenes,
                    language = effectiveAudioLanguage,
                    persona = persona,
                    speechRate = clampedRate,
                    genre = genre,
                    emotion = emotion,
                )
                if (singleTake != null && singleTake.size == cleanedScenes.size) {
                    Log.i(TAG, "Synthesized all ${singleTake.size} scenes in 1 continuous Studio Pro actor take (${persona.genderLabel}/${persona.geminiVoiceName}, ${emotion.apiValue})")
                    return singleTake
                }
            }

            // 2. Cohesive 2-half studio recording LOCKED to the exact same TTS model & voice across both halves
            if (cleanedScenes.size >= 4) {
                val mid = cleanedScenes.size / 2
                val firstTake = synthesizeContinuousBatchWithModel(
                    sceneTexts = cleanedScenes.subList(0, mid),
                    language = effectiveAudioLanguage,
                    persona = persona,
                    speechRate = clampedRate,
                    genre = genre,
                    emotion = emotion,
                    lockedModelName = null,
                )
                if (firstTake != null && firstTake.clips.size == mid) {
                    delay(380L)
                    val secondTake = synthesizeContinuousBatchWithModel(
                        sceneTexts = cleanedScenes.subList(mid, cleanedScenes.size),
                        language = effectiveAudioLanguage,
                        persona = persona,
                        speechRate = clampedRate,
                        genre = genre,
                        emotion = emotion,
                        lockedModelName = firstTake.modelName,
                    )
                    if (secondTake != null && secondTake.clips.size == cleanedScenes.size - mid) {
                        val matchedSecond = matchBatchLoudness(firstTake.clips, secondTake.clips)
                        Log.i(TAG, "Synthesized all ${cleanedScenes.size} scenes in 2 loudness-matched takes locked to ${firstTake.modelName} (${persona.geminiVoiceName})")
                        return firstTake.clips + matchedSecond
                    }
                }
            }
            return null
        }

        if (engineMode == VoiceEngineMode.OPEN_SOURCE) {
            if (offlineVoice.isInstalled() || offlineVoice.isBundled()) {
                val localClips = offlineVoice.synthesizeScenes(
                    sceneTexts = cleanedScenes,
                    language = effectiveAudioLanguage,
                    persona = persona,
                    speechRate = clampedRate,
                    emotion = emotion,
                )
                if (localClips != null && localClips.size == cleanedScenes.size) {
                    Log.i(TAG, "Synthesized ${localClips.size} scenes on-device with Supertonic 3 (${persona.genderLabel}/${persona.apiValue})")
                    return@withContext localClips
                }
                Log.w(TAG, "On-device voice returned null; falling back to Open-Source Spaces")
                BideoDiagnostics.record(
                    "Voiceover",
                    "On-device voice failed; trying Open-Source Spaces",
                    "persona=${persona.apiValue} gender=${persona.genderLabel}",
                )
            }
            tryOpenSourceLocked(55_000L)?.let { osClips ->
                Log.i(TAG, "Synthesized ${osClips.size} scenes via Open-Source locked Space (${persona.genderLabel}/${persona.apiValue})")
                return@withContext osClips
            }
            Log.w(TAG, "Open-source Spaces busy/cold; falling back to Cloud Backup (${persona.genderLabel}/${persona.geminiVoiceName})")
            BideoDiagnostics.record(
                "Voiceover",
                "Open-source Spaces unavailable; using Cloud Backup",
                "persona=${persona.apiValue} gender=${persona.genderLabel}",
            )
            tryStudioProContinuous()?.let { return@withContext it }
        } else {
            tryStudioProContinuous()?.let { return@withContext it }
            Log.i(TAG, "Cloud Backup single-take unavailable; trying Open-Source backup (${persona.genderLabel})")
            tryOpenSourceLocked(38_000L)?.let { osClips ->
                Log.i(TAG, "Synthesized ${osClips.size} scenes via Open-Source backup (${persona.apiValue})")
                return@withContext osClips
            }
        }

        // Final sequential per-scene Studio Pro actor recovery LOCKED to ONE single model for all scenes
        // so two different TTS models/voices are never spliced inside the same video.
        val orderedModels = orderedTtsModelNames()
        for (modelName in orderedModels) {
            val perSceneClips = mutableListOf<SynthesizedAudioClip>()
            var modelSucceededAll = true
            for (idx in cleanedScenes.indices) {
                currentCoroutineContext().ensureActive()
                if (idx > 0) delay(520L)
                val result = synthesizeExpressiveActorClipWithModel(
                    transcript = cleanedScenes[idx],
                    language = effectiveAudioLanguage,
                    persona = persona,
                    speechRate = clampedRate,
                    genre = genre,
                    emotion = emotion,
                    sceneIndex = idx,
                    totalScenes = cleanedScenes.size,
                    timeoutMs = SCENE_TTS_TIMEOUT_MS,
                    maxAttempts = 3,
                    isContinuousScript = false,
                    lockedModelName = modelName,
                )
                if (result == null) {
                    modelSucceededAll = false
                    break
                }
                perSceneClips.add(result.clip)
            }
            if (modelSucceededAll && perSceneClips.size == cleanedScenes.size) {
                Log.i(TAG, "Synthesized ${perSceneClips.size} scenes locked to $modelName (${persona.genderLabel}/${persona.geminiVoiceName})")
                return@withContext perSceneClips
            }
        }
        throw buildVoiceoverFailureException(lastTtsError)
    }

    private fun buildVoiceoverFailureException(lastErr: Exception?): IllegalStateException {
        val msg = lastErr?.message.orEmpty()
        val low = msg.lowercase()
        val wrapped = if ("app check" in low || "403" in low || "401" in low || "permission_denied" in low || "unauthenticated" in low) {
            IllegalStateException("App Check verification failed for voiceover: $msg", lastErr)
        } else {
            IllegalStateException(
                "Studio voiceover is temporarily busy. Please check your internet connection and try again.",
                lastErr,
            )
        }
        BideoDiagnostics.recordError("Voiceover", lastErr ?: wrapped, "All TTS models failed")
        return wrapped
    }

    internal fun normalizedPreviewKey(
        persona: VoicePersona,
        language: String,
        engineMode: VoiceEngineMode,
    ): String {
        val langKey = if (language.equals("Hindi", ignoreCase = true) ||
            language.equals("Hinglish", ignoreCase = true)
        ) {
            "hi"
        } else {
            "en"
        }
        return "v11_${engineMode.apiValue}_${persona.apiValue}_$langKey"
    }

    private fun previewDiskFile(cacheKey: String): File = File(previewDiskDir, "$cacheKey.bvo")

    private fun loadPreviewFromDisk(cacheKey: String): SynthesizedAudioClip? {
        val file = previewDiskFile(cacheKey)
        if (!file.exists() || file.length() <= 12L) return null
        return runCatching {
            val bytes = file.readBytes()
            val header = ByteBuffer.wrap(bytes, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
            val sampleRate = header.getInt(0).coerceIn(8_000, 48_000)
            val durationMs = header.getLong(4).coerceIn(800L, 20_000L)
            val pcm = bytes.copyOfRange(12, bytes.size)
            if (pcm.size < 512) return@runCatching null
            SynthesizedAudioClip(
                pcmBytes = pcm,
                sampleRate = sampleRate,
                channelCount = 1,
                durationMs = durationMs,
            )
        }.getOrNull()
    }

    private fun savePreviewToDisk(cacheKey: String, clip: SynthesizedAudioClip) {
        val pcm = clip.pcmBytes ?: return
        if (pcm.size < 512) return
        runCatching {
            val dir = previewDiskDir
            val tmp = File(dir, "$cacheKey.tmp")
            val dst = previewDiskFile(cacheKey)
            val buf = ByteBuffer.allocate(12 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(clip.sampleRate)
            buf.putLong(clip.durationMs)
            buf.put(pcm)
            tmp.writeBytes(buf.array())
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
            // Keep at most 30 cached voice preview samples on disk
            val saved = dir.listFiles { f -> f.isFile && f.name.endsWith(".bvo") }
                ?.sortedByDescending { it.lastModified() }
                ?: return@runCatching
            saved.drop(30).forEach { it.delete() }
        }
    }

    fun hasCachedPreview(
        persona: VoicePersona,
        language: String,
        engineMode: VoiceEngineMode = VoiceEngineMode.OPEN_SOURCE,
    ): Boolean {
        val key = normalizedPreviewKey(persona, language, engineMode)
        if (previewCache.containsKey(key)) return true
        val file = previewDiskFile(key)
        return file.exists() && file.length() > 524L
    }

    fun getCachedReadyPersonas(
        language: String,
        engineMode: VoiceEngineMode = VoiceEngineMode.OPEN_SOURCE,
    ): Set<VoicePersona> = VoicePersona.entries
        .filter { hasCachedPreview(it, language, engineMode) }
        .toSet()

    /**
     * Synthesizes (or retrieves immediately from RAM / permanent disk cache) a reusable studio
     * voice preview matching the selected [engineMode], [persona], and [language].
     * Hindi and Hinglish share the exact same Devanagari preview sample so switching between them
     * replays instantaneously with zero extra download.
     */
    suspend fun synthesizeVoicePreview(
        persona: VoicePersona,
        language: String,
        speechRate: Float = 1.0f,
        engineMode: VoiceEngineMode = VoiceEngineMode.OPEN_SOURCE,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): SynthesizedAudioClip? = withContext(Dispatchers.IO) {
        val cacheKey = normalizedPreviewKey(persona, language, engineMode)
        previewCache[cacheKey]?.let { return@withContext it }
        loadPreviewFromDisk(cacheKey)?.let { diskClip ->
            previewCache[cacheKey] = diskClip
            return@withContext diskClip
        }

        val effectiveAudioLanguage = if (language.equals("Hinglish", ignoreCase = true)) {
            "Hindi"
        } else {
            language
        }
        val line = normalizeScriptPunctuationForActing(persona.spokenPreviewLine(language))

        // Generate a clean canonical preview (normal pace, natural auto mood) so once cached on
        // disk, tapping Play is always instant even if the user adjusts mood or pace chips later.
        suspend fun tryStudioPreview(): SynthesizedAudioClip? = synthesizeExpressiveActorClip(
            transcript = line,
            language = effectiveAudioLanguage,
            persona = persona,
            speechRate = 1.0f,
            genre = "motivational",
            emotion = VoiceEmotion.AUTO,
            sceneIndex = 0,
            totalScenes = 1,
            timeoutMs = SCENE_TTS_TIMEOUT_MS,
            maxAttempts = 3,
            isContinuousScript = false,
        )

        suspend fun tryOnDeviceVoicePreview(): SynthesizedAudioClip? {
            if (!offlineVoice.ensureInstalled()) return null
            return offlineVoice.synthesizeLine(
                text = line,
                language = effectiveAudioLanguage,
                persona = persona,
                speechRate = 1.0f,
                maxDurationMs = 15_000L,
                emotion = VoiceEmotion.AUTO,
            )
        }

        suspend fun tryOpenSourcePreview(): SynthesizedAudioClip? = withTimeoutOrNull(24_000L) {
            openSourceTtsClient.synthesizePerformance(
                text = line,
                language = effectiveAudioLanguage,
                persona = persona,
                speechRate = 1.0f,
                genre = "motivational",
                maxDurationMs = 15_000L,
                emotion = VoiceEmotion.AUTO,
            )
        }

        var fromPrimaryEngine = false
        val previewClip = if (engineMode == VoiceEngineMode.OPEN_SOURCE) {
            val localClip = tryOnDeviceVoicePreview()
            if (localClip != null) {
                fromPrimaryEngine = true
                localClip
            } else {
                val osClip = tryOpenSourcePreview()
                if (osClip != null) {
                    fromPrimaryEngine = true
                    osClip
                } else {
                    tryStudioPreview()
                }
            }
        } else {
            val cloudClip = tryStudioPreview()
            if (cloudClip != null) {
                fromPrimaryEngine = true
                cloudClip
            } else {
                tryOnDeviceVoicePreview() ?: tryOpenSourcePreview()
            }
        }
        if (previewClip != null) {
            previewCache[cacheKey] = previewClip
            // Only persist to the permanent disk key when produced by the requested primary engine,
            // so a temporary fallback never permanently overwrites the real Open-Source sample.
            if (fromPrimaryEngine) {
                savePreviewToDisk(cacheKey, previewClip)
            }
        }
        previewClip
    }

    /**
     * Plays a synthesized PCM clip directly through Android AudioTrack for instant voice previewing.
     */
    suspend fun playPreviewClip(clip: SynthesizedAudioClip) = withContext(Dispatchers.IO) {
        val pcm = clip.pcmBytes ?: return@withContext
        if (pcm.isEmpty()) return@withContext

        stopPreview()
        val channelMask = if (clip.channelCount >= 2) {
            AudioFormat.CHANNEL_OUT_STEREO
        } else {
            AudioFormat.CHANNEL_OUT_MONO
        }
        val minBuf = AudioTrack.getMinBufferSize(
            clip.sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(clip.sampleRate)
                    .setChannelMask(channelMask)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, pcm.size))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        activePreviewTrack = track
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            val sleepMs = clip.durationMs.coerceIn(800L, 8_000L) + 120L
            val started = System.currentTimeMillis()
            while (System.currentTimeMillis() - started < sleepMs) {
                currentCoroutineContext().ensureActive()
                if (activePreviewTrack !== track) break
                Thread.sleep(60L)
            }
        } finally {
            runCatching {
                if (activePreviewTrack === track) {
                    activePreviewTrack = null
                }
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
                track.release()
            }
        }
    }

    fun stopPreview() {
        val current = activePreviewTrack
        activePreviewTrack = null
        if (current != null) {
            runCatching {
                if (current.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    current.stop()
                }
                current.release()
            }
        }
    }

    /**
     * Records a contiguous group of scenes as ONE expressive voice-actor studio take, then
     * slices the mastered 44.1kHz PCM cleanly at natural breath/pause valleys between sentences.
     */
    private data class SynthesizedClipWithModel(
        val clip: SynthesizedAudioClip,
        val modelName: String,
    )

    private data class SynthesizedBatchWithModel(
        val clips: List<SynthesizedAudioClip>,
        val modelName: String,
    )

    private fun orderedTtsModelNames(): List<String> = buildList {
        val start = preferredTtsModelIndex.coerceIn(0, TTS_MODEL_CANDIDATES.lastIndex)
        add(TTS_MODEL_CANDIDATES[start])
        for (i in TTS_MODEL_CANDIDATES.indices) {
            if (i != start) add(TTS_MODEL_CANDIDATES[i])
        }
    }

    private suspend fun synthesizeContinuousBatch(
        sceneTexts: List<String>,
        language: String,
        persona: VoicePersona,
        speechRate: Float,
        genre: String?,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): List<SynthesizedAudioClip>? =
        synthesizeContinuousBatchWithModel(
            sceneTexts = sceneTexts,
            language = language,
            persona = persona,
            speechRate = speechRate,
            genre = genre,
            emotion = emotion,
            lockedModelName = null,
        )?.clips

    private suspend fun synthesizeContinuousBatchWithModel(
        sceneTexts: List<String>,
        language: String,
        persona: VoicePersona,
        speechRate: Float,
        genre: String?,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
        lockedModelName: String? = null,
    ): SynthesizedBatchWithModel? {
        if (sceneTexts.isEmpty()) return SynthesizedBatchWithModel(emptyList(), lockedModelName ?: TTS_MODEL_CANDIDATES.first())
        if (sceneTexts.size == 1) {
            val one = synthesizeExpressiveActorClipWithModel(
                transcript = sceneTexts[0],
                language = language,
                persona = persona,
                speechRate = speechRate,
                genre = genre,
                emotion = emotion,
                sceneIndex = 0,
                totalScenes = 1,
                timeoutMs = SCENE_TTS_TIMEOUT_MS,
                maxAttempts = 3,
                isContinuousScript = false,
                lockedModelName = lockedModelName,
            ) ?: return null
            return SynthesizedBatchWithModel(listOf(one.clip), one.modelName)
        }

        // Join beats with clean sentence punctuation + blank line so the voice actor naturally
        // inserts a brief cinematic breath pause between scenes without reading any markers aloud.
        val combinedScript = sceneTexts.joinToString("\n\n") { line ->
            val t = line.trim()
            if (t.endsWith(".") || t.endsWith("!") || t.endsWith("?") || t.endsWith("।")) t else "$t."
        }

        val fullTakeResult = synthesizeExpressiveActorClipWithModel(
            transcript = combinedScript,
            language = language,
            persona = persona,
            speechRate = speechRate,
            genre = genre,
            emotion = emotion,
            sceneIndex = 0,
            totalScenes = sceneTexts.size,
            timeoutMs = SINGLE_TAKE_TIMEOUT_MS,
            maxAttempts = 3,
            isContinuousScript = true,
            lockedModelName = lockedModelName,
        ) ?: return null

        val fullTake = fullTakeResult.clip
        val fullPcm = fullTake.pcmBytes ?: return null
        val minExpectedMs = (sceneTexts.size * 850L).coerceAtMost(8_000L)
        if (fullTake.durationMs < minExpectedMs) {
            Log.w(TAG, "Single-take audio unexpectedly short (${fullTake.durationMs}ms for ${sceneTexts.size} scenes)")
            return null
        }

        val sliced = splitContinuousPerformanceAtBreathValleys(
            fullPcm = fullPcm,
            sampleRate = fullTake.sampleRate,
            sceneTexts = sceneTexts,
        )
        return SynthesizedBatchWithModel(sliced, fullTakeResult.modelName)
    }

    @OptIn(PublicPreviewAPI::class)
    private fun getLockedNeuralTtsModel(
        modelName: String,
        persona: VoicePersona,
    ): GenerativeModel {
        // Use a steadier expressive temperature (0.7f) so speaker identity and gender timbre
        // stay locked tightly to SpeechConfig.voice while preserving natural human emotion.
        val cacheKey = "$modelName|${persona.geminiVoiceName}|locked_v5"
        return synchronized(neuralModelCache) {
            neuralModelCache.getOrPut(cacheKey) {
                Firebase.ai.generativeModel(
                    modelName = modelName,
                    generationConfig = generationConfig {
                        responseModalities = listOf(ResponseModality.AUDIO)
                        temperature = 0.7f
                        speechConfig = SpeechConfig(
                            voice = Voice(persona.geminiVoiceName),
                        )
                    },
                )
            }
        }
    }

    private fun isModelUnavailableOrDeprecated(e: Exception): Boolean {
        val msg = e.message.orEmpty().lowercase()
        return "404" in msg ||
            "not found" in msg ||
            "deprecated" in msg ||
            "retired" in msg ||
            "shut down" in msg ||
            "no longer available" in msg ||
            "does not exist" in msg ||
            "unsupported model" in msg ||
            "unknown model" in msg
    }

    private suspend fun synthesizeExpressiveActorClip(
        transcript: String,
        language: String,
        persona: VoicePersona,
        speechRate: Float,
        genre: String?,
        sceneIndex: Int,
        totalScenes: Int,
        timeoutMs: Long,
        maxAttempts: Int,
        isContinuousScript: Boolean,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): SynthesizedAudioClip? =
        synthesizeExpressiveActorClipWithModel(
            transcript = transcript,
            language = language,
            persona = persona,
            speechRate = speechRate,
            genre = genre,
            sceneIndex = sceneIndex,
            totalScenes = totalScenes,
            timeoutMs = timeoutMs,
            maxAttempts = maxAttempts,
            isContinuousScript = isContinuousScript,
            emotion = emotion,
            lockedModelName = null,
        )?.clip

    private suspend fun synthesizeExpressiveActorClipWithModel(
        transcript: String,
        language: String,
        persona: VoicePersona,
        speechRate: Float,
        genre: String?,
        sceneIndex: Int,
        totalScenes: Int,
        timeoutMs: Long,
        maxAttempts: Int,
        isContinuousScript: Boolean,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
        lockedModelName: String? = null,
    ): SynthesizedClipWithModel? {
        val cleaned = if (isContinuousScript) {
            transcript.trim()
        } else {
            sanitizeSpokenNarration(transcript)
        }
        if (cleaned.isBlank()) return null

        val wordCount = countWords(cleaned).coerceAtLeast(1)
        val maxReasonableDurationMs = if (isContinuousScript) {
            ((wordCount * 820L) + 6_500L).coerceIn(10_000L, 65_000L)
        } else {
            ((wordCount * 880L) + 3_200L).coerceIn(5_000L, 20_000L)
        }

        // If lockedModelName is provided (e.g. 2nd half of a long script or per-scene recovery),
        // stay strictly on that exact model so voice timbre never switches mid-video.
        val candidateModels = if (lockedModelName != null) {
            listOf(lockedModelName)
        } else {
            orderedTtsModelNames()
        }

        for (modelName in candidateModels) {
            val modelIdx = TTS_MODEL_CANDIDATES.indexOf(modelName).coerceAtLeast(0)
            val model = getLockedNeuralTtsModel(modelName = modelName, persona = persona)
            var forcePlainTranscript = false
            var shouldSwitchModel = false

            for (attempt in 1..maxAttempts) {
                currentCoroutineContext().ensureActive()
                if (attempt > 1) {
                    delay(attempt * 800L)
                }
                try {
                    val prompt = if (forcePlainTranscript) {
                        cleaned
                    } else {
                        buildDirectorTtsPrompt(
                            transcript = cleaned,
                            language = language,
                            persona = persona,
                            speechRate = speechRate,
                            genre = genre,
                            sceneIndex = sceneIndex,
                            totalScenes = totalScenes,
                            isContinuousScript = isContinuousScript,
                            emotion = emotion,
                        )
                    }

                    val response = withTimeout(timeoutMs) {
                        model.generateContent(prompt)
                    }
                    val audioBytesStream = ByteArrayOutputStream()
                    var detectedMime = "audio/L16;codec=pcm;rate=$GEMINI_DEFAULT_PCM_RATE"

                    for (candidate in response.candidates) {
                        for (part in candidate.content.parts) {
                            if (part is InlineDataPart && part.inlineData.isNotEmpty()) {
                                detectedMime = part.mimeType
                                audioBytesStream.write(part.inlineData)
                            }
                        }
                    }

                    val rawAudio = audioBytesStream.toByteArray()
                    if (rawAudio.size > 256) {
                        val clip = decodeAndMasterNeuralAudio(
                            rawBytes = rawAudio,
                            mimeType = detectedMime,
                            maxDurationMs = if (isContinuousScript) 65_000L else 20_000L,
                        )
                        if (clip != null) {
                            if (!forcePlainTranscript && clip.durationMs > maxReasonableDurationMs) {
                                Log.w(
                                    TAG,
                                    "Audio (${clip.durationMs}ms) exceeded expected ceiling (${maxReasonableDurationMs}ms) on $modelName; retrying clean transcript",
                                )
                                forcePlainTranscript = true
                                continue
                            }
                            preferredTtsModelIndex = modelIdx
                            return SynthesizedClipWithModel(clip, modelName)
                        }
                    }
                } catch (e: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    lastTtsError = e
                    Log.w(TAG, "$modelName attempt $attempt/$maxAttempts timed out", e)
                    BideoDiagnostics.record("Voiceover", "$modelName timed out", "attempt $attempt/$maxAttempts")
                    shouldSwitchModel = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastTtsError = e
                    val msg = e.message.orEmpty()
                    val low = msg.lowercase()
                    Log.w(TAG, "$modelName attempt $attempt/$maxAttempts failed: $msg")
                    BideoDiagnostics.recordError("Voiceover", e, modelName)
                    val isAuthOrAppCheck = "app check" in low ||
                        Regex("\\b(?:401|403)\\b").containsMatchIn(low) ||
                        "permission_denied" in low ||
                        "unauthenticated" in low
                    if (isAuthOrAppCheck) {
                        return null
                    }
                    if (isModelUnavailableOrDeprecated(e)) {
                        shouldSwitchModel = true
                        break
                    }
                    val retryable = isRetryableTtsError(e)
                    // Keep director acting notes through retry #2 so transient 503/429 spikes never
                    // degrade cinema acting to flat plain reading; only fall back on the final attempt.
                    if (!forcePlainTranscript && attempt >= maxAttempts - 1) {
                        forcePlainTranscript = true
                        continue
                    }
                    if (!retryable) {
                        shouldSwitchModel = true
                        break
                    }
                }
            }
            if (shouldSwitchModel && modelName != candidateModels.last()) {
                Log.i(TAG, "Model $modelName unavailable/exhausted; failing over to next Gemini TTS model")
            }
        }
        return null
    }

    private fun isRetryableTtsError(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        val msg = e.message.orEmpty().lowercase()
        if ("app check" in msg || "403" in msg) return false
        if (e is ServerException) {
            return TRANSIENT_HTTP_REGEX.containsMatchIn(msg) ||
                "unavailable" in msg ||
                "overloaded" in msg ||
                "quota" in msg ||
                "resource" in msg ||
                "rate" in msg
        }
        return "timeout" in msg || "unavailable" in msg || "429" in msg || "503" in msg
    }

    internal fun decodeAndMasterNeuralAudio(
        rawBytes: ByteArray,
        mimeType: String,
        maxDurationMs: Long = 20_000L,
    ): SynthesizedAudioClip? {
        if (rawBytes.size > 44 &&
            rawBytes[0] == 'R'.code.toByte() &&
            rawBytes[1] == 'I'.code.toByte() &&
            rawBytes[2] == 'F'.code.toByte() &&
            rawBytes[3] == 'F'.code.toByte()
        ) {
            val decodedWav = ProSfxEngine.decodeWavToMono24kPcm(
                wavBytes = rawBytes,
                targetSampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                maxDurationSec = 68.0f,
            )
            if (decodedWav != null && decodedWav.size >= 512) {
                return finalizeMasteredClip(decodedWav, StudioAudioMixer.MASTER_SAMPLE_RATE, maxDurationMs)
            }
            return parseWavBytes(rawBytes)?.let { wav ->
                val resampled = StudioAudioMixer.resampleToMono16Bit(
                    pcmBytes = wav.pcmBytes ?: return@let null,
                    srcSampleRate = wav.sampleRate,
                    srcChannels = wav.channelCount,
                    targetRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                )
                finalizeMasteredClip(resampled, StudioAudioMixer.MASTER_SAMPLE_RATE, maxDurationMs)
            }
        }

        val parsedRate = PCM_RATE_REGEX.find(mimeType)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.coerceIn(8_000, 48_000)
            ?: GEMINI_DEFAULT_PCM_RATE

        val evenLen = rawBytes.size and 1.inv()
        if (evenLen < 512) return null
        val aligned = if (evenLen == rawBytes.size) rawBytes else rawBytes.copyOf(evenLen)

        val resampled = StudioAudioMixer.resampleToMono16Bit(
            pcmBytes = aligned,
            srcSampleRate = parsedRate,
            srcChannels = 1,
            targetRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
        )
        return finalizeMasteredClip(resampled, StudioAudioMixer.MASTER_SAMPLE_RATE, maxDurationMs)
    }

    private fun finalizeMasteredClip(
        monoPcm: ByteArray,
        sampleRate: Int,
        maxDurationMs: Long = 20_000L,
    ): SynthesizedAudioClip? {
        if (monoPcm.isEmpty()) return null
        val trimmed = StudioAudioMixer.trimEdgeSilence(monoPcm, sampleRate)
        val mastered = StudioAudioMixer.masterVoicePcm(trimmed, sampleRate)
        val bytesPerSec = sampleRate * 2
        val durationMs = ((mastered.size.toLong() * 1000L) / bytesPerSec.coerceAtLeast(1))
            .coerceIn(1_100L, maxDurationMs)
        return SynthesizedAudioClip(
            pcmBytes = mastered,
            sampleRate = sampleRate,
            channelCount = 1,
            durationMs = durationMs,
        )
    }

    private fun parseWavBytes(bytes: ByteArray): SynthesizedAudioClip? {
        return runCatching {
            if (bytes.size < 44) return@runCatching null
            val header = String(bytes, 0, 4, Charsets.US_ASCII)
            if (header != "RIFF") return@runCatching null

            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var offset = 12
            var sampleRate = 24_000
            var channels = 1
            var bitsPerSample = 16
            var pcmData: ByteArray? = null

            while (offset + 8 <= bytes.size) {
                val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
                val chunkSize = buf.getInt(offset + 4)
                val dataStart = offset + 8
                if (chunkSize < 0 || dataStart + chunkSize > bytes.size) break

                when (chunkId) {
                    "fmt " -> {
                        if (chunkSize >= 16) {
                            channels = buf.getShort(dataStart + 2).toInt().coerceIn(1, 2)
                            sampleRate = buf.getInt(dataStart + 4).coerceIn(8_000, 48_000)
                            bitsPerSample = buf.getShort(dataStart + 14).toInt()
                        }
                    }

                    "data" -> {
                        pcmData = bytes.copyOfRange(dataStart, dataStart + chunkSize)
                        break
                    }
                }
                offset = dataStart + chunkSize + (chunkSize % 2)
            }

            if (pcmData == null || pcmData.isEmpty() || bitsPerSample != 16) {
                return@runCatching null
            }

            val bytesPerSec = sampleRate * channels * 2
            val durationMs = ((pcmData.size.toLong() * 1000L) / bytesPerSec.coerceAtLeast(1))
                .coerceIn(1_100L, 65_000L)

            SynthesizedAudioClip(
                pcmBytes = pcmData,
                sampleRate = sampleRate,
                channelCount = channels,
                durationMs = durationMs,
            )
        }.onFailure { Log.w(TAG, "WAV parse failed: ${it.message}") }
            .getOrNull()
    }

    companion object {
        private val MARKDOWN_TOKENS_REGEX = Regex("""[*_`#]+""")
        private val SQUARE_BRACKETS_REGEX = Regex("""\[[^\]]*]""")
        private val STAGE_PARENS_REGEX = Regex(
            """\([^)]*(?:pause|music|sound|sfx|whisper|slow|fast|tone|beat|voice|cue|camera|cut|zoom|fade|visual|dramatic|soft|loud)[^)]*\)""",
            RegexOption.IGNORE_CASE,
        )
        private val LEADING_LABEL_REGEX = Regex(
            """^(?:scene\s*\d+|shot\s*\d+|narrator|voiceover|vo|speaker|script|prompt|visual|caption)\s*[:\-–—]\s*""",
            RegexOption.IGNORE_CASE,
        )

        private fun countWords(text: String): Int =
            text.trim().split(Regex("\\s+")).count { it.isNotBlank() }

        /**
         * Slices a single continuous mastered voice-actor performance cleanly onto [sceneTexts]
         * using Global Dynamic Programming (Viterbi) over wide inter-scene silence valleys:
         * 1. Computes 10ms RMS envelope + adaptive silence floor to distinguish true inter-scene
         *    pauses (100ms–450ms+) from short mid-word stop-consonant dips (10–40ms).
         * 2. Uses shared Devanagari Hindi + English phonetic duration weights so every scene
         *    gets an accurate expected duration proportion.
         * 3. Jointly optimizes all N-1 scene boundaries globally so a slower/faster opening scene
         *    never drifts later scenes' captions out of sync, placing cuts ~40ms before the next
         *    scene's vocal onset so Word 1 starts immediately after each visual cut.
         */
        internal fun splitContinuousPerformanceAtBreathValleys(
            fullPcm: ByteArray,
            sampleRate: Int,
            sceneTexts: List<String>,
        ): List<SynthesizedAudioClip> {
            val nScenes = sceneTexts.size
            if (nScenes <= 0) return emptyList()
            val totalSamples = fullPcm.size / 2
            if (totalSamples <= 0) return emptyList()
            if (nScenes == 1) {
                val durMs = ((totalSamples.toLong() * 1000L) / sampleRate.coerceAtLeast(1))
                    .coerceIn(1_100L, 20_000L)
                return listOf(SynthesizedAudioClip(fullPcm, sampleRate, 1, durMs))
            }

            // 1. Build 10ms RMS energy envelope & adaptive silence floor
            val windowSamples = max(64, sampleRate / 100) // 10ms frames
            val numFrames = max(1, totalSamples / windowSamples)
            val frameRms = FloatArray(numFrames)
            val inBuf = ByteBuffer.wrap(fullPcm).order(ByteOrder.LITTLE_ENDIAN)
            var peakRms = 0.0001f
            for (f in 0 until numFrames) {
                val startS = f * windowSamples
                val endS = min(totalSamples, startS + windowSamples)
                var sumSq = 0.0
                for (s in startS until endS) {
                    val v = inBuf.getShort(s * 2) / 32768f
                    sumSq += (v * v).toDouble()
                }
                val rms = sqrt(sumSq / max(1, endS - startS)).toFloat()
                frameRms[f] = rms
                if (rms > peakRms) peakRms = rms
            }

            val sortedRms = frameRms.copyOf().also { it.sort() }
            val noiseFloor = sortedRms[(numFrames * 0.15f).toInt().coerceIn(0, numFrames - 1)]
                .coerceAtMost(peakRms * 0.15f)
            val silenceThreshold = max(peakRms * 0.065f, noiseFloor * 2.2f)
            val isSilent = BooleanArray(numFrames) { f -> frameRms[f] <= silenceThreshold }

            // 2. Score every 10ms frame by silence valley width + proximity to ~40ms before next onset
            val cutNodeCost = FloatArray(numFrames) { f ->
                val e0 = frameRms[max(0, f - 1)]
                val e1 = frameRms[f]
                val e2 = frameRms[min(numFrames - 1, f + 1)]
                ((e0 + e1 + e2) / 3f) / peakRms
            }

            var idx = 0
            while (idx < numFrames) {
                if (!isSilent[idx]) {
                    idx++
                    continue
                }
                val runStart = idx
                while (idx < numFrames && isSilent[idx]) idx++
                val runEnd = idx
                val width = runEnd - runStart // in 10ms frames

                // Ignore tiny <=40ms mid-word stop-consonant closures; strongly reward >=100ms pauses
                val widthReward = when {
                    width >= 20 -> 0.72f
                    width >= 12 -> 0.56f + ((width - 12) / 8f) * 0.16f
                    width >= 7 -> 0.24f + ((width - 7) / 5f) * 0.32f
                    width >= 5 -> 0.08f
                    else -> -0.06f // tiny dip inside a word -> slight penalty vs real silence
                }

                // Prefer cutting ~40ms (4 frames) before the next sentence starts vocalizing,
                // so the next scene's Word 1 fires right after the visual transition with minimal dead air.
                val idealCut = if (width >= 8) {
                    max(runStart + width / 2, runEnd - 4)
                } else {
                    (runStart + runEnd) / 2
                }
                val halfSpan = max(1, width / 2).toFloat()

                for (f in runStart until runEnd) {
                    val posOffset = abs(f - idealCut) / halfSpan
                    val posPenalty = if (width >= 8) posOffset * 0.09f else 0f
                    cutNodeCost[f] = cutNodeCost[f] - widthReward + posPenalty
                }
            }

            // 3. Measure active speech span so leading/trailing silence doesn't skew proportional expectations
            var firstVoiced = 0
            while (firstVoiced < numFrames && isSilent[firstVoiced]) firstVoiced++
            var lastVoiced = numFrames - 1
            while (lastVoiced > firstVoiced && isSilent[lastVoiced]) lastVoiced--

            val activeStart = if (firstVoiced < lastVoiced) max(0, firstVoiced - 4) else 0
            val activeEnd = if (firstVoiced < lastVoiced) min(numFrames, lastVoiced + 6) else numFrames
            val numCuts = nScenes - 1
            // Guarantee nScenes * minSceneFrames strictly fits inside numFrames even on very short clips
            val maxFeasibleMinSceneFrames = max(1, (numFrames - 1) / (nScenes + 1))
            val minSceneFrames = min(maxFeasibleMinSceneFrames, max(12, min(85, numFrames / (nScenes + 1))))
            val activeSpan = max(nScenes * minSceneFrames, activeEnd - activeStart).toFloat()

            // 4. Compute phonetic duration weights per scene (Devanagari Hindi + Hinglish + English)
            val weights = sceneTexts.map { computeSpokenWeight(it) }
            val totalWeight = weights.sum().coerceAtLeast(1.0)
            val expectedDur = FloatArray(nScenes) { s ->
                ((weights[s] / totalWeight) * activeSpan.toDouble()).toFloat().coerceAtLeast(minSceneFrames.toFloat())
            }
            val cutMinFrames = IntArray(numCuts) { k ->
                ((k + 1) * minSceneFrames).coerceIn(1, max(1, numFrames - 1))
            }
            val cutMaxFrames = IntArray(numCuts) { k ->
                val remainingAfter = numCuts - k
                (numFrames - remainingAfter * minSceneFrames).coerceIn(cutMinFrames[k], max(cutMinFrames[k], numFrames - 1))
            }
            val expectedCum = IntArray(numCuts)
            var cumW = 0.0
            for (k in 0 until numCuts) {
                cumW += weights[k]
                expectedCum[k] = (activeStart + (cumW / totalWeight) * activeSpan).toInt()
                    .coerceIn(cutMinFrames[k], cutMaxFrames[k])
            }

            // 5. Global Dynamic Programming (Viterbi) across all N-1 scene cuts simultaneously
            val step = if (numFrames > 1_800) 2 else 1
            val candidates = Array(numCuts) { k ->
                val minFrame = cutMinFrames[k]
                val maxFrame = cutMaxFrames[k]
                val localFlex = max(35, ((expectedDur[k] + expectedDur[k + 1]) * 0.55f).toInt())
                val globalFlex = max(28, (activeSpan * 0.28f).toInt())
                val radius = max(localFlex, globalFlex)
                val lo = max(minFrame, expectedCum[k] - radius).coerceAtMost(maxFrame)
                val hi = min(maxFrame, expectedCum[k] + radius).coerceAtLeast(lo)
                val count = ((hi - lo) / step) + 1
                IntArray(count) { i -> min(hi, lo + i * step) }
            }

            val dpCost = Array(numCuts) { k -> FloatArray(candidates[k].size) { Float.POSITIVE_INFINITY } }
            val dpPrev = Array(numCuts) { k -> IntArray(candidates[k].size) { -1 } }

            // Initialize Cut 0 (Scene 0 spans activeStart..f)
            val anchorScale = max(30f, activeSpan * 0.35f)
            for (j in candidates[0].indices) {
                val f = candidates[0][j].coerceIn(0, numFrames - 1)
                val segDur = (f - activeStart).coerceAtLeast(1).toFloat()
                val ratioErr = (segDur - expectedDur[0]) / max(22f, expectedDur[0])
                val anchorErr = (f - expectedCum[0]) / anchorScale
                dpCost[0][j] = cutNodeCost[f] + (ratioErr * ratioErr * 0.52f) + (anchorErr * anchorErr * 0.14f)
            }

            // Transition Cut k-1 -> Cut k
            for (k in 1 until numCuts) {
                val prevCands = candidates[k - 1]
                val curCands = candidates[k]
                val prevCosts = dpCost[k - 1]
                val expD = expectedDur[k]
                val denomD = max(22f, expD)

                for (j in curCands.indices) {
                    val f = curCands[j].coerceIn(0, numFrames - 1)
                    val anchorErr = (f - expectedCum[k]) / anchorScale
                    val nodeAndAnchor = cutNodeCost[f] + (anchorErr * anchorErr * 0.14f)
                    var bestTotal = Float.POSITIVE_INFINITY
                    var bestP = -1

                    for (pIdx in prevCands.indices) {
                        val pCost = prevCosts[pIdx]
                        if (pCost == Float.POSITIVE_INFINITY) continue
                        val p = prevCands[pIdx]
                        val segDur = f - p
                        if (segDur < minSceneFrames) break // prevCands is ascending, so all further p are too close
                        val ratioErr = (segDur.toFloat() - expD) / denomD
                        val total = pCost + nodeAndAnchor + (ratioErr * ratioErr * 0.52f)
                        if (total < bestTotal) {
                            bestTotal = total
                            bestP = pIdx
                        }
                    }
                    dpCost[k][j] = bestTotal
                    dpPrev[k][j] = bestP
                }
            }

            // Score final scene (Cut K-1 -> activeEnd) and backtrack optimal path
            val lastCands = candidates[numCuts - 1]
            val lastExpD = expectedDur[nScenes - 1]
            val lastDenomD = max(22f, lastExpD)
            var bestFinalIdx = 0
            var bestFinalCost = Float.POSITIVE_INFINITY
            for (j in lastCands.indices) {
                val baseCost = dpCost[numCuts - 1][j]
                if (baseCost == Float.POSITIVE_INFINITY) continue
                val segDur = (activeEnd - lastCands[j]).coerceAtLeast(1).toFloat()
                val ratioErr = (segDur - lastExpD) / lastDenomD
                val total = baseCost + (ratioErr * ratioErr * 0.52f)
                if (total < bestFinalCost) {
                    bestFinalCost = total
                    bestFinalIdx = j
                }
            }

            val bestCutFrames = IntArray(numCuts)
            var dpPathValid = bestFinalCost.isFinite()
            if (dpPathValid) {
                var curIdx = bestFinalIdx
                for (k in numCuts - 1 downTo 0) {
                    bestCutFrames[k] = candidates[k][curIdx.coerceIn(0, candidates[k].lastIndex)]
                    if (k > 0) {
                        val nextIdx = dpPrev[k][curIdx.coerceIn(0, dpPrev[k].lastIndex)]
                        if (nextIdx < 0) {
                            dpPathValid = false
                            break
                        }
                        curIdx = nextIdx
                    }
                }
            }
            if (!dpPathValid || (1 until numCuts).any { k -> bestCutFrames[k] <= bestCutFrames[k - 1] }) {
                // Clean monotonic fallback if short/skewed audio makes strict Viterbi gap infeasible
                for (k in 0 until numCuts) {
                    val prevF = if (k == 0) 0 else bestCutFrames[k - 1]
                    val maxAllowed = max(prevF, numFrames - (numCuts - k))
                    bestCutFrames[k] = expectedCum[k].coerceIn(min(prevF + 1, maxAllowed), maxAllowed)
                }
            }

            // Local ±2 frame refinement when coarse step > 1 to snap to exact 10ms minimum
            if (step > 1 && numFrames > 2) {
                for (k in 0 until numCuts) {
                    val leftBound = if (k == 0) minSceneFrames else bestCutFrames[k - 1] + minSceneFrames
                    val rightBound = if (k == numCuts - 1) numFrames - minSceneFrames else bestCutFrames[k + 1] - minSceneFrames
                    if (leftBound > rightBound) continue
                    val lo = max(leftBound, bestCutFrames[k] - step).coerceIn(1, numFrames - 1)
                    val hi = min(rightBound, bestCutFrames[k] + step).coerceIn(lo, numFrames - 1)
                    var bestF = bestCutFrames[k].coerceIn(lo, hi)
                    var bestScore = cutNodeCost[bestF]
                    for (f in lo..hi) {
                        if (cutNodeCost[f] < bestScore) {
                            bestScore = cutNodeCost[f]
                            bestF = f
                        }
                    }
                    bestCutFrames[k] = bestF
                }
            }

            val cutSamples = IntArray(nScenes + 1)
            cutSamples[0] = 0
            cutSamples[nScenes] = totalSamples
            for (k in 0 until numCuts) {
                val minSample = cutSamples[k]
                cutSamples[k + 1] = (bestCutFrames[k] * windowSamples).coerceIn(minSample, totalSamples)
            }

            val fadeSamples = min((sampleRate * 0.010f).toInt(), 512)
            return (0 until nScenes).map { sceneIdx ->
                val startSample = cutSamples[sceneIdx].coerceIn(0, totalSamples)
                val endSample = max(startSample + 256, cutSamples[sceneIdx + 1]).coerceIn(startSample, totalSamples)
                val byteStart = (startSample * 2).coerceIn(0, fullPcm.size)
                val byteEnd = (endSample * 2).coerceIn(byteStart, fullPcm.size)
                val slice = fullPcm.copyOfRange(byteStart, byteEnd)
                applyEdgeMicroFadeInPlace(slice, fadeSamples)
                val durMs = (((endSample - startSample).toLong() * 1000L) / sampleRate.coerceAtLeast(1))
                    .coerceIn(1_100L, 20_000L)
                SynthesizedAudioClip(
                    pcmBytes = slice,
                    sampleRate = sampleRate,
                    channelCount = 1,
                    durationMs = durMs,
                )
            }
        }

        private fun computeSpokenWeight(text: String): Double {
            val words = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.isEmpty()) return 3.5
            var sum = 0.0
            for (w in words) {
                sum += AnimatedCaptionEngine.estimateSpokenDurationUnits(
                    word = w,
                    includePunctuationPause = true,
                ).toDouble()
            }
            // Add small baseline floor for inter-scene breath turn
            return sum + 1.8
        }

        private fun applyEdgeMicroFadeInPlace(pcmBytes: ByteArray, fadeSamples: Int) {
            val count = pcmBytes.size / 2
            val nFade = min(fadeSamples, count / 4)
            if (nFade <= 1) return
            val buf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until nFade) {
                val factor = i.toFloat() / nFade.toFloat()
                val sStart = (buf.getShort(i * 2) * factor).toInt().toShort()
                buf.putShort(i * 2, sStart)
                val endIdx = count - 1 - i
                val sEnd = (buf.getShort(endIdx * 2) * factor).toInt().toShort()
                buf.putShort(endIdx * 2, sEnd)
            }
        }

        /**
         * Builds an ElevenLabs-caliber studio voice-acting direction prompt for
         * `gemini-3.1-flash-tts-preview` (`# AUDIO PROFILE`, `## THE SCENE`,
         * `### DIRECTOR'S NOTES`, `#### TRANSCRIPT:`) engineered for authentic human cinema
         * narration with proximity warmth, natural breaths, emotional dynamics, and zero TTS flatness.
         */
        internal fun buildDirectorTtsPrompt(
            transcript: String,
            language: String,
            persona: VoicePersona,
            speechRate: Float,
            genre: String?,
            sceneIndex: Int = 0,
            totalScenes: Int = 1,
            isContinuousScript: Boolean = false,
            emotion: VoiceEmotion = VoiceEmotion.AUTO,
        ): String {
            val isHinglish = language.equals("Hinglish", ignoreCase = true)
            val isHindi = language.equals("Hindi", ignoreCase = true) || isHinglish
            val audioProfile = when (persona) {
                VoicePersona.STORYTELLER -> if (isHindi) {
                    "An elite Indian cinema & Netflix-documentary male voice actor in his 30s — warm velvety baritone chest resonance, close-mic Shure SM7B intimacy, effortless Mumbai storytelling magnetism like top viral Hindi reels."
                } else {
                    "An elite male cinema & YouTube documentary voice actor in his 30s — deep, warm, velvety baritone with intimate close-mic presence, natural subtle breath, and hypnotic storytelling control."
                }

                VoicePersona.WARM_FEMALE -> if (isHindi) {
                    "An expressive, charismatic young Indian female voice actress — silky warm timbre, genuine human smile and emotion in the voice, effortless conversational Hindi/Hinglish rhythm."
                } else {
                    "An expressive, charismatic female voice actress — silky studio timbre, intimate close-mic warmth, organic breathing rhythm, and deeply relatable human emotion."
                }

                VoicePersona.ENERGETIC -> if (isHindi) {
                    "A charismatic, high-energy Indian male viral-reel storyteller — punchy, crisp, magnetic male excitement with sharp rhythmic emphasis and zero robotic AI stiffness."
                } else {
                    "A charismatic, high-energy male short-film creator — punchy male vocal excitement, crisp articulation, infectious momentum, and expressive vocal range."
                }

                VoicePersona.CINEMATIC_DEEP -> if (isHindi) {
                    "A commanding, deep Indian blockbuster movie-trailer male voice actor — gravelly chest bass, thrilling dramatic pauses, spine-tingling vocal texture and gravitas."
                } else {
                    "A commanding Hollywood movie-trailer baritone male voice actor — rich gravelly chest resonance, controlled breath, dramatic pauses, and cinematic authority."
                }

                VoicePersona.CALM_CLEAR -> if (isHindi) {
                    "A soothing, intimate Indian female podcast & documentary voice artist — soft studio warmth, crystal-clear diction, and calming human closeness."
                } else {
                    "A soothing, intimate female podcast & documentary voice artist — velvety clarity, close-mic warmth, and effortless human poise."
                }
            }

            val sceneAtmosphere = when (genre?.trim()?.lowercase()) {
                "action" -> "Recording a blockbuster superhero trailer inside an acoustically treated cinema studio — gripping intensity, dramatic pitch drops on punch words, thrilling rising momentum."
                "horror" -> "A hushed, spine-chilling midnight suspense studio session — intimate whisper-close mic proximity, eerie pauses before reveals, low tense resonance."
                "cartoon" -> "A vibrant animated feature-film dubbing booth — playful, colorful vocal acting, expressive pitch bounce, lively human charm."
                "motivational" -> "A heartfelt cinema monologue recorded close to a warm tube condenser microphone — sincere vulnerability building to inspiring emotional lift."
                "comedy" -> "A witty, razor-sharp creator booth — playful conversational smirk in the tone, snappy timing, natural comic punch on twists."
                else -> "A premium podcast & Netflix documentary recording booth — warm close-mic human conversation, engaging curiosity, crisp natural cadence."
            }

            val paceDirection = when {
                speechRate >= 1.12f -> "Brisk, punchy viral-reel pacing — tight energy, never sluggish."
                speechRate <= 0.90f -> "Unhurried, cinematic pacing — letting powerful words echo and breathe naturally."
                else -> "Natural, fluid human storytelling pace with organic micro-pauses on commas and a brief natural breath pause between paragraphs."
            }

            val continuityNote = if (isContinuousScript) {
                "Perform the entire script below in ONE cohesive emotional arc from opening hook to climax; take a crisp, natural brief breath pause at each blank line between beats."
            } else when {
                sceneIndex == 0 && totalScenes > 1 -> "Open with magnetic vocal presence that hooks the listener on the very first word."
                sceneIndex == totalScenes - 1 && totalScenes > 1 -> "Land the closing line with memorable emotional resonance."
                else -> "Deliver with effortless human emotion and natural vocal dynamics."
            }

            val emotionDirection = if (emotion.directorCue.isNotBlank()) {
                " ${emotion.directorCue}"
            } else {
                ""
            }

            val accentNote = when {
                isHinglish ->
                    "100% authentic conversational Indian Hindi/Hinglish pronunciation — warm, natural Mumbai/Delhi human speech (even if any English words appear, pronounce smoothly with an Indian accent; NEVER Americanized mispronunciations or robotic text-to-speech)."
                isHindi ->
                    "100% authentic conversational Indian Hindi/Hinglish pronunciation — warm, natural Mumbai/Delhi human speech, NEVER stiff Doordarshan newsreader or robotic text-to-speech."
                else ->
                    "100% authentic contemporary human English with organic breath, varied intonation, and zero text-to-speech monotony."
            }

            val genderWord = if (persona.isFemale) "FEMALE" else "MALE"
            val genderLower = if (persona.isFemale) "female" else "male"

            return buildString {
                appendLine("Perform the spoken voiceover below like a real studio voice actor. Speak ONLY the exact words under TRANSCRIPT — never speak any headings, labels, or notes.")
                appendLine()
                appendLine("# AUDIO PROFILE:")
                appendLine(audioProfile)
                appendLine()
                appendLine("## THE SCENE:")
                appendLine(sceneAtmosphere)
                appendLine()
                appendLine("### DIRECTOR'S NOTES:")
                appendLine("Speaker Identity Lock: STRICTLY ONE single consistent $genderWord voice actor (${persona.geminiVoiceName}). Maintain the exact same $genderLower vocal timbre and pitch register from first word to last — NEVER switch gender or speaker mid-script.")
                appendLine("Performance: Real human voice actor, rich emotional subtext, natural pitch contours, subtle human breath, intimate close-mic warmth — strictly NO flat robotic TTS delivery. Vary vocal intensity naturally across sentences.$emotionDirection $continuityNote")
                appendLine("Accent: $accentNote")
                appendLine("Pacing: $paceDirection")
                appendLine()
                appendLine("#### TRANSCRIPT:")
                append(transcript)
            }
        }

        /**
         * Normalizes punctuation spacing so TTS engines insert clean, natural human breath pauses
         * on commas, dashes, ellipses, and Hindi dandas without awkward stalls.
         */
        internal fun normalizeScriptPunctuationForActing(raw: String): String {
            val s = raw.trim()
            if (s.isBlank()) return ""
            return s
                .replace(Regex("""\.{3,}"""), "... ")
                .replace(Regex("""\s*([,;!?।])\s*"""), "$1 ")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }

        /**
         * Smoothly matches active RMS loudness of [secondHalf] to [firstHalf] so 2-take long scripts
         * never shift volume across the midpoint splice.
         */
        internal fun matchBatchLoudness(
            firstHalf: List<SynthesizedAudioClip>,
            secondHalf: List<SynthesizedAudioClip>,
        ): List<SynthesizedAudioClip> {
            fun activeRms(clips: List<SynthesizedAudioClip>): Float {
                var sumSq = 0.0
                var count = 0
                for (clip in clips) {
                    val bytes = clip.pcmBytes ?: continue
                    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    val n = bytes.size / 2
                    for (i in 0 until n) {
                        val s = buf.getShort(i * 2) / 32768f
                        if (abs(s) > 0.015f) {
                            sumSq += (s * s).toDouble()
                            count++
                        }
                    }
                }
                return if (count > 0) sqrt(sumSq / count).toFloat() else 0f
            }

            val refRms = activeRms(firstHalf)
            val targetRms = activeRms(secondHalf)
            if (refRms < 0.01f || targetRms < 0.01f) return secondHalf
            val gain = (refRms / targetRms).coerceIn(0.80f, 1.25f)
            if (abs(gain - 1f) < 0.04f) return secondHalf

            return secondHalf.map { clip ->
                val src = clip.pcmBytes ?: return@map clip
                val scaled = src.copyOf()
                val buf = ByteBuffer.wrap(scaled).order(ByteOrder.LITTLE_ENDIAN)
                val n = scaled.size / 2
                for (i in 0 until n) {
                    val v = ((buf.getShort(i * 2) / 32768f) * gain).coerceIn(-0.97f, 0.97f)
                    buf.putShort(i * 2, (v * 32767f).toInt().toShort())
                }
                clip.copy(pcmBytes = scaled)
            }
        }

        fun sanitizeSpokenNarration(raw: String): String {
            var cleaned = raw.trim()
            if (cleaned.isBlank()) return ""
            cleaned = MARKDOWN_TOKENS_REGEX.replace(cleaned, "")
            cleaned = SQUARE_BRACKETS_REGEX.replace(cleaned, " ")
            cleaned = STAGE_PARENS_REGEX.replace(cleaned, " ")
            cleaned = cleaned.trim()
            var guard = 0
            while (guard++ < 5) {
                val next = LEADING_LABEL_REGEX.replaceFirst(cleaned, "").trim()
                if (next == cleaned) break
                cleaned = next
            }
            return cleaned.replace(Regex("\\s+"), " ").trim()
        }
    }
}
