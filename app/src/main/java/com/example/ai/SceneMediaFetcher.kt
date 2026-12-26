package com.example.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.example.diagnostics.BideoDiagnostics
import com.example.data.EditableScene
import com.example.data.VideoStyle
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AspectRatio
import com.google.firebase.ai.type.ImageConfig
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.ImageSize
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

private const val TAG = "SceneMediaFetcher"
private const val AI_IMAGE_TIMEOUT_MS = 60_000L
private const val MAX_BITMAP_EDGE = 1440
private const val MIN_PHOTO_EDGE = 420
private const val STRONG_MATCH_SCORE_THRESHOLD = 48

// Anything that fails the subject-relevance gate is parked far below every real threshold.
private const val OFF_TOPIC_MEDIA_SCORE = -100
private const val STRONG_VIDEO_MATCH_THRESHOLD = 45
private const val MAX_VIDEO_CLIP_BYTES = 12L * 1024L * 1024L

internal data class PhotoCandidate(
    val url: String,
    val title: String,
    val tags: List<String>,
    val width: Int,
    val height: Int,
    val source: String,
)

data class SceneVisualMedia(
    val bitmap: Bitmap?,
    val videoFile: File? = null,
    val videoRotationDegrees: Int = 0,
    val isMotionVideo: Boolean = false,
)

/**
 * High-precision hybrid visual & universal video footage engine for Bideo scenes:
 * - Tier 1: Real Moving HD Video Clips pooled in parallel across 10 zero-key universal + stock
 *   video providers (Reddit HD v.redd.it, Tenor HD MP4, Giphy HD MP4, Bing Motion Video,
 *   Internet Archive Movies, Mixkit, Coverr, Pexels Video, Wikimedia Video, NASA Video),
 *   filtered through a strict subject-entity & phrase relevance gate so off-topic stock clips
 *   never hijack named-character or specific scenes.
 * - Tier 2: Bespoke AI Scene Artwork via Firebase AI Logic (`gemini-nano-banana-2.1` + zero-config
 *   retry + `gemini-3.1-flash-lite-image`) anchored directly to the spoken beat & characters.
 * - Tier 3: Parallel 9-source HD Photography & Visual Aggregator (Bing HD, DuckDuckGo HD, Unsplash HD,
 *   Openverse, Flickr HD, NASA, Art Institute IIIF, Wikimedia Commons HD, Wikipedia Lead HD).
 */
@OptIn(PublicPreviewAPI::class)
class SceneMediaFetcher {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(14, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val providers = MultiSourceMediaProviders(
        client = client,
        minPhotoEdge = MIN_PHOTO_EDGE,
    )

    private val videoProviders = MultiSourceVideoProviders(
        client = client,
        maxClipBytes = MAX_VIDEO_CLIP_BYTES,
    )

    private val portraitImageModel: GenerativeModel by lazy {
        buildAiImageModel(modelName = "gemini-nano-banana-2.1", isPortrait = true, useImageConfig = true)
    }

    private val landscapeImageModel: GenerativeModel by lazy {
        buildAiImageModel(modelName = "gemini-nano-banana-2.1", isPortrait = false, useImageConfig = true)
    }

    private val zeroConfigImageModel: GenerativeModel by lazy {
        buildAiImageModel(modelName = "gemini-nano-banana-2.1", isPortrait = true, useImageConfig = false)
    }

    private val portraitFastImageModel: GenerativeModel by lazy {
        buildAiImageModel(modelName = "gemini-3.1-flash-lite-image", isPortrait = true, useImageConfig = true)
    }

    private val landscapeFastImageModel: GenerativeModel by lazy {
        buildAiImageModel(modelName = "gemini-3.1-flash-lite-image", isPortrait = false, useImageConfig = true)
    }

    private fun buildAiImageModel(
        modelName: String,
        isPortrait: Boolean,
        useImageConfig: Boolean,
    ): GenerativeModel {
        val config = generationConfig {
            responseModalities = listOf(ResponseModality.IMAGE)
            if (useImageConfig) {
                imageConfig = ImageConfig.builder()
                    .setAspectRatio(if (isPortrait) AspectRatio.PORTRAIT_9x16 else AspectRatio.LANDSCAPE_16x9)
                    .setImageSize(ImageSize.SIZE_1K)
                    .build()
            }
        }
        return Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = config,
        )
    }

    suspend fun fetchSceneVisuals(
        scenes: List<EditableScene>,
        storyTitle: String,
        aspectRatio: String,
        style: VideoStyle,
        workDir: File,
        characterAnchor: String = "",
        onSceneCompleted: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): List<SceneVisualMedia> = coroutineScope {
        val total = scenes.size
        val completedCount = AtomicInteger(0)
        val usedUrls = Collections.synchronizedSet(mutableSetOf<String>())
        val usedFingerprints = Collections.synchronizedSet(mutableSetOf<String>())
        val aiBlockedForBatch = AtomicBoolean(false)
        val semaphore = Semaphore(permits = 3)

        scenes.mapIndexed { index, scene ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    currentCoroutineContext().ensureActive()
                    val visual = fetchSingleSceneVisualMedia(
                        scene = scene,
                        sceneIndex = index,
                        totalScenes = total,
                        storyTitle = storyTitle,
                        aspectRatio = aspectRatio,
                        style = style,
                        workDir = workDir,
                        characterAnchor = characterAnchor,
                        usedUrls = usedUrls,
                        usedFingerprints = usedFingerprints,
                        aiBlockedForBatch = aiBlockedForBatch,
                    )
                    val done = completedCount.incrementAndGet()
                    onSceneCompleted(done, total)
                    visual
                }
            }
        }.awaitAll()
    }

    suspend fun fetchSceneBitmaps(
        scenes: List<EditableScene>,
        storyTitle: String,
        aspectRatio: String,
        style: VideoStyle,
        onSceneCompleted: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): List<Bitmap?> = coroutineScope {
        val total = scenes.size
        val completedCount = AtomicInteger(0)
        val usedUrls = Collections.synchronizedSet(mutableSetOf<String>())
        val usedFingerprints = Collections.synchronizedSet(mutableSetOf<String>())
        val aiBlockedForBatch = AtomicBoolean(false)
        val semaphore = Semaphore(permits = 3)

        scenes.mapIndexed { index, scene ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    currentCoroutineContext().ensureActive()
                    val bmp = fetchSingleSceneVisualMedia(
                        scene = scene,
                        sceneIndex = index,
                        totalScenes = total,
                        storyTitle = storyTitle,
                        aspectRatio = aspectRatio,
                        style = style,
                        workDir = null,
                        usedUrls = usedUrls,
                        usedFingerprints = usedFingerprints,
                        aiBlockedForBatch = aiBlockedForBatch,
                    ).bitmap
                    val done = completedCount.incrementAndGet()
                    onSceneCompleted(done, total)
                    bmp
                }
            }
        }.awaitAll()
    }

    suspend fun fetchSceneBitmap(
        keyword: String,
        visualPrompt: String = "",
        aspectRatio: String = "9:16",
        style: VideoStyle = VideoStyle.CINEMATIC,
    ): Bitmap? = withContext(Dispatchers.IO) {
        fetchSingleSceneVisualMedia(
            scene = EditableScene(
                narration = "",
                visualKeyword = keyword,
                visualPrompt = visualPrompt,
            ),
            sceneIndex = 0,
            totalScenes = 1,
            storyTitle = "",
            aspectRatio = aspectRatio,
            style = style,
            workDir = null,
            usedUrls = Collections.synchronizedSet(mutableSetOf()),
            usedFingerprints = Collections.synchronizedSet(mutableSetOf()),
            aiBlockedForBatch = AtomicBoolean(false),
        ).bitmap
    }

    private suspend fun fetchSingleSceneVisualMedia(
        scene: EditableScene,
        sceneIndex: Int,
        totalScenes: Int,
        storyTitle: String,
        aspectRatio: String,
        style: VideoStyle,
        workDir: File?,
        usedUrls: MutableSet<String>,
        usedFingerprints: MutableSet<String>,
        aiBlockedForBatch: AtomicBoolean,
        characterAnchor: String = "",
    ): SceneVisualMedia {
        val isPortrait = aspectRatio == "9:16"
        val heuristicTier = classifySceneTier(
            visualKeyword = scene.visualKeyword,
            fallbackKeyword = scene.fallbackKeyword,
            visualPrompt = scene.visualPrompt,
        )
        val routingTier = when (scene.visualType.lowercase()) {
            "pop_culture" -> SceneRoutingTier.POP_CULTURE
            "ai_scene" -> SceneRoutingTier.IMAGINARY
            else -> heuristicTier
        }

        // Tier 1 / Tier 2: Real Moving HD Video Footage routed by scene category:
        // - POP_CULTURE / IMAGINARY: Yarn + Tenor + GIPHY + PlayPhrase + Sakugabooru + Reddit + Bing Motion + Archive
        // - REAL_WORLD: Mixkit + Coverr + Pexels + Wikimedia + NASA + Archive + Reddit + Bing Motion
        if (workDir != null && (style != VideoStyle.STORYBOOK || sceneIndex % 2 == 1)) {
            val videoHit = fetchBestMultiSourceVideoClip(
                scene = scene,
                sceneIndex = sceneIndex,
                isPortrait = isPortrait,
                routingTier = routingTier,
                workDir = workDir,
                usedUrls = usedUrls,
                usedFingerprints = usedFingerprints,
            )
            if (videoHit != null) {
                return videoHit
            }
        }

        // Tier 3A: Bespoke AI Scene Artwork (Firebase AI Logic -> zero-key Pollinations.ai Flux fallback)
        val artPrompt = buildSceneArtworkPrompt(
            scene = scene,
            sceneIndex = sceneIndex,
            totalScenes = totalScenes,
            storyTitle = storyTitle,
            isPortrait = isPortrait,
            style = style,
            characterAnchor = characterAnchor,
        )
        if (!aiBlockedForBatch.get()) {
            val generated = generateAiSceneArtwork(
                prompt = artPrompt,
                isPortrait = isPortrait,
                aiBlockedForBatch = aiBlockedForBatch,
            )
            if (generated != null) {
                return SceneVisualMedia(bitmap = generated, isMotionVideo = false)
            }
        }

        // Instant zero-key Pollinations.ai Flux artwork for imaginary/pop-culture scenes (animated with smooth zoom/pan!)
        val basePollinationsPrompt = scene.visualPrompt.ifBlank { scene.visualKeyword }
        val pollinationsPrompt = if (characterAnchor.isNotBlank() && basePollinationsPrompt.isNotBlank()) {
            "$basePollinationsPrompt. Consistent character design: ${characterAnchor.trim()}"
        } else {
            basePollinationsPrompt
        }
        if (pollinationsPrompt.isNotBlank()) {
            val pollinationsBmp = fetchPollinationsSceneBitmap(
                visualPrompt = pollinationsPrompt,
                isPortrait = isPortrait,
            )
            if (pollinationsBmp != null) {
                Log.d(TAG, "Generated Pollinations.ai [$routingTier] artwork for '${scene.visualKeyword}'")
                return SceneVisualMedia(bitmap = pollinationsBmp, isMotionVideo = false)
            }
        }

        // Tier 3B: Parallel 9-Source HD Visual Aggregator (DuckDuckGo / Bing / Unsplash / Openverse / Wikimedia / etc.)
        val photo = fetchBestMultiSourcePhoto(
            keyword = scene.visualKeyword,
            fallbackKeyword = scene.fallbackKeyword,
            visualPrompt = scene.visualPrompt,
            isPortrait = isPortrait,
            style = style,
            usedUrls = usedUrls,
            usedFingerprints = usedFingerprints,
        )
        return SceneVisualMedia(bitmap = photo, isMotionVideo = false)
    }

    private suspend fun fetchBestMultiSourceVideoClip(
        scene: EditableScene,
        sceneIndex: Int,
        isPortrait: Boolean,
        routingTier: SceneRoutingTier,
        workDir: File,
        usedUrls: MutableSet<String>,
        usedFingerprints: MutableSet<String>,
    ): SceneVisualMedia? {
        val queries = buildSearchQueries(
            keyword = scene.visualKeyword,
            fallbackKeyword = scene.fallbackKeyword,
            visualPrompt = scene.visualPrompt,
        )
        if (queries.isEmpty()) return null

        val primaryTokens = extractSearchTokens("${scene.visualKeyword} ${scene.fallbackKeyword}")
        val contextTokens = extractSearchTokens(scene.visualPrompt).filterNot { it in primaryTokens }
        val exactPhrases = buildExactPhrases(scene.visualKeyword, scene.fallbackKeyword)
        val pooled = mutableListOf<VideoClipCandidate>()

        for ((idx, query) in queries.take(2).withIndex()) {
            currentCoroutineContext().ensureActive()
            val batch = fetchAllVideoProvidersInParallel(query, primaryTokens + contextTokens, routingTier)
            pooled.addAll(batch)

            val ranked = rankVideoCandidates(
                candidates = pooled,
                queryTokens = primaryTokens,
                contextTokens = contextTokens,
                wantPortrait = isPortrait,
                usedUrls = usedUrls,
                usedFingerprints = usedFingerprints,
                exactPhrases = exactPhrases,
            )
            val topScore = ranked.firstOrNull()?.let {
                scoreVideoCandidate(it, primaryTokens, contextTokens, isPortrait, exactPhrases)
            } ?: Int.MIN_VALUE

            val readyToDownload = topScore >= STRONG_VIDEO_MATCH_THRESHOLD ||
                idx == queries.take(2).lastIndex

            if (readyToDownload && topScore >= STRONG_VIDEO_MATCH_THRESHOLD) {
                for ((attempt, candidate) in ranked.take(5).withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val candidateScore = scoreVideoCandidate(
                        candidate = candidate,
                        queryTokens = primaryTokens,
                        contextTokens = contextTokens,
                        wantPortrait = isPortrait,
                        exactPhrases = exactPhrases,
                    )
                    if (candidateScore < STRONG_VIDEO_MATCH_THRESHOLD) break

                    val ext = candidate.extension.ifBlank { "mp4" }
                    val clipFile = File(workDir, "scene_clip_${sceneIndex}_$attempt.$ext")
                    val downloaded = downloadVideoClipToFile(candidate.url, clipFile) ||
                        (candidate.fallbackUrl != null && downloadVideoClipToFile(candidate.fallbackUrl, clipFile))

                    if (downloaded) {
                        val probe = SceneVideoFrameReader.probeClip(clipFile)
                        if (probe != null) {
                            usedUrls.add(candidate.url)
                            candidate.fallbackUrl?.let { usedUrls.add(it) }
                            val fp = titleFingerprint(candidate.title)
                            if (fp.isNotBlank()) usedFingerprints.add(fp)
                            Log.d(
                                TAG,
                                "Matched real video clip for '${scene.visualKeyword}' via ${candidate.source} " +
                                    "(score=$candidateScore, ${probe.width}x${probe.height}, ${probe.durationMs}ms)",
                            )
                            return SceneVisualMedia(
                                bitmap = probe.posterFrame,
                                videoFile = clipFile,
                                videoRotationDegrees = probe.rotationDegrees,
                                isMotionVideo = true,
                            )
                        } else {
                            runCatching { clipFile.delete() }
                        }
                    }
                }
            }
        }
        return null
    }

    private suspend fun fetchAllVideoProvidersInParallel(
        query: String,
        queryTokens: List<String>,
        routingTier: SceneRoutingTier = SceneRoutingTier.REAL_WORLD,
    ): List<VideoClipCandidate> = coroutineScope {
        val jobs = buildList {
            when (routingTier) {
                SceneRoutingTier.POP_CULTURE, SceneRoutingTier.IMAGINARY -> {
                    // Tier 1: Movies, Superheroes, Cartoons, Anime & Pop-Culture Direct MP4 Providers
                    add(async(Dispatchers.IO) { videoProviders.searchYarnVideos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchTenorMp4Videos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchGiphyMp4Videos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchPlayPhraseVideos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchRedditVideos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchBingMotionVideos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchInternetArchiveVideos(query) })
                    if (queryTokens.any { it in ANIME_ROUTING_KEYWORDS }) {
                        add(async(Dispatchers.IO) { videoProviders.searchSakugabooruVideos(query) })
                    }
                }
                SceneRoutingTier.REAL_WORLD -> {
                    // Tier 2: Real-World Stock & Documentary Video Providers + Universal Backup
                    add(async(Dispatchers.IO) { videoProviders.searchMixkitVideos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchCoverrVideos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchPexelsPublicVideos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchWikimediaVideos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchInternetArchiveVideos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchRedditVideos(query) })
                    add(async(Dispatchers.IO) { videoProviders.searchBingMotionVideos(query) })
                    if (providers.shouldQueryNasa(queryTokens) || queryTokens.any { it in setOf("sky", "night", "ocean", "earth", "storm", "fire", "cloud", "sun", "water", "city") }) {
                        add(async(Dispatchers.IO) { videoProviders.searchNasaVideos(query) })
                    }
                }
            }
        }
        jobs.awaitAll().flatten()
    }

    private fun fetchPollinationsSceneBitmap(
        visualPrompt: String,
        isPortrait: Boolean,
    ): Bitmap? {
        return runCatching {
            val w = if (isPortrait) 720 else 1280
            val h = if (isPortrait) 1280 else 720
            val cleanPrompt = "${visualPrompt.trim()}, cinematic lighting, sharp detail, no text, no watermark"
                .take(360)
            val encoded = java.net.URLEncoder.encode(cleanPrompt, "UTF-8").replace("+", "%20")
            val url = "https://image.pollinations.ai/prompt/$encoded?width=$w&height=$h&model=flux&nologo=true"
            downloadDecodedBitmap(url)
        }.onFailure { Log.d(TAG, "Pollinations.ai scene art unavailable: ${it.message}") }
            .getOrNull()
    }

    private fun downloadVideoClipToFile(videoUrl: String, destFile: File): Boolean {
        val tmpFile = File(destFile.parentFile, "${destFile.name}.dl")
        return try {
            val req = Request.Builder()
                .url(videoUrl)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36",
                )
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val ctype = resp.header("Content-Type").orEmpty().lowercase()
                if (ctype.isNotBlank() &&
                    "video/" !in ctype &&
                    "octet-stream" !in ctype &&
                    "mp4" !in ctype &&
                    "webm" !in ctype
                ) {
                    return false
                }
                val contentLength = resp.body?.contentLength() ?: -1L
                if (contentLength > MAX_VIDEO_CLIP_BYTES) return false
                val input = resp.body?.byteStream() ?: return false
                var total = 0L
                val buf = ByteArray(16 * 1024)
                FileOutputStream(tmpFile).use { out ->
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_VIDEO_CLIP_BYTES) {
                            return false
                        }
                        out.write(buf, 0, read)
                    }
                }
                if (total < 20_000L) return false
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    tmpFile.delete()
                }
                true
            }
        } catch (e: Exception) {
            Log.d(TAG, "Video clip download failed for $videoUrl: ${e.message}")
            false
        } finally {
            if (tmpFile.exists()) runCatching { tmpFile.delete() }
        }
    }

    private suspend fun generateAiSceneArtwork(
        prompt: String,
        isPortrait: Boolean,
        aiBlockedForBatch: AtomicBoolean,
    ): Bitmap? {
        val primary = if (isPortrait) portraitImageModel else landscapeImageModel
        val secondary = if (isPortrait) portraitFastImageModel else landscapeFastImageModel

        val attemptQueue = listOf(primary, zeroConfigImageModel, secondary)
        for ((attemptIdx, model) in attemptQueue.withIndex()) {
            try {
                val bitmap = withTimeout(AI_IMAGE_TIMEOUT_MS) {
                    val response = model.generateContent(prompt)
                    response.candidates
                        .firstOrNull()
                        ?.content
                        ?.parts
                        ?.filterIsInstance<ImagePart>()
                        ?.firstOrNull()
                        ?.image
                }
                if (bitmap != null && !bitmap.isRecycled && bitmap.width >= 256 && bitmap.height >= 256) {
                    return bitmap
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "AI image model #$attemptIdx timed out after ${AI_IMAGE_TIMEOUT_MS}ms")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message.orEmpty().lowercase()
                Log.w(TAG, "AI image model #$attemptIdx failed: ${e.message}")
                val isNonTransientBillingOrAuth =
                    e is ServerException && (
                        "billing" in msg ||
                            "blaze" in msg ||
                            "permission" in msg ||
                            "403" in msg ||
                            "401" in msg ||
                            "app check" in msg ||
                            "not enabled" in msg
                        )
                if (isNonTransientBillingOrAuth) {
                    aiBlockedForBatch.set(true)
                    return null
                }
            }
        }
        return null
    }

    /**
     * Queries all relevant HD visual providers concurrently, pools every candidate,
     * scores them against the exact spoken nouns and orientation, and expands to the
     * pure-noun fallback query automatically if the first batch lacks a high-confidence match.
     */
    private suspend fun fetchBestMultiSourcePhoto(
        keyword: String,
        fallbackKeyword: String,
        visualPrompt: String,
        isPortrait: Boolean,
        style: VideoStyle,
        usedUrls: MutableSet<String>,
        usedFingerprints: MutableSet<String>,
    ): Bitmap? {
        val queries = buildSearchQueries(
            keyword = keyword,
            fallbackKeyword = fallbackKeyword,
            visualPrompt = visualPrompt,
        )
        val primaryTokens = extractSearchTokens("$keyword $fallbackKeyword")
        val contextTokens = extractSearchTokens(visualPrompt).filterNot { it in primaryTokens }
        val exactPhrases = buildExactPhrases(keyword, fallbackKeyword)
        val preferArtistic = style == VideoStyle.STORYBOOK || style == VideoStyle.NOIR

        val pooledCandidates = mutableListOf<PhotoCandidate>()
        val searchQueries = queries.take(4)
        var bestRejectedScore = Int.MIN_VALUE

        for ((queryIdx, query) in searchQueries.withIndex()) {
            currentCoroutineContext().ensureActive()
            val batch = fetchAllProvidersInParallel(
                query = query,
                isPortrait = isPortrait,
                queryTokens = primaryTokens + contextTokens,
                preferArtistic = preferArtistic,
            )
            pooledCandidates.addAll(batch)

            val rankedNow = rankPhotoCandidates(
                candidates = pooledCandidates,
                queryTokens = primaryTokens,
                contextTokens = contextTokens,
                wantPortrait = isPortrait,
                usedUrls = usedUrls,
                usedFingerprints = usedFingerprints,
                exactPhrases = exactPhrases,
            )

            val topScore = rankedNow.firstOrNull()?.let {
                scorePhotoCandidate(it, primaryTokens, contextTokens, isPortrait, exactPhrases)
            } ?: Int.MIN_VALUE

            // If we already have a high-confidence visual match (or exhausted queries), try downloading top ranked!
            val shouldAttemptDownload = topScore >= STRONG_MATCH_SCORE_THRESHOLD ||
                queryIdx == searchQueries.lastIndex ||
                rankedNow.size >= 12
            if (topScore > bestRejectedScore) bestRejectedScore = topScore

            if (shouldAttemptDownload && rankedNow.isNotEmpty()) {
                for (candidate in rankedNow.take(8)) {
                    // Ranking is score-descending, so the first sub-threshold candidate means every
                    // later one is worse: stop instead of accepting an unrelated picture. A clean
                    // themed backdrop always beats a stock photo that has nothing to do with the
                    // narration, which is where "the visuals don't match" complaints come from.
                    val candidateScore = scorePhotoCandidate(
                        candidate = candidate,
                        queryTokens = primaryTokens,
                        contextTokens = contextTokens,
                        wantPortrait = isPortrait,
                        exactPhrases = exactPhrases,
                    )
                    if (candidateScore < STRONG_MATCH_SCORE_THRESHOLD) break
                    bestRejectedScore = max(bestRejectedScore, candidateScore)

                    val bitmap = downloadDecodedBitmap(candidate.url)
                    if (bitmap != null && bitmap.width >= MIN_PHOTO_EDGE && bitmap.height >= MIN_PHOTO_EDGE) {
                        usedUrls.add(candidate.url)
                        val fp = titleFingerprint(candidate.title)
                        if (fp.isNotBlank()) usedFingerprints.add(fp)
                        Log.d(
                            TAG,
                            "Matched scene '$keyword' via ${candidate.source} " +
                                "(score=$candidateScore, ${bitmap.width}x${bitmap.height})",
                        )
                        return bitmap
                    }
                }
            }
        }

        // Nothing in the pooled stock results was actually about the spoken subject. Falling back to
        // the scene's generated artwork / themed backdrop is deliberate: an unrelated photo reads as
        // a broken video, a clean backdrop does not.
        BideoDiagnostics.record(
            "VisualMatch",
            if (pooledCandidates.isEmpty()) "No media candidates found" else "No candidate passed the relevance floor",
            "keyword='$keyword' pooled=${pooledCandidates.size} bestScore=$bestRejectedScore " +
                "threshold=$STRONG_MATCH_SCORE_THRESHOLD queries=${searchQueries.size}",
        )
        return null
    }

    private suspend fun fetchAllProvidersInParallel(
        query: String,
        isPortrait: Boolean,
        queryTokens: List<String>,
        preferArtistic: Boolean,
    ): List<PhotoCandidate> = coroutineScope {
        val jobs = buildList {
            // Core high-relevance visual & photography engines (always queried in parallel)
            add(async(Dispatchers.IO) { providers.searchBingImagesHd(query, isPortrait) })
            add(async(Dispatchers.IO) { providers.searchDuckDuckGoImagesHd(query, isPortrait) })
            add(async(Dispatchers.IO) { providers.searchUnsplashPhotosHd(query, isPortrait) })
            add(async(Dispatchers.IO) {
                val strict = providers.searchOpenverseImages(query, if (isPortrait) "tall" else "wide")
                if (strict.size >= 3) strict else strict + providers.searchOpenverseImages(query, null)
            })
            add(async(Dispatchers.IO) { providers.searchFlickrPublicHd(query) })
            add(async(Dispatchers.IO) { providers.searchWikimediaCommonsHd(query) })
            add(async(Dispatchers.IO) { providers.searchWikipediaLeadHd(query) })

            // Specialized high-precision libraries auto-triggered by scene domain/style
            if (providers.shouldQueryNasa(queryTokens)) {
                add(async(Dispatchers.IO) { providers.searchNasaImagesHd(query) })
            }
            if (providers.shouldQueryArtInstitute(queryTokens, preferArtistic)) {
                add(async(Dispatchers.IO) { providers.searchArtInstituteHd(query) })
            }
        }
        jobs.awaitAll().flatten()
    }

    private fun downloadDecodedBitmap(imageUrl: String): Bitmap? {
        return runCatching {
            val req = Request.Builder()
                .url(imageUrl)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36",
                )
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val ctype = resp.header("Content-Type").orEmpty().lowercase()
                if (ctype.isNotBlank() && "image/" !in ctype && "octet-stream" !in ctype) {
                    return@runCatching null
                }
                val bytes = resp.body?.bytes() ?: return@runCatching null
                if (bytes.size < 6_000 || bytes.size > 12 * 1024 * 1024) return@runCatching null

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth < MIN_PHOTO_EDGE || bounds.outHeight < MIN_PHOTO_EDGE) {
                    return@runCatching null
                }

                var sampleSize = 1
                val maxDim = max(bounds.outWidth, bounds.outHeight)
                while (maxDim / sampleSize > MAX_BITMAP_EDGE) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            }
        }.getOrNull()
    }

    companion object {
        private val REJECTED_MEDIA_REGEX = Regex(
            pattern = """(?:\.svg\b|\.gif\b|\bdiagram\b|\bchart\b|\bgraph\b|\bmap of\b|\blocator\b|\bcoat of arms\b|\bflag of\b|\blogo\b|\bicon\b|\bsignature\b|\bmanuscript\b|\bnewspaper\b|\bscreenshot\b|\bscanned\b|\.pdf\b|\bwikiquote\b|\binfobox\b|\bpostage stamp\b|\bbook cover\b|\btombstone\b|\bwatermarked\b|\bvector\b|\bclipart\b|\bmeme\b)""",
            option = RegexOption.IGNORE_CASE,
        )

        private val BLOCKED_IMAGE_HOSTS = listOf(
            "shutterstock.com",
            "gettyimages.com",
            "istockphoto.com",
            "alamy.com",
            "dreamstime.com",
            "123rf.com",
            "depositphotos.com",
            "vecteezy.com",
            "bigstockphoto.com",
            "canstockphoto.com",
            "pond5.com",
            "agefotostock.com",
            "plus.unsplash.com",
            "ytimg.com",
            "twimg.com/profile_images",
            "lookaside.fbsbx.com",
            "lookaside.instagram.com",
        )

        private val STOP_WORDS = setOf(
            "the", "and", "with", "for", "from", "into", "over", "under", "that", "this",
            "shot", "view", "scene", "image", "photo", "style", "cinematic", "lighting",
            "dramatic", "background", "close", "wide", "medium", "very", "soft", "rich",
            "text", "watermark", "zero", "high", "quality", "ultra", "detailed",
            "glowing", "mysterious", "magical", "beautiful", "stunning", "epic", "vivid",
            "moody", "atmospheric", "serene", "colorful", "bright", "dark", "warm", "cold",
        )

        internal fun buildSceneArtworkPrompt(
            scene: EditableScene,
            sceneIndex: Int,
            totalScenes: Int,
            storyTitle: String,
            isPortrait: Boolean,
            style: VideoStyle,
            characterAnchor: String = "",
        ): String {
            val coreVisual = scene.visualPrompt.trim().ifBlank { scene.visualKeyword.trim() }
                .ifBlank { "atmospheric scenic view" }
            val framing = if (isPortrait) {
                "Vertical 9:16 portrait full-bleed frame. Place the main subject cleanly in the upper and center two-thirds, leaving natural uncluttered space near the lower edge."
            } else {
                "Widescreen 16:9 horizontal full-bleed cinematic frame with balanced rule-of-thirds composition."
            }
            return buildString {
                append("Create a single breathtaking, ultra-sharp visual frame for scene ")
                append(sceneIndex + 1).append(" of ").append(totalScenes).append(". ")
                if (storyTitle.isNotBlank()) {
                    append("Story context: ").append(storyTitle.trim()).append(". ")
                }
                if (characterAnchor.isNotBlank()) {
                    append("Character consistency (keep identical face, hair, outfit & colors across every scene): ")
                    append(characterAnchor.trim()).append(". ")
                }
                if (scene.narration.isNotBlank()) {
                    append("Spoken voiceover line for this exact beat: \"")
                    append(scene.narration.trim())
                    append("\" — visually depict the exact subject and moment spoken in these words. ")
                }
                append("Exact scene to depict: ").append(coreVisual).append(". ")
                if (scene.visualKeyword.isNotBlank() &&
                    !coreVisual.contains(scene.visualKeyword.trim(), ignoreCase = true)
                ) {
                    append("Key subject focus: ").append(scene.visualKeyword.trim()).append(". ")
                }
                append("Art direction: ").append(style.promptDirection).append(". ")
                append(framing).append(' ')
                append("Strictly NO text, NO words, NO letters, NO subtitles, NO watermarks, NO collage grids, and NO borders.")
            }
        }

        internal fun buildSearchQueries(
            keyword: String,
            fallbackKeyword: String = "",
            visualPrompt: String = "",
        ): List<String> {
            val cleanedKeyword = keyword.trim().replace(Regex("\\s+"), " ")
            val cleanedFallback = fallbackKeyword.trim().replace(Regex("\\s+"), " ")
            val keywordNouns = extractSearchTokens(cleanedKeyword).take(3).joinToString(" ")
            val promptNouns = extractSearchTokens(visualPrompt).take(3).joinToString(" ")
            return buildList {
                if (cleanedKeyword.isNotBlank()) add(cleanedKeyword)
                if (cleanedFallback.isNotBlank()) add(cleanedFallback)
                if (keywordNouns.isNotBlank()) add(keywordNouns)
                if (promptNouns.isNotBlank()) add(promptNouns)
                val corePair = extractSearchTokens("$cleanedFallback $cleanedKeyword").take(2).joinToString(" ")
                if (corePair.isNotBlank()) add(corePair)
            }.distinctBy { it.lowercase() }
        }

        internal fun extractSearchTokens(text: String): List<String> {
            return text.lowercase()
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .split(Regex("\\s+"))
                .filter { it.length >= 3 && it !in STOP_WORDS }
                .distinct()
        }

        internal fun titleFingerprint(title: String): String {
            val cleaned = title.lowercase().replace(Regex("[^a-z0-9]"), "")
            return if (cleaned.length >= 8) cleaned.take(28) else ""
        }

        internal fun isJunkMediaCandidate(candidate: PhotoCandidate): Boolean {
            val urlLower = candidate.url.lowercase()
            if (BLOCKED_IMAGE_HOSTS.any { it in urlLower }) return true
            val haystack = buildString {
                append(candidate.url).append(' ')
                append(candidate.title).append(' ')
                append(candidate.tags.joinToString(" "))
            }
            if (REJECTED_MEDIA_REGEX.containsMatchIn(haystack)) return true
            if (candidate.width in 1 until MIN_PHOTO_EDGE || candidate.height in 1 until MIN_PHOTO_EDGE) {
                return true
            }
            return false
        }

        private val GENERIC_BROAD_WORDS = setOf(
            "man", "woman", "boy", "girl", "person", "people", "human", "face", "hand", "eyes",
            "fire", "light", "city", "street", "world", "time", "life", "love", "fight", "battle",
            "power", "war", "king", "hero", "villain", "story", "video", "clip", "movie", "edit",
            "best", "new", "real", "action", "energy", "sky", "night", "day", "suit", "armor",
        )

        internal fun buildExactPhrases(keyword: String, fallbackKeyword: String): List<String> {
            val out = mutableListOf<String>()
            for (raw in listOf(keyword, fallbackKeyword)) {
                val cleaned = raw.lowercase()
                    .replace(Regex("[^a-z0-9\\s]"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                val words = cleaned.split(" ").filter { it.length >= 3 && it !in STOP_WORDS }
                if (words.size >= 2) {
                    out.add(cleaned)
                    for (i in 0 until words.size - 1) {
                        out.add("${words[i]} ${words[i + 1]}")
                    }
                }
            }
            return out.distinct().take(8)
        }

        internal fun rankPhotoCandidates(
            candidates: List<PhotoCandidate>,
            queryTokens: List<String>,
            wantPortrait: Boolean,
            usedUrls: Set<String>,
            contextTokens: List<String> = emptyList(),
            usedFingerprints: Set<String> = emptySet(),
            exactPhrases: List<String> = emptyList(),
        ): List<PhotoCandidate> {
            return candidates
                .asSequence()
                .filter { it.url.startsWith("https://") }
                .filterNot { it.url in usedUrls }
                .filterNot { candidate ->
                    val fp = titleFingerprint(candidate.title)
                    fp.isNotBlank() && fp in usedFingerprints
                }
                .filterNot { isJunkMediaCandidate(it) }
                .filter { candidate ->
                    passesSubjectRelevanceGate(
                        title = candidate.title,
                        tags = candidate.tags,
                        url = candidate.url,
                        queryTokens = queryTokens,
                        exactPhrases = exactPhrases,
                    )
                }
                .distinctBy { it.url }
                .sortedByDescending { candidate ->
                    scorePhotoCandidate(candidate, queryTokens, contextTokens, wantPortrait, exactPhrases)
                }
                .toList()
        }

        internal fun scorePhotoCandidate(
            candidate: PhotoCandidate,
            queryTokens: List<String>,
            contextTokens: List<String> = emptyList(),
            wantPortrait: Boolean,
            exactPhrases: List<String> = emptyList(),
        ): Int {
            // Orientation, resolution and source quality are only worth anything once the candidate is
            // actually about the spoken subject; otherwise an unrelated 4K photo outscored the topic.
            if (!passesSubjectRelevanceGate(
                    title = candidate.title,
                    tags = candidate.tags,
                    url = candidate.url,
                    queryTokens = queryTokens,
                    exactPhrases = exactPhrases,
                )
            ) {
                return OFF_TOPIC_MEDIA_SCORE
            }

            var score = 0
            val titleLower = candidate.title.lowercase()
            val tagsLower = candidate.tags.joinToString(" ").lowercase()
            val urlSlugLower = candidate.url.lowercase().replace(Regex("[^a-z0-9]"), " ")
            val normalizedMeta = "$titleLower $tagsLower $urlSlugLower".replace(Regex("\\s+"), " ")
            val meta = "$titleLower $tagsLower"

            // 0. Exact multi-word entity/phrase bonus (e.g. "iron man", "doctor doom")
            if (exactPhrases.any { it in normalizedMeta }) {
                score += 50
            }

            // 1. Primary spoken-noun coverage (highest weight so visuals literally match the words)
            var matchedPrimary = 0
            for (token in queryTokens) {
                when {
                    token in titleLower -> {
                        score += 36
                        matchedPrimary++
                    }
                    token in tagsLower -> {
                        score += 24
                        matchedPrimary++
                    }
                    token in urlSlugLower -> {
                        score += 14
                        matchedPrimary++
                    }
                }
            }
            if (queryTokens.isNotEmpty()) {
                val coverage = matchedPrimary.toFloat() / queryTokens.size.toFloat()
                when {
                    coverage >= 0.70f -> score += 35
                    coverage >= 0.45f -> score += 16
                    matchedPrimary == 0 -> score -= 45
                }
            }

            // 2. Secondary prompt context bonus
            var contextHits = 0
            for (token in contextTokens) {
                if (token in meta) {
                    score += 10
                    contextHits++
                    if (contextHits >= 3) break
                }
            }

            // 3. Orientation & aspect ratio fit (avoids jarring heavy cropping)
            if (candidate.width > 0 && candidate.height > 0) {
                val isCandidatePortrait = candidate.height >= candidate.width
                val ratio = candidate.width.toFloat() / candidate.height.toFloat()
                score += if (isCandidatePortrait == wantPortrait) 35 else -28
                if (ratio > 2.4f || ratio < 0.42f) {
                    score -= 42
                }
                // 4. Resolution clarity score
                val shortEdge = min(candidate.width, candidate.height)
                val longEdge = max(candidate.width, candidate.height)
                when {
                    shortEdge >= 900 -> score += 24
                    shortEdge >= 720 -> score += 18
                    shortEdge >= 540 -> score += 8
                }
                if (longEdge >= 1200) score += 8
            }

            // 5. Source quality & photographic clarity ranking
            score += when (candidate.source) {
                "unsplash", "nasa" -> 16
                "bing" -> 15
                "duckduckgo" -> 14
                "openverse", "flickr", "artic" -> 10
                "wikipedia" -> 6
                "wikimedia" -> 4
                else -> 0
            }
            if ("photo" in meta || "photography" in meta) score += 5

            return score
        }

        /**
         * Strict subject-relevance gate: prevents generic stock B-roll (e.g., a random "man" or
         * clothes "iron" clip) from hijacking specific character/topic scenes like "Iron Man vs Doom".
         */
        internal fun passesVideoRelevanceGate(
            candidate: VideoClipCandidate,
            queryTokens: List<String>,
            exactPhrases: List<String> = emptyList(),
        ): Boolean = passesSubjectRelevanceGate(
            title = candidate.title,
            tags = candidate.tags,
            url = candidate.url,
            queryTokens = queryTokens,
            exactPhrases = exactPhrases,
        )

        /**
         * Shared subject-relevance gate used by both photos and video clips. An unrelated HD clip
         * used to outscore the actual topic of a scene, so anything that does not name the spoken
         * subject (or an exact entity phrase) is dropped before any scoring happens.
         */
        internal fun passesSubjectRelevanceGate(
            title: String,
            tags: List<String>,
            url: String,
            queryTokens: List<String>,
            exactPhrases: List<String> = emptyList(),
        ): Boolean {
            if (queryTokens.isEmpty()) return false
            val titleLower = title.lowercase()
            val tagsLower = tags.joinToString(" ").lowercase()
            val urlSlugLower = url.lowercase().replace(Regex("[^a-z0-9]"), " ")
            val normalizedAll = "$titleLower $tagsLower $urlSlugLower".replace(Regex("\\s+"), " ")

            // Exact multi-word subject phrase match (e.g. "iron man", "doctor doom") immediately passes
            if (exactPhrases.any { it in normalizedAll }) return true

            val matchedTokens = queryTokens.filter { tok ->
                Regex("""\b${Regex.escape(tok)}\b""").containsMatchIn(normalizedAll)
            }
            if (matchedTokens.isEmpty()) return false

            val specificQueryTokens = queryTokens.filterNot { it in GENERIC_BROAD_WORDS }
            val matchedSpecific = matchedTokens.filterNot { it in GENERIC_BROAD_WORDS }

            // If query names specific subjects/entities (like "iron", "doom", "doctor", "marvel", "naruto"),
            // never accept a clip that only matched generic words (like "man", "fight", "fire")!
            if (specificQueryTokens.isNotEmpty() && matchedSpecific.isEmpty()) {
                return false
            }

            return when {
                queryTokens.size == 1 -> matchedTokens.size == 1
                specificQueryTokens.size >= 2 -> matchedTokens.size >= 2 && matchedSpecific.size >= 1
                else -> matchedTokens.size >= 2 || (matchedTokens.size.toFloat() / queryTokens.size.toFloat()) >= 0.65f
            }
        }

        internal fun rankVideoCandidates(
            candidates: List<VideoClipCandidate>,
            queryTokens: List<String>,
            contextTokens: List<String> = emptyList(),
            wantPortrait: Boolean,
            usedUrls: Set<String>,
            usedFingerprints: Set<String> = emptySet(),
            exactPhrases: List<String> = emptyList(),
        ): List<VideoClipCandidate> {
            return candidates
                .asSequence()
                .filter { it.url.startsWith("https://") }
                .filterNot { it.url in usedUrls }
                .filterNot { candidate ->
                    val fp = titleFingerprint(candidate.title)
                    fp.isNotBlank() && fp in usedFingerprints
                }
                .filterNot { candidate ->
                    val urlLower = candidate.url.lowercase()
                    BLOCKED_IMAGE_HOSTS.any { it in urlLower } ||
                        REJECTED_MEDIA_REGEX.containsMatchIn("${candidate.title} ${candidate.tags.joinToString(" ")}")
                }
                .filter { candidate ->
                    passesVideoRelevanceGate(candidate, queryTokens, exactPhrases)
                }
                .distinctBy { it.url }
                .sortedByDescending { candidate ->
                    scoreVideoCandidate(candidate, queryTokens, contextTokens, wantPortrait, exactPhrases)
                }
                .toList()
        }

        internal fun scoreVideoCandidate(
            candidate: VideoClipCandidate,
            queryTokens: List<String>,
            contextTokens: List<String> = emptyList(),
            wantPortrait: Boolean,
            exactPhrases: List<String> = emptyList(),
        ): Int {
            if (!passesVideoRelevanceGate(candidate, queryTokens, exactPhrases)) {
                return -100
            }

            var score = 0
            val titleLower = candidate.title.lowercase()
            val tagsLower = candidate.tags.joinToString(" ").lowercase()
            val urlSlugLower = candidate.url.lowercase().replace(Regex("[^a-z0-9]"), " ")
            val normalizedAll = "$titleLower $tagsLower $urlSlugLower".replace(Regex("\\s+"), " ")
            val meta = "$titleLower $tagsLower $urlSlugLower"

            if (exactPhrases.any { it in normalizedAll }) {
                score += 55
            }

            var matchedPrimary = 0
            for (token in queryTokens) {
                val wordRx = Regex("""\b${Regex.escape(token)}\b""")
                when {
                    wordRx.containsMatchIn(titleLower) -> {
                        score += if (token in GENERIC_BROAD_WORDS) 16 else 36
                        matchedPrimary++
                    }
                    wordRx.containsMatchIn(tagsLower) -> {
                        score += if (token in GENERIC_BROAD_WORDS) 12 else 26
                        matchedPrimary++
                    }
                    wordRx.containsMatchIn(urlSlugLower) -> {
                        score += if (token in GENERIC_BROAD_WORDS) 8 else 20
                        matchedPrimary++
                    }
                }
            }
            if (queryTokens.isNotEmpty()) {
                val coverage = matchedPrimary.toFloat() / queryTokens.size.toFloat()
                when {
                    coverage >= 0.70f -> score += 32
                    coverage >= 0.45f -> score += 16
                    matchedPrimary == 0 -> score -= 60
                }
            }

            var contextHits = 0
            for (token in contextTokens) {
                if (token in meta) {
                    score += 8
                    contextHits++
                    if (contextHits >= 3) break
                }
            }

            // Quality & orientation tie-breakers (kept modest so relevance always dominates)
            if (candidate.width > 0 && candidate.height > 0) {
                val isCandidatePortrait = candidate.height >= candidate.width
                if (isCandidatePortrait == wantPortrait) score += 14
                if (max(candidate.width, candidate.height) >= 720) score += 10
            }
            if (candidate.durationSec >= 2.5f) score += 6
            if (candidate.estimatedBytes in 1L..5_500_000L) score += 5

            score += when (candidate.source) {
                "yarn", "sakugabooru" -> 20
                "playphrase", "reddit_video" -> 18
                "bing_video" -> 16
                "tenor_mp4", "giphy_mp4" -> 15
                "pexels_video", "mixkit", "coverr" -> 14
                "nasa_video" -> 14
                "wikimedia_video" -> 10
                "archive_video" -> 8
                else -> 4
            }
            return score
        }

        private val POP_CULTURE_ROUTING_KEYWORDS = setOf(
            "iron", "doom", "marvel", "avengers", "spiderman", "spider", "batman", "superman",
            "thor", "hulk", "thanos", "deadpool", "joker", "wolverine", "loki", "venom",
            "superhero", "superheroes", "mcu", "stark", "tony", "doraemon", "shinchan", "nobita",
            "ben10", "pokemon", "pikachu", "naruto", "sasuke", "goku", "vegeta", "gojo", "sukuna",
            "luffy", "anime", "manga", "cartoon", "cartoons", "pixar", "disney", "chhota", "bheem",
            "motu", "patlu", "oggy", "spongebob", "mickey", "starwars", "vader", "jedi",
            "lightsaber", "harry", "potter", "hogwarts", "minecraft", "gta", "fortnite", "valorant",
            "pubg", "bgmi", "godzilla", "kong", "transformers", "optimus", "bumblebee", "demon",
            "slayer", "tanjiro", "jujutsu", "kaisen", "dbz", "dragonball", "onepiece", "bleach",
            "attack", "titan", "levi", "eren", "movie", "trailer", "villain", "repulsor",
            "kamehameha", "amv", "gameplay", "esports", "shinobi", "mecha",
        )

        private val ANIME_ROUTING_KEYWORDS = setOf(
            "anime", "manga", "naruto", "sasuke", "goku", "vegeta", "gojo", "sukuna", "luffy",
            "onepiece", "dragonball", "dbz", "demon", "slayer", "tanjiro", "jujutsu", "kaisen",
            "bleach", "titan", "levi", "eren", "sakuga", "amv", "shonen", "shinobi", "mecha",
            "kamehameha", "pikachu", "pokemon", "doraemon", "shinchan",
        )

        private val IMAGINARY_CROSSOVER_REGEX = Regex(
            """\b(?:vs\.?|versus|fighting|battles?|clash(?:es|ing)?|crossover)\b""",
            RegexOption.IGNORE_CASE,
        )

        internal fun classifySceneTier(
            visualKeyword: String,
            fallbackKeyword: String = "",
            visualPrompt: String = "",
        ): SceneRoutingTier {
            val combined = "$visualKeyword $fallbackKeyword $visualPrompt"
            val tokens = extractSearchTokens(combined)
            return when {
                tokens.any { it in POP_CULTURE_ROUTING_KEYWORDS } -> SceneRoutingTier.POP_CULTURE
                IMAGINARY_CROSSOVER_REGEX.containsMatchIn(combined) -> SceneRoutingTier.IMAGINARY
                else -> SceneRoutingTier.REAL_WORLD
            }
        }
    }
}

internal enum class SceneRoutingTier {
    POP_CULTURE,
    REAL_WORLD,
    IMAGINARY,
}
