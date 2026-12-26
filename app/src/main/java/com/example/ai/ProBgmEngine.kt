package com.example.ai

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import com.example.data.BackgroundMusicMood
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

private const val BGM_TAG = "ProBgmEngine"
private const val GITHUB_MPT_SONGS_API =
    "https://api.github.com/repos/harry0703/MoneyPrinterTurbo/contents/resource/songs"
private const val JSDELIVR_MPT_SONGS_BASE =
    "https://cdn.jsdelivr.net/gh/harry0703/MoneyPrinterTurbo@main/resource/songs/"
private const val RAW_MPT_SONGS_BASE =
    "https://raw.githubusercontent.com/harry0703/MoneyPrinterTurbo/main/resource/songs/"
private const val MIXKIT_MUSIC_MOOD_BASE = "https://mixkit.co/free-stock-music/mood/"

private const val MAX_BGM_DOWNLOAD_BYTES = 10_000_000
private const val MAX_BGM_DECODE_SECONDS = 36

/**
 * Open-source Studio Background Music engine replacing synthetic BGM beds with real studio MP3 tracks:
 * - Tier 1: GitHub `harry0703/MoneyPrinterTurbo` (`resource/songs/` via GitHub Contents API + jsDelivr/raw CDN)
 * - Tier 2: Mixkit Free Stock Music CDN (`assets.mixkit.co/music/...mp3`) for mood/genre-specific scores
 * Decodes MP3 cleanly via Android MediaCodec to 44.1kHz mono 16-bit PCM, normalizes to broadcast bed level,
 * and caches decoded PCM locally for instant reuse.
 */
class ProBgmEngine(
    private val cacheDir: File,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(16, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val catalogMutex = Mutex()

    @Volatile
    private var cachedGithubSongs: List<GitHubSongEntry>? = null

    private val cacheRoot: File
        get() = File(cacheDir, "bideo_bgm_cache").apply { mkdirs() }

    /**
     * Fetches, decodes, and caches a real studio MP3 background music bed (44.1kHz mono 16-bit PCM)
     * matched to [genre], [mood], and optional director [bgmKeyword].
     * Returns null only when [mood] is NONE or device is completely offline.
     */
    suspend fun fetchTopicBgmPcm(
        mood: BackgroundMusicMood,
        genre: String?,
        bgmKeyword: String?,
    ): ByteArray? = withContext(Dispatchers.IO) {
        if (mood == BackgroundMusicMood.NONE) return@withContext null

        val normGenre = genre?.trim()?.lowercase().orEmpty()
        val normKeyword = bgmKeyword?.trim()?.lowercase().orEmpty()
        val cacheKey = sha1Short("bgm44_v1|${mood.name}|$normGenre|${normKeyword.take(40)}")
        val pcmCacheFile = File(cacheRoot, "bgm44_$cacheKey.pcm")

        if (pcmCacheFile.exists() && pcmCacheFile.length() > 16_000L) {
            return@withContext runCatching { pcmCacheFile.readBytes() }.getOrNull()
        }

        // For strongly thematic genres (horror, action, cartoon, comedy), check Mixkit mood music first
        // for exact genre atmosphere, and always fall back seamlessly to GitHub MoneyPrinterTurbo studio MP3s.
        // For general moods (cinematic, motivational, lofi, facts, upbeat), try GitHub MoneyPrinterTurbo first!
        val preferMixkitMoodFirst = normGenre in setOf("horror", "action", "cartoon", "comedy")

        val decoded = if (preferMixkitMoodFirst) {
            fetchFromMixkitMood(normGenre, mood, normKeyword)
                ?: fetchFromGitHubMoneyPrinterTurbo(normGenre, mood, normKeyword)
        } else {
            fetchFromGitHubMoneyPrinterTurbo(normGenre, mood, normKeyword)
                ?: fetchFromMixkitMood(normGenre, mood, normKeyword)
        }

        if (decoded != null && decoded.size >= 16_000) {
            runCatching { pcmCacheFile.writeBytes(decoded) }
            return@withContext decoded
        }
        null
    }

    private suspend fun fetchFromGitHubMoneyPrinterTurbo(
        genre: String,
        mood: BackgroundMusicMood,
        bgmKeyword: String,
    ): ByteArray? {
        val songs = loadGitHubSongsCatalog()
        if (songs.isEmpty()) return null

        val ranked = rankGitHubSongs(songs, genre, mood, bgmKeyword)
        for (song in ranked.take(3)) {
            val encodedName = URLEncoder.encode(song.fileName, "UTF-8").replace("+", "%20")
            val candidateUrls = listOfNotNull(
                "$JSDELIVR_MPT_SONGS_BASE$encodedName",
                song.downloadUrl,
                "$RAW_MPT_SONGS_BASE$encodedName",
            ).distinct()

            for (url in candidateUrls) {
                val bytes = downloadAllowedAudioBytes(url) ?: continue
                val pcm = decodeAudioBytesToMono44kPcm(bytes, ext = "mp3")
                if (pcm != null && pcm.size >= 16_000) {
                    Log.i(BGM_TAG, "Loaded GitHub MoneyPrinterTurbo BGM: ${song.fileName} (${pcm.size} bytes PCM)")
                    return normalizeBgmBedPcm(pcm)
                }
            }
        }
        return null
    }

    private fun fetchFromMixkitMood(
        genre: String,
        mood: BackgroundMusicMood,
        bgmKeyword: String,
    ): ByteArray? {
        val moodSlug = resolveMixkitMoodSlug(genre, mood, bgmKeyword)
        val pageUrl = "$MIXKIT_MUSIC_MOOD_BASE$moodSlug/"
        val html = fetchAllowedText(pageUrl) ?: return null
        val mp3Urls = parseMixkitMusicUrls(html)
        if (mp3Urls.isEmpty()) return null

        // Pick deterministically based on keyword + genre so variety stays fresh without thrashing
        val startIdx = abs("$genre|$bgmKeyword".hashCode()) % mp3Urls.size
        for (offset in 0 until min(3, mp3Urls.size)) {
            val url = mp3Urls[(startIdx + offset) % mp3Urls.size]
            val bytes = downloadAllowedAudioBytes(url) ?: continue
            val pcm = decodeAudioBytesToMono44kPcm(bytes, ext = "mp3")
            if (pcm != null && pcm.size >= 16_000) {
                Log.i(BGM_TAG, "Loaded Mixkit Free Stock Music ($moodSlug): ${pcm.size} bytes PCM")
                return normalizeBgmBedPcm(pcm)
            }
        }
        return null
    }

    private suspend fun loadGitHubSongsCatalog(): List<GitHubSongEntry> {
        cachedGithubSongs?.let { return it }
        return catalogMutex.withLock {
            cachedGithubSongs?.let { return it }
            val catalogFile = File(cacheRoot, "github_mpt_songs_v1.json")
            val rawJson = if (catalogFile.exists() && catalogFile.length() > 120L) {
                runCatching { catalogFile.readText() }.getOrNull()
            } else {
                null
            } ?: fetchAllowedText(GITHUB_MPT_SONGS_API)?.also { fetched ->
                if (fetched.length > 120) {
                    runCatching { catalogFile.writeText(fetched) }
                }
            }
            val parsed = if (!rawJson.isNullOrBlank()) {
                parseGitHubSongsJson(rawJson)
            } else {
                emptyList()
            }
            if (parsed.isNotEmpty()) {
                cachedGithubSongs = parsed
            }
            parsed
        }
    }

    private fun fetchAllowedText(url: String): String? {
        if (!isAllowedBgmUrl(url)) return null
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Android 14; Mobile) BideoAudio/1.0")
                .header("Accept", "application/json,text/html,*/*")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            }
        }.onFailure { Log.w(BGM_TAG, "BGM metadata fetch failed ($url): ${it.message}") }
            .getOrNull()
    }

    private fun downloadAllowedAudioBytes(url: String): ByteArray? {
        if (!isAllowedBgmUrl(url)) return null
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Android 14; Mobile) BideoAudio/1.0")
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
                    if (total > MAX_BGM_DOWNLOAD_BYTES) {
                        // Stop gracefully once we already have plenty of MP3 frames for a 35s loop
                        break
                    }
                    out.write(buf, 0, read)
                }
                val bytes = out.toByteArray()
                bytes.takeIf { it.size >= 8_192 }
            }
        }.onFailure { Log.w(BGM_TAG, "BGM download failed ($url): ${it.message}") }
            .getOrNull()
    }

    private fun decodeAudioBytesToMono44kPcm(bytes: ByteArray, ext: String): ByteArray? =
        synchronized(StudioCodecFactory.audioCodecLock) {
            val tmpFile = File(cacheRoot, "bgm_tmp_${System.nanoTime()}.$ext")
            var extractor: MediaExtractor? = null
            var codec: MediaCodec? = null
            try {
                tmpFile.writeBytes(bytes)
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
                44_100
            }
            var outChannels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                2
            }

            val rawPcm = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var loops = 0

            while (!outputDone && loops++ < 4_200) {
                val maxDecodedBytes = outSampleRate * outChannels * 2 * MAX_BGM_DECODE_SECONDS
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
            if (decoded.size < 8_000) return null
            StudioAudioMixer.resampleToMono16Bit(
                pcmBytes = decoded,
                srcSampleRate = outSampleRate,
                srcChannels = outChannels,
                targetRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
            )
        } catch (e: Exception) {
            Log.w(BGM_TAG, "MediaCodec BGM decode failed: ${e.message}")
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
            runCatching { tmpFile.delete() }
        }
    }

    internal data class GitHubSongEntry(
        val fileName: String,
        val downloadUrl: String?,
        val tokens: Set<String>,
    )

    companion object {
        private val ALLOWED_BGM_HOSTS = setOf(
            "api.github.com",
            "cdn.jsdelivr.net",
            "raw.githubusercontent.com",
            "mixkit.co",
            "assets.mixkit.co",
        )

        private val MIXKIT_MP3_REGEX = Regex(
            """https://assets\.mixkit\.co/music/(?:preview|download)/[A-Za-z0-9_.\-/]+\.mp3""",
            RegexOption.IGNORE_CASE,
        )

        internal fun isAllowedBgmUrl(url: String): Boolean {
            return runCatching {
                val uri = URI(url)
                val scheme = uri.scheme?.lowercase()
                val host = uri.host?.lowercase()
                scheme == "https" && host != null && host in ALLOWED_BGM_HOSTS
            }.getOrDefault(false)
        }

        internal fun isSafeSongFilename(fileName: String): Boolean {
            if (fileName.isBlank() || fileName.length > 180) return false
            if (".." in fileName || "/" in fileName || "\\" in fileName) return false
            if (fileName.any { it.code < 32 }) return false
            return fileName.lowercase().endsWith(".mp3")
        }

        internal fun parseGitHubSongsJson(jsonText: String): List<GitHubSongEntry> {
            return runCatching {
                val arr = JSONArray(jsonText)
                val list = mutableListOf<GitHubSongEntry>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optString("type") != "file") continue
                    val name = obj.optString("name").trim()
                    if (!isSafeSongFilename(name)) continue
                    val dl = obj.optString("download_url").trim().takeIf { isAllowedBgmUrl(it) }
                    val tokens = name.lowercase()
                        .removeSuffix(".mp3")
                        .split(Regex("[^a-z0-9]+"))
                        .filter { it.length >= 2 }
                        .toSet()
                    list.add(GitHubSongEntry(fileName = name, downloadUrl = dl, tokens = tokens))
                }
                list
            }.getOrDefault(emptyList())
        }

        internal fun parseMixkitMusicUrls(html: String): List<String> {
            return MIXKIT_MP3_REGEX.findAll(html)
                .map { it.value }
                .filter { isAllowedBgmUrl(it) }
                .distinct()
                .toList()
        }

        internal fun resolveMixkitMoodSlug(
            genre: String,
            mood: BackgroundMusicMood,
            bgmKeyword: String,
        ): String {
            val combined = "$genre $bgmKeyword".lowercase()
            return when {
                "horror" in combined || "dark" in combined || "eerie" in combined || "mystery" in combined -> "suspense"
                "action" in combined || "superhero" in combined || "epic" in combined || "battle" in combined -> "dramatic"
                "cartoon" in combined || "kids" in combined || "playful" in combined -> "playful"
                "comedy" in combined || "funny" in combined || "meme" in combined -> "happy"
                "motivational" in combined || "emotional" in combined || "inspir" in combined -> "inspirational"
                mood == BackgroundMusicMood.LOFI || "lofi" in combined || "tech" in combined -> "chill"
                mood == BackgroundMusicMood.UPBEAT -> "upbeat"
                else -> "cinematic"
            }
        }

        internal fun rankGitHubSongs(
            songs: List<GitHubSongEntry>,
            genre: String,
            mood: BackgroundMusicMood,
            bgmKeyword: String,
        ): List<GitHubSongEntry> {
            if (songs.isEmpty()) return emptyList()
            val queryTokens = ("$genre ${mood.name} $bgmKeyword").lowercase()
                .split(Regex("[^a-z0-9]+"))
                .filter { it.length >= 2 }
                .toSet()

            val vibeHints = when (genre.lowercase()) {
                "action" -> setOf("epic", "action", "hero", "power", "rock", "intense", "energy", "cinematic")
                "horror" -> setOf("dark", "horror", "mystery", "suspense", "ambient", "deep")
                "cartoon", "comedy" -> setOf("happy", "fun", "upbeat", "bright", "play", "pop", "sunny")
                "motivational" -> setOf("inspire", "emotional", "piano", "hope", "dream", "cinematic", "warm")
                else -> when (mood) {
                    BackgroundMusicMood.LOFI -> setOf("lofi", "chill", "soft", "ambient", "calm", "relax")
                    BackgroundMusicMood.UPBEAT -> setOf("upbeat", "happy", "pop", "energy", "fun")
                    BackgroundMusicMood.CINEMATIC -> setOf("cinematic", "epic", "piano", "inspire", "dream")
                    BackgroundMusicMood.NONE -> emptySet()
                }
            }
            val seed = abs("$genre|${mood.name}|$bgmKeyword".hashCode())
            return songs.sortedByDescending { entry ->
                var score = 0
                for (t in queryTokens) {
                    if (t in entry.tokens) score += 25
                }
                for (h in vibeHints) {
                    if (entry.tokens.any { it.contains(h) }) score += 15
                }
                // Deterministic tie-break so different topics pick fresh GitHub tracks cleanly
                score * 100 + ((entry.fileName.hashCode() xor seed) and 0x3F)
            }
        }

        /**
         * Normalizes a decoded BGM PCM track to consistent full-scale RMS (~0.24) so the mixer's
         * sidechain ducking gain (12%–16%) behaves identically across quiet ambient and loud cinematic MP3s.
         */
        internal fun normalizeBgmBedPcm(pcmBytes: ByteArray): ByteArray {
            val count = pcmBytes.size / 2
            if (count <= 0) return pcmBytes
            val inBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
            val samples = FloatArray(count) { i -> inBuf.getShort(i * 2) / 32768f }

            var sumSq = 0.0
            for (s in samples) {
                sumSq += (s * s).toDouble()
            }
            val rms = sqrt(sumSq / max(1, count)).toFloat()
            val gain = if (rms > 0.005f) (0.24f / rms).coerceIn(0.35f, 3.0f) else 1.0f

            val out = ByteArray(count * 2)
            val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            for (i in samples.indices) {
                val scaled = samples[i] * gain
                val limited = if (abs(scaled) <= 0.88f) scaled else 0.88f * (if (scaled >= 0f) 1f else -1f) + 0.10f * tanh((scaled - 0.88f * (if (scaled >= 0f) 1f else -1f)) / 0.10f)
                outBuf.putShort(i * 2, (limited.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            }
            return out
        }

        private fun sha1Short(input: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray())
            return digest.take(8).joinToString("") { "%02x".format(it) }
        }
    }
}
