package com.example.ai

import android.content.Context
import android.util.Log
import com.example.data.VoiceEmotion
import com.example.data.VoicePersona
import com.example.diagnostics.BideoDiagnostics
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val TAG = "OfflineSupertonicTts"

/** Where the voice pack lives inside the APK (staged by `fetchSupertonicVoiceAssets` at build time). */
private const val ASSET_DIR_NAME = "voices/supertonic3"

/** Where the pack is unpacked on the device so ONNX Runtime can open real file paths. */
private const val MODEL_DIR_NAME = "voices/supertonic3"
private const val STAGING_DIR_NAME = "voices/supertonic3_staging"
private const val READY_MARKER = ".ready"

/** Files the engine needs. A pack missing any of these is treated as not installed. */
internal val SUPERTONIC_PACK_FILES = listOf(
    "duration_predictor.int8.onnx",
    "text_encoder.int8.onnx",
    "vector_estimator.int8.onnx",
    "vocoder.int8.onnx",
    "tts.json",
    "unicode_indexer.bin",
    "voice.bin",
)

/** Every asset in the pack, including the licence that must travel with the weights. */
internal val SUPERTONIC_PACK_ASSET_FILES = SUPERTONIC_PACK_FILES + "LICENSE"

/**
 * Uncompressed size of each pinned pack file, in bytes. Only used to label the first-run "Preparing
 * voice" progress: assets deflated inside the APK have no `openFd` length to read.
 */
internal val SUPERTONIC_PACK_SIZE_BYTES: Map<String, Long> = mapOf(
    "duration_predictor.int8.onnx" to 3_700_147L,
    "text_encoder.int8.onnx" to 36_416_150L,
    "vector_estimator.int8.onnx" to 78_400_833L,
    "vocoder.int8.onnx" to 25_991_073L,
    "tts.json" to 8_253L,
    "unicode_indexer.bin" to 262_144L,
    "voice.bin" to 517_168L,
    "LICENSE" to 1_070L,
)

/**
 * States of the built-in studio voice. There is nothing to download any more: the weights ship in
 * the APK, so [Bundled] already means "unlimited voice, coming online in a few seconds".
 * [Preparing] is a local unpack from the APK, and [Missing] only happens in deliberately
 * model-free builds (`-PskipVoiceAssets=true`).
 */
sealed interface OfflineVoicePackState {
    data object Bundled : OfflineVoicePackState
    data class Preparing(
        val percent: Int,
        val preparedMb: Int,
        val totalMb: Int,
    ) : OfflineVoicePackState
    data class Ready(val sizeMb: Int) : OfflineVoicePackState
    data object Missing : OfflineVoicePackState
    data class Error(val message: String) : OfflineVoicePackState
}

/** Approximate unpacked size of the bundled pack, used for progress labels only. */
private const val BUNDLED_PACK_SIZE_MB = 139

/**
 * 100% on-device, zero-API, truly unlimited studio voice powered by Supertonic 3 INT8
 * (`csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11`) running through the official
 * `k2-fsa/sherpa-onnx` ONNX Runtime that the app already ships.
 *
 * Why this engine replaced the previous Kokoro-82M one:
 * - Kokoro's multi-language checkpoint only carries `en`/`zh` lexicons, so every Hindi line failed
 *   to tokenize (`No lexicon available`) and the app silently fell back to a robotic cloud voice.
 * - Supertonic 3 reads Devanagari natively (`lang = "hi"`), covers 31 languages, and returns real
 *   44.1 kHz studio audio at roughly 0.25x realtime on just 2 CPU threads.
 * - The weights are bundled in the APK, so a fresh install already has the voice — no download
 *   prompt, no keys, no quota, works offline.
 *
 * Speaker IDs are gender-locked (measured fundamental frequency per preset, see
 * [SUPERTONIC_VOICE_F0_HZ]) so "Atlas" is always male and "Aria" is always female.
 */
class OfflineSupertonicTtsEngine(private val context: Context) {

    private val appContext = context.applicationContext

    private val modelDir: File
        get() = File(appContext.filesDir, MODEL_DIR_NAME)
    private val stagingDir: File
        get() = File(appContext.filesDir, STAGING_DIR_NAME)

    private val engineMutex = Mutex()
    private val installMutex = Mutex()

    @Volatile
    private var ttsInstance: OfflineTts? = null

    private val _packState = MutableStateFlow(computeCurrentState())
    val packState: StateFlow<OfflineVoicePackState> = _packState.asStateFlow()

    @Volatile
    private var bundledCheck: Boolean? = null

    /** True when the APK itself carries the voice pack. */
    fun isBundled(): Boolean = bundledCheck ?: runCatching {
        SUPERTONIC_PACK_FILES.all { name ->
            appContext.assets.open("$ASSET_DIR/$name").use { it.available() > 0 }
        }
    }.getOrDefault(false).also { bundledCheck = it }

    /** True when the pack is already unpacked and usable. */
    fun isInstalled(): Boolean = modelDirReady(modelDir)

    /**
     * Unpacks the bundled pack into internal storage on first use (~5 s, no network).
     * Returns true when the engine can synthesize. Safe to call repeatedly.
     */
    suspend fun ensureInstalled(): Boolean = withContext(Dispatchers.IO) {
        if (isInstalled()) {
            if (_packState.value !is OfflineVoicePackState.Ready) {
                _packState.value = computeCurrentState()
            }
            return@withContext true
        }
        installMutex.withLock {
            if (isInstalled()) return@withLock true
            if (!isBundled()) {
                _packState.value = OfflineVoicePackState.Missing
                BideoDiagnostics.record(
                    "OfflineVoice",
                    "Voice pack missing from APK",
                    "Built with -PskipVoiceAssets=true, so assets/$ASSET_DIR was not packaged",
                )
                return@withLock false
            }
            try {
                _packState.value = OfflineVoicePackState.Preparing(0, 0, packSizeMb())
                runCatching { ttsInstance?.release() }
                ttsInstance = null
                unpackBundledPack()
                val dst = modelDir
                if (dst.exists()) dst.deleteRecursively()
                if (!stagingDir.renameTo(dst)) {
                    stagingDir.copyRecursively(dst, overwrite = true)
                    stagingDir.deleteRecursively()
                }
                File(dst, READY_MARKER).writeText("supertonic3-int8")
                val ready = computeCurrentState()
                _packState.value = ready
                Log.i(TAG, "Bundled Supertonic 3 voice ready: $ready")
                BideoDiagnostics.record("OfflineVoice", "Bundled Supertonic 3 voice prepared", "$ready")
                isInstalled()
            } catch (e: CancellationException) {
                runCatching { stagingDir.deleteRecursively() }
                _packState.value = computeCurrentState()
                throw e
            } catch (e: Throwable) {
                runCatching { stagingDir.deleteRecursively() }
                Log.w(TAG, "Preparing bundled voice failed: ${e.message}", e)
                BideoDiagnostics.recordError("OfflineVoice", e, "ensureInstalled")
                _packState.value = OfflineVoicePackState.Error(
                    if (e.message.orEmpty().contains("space", ignoreCase = true) ||
                        e.message.orEmpty().contains("ENOSPC", ignoreCase = true)
                    ) {
                        "Not enough storage for the built-in voice (~140 MB needed)."
                    } else {
                        "Could not prepare the built-in voice. Please retry."
                    },
                )
                false
            }
        }
    }

    /**
     * Synthesizes one narration line entirely on the device CPU and returns mastered 44.1 kHz mono
     * 16-bit PCM ready for [StudioAudioMixer] and the renderer.
     */
    suspend fun synthesizeLine(
        text: String,
        language: String,
        persona: VoicePersona,
        speechRate: Float = 1.0f,
        maxDurationMs: Long = 65_000L,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): SynthesizedAudioClip? = withContext(Dispatchers.IO) {
        val cleaned = text.trim()
        if (cleaned.isBlank()) return@withContext null
        if (!ensureInstalled()) return@withContext null

        engineMutex.withLock {
            try {
                currentCoroutineContext().ensureActive()
                val engine = ensureEngineLocked() ?: return@withLock null
                val sid = resolveSupertonicSid(persona)
                val langCode = resolveLanguageCode(language)
                val finalSpeed = (speechRate * emotionPaceAdjust(emotion)).coerceIn(0.75f, 1.35f)

                val generated: GeneratedAudio = engine.generateWithConfig(
                    text = cleaned,
                    config = GenerationConfig(
                        sid = sid,
                        speed = finalSpeed,
                        numSteps = SUPERTONIC_NUM_STEPS,
                        extra = mapOf("lang" to langCode),
                    ),
                )
                val samples = generated.samples
                if (!isHealthyGeneratedAudio(samples)) {
                    Log.w(TAG, "Rejected corrupted Supertonic output (sid=$sid, lang=$langCode, len=${samples.size})")
                    BideoDiagnostics.record(
                        "OfflineVoice",
                        "Rejected corrupted on-device output; falling back",
                        "sid=$sid lang=$langCode samples=${samples.size}",
                    )
                    return@withLock null
                }

                val srcRate = generated.sampleRate.coerceIn(8_000, 48_000)
                val raw16Bit = floatSamplesToPcm16Le(samples)
                val resampled = StudioAudioMixer.resampleToMono16Bit(
                    pcmBytes = raw16Bit,
                    srcSampleRate = srcRate,
                    srcChannels = 1,
                    targetRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                )
                val trimmed = StudioAudioMixer.trimEdgeSilence(resampled, StudioAudioMixer.MASTER_SAMPLE_RATE)
                val performance = emotionPerformance(emotion)
                val mastered = StudioAudioMixer.applyEmotionColour(
                    pcmBytes = StudioAudioMixer.masterVoicePcm(trimmed, StudioAudioMixer.MASTER_SAMPLE_RATE),
                    sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                    warmthDb = performance.warmthDb,
                    presenceDb = performance.presenceDb,
                    airDb = performance.airDb,
                    roomWet = performance.roomWet,
                    roomDecayMs = performance.roomDecayMs,
                )
                val bytesPerSec = StudioAudioMixer.MASTER_SAMPLE_RATE * 2
                val durationMs = ((mastered.size.toLong() * 1000L) / bytesPerSec.coerceAtLeast(1))
                    .coerceIn(900L, maxDurationMs)

                Log.i(TAG, "Synthesized on-device voice sid=$sid (lang=$langCode, ${durationMs}ms, ${persona.genderLabel})")
                SynthesizedAudioClip(
                    pcmBytes = mastered,
                    sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                    channelCount = 1,
                    durationMs = durationMs,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "On-device voice synthesis failed: ${e.message}", e)
                BideoDiagnostics.recordError("OfflineVoice", e, "synthesizeLine")
                null
            }
        }
    }

    /**
     * Synthesizes every scene with the exact same gender-locked speaker so one video never splices
     * two different voices: preferably as one continuous performance, otherwise as line-by-line
     * takes loudness-matched back to the opening line.
     *
     * Scenes are first attempted as ONE continuous performance (see [synthesizeContinuousScenes]),
     * because a line-by-line recording restarts the sentence-level intonation on every scene and is
     * what makes on-device narration sound like a reading machine instead of a narrator.
     */
    suspend fun synthesizeScenes(
        sceneTexts: List<String>,
        language: String,
        persona: VoicePersona,
        speechRate: Float = 1.0f,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): List<SynthesizedAudioClip>? = withContext(Dispatchers.IO) {
        if (sceneTexts.isEmpty() || !ensureInstalled()) return@withContext null
        synthesizeContinuousScenes(
            sceneTexts = sceneTexts,
            language = language,
            persona = persona,
            speechRate = speechRate,
            emotion = emotion,
        )?.let { return@withContext it }
        synthesizeSceneLines(
            sceneTexts = sceneTexts,
            language = language,
            persona = persona,
            speechRate = speechRate,
            emotion = emotion,
        )
    }

    /**
     * Records the whole script in a single Supertonic pass, so pacing, pitch arc and pauses carry
     * across sentence boundaries like one real studio read, then slices the mastered performance at
     * the natural breath valleys so every scene still gets its own clip for captions and visuals.
     *
     * Returns null (caller falls back to line-by-line) when the script is too long for one take, the
     * engine returns unhealthy audio, or the valleys cannot be split into exactly one clip per scene.
     */
    suspend fun synthesizeContinuousScenes(
        sceneTexts: List<String>,
        language: String,
        persona: VoicePersona,
        speechRate: Float = 1.0f,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): List<SynthesizedAudioClip>? = withContext(Dispatchers.IO) {
        if (sceneTexts.size < 2 || !continuousTakeFits(sceneTexts)) return@withContext null
        if (!ensureInstalled()) return@withContext null
        val script = buildContinuousScript(sceneTexts, emotion)
        val performance = emotionPerformance(emotion)

        val fullPcm: ByteArray = engineMutex.withLock {
            try {
                currentCoroutineContext().ensureActive()
                val engine = ensureEngineLocked() ?: return@withLock null
                val generated: GeneratedAudio = engine.generateWithConfig(
                    text = script,
                    config = GenerationConfig(
                        sid = resolveSupertonicSid(persona),
                        speed = (speechRate * emotionPaceAdjust(emotion)).coerceIn(0.75f, 1.35f),
                        numSteps = SUPERTONIC_NUM_STEPS,
                        extra = mapOf("lang" to resolveLanguageCode(language)),
                    ),
                )
                if (!isHealthyGeneratedAudio(generated.samples)) {
                    Log.w(
                        TAG,
                        "Rejected corrupted continuous on-device take (samples=${generated.samples.size})",
                    )
                    BideoDiagnostics.record(
                        "OfflineVoice",
                        "Rejected corrupted continuous on-device take",
                        "scenes=${sceneTexts.size} samples=${generated.samples.size}",
                    )
                    return@withLock null
                }
                val resampled = StudioAudioMixer.resampleToMono16Bit(
                    pcmBytes = floatSamplesToPcm16Le(generated.samples),
                    srcSampleRate = generated.sampleRate.coerceIn(8_000, 48_000),
                    srcChannels = 1,
                    targetRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                )
                StudioAudioMixer.applyEmotionColour(
                    pcmBytes = StudioAudioMixer.masterVoicePcm(
                        StudioAudioMixer.trimEdgeSilence(resampled, StudioAudioMixer.MASTER_SAMPLE_RATE),
                        StudioAudioMixer.MASTER_SAMPLE_RATE,
                    ),
                    sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                    warmthDb = performance.warmthDb,
                    presenceDb = performance.presenceDb,
                    airDb = performance.airDb,
                    roomWet = performance.roomWet,
                    roomDecayMs = performance.roomDecayMs,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Continuous on-device take failed: ${e.message}", e)
                BideoDiagnostics.recordError("OfflineVoice", e, "synthesizeContinuousScenes")
                null
            }
        } ?: return@withContext null

        val clips = runCatching {
            VoiceoverSynthesizer.splitContinuousPerformanceAtBreathValleys(
                fullPcm = fullPcm,
                sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                sceneTexts = sceneTexts,
            )
        }.getOrDefault(emptyList())
        if (clips.size != sceneTexts.size || clips.any { (it.pcmBytes?.size ?: 0) == 0 }) {
            BideoDiagnostics.record(
                "OfflineVoice",
                "Continuous take could not be split per scene; using line-by-line",
                "scenes=${sceneTexts.size} slices=${clips.size}",
            )
            return@withContext null
        }
        Log.i(
            TAG,
            "Synthesized ${clips.size} scenes on-device in 1 continuous Supertonic take " +
                "(${fullPcm.size / 2 / StudioAudioMixer.MASTER_SAMPLE_RATE}s, ${persona.genderLabel})",
        )
        clips
    }

    /** Original line-by-line path, kept as the fallback for long scripts and failed takes. */
    private suspend fun synthesizeSceneLines(
        sceneTexts: List<String>,
        language: String,
        persona: VoicePersona,
        speechRate: Float,
        emotion: VoiceEmotion,
    ): List<SynthesizedAudioClip>? = withContext(Dispatchers.IO) {
        if (sceneTexts.isEmpty() || !ensureInstalled()) return@withContext null
        val clips = mutableListOf<SynthesizedAudioClip>()
        sceneTexts.forEachIndexed { index, line ->
            currentCoroutineContext().ensureActive()
            val clip = synthesizeLine(
                text = withEmotionBeatCue(line, emotion, isFinalBeat = index == sceneTexts.lastIndex),
                language = language,
                persona = persona,
                speechRate = speechRate,
                maxDurationMs = 65_000L,
                emotion = emotion,
            ) ?: return@withContext null
            clips.add(clip)
        }
        val first = clips.first()
        val matched = mutableListOf(first)
        for (i in 1 until clips.size) {
            matched.addAll(VoiceoverSynthesizer.matchBatchLoudness(listOf(first), listOf(clips[i])))
        }
        matched
    }

    fun release() {
        runCatching { ttsInstance?.release() }
        ttsInstance = null
    }

    private fun ensureEngineLocked(): OfflineTts? {
        ttsInstance?.let { return it }
        val dir = modelDir
        if (!modelDirReady(dir)) return null
        val config = OfflineTtsConfig(
            model = supertonicModelConfigFor(dir),
        )
        return runCatching { OfflineTts(assetManager = null, config = config) }
            .getOrElse { e ->
                Log.w(TAG, "Failed to load bundled Supertonic engine: ${e.message}", e)
                BideoDiagnostics.recordError("OfflineVoice", e, "ensureEngineLocked")
                runCatching { modelDir.deleteRecursively() }
                _packState.value = computeCurrentState()
                null
            }
            .also { ttsInstance = it }
    }

    private fun computeCurrentState(): OfflineVoicePackState = when {
        isInstalled() -> OfflineVoicePackState.Ready(
            sizeMb = (directorySizeBytes(modelDir) / (1024L * 1024L)).toInt().coerceAtLeast(1),
        )
        isBundled() -> OfflineVoicePackState.Bundled
        else -> OfflineVoicePackState.Missing
    }

    private fun packSizeMb(): Int = BUNDLED_PACK_SIZE_MB

    private fun unpackBundledPack() {
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        stagingDir.mkdirs()
        val totalBytes = SUPERTONIC_PACK_ASSET_FILES.sumOf { assetLengthBytes(it) }.coerceAtLeast(1L)
        var written = 0L
        var lastPercent = -1
        SUPERTONIC_PACK_ASSET_FILES.forEach { name ->
            val target = File(stagingDir, name)
            target.parentFile?.mkdirs()
            appContext.assets.open("$ASSET_DIR/$name").use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        written += read
                    }
                }
            }
            val pct = ((written * 100L) / totalBytes).toInt().coerceIn(0, 99)
            if (pct != lastPercent) {
                lastPercent = pct
                _packState.value = OfflineVoicePackState.Preparing(
                    percent = pct,
                    preparedMb = (written / (1024L * 1024L)).toInt(),
                    totalMb = (totalBytes / (1024L * 1024L)).toInt().coerceAtLeast(1),
                )
            }
        }
    }

    /**
     * Byte length of one packaged file, for the prepare-progress label only. Compressed assets cannot
     * be `openFd`-stat'd, so the pinned pack's sizes are the fallback — the build asserts their
     * SHA-256, so they cannot silently drift.
     */
    private fun assetLengthBytes(name: String): Long = runCatching {
        appContext.assets.openFd("$ASSET_DIR/$name").use { it.length }
    }.getOrDefault(0L).takeIf { it > 0L } ?: SUPERTONIC_PACK_SIZE_BYTES[name] ?: 0L

    private fun modelDirReady(dir: File): Boolean {
        if (!File(dir, READY_MARKER).exists()) return false
        return SUPERTONIC_PACK_FILES.all { File(dir, it).isFile && File(dir, it).length() > 0L }
    }

    companion object {
        /** Asset folder the build stages the weights into; asserted by `app/build.gradle.kts`. */
        const val ASSET_DIR: String = ASSET_DIR_NAME

        /**
         * Flow-matching solver steps for every on-device take. Measured on the bundled INT8 pack:
         * going from 5 to 10 steps cuts diffuse high-frequency noise inside voiced frames
         * (>6 kHz energy share 0.091 → 0.053 on the deep male preset) — that buzz is the main thing
         * that gives the voice away as synthetic — while 12-16 steps adds no measurable gain.
         * Cost is roughly 0.5x realtime on a mid-range ARM core, offset by recording the whole
         * script in one pass instead of one call per scene.
         */
        const val SUPERTONIC_NUM_STEPS = 10

        /** 2 threads measured as the sweet spot for INT8 stability on ARM Android CPUs. */
        const val SUPERTONIC_NUM_THREADS = 2

        /**
         * Longest script recorded as a single continuous take. Measured with the bundled pack:
         * 140 Hindi words render as one stable 53-second performance (flat loudness and high-frequency
         * character from the first third to the last). Longer scripts stay on the line-by-line path.
         */
        const val SUPERTONIC_MAX_CONTINUOUS_WORDS = 150

        /**
         * One narration line per scene joined into a single acted paragraph. Every beat is forced onto
         * sentence punctuation so the model treats it as a real pause instead of running two scenes'
         * words together, and every non-final beat carries the selected emotion's cue.
         */
        internal fun buildContinuousScript(
            sceneTexts: List<String>,
            emotion: VoiceEmotion = VoiceEmotion.AUTO,
        ): String = sceneTexts
            .mapIndexed { index, line ->
                withEmotionBeatCue(line, emotion, isFinalBeat = index == sceneTexts.lastIndex)
            }
            .filter { it.isNotBlank() }
            .joinToString(" ")

        /** True when [sceneTexts] is a multi-scene script short enough to record in one take. */
        internal fun continuousTakeFits(sceneTexts: List<String>): Boolean {
            if (sceneTexts.size < 2) return false
            val words = sceneTexts.sumOf { it.trim().split(Regex("\\s+")).count { w -> w.isNotBlank() } }
            return words in 1..SUPERTONIC_MAX_CONTINUOUS_WORDS
        }

        /**
         * Measured median fundamental frequency of each preset in `voice.bin` on the same Hindi
         * reference line (44.1 kHz, speed 1.0, num_steps 5). Presets 0-4 are the female pack,
         * 5-9 the male pack. The engine uses this to keep persona gender stable.
         */
        internal val SUPERTONIC_VOICE_F0_HZ: Map<Int, Float> = mapOf(
            0 to 192.6f,
            1 to 216.2f,
            2 to 184.1f,
            3 to 239.7f,
            4 to 170.6f,
            5 to 138.0f,
            6 to 88.4f,
            7 to 106.3f,
            8 to 122.7f,
            9 to 99.5f,
        )

        private const val FEMALE_F0_THRESHOLD_HZ = 160f

        internal val FEMALE_SUPERTONIC_SIDS = SUPERTONIC_VOICE_F0_HZ
            .filter { it.value >= FEMALE_F0_THRESHOLD_HZ }
            .keys
            .sorted()
        internal val MALE_SUPERTONIC_SIDS = SUPERTONIC_VOICE_F0_HZ
            .filter { it.value < FEMALE_F0_THRESHOLD_HZ }
            .keys
            .sorted()

        /**
         * Persona -> speaker ID. Females use the brighter presets, males the deeper ones, and each
         * persona gets a distinct timbre so two voices never feel duplicated in the same app.
         */
        internal val SUPERTONIC_PERSONA_SPEAKER_IDS: Map<VoicePersona, Int> = mapOf(
            VoicePersona.STORYTELLER to 8,      // 122.7 Hz — warm mid-low male narrator
            VoicePersona.WARM_FEMALE to 0,      // 192.6 Hz — warm female storyteller
            VoicePersona.ENERGETIC to 5,        // 138.0 Hz — brightest male, punchy delivery
            VoicePersona.CINEMATIC_DEEP to 6,   // 88.4 Hz  — deepest male baritone
            VoicePersona.CALM_CLEAR to 4,       // 170.6 Hz — lowest, calmest female
        )

        fun isFemaleSpeaker(sid: Int): Boolean =
            (SUPERTONIC_VOICE_F0_HZ[sid] ?: 0f) >= FEMALE_F0_THRESHOLD_HZ

        /**
         * Gender-locked speaker lookup. Unknown or future personas fall back to the first preset of
         * the persona's own gender instead of guessing a random voice.
         */
        internal fun resolveSupertonicSid(persona: VoicePersona): Int {
            SUPERTONIC_PERSONA_SPEAKER_IDS[persona]?.let { sid ->
                if (isFemaleSpeaker(sid) == persona.isFemale) return sid
            }
            return if (persona.isFemale) FEMALE_SUPERTONIC_SIDS.first() else MALE_SUPERTONIC_SIDS.last()
        }

        /**
         * Supertonic 3 language code passed through `GenerationConfig.extra["lang"]`. Only the codes
         * the model accepts may be sent — an unknown code makes sherpa-onnx return zero samples.
         * Hinglish uses the Hindi code because a Hinglish scene is spoken as Devanagari Hindi
         * (`EditableScene.resolvedSpokenNarration`); the Roman line only ever appears on screen.
         */
        internal fun resolveLanguageCode(language: String): String = when {
            language.equals("Hindi", ignoreCase = true) -> "hi"
            language.equals("Hinglish", ignoreCase = true) -> "hi"
            else -> "en"
        }

        internal fun emotionPaceAdjust(emotion: VoiceEmotion): Float = emotionPerformance(emotion).paceAdjust

        /**
         * How one [VoiceEmotion] is actually performed by the built-in voice. Supertonic 3 has no
         * emotion input in sherpa-onnx (the `emotion` field there belongs to the VITS/MeloTTS path), so
         * the emotion is built the way a director builds it: how the beat is punctuated — the model's own
         * prosody really does follow it — how fast the line goes, and how the take is coloured in the mix.
         *
         * Measured on the bundled INT8 pack, same 5-beat Hindi script, same speaker:
         * - plain `.` → 12.8 s, 132 Hz median pitch
         * - `...` → 14.4-15.5 s, 119 Hz median: slower, weightier, longer breaths (cinema / drama)
         * - `,` → 12.5 s of connected low-contrast phrasing, the close-mic soft read (intimate)
         *
         * [roomWet] is the loudness-matched dry/wet of a small damped room, applied by
         * [StudioAudioMixer.applyEmotionColour]; AUTO stays completely untouched.
         */
        internal data class EmotionPerformance(
            val beatCue: String,
            val paceAdjust: Float,
            val warmthDb: Float,
            val presenceDb: Float,
            val airDb: Float,
            val roomWet: Float,
            val roomDecayMs: Int,
        )

        internal fun emotionPerformance(emotion: VoiceEmotion): EmotionPerformance = when (emotion) {
            VoiceEmotion.AUTO -> EmotionPerformance(beatCue = "", paceAdjust = 1.00f, warmthDb = 0f, presenceDb = 0f, airDb = 0f, roomWet = 0f, roomDecayMs = 0)
            VoiceEmotion.CINEMATIC -> EmotionPerformance(beatCue = "...", paceAdjust = 0.96f, warmthDb = 1.6f, presenceDb = 0.4f, airDb = -0.8f, roomWet = 0.10f, roomDecayMs = 900)
            VoiceEmotion.DRAMATIC -> EmotionPerformance(beatCue = "...", paceAdjust = 0.93f, warmthDb = 2.4f, presenceDb = 0f, airDb = -1.8f, roomWet = 0.14f, roomDecayMs = 1300)
            VoiceEmotion.EXCITED -> EmotionPerformance(beatCue = "", paceAdjust = 1.06f, warmthDb = -0.6f, presenceDb = 1.6f, airDb = 2.2f, roomWet = 0.04f, roomDecayMs = 500)
            VoiceEmotion.INTIMATE -> EmotionPerformance(beatCue = ",", paceAdjust = 0.94f, warmthDb = 2.0f, presenceDb = 0.2f, airDb = -1.4f, roomWet = 0.05f, roomDecayMs = 600)
        }

        /** Keeps a writer's own exclamation or question; every other beat ends on the emotion cue. */
        internal fun withEmotionBeatCue(line: String, emotion: VoiceEmotion, isFinalBeat: Boolean): String {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return trimmed
            val cue = emotionPerformance(emotion).beatCue
            if (isFinalBeat || cue.isEmpty()) return ensureSentenceStop(trimmed)
            if (trimmed.endsWith("!") || trimmed.endsWith("?")) return trimmed
            val stem = trimmed.trimEnd('.', '।', '…', ',', ' ')
            return if (stem.isEmpty()) ensureSentenceStop(trimmed) else stem + cue
        }

        private fun ensureSentenceStop(line: String): String {
            val trimmed = line.trim()
            return if (trimmed.endsWith(".") || trimmed.endsWith("!") || trimmed.endsWith("?") ||
                trimmed.endsWith("।")
            ) trimmed else "$trimmed."
        }

        /** Builds the sherpa-onnx config for an unpacked pack rooted at [dir]. */
        internal fun supertonicModelConfigFor(dir: File): OfflineTtsModelConfig =
            OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = File(dir, "duration_predictor.int8.onnx").absolutePath,
                    textEncoder = File(dir, "text_encoder.int8.onnx").absolutePath,
                    vectorEstimator = File(dir, "vector_estimator.int8.onnx").absolutePath,
                    vocoder = File(dir, "vocoder.int8.onnx").absolutePath,
                    ttsJson = File(dir, "tts.json").absolutePath,
                    unicodeIndexer = File(dir, "unicode_indexer.bin").absolutePath,
                    voiceStyle = File(dir, "voice.bin").absolutePath,
                ),
                numThreads = SUPERTONIC_NUM_THREADS,
                debug = false,
                provider = "cpu",
            )

        /**
         * Guards against quantization glitches (all-NaN output, rail-pinned static) and silent
         * returns, so a bad take falls back to the cloud instead of shipping a silent video.
         */
        internal fun isHealthyGeneratedAudio(samples: FloatArray): Boolean {
            if (samples.size < 200) return false
            var nonFinite = 0
            var railPinned = 0
            var sum = 0.0
            var sumSq = 0.0
            for (s in samples) {
                if (!s.isFinite()) {
                    nonFinite++
                    continue
                }
                if (abs(s) >= 0.985f) railPinned++
                val d = s.toDouble()
                sum += d
                sumSq += d * d
            }
            val total = samples.size.toDouble()
            if (nonFinite / total > 0.005) return false
            if (railPinned / total > 0.15) return false
            val finiteCount = (samples.size - nonFinite).coerceAtLeast(1)
            val mean = sum / finiteCount
            val rms = sqrt(sumSq / finiteCount)
            if (rms < 0.005) return false
            if (abs(mean) > 0.25) return false
            return true
        }

        internal fun floatSamplesToPcm16Le(samples: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) {
                val safe = if (s.isFinite()) s else 0f
                val clamped = safe.coerceIn(-1f, 1f)
                buf.putShort((clamped * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
            }
            return buf.array()
        }

        private fun directorySizeBytes(dir: File): Long {
            if (!dir.exists()) return 0L
            return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }
}
