package com.example.ai

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import com.example.data.VoiceEmotion
import com.example.data.VoicePersona
import com.example.diagnostics.BideoDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

private const val OS_TTS_TAG = "OpenSourceStudioTts"
private const val MAX_STUDIO_AUDIO_BYTES = 12_000_000

/**
 * Zero-key client for top open-source GitHub ElevenLabs-competitor voice engines via their
 * official public Gradio 5 APIs:
 * 1. GitHub `resemble-ai/chatterbox` (Chatterbox Multilingual — MIT License, 500M expressive
 *    emotion-controlled cinema voice actor supporting Hindi & English with `exaggeration` & `cfg`)
 * 2. GitHub `hexgrad/kokoro` (Kokoro-82M — Apache 2.0, #1 TTS Arena open-weight voice model with
 *    native Hindi `hm_omega`/`hm_psi`/`hf_alpha`/`hf_beta` & English `am_adam`/`bm_george`/`af_heart` voices)
 *
 * Self-discovers each Space's live `/gradio_api/info` schema dynamically so parameter ordering stays
 * resilient, streams results via `/gradio_api/call/<api>` SSE, decodes studio WAV/MP3 cleanly to
 * 44.1kHz mono 16-bit PCM, and applies studio condenser mastering.
 */
class OpenSourceStudioTtsClient(
    private val cacheDir: File,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val schemaMutex = Mutex()
    private val endpointCache = mutableMapOf<String, DiscoveredEndpoint>()

    private val tempRoot: File
        get() = File(cacheDir, "bideo_os_studio_tts").apply { mkdirs() }

    /**
     * Synthesizes a single preview line or short speech segment via open-source GitHub ElevenLabs
     * competitors (`resemble-ai/chatterbox` & `hexgrad/kokoro`).
     */
    suspend fun synthesizePerformance(
        text: String,
        language: String,
        persona: VoicePersona,
        speechRate: Float = 1.0f,
        genre: String? = null,
        maxDurationMs: Long = 65_000L,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): SynthesizedAudioClip? = withContext(Dispatchers.IO) {
        val cleaned = text.trim()
        if (cleaned.isBlank()) return@withContext null

        val spaces = selectSpacesForRequest(language, persona)
        for (space in spaces) {
            currentCoroutineContext().ensureActive()
            val clip = synthesizeOnSpecificSpace(
                space = space,
                text = cleaned,
                language = language,
                persona = persona,
                speechRate = speechRate.coerceIn(0.75f, 1.35f),
                genre = genre,
                maxDurationMs = maxDurationMs,
                emotion = emotion,
            )
            if (clip != null) return@withContext clip
        }
        null
    }

    /**
     * Synthesizes all [sceneTexts] using ONE locked GitHub open-source Space across every batch
     * so speaker identity never mixes mid-video. Groups consecutive scenes into <=240-char batches
     * (safely under Chatterbox Space's 300-char limit) and slices multi-scene batches cleanly at
     * natural breath valleys.
     */
    suspend fun synthesizeScenesWithLockedSpace(
        sceneTexts: List<String>,
        language: String,
        persona: VoicePersona,
        speechRate: Float = 1.0f,
        genre: String? = null,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): List<SynthesizedAudioClip>? = withContext(Dispatchers.IO) {
        if (sceneTexts.isEmpty()) return@withContext emptyList()
        val clampedRate = speechRate.coerceIn(0.75f, 1.35f)
        val spaces = selectSpacesForRequest(language, persona)

        for (space in spaces) {
            currentCoroutineContext().ensureActive()
            // Indic Parler-TTS produces cleaner, steadier pitch in slightly shorter chunks (~180 chars)
            val maxChars = if (space.family == SpaceFamily.INDIC_PARLER) 180 else 240
            val batches = groupScenesForSpaceBatching(sceneTexts, maxCharsPerBatch = maxChars)
            val allSceneClips = mutableListOf<SynthesizedAudioClip>()
            var firstBatchRef: List<SynthesizedAudioClip>? = null
            var spaceSucceeded = true

            for (batch in batches) {
                currentCoroutineContext().ensureActive()
                val batchScript = if (batch.size == 1) {
                    batch[0].trim()
                } else {
                    batch.joinToString("\n\n") { line ->
                        val t = line.trim()
                        if (t.endsWith(".") || t.endsWith("!") || t.endsWith("?") || t.endsWith("।")) t else "$t."
                    }
                }
                val batchClip = synthesizeOnSpecificSpace(
                    space = space,
                    text = batchScript,
                    language = language,
                    persona = persona,
                    speechRate = clampedRate,
                    genre = genre,
                    maxDurationMs = 65_000L,
                    emotion = emotion,
                )
                if (batchClip == null || batchClip.pcmBytes == null || batchClip.pcmBytes.isEmpty()) {
                    BideoDiagnostics.record(
                        "OpenSourceTTS",
                        "${space.repoName} batch failed",
                        "persona=${persona.apiValue} gender=${persona.genderLabel} lang=$language",
                    )
                    spaceSucceeded = false
                    break
                }
                val batchClips = if (batch.size == 1) {
                    listOf(batchClip)
                } else {
                    val minExpectedMs = (batch.size * 750L).coerceAtMost(6_000L)
                    if (batchClip.durationMs < minExpectedMs) {
                        Log.w(
                            OS_TTS_TAG,
                            "${space.repoName} batch unexpectedly short (${batchClip.durationMs}ms for ${batch.size} scenes)",
                        )
                        BideoDiagnostics.record(
                            "OpenSourceTTS",
                            "${space.repoName} audio too short",
                            "${batchClip.durationMs}ms for ${batch.size} scenes",
                        )
                        spaceSucceeded = false
                        break
                    }
                    VoiceoverSynthesizer.splitContinuousPerformanceAtBreathValleys(
                        fullPcm = batchClip.pcmBytes,
                        sampleRate = batchClip.sampleRate,
                        sceneTexts = batch,
                    )
                }
                val matched = if (firstBatchRef != null) {
                    VoiceoverSynthesizer.matchBatchLoudness(firstBatchRef, batchClips)
                } else {
                    firstBatchRef = batchClips
                    batchClips
                }
                allSceneClips.addAll(matched)
            }

            if (spaceSucceeded && allSceneClips.size == sceneTexts.size) {
                Log.i(
                    OS_TTS_TAG,
                    "Locked open-source ${space.repoName} across ${batches.size} batch(es) -> ${allSceneClips.size} scenes (${persona.genderLabel}/${persona.apiValue})",
                )
                return@withContext allSceneClips
            }
        }
        null
    }

    private suspend fun synthesizeOnSpecificSpace(
        space: OpenSourceSpaceTarget,
        text: String,
        language: String,
        persona: VoicePersona,
        speechRate: Float,
        genre: String?,
        maxDurationMs: Long,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): SynthesizedAudioClip? {
        val audioBytes = callGradioSpaceTts(
            space = space,
            text = text,
            language = language,
            persona = persona,
            speechRate = speechRate,
            genre = genre,
            emotion = emotion,
        ) ?: return null

        val pcm44k = decodeDownloadedStudioAudio(audioBytes)
        if (pcm44k != null && pcm44k.size >= 1_200) {
            val trimmed = StudioAudioMixer.trimEdgeSilence(pcm44k, StudioAudioMixer.MASTER_SAMPLE_RATE)
            val mastered = StudioAudioMixer.masterVoicePcm(trimmed, StudioAudioMixer.MASTER_SAMPLE_RATE)
            val bytesPerSec = StudioAudioMixer.MASTER_SAMPLE_RATE * 2
            val durationMs = ((mastered.size.toLong() * 1000L) / bytesPerSec.coerceAtLeast(1))
                .coerceIn(1_100L, maxDurationMs)
            Log.i(
                OS_TTS_TAG,
                "Synthesized studio voice via GitHub ${space.repoName} (${durationMs}ms)",
            )
            return SynthesizedAudioClip(
                pcmBytes = mastered,
                sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                channelCount = 1,
                durationMs = durationMs,
            )
        }
        return null
    }

    private suspend fun callGradioSpaceTts(
        space: OpenSourceSpaceTarget,
        text: String,
        language: String,
        persona: VoicePersona,
        speechRate: Float,
        genre: String?,
        emotion: VoiceEmotion = VoiceEmotion.AUTO,
    ): ByteArray? {
        val endpoint = discoverEndpoint(space) ?: return null
        val payloadJson = buildGradioCallPayload(
            endpoint = endpoint,
            space = space,
            text = text,
            language = language,
            persona = persona,
            speechRate = speechRate,
            genre = genre,
            emotion = emotion,
        )

        val apiSlug = endpoint.apiName.trimStart('/')
        val callUrl = "${space.baseUrl}/gradio_api/call/$apiSlug"
        if (!isAllowedStudioTtsUrl(callUrl)) return null

        val eventId = runCatching {
            val req = Request.Builder()
                .url(callUrl)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "BideoStudio/2.0")
                .post(payloadJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(OS_TTS_TAG, "${space.repoName} call POST failed (HTTP ${resp.code})")
                    BideoDiagnostics.record("OpenSourceTTS", "${space.repoName} HTTP ${resp.code}", callUrl)
                    return@use null
                }
                val body = resp.body?.string().orEmpty()
                JSONObject(body).optString("event_id").trim().takeIf { it.isNotBlank() }
            }
        }.onFailure {
            Log.w(OS_TTS_TAG, "${space.repoName} call POST exception: ${it.message}")
            BideoDiagnostics.recordError("OpenSourceTTS", it, "${space.repoName} POST")
        }.getOrNull() ?: return null

        val streamUrl = "$callUrl/$eventId"
        if (!isAllowedStudioTtsUrl(streamUrl)) return null

        val audioUrl = runCatching {
            val req = Request.Builder()
                .url(streamUrl)
                .header("Accept", "text/event-stream")
                .header("User-Agent", "BideoStudio/2.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val reader = resp.body?.charStream()?.buffered() ?: return@use null
                var currentEvent = ""
                val dataBuffer = StringBuilder()
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("event:") -> {
                            currentEvent = line.removePrefix("event:").trim()
                            dataBuffer.setLength(0)
                        }
                        line.startsWith("data:") -> {
                            dataBuffer.append(line.removePrefix("data:").trim())
                        }
                        line.isBlank() -> {
                            if (currentEvent.equals("complete", ignoreCase = true) && dataBuffer.isNotEmpty()) {
                                return@use extractAudioUrlFromGradioResult(
                                    dataJson = dataBuffer.toString(),
                                    spaceBaseUrl = space.baseUrl,
                                )
                            }
                            if (currentEvent.equals("error", ignoreCase = true)) {
                                Log.w(OS_TTS_TAG, "${space.repoName} SSE error: ${dataBuffer.toString().take(160)}")
                                BideoDiagnostics.record("OpenSourceTTS", "${space.repoName} SSE error", dataBuffer.toString().take(180))
                                return@use null
                            }
                        }
                    }
                }
                if (currentEvent.equals("complete", ignoreCase = true) && dataBuffer.isNotEmpty()) {
                    extractAudioUrlFromGradioResult(dataBuffer.toString(), space.baseUrl)
                } else {
                    null
                }
            }
        }.onFailure {
            Log.w(OS_TTS_TAG, "${space.repoName} SSE stream failed: ${it.message}")
            BideoDiagnostics.recordError("OpenSourceTTS", it, "${space.repoName} SSE")
        }.getOrNull() ?: return null

        return downloadStudioAudioBytes(audioUrl)
    }

    private suspend fun discoverEndpoint(space: OpenSourceSpaceTarget): DiscoveredEndpoint? {
        endpointCache[space.baseUrl]?.let { return it }
        return schemaMutex.withLock {
            endpointCache[space.baseUrl]?.let { return it }
            val infoUrl = "${space.baseUrl}/gradio_api/info"
            if (!isAllowedStudioTtsUrl(infoUrl)) return null
            val rawInfo = runCatching {
                val req = Request.Builder()
                    .url(infoUrl)
                    .header("Accept", "application/json")
                    .header("User-Agent", "BideoStudio/2.0")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()?.take(240_000)
                }
            }.onFailure {
                Log.w(OS_TTS_TAG, "${space.repoName} schema info fetch failed: ${it.message}")
                BideoDiagnostics.recordError("OpenSourceTTS", it, "${space.repoName} schema")
            }.getOrNull() ?: return null

            val discovered = parseGradioInfoForTtsEndpoint(rawInfo)
            if (discovered != null) {
                endpointCache[space.baseUrl] = discovered
            }
            discovered
        }
    }

    private fun downloadStudioAudioBytes(url: String): ByteArray? {
        if (!isAllowedStudioTtsUrl(url)) return null
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "BideoStudio/2.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val stream = resp.body?.byteStream() ?: return@use null
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16_384)
                var total = 0
                while (true) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_STUDIO_AUDIO_BYTES) return@use null
                    out.write(buf, 0, read)
                }
                out.toByteArray().takeIf { it.size >= 1_024 }
            }
        }.onFailure {
            Log.w(OS_TTS_TAG, "Studio TTS audio download failed: ${it.message}")
        }.getOrNull()
    }

    private fun decodeDownloadedStudioAudio(audioBytes: ByteArray): ByteArray? {
        // Fast pure-Kotlin WAV decoder handles 16/24/32-bit PCM, IEEE Float, and WAVE_FORMAT_EXTENSIBLE
        // up to 68 seconds (never truncated by short SFX duration limits!).
        val isRiffWav = audioBytes.size > 44 &&
            audioBytes[0] == 'R'.code.toByte() &&
            audioBytes[1] == 'I'.code.toByte() &&
            audioBytes[2] == 'F'.code.toByte() &&
            audioBytes[3] == 'F'.code.toByte()
        if (isRiffWav) {
            val decodedWav = ProSfxEngine.decodeWavToMono24kPcm(
                wavBytes = audioBytes,
                targetSampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                maxDurationSec = 68.0f,
            )
            if (decodedWav != null && decodedWav.size >= 1_200) {
                return decodedWav
            }
        }

        // MediaCodec fallback for MP3/OGG/FLAC/M4A or exotic WAV container streams
        val ext = when {
            isRiffWav -> "wav"
            audioBytes.size > 4 && audioBytes[0] == 'f'.code.toByte() && audioBytes[1] == 'L'.code.toByte() -> "flac"
            audioBytes.size > 4 && audioBytes[0] == 'O'.code.toByte() && audioBytes[1] == 'g'.code.toByte() -> "ogg"
            else -> "mp3"
        }
        val tmpFile = File(tempRoot, "os_tts_${System.nanoTime()}.$ext")
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        return synchronized(StudioCodecFactory.audioCodecLock) {
            try {
                tmpFile.writeBytes(audioBytes)
                val extMedia = MediaExtractor().apply { setDataSource(tmpFile.absolutePath) }
                extractor = extMedia

            var audioTrack = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extMedia.trackCount) {
                val fmt = extMedia.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrack < 0 || trackFormat == null) return null

            extMedia.selectTrack(audioTrack)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return null
            val dec = StudioCodecFactory.createDecoder(mime).apply {
                configure(trackFormat, null, null, 0)
                start()
            }
            codec = dec

            var outSampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                24_000
            }
            var outChannels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            val rawPcm = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var loops = 0

            while (!outputDone && loops++ < 5_000) {
                val maxDecodedBytes = outSampleRate * outChannels * 2 * 65
                if (!inputDone) {
                    val inIdx = dec.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = dec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val size = extMedia.readSampleData(inBuf, 0)
                            if (size < 0) {
                                dec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                dec.queueInputBuffer(inIdx, 0, size, extMedia.sampleTime, 0)
                                extMedia.advance()
                            }
                        }
                    }
                }
                val outIdx = dec.dequeueOutputBuffer(info, 5_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = dec.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            outSampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            outChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = dec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && rawPcm.size() < maxDecodedBytes) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val chunk = ByteArray(info.size)
                            outBuf.get(chunk)
                            rawPcm.write(chunk)
                        }
                        dec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 ||
                            rawPcm.size() >= maxDecodedBytes
                        ) {
                            outputDone = true
                        }
                    }
                }
            }

            val decoded = rawPcm.toByteArray()
            if (decoded.size < 800) null
            else StudioAudioMixer.resampleToMono16Bit(
                pcmBytes = decoded,
                srcSampleRate = outSampleRate,
                srcChannels = outChannels,
                targetRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
            )
        } catch (e: Exception) {
            Log.w(OS_TTS_TAG, "MediaCodec decode failed for open-source TTS audio: ${e.message}")
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
            runCatching { tmpFile.delete() }
        }
        }
    }

    internal enum class SpaceFamily {
        INDIC_PARLER,
        CHATTERBOX,
        KOKORO,
    }

    internal data class OpenSourceSpaceTarget(
        val repoName: String,
        val baseUrl: String,
        val family: SpaceFamily,
    )

    internal data class GradioParamSpec(
        val name: String,
        val label: String,
        val component: String,
        val defaultValue: Any?,
        val hasDefault: Boolean,
        val choices: List<String>,
    )

    internal data class DiscoveredEndpoint(
        val apiName: String,
        val params: List<GradioParamSpec>,
    )

    companion object {
        private val ALLOWED_STUDIO_TTS_HOSTS = setOf(
            "ai4bharat-indic-parler-tts.hf.space",
            "hexgrad-kokoro-tts.hf.space",
            "leonelhs-kokoro-tts-hindi.hf.space",
            "resembleai-chatterbox-multilingual-tts.hf.space",
            "resembleai-chatterbox-multilingual-tts-hi.hf.space",
            "resembleai-chatterbox.hf.space",
        )

        private val SPACE_INDIC_PARLER = OpenSourceSpaceTarget(
            repoName = "ai4bharat/indic-parler-tts",
            baseUrl = "https://ai4bharat-indic-parler-tts.hf.space",
            family = SpaceFamily.INDIC_PARLER,
        )
        private val SPACE_KOKORO = OpenSourceSpaceTarget(
            repoName = "hexgrad/kokoro",
            baseUrl = "https://hexgrad-kokoro-tts.hf.space",
            family = SpaceFamily.KOKORO,
        )
        private val SPACE_KOKORO_HI = OpenSourceSpaceTarget(
            repoName = "leonelhs/kokoro-tts-hindi",
            baseUrl = "https://leonelhs-kokoro-tts-hindi.hf.space",
            family = SpaceFamily.KOKORO,
        )

        internal fun selectSpacesForRequest(
            language: String,
            persona: VoicePersona,
        ): List<OpenSourceSpaceTarget> {
            val isHindi = language.equals("Hindi", ignoreCase = true) ||
                language.equals("Hinglish", ignoreCase = true)
            // Every engine in this list enforces deterministic gender-locked voices (zero un-cloned
            // Chatterbox random gender flips):
            // - Hindi/Hinglish: AI4Bharat Indic Parler-TTS (native Hindi speakers Rohit/Divya/Aman/Rani
            //   with natural emotion/pitch prompts) -> Kokoro-82M (`hm_*`/`hf_*`) -> Hindi Kokoro mirror.
            // - English: Kokoro-82M (#1 open-weight TTS Arena model, fast CPU) -> Indic Parler-TTS.
            return if (isHindi) {
                listOf(SPACE_INDIC_PARLER, SPACE_KOKORO, SPACE_KOKORO_HI)
            } else {
                listOf(SPACE_KOKORO, SPACE_INDIC_PARLER)
            }
        }

        internal fun buildIndicParlerDescription(
            language: String,
            persona: VoicePersona,
            speechRate: Float,
            genre: String?,
            emotion: VoiceEmotion = VoiceEmotion.AUTO,
        ): String {
            val isHindi = language.equals("Hindi", ignoreCase = true) ||
                language.equals("Hinglish", ignoreCase = true)
            val speakerName = if (isHindi) {
                when (persona) {
                    VoicePersona.STORYTELLER -> "Rohit"
                    VoicePersona.WARM_FEMALE -> "Divya"
                    VoicePersona.ENERGETIC -> "Aman"
                    VoicePersona.CINEMATIC_DEEP -> "Rohit"
                    VoicePersona.CALM_CLEAR -> "Rani"
                }
            } else {
                when (persona) {
                    VoicePersona.STORYTELLER -> "Kabir"
                    VoicePersona.WARM_FEMALE -> "Divya"
                    VoicePersona.ENERGETIC -> "Kabir"
                    VoicePersona.CINEMATIC_DEEP -> "Rohit"
                    VoicePersona.CALM_CLEAR -> "Rani"
                }
            }
            val genderWord = if (persona.isFemale) "female" else "male"
            val voiceCharacter = when (persona) {
                VoicePersona.STORYTELLER -> "warm, deep, expressive $genderWord storytelling voice"
                VoicePersona.WARM_FEMALE -> "warm, silky, expressive $genderWord voice"
                VoicePersona.ENERGETIC -> "energetic, bright, lively $genderWord creator voice"
                VoicePersona.CINEMATIC_DEEP -> "low-pitched, resonant, commanding $genderWord movie-trailer voice"
                VoicePersona.CALM_CLEAR -> "calm, soothing, crystal-clear $genderWord documentary voice"
            }
            val paceWord = when {
                speechRate >= 1.12f -> "slightly fast pace"
                speechRate <= 0.90f -> "slow, unhurried pace"
                else -> "moderate natural pace"
            }
            val moodHint = when (emotion) {
                VoiceEmotion.CINEMATIC -> "dramatic cinematic gravitas and expressive pauses"
                VoiceEmotion.EXCITED -> "very expressive, upbeat, enthusiastic delivery"
                VoiceEmotion.INTIMATE -> "gentle, close-mic intimate warmth"
                VoiceEmotion.DRAMATIC -> "suspenseful, intense, controlled dramatic tension"
                VoiceEmotion.AUTO -> when (genre?.trim()?.lowercase()) {
                    "action" -> "dramatic, energetic action narration"
                    "horror" -> "hushed, suspenseful, tense narration"
                    "comedy" -> "playful, animated, expressive delivery"
                    "motivational" -> "heartfelt, inspiring, warm delivery"
                    else -> "very expressive and animated natural narration"
                }
            }
            return "$speakerName speaks as a $genderWord speaker with a $voiceCharacter at a $paceWord, with $moodHint. The recording is of very high studio quality with the voice sounding clear, close, and crisp with no background noise."
        }

        internal fun groupScenesForSpaceBatching(
            sceneTexts: List<String>,
            maxCharsPerBatch: Int = 240,
        ): List<List<String>> {
            if (sceneTexts.isEmpty()) return emptyList()
            val batches = mutableListOf<List<String>>()
            var current = mutableListOf<String>()
            var currentChars = 0
            for (scene in sceneTexts) {
                val len = scene.trim().length
                if (current.isNotEmpty() && currentChars + len + 4 > maxCharsPerBatch) {
                    batches.add(current)
                    current = mutableListOf()
                    currentChars = 0
                }
                current.add(scene)
                currentChars += len + 4
            }
            if (current.isNotEmpty()) batches.add(current)
            return batches
        }

        internal fun resolveKokoroVoice(language: String, persona: VoicePersona): String {
            val isHindi = language.equals("Hindi", ignoreCase = true) ||
                language.equals("Hinglish", ignoreCase = true)
            return if (isHindi) {
                when (persona) {
                    VoicePersona.STORYTELLER -> "hm_omega"
                    VoicePersona.WARM_FEMALE -> "hf_alpha"
                    VoicePersona.ENERGETIC -> "hm_psi"
                    VoicePersona.CINEMATIC_DEEP -> "hm_omega"
                    VoicePersona.CALM_CLEAR -> "hf_beta"
                }
            } else {
                when (persona) {
                    VoicePersona.STORYTELLER -> "am_adam"
                    VoicePersona.WARM_FEMALE -> "af_heart"
                    VoicePersona.ENERGETIC -> "am_michael"
                    VoicePersona.CINEMATIC_DEEP -> "bm_george"
                    VoicePersona.CALM_CLEAR -> "af_bella"
                }
            }
        }

        internal fun isAllowedStudioTtsUrl(url: String): Boolean {
            return runCatching {
                val uri = URI(url)
                val scheme = uri.scheme?.lowercase()
                val host = uri.host?.lowercase()
                scheme == "https" &&
                    host != null &&
                    host in ALLOWED_STUDIO_TTS_HOSTS &&
                    !url.contains("..")
            }.getOrDefault(false)
        }

        /**
         * Parses Gradio 5 `/gradio_api/info` JSON and picks the primary TTS synthesis endpoint
         * (accepts text input and returns audio output).
         */
        internal fun parseGradioInfoForTtsEndpoint(infoJson: String): DiscoveredEndpoint? {
            return runCatching {
                val root = JSONObject(infoJson)
                val named = root.optJSONObject("named_endpoints") ?: return@runCatching null
                var bestEndpoint: DiscoveredEndpoint? = null
                var bestScore = Int.MIN_VALUE

                val keys = named.keys()
                while (keys.hasNext()) {
                    val apiName = keys.next()
                    val epObj = named.optJSONObject(apiName) ?: continue
                    val paramsArr = epObj.optJSONArray("parameters") ?: continue
                    val returnsArr = epObj.optJSONArray("returns") ?: continue

                    var returnsAudio = false
                    for (r in 0 until returnsArr.length()) {
                        val ret = returnsArr.optJSONObject(r) ?: continue
                        val comp = ret.optString("component").lowercase()
                        val typeStr = ret.optJSONObject("type")?.optString("type").orEmpty().lowercase()
                        if ("audio" in comp || "filepath" in typeStr) {
                            returnsAudio = true
                        }
                    }
                    if (!returnsAudio) continue

                    val params = mutableListOf<GradioParamSpec>()
                    var hasTextInput = false
                    for (p in 0 until paramsArr.length()) {
                        val pObj = paramsArr.optJSONObject(p) ?: continue
                        val pName = pObj.optString("parameter_name").trim()
                        val label = pObj.optString("label").trim()
                        val comp = pObj.optString("component").trim()
                        val hasDef = pObj.optBoolean("parameter_has_default", false)
                        val defVal = if (hasDef && !pObj.isNull("parameter_default")) {
                            pObj.opt("parameter_default")
                        } else {
                            null
                        }
                        val choices = mutableListOf<String>()
                        val enumArr = pObj.optJSONObject("type")?.optJSONArray("enum")
                        if (enumArr != null) {
                            for (c in 0 until enumArr.length()) {
                                val s = enumArr.optString(c).trim()
                                if (s.isNotBlank()) choices.add(s)
                            }
                        }
                        if (comp.equals("Textbox", ignoreCase = true) ||
                            "text" in pName.lowercase() ||
                            "text" in label.lowercase()
                        ) {
                            hasTextInput = true
                        }
                        params.add(
                            GradioParamSpec(
                                name = pName,
                                label = label,
                                component = comp,
                                defaultValue = defVal,
                                hasDefault = hasDef,
                                choices = choices,
                            )
                        )
                    }
                    if (!hasTextInput || params.isEmpty()) continue

                    val nameLow = apiName.lowercase()
                    var score = 10
                    if ("generate" in nameLow || "tts" in nameLow || "synth" in nameLow || "predict" in nameLow) {
                        score += 30
                    }
                    if ("generate_first" in nameLow || "generate_tts" in nameLow) {
                        score += 20
                    }
                    if ("token" in nameLow || "random" in nameLow || "sample" in nameLow ||
                        "load" in nameLow || "example" in nameLow || "preset" in nameLow
                    ) {
                        score -= 40
                    }

                    if (score > bestScore) {
                        bestScore = score
                        bestEndpoint = DiscoveredEndpoint(apiName = apiName, params = params)
                    }
                }
                bestEndpoint
            }.getOrNull()
        }

        /**
         * Builds the exact Gradio `{"data": [...]}` JSON payload for [endpoint] using discovered
         * parameter names, component types, defaults, and enum choices.
         */
        internal fun buildGradioCallPayload(
            endpoint: DiscoveredEndpoint,
            space: OpenSourceSpaceTarget,
            text: String,
            language: String,
            persona: VoicePersona,
            speechRate: Float,
            genre: String?,
            emotion: VoiceEmotion = VoiceEmotion.AUTO,
        ): String {
            val isHindi = language.equals("Hindi", ignoreCase = true) ||
                language.equals("Hinglish", ignoreCase = true)
            val normGenre = genre?.trim()?.lowercase().orEmpty()
            val exaggeration = if (emotion != VoiceEmotion.AUTO) {
                emotion.chatterboxExaggeration
            } else when (normGenre) {
                "action", "comedy" -> 0.72
                "cartoon" -> 0.68
                "horror", "motivational" -> 0.58
                else -> 0.55
            }
            val cfgWeight = if (emotion != VoiceEmotion.AUTO) {
                emotion.chatterboxCfgWeight
            } else when (normGenre) {
                "action", "comedy" -> 0.40
                "horror" -> 0.52
                else -> 0.45
            }
            val kokoroVoice = resolveKokoroVoice(language, persona)
            val parlerDescription = if (space.family == SpaceFamily.INDIC_PARLER) {
                buildIndicParlerDescription(
                    language = language,
                    persona = persona,
                    speechRate = speechRate,
                    genre = genre,
                    emotion = emotion,
                )
            } else {
                ""
            }
            var assignedText = false

            val dataArr = JSONArray()
            for (param in endpoint.params) {
                val hay = "${param.name} ${param.label}".lowercase()
                val compLow = param.component.lowercase()

                val value: Any? = when {
                    // Check description/style parameter FIRST so Indic Parler-TTS's Textbox description
                    // never steals the spoken transcript slot regardless of UI argument ordering.
                    space.family == SpaceFamily.INDIC_PARLER &&
                        ("desc" in hay || "instruct" in hay || "style" in hay || "caption" in hay) -> {
                        parlerDescription
                    }
                    !assignedText && (compLow == "textbox" || "text" in hay || "prompt" in hay || "input" in hay) &&
                        "audio" !in hay && "voice" !in hay && "lang" !in hay && "desc" !in hay -> {
                        assignedText = true
                        text
                    }
                    "lang" in hay -> {
                        pickMatchingChoice(
                            choices = param.choices,
                            preferred = if (isHindi) listOf("hi", "hindi", "h") else listOf("en", "english", "a"),
                            fallback = if (isHindi) "hi" else "en",
                        )
                    }
                    "voice" in hay || "speaker" in hay -> {
                        if (space.family == SpaceFamily.KOKORO) {
                            pickMatchingChoice(
                                choices = param.choices,
                                preferred = listOf(kokoroVoice),
                                fallback = kokoroVoice,
                            )
                        } else {
                            param.defaultValue
                        }
                    }
                    "speed" in hay || "rate" in hay -> {
                        speechRate.coerceIn(0.75f, 1.35f).toDouble()
                    }
                    "exaggerat" in hay || "emotion" in hay -> {
                        exaggeration
                    }
                    "cfg" in hay || "pace" in hay -> {
                        cfgWeight
                    }
                    "temp" in hay -> {
                        0.8
                    }
                    "seed" in hay -> {
                        42 + persona.ordinal
                    }
                    "gpu" in hay -> {
                        // Kokoro-82M runs fast on CPU and avoids Hugging Face ZeroGPU anonymous IP quota limits!
                        space.family != SpaceFamily.KOKORO
                    }
                    "audio" in compLow || "file" in compLow || "audio" in hay -> {
                        if (param.hasDefault) param.defaultValue else JSONObject.NULL
                    }
                    param.hasDefault && param.defaultValue != null -> param.defaultValue
                    else -> JSONObject.NULL
                }

                dataArr.put(value ?: JSONObject.NULL)
            }

            return JSONObject().put("data", dataArr).toString()
        }

        private fun pickMatchingChoice(
            choices: List<String>,
            preferred: List<String>,
            fallback: String,
        ): String {
            if (choices.isEmpty()) return fallback
            for (pref in preferred) {
                choices.firstOrNull { it.equals(pref, ignoreCase = true) }?.let { return it }
            }
            for (pref in preferred) {
                choices.firstOrNull { it.lowercase().contains(pref.lowercase()) }?.let { return it }
            }
            return fallback
        }

        /**
         * Extracts the generated studio audio URL from Gradio 5 SSE `complete` JSON data array.
         */
        internal fun extractAudioUrlFromGradioResult(
            dataJson: String,
            spaceBaseUrl: String,
        ): String? {
            return runCatching {
                val arr = JSONArray(dataJson)
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i) ?: continue
                    val candidate = when (item) {
                        is JSONObject -> {
                            item.optString("url").trim().ifBlank {
                                val path = item.optString("path").trim()
                                if (path.isNotBlank()) "${spaceBaseUrl.trimEnd('/')}/gradio_api/file=$path" else ""
                            }
                        }
                        is String -> {
                            val s = item.trim()
                            when {
                                s.startsWith("https://") -> s
                                s.startsWith("/") -> "${spaceBaseUrl.trimEnd('/')}/gradio_api/file=$s"
                                else -> ""
                            }
                        }
                        else -> ""
                    }
                    if (candidate.isNotBlank() && isAllowedStudioTtsUrl(candidate)) {
                        return@runCatching candidate
                    }
                }
                null
            }.getOrNull()
        }
    }
}
