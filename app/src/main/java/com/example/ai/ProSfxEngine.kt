package com.example.ai

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sqrt

private const val SFX_TAG = "ProSfxEngine"
private const val WYZOWL_CDN_BASE = "https://cdn.jsdelivr.net/gh/wyzowl/sfx-kit@main/"
private const val WYZOWL_RAW_BASE = "https://raw.githubusercontent.com/wyzowl/sfx-kit/main/"
private const val WYZOWL_CDN_CATALOG_URL = "${WYZOWL_CDN_BASE}sounds.json"
private const val WYZOWL_RAW_CATALOG_URL = "${WYZOWL_RAW_BASE}sounds.json"
private const val MAX_SFX_DOWNLOAD_BYTES = 3_500_000L
private const val MAX_SFX_DURATION_SEC = 2.0f

data class DecodedSfxClip(
    val pcmBytes: ByteArray,
    val syncAtMs: Long = 0L,
    val gainLinear: Float = 0.30f,
    val source: String = "github",
)

internal data class GitHubSfxEntry(
    val id: String,
    val name: String = "",
    val category: String,
    val relativePath: String,
    val description: String,
    val tags: List<String>,
    val useFor: List<String>,
    val avoidFor: List<String> = emptyList(),
    val syncAtMs: Long = 0L,
    val underVoiceoverDb: Float = -3.0f,
    val durationSec: Float = 0f,
) {
    val cdnMirrorUrl: String
        get() = "$WYZOWL_CDN_BASE${relativePath.trimStart('/')}"

    val rawUrl: String
        get() = "$WYZOWL_RAW_BASE${relativePath.trimStart('/')}"
}

internal data class MixkitSfxCandidate(
    val url: String,
    val title: String,
)

/**
 * Studio-grade zero-key SFX fetcher & decoder for Bideo:
 * 1. GitHub open-source `wyzowl/sfx-kit` (320 studio 48kHz 24-bit WAV sound effects with rich
 *    `use_for`, `avoid_for`, `sync.at` beat alignment, and `under_voiceover_db` mixing metadata),
 *    fetched via fast global jsDelivr CDN with raw.githubusercontent.com fallback.
 * 2. Mixkit Free SFX CDN (`assets.mixkit.co/active_storage/sfx/...-preview.mp3`)
 * 3. Wikimedia Commons Audio API (real recorded sound effects)
 * Decodes 16/24/32-bit PCM, IEEE Float, and WAVE_FORMAT_EXTENSIBLE (0xFFFE) WAV purely in Kotlin
 * and MP3/OGG via Android MediaCodec into crisp 44.1kHz mono 16-bit PCM clips cached on disk.
 */
class ProSfxEngine(
    private val cacheDir: File,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val sfxCacheRoot: File
        get() = File(cacheDir, "bideo_sfx_cache").apply { mkdirs() }

    private val catalogMutex = Mutex()
    @Volatile
    private var cachedCatalog: List<GitHubSfxEntry>? = null

    /**
     * Resolves unique scene SFX cues in parallel into decoded 44.1kHz mono 16-bit PCM clips with
     * `sync.at` alignment offsets and per-sound `under_voiceover_db` mix gains.
     */
    suspend fun fetchSfxClipsForKeywords(
        keywords: List<String>,
        genre: String?,
        targetSampleRate: Int = StudioAudioMixer.MASTER_SAMPLE_RATE,
    ): Map<String, DecodedSfxClip> = coroutineScope {
        val uniqueKeywords = keywords
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("none", ignoreCase = true) && !it.equals("null", ignoreCase = true) }
            .distinctBy { it.lowercase() }
            .take(10)
        if (uniqueKeywords.isEmpty()) return@coroutineScope emptyMap()

        val usedKeys = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val semaphore = Semaphore(permits = 3)

        val pairs = uniqueKeywords.map { kw ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val clip = runCatching {
                        fetchAndDecodeSingleSfx(
                            keyword = kw,
                            genre = genre,
                            targetSampleRate = targetSampleRate,
                            usedKeys = usedKeys,
                        )
                    }.onFailure {
                        Log.d(SFX_TAG, "SFX fetch fell back to procedural synth for '$kw': ${it.message}")
                    }.getOrNull()
                    if (clip != null && clip.pcmBytes.isNotEmpty()) kw.lowercase() to clip else null
                }
            }
        }.awaitAll().filterNotNull()

        pairs.toMap()
    }

    private suspend fun fetchAndDecodeSingleSfx(
        keyword: String,
        genre: String?,
        targetSampleRate: Int,
        usedKeys: MutableSet<String>,
    ): DecodedSfxClip? {
        val cacheKey = sha1Short("pcm44_${targetSampleRate}_${genre.orEmpty().lowercase()}_${keyword.lowercase()}")
        val pcmCacheFile = File(sfxCacheRoot, "$cacheKey.pcm")
        val metaCacheFile = File(sfxCacheRoot, "$cacheKey.meta")
        if (pcmCacheFile.exists() && pcmCacheFile.length() in 600L..900_000L && metaCacheFile.exists()) {
            val cached = runCatching {
                val pcm = pcmCacheFile.readBytes()
                val parts = metaCacheFile.readText().trim().split("|")
                val syncAtMs = parts.getOrNull(0)?.toLongOrNull()?.coerceIn(0L, 2_000L) ?: 0L
                val gainLinear = parts.getOrNull(1)?.toFloatOrNull()?.coerceIn(0.14f, 0.45f) ?: 0.30f
                val source = parts.getOrNull(2).orEmpty().ifBlank { "github" }
                DecodedSfxClip(pcmBytes = pcm, syncAtMs = syncAtMs, gainLinear = gainLinear, source = source)
            }.getOrNull()
            if (cached != null && cached.pcmBytes.size >= 600) return cached
        }

        // Tier 1: GitHub open-source `wyzowl/sfx-kit` (320 studio 48kHz 24-bit WAV SFX)
        val catalog = loadGitHubCatalog()
        if (catalog.isNotEmpty()) {
            val ranked = rankGitHubSfxEntries(catalog, keyword, genre, usedKeys)
                .ifEmpty { pickGenreFallbackEntries(catalog, genre, keyword, usedKeys) }
            for (entry in ranked.take(3)) {
                val wavBytes = downloadAllowedAudioBytes(entry.cdnMirrorUrl)
                    ?: downloadAllowedAudioBytes(entry.rawUrl)
                if (wavBytes != null && wavBytes.size > 256) {
                    val pcm = decodeWavToMono24kPcm(wavBytes, targetSampleRate)
                    if (pcm != null && pcm.size >= 600) {
                        usedKeys.add(entry.rawUrl)
                        usedKeys.add(entry.id)
                        // Preserve leading silence so `sync.at` peak timestamp stays frame-accurate!
                        val polished = polishSfxPcm(
                            pcmBytes = pcm,
                            sampleRate = targetSampleRate,
                            preserveLeadIn = true,
                        )
                        val clip = DecodedSfxClip(
                            pcmBytes = polished,
                            syncAtMs = entry.syncAtMs,
                            gainLinear = dbToSfxGain(entry.underVoiceoverDb),
                            source = "github_wyzowl",
                        )
                        saveClipToDiskCache(pcmCacheFile, metaCacheFile, clip)
                        return clip
                    }
                }
            }
        }

        // Tier 2: Mixkit Free Studio SFX CDN (direct studio MP3s, zero API key)
        val mixkitHits = searchMixkitSfx(keyword)
        for (hit in mixkitHits.filterNot { it.url in usedKeys }.take(2)) {
            val mp3Bytes = downloadAllowedAudioBytes(hit.url)
            if (mp3Bytes != null && mp3Bytes.size > 1024) {
                val pcm = decodeEncodedAudioToMonoPcm(mp3Bytes, "mp3", targetSampleRate)
                if (pcm != null && pcm.size >= 600) {
                    usedKeys.add(hit.url)
                    val polished = polishSfxPcm(pcm, targetSampleRate, preserveLeadIn = false)
                    val clip = DecodedSfxClip(
                        pcmBytes = polished,
                        syncAtMs = 0L,
                        gainLinear = 0.28f,
                        source = "mixkit",
                    )
                    saveClipToDiskCache(pcmCacheFile, metaCacheFile, clip)
                    return clip
                }
            }
        }

        // Tier 3: Wikimedia Commons Public Audio SFX API (real recorded .ogg/.mp3/.wav)
        val wikiUrls = searchWikimediaSfx(keyword)
        for (url in wikiUrls.filterNot { it in usedKeys }.take(2)) {
            val audioBytes = downloadAllowedAudioBytes(url)
            if (audioBytes != null && audioBytes.size > 1024) {
                val ext = url.substringAfterLast('.', "ogg").substringBefore('?').lowercase()
                val pcm = if (ext == "wav") {
                    decodeWavToMono24kPcm(audioBytes, targetSampleRate)
                } else {
                    decodeEncodedAudioToMonoPcm(audioBytes, ext, targetSampleRate)
                }
                if (pcm != null && pcm.size >= 600) {
                    usedKeys.add(url)
                    val polished = polishSfxPcm(pcm, targetSampleRate, preserveLeadIn = false)
                    val clip = DecodedSfxClip(
                        pcmBytes = polished,
                        syncAtMs = 0L,
                        gainLinear = 0.26f,
                        source = "wikimedia",
                    )
                    saveClipToDiskCache(pcmCacheFile, metaCacheFile, clip)
                    return clip
                }
            }
        }

        return null
    }

    private fun saveClipToDiskCache(pcmFile: File, metaFile: File, clip: DecodedSfxClip) {
        runCatching {
            pcmFile.writeBytes(clip.pcmBytes)
            metaFile.writeText("${clip.syncAtMs}|${clip.gainLinear}|${clip.source}")
        }
    }

    private suspend fun loadGitHubCatalog(): List<GitHubSfxEntry> = catalogMutex.withLock {
        cachedCatalog?.let { return it }

        val localJson = File(sfxCacheRoot, "wyzowl_sfx_kit_sounds_v2.json")
        if (localJson.exists() && localJson.length() > 500L) {
            val parsed = runCatching { parseWyzowlCatalogJson(localJson.readText()) }.getOrDefault(emptyList())
            if (parsed.isNotEmpty()) {
                cachedCatalog = parsed
                return parsed
            }
        }

        val fetchedText = withContext(Dispatchers.IO) {
            fetchCatalogFromUrl(WYZOWL_CDN_CATALOG_URL)
                ?: fetchCatalogFromUrl(WYZOWL_RAW_CATALOG_URL)
        }

        if (!fetchedText.isNullOrBlank()) {
            val parsed = runCatching { parseWyzowlCatalogJson(fetchedText) }.getOrDefault(emptyList())
            if (parsed.isNotEmpty()) {
                runCatching { localJson.writeText(fetchedText) }
                cachedCatalog = parsed
                return parsed
            }
        }
        emptyList()
    }

    private fun fetchCatalogFromUrl(url: String): String? {
        if (!isAllowedSfxUrl(url)) return null
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "BideoStudio/2.0")
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string() ?: return@use null
                if (body.length in 500..2_800_000) body else null
            }
        }.getOrNull()
    }

    private fun searchMixkitSfx(keyword: String): List<MixkitSfxCandidate> {
        val slug = keyword.lowercase()
            .replace(Regex("[^a-z0-9\\s]+"), " ")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .take(3)
            .joinToString("-")
        if (slug.isBlank()) return emptyList()

        val searchUrl = "https://mixkit.co/free-sound-effects/$slug/"
        val html = runCatching {
            val req = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.take(240_000)
            }
        }.getOrNull() ?: return emptyList()

        return parseMixkitSfxHtml(html, fallbackTitle = keyword)
    }

    private fun searchWikimediaSfx(keyword: String): List<String> {
        val encoded = URLEncoder.encode("$keyword sound effect", "UTF-8")
        val apiUrl = "https://commons.wikimedia.org/w/api.php?action=query&generator=search" +
            "&gsrsearch=$encoded&gsrnamespace=6&gsrlimit=6&prop=imageinfo&iiprop=url|mime|size&format=json"
        val json = runCatching {
            val req = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", "BideoStudio/2.0 (Android)")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.take(180_000)
            }
        }.getOrNull() ?: return emptyList()

        return parseWikimediaAudioJson(json)
    }

    private fun downloadAllowedAudioBytes(url: String): ByteArray? {
        if (!isAllowedSfxUrl(url)) return null
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "BideoStudio/2.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                val contentLen = body.contentLength()
                if (contentLen > MAX_SFX_DOWNLOAD_BYTES) return@use null
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16_384)
                var total = 0L
                body.byteStream().use { stream ->
                    while (true) {
                        val read = stream.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_SFX_DOWNLOAD_BYTES) return@use null
                        out.write(buf, 0, read)
                    }
                }
                out.toByteArray()
            }
        }.getOrNull()
    }

    private fun decodeEncodedAudioToMonoPcm(
        encodedBytes: ByteArray,
        extension: String,
        targetSampleRate: Int,
    ): ByteArray? = synchronized(StudioCodecFactory.audioCodecLock) {
        val tmpFile = File(sfxCacheRoot, "tmp_decode_${System.nanoTime()}.$extension")
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            tmpFile.writeBytes(encodedBytes)
            val ext = MediaExtractor().apply { setDataSource(tmpFile.absolutePath) }
            extractor = ext

            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until ext.trackCount) {
                val fmt = ext.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || trackFormat == null) return null

            ext.selectTrack(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return null
            val dec = StudioCodecFactory.createDecoder(mime).apply {
                configure(trackFormat, null, null, 0)
                start()
            }
            codec = dec

            var outSampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                44_100
            }
            var outChannels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            val rawPcm = ByteArrayOutputStream()
            val maxDecodedBytes = (outSampleRate * outChannels * 2 * 3.0f).toInt().coerceAtLeast(16_384)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var guardLoops = 0

            while (!outputDone && guardLoops++ < 600) {
                if (!inputDone) {
                    val inIdx = dec.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = dec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = ext.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                dec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                dec.queueInputBuffer(inIdx, 0, sampleSize, ext.sampleTime, 0)
                                ext.advance()
                            }
                        }
                    }
                }
                val outIdx = dec.dequeueOutputBuffer(info, 5_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = dec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            outSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            outChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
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

            val bytes = rawPcm.toByteArray()
            if (bytes.size < 400) null
            else StudioAudioMixer.resampleToMono16Bit(bytes, outSampleRate, outChannels, targetSampleRate)
        } catch (e: Exception) {
            Log.d(SFX_TAG, "MediaCodec audio decode failed for .$extension: ${e.message}")
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
            runCatching { tmpFile.delete() }
        }
    }

    private fun sha1Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private val ALLOWED_SFX_HOSTS = setOf(
            "cdn.jsdelivr.net",
            "raw.githubusercontent.com",
            "assets.mixkit.co",
            "mixkit.co",
            "upload.wikimedia.org",
            "commons.wikimedia.org",
        )

        private val MIXKIT_MP3_REGEX = Regex(
            """https://assets\.mixkit\.co/active_storage/sfx/(\d+)/\1-preview\.mp3""",
            RegexOption.IGNORE_CASE,
        )

        /**
         * Maps director SFX keywords onto all 28 official `wyzowl/sfx-kit` categories:
         * whooshes, swishes-and-zips, swipes, reverse-whooshes, risers-and-fallers,
         * bounce-spin-and-zoom, impacts, cinematic-hits, booms-and-bass, pops,
         * appear-and-vanish, shape-changes, interface, keyboard, writing-and-drawing,
         * phone, mechanical, foley, everyday-props, digital, notification-and-alerts,
         * data-and-counts, tones-and-chimes, shimmers, logo-stings, celebration, time, money.
         */
        private val SEMANTIC_SYNONYMS: Map<String, List<String>> = mapOf(
            "boom" to listOf("booms-and-bass", "cinematic-hits", "impacts", "boom", "bass", "drop", "slam", "hit", "thud"),
            "explosion" to listOf("booms-and-bass", "cinematic-hits", "impacts", "explosion", "boom", "blast", "slam", "heavy"),
            "vine" to listOf("booms-and-bass", "cinematic-hits", "boom", "bass", "drop", "impact", "sub"),
            "impact" to listOf("impacts", "cinematic-hits", "booms-and-bass", "hit", "slam", "punch", "thud"),
            "hit" to listOf("cinematic-hits", "impacts", "booms-and-bass", "punch", "slam", "hit"),
            "whoosh" to listOf("whooshes", "swishes-and-zips", "swipes", "reverse-whooshes", "whoosh", "swoosh", "transition", "air"),
            "transition" to listOf("whooshes", "swishes-and-zips", "swipes", "reverse-whooshes", "whoosh", "swipe", "transition"),
            "swipe" to listOf("swipes", "swishes-and-zips", "whooshes", "swipe", "slide", "transition"),
            "pop" to listOf("pops", "appear-and-vanish", "bounce-spin-and-zoom", "pop", "bubble", "appear", "cartoon"),
            "cartoon" to listOf("pops", "bounce-spin-and-zoom", "appear-and-vanish", "celebration", "pop", "bounce", "boing", "playful"),
            "boing" to listOf("bounce-spin-and-zoom", "pops", "bounce", "spring", "pop", "cartoon", "zoom"),
            "zoom" to listOf("bounce-spin-and-zoom", "whooshes", "swishes-and-zips", "zoom", "spin", "bounce"),
            "sparkle" to listOf("shimmers", "tones-and-chimes", "celebration", "magic", "shimmer", "chime", "glitter", "sparkle"),
            "magic" to listOf("shimmers", "tones-and-chimes", "appear-and-vanish", "magic", "shimmer", "sparkle", "chime"),
            "heartbeat" to listOf("booms-and-bass", "time", "impacts", "pulse", "thump", "tension", "dark", "suspense"),
            "horror" to listOf("risers-and-fallers", "cinematic-hits", "booms-and-bass", "reverse-whooshes", "dark", "tension", "eerie", "suspense"),
            "sting" to listOf("logo-stings", "cinematic-hits", "risers-and-fallers", "sting", "dramatic", "reveal", "tension"),
            "click" to listOf("interface", "keyboard", "mechanical", "click", "tap", "button", "switch", "ui"),
            "ui" to listOf("interface", "pops", "digital", "notification-and-alerts", "click", "tap", "ui"),
            "digital" to listOf("digital", "data-and-counts", "interface", "notification-and-alerts", "tech", "glitch", "blip", "beep"),
            "riser" to listOf("risers-and-fallers", "reverse-whooshes", "cinematic-hits", "riser", "swell", "build", "tension", "cinematic"),
            "laser" to listOf("digital", "swishes-and-zips", "impacts", "laser", "zap", "energy", "sci-fi", "zip"),
            "scratch" to listOf("mechanical", "foley", "reverse-whooshes", "scratch", "glitch", "stop", "zip"),
            "horn" to listOf("celebration", "notification-and-alerts", "logo-stings", "fanfare", "alert", "horn"),
            "money" to listOf("money", "tones-and-chimes", "celebration", "cash", "coin", "register"),
            "clock" to listOf("time", "mechanical", "tick", "countdown", "timer"),
            "typing" to listOf("keyboard", "writing-and-drawing", "interface", "type", "key"),
            "notification" to listOf("notification-and-alerts", "phone", "tones-and-chimes", "alert", "ding", "chime"),
        )

        internal fun dbToSfxGain(underVoiceoverDb: Float): Float {
            val clampedDb = underVoiceoverDb.coerceIn(-12f, 0f)
            val ratio = 10.0.pow(clampedDb.toDouble() / 20.0).toFloat()
            // Anchor 0 dB around 0.38 so typical -2 to -6 dB cues land cleanly at 0.19..0.30 under voiceover
            return (ratio * 0.38f).coerceIn(0.16f, 0.42f)
        }

        internal fun isAllowedSfxUrl(url: String): Boolean {
            return runCatching {
                val uri = URI(url)
                uri.scheme.equals("https", ignoreCase = true) &&
                    uri.host?.lowercase() in ALLOWED_SFX_HOSTS &&
                    !url.contains("..")
            }.getOrDefault(false)
        }

        /**
         * Parses `wyzowl/sfx-kit`'s exact `sounds.json` schema (tolerant of root array `[...]`,
         * `{"sounds":[...]}`, and map-keyed `{"sounds": {"id": {...}}}` formats) with strict
         * path-traversal rejection and full `use_for` / `avoid_for` / `sync.at` / `under_voiceover_db` extraction.
         */
        internal fun parseWyzowlCatalogJson(jsonText: String): List<GitHubSfxEntry> {
            val trimmed = jsonText.trim()
            val objects = mutableListOf<Pair<String, JSONObject>>()

            when {
                trimmed.startsWith("[") -> {
                    val arr = JSONArray(trimmed)
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { objects.add("" to it) }
                    }
                }
                trimmed.startsWith("{") -> {
                    val root = JSONObject(trimmed)
                    val arr = root.optJSONArray("sounds")
                        ?: root.optJSONArray("items")
                        ?: root.optJSONArray("catalog")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let { objects.add("" to it) }
                        }
                    } else {
                        val mapObj = root.optJSONObject("sounds") ?: root
                        val keys = mapObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            mapObj.optJSONObject(k)?.let { objects.add(k to it) }
                        }
                    }
                }
                else -> return emptyList()
            }

            val result = mutableListOf<GitHubSfxEntry>()
            for ((fallbackKey, obj) in objects) {
                val id = obj.optString("id", fallbackKey).trim()
                val name = obj.optString("name", "").trim()
                val category = obj.optString("category", "").trim()
                val rawFile = obj.optString("file", "")
                    .trim()
                    .removePrefix("./")
                    .ifBlank {
                        if (category.isNotBlank() && id.isNotBlank()) "sounds/$category/$id.wav" else ""
                    }

                // Strict relative path safety check (no path traversal, must be relative .wav/.mp3)
                if (rawFile.isBlank() ||
                    rawFile.contains("..") ||
                    rawFile.startsWith("/") ||
                    rawFile.startsWith("http", ignoreCase = true) ||
                    !(rawFile.endsWith(".wav", ignoreCase = true) || rawFile.endsWith(".mp3", ignoreCase = true))
                ) {
                    continue
                }

                val description = obj.optString("description", name).trim()
                val tags = jsonStringList(obj.optJSONArray("tags"))
                val useFor = jsonStringList(obj.optJSONArray("use_for")) +
                    jsonStringList(obj.optJSONArray("use_cases")) +
                    jsonStringList(obj.optJSONArray("useCases"))
                val avoidFor = jsonStringList(obj.optJSONArray("avoid_for")) +
                    jsonStringList(obj.optJSONArray("avoidFor"))

                val syncObj = obj.optJSONObject("sync")
                val timingObj = obj.optJSONObject("timing")
                val syncAtSec = when {
                    syncObj != null && syncObj.has("at") && !syncObj.isNull("at") -> {
                        syncObj.optDouble("at", 0.0)
                    }
                    timingObj != null && timingObj.has("peak") && !timingObj.isNull("peak") -> {
                        timingObj.optDouble("peak", 0.0)
                    }
                    else -> 0.0
                }
                val syncAtMs = if (syncAtSec.isFinite() && syncAtSec > 0.0) {
                    (syncAtSec * 1000.0).roundToLong().coerceIn(0L, 1_500L)
                } else {
                    0L
                }

                val underVoiceoverDb = if (obj.has("under_voiceover_db") && !obj.isNull("under_voiceover_db")) {
                    obj.optDouble("under_voiceover_db", -3.0).toFloat().coerceIn(-12f, 0f)
                } else {
                    -3.0f
                }

                val durationSec = obj.optDouble("duration", 0.0).toFloat().coerceAtLeast(0f)

                result.add(
                    GitHubSfxEntry(
                        id = id.ifBlank { rawFile.substringAfterLast('/').substringBeforeLast('.') },
                        name = name,
                        category = category,
                        relativePath = rawFile,
                        description = description,
                        tags = tags,
                        useFor = useFor,
                        avoidFor = avoidFor,
                        syncAtMs = syncAtMs,
                        underVoiceoverDb = underVoiceoverDb,
                        durationSec = durationSec,
                    )
                )
            }
            return result
        }

        internal fun rankGitHubSfxEntries(
            catalog: List<GitHubSfxEntry>,
            keyword: String,
            genre: String?,
            usedKeys: Set<String> = emptySet(),
        ): List<GitHubSfxEntry> {
            val baseTokens = keyword.lowercase()
                .replace(Regex("[^a-z0-9\\s]+"), " ")
                .trim()
                .split(Regex("\\s+"))
                .filter { it.length >= 2 }
            if (baseTokens.isEmpty()) return emptyList()

            val expanded = linkedSetOf<String>()
            expanded.addAll(baseTokens)
            for (tok in baseTokens) {
                SEMANTIC_SYNONYMS[tok]?.let { expanded.addAll(it) }
            }
            val genreLow = genre?.trim()?.lowercase().orEmpty()

            return catalog
                .asSequence()
                .filterNot { it.rawUrl in usedKeys || it.id in usedKeys }
                .map { entry ->
                    val idLow = entry.id.lowercase()
                    val nameLow = entry.name.lowercase()
                    val catLow = entry.category.lowercase()
                    val descLow = entry.description.lowercase()
                    val tagsLow = entry.tags.joinToString(" ").lowercase()
                    val useLow = entry.useFor.joinToString(" ").lowercase()
                    val avoidLow = entry.avoidFor.joinToString(" ").lowercase()
                    val fullHaystack = "$idLow $nameLow $catLow $descLow $tagsLow $useLow"

                    var score = 0
                    for (tok in baseTokens) {
                        if (tok in idLow || tok in nameLow || tok in catLow) score += 28
                        if (tok in tagsLow) score += 22
                        if (tok in useLow) score += 18
                        if (tok in descLow) score += 12
                        // Strongly penalize entries whose official `avoid_for` explicitly warns against this cue
                        if (avoidLow.isNotBlank() && tok in avoidLow) score -= 28
                    }
                    for (syn in expanded) {
                        if (syn in baseTokens) continue
                        if (syn == catLow) score += 22
                        else if (syn in catLow || syn in idLow || syn in nameLow) score += 12
                        if (syn in tagsLow) score += 10
                        if (syn in useLow) score += 8
                        if (syn in fullHaystack) score += 4
                        if (avoidLow.isNotBlank() && syn in avoidLow) score -= 10
                    }
                    if (genreLow.isNotBlank()) {
                        if (genreLow in fullHaystack) score += 8
                        if (avoidLow.isNotBlank() && genreLow in avoidLow) score -= 14
                    }
                    // Prefer crisp short-to-medium sound effects suitable for rapid reel beats
                    if (entry.durationSec in 0.03f..1.8f) {
                        score += 4
                    }
                    entry to score
                }
                .filter { (_, score) -> score >= 14 }
                .sortedByDescending { (_, score) -> score }
                .map { (entry, _) -> entry }
                .toList()
        }

        /**
         * Guaranteed studio fallback inside the loaded GitHub `wyzowl/sfx-kit` catalog when a
         * creative keyword misses exact token overlap — picks an unused real WAV from the genre's
         * authentic sound categories so scenes never degrade to synthetic beeps while online.
         */
        internal fun pickGenreFallbackEntries(
            catalog: List<GitHubSfxEntry>,
            genre: String?,
            keyword: String,
            usedKeys: Set<String> = emptySet(),
        ): List<GitHubSfxEntry> {
            if (catalog.isEmpty()) return emptyList()
            val preferredCategories = when (genre?.trim()?.lowercase()) {
                "action" -> listOf("cinematic-hits", "booms-and-bass", "impacts", "whooshes")
                "horror" -> listOf("risers-and-fallers", "booms-and-bass", "reverse-whooshes", "cinematic-hits")
                "cartoon" -> listOf("pops", "bounce-spin-and-zoom", "shimmers", "appear-and-vanish")
                "comedy" -> listOf("pops", "bounce-spin-and-zoom", "celebration", "whooshes")
                "motivational" -> listOf("risers-and-fallers", "shimmers", "whooshes", "tones-and-chimes")
                "facts" -> listOf("interface", "whooshes", "swipes", "digital", "pops")
                else -> listOf("whooshes", "swishes-and-zips", "pops", "cinematic-hits")
            }
            val unused = catalog.filterNot { it.rawUrl in usedKeys || it.id in usedKeys }
                .ifEmpty { catalog }
            val seed = abs("${genre.orEmpty()}|$keyword".hashCode())
            val preferred = unused.filter { it.category.lowercase() in preferredCategories }
                .ifEmpty { unused }
            return preferred.sortedByDescending { entry ->
                val catIdx = preferredCategories.indexOf(entry.category.lowercase())
                val catBonus = if (catIdx >= 0) (preferredCategories.size - catIdx) * 20 else 0
                val durBonus = if (entry.durationSec in 0.05f..1.6f) 10 else 0
                catBonus + durBonus + ((entry.id.hashCode() xor seed) and 0x1F)
            }
        }

        internal fun parseMixkitSfxHtml(html: String, fallbackTitle: String): List<MixkitSfxCandidate> {
            val seen = linkedSetOf<String>()
            val out = mutableListOf<MixkitSfxCandidate>()
            for (match in MIXKIT_MP3_REGEX.findAll(html)) {
                val url = match.value
                if (!seen.add(url)) continue
                val start = max(0, match.range.first - 260)
                val end = min(html.length, match.range.last + 180)
                val window = html.substring(start, end)
                val titleMatch = Regex("""(?:title|alt|aria-label)=["']([^"']{3,90})["']""").find(window)
                val title = titleMatch?.groupValues?.getOrNull(1)?.trim().orEmpty().ifBlank { fallbackTitle }
                out.add(MixkitSfxCandidate(url = url, title = title))
                if (out.size >= 8) break
            }
            return out
        }

        internal fun parseWikimediaAudioJson(jsonText: String): List<String> {
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
            val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
            val urls = mutableListOf<String>()
            val keys = pages.keys()
            while (keys.hasNext()) {
                val page = pages.optJSONObject(keys.next()) ?: continue
                val infoArr = page.optJSONArray("imageinfo") ?: continue
                val info = infoArr.optJSONObject(0) ?: continue
                val url = info.optString("url", "")
                val mime = info.optString("mime", "").lowercase()
                val size = info.optLong("size", 0L)
                if (url.startsWith("https://") &&
                    mime.startsWith("audio/") &&
                    size in 1_000L..MAX_SFX_DOWNLOAD_BYTES &&
                    isAllowedSfxUrl(url)
                ) {
                    urls.add(url)
                }
            }
            return urls
        }

        /**
         * Pure-Kotlin RIFF/WAV decoder supporting 16-bit PCM, 24-bit PCM (used by GitHub `wyzowl/sfx-kit`!),
         * 32-bit int PCM, 32-bit IEEE float, AND `WAVE_FORMAT_EXTENSIBLE (0xFFFE)` subformat GUIDs,
         * mono/stereo/multichannel, resampled cleanly via cubic interpolation to [targetSampleRate].
         */
        internal fun decodeWavToMono24kPcm(
            wavBytes: ByteArray,
            targetSampleRate: Int = StudioAudioMixer.MASTER_SAMPLE_RATE,
            maxDurationSec: Float = MAX_SFX_DURATION_SEC + 0.6f,
        ): ByteArray? {
            if (wavBytes.size < 44) return null
            if (wavBytes[0] != 'R'.code.toByte() ||
                wavBytes[1] != 'I'.code.toByte() ||
                wavBytes[2] != 'F'.code.toByte() ||
                wavBytes[3] != 'F'.code.toByte()
            ) {
                return null
            }

            val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 12
            var audioFormat = 1
            var numChannels = 1
            var sampleRate = 48_000
            var bitsPerSample = 16
            var dataOffset = -1
            var dataSize = 0

            while (pos + 8 <= wavBytes.size) {
                val chunkId = String(wavBytes, pos, 4, Charsets.US_ASCII)
                val chunkSize = buf.getInt(pos + 4)
                val bodyPos = pos + 8
                if (chunkSize < 0 || bodyPos > wavBytes.size) break
                val safeChunkSize = min(chunkSize, wavBytes.size - bodyPos)

                when (chunkId) {
                    "fmt " -> if (safeChunkSize >= 16) {
                        var rawFormat = buf.getShort(bodyPos).toInt() and 0xFFFF
                        numChannels = (buf.getShort(bodyPos + 2).toInt() and 0xFFFF).coerceIn(1, 8)
                        sampleRate = buf.getInt(bodyPos + 4).coerceIn(8_000, 192_000)
                        bitsPerSample = buf.getShort(bodyPos + 14).toInt() and 0xFFFF
                        // Handle WAVE_FORMAT_EXTENSIBLE (0xFFFE): subformat GUID first 2 bytes carry 1=PCM or 3=IEEE Float
                        if (rawFormat == 0xFFFE && safeChunkSize >= 40) {
                            rawFormat = buf.getShort(bodyPos + 24).toInt() and 0xFFFF
                        }
                        audioFormat = rawFormat
                    }
                    "data" -> {
                        dataOffset = bodyPos
                        dataSize = safeChunkSize
                        break
                    }
                }
                pos = bodyPos + safeChunkSize + (safeChunkSize and 1)
            }

            if (dataOffset < 0 || dataSize <= 0) return null
            if (audioFormat != 1 && audioFormat != 3) return null
            val bytesPerSample = bitsPerSample / 8
            if (bytesPerSample !in 2..4) return null
            val bytesPerFrame = bytesPerSample * numChannels
            if (bytesPerFrame <= 0) return null

            val totalFrames = min(
                dataSize / bytesPerFrame,
                (sampleRate * maxDurationSec.coerceIn(1.0f, 90.0f)).toInt(),
            )
            if (totalFrames <= 0) return null

            val mono16 = ByteArray(totalFrames * 2)
            val outBuf = ByteBuffer.wrap(mono16).order(ByteOrder.LITTLE_ENDIAN)

            for (frame in 0 until totalFrames) {
                val frameBase = dataOffset + frame * bytesPerFrame
                var sum = 0f
                for (ch in 0 until numChannels) {
                    val sPos = frameBase + ch * bytesPerSample
                    val sampleFloat = when {
                        audioFormat == 3 && bitsPerSample == 32 -> {
                            buf.getFloat(sPos).coerceIn(-1f, 1f)
                        }
                        bitsPerSample == 16 -> {
                            buf.getShort(sPos) / 32768f
                        }
                        bitsPerSample == 24 -> {
                            val b0 = wavBytes[sPos].toInt() and 0xFF
                            val b1 = wavBytes[sPos + 1].toInt() and 0xFF
                            val b2 = wavBytes[sPos + 2].toInt() // signed high byte
                            val signed24 = (b2 shl 16) or (b1 shl 8) or b0
                            signed24 / 8_388_608f
                        }
                        bitsPerSample == 32 -> {
                            buf.getInt(sPos) / 2_147_483_648f
                        }
                        else -> 0f
                    }
                    sum += sampleFloat
                }
                val avg = (sum / numChannels).coerceIn(-1f, 1f)
                outBuf.putShort(frame * 2, (avg * 32767f).toInt().toShort())
            }

            return StudioAudioMixer.resampleToMono16Bit(
                pcmBytes = mono16,
                srcSampleRate = sampleRate,
                srcChannels = 1,
                targetRate = targetSampleRate,
            )
        }

        /**
         * Studio SFX mastering pass:
         * 1. When [preserveLeadIn] is true (`wyzowl/sfx-kit`), keeps original leading pre-roll so
         *    `sync.at` aligns the exact transient peak onto the scene cut. Otherwise trims dead
         *    leading silence on third-party clips.
         * 2. Caps max length to ~2.0s so SFX stays punchy and never muddies the next scene.
         * 3. Transparent peak + RMS leveling (zero clipping, supports crisp 40ms pops).
         * 4. Smooth de-click attack and cosine fade-out.
         */
        internal fun polishSfxPcm(
            pcmBytes: ByteArray,
            sampleRate: Int = StudioAudioMixer.MASTER_SAMPLE_RATE,
            preserveLeadIn: Boolean = false,
        ): ByteArray {
            val count = pcmBytes.size / 2
            if (count <= 0) return pcmBytes
            val inBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
            val samples = FloatArray(count) { i -> inBuf.getShort(i * 2) / 32768f }

            val trimmedStart = if (preserveLeadIn) {
                0
            } else {
                var start = 0
                while (start < count && abs(samples[start]) < 0.014f) {
                    start++
                }
                val leadPad = (sampleRate * 0.008f).toInt()
                max(0, start - leadPad)
            }
            val maxSamples = (sampleRate * MAX_SFX_DURATION_SEC).toInt()
            val trimmedEnd = min(count, trimmedStart + maxSamples)
            // Allow crisp ultra-short studio pops down to ~15ms
            if (trimmedEnd - trimmedStart < max(256, sampleRate / 65)) return pcmBytes

            val slice = samples.copyOfRange(trimmedStart, trimmedEnd)

            // Peak + RMS studio leveling
            var peak = 0.0001f
            var sumSq = 0.0
            for (s in slice) {
                val a = abs(s)
                if (a > peak) peak = a
                sumSq += (s * s).toDouble()
            }
            val rms = sqrt(sumSq / slice.size.coerceAtLeast(1)).toFloat()
            val gainByPeak = 0.90f / peak
            val gainByRms = if (rms > 0.005f) 0.30f / rms else 1.0f
            val gain = min(gainByPeak, gainByRms).coerceIn(0.40f, 2.8f)

            val attackSamples = if (preserveLeadIn) {
                min((sampleRate * 0.002f).toInt(), slice.size / 12)
            } else {
                min((sampleRate * 0.005f).toInt(), slice.size / 8)
            }
            val fadeOutSamples = min((sampleRate * 0.09f).toInt(), slice.size / 4)
            for (i in slice.indices) {
                var v = (slice[i] * gain).coerceIn(-0.96f, 0.96f)
                if (attackSamples > 1 && i < attackSamples) {
                    v *= (i.toFloat() / attackSamples)
                }
                val remain = slice.size - 1 - i
                if (fadeOutSamples > 1 && remain < fadeOutSamples) {
                    val f = remain.toFloat() / fadeOutSamples
                    v *= (0.5f - 0.5f * kotlin.math.cos(f * PI).toFloat())
                }
                slice[i] = v
            }

            val out = ByteArray(slice.size * 2)
            val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            for (i in slice.indices) {
                outBuf.putShort(i * 2, (slice[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            }
            return out
        }

        private fun jsonStringList(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotBlank()) list.add(s)
            }
            return list
        }
    }
}
