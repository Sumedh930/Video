package com.example.ai

import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

private const val VIDEO_PROVIDERS_TAG = "MultiSourceVideos"
private const val VIDEO_BROWSER_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
private const val VIDEO_APP_UA = "BideoAndroid/1.0 (https://example.com)"

private val MIXKIT_MP4_REGEX = Regex(
    """https://assets\.mixkit\.co/(?:videos|active_storage)[^"'\s<>\\]+\.mp4""",
    RegexOption.IGNORE_CASE,
)
private val MIXKIT_ITEM_BLOCK_REGEX = Regex(
    """<div[^>]+class="[^"]*item-grid-card[^"]*"[^>]*>(.*?)</div>\s*</div>""",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
)
private val MIXKIT_TITLE_REGEX = Regex(
    """(?:alt|title|aria-label)="([^"]{4,120})"""",
    RegexOption.IGNORE_CASE,
)
private val COVERR_MP4_REGEX = Regex(
    """https://(?:cdn|storage)\.coverr\.co/videos/[^"'\s<>\\]+\.mp4""",
    RegexOption.IGNORE_CASE,
)
private val PEXELS_VIDEO_MP4_REGEX = Regex(
    """https://videos\.pexels\.com/video-files/[^"'\s<>\\]+\.mp4""",
    RegexOption.IGNORE_CASE,
)
private val TENOR_MP4_REGEX = Regex(
    """https://media\.tenor\.com/([A-Za-z0-9_-]+)/([A-Za-z0-9_.-]+)\.mp4""",
    RegexOption.IGNORE_CASE,
)
private val GIPHY_MEDIA_REGEX = Regex(
    """https://media\d*\.giphy\.com/media/(?:[^"'\s<>\\/]+/)?([A-Za-z0-9]{8,24})/(?:giphy|source|200w?)\.(?:mp4|gif)""",
    RegexOption.IGNORE_CASE,
)
private val BING_VRHM_REGEX = Regex(
    """vrhm="(\{[^"]+?\})"""",
    RegexOption.IGNORE_CASE,
)
private val BING_DIRECT_MP4_REGEX = Regex(
    """https://(?:tse\d*\.mm\.bing\.net|th\.bing\.com|[^"'\s<>\\]+?\.bing\.net)/[^"'\s<>\\]+\.mp4[^"'\s<>\\]*""",
    RegexOption.IGNORE_CASE,
)
private val MIXKIT_RES_360_REGEX = Regex("""-360\.mp4$""", RegexOption.IGNORE_CASE)
private val YARN_CLIP_ID_REGEX = Regex(
    """/yarn-clip/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})""",
    RegexOption.IGNORE_CASE,
)

internal data class VideoClipCandidate(
    val url: String,
    val title: String,
    val tags: List<String>,
    val width: Int,
    val height: Int,
    val durationSec: Float,
    val estimatedBytes: Long,
    val source: String,
    val extension: String = "mp4",
    val fallbackUrl: String? = null,
)

/**
 * 10-Provider Universal Zero-Key HD Video Footage Suite covering BOTH pop-culture/movies/anime/
 * superheroes/sports/gaming AND cinematic stock/documentary B-roll:
 *
 * Universal "Has-Everything" Video Providers (movies, superheroes, anime, sports, gaming, viral, nature):
 *  1. Reddit HD Video Search (`v.redd.it` silent DASH_720/480.mp4 — huge catalog of every topic on earth)
 *  2. Tenor HD MP4 Clips (`media.tenor.com` MP4s — Iron Man, Doctor Doom, anime, movies, action, sports)
 *  3. Giphy HD MP4 Clips (`media.giphy.com/media/.../giphy.mp4` — pop culture, sci-fi, reactions, battles)
 *  4. Bing Video Smart Motion Previews (curated web-wide MP4 clips & titles from `bing.com/videos`)
 *  5. Internet Archive Movies & Clips (public-domain documentary, sci-fi, history, action MP4s)
 *
 * Cinematic Real-World Stock & Documentary Video Providers:
 *  6. Mixkit Free Stock Videos (full-phrase matched royalty-free B-roll MP4s)
 *  7. Coverr Free Stock Videos (royalty-free cinematic B-roll MP4s)
 *  8. Pexels Public Video Search (cinematic HD stock MP4s)
 *  9. Wikimedia Commons HD Videos (MediaWiki `videoinfo` 480p/720p WebM/MP4 clips)
 * 10. NASA HD Video Library (space, earth, rockets, ocean, storms, night sky MP4s)
 */
internal class MultiSourceVideoProviders(
    private val client: OkHttpClient,
    private val maxClipBytes: Long = 12L * 1024L * 1024L,
) {

    /**
     * Source 0A (Movies / Superheroes / Cartoons): Yarn (getyarn.io) direct 3-5 sec MP4 clips.
     * Covers Hollywood movies, Marvel/DC, and cartoons like Doraemon & Ben 10 with zero API key.
     */
    fun searchYarnVideos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val html = fetchPageText("https://getyarn.io/yarn-find?text=$encoded") ?: return@runCatching emptyList()
            parseYarnSearchHtml(html)
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "Yarn video search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 0B (Movie Dialogues & Scenes): PlayPhrase.me JSON endpoint returning 4-sec MP4 clips.
     */
    fun searchPlayPhraseVideos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val url = "https://www.playphrase.me/api/v1/phrases/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query.trim())
                .addQueryParameter("limit", "8")
                .addQueryParameter("language", "en")
                .addQueryParameter("platform", "desktop safari")
                .addQueryParameter("skip", "0")
                .build()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", VIDEO_BROWSER_UA)
                .header("Accept", "application/json")
                .header("X-Csrf-Token", "cm9v")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                parsePlayPhraseJson(body)
            }
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "PlayPhrase search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 0C (High-FPS Anime Action & Effects): Sakugabooru public JSON API (SFW rating:s).
     */
    fun searchSakugabooruVideos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val tokens = SceneMediaFetcher.extractSearchTokens(query)
            if (tokens.isEmpty()) return@runCatching emptyList()
            val tag = tokens.take(2).joinToString("_")
            val url = "https://www.sakugabooru.com/post.json".toHttpUrl().newBuilder()
                .addQueryParameter("tags", "$tag rating:s")
                .addQueryParameter("limit", "12")
                .build()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", VIDEO_APP_UA)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                parseSakugabooruJson(body, maxClipBytes)
            }
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "Sakugabooru search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 1 (Universal): Reddit Public JSON Search extracting silent H.264 v.redd.it DASH MP4s.
     * Perfect for B-roll because DASH_720/480.mp4 is pure crisp video without conflicting audio!
     */
    fun searchRedditVideos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val url = "https://www.reddit.com/search.json".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("sort", "relevance")
                .addQueryParameter("t", "all")
                .addQueryParameter("limit", "20")
                .addQueryParameter("include_over_18", "off")
                .addQueryParameter("raw_json", "1")
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "android:com.aistudio.bideo:v1.0 (by /u/bideomedia)")
                .header("Accept", "application/json")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                parseRedditSearchJson(body)
            }
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "Reddit video search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 2 (Universal): Tenor HD MP4 Search (covers superheroes, Iron Man, Doctor Doom, anime,
     * movies, sports, gaming, action & reactions in smooth H.264 MP4 format).
     */
    fun searchTenorMp4Videos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val slug = query.trim().lowercase()
                .replace(Regex("[^a-z0-9\\s]+"), " ")
                .trim()
                .replace(Regex("\\s+"), "-")
            if (slug.isBlank()) return@runCatching emptyList()

            val html = fetchPageText("https://tenor.com/search/$slug-gifs") ?: return@runCatching emptyList()
            parseTenorSearchHtml(html, fallbackTopic = query)
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "Tenor MP4 search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 3 (Universal): Giphy HD MP4 Search extracting direct media.giphy.com/.../giphy.mp4 clips.
     */
    fun searchGiphyMp4Videos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val slug = query.trim().lowercase()
                .replace(Regex("[^a-z0-9\\s]+"), " ")
                .trim()
                .replace(Regex("\\s+"), "-")
            if (slug.isBlank()) return@runCatching emptyList()

            val html = fetchPageText("https://giphy.com/search/$slug") ?: return@runCatching emptyList()
            parseGiphySearchHtml(html, fallbackTopic = query)
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "Giphy MP4 search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 4 (Universal): Bing Video Search extracting smart motion-preview MP4 clips & titles.
     */
    fun searchBingMotionVideos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val url = "https://www.bing.com/videos/asyncv2".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("async", "content")
                .addQueryParameter("first", "1")
                .addQueryParameter("count", "16")
                .addQueryParameter("adlt", "moderate")
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", VIDEO_BROWSER_UA)
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val html = resp.body?.string() ?: return@runCatching emptyList()
                parseBingVideoAsyncHtml(html, fallbackTopic = query)
            }
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "Bing motion video search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 5 (Universal/Documentary): Internet Archive public-domain MP4 clips (<= 12 MB).
     */
    fun searchInternetArchiveVideos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val cleanTerms = SceneMediaFetcher.extractSearchTokens(query).take(3)
            if (cleanTerms.isEmpty()) return@runCatching emptyList()
            val searchExpr = cleanTerms.joinToString(" AND ") + " AND mediatype:(movies) AND format:(MPEG4)"

            val url = "https://archive.org/advancedsearch.php".toHttpUrl().newBuilder()
                .addQueryParameter("q", searchExpr)
                .addQueryParameter("fl[]", "identifier")
                .addQueryParameter("fl[]", "title")
                .addQueryParameter("fl[]", "subject")
                .addQueryParameter("rows", "6")
                .addQueryParameter("page", "1")
                .addQueryParameter("output", "json")
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", VIDEO_APP_UA)
                .build()

            val docs = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                JSONObject(body).optJSONObject("response")?.optJSONArray("docs")
                    ?: return@runCatching emptyList()
            }

            buildList {
                for (i in 0 until minOf(docs.length(), 4)) {
                    val doc = docs.optJSONObject(i) ?: continue
                    val identifier = doc.optString("identifier", "").trim()
                    if (identifier.isBlank()) continue
                    val title = doc.optString("title", identifier).trim()
                    val tags = parseFlexibleStringList(doc.opt("subject"))

                    val bestFile = resolveArchiveCompactMp4(identifier) ?: continue
                    add(
                        VideoClipCandidate(
                            url = bestFile.url,
                            title = title,
                            tags = tags,
                            width = bestFile.width,
                            height = bestFile.height,
                            durationSec = bestFile.durationSec,
                            estimatedBytes = bestFile.sizeBytes,
                            source = "archive_video",
                            extension = "mp4",
                        )
                    )
                }
            }
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "Archive.org video search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 6 (Stock B-Roll): Mixkit Free Stock Videos — strictly uses the full phrase slug
     * (never splits multi-word names like "iron man" into single-word "iron" or "man" pages!).
     */
    fun searchMixkitVideos(query: String): List<VideoClipCandidate> {
        val tokens = SceneMediaFetcher.extractSearchTokens(query)
        if (tokens.isEmpty()) return emptyList()

        // Keep full multi-word subject intact so "iron man" never falls back to generic "iron" or "man"!
        val fullSlug = tokens.take(3).joinToString("-")
        val pairSlug = if (tokens.size >= 2) tokens.take(2).joinToString("-") else fullSlug
        val slugs = listOf(fullSlug, pairSlug).distinct()

        val out = mutableListOf<VideoClipCandidate>()
        val seenUrls = mutableSetOf<String>()

        for (slug in slugs) {
            val pageUrls = listOf(
                "https://mixkit.co/free-stock-video/$slug/",
                "https://mixkit.co/free-stock-video/tag/$slug/",
            )
            for (pageUrl in pageUrls) {
                val html = fetchPageText(pageUrl) ?: continue
                val parsed = parseMixkitHtml(html, fallbackTopic = "")
                for (cand in parsed) {
                    if (seenUrls.add(cand.url)) {
                        out.add(cand)
                    }
                }
                if (out.size >= 10) return out
            }
        }
        return out
    }

    /**
     * Source 7 (Stock B-Roll): Coverr Free Stock Video search extracting clean direct cdn.coverr.co MP4s.
     */
    fun searchCoverrVideos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val html = fetchPageText("https://coverr.co/s?q=$encoded") ?: return@runCatching emptyList()
            parseCoverrHtml(html)
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "Coverr video search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 8 (Stock B-Roll): Pexels Public Video Search extracting clean direct videos.pexels.com MP4s.
     */
    fun searchPexelsPublicVideos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
            val html = fetchPageText("https://www.pexels.com/search/videos/$encoded/")
                ?: return@runCatching emptyList()
            val out = mutableListOf<VideoClipCandidate>()
            val seen = mutableSetOf<String>()
            for (match in PEXELS_VIDEO_MP4_REGEX.findAll(html)) {
                val mp4 = match.value
                if (!seen.add(mp4)) continue
                val derived = deriveTitleFromSlugUrl(mp4, "")
                out.add(
                    VideoClipCandidate(
                        url = mp4,
                        title = derived.ifBlank { query },
                        tags = SceneMediaFetcher.extractSearchTokens(derived),
                        width = 1280,
                        height = 720,
                        durationSec = 8f,
                        estimatedBytes = 0L,
                        source = "pexels_video",
                        extension = "mp4",
                    )
                )
                if (out.size >= 8) break
            }
            out
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "Pexels public video search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 9 (Documentary/Real-World): Wikimedia Commons HD Video Search (480p/720p WebM/MP4 derivatives).
     */
    fun searchWikimediaVideos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val url = "https://commons.wikimedia.org/w/api.php".toHttpUrl().newBuilder()
                .addQueryParameter("action", "query")
                .addQueryParameter("generator", "search")
                .addQueryParameter("gsrsearch", "$query filetype:video")
                .addQueryParameter("gsrnamespace", "6")
                .addQueryParameter("gsrlimit", "12")
                .addQueryParameter("prop", "videoinfo")
                .addQueryParameter("viprop", "derivatives|url|size|mime")
                .addQueryParameter("format", "json")
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", VIDEO_APP_UA)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                parseWikimediaVideoJson(body, maxClipBytes)
            }
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "Wikimedia video search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 10 (Space/Science/Earth): NASA Image & Video Library official zero-key MP4 API.
     */
    fun searchNasaVideos(query: String): List<VideoClipCandidate> {
        return runCatching {
            val url = "https://images-api.nasa.gov/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("media_type", "video")
                .addQueryParameter("page_size", "6")
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", VIDEO_APP_UA)
                .build()

            val items = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                JSONObject(body).optJSONObject("collection")?.optJSONArray("items")
                    ?: return@runCatching emptyList()
            }

            buildList {
                for (i in 0 until minOf(items.length(), 4)) {
                    val item = items.optJSONObject(i) ?: continue
                    val collectionUrl = item.optString("href", "").trim()
                    if (!collectionUrl.startsWith("https://")) continue
                    val dataObj = item.optJSONArray("data")?.optJSONObject(0) ?: continue
                    val title = dataObj.optString("title", "").trim()
                    val keywordsArr = dataObj.optJSONArray("keywords")
                    val tags = buildList {
                        if (keywordsArr != null) {
                            for (k in 0 until minOf(keywordsArr.length(), 8)) {
                                val kw = keywordsArr.optString(k, "").trim()
                                if (kw.isNotBlank()) add(kw)
                            }
                        }
                    }

                    val mp4Url = resolveNasaBestMp4(collectionUrl) ?: continue
                    add(
                        VideoClipCandidate(
                            url = mp4Url,
                            title = title,
                            tags = tags,
                            width = 960,
                            height = 540,
                            durationSec = 10f,
                            estimatedBytes = 0L,
                            source = "nasa_video",
                            extension = "mp4",
                        )
                    )
                }
            }
        }.onFailure { Log.d(VIDEO_PROVIDERS_TAG, "NASA video search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    private fun fetchPageText(url: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", VIDEO_BROWSER_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            }
        }.getOrNull()
    }

    private fun resolveNasaBestMp4(collectionUrl: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(collectionUrl)
                .header("User-Agent", VIDEO_APP_UA)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string() ?: return@runCatching null
                val arr = JSONArray(body)
                val mp4s = buildList {
                    for (i in 0 until arr.length()) {
                        val raw = arr.optString(i, "").trim().replace("http://", "https://")
                        if (raw.startsWith("https://") && raw.endsWith(".mp4", ignoreCase = true)) {
                            add(raw)
                        }
                    }
                }
                mp4s.firstOrNull { "~medium.mp4" in it.lowercase() }
                    ?: mp4s.firstOrNull { "~mobile.mp4" in it.lowercase() }
                    ?: mp4s.firstOrNull { "~small.mp4" in it.lowercase() }
                    ?: mp4s.firstOrNull { "~preview.mp4" in it.lowercase() }
            }
        }.getOrNull()
    }

    private data class ArchiveMp4Hit(
        val url: String,
        val width: Int,
        val height: Int,
        val durationSec: Float,
        val sizeBytes: Long,
    )

    private fun resolveArchiveCompactMp4(identifier: String): ArchiveMp4Hit? {
        return runCatching {
            val req = Request.Builder()
                .url("https://archive.org/metadata/$identifier/files")
                .header("User-Agent", VIDEO_APP_UA)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string() ?: return@runCatching null
                val files = JSONObject(body).optJSONArray("result") ?: return@runCatching null

                var best: ArchiveMp4Hit? = null
                for (i in 0 until files.length()) {
                    val f = files.optJSONObject(i) ?: continue
                    val name = f.optString("name", "").trim()
                    if (!name.endsWith(".mp4", ignoreCase = true)) continue
                    val size = f.optString("size", "0").toLongOrNull() ?: 0L
                    if (size <= 20_000L || size > maxClipBytes) continue
                    val width = f.optString("width", "0").toIntOrNull() ?: 640
                    val height = f.optString("height", "0").toIntOrNull() ?: 360
                    val lengthSec = f.optString("length", "0").toFloatOrNull() ?: 8f
                    if (lengthSec in 0.1f..1.4f) continue
                    val encodedName = name.split("/").joinToString("/") { segment ->
                        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
                    }
                    val hit = ArchiveMp4Hit(
                        url = "https://archive.org/download/$identifier/$encodedName",
                        width = width,
                        height = height,
                        durationSec = lengthSec,
                        sizeBytes = size,
                    )
                    if (best == null || (hit.width in 480..1280 && hit.sizeBytes < best.sizeBytes)) {
                        best = hit
                    }
                }
                best
            }
        }.getOrNull()
    }

    private fun parseFlexibleStringList(raw: Any?): List<String> {
        return when (raw) {
            is String -> raw.split(",", ";").map { it.trim() }.filter { it.isNotBlank() }.take(8)
            is JSONArray -> buildList {
                for (i in 0 until minOf(raw.length(), 8)) {
                    val s = raw.optString(i, "").trim()
                    if (s.isNotBlank()) add(s)
                }
            }
            else -> emptyList()
        }
    }

    companion object {
        internal fun parseYarnSearchHtml(html: String): List<VideoClipCandidate> {
            val out = mutableListOf<VideoClipCandidate>()
            val seen = mutableSetOf<String>()
            val titleRx = Regex("""(?:title|alt)="([^"]{4,140})"""", RegexOption.IGNORE_CASE)
            val transcriptRx = Regex("""class="[^"]*transcript[^"]*"[^>]*>([^<]{4,140})<""", RegexOption.IGNORE_CASE)

            for (match in YARN_CLIP_ID_REGEX.findAll(html)) {
                val clipId = match.groupValues.getOrNull(1)?.trim().orEmpty()
                if (clipId.isBlank() || !seen.add(clipId)) continue
                val start = (match.range.first - 180).coerceAtLeast(0)
                val end = (match.range.last + 420).coerceAtMost(html.length)
                val window = html.substring(start, end)
                val title = (titleRx.find(window)?.groupValues?.getOrNull(1)
                    ?: transcriptRx.find(window)?.groupValues?.getOrNull(1))
                    ?.replace("&quot;", "\"")
                    ?.replace("&amp;", "&")
                    ?.replace("&#39;", "'")
                    ?.trim()
                    .orEmpty()
                if (title.isBlank()) continue
                out.add(
                    VideoClipCandidate(
                        url = "https://y.yarn.co/$clipId.mp4",
                        title = title,
                        tags = SceneMediaFetcher.extractSearchTokens(title),
                        width = 640,
                        height = 360,
                        durationSec = 4f,
                        estimatedBytes = 0L,
                        source = "yarn",
                        extension = "mp4",
                    )
                )
                if (out.size >= 10) break
            }
            return out
        }

        internal fun parsePlayPhraseJson(jsonBody: String): List<VideoClipCandidate> {
            val phrases = runCatching {
                JSONObject(jsonBody).optJSONArray("phrases")
            }.getOrNull() ?: return emptyList()

            val out = mutableListOf<VideoClipCandidate>()
            val seen = mutableSetOf<String>()
            for (i in 0 until phrases.length()) {
                val item = phrases.optJSONObject(i) ?: continue
                val mp4 = item.optString("video-url", "").trim()
                if (!mp4.startsWith("https://") || !seen.add(mp4)) continue
                val text = item.optString("text", "").trim()
                val sourceInfo = item.optJSONObject("video-info")?.optString("info", "")?.trim().orEmpty()
                val title = "$sourceInfo $text".trim()
                if (title.isBlank()) continue
                out.add(
                    VideoClipCandidate(
                        url = mp4,
                        title = title,
                        tags = SceneMediaFetcher.extractSearchTokens(title),
                        width = 640,
                        height = 360,
                        durationSec = 4f,
                        estimatedBytes = 0L,
                        source = "playphrase",
                        extension = "mp4",
                    )
                )
                if (out.size >= 8) break
            }
            return out
        }

        internal fun parseSakugabooruJson(
            jsonBody: String,
            maxClipBytes: Long = 12L * 1024L * 1024L,
        ): List<VideoClipCandidate> {
            val posts = runCatching { JSONArray(jsonBody) }.getOrNull() ?: return emptyList()
            val out = mutableListOf<VideoClipCandidate>()
            val seen = mutableSetOf<String>()
            for (i in 0 until posts.length()) {
                val post = posts.optJSONObject(i) ?: continue
                if (post.optString("rating", "s").lowercase() != "s") continue
                val fileUrl = post.optString("file_url", "").trim()
                if (!fileUrl.startsWith("https://") || !seen.add(fileUrl)) continue
                val lower = fileUrl.lowercase()
                if (!lower.endsWith(".mp4") && !lower.endsWith(".webm")) continue
                val fileSize = post.optLong("file_size", 0L)
                if (fileSize > maxClipBytes) continue
                val tagsStr = post.optString("tags", "").replace('_', ' ').trim()
                if (tagsStr.isBlank()) continue
                out.add(
                    VideoClipCandidate(
                        url = fileUrl,
                        title = tagsStr,
                        tags = SceneMediaFetcher.extractSearchTokens(tagsStr),
                        width = post.optInt("width", 1280),
                        height = post.optInt("height", 720),
                        durationSec = 6f,
                        estimatedBytes = fileSize,
                        source = "sakugabooru",
                        extension = if (lower.endsWith(".webm")) "webm" else "mp4",
                    )
                )
                if (out.size >= 8) break
            }
            return out
        }

        internal fun parseRedditSearchJson(jsonBody: String): List<VideoClipCandidate> {
            val children = runCatching {
                JSONObject(jsonBody).optJSONObject("data")?.optJSONArray("children")
            }.getOrNull() ?: return emptyList()

            val out = mutableListOf<VideoClipCandidate>()
            val seen = mutableSetOf<String>()
            for (i in 0 until children.length()) {
                val post = children.optJSONObject(i)?.optJSONObject("data") ?: continue
                if (post.optBoolean("over_18", false)) continue
                if (!post.optBoolean("is_video", false)) continue

                val redditVideo = post.optJSONObject("secure_media")?.optJSONObject("reddit_video")
                    ?: post.optJSONObject("media")?.optJSONObject("reddit_video")
                    ?: continue
                val fallbackUrl = redditVideo.optString("fallback_url", "")
                    .replace("&amp;", "&")
                    .trim()
                if (!fallbackUrl.startsWith("https://") || !seen.add(fallbackUrl)) continue

                val w = redditVideo.optInt("width", 720)
                val h = redditVideo.optInt("height", 720)
                val dur = redditVideo.optDouble("duration", 6.0).toFloat()
                if (w in 1 until 240 || h in 1 until 240) continue
                if (dur in 0.1f..1.0f || dur > 90f) continue

                val title = post.optString("title", "").trim()
                val subreddit = post.optString("subreddit", "").trim()
                val tags = buildList {
                    if (subreddit.isNotBlank()) add(subreddit)
                    addAll(SceneMediaFetcher.extractSearchTokens(title).take(8))
                }

                // Prefer compact DASH_480 fallback if DASH_1080/720 is large
                val lowerUrl = fallbackUrl.replace(Regex("""DASH_1080\.mp4"""), "DASH_720.mp4")
                val backup480 = lowerUrl.replace(Regex("""DASH_720\.mp4"""), "DASH_480.mp4")
                    .takeIf { it != lowerUrl }

                out.add(
                    VideoClipCandidate(
                        url = lowerUrl,
                        fallbackUrl = backup480,
                        title = title,
                        tags = tags,
                        width = w,
                        height = h,
                        durationSec = dur,
                        estimatedBytes = 0L,
                        source = "reddit_video",
                        extension = "mp4",
                    )
                )
                if (out.size >= 14) break
            }
            return out
        }

        internal fun parseTenorSearchHtml(html: String, fallbackTopic: String): List<VideoClipCandidate> {
            val out = mutableListOf<VideoClipCandidate>()
            val seenSlugs = mutableSetOf<String>()
            for (match in TENOR_MP4_REGEX.findAll(html)) {
                val fullUrl = match.value
                val tokenId = match.groupValues.getOrNull(1).orEmpty()
                val slugName = match.groupValues.getOrNull(2).orEmpty()
                // Skip tiny low-res nano/tiny previews; prefer full AAAPo / AAAAPo / AAAP1 MP4 renditions
                if (tokenId.endsWith("AAAP0") || tokenId.endsWith("AAAPs") || slugName.isBlank()) continue
                val cleanTitle = slugName
                    .replace(Regex("""[-_]+"""), " ")
                    .replace(Regex("""\b(?:gif|tenor|meme)\b""", RegexOption.IGNORE_CASE), "")
                    .trim()
                if (cleanTitle.length < 3) continue
                val dedupeKey = cleanTitle.lowercase()
                if (!seenSlugs.add(dedupeKey)) continue

                out.add(
                    VideoClipCandidate(
                        url = fullUrl,
                        title = cleanTitle,
                        tags = SceneMediaFetcher.extractSearchTokens(cleanTitle),
                        width = 640,
                        height = 480,
                        durationSec = 3.5f,
                        estimatedBytes = 0L,
                        source = "tenor_mp4",
                        extension = "mp4",
                    )
                )
                if (out.size >= 14) break
            }
            return out
        }

        internal fun parseGiphySearchHtml(html: String, fallbackTopic: String): List<VideoClipCandidate> {
            val out = mutableListOf<VideoClipCandidate>()
            val seenIds = mutableSetOf<String>()
            for (match in GIPHY_MEDIA_REGEX.findAll(html)) {
                val giphyId = match.groupValues.getOrNull(1).orEmpty()
                if (giphyId.isBlank() || !seenIds.add(giphyId)) continue

                // Grab nearby title/alt around the match in HTML so scoring uses real Giphy clip titles
                val start = (match.range.first - 260).coerceAtLeast(0)
                val end = (match.range.last + 260).coerceAtMost(html.length)
                val window = html.substring(start, end)
                val nearbyTitle = Regex("""(?:alt|title)="([^"]{4,120})"""", RegexOption.IGNORE_CASE)
                    .find(window)?.groupValues?.getOrNull(1)?.trim()
                    .orEmpty()
                val title = nearbyTitle.ifBlank { fallbackTopic }
                val mp4Url = "https://media.giphy.com/media/$giphyId/giphy.mp4"

                out.add(
                    VideoClipCandidate(
                        url = mp4Url,
                        title = title,
                        tags = SceneMediaFetcher.extractSearchTokens(title),
                        width = 480,
                        height = 480,
                        durationSec = 3.5f,
                        estimatedBytes = 0L,
                        source = "giphy_mp4",
                        extension = "mp4",
                    )
                )
                if (out.size >= 12) break
            }
            return out
        }

        internal fun parseBingVideoAsyncHtml(html: String, fallbackTopic: String): List<VideoClipCandidate> {
            val out = mutableListOf<VideoClipCandidate>()
            val seen = mutableSetOf<String>()

            // 1. Structured Bing vrhm JSON metadata containing title + motion preview MP4
            for (match in BING_VRHM_REGEX.findAll(html)) {
                val rawJson = match.groupValues[1]
                    .replace("&quot;", "\"")
                    .replace("&amp;", "&")
                    .replace("&#39;", "'")
                val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: continue
                val title = obj.optString("vt", obj.optString("t", "")).trim()
                val motionUrl = obj.optString("murl", obj.optString("vurl", "")).trim()
                if (motionUrl.startsWith("https://") && motionUrl.contains(".mp4", ignoreCase = true) && seen.add(motionUrl)) {
                    out.add(
                        VideoClipCandidate(
                            url = motionUrl,
                            title = title.ifBlank { fallbackTopic },
                            tags = SceneMediaFetcher.extractSearchTokens(title),
                            width = 640,
                            height = 360,
                            durationSec = 5f,
                            estimatedBytes = 0L,
                            source = "bing_video",
                            extension = "mp4",
                        )
                    )
                }
            }

            // 2. Direct Bing CDN motion-thumbnail MP4 URLs embedded in video cards
            for (match in BING_DIRECT_MP4_REGEX.findAll(html)) {
                val mp4Url = match.value.replace("&amp;", "&")
                if (!seen.add(mp4Url)) continue
                val start = (match.range.first - 300).coerceAtLeast(0)
                val end = (match.range.last + 300).coerceAtMost(html.length)
                val window = html.substring(start, end)
                val nearbyTitle = Regex("""(?:title|aria-label|alt)="([^"]{5,140})"""", RegexOption.IGNORE_CASE)
                    .find(window)?.groupValues?.getOrNull(1)?.trim()
                    .orEmpty()
                if (nearbyTitle.isBlank()) continue
                out.add(
                    VideoClipCandidate(
                        url = mp4Url,
                        title = nearbyTitle,
                        tags = SceneMediaFetcher.extractSearchTokens(nearbyTitle),
                        width = 640,
                        height = 360,
                        durationSec = 5f,
                        estimatedBytes = 0L,
                        source = "bing_video",
                        extension = "mp4",
                    )
                )
                if (out.size >= 12) break
            }
            return out
        }

        internal fun parseMixkitHtml(html: String, fallbackTopic: String): List<VideoClipCandidate> {
            val results = mutableListOf<VideoClipCandidate>()
            val seen = mutableSetOf<String>()

            for (blockMatch in MIXKIT_ITEM_BLOCK_REGEX.findAll(html)) {
                val block = blockMatch.value
                val mp4 = MIXKIT_MP4_REGEX.find(block)?.value ?: continue
                if (!seen.add(mp4)) continue
                val title = MIXKIT_TITLE_REGEX.find(block)?.groupValues?.getOrNull(1)
                    ?.trim()
                    ?.ifBlank { deriveTitleFromSlugUrl(mp4, fallbackTopic) }
                    ?: deriveTitleFromSlugUrl(mp4, fallbackTopic)
                val upgraded = upgradeMixkitTo720(mp4)
                results.add(
                    VideoClipCandidate(
                        url = upgraded,
                        fallbackUrl = if (upgraded != mp4) mp4 else null,
                        title = title,
                        tags = SceneMediaFetcher.extractSearchTokens(title),
                        width = if (upgraded.contains("-720.mp4", ignoreCase = true)) 1280 else 640,
                        height = if (upgraded.contains("-720.mp4", ignoreCase = true)) 720 else 360,
                        durationSec = 8f,
                        estimatedBytes = 0L,
                        source = "mixkit",
                        extension = "mp4",
                    )
                )
                if (results.size >= 12) return results
            }

            for (match in MIXKIT_MP4_REGEX.findAll(html)) {
                val mp4 = match.value
                if (!seen.add(mp4)) continue
                val title = deriveTitleFromSlugUrl(mp4, fallbackTopic)
                val upgraded = upgradeMixkitTo720(mp4)
                results.add(
                    VideoClipCandidate(
                        url = upgraded,
                        fallbackUrl = if (upgraded != mp4) mp4 else null,
                        title = title,
                        tags = SceneMediaFetcher.extractSearchTokens(title),
                        width = if (upgraded.contains("-720.mp4", ignoreCase = true)) 1280 else 640,
                        height = if (upgraded.contains("-720.mp4", ignoreCase = true)) 720 else 360,
                        durationSec = 8f,
                        estimatedBytes = 0L,
                        source = "mixkit",
                        extension = "mp4",
                    )
                )
                if (results.size >= 12) break
            }
            return results
        }

        internal fun parseCoverrHtml(html: String, fallbackTopic: String = ""): List<VideoClipCandidate> {
            val results = mutableListOf<VideoClipCandidate>()
            val seen = mutableSetOf<String>()
            for (match in COVERR_MP4_REGEX.findAll(html)) {
                val mp4 = match.value
                if (!seen.add(mp4)) continue
                val title = deriveTitleFromSlugUrl(mp4, fallbackTopic)
                results.add(
                    VideoClipCandidate(
                        url = mp4,
                        title = title,
                        tags = SceneMediaFetcher.extractSearchTokens(title),
                        width = 1280,
                        height = 720,
                        durationSec = 8f,
                        estimatedBytes = 0L,
                        source = "coverr",
                        extension = "mp4",
                    )
                )
                if (results.size >= 10) break
            }
            return results
        }

        internal fun parseWikimediaVideoJson(
            jsonBody: String,
            maxClipBytes: Long = 12L * 1024L * 1024L,
        ): List<VideoClipCandidate> {
            val pages = runCatching {
                JSONObject(jsonBody).optJSONObject("query")?.optJSONObject("pages")
            }.getOrNull() ?: return emptyList()

            val out = mutableListOf<VideoClipCandidate>()
            val keys = pages.keys()
            while (keys.hasNext()) {
                val page = pages.optJSONObject(keys.next()) ?: continue
                val rawTitle = page.optString("title", "")
                    .removePrefix("File:")
                    .replace(Regex("""\.[a-z0-9]{2,5}$""", RegexOption.IGNORE_CASE), "")
                    .replace("_", " ")
                    .trim()
                val infoArr = page.optJSONArray("videoinfo") ?: continue
                val info = infoArr.optJSONObject(0) ?: continue
                val duration = info.optDouble("duration", 0.0).toFloat()
                if (duration in 0.1f..1.3f) continue

                val derivatives = info.optJSONArray("derivatives")
                var chosenUrl = ""
                var chosenW = 0
                var chosenH = 0
                var chosenExt = "webm"
                var bestRank = Int.MIN_VALUE

                if (derivatives != null) {
                    for (d in 0 until derivatives.length()) {
                        val deriv = derivatives.optJSONObject(d) ?: continue
                        val src = deriv.optString("src", "").trim()
                        val type = deriv.optString("type", "").lowercase()
                        if (!src.startsWith("https://")) continue
                        val isSupported = "webm" in type || "mp4" in type ||
                            src.endsWith(".webm", ignoreCase = true) ||
                            src.endsWith(".mp4", ignoreCase = true)
                        if (!isSupported) continue
                        val w = deriv.optInt("width", 0)
                        val h = deriv.optInt("height", 0)
                        if (w < 320 && h < 320) continue
                        val rank = when {
                            "mp4" in type && maxOf(w, h) in 480..1280 -> 100
                            "vp9" in type && maxOf(w, h) in 480..960 -> 90
                            maxOf(w, h) in 480..960 -> 80
                            maxOf(w, h) in 961..1280 -> 70
                            else -> 40
                        }
                        if (rank > bestRank) {
                            bestRank = rank
                            chosenUrl = src
                            chosenW = w
                            chosenH = h
                            chosenExt = if (src.endsWith(".mp4", ignoreCase = true)) "mp4" else "webm"
                        }
                    }
                }

                if (chosenUrl.isBlank()) {
                    val origUrl = info.optString("url", "").trim()
                    val mime = info.optString("mime", "").lowercase()
                    val size = info.optLong("size", 0L)
                    if (origUrl.startsWith("https://") &&
                        size in 20_000L..maxClipBytes &&
                        ("video/mp4" in mime || "video/webm" in mime)
                    ) {
                        chosenUrl = origUrl
                        chosenW = info.optInt("width", 640)
                        chosenH = info.optInt("height", 360)
                        chosenExt = if ("mp4" in mime) "mp4" else "webm"
                    }
                }

                if (chosenUrl.isNotBlank()) {
                    out.add(
                        VideoClipCandidate(
                            url = chosenUrl,
                            title = rawTitle,
                            tags = SceneMediaFetcher.extractSearchTokens(rawTitle),
                            width = chosenW,
                            height = chosenH,
                            durationSec = if (duration > 0f) duration else 8f,
                            estimatedBytes = 0L,
                            source = "wikimedia_video",
                            extension = chosenExt,
                        )
                    )
                }
            }
            return out
        }

        private fun upgradeMixkitTo720(url: String): String {
            return if (MIXKIT_RES_360_REGEX.containsMatchIn(url)) {
                url.replace(MIXKIT_RES_360_REGEX, "-720.mp4")
            } else {
                url
            }
        }

        private fun deriveTitleFromSlugUrl(url: String, fallbackTopic: String): String {
            val fileSegment = url.substringAfterLast('/').substringBeforeLast('.')
            val cleaned = fileSegment
                .replace(Regex("""^(?:mixkit|coverr|pexels)[-_]+""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""[-_]\d{2,6}(?:p|hd|sd|uhd|preview|large|medium|small)?$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""[-_]+"""), " ")
                .trim()
            return if (cleaned.length >= 4 && cleaned.any { it.isLetter() }) {
                cleaned
            } else {
                fallbackTopic
            }
        }
    }
}
