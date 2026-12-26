package com.example.ai

import android.content.Context
import android.util.Log
import com.example.data.VoiceEmotion
import com.example.data.VoicePersona
import com.example.diagnostics.BideoDiagnostics
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val OFFLINE_TTS_TAG = "OfflineKokoroTts"
private const val KOKORO_MODEL_URL =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2"
private const val ESTIMATED_ARCHIVE_BYTES = 138_000_000L
private const val MAX_UNPACKED_BYTES = 480_000_000L
private const val MODEL_DIR_NAME = "kokoro_tts_v1"
private const val STAGING_DIR_NAME = "kokoro_tts_staging"
private const val ARCHIVE_PART_NAME = "kokoro_v1.tar.bz2.part"
private const val READY_MARKER = ".ready"

sealed interface OfflineVoicePackState {
    data object NotInstalled : OfflineVoicePackState
    data class Downloading(
        val percent: Int,
        val downloadedMb: Int,
        val totalMb: Int,
    ) : OfflineVoicePackState
    data object Installing : OfflineVoicePackState
    data class Ready(val sizeMb: Int) : OfflineVoicePackState
    data class Error(val message: String) : OfflineVoicePackState
}

/**
 * 100% local, zero-API, truly unlimited open-source studio TTS engine powered by
 * Kokoro-82M INT8 (`kokoro-int8-multi-lang-v1_0`, Apache 2.0) running directly on-device
 * through official `k2-fsa/sherpa-onnx` ONNX Runtime.
 *
 * Supports native Hindi (`hf_alpha`, `hf_beta`, `hm_omega`, `hm_psi`) and English
 * (`am_adam`, `am_michael`, `bm_george`, `af_heart`, `af_bella`) with deterministic gender
 * locking and zero server quotas.
 */
class OfflineKokoroTtsEngine(private val context: Context) {

    private val appContext = context.applicationContext
    private val modelDir: File
        get() = File(appContext.filesDir, MODEL_DIR_NAME)
    private val stagingDir: File
        get() = File(appContext.filesDir, STAGING_DIR_NAME)
    private val archivePartFile: File
        get() = File(appContext.filesDir, ARCHIVE_PART_NAME)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val engineMutex = Mutex()
    private val downloadMutex = Mutex()

    @Volatile
    private var ttsInstance: OfflineTts? = null

    @Volatile
    private var loadedLangKey: String? = null

    @Volatile
    private var speakerMap: Map<String, Int> = DEFAULT_KOKORO_V1_SPEAKER_IDS

    private val _packState = MutableStateFlow(computeCurrentInstalledState())
    val packState: StateFlow<OfflineVoicePackState> = _packState.asStateFlow()

    fun isInstalled(): Boolean {
        val dir = modelDir
        val marker = File(dir, READY_MARKER)
        return marker.exists() && resolveModelFile(dir) != null && File(dir, "voices.bin").exists() &&
            File(dir, "tokens.txt").exists() && File(dir, "espeak-ng-data").isDirectory
    }

    private fun computeCurrentInstalledState(): OfflineVoicePackState {
        return if (isInstalled()) {
            val mb = (directorySizeBytes(modelDir) / (1024L * 1024L)).toInt().coerceAtLeast(1)
            OfflineVoicePackState.Ready(sizeMb = mb)
        } else {
            OfflineVoicePackState.NotInstalled
        }
    }

    /**
     * Downloads and extracts the Kokoro-82M INT8 offline voice pack once into internal storage.
     * Supports clean cancellation and cleans up partial files on failure.
     */
    suspend fun downloadAndInstall(): Boolean = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            if (isInstalled()) {
                _packState.value = computeCurrentInstalledState()
                return@withLock true
            }
            try {
                cleanupTempFiles()
                _packState.value = OfflineVoicePackState.Downloading(
                    percent = 0,
                    downloadedMb = 0,
                    totalMb = (ESTIMATED_ARCHIVE_BYTES / (1024L * 1024L)).toInt(),
                )

                val request = Request.Builder()
                    .url(KOKORO_MODEL_URL)
                    .header("User-Agent", "BideoStudio/2.0")
                    .build()

                httpClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val msg = "Download failed (HTTP ${resp.code})"
                        BideoDiagnostics.record("OfflineKokoro", msg, KOKORO_MODEL_URL)
                        _packState.value = OfflineVoicePackState.Error("Couldn't download offline voice. Check internet and retry.")
                        return@withLock false
                    }
                    val body = resp.body ?: run {
                        _packState.value = OfflineVoicePackState.Error("Empty download response. Please retry.")
                        return@withLock false
                    }
                    val totalBytes = body.contentLength().takeIf { it > 1_000_000L } ?: ESTIMATED_ARCHIVE_BYTES
                    val totalMb = (totalBytes / (1024L * 1024L)).toInt().coerceAtLeast(1)

                    body.byteStream().use { input ->
                        FileOutputStream(archivePartFile).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var downloaded = 0L
                            var lastPercent = -1
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                if (pct != lastPercent) {
                                    lastPercent = pct
                                    _packState.value = OfflineVoicePackState.Downloading(
                                        percent = pct,
                                        downloadedMb = (downloaded / (1024L * 1024L)).toInt(),
                                        totalMb = totalMb,
                                    )
                                }
                            }
                            output.flush()
                        }
                    }
                }

                currentCoroutineContext().ensureActive()
                _packState.value = OfflineVoicePackState.Installing

                extractTarBz2Safely(archivePartFile, stagingDir)
                val unpackedRoot = findModelRoot(stagingDir) ?: run {
                    cleanupTempFiles()
                    BideoDiagnostics.record("OfflineKokoro", "Missing Kokoro files after extract", stagingDir.absolutePath)
                    _packState.value = OfflineVoicePackState.Error("Voice pack was incomplete. Please retry.")
                    return@withLock false
                }

                // Atomically replace target directory
                engineMutex.withLock {
                    unloadLocked()
                    val dst = modelDir
                    if (dst.exists()) dst.deleteRecursively()
                    if (!unpackedRoot.renameTo(dst)) {
                        unpackedRoot.copyRecursively(dst, overwrite = true)
                    }
                    File(dst, READY_MARKER).writeText("kokoro-int8-multi-lang-v1_0")
                }

                cleanupTempFiles()
                val readyState = computeCurrentInstalledState()
                _packState.value = readyState
                Log.i(OFFLINE_TTS_TAG, "Installed Kokoro-82M offline voice pack: $readyState")
                BideoDiagnostics.record("OfflineKokoro", "Offline Kokoro-82M installed", "$readyState")
                true
            } catch (e: CancellationException) {
                cleanupTempFiles()
                _packState.value = computeCurrentInstalledState()
                throw e
            } catch (e: Throwable) {
                cleanupTempFiles()
                Log.w(OFFLINE_TTS_TAG, "Offline voice pack install failed: ${e.message}", e)
                BideoDiagnostics.recordError("OfflineKokoro", e, "downloadAndInstall")
                val friendly = when {
                    e.message.orEmpty().contains("ENOSPC", ignoreCase = true) ||
                        e.message.orEmpty().contains("No space", ignoreCase = true) ->
                        "Not enough storage (~200 MB needed)."
                    else -> "Offline voice download failed. Please retry."
                }
                _packState.value = OfflineVoicePackState.Error(friendly)
                false
            }
        }
    }

    suspend fun removeModel() = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            engineMutex.withLock {
                unloadLocked()
                runCatching { modelDir.deleteRecursively() }
                cleanupTempFiles()
                _packState.value = OfflineVoicePackState.NotInstalled
            }
        }
    }

    /**
     * Synthesizes a single narration line or preview completely offline on the device CPU.
     * Returns mastered 44.1 kHz mono 16-bit PCM matching Bideo's studio voice pipeline.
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
        if (cleaned.isBlank() || !isInstalled()) return@withContext null

        engineMutex.withLock {
            try {
                currentCoroutineContext().ensureActive()
                val voiceName = OpenSourceStudioTtsClient.resolveKokoroVoice(language, persona)
                val (langCode, lexiconFileName) = resolveLanguageConfig(language, voiceName)
                val engine = ensureEngineLocked(langCode, lexiconFileName) ?: return@withLock null
                val sid = resolveSpeakerId(voiceName, speakerMap)
                val emotionPaceAdjust = when (emotion) {
                    VoiceEmotion.EXCITED -> 1.05f
                    VoiceEmotion.CINEMATIC -> 0.96f
                    VoiceEmotion.DRAMATIC -> 0.93f
                    VoiceEmotion.INTIMATE -> 0.94f
                    VoiceEmotion.AUTO -> 1.0f
                }
                val finalSpeed = (speechRate * emotionPaceAdjust).coerceIn(0.75f, 1.35f)

                val generated = engine.generate(text = cleaned, sid = sid, speed = finalSpeed)
                val samples = generated.samples
                val srcRate = generated.sampleRate.coerceIn(8_000, 48_000)
                if (!isHealthyGeneratedAudio(samples)) {
                    Log.w(OFFLINE_TTS_TAG, "Rejected corrupted/silent Kokoro INT8 output ($voiceName, lang=$langCode, len=${samples.size})")
                    BideoDiagnostics.record(
                        "OfflineKokoro",
                        "Rejected corrupted INT8 output; falling back",
                        "voice=$voiceName lang=$langCode samples=${samples.size}",
                    )
                    return@withLock null
                }

                val raw16Bit = floatSamplesToPcm16Le(samples)
                val resampled = StudioAudioMixer.resampleToMono16Bit(
                    pcmBytes = raw16Bit,
                    srcSampleRate = srcRate,
                    srcChannels = 1,
                    targetRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                )
                val trimmed = StudioAudioMixer.trimEdgeSilence(resampled, StudioAudioMixer.MASTER_SAMPLE_RATE)
                val mastered = StudioAudioMixer.masterVoicePcm(trimmed, StudioAudioMixer.MASTER_SAMPLE_RATE)
                val bytesPerSec = StudioAudioMixer.MASTER_SAMPLE_RATE * 2
                val durationMs = ((mastered.size.toLong() * 1000L) / bytesPerSec.coerceAtLeast(1))
                    .coerceIn(900L, maxDurationMs)

                Log.i(
                    OFFLINE_TTS_TAG,
                    "Synthesized offline Kokoro voice $voiceName (sid=$sid, ${durationMs}ms, ${persona.genderLabel})",
                )
                SynthesizedAudioClip(
                    pcmBytes = mastered,
                    sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                    channelCount = 1,
                    durationMs = durationMs,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(OFFLINE_TTS_TAG, "Offline Kokoro synthesis failed: ${e.message}", e)
                BideoDiagnostics.recordError("OfflineKokoro", e, "synthesizeLine")
                null
            }
        }
    }

    /**
     * Synthesizes every scene locally using the exact same gender-locked Kokoro speaker ID and
     * loudness-matches consecutive scenes for a seamless studio soundtrack.
     */
    suspend fun synthesizeScenes(
        sceneTexts: List<String>,
        language: String,
        persona: VoicePersona,
        speechRate: Float = 1.0f,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): List<SynthesizedAudioClip>? = withContext(Dispatchers.IO) {
        if (sceneTexts.isEmpty() || !isInstalled()) return@withContext null
        val clips = mutableListOf<SynthesizedAudioClip>()
        for (line in sceneTexts) {
            currentCoroutineContext().ensureActive()
            val clip = synthesizeLine(
                text = line,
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
        runCatching {
            ttsInstance?.release()
            ttsInstance = null
            loadedLangKey = null
        }
    }

    private fun unloadLocked() {
        runCatching { ttsInstance?.release() }
        ttsInstance = null
        loadedLangKey = null
    }

    private fun ensureEngineLocked(langCode: String, lexiconFileName: String?): OfflineTts? {
        val requestedKey = "$langCode:${lexiconFileName.orEmpty()}"
        if (loadedLangKey == requestedKey) {
            ttsInstance?.let { return it }
        } else {
            unloadLocked()
        }
        val dir = modelDir
        val modelFile = resolveModelFile(dir) ?: return null
        val voicesFile = File(dir, "voices.bin")
        val tokensFile = File(dir, "tokens.txt")
        val dataDir = File(dir, "espeak-ng-data")
        if (!voicesFile.exists() || !tokensFile.exists() || !dataDir.isDirectory) return null

        speakerMap = readSpeakerMapFromOnnx(modelFile).ifEmpty { DEFAULT_KOKORO_V1_SPEAKER_IDS }

        // Pass only the matching lexicon (never apply English lexicons to Hindi Devanagari text)
        val lexiconPath = lexiconFileName
            ?.let { File(dir, it) }
            ?.takeIf { it.exists() }
            ?.absolutePath
            .orEmpty()

        // Keep 2 threads for consistent INT8 stability on ARM Android CPUs
        val threads = 2
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = modelFile.absolutePath,
                    voices = voicesFile.absolutePath,
                    tokens = tokensFile.absolutePath,
                    dataDir = dataDir.absolutePath,
                    lexicon = lexiconPath,
                    lang = langCode,
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu",
            ),
        )
        val instance = OfflineTts(assetManager = null, config = config)
        ttsInstance = instance
        loadedLangKey = requestedKey
        Log.i(OFFLINE_TTS_TAG, "Loaded local Kokoro-82M engine (lang=$langCode, threads=$threads, speakers=${speakerMap.size})")
        return instance
    }

    private fun extractTarBz2Safely(archiveFile: File, targetDir: File) {
        if (targetDir.exists()) targetDir.deleteRecursively()
        targetDir.mkdirs()
        val canonicalRoot = targetDir.canonicalPath + File.separator
        var totalUnpacked = 0L

        BufferedInputStream(FileInputStream(archiveFile), 64 * 1024).use { bis ->
            BZip2CompressorInputStream(bis, true).use { bzip ->
                TarArchiveInputStream(bzip).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        if (entry.isSymbolicLink || entry.isLink) continue
                        val outFile = File(targetDir, entry.name)
                        val outCanonical = outFile.canonicalPath
                        if (!outCanonical.startsWith(canonicalRoot) && outCanonical != targetDir.canonicalPath) {
                            throw SecurityException("Blocked unsafe archive entry: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                val buf = ByteArray(32 * 1024)
                                while (true) {
                                    val r = tar.read(buf)
                                    if (r <= 0) break
                                    totalUnpacked += r
                                    if (totalUnpacked > MAX_UNPACKED_BYTES) {
                                        throw IllegalStateException("Archive exceeded max unpacked size limit")
                                    }
                                    fos.write(buf, 0, r)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun cleanupTempFiles() {
        runCatching { if (archivePartFile.exists()) archivePartFile.delete() }
        runCatching { if (stagingDir.exists()) stagingDir.deleteRecursively() }
    }

    companion object {
        // Verified speaker IDs for official `kokoro-multi-lang-v1_0` (53 speakers, em_santa omitted)
        internal val DEFAULT_KOKORO_V1_SPEAKER_IDS: Map<String, Int> = mapOf(
            "af_alloy" to 0,
            "af_aoede" to 1,
            "af_bella" to 2,
            "af_heart" to 3,
            "af_jessica" to 4,
            "af_kore" to 5,
            "af_nicole" to 6,
            "af_nova" to 7,
            "af_river" to 8,
            "af_sarah" to 9,
            "af_sky" to 10,
            "am_adam" to 11,
            "am_echo" to 12,
            "am_eric" to 13,
            "am_fenrir" to 14,
            "am_liam" to 15,
            "am_michael" to 16,
            "am_onyx" to 17,
            "am_puck" to 18,
            "am_santa" to 19,
            "bf_alice" to 20,
            "bf_emma" to 21,
            "bf_isabella" to 22,
            "bf_lily" to 23,
            "bm_daniel" to 24,
            "bm_fable" to 25,
            "bm_george" to 26,
            "bm_lewis" to 27,
            "ef_dora" to 28,
            "em_alex" to 29,
            "ff_siwis" to 30,
            "hf_alpha" to 31,
            "hf_beta" to 32,
            "hm_omega" to 33,
            "hm_psi" to 34,
        )

        private val SPEAKER_PAIR_REGEX = Regex("(\\d{1,3})->([a-z]{2}_[a-z]+)")

        internal fun parseId2SpeakerMetadata(text: String): Map<String, Int> {
            val map = mutableMapOf<String, Int>()
            SPEAKER_PAIR_REGEX.findAll(text).forEach { match ->
                val id = match.groupValues[1].toIntOrNull() ?: return@forEach
                val name = match.groupValues[2].lowercase()
                map[name] = id
            }
            return map
        }

        internal fun resolveSpeakerId(voiceName: String, dynamicMap: Map<String, Int>): Int {
            val key = voiceName.lowercase()
            return dynamicMap[key] ?: DEFAULT_KOKORO_V1_SPEAKER_IDS[key] ?: 33
        }

        internal fun resolveLanguageConfig(language: String, voiceName: String): Pair<String, String?> {
            val isHindi = language.equals("Hindi", ignoreCase = true) ||
                language.equals("Hinglish", ignoreCase = true)
            if (isHindi) return "hi" to null
            return if (voiceName.startsWith("b", ignoreCase = true)) {
                "en-gb" to "lexicon-gb-en.txt"
            } else {
                "en-us" to "lexicon-us-en.txt"
            }
        }

        /**
         * Guards against known `kokoro-int8-multi-lang-v1_0` Android/ARM quantization glitches
         * (all-NaN STFT output on short text and rail-pinned ±1.0 static/buzz).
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
                val a = abs(s)
                if (a >= 0.985f) railPinned++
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

        private fun resolveModelFile(dir: File): File? {
            val int8 = File(dir, "model.int8.onnx")
            if (int8.exists() && int8.length() > 1_000_000L) return int8
            val fp32 = File(dir, "model.onnx")
            if (fp32.exists() && fp32.length() > 1_000_000L) return fp32
            return null
        }

        private fun findModelRoot(staging: File): File? {
            if (resolveModelFile(staging) != null && File(staging, "voices.bin").exists()) return staging
            return staging.listFiles()?.firstOrNull { child ->
                child.isDirectory && resolveModelFile(child) != null && File(child, "voices.bin").exists()
            }
        }

        private fun readSpeakerMapFromOnnx(modelFile: File): Map<String, Int> {
            return runCatching {
                val len = modelFile.length()
                val tailSize = minOf(len, 512L * 1024L).toInt()
                val tail = ByteArray(tailSize)
                RandomAccessFile(modelFile, "r").use { raf ->
                    raf.seek((len - tailSize).coerceAtLeast(0L))
                    raf.readFully(tail)
                }
                val ascii = String(tail, Charsets.ISO_8859_1)
                parseId2SpeakerMetadata(ascii)
            }.getOrDefault(emptyMap())
        }

        private fun directorySizeBytes(dir: File): Long {
            if (!dir.exists()) return 0L
            return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }
}
