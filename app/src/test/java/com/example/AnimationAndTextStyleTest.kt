package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import com.example.ai.AnimatedCaptionEngine
import com.example.ai.MultiSourceMediaProviders
import com.example.ai.MultiSourceVideoProviders
import com.example.ai.PhotoCandidate
import com.example.ai.SceneMediaFetcher
import com.example.ai.StudioAudioMixer
import com.example.ai.SynthesizedAudioClip
import com.example.ai.VideoClipCandidate
import com.example.data.BackgroundMusicMood
import com.example.data.CaptionStyle
import com.example.data.EditableScene
import com.example.data.SceneAnimation
import com.example.data.TextFontStyle
import com.example.data.VideoStyle
import com.example.data.VoicePersona
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AnimationAndTextStyleTest {
    // Language codes the bundled Supertonic 3 checkpoint accepts (from its model vocabulary).
    private val SUPERTONIC_SUPPORTED_LANGS = setOf(
        "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi",
        "hr", "hu", "id", "it", "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv",
        "tr", "uk", "vi", "na",
    )


    @Test
    fun sceneAnimationAndTextFontStyle_roundTripApiValues() {
        SceneAnimation.entries.forEach { anim ->
            assertEquals(anim, SceneAnimation.fromApi(anim.apiValue))
        }
        TextFontStyle.entries.forEach { font ->
            assertEquals(font, TextFontStyle.fromApi(font.apiValue))
        }
        CaptionStyle.entries.forEach { cap ->
            assertEquals(cap, CaptionStyle.fromApi(cap.apiValue))
        }
        VoicePersona.entries.forEach { persona ->
            assertEquals(persona, VoicePersona.fromApi(persona.apiValue))
            assertTrue(persona.displayName("Hindi").isNotBlank())
            assertEquals(persona.displayName("Hindi"), persona.displayName("Hinglish"))
            assertTrue(persona.displayName("English").isNotBlank())
            assertTrue(persona.previewLine("Hindi").isNotBlank())
            assertTrue(persona.previewLine("Hinglish").isNotBlank())
            assertTrue(persona.previewLine("English").isNotBlank())
        }
        BackgroundMusicMood.entries.forEach { mood ->
            assertEquals(mood, BackgroundMusicMood.fromApi(mood.apiValue))
        }
    }

    @Test
    fun studioAudioMixer_resamplesMastersAndMixesAmbientMusicCleanly() {
        val sampleRate = 16_000
        val sampleCount = sampleRate // 1 second test tone
        val rawPcm = ByteArray(sampleCount * 2)
        val buf = ByteBuffer.wrap(rawPcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            val v = (sin(2.0 * PI * 220.0 * i / sampleRate) * 6000.0).toInt().toShort()
            buf.putShort(i * 2, v)
        }

        val resampled = StudioAudioMixer.resampleToMono16Bit(rawPcm, sampleRate, 1, StudioAudioMixer.MASTER_SAMPLE_RATE)
        assertEquals(StudioAudioMixer.MASTER_SAMPLE_RATE * 2, resampled.size)

        val mastered = StudioAudioMixer.masterVoicePcm(resampled, StudioAudioMixer.MASTER_SAMPLE_RATE)
        assertEquals(resampled.size, mastered.size)

        val clip = SynthesizedAudioClip(
            pcmBytes = mastered,
            sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
            channelCount = 1,
            durationMs = 2_000L,
        )
        val assembled = StudioAudioMixer.assembleSceneVoiceTrack(listOf(clip), StudioAudioMixer.MASTER_SAMPLE_RATE)
        assertEquals(StudioAudioMixer.MASTER_SAMPLE_RATE * 2 * 2, assembled.size)

        for (mood in BackgroundMusicMood.entries) {
            val mixed = StudioAudioMixer.mixWithAmbientMusic(assembled, mood, StudioAudioMixer.MASTER_SAMPLE_RATE)
            assertEquals(assembled.size, mixed.size)
        }
    }

    @Test
    fun animatedCaptionEngine_rendersAllCaptionAndFontStylesWithoutCrashing() {
        val bitmap = Bitmap.createBitmap(480, 848, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        try {
            val sampleText = "जादुई कहानी शुरू होती है और सब देखते रह जाते हैं"
            for (captionStyle in CaptionStyle.entries) {
                val timeline = AnimatedCaptionEngine.buildSceneTimeline(sampleText, captionStyle)
                if (captionStyle != CaptionStyle.OFF) {
                    assertTrue("Timeline must not be empty for $captionStyle", timeline.isNotEmpty())
                }
                for (fontStyle in TextFontStyle.entries) {
                    AnimatedCaptionEngine.drawAnimatedCaption(
                        canvas = canvas,
                        width = 480,
                        height = 848,
                        timeline = timeline,
                        sceneProgress = 0.45f,
                        sceneDurationSec = 4.0f,
                        captionStyle = captionStyle,
                        textFontStyle = fontStyle,
                    )
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun sceneMediaFetcher_buildsExactArtPromptsAndRanksCleanMatchedPhotos() {
        val scene = EditableScene(
            narration = "रात के तीन बजे एक रहस्यमयी नीला दरवाजा खुला।",
            visualKeyword = "glowing blue door dark hallway",
            visualPrompt = "A curious young traveler standing before a glowing sapphire wooden door in a misty midnight corridor",
        )
        val artPrompt = SceneMediaFetcher.buildSceneArtworkPrompt(
            scene = scene,
            sceneIndex = 0,
            totalScenes = 5,
            storyTitle = "Midnight Door",
            isPortrait = true,
            style = VideoStyle.CINEMATIC,
        )
        assertTrue(artPrompt.contains("glowing sapphire wooden door"))
        assertTrue(artPrompt.contains("Vertical 9:16"))
        assertTrue(artPrompt.contains("NO text"))

        val candidates = listOf(
            PhotoCandidate(
                url = "https://example.com/door_diagram.svg.png",
                title = "Diagram of blue door hallway",
                tags = listOf("blue", "door", "diagram"),
                width = 1200,
                height = 1600,
                source = "wikimedia",
            ),
            PhotoCandidate(
                url = "https://example.com/tiny_thumb.jpg",
                title = "Blue door in dark hallway",
                tags = listOf("door", "blue", "hallway"),
                width = 250,
                height = 350,
                source = "openverse",
            ),
            PhotoCandidate(
                url = "https://example.com/landscape_door.jpg",
                title = "Blue door in dark hallway",
                tags = listOf("blue", "door", "hallway"),
                width = 1600,
                height = 900,
                source = "openverse",
            ),
            PhotoCandidate(
                url = "https://example.com/portrait_door_hd.jpg",
                title = "Glowing blue door in dark hallway at night",
                tags = listOf("glowing", "blue", "door", "hallway", "photography"),
                width = 1080,
                height = 1920,
                source = "openverse",
            ),
            PhotoCandidate(
                url = "https://example.com/already_used.jpg",
                title = "Glowing blue door in dark hallway",
                tags = listOf("glowing", "blue", "door", "hallway"),
                width = 1080,
                height = 1920,
                source = "openverse",
            ),
        )

        val tokens = SceneMediaFetcher.extractSearchTokens("glowing blue door dark hallway")
        val ranked = SceneMediaFetcher.rankPhotoCandidates(
            candidates = candidates,
            queryTokens = tokens,
            wantPortrait = true,
            usedUrls = setOf("https://example.com/already_used.jpg"),
        )

        // SVG diagram, tiny thumbnail, and already-used URL must all be filtered out
        assertEquals(2, ranked.size)
        assertFalse(ranked.any { it.url.contains("diagram") })
        assertFalse(ranked.any { it.url.contains("tiny_thumb") })
        assertFalse(ranked.any { it.url.contains("already_used") })
        // Portrait HD keyword-matched photo must rank #1 over landscape photo
        assertEquals("https://example.com/portrait_door_hd.jpg", ranked.first().url)
        assertTrue(artPrompt.contains("रात के तीन बजे"))

        val queries = SceneMediaFetcher.buildSearchQueries(
            keyword = "glowing antique wall clock dark room",
            fallbackKeyword = "wall clock",
            visualPrompt = "Close-up dramatic glowing antique wall clock in a dark shadowy room",
        )
        assertTrue(queries.contains("wall clock"))
        assertTrue(queries.any { it.contains("antique") && !it.contains("glowing") })
    }

    @Test
    fun audioAlignedCaptions_lockWordsOntoSpokenWaveformBurstAndExactFrameDuration() {
        val sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE
        val sceneSec = 2.0f
        val totalSamples = (sampleRate * sceneSec).toInt()
        val pcm = ByteArray(totalSamples * 2)
        val buf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)

        // Put silence at 0.0s..0.4s, active voice burst at 0.4s..1.4s, and trailing silence at 1.4s..2.0s
        val speechStartSample = (sampleRate * 0.4f).toInt()
        val speechEndSample = (sampleRate * 1.4f).toInt()
        for (i in speechStartSample until speechEndSample) {
            val v = (sin(2.0 * PI * 260.0 * i / sampleRate) * 14000.0).toInt().toShort()
            buf.putShort(i * 2, v)
        }

        val timeline = AnimatedCaptionEngine.buildAudioAlignedTimeline(
            narration = "रात के तीन बजे घड़ी रुक गई",
            captionStyle = CaptionStyle.POP,
            pcmBytes = pcm,
            sampleRate = sampleRate,
            channelCount = 1,
            sceneDurationSec = sceneSec,
        )
        val allWords = timeline.flatMap { it.words }
        assertEquals(7, allWords.size)

        // First word after onset should sit in the spoken region (>0.15f), not smeared across trailing silence
        val middleWord = allWords[3]
        assertTrue(
            "Middle spoken word should land inside active voice window (0.20..0.72), was ${middleWord.startFrac}",
            middleWord.startFrac in 0.20f..0.72f,
        )
        assertTrue(
            "Words must be strictly ordered along speech envelope",
            allWords.zipWithNext().all { (a, b) -> a.startFrac <= b.startFrac && a.endFrac <= b.endFrac + 0.01f },
        )

        // Exact frame-locked audio assembly must produce exact target byte count (0ms drift)
        val clip = SynthesizedAudioClip(
            pcmBytes = pcm,
            sampleRate = sampleRate,
            channelCount = 1,
            durationMs = 1_500L,
        )
        val exactAssembled = StudioAudioMixer.assembleSceneVoiceTrackExact(
            clips = listOf(clip, clip),
            exactSceneDurationsMs = listOf(1_500L, 1_250L),
            targetSampleRate = sampleRate,
        )
        val expectedBytes = (((1_500L * sampleRate) / 1000L) + ((1_250L * sampleRate) / 1000L)).toInt() * 2
        assertEquals(expectedBytes, exactAssembled.size)
    }

    @Test
    fun multiSourceMediaProviders_parsesBingAndRanksCleanHighCoverageVisuals() {
        val sampleBingHtml = """
            <div class="imgpt">
              <a class="iusc" m="{&quot;murl&quot;:&quot;https://images.unsplash.com/photo-1234?w=1200&quot;,&quot;t&quot;:&quot;Golden temple reflection sunset water&quot;,&quot;w&quot;:1080,&quot;h&quot;:1620}"></a>
              <a class="iusc" m="{&quot;murl&quot;:&quot;https://i.ytimg.com/vi/abc123/maxresdefault.jpg&quot;,&quot;t&quot;:&quot;Golden temple clickbait thumbnail&quot;,&quot;w&quot;:1280,&quot;h&quot;:720}"></a>
            </div>
        """.trimIndent()

        val parsed = MultiSourceMediaProviders.parseBingAsyncHtml(sampleBingHtml)
        assertEquals(2, parsed.size)
        assertEquals("https://images.unsplash.com/photo-1234?w=1200", parsed[0].url)
        assertEquals("Golden temple reflection sunset water", parsed[0].title)
        assertEquals(1080, parsed[0].width)
        assertEquals(1620, parsed[0].height)
        assertEquals("bing", parsed[0].source)

        val candidates = listOf(
            // Must be blocked: watermarked stock host
            PhotoCandidate(
                url = "https://image.shutterstock.com/z/golden-temple-sunset-999.jpg",
                title = "Golden temple reflection sunset water",
                tags = listOf("golden", "temple", "sunset", "water"),
                width = 1080,
                height = 1620,
                source = "bing",
            ),
            // Must be blocked: YouTube thumbnail host
            PhotoCandidate(
                url = "https://i.ytimg.com/vi/abc123/maxresdefault.jpg",
                title = "Golden temple reflection sunset water",
                tags = listOf("golden", "temple", "sunset"),
                width = 1080,
                height = 1620,
                source = "bing",
            ),
            // Must be blocked: Unsplash Plus paid/watermarked host
            PhotoCandidate(
                url = "https://plus.unsplash.com/premium_photo-123456.jpg",
                title = "Golden temple reflection sunset water",
                tags = listOf("golden", "temple", "sunset"),
                width = 1080,
                height = 1620,
                source = "unsplash",
            ),
            // Must be skipped via cross-scene title fingerprint deduplication
            PhotoCandidate(
                url = "https://mirror.example.org/duplicate-temple.jpg",
                title = "Ancient marble palace courtyard night",
                tags = listOf("golden", "temple", "sunset"),
                width = 1080,
                height = 1620,
                source = "flickr",
            ),
            // Partial match (1 of 4 spoken nouns)
            PhotoCandidate(
                url = "https://images.example.org/sunset-only.jpg",
                title = "Orange sunset over desert road",
                tags = listOf("sunset"),
                width = 1080,
                height = 1920,
                source = "duckduckgo",
            ),
            // Strong multi-noun match (4 of 4 spoken nouns + portrait HD)
            PhotoCandidate(
                url = "https://images.unsplash.com/photo-golden-temple-sunset.jpg",
                title = "Golden temple reflection in calm sunset water",
                tags = listOf("golden", "temple", "sunset", "water"),
                width = 1080,
                height = 1620,
                source = "unsplash",
            ),
        )

        val queryTokens = SceneMediaFetcher.extractSearchTokens("golden temple sunset water")
        val usedFp = setOf(SceneMediaFetcher.titleFingerprint("Ancient marble palace courtyard night"))
        val ranked = SceneMediaFetcher.rankPhotoCandidates(
            candidates = candidates,
            queryTokens = queryTokens,
            wantPortrait = true,
            usedUrls = emptySet(),
            usedFingerprints = usedFp,
        )

        // Only the photo that actually names the spoken subject survives: blocked hosts, the
        // cross-scene duplicate and the 1-of-4 partial match are all rejected by the gate.
        assertEquals(listOf("https://images.unsplash.com/photo-golden-temple-sunset.jpg"), ranked.map { it.url })
        assertFalse(ranked.any { "shutterstock" in it.url || "ytimg" in it.url || "plus.unsplash" in it.url })
        assertFalse(ranked.any { "duplicate-temple" in it.url })
        assertFalse(ranked.any { "sunset-only" in it.url })
    }

    @Test
    fun sceneMediaFetcher_offTopicHdPhotosLoseToRelevanceGate() {
        val tokens = SceneMediaFetcher.extractSearchTokens("golden temple sunset water")
        val exact = SceneMediaFetcher.buildExactPhrases("golden temple sunset", "golden temple")

        // 1. A portrait, 4K, Unsplash photo that never mentions the subject is still off-topic.
        val unrelated = PhotoCandidate(
            url = "https://images.unsplash.com/photo-generic-city.jpg",
            title = "Busy city street with crowds at rush hour",
            tags = listOf("city", "street", "crowd", "traffic"),
            width = 2160,
            height = 3840,
            source = "unsplash",
        )
        assertFalse(SceneMediaFetcher.passesSubjectRelevanceGate(unrelated.title, unrelated.tags, unrelated.url, tokens, exact))
        assertEquals(-100, SceneMediaFetcher.scorePhotoCandidate(unrelated, tokens, emptyList(), true, exact))

        // 2. Generic-word-only hits must not hijack a specific subject ("iron man" vs a gym clip).
        val specificTokens = SceneMediaFetcher.extractSearchTokens("iron man doom armor")
        val generic = PhotoCandidate(
            url = "https://images.example.org/steel-press.jpg",
            title = "Steel press machine in an iron works factory",
            tags = listOf("iron", "steel", "machine"),
            width = 1080,
            height = 1620,
            source = "bing",
        )
        val genericPhrases = SceneMediaFetcher.buildExactPhrases("iron man doom armor", "iron man")
        assertFalse(
            "Matching only the generic word 'iron' must not pass the 'iron man' gate",
            SceneMediaFetcher.passesSubjectRelevanceGate(generic.title, generic.tags, generic.url, specificTokens, genericPhrases),
        )

        // 3. The exact entity phrase passes immediately, and a real multi-noun match passes too.
        val onTopic = PhotoCandidate(
            url = "https://images.example.org/iron-man-vs-doctor-doom.jpg",
            title = "Iron Man versus Doctor Doom poster art",
            tags = listOf("iron man", "doctor doom", "marvel"),
            width = 1080,
            height = 1620,
            source = "bing",
        )
        assertTrue(SceneMediaFetcher.passesSubjectRelevanceGate(onTopic.title, onTopic.tags, onTopic.url, specificTokens, genericPhrases))
        assertTrue(
            SceneMediaFetcher.scorePhotoCandidate(onTopic, specificTokens, emptyList(), true, genericPhrases) >= 48,
        )

        // 4. No spoken nouns at all means no photo can be justified as relevant.
        assertFalse(SceneMediaFetcher.passesSubjectRelevanceGate(onTopic.title, onTopic.tags, onTopic.url, emptyList(), exact))
    }

    @Test
    fun multiSourceVideoProviders_parsesClipsAndRanksBestWordMatchedVideo() {
        val mixkitHtml = """
            <div class="item-grid-card">
              <video aria-label="Ocean waves crashing at golden sunset">
                <source src="https://assets.mixkit.co/videos/4210/4210-360.mp4" type="video/mp4">
              </video>
            </div>
            </div>
        """.trimIndent()
        val mixkitParsed = MultiSourceVideoProviders.parseMixkitHtml(mixkitHtml, fallbackTopic = "ocean sunset")
        assertEquals(1, mixkitParsed.size)
        assertEquals("https://assets.mixkit.co/videos/4210/4210-720.mp4", mixkitParsed[0].url)
        assertEquals("https://assets.mixkit.co/videos/4210/4210-360.mp4", mixkitParsed[0].fallbackUrl)
        assertEquals("mixkit", mixkitParsed[0].source)

        val wikimediaJson = """
            {
              "query": {
                "pages": {
                  "101": {
                    "title": "File:Ocean_waves_sunset_beach.webm",
                    "videoinfo": [
                      {
                        "duration": 9.5,
                        "derivatives": [
                          {
                            "type": "480p.vp9.webm",
                            "src": "https://upload.wikimedia.org/wikipedia/commons/transcoded/a/ab/Ocean_waves_sunset_beach.webm/Ocean_waves_sunset_beach.webm.480p.vp9.webm",
                            "width": 854,
                            "height": 480
                          }
                        ]
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val wikiParsed = MultiSourceVideoProviders.parseWikimediaVideoJson(wikimediaJson)
        assertEquals(1, wikiParsed.size)
        assertEquals("wikimedia_video", wikiParsed[0].source)
        assertEquals("webm", wikiParsed[0].extension)
        assertTrue(wikiParsed[0].title.contains("Ocean waves sunset beach"))

        val offTopicClip = VideoClipCandidate(
            url = "https://cdn.coverr.co/videos/office-typing/720p.mp4",
            title = "Person typing on laptop in office",
            tags = listOf("office", "laptop", "typing"),
            width = 1280,
            height = 720,
            durationSec = 7f,
            estimatedBytes = 2_000_000L,
            source = "coverr",
        )
        val matchedClip = mixkitParsed[0]

        val queryTokens = SceneMediaFetcher.extractSearchTokens("ocean waves sunset")
        val ranked = SceneMediaFetcher.rankVideoCandidates(
            candidates = listOf(offTopicClip, matchedClip, wikiParsed[0]),
            queryTokens = queryTokens,
            wantPortrait = true,
            usedUrls = emptySet(),
        )
        // Off-topic office typing clip must be rejected by strict subject relevance gate
        assertEquals(2, ranked.size)
        assertFalse(ranked.any { it.url == offTopicClip.url })
        assertEquals(matchedClip.url, ranked.first().url)
        assertTrue(
            SceneMediaFetcher.scoreVideoCandidate(matchedClip, queryTokens, emptyList(), true) >
                SceneMediaFetcher.scoreVideoCandidate(offTopicClip, queryTokens, emptyList(), true) + 60
        )
    }

    @Test
    fun universalVideoProviders_ironManVsDoomRejectsGenericStockAndRanksMatchedClips() {
        // 1. Reddit v.redd.it silent DASH MP4 parser (must skip NSFW over_18=true posts)
        val redditJson = """
            {
              "data": {
                "children": [
                  {
                    "data": {
                      "title": "NSFW Iron Man Doctor Doom clip",
                      "subreddit": "marvelstudios",
                      "over_18": true,
                      "is_video": true,
                      "secure_media": {
                        "reddit_video": {
                          "fallback_url": "https://v.redd.it/nsfw123/DASH_720.mp4",
                          "width": 720,
                          "height": 1280,
                          "duration": 10
                        }
                      }
                    }
                  },
                  {
                    "data": {
                      "title": "Iron Man vs Doctor Doom epic cinematic battle edit",
                      "subreddit": "marvelstudios",
                      "over_18": false,
                      "is_video": true,
                      "secure_media": {
                        "reddit_video": {
                          "fallback_url": "https://v.redd.it/ironman99/DASH_1080.mp4?source=fallback",
                          "width": 720,
                          "height": 1280,
                          "duration": 12
                        }
                      }
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val redditParsed = MultiSourceVideoProviders.parseRedditSearchJson(redditJson)
        assertEquals(1, redditParsed.size)
        assertEquals("reddit_video", redditParsed[0].source)
        assertTrue(redditParsed[0].url.contains("DASH_720.mp4"))
        assertTrue(redditParsed[0].fallbackUrl?.contains("DASH_480.mp4") == true)

        // 2. Tenor HD MP4 parser
        val tenorHtml = """
            <div class="Gif">
              <video src="https://media.tenor.com/AbCdEfAAAPo/iron-man-repulsor-blast.mp4"></video>
              <video src="https://media.tenor.com/TinyAAAP0/iron-man-tiny.mp4"></video>
            </div>
        """.trimIndent()
        val tenorParsed = MultiSourceVideoProviders.parseTenorSearchHtml(tenorHtml, fallbackTopic = "iron man")
        assertEquals(1, tenorParsed.size)
        assertEquals("tenor_mp4", tenorParsed[0].source)
        assertTrue(tenorParsed[0].title.contains("iron man repulsor blast", ignoreCase = true))

        // 3. Giphy HD MP4 parser
        val giphyHtml = """
            <img alt="Doctor Doom green magic armor Marvel" src="https://media2.giphy.com/media/AbCdEfGh1234/giphy.gif" />
        """.trimIndent()
        val giphyParsed = MultiSourceVideoProviders.parseGiphySearchHtml(giphyHtml, fallbackTopic = "doctor doom")
        assertEquals(1, giphyParsed.size)
        assertEquals("giphy_mp4", giphyParsed[0].source)
        assertEquals("https://media.giphy.com/media/AbCdEfGh1234/giphy.mp4", giphyParsed[0].url)

        // 4. Bing Video Smart Motion Preview parser
        val bingHtml = """
            <div vrhm="{&quot;vt&quot;:&quot;Iron Man vs Doctor Doom Battle Breakdown&quot;,&quot;murl&quot;:&quot;https://tse1.mm.bing.net/th?id=ironman_doom.mp4&quot;}"></div>
        """.trimIndent()
        val bingParsed = MultiSourceVideoProviders.parseBingVideoAsyncHtml(bingHtml, fallbackTopic = "iron man vs doctor doom")
        assertEquals(1, bingParsed.size)
        assertEquals("bing_video", bingParsed[0].source)
        assertEquals("https://tse1.mm.bing.net/th?id=ironman_doom.mp4", bingParsed[0].url)

        // 5. Strict Relevance Gate: generic stock clips ("man walking", "clothes steam iron") MUST be rejected
        val genericManClip = VideoClipCandidate(
            url = "https://assets.mixkit.co/videos/111/111-720.mp4",
            title = "Man walking down dark city street at night",
            tags = listOf("man", "walking", "city", "night"),
            width = 1280,
            height = 720,
            durationSec = 8f,
            estimatedBytes = 2_000_000L,
            source = "mixkit",
        )
        val clothesIronClip = VideoClipCandidate(
            url = "https://cdn.coverr.co/videos/steam-iron-clothes/720p.mp4",
            title = "Close up of steam iron pressing white shirt",
            tags = listOf("steam", "iron", "clothes", "shirt"),
            width = 1280,
            height = 720,
            durationSec = 7f,
            estimatedBytes = 2_000_000L,
            source = "coverr",
        )

        val queryTokens = SceneMediaFetcher.extractSearchTokens("Iron Man vs Doctor Doom")
        val exactPhrases = SceneMediaFetcher.buildExactPhrases("Iron Man vs Doctor Doom", "Iron Man Doctor Doom")
        val ranked = SceneMediaFetcher.rankVideoCandidates(
            candidates = listOf(genericManClip, clothesIronClip, redditParsed[0], tenorParsed[0], giphyParsed[0], bingParsed[0]),
            queryTokens = queryTokens,
            wantPortrait = true,
            usedUrls = emptySet(),
            exactPhrases = exactPhrases,
        )

        assertFalse("Generic 'man walking' stock clip must be rejected", ranked.any { it.url == genericManClip.url })
        assertFalse("Generic 'steam iron clothes' stock clip must be rejected", ranked.any { it.url == clothesIronClip.url })
        assertTrue("Matched superhero clips must pass relevance gate", ranked.size >= 3)
        assertEquals("Portrait HD Iron Man vs Doctor Doom Reddit clip should rank #1", redditParsed[0].url, ranked.first().url)
    }

    @Test
    fun threeTierRouterAndPopCultureParsers_extractYarnPlayPhraseSakugabooruAndRouteCorrectly() {
        // 1. 3-Tier Scene Classifier
        assertEquals(
            com.example.ai.SceneRoutingTier.POP_CULTURE,
            SceneMediaFetcher.classifySceneTier("Iron Man vs Doctor Doom", "Iron Man"),
        )
        assertEquals(
            com.example.ai.SceneRoutingTier.POP_CULTURE,
            SceneMediaFetcher.classifySceneTier("Doraemon flying with bamboo copter", "Doraemon"),
        )
        assertEquals(
            com.example.ai.SceneRoutingTier.IMAGINARY,
            SceneMediaFetcher.classifySceneTier("Golden dragon vs crystal phoenix", "dragon phoenix"),
        )
        assertEquals(
            com.example.ai.SceneRoutingTier.REAL_WORLD,
            SceneMediaFetcher.classifySceneTier("Ocean waves crashing at golden sunset", "ocean sunset"),
        )

        // 2. Yarn (getyarn.io) HTML parser
        val yarnHtml = """
            <div class="clip-card">
              <a href="/yarn-clip/12345678-1234-1234-1234-123456789abc" title="Iron Man suit up Marvel Avengers">
                <div class="transcript">I am Iron Man</div>
              </a>
            </div>
        """.trimIndent()
        val yarnParsed = MultiSourceVideoProviders.parseYarnSearchHtml(yarnHtml)
        assertEquals(1, yarnParsed.size)
        assertEquals("https://y.yarn.co/12345678-1234-1234-1234-123456789abc.mp4", yarnParsed[0].url)
        assertEquals("yarn", yarnParsed[0].source)

        // 3. PlayPhrase.me JSON parser
        val playPhraseJson = """
            {
              "phrases": [
                {
                  "video-url": "https://cdn.playphrase.me/clips/ironman_01.mp4",
                  "text": "I am Iron Man",
                  "video-info": { "info": "Iron Man (2008)" }
                }
              ]
            }
        """.trimIndent()
        val ppParsed = MultiSourceVideoProviders.parsePlayPhraseJson(playPhraseJson)
        assertEquals(1, ppParsed.size)
        assertEquals("playphrase", ppParsed[0].source)
        assertTrue(ppParsed[0].title.contains("Iron Man"))

        // 4. Sakugabooru JSON parser (must keep rating=s and skip non-s)
        val sakugaJson = """
            [
              {
                "rating": "q",
                "file_url": "https://www.sakugabooru.com/data/skip_q.mp4",
                "file_size": 1000000,
                "tags": "naruto fighting"
              },
              {
                "rating": "s",
                "file_url": "https://www.sakugabooru.com/data/naruto_sasuke_fight.mp4",
                "file_size": 2500000,
                "width": 1280,
                "height": 720,
                "tags": "naruto sasuke fighting effects"
              }
            ]
        """.trimIndent()
        val sakugaParsed = MultiSourceVideoProviders.parseSakugabooruJson(sakugaJson)
        assertEquals(1, sakugaParsed.size)
        assertEquals("sakugabooru", sakugaParsed[0].source)
        assertEquals("https://www.sakugabooru.com/data/naruto_sasuke_fight.mp4", sakugaParsed[0].url)
    }

    @Test
    fun voiceoverSanitizer_stripsPromptLabelsAndStageDirections() {
        val dirtyHindi = "Scene 1: Narrator: [Dramatic music] रात के तीन बजे अचानक दरवाजा खुला। (slow pause)"
        val cleanHindi = com.example.ai.VoiceoverSynthesizer.sanitizeSpokenNarration(dirtyHindi)
        assertEquals("रात के तीन बजे अचानक दरवाजा खुला।", cleanHindi)

        val dirtyEnglish = "**Voiceover:** [Visual: dark alley] The old clock stopped at midnight."
        val cleanEnglish = com.example.ai.VoiceoverSynthesizer.sanitizeSpokenNarration(dirtyEnglish)
        assertEquals("The old clock stopped at midnight.", cleanEnglish)

        // Verify canonical actor-directed Gemini TTS prompt structure & genre adaptation
        val prompt = com.example.ai.VoiceoverSynthesizer.buildDirectorTtsPrompt(
            transcript = cleanHindi,
            language = "Hindi",
            persona = VoicePersona.CINEMATIC_DEEP,
            speechRate = 1.0f,
            genre = "horror",
            sceneIndex = 0,
            totalScenes = 6,
        )
        assertTrue(prompt.contains("# AUDIO PROFILE:"))
        assertTrue(prompt.contains("## THE SCENE:"))
        assertTrue(prompt.contains("### DIRECTOR'S NOTES:"))
        assertTrue(prompt.contains("#### TRANSCRIPT:\n$cleanHindi"))
        assertTrue(prompt.contains("midnight suspense"))
        assertTrue(prompt.contains("Indian Hindi"))
    }

    @Test
    fun directorThreeLayerAudioMixer_handlesAllGenresAndTimedSfxCuesCleanly() {
        val sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE
        val sampleCount = sampleRate * 2 // 2 seconds of clean speech tone
        val voicePcm = ByteArray(sampleCount * 2)
        val buf = ByteBuffer.wrap(voicePcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            val v = (sin(2.0 * PI * 200.0 * i / sampleRate) * 7000.0).toInt().toShort()
            buf.putShort(i * 2, v)
        }

        val cues = listOf(
            StudioAudioMixer.TimedSfxCue("explosion boom", 80L),
            StudioAudioMixer.TimedSfxCue("whoosh transition", 450L),
            StudioAudioMixer.TimedSfxCue("cartoon pop", 780L),
            StudioAudioMixer.TimedSfxCue("heartbeat", 1_050L),
            StudioAudioMixer.TimedSfxCue("ui click", 1_350L),
            StudioAudioMixer.TimedSfxCue("cinematic riser", 1_500L),
        )
        val genres = listOf("action", "cartoon", "horror", "facts", "motivational", "comedy")
        for (genre in genres) {
            val mixed = StudioAudioMixer.mixWithDirectorAudio(
                voicePcm = voicePcm,
                mood = BackgroundMusicMood.CINEMATIC,
                genre = genre,
                sfxCues = cues,
                sampleRate = sampleRate,
            )
            assertEquals("Buffer length must match for genre=$genre", voicePcm.size, mixed.size)
            assertFalse("Mixed 3-layer audio should differ from raw voice for genre=$genre", mixed.contentEquals(voicePcm))
        }

        // SFX cues must still layer even when BGM is turned off
        val sfxOnlyMixed = StudioAudioMixer.mixWithDirectorAudio(
            voicePcm = voicePcm,
            mood = BackgroundMusicMood.NONE,
            genre = "action",
            sfxCues = listOf(StudioAudioMixer.TimedSfxCue("explosion boom", 100L)),
            sampleRate = sampleRate,
        )
        assertEquals(voicePcm.size, sfxOnlyMixed.size)
        assertFalse("SFX layer must be audible even when BGM is NONE", sfxOnlyMixed.contentEquals(voicePcm))
    }

    @Test
    fun directorFramePainter_rendersAllColorGradesCameraMotionsAndTransitionsSafely() {
        val canvasBmp = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        val sceneBmp = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBmp)
        try {
            val dummyAudio = SynthesizedAudioClip(
                pcmBytes = ByteArray(StudioAudioMixer.MASTER_SAMPLE_RATE * 2),
                sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
                channelCount = 1,
                durationMs = 2_000L,
            )
            val colorGrades = listOf("cinematic_contrast", "vibrant", "dark_cold", "warm_golden", "natural")
            val motions = listOf("punch_zoom", "slow_zoom_in", "slow_zoom_out", "pan_right", "shake")
            val transitions = listOf("fade", "wipeleft", "slideup", "radial", "fadeblack", "none")

            val prevInput = com.example.ai.RenderedSceneInput(
                narration = "Iron Man blasts into the sky",
                bitmap = sceneBmp,
                bgStartHex = "#182235",
                bgEndHex = "#2B1F3D",
                audio = dummyAudio,
                cameraMotion = "punch_zoom",
            )
            val prevPlan = com.example.ai.SceneRenderPlan(
                index = 0,
                scene = prevInput,
                timeline = AnimatedCaptionEngine.buildSceneTimeline(prevInput.narration, CaptionStyle.POP),
                durationSec = 2.0f,
                frameCount = 48,
                startColor = 0xFF182235.toInt(),
                endColor = 0xFF2B1F3D.toInt(),
            )

            for (grade in colorGrades) {
                val filter = com.example.ai.SceneFramePainter.buildDirectorColorFilter(grade, VideoStyle.CINEMATIC)
                assertTrue("Director color filter should be non-null for grade=$grade", filter != null)
                for (motion in motions) {
                    val curInput = prevInput.copy(narration = "Doctor Doom strikes back", cameraMotion = motion)
                    val curPlan = prevPlan.copy(index = 1, scene = curInput)
                    for (transition in transitions) {
                        val bp = com.example.data.EditingBlueprint(
                            genre = "action",
                            colorGrade = grade,
                            transitionType = transition,
                            bgmMoodHint = "epic action",
                        )
                        // Render both transition frame (localFrame=2) and mid-scene frame (localFrame=20)
                        for (frame in listOf(2, 20)) {
                            com.example.ai.SceneFramePainter.renderFrame(
                                canvas = canvas,
                                width = 360,
                                height = 640,
                                plan = curPlan,
                                previousPlan = prevPlan,
                                localFrame = frame,
                                progress = frame / 47f,
                                videoStyle = VideoStyle.CINEMATIC,
                                sceneAnimation = SceneAnimation.ZOOM_IN,
                                captionStyle = CaptionStyle.POP,
                                textFontStyle = TextFontStyle.BOLD_IMPACT,
                                colorFilter = filter,
                                editingBlueprint = bp,
                            )
                        }
                    }
                }
            }
        } finally {
            sceneBmp.recycle()
            canvasBmp.recycle()
        }
    }

    @Test
    fun proSfxEngine_parsesGitHubWyzowlCatalogDecodes24BitWavAndMixesRealSfx() {
        // Verify HD studio sample rate (44.1 kHz)
        assertEquals(44_100, StudioAudioMixer.MASTER_SAMPLE_RATE)

        // 1. Official GitHub wyzowl/sfx-kit catalog schema (`name`, `use_for`, `avoid_for`, `sync.at`, `under_voiceover_db`)
        val wyzowlJson = """
            {
              "sounds": [
                {
                  "id": "pop-small-in",
                  "name": "Pop Small In",
                  "category": "pops",
                  "file": "sounds/pops/pop-small-in.wav",
                  "description": "A tiny bright pop that lifts as it appears.",
                  "tags": ["pop", "ui", "appear", "soft"],
                  "use_for": ["Elements appearing or scaling up into view"],
                  "avoid_for": ["Heavy cinematic impacts or explosion boom transitions"],
                  "duration": 0.04,
                  "sync": { "at": 0.010, "meets": "instant" },
                  "under_voiceover_db": -2
                },
                {
                  "id": "impact-cinematic-boom-01",
                  "name": "Impact Cinematic Boom",
                  "category": "booms-and-bass",
                  "file": "sounds/booms-and-bass/impact-cinematic-boom-01.wav",
                  "description": "Heavy superhero cinematic bass boom impact",
                  "tags": ["impact", "boom", "bass", "action", "explosion"],
                  "use_for": ["superhero battle punch", "heavy explosion boom"],
                  "avoid_for": ["subtle ui clicks"],
                  "duration": 0.85,
                  "sync": { "at": 0.085, "meets": "impact" },
                  "under_voiceover_db": -4
                },
                {
                  "id": "whoosh-fast-02",
                  "name": "Whoosh Fast",
                  "category": "whooshes",
                  "file": "sounds/whooshes/whoosh-fast-02.wav",
                  "description": "Fast cinematic air whoosh transition",
                  "tags": ["whoosh", "transition", "swipe"],
                  "use_for": ["scene cut transition"],
                  "duration": 0.42,
                  "sync": { "at": 0.140, "meets": "cut" },
                  "under_voiceover_db": -3
                },
                {
                  "id": "evil_traversal",
                  "category": "impacts",
                  "file": "../../etc/passwd.wav",
                  "description": "Should be rejected by path safety check",
                  "tags": ["boom"]
                }
              ]
            }
        """.trimIndent()

        val catalog = com.example.ai.ProSfxEngine.parseWyzowlCatalogJson(wyzowlJson)
        assertEquals(3, catalog.size)
        assertFalse(catalog.any { it.id == "evil_traversal" })
        assertTrue(com.example.ai.ProSfxEngine.isAllowedSfxUrl(catalog[0].cdnMirrorUrl))
        assertTrue(com.example.ai.ProSfxEngine.isAllowedSfxUrl(catalog[0].rawUrl))
        assertFalse(com.example.ai.ProSfxEngine.isAllowedSfxUrl("http://127.0.0.1/boom.wav"))

        val boomEntry = catalog.first { it.id == "impact-cinematic-boom-01" }
        assertEquals(85L, boomEntry.syncAtMs)
        assertEquals(-4.0f, boomEntry.underVoiceoverDb, 0.01f)
        val boomGain = com.example.ai.ProSfxEngine.dbToSfxGain(boomEntry.underVoiceoverDb)
        assertTrue("under_voiceover_db gain should land in 0.18..0.34, was $boomGain", boomGain in 0.18f..0.34f)

        val rankedBoom = com.example.ai.ProSfxEngine.rankGitHubSfxEntries(
            catalog = catalog,
            keyword = "explosion boom",
            genre = "action",
        )
        assertEquals("impact-cinematic-boom-01", rankedBoom.first().id)
        assertFalse("Soft pop with avoid_for explosion boom must not rank for boom", rankedBoom.any { it.id == "pop-small-in" })

        val rankedWhoosh = com.example.ai.ProSfxEngine.rankGitHubSfxEntries(
            catalog = catalog,
            keyword = "whoosh transition",
            genre = "facts",
        )
        assertEquals("whoosh-fast-02", rankedWhoosh.first().id)
        assertEquals(140L, rankedWhoosh.first().syncAtMs)

        // 2. Mixkit SFX HTML parser
        val mixkitSfxHtml = """
            <div class="sfx-card" title="Epic Cinematic Bass Boom">
              <audio src="https://assets.mixkit.co/active_storage/sfx/2568/2568-preview.mp3"></audio>
            </div>
        """.trimIndent()
        val mixkitHits = com.example.ai.ProSfxEngine.parseMixkitSfxHtml(mixkitSfxHtml, fallbackTitle = "boom")
        assertEquals(1, mixkitHits.size)
        assertEquals("https://assets.mixkit.co/active_storage/sfx/2568/2568-preview.mp3", mixkitHits[0].url)

        // 3. Pure-Kotlin 48kHz 24-bit WAVE_FORMAT_EXTENSIBLE (0xFFFE) WAV decoder
        val srcRate = 48_000
        val numFrames = srcRate / 4 // 0.25s studio clip (with 40ms leading silence + 210ms tone)
        val dataBytes = numFrames * 3 // 24-bit mono
        val fmtChunkSize = 40 // WAVE_FORMAT_EXTENSIBLE
        val headerSize = 12 + 8 + fmtChunkSize + 8
        val wav = ByteArray(headerSize + dataBytes)
        val wb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        "RIFF".toByteArray().copyInto(wav, 0)
        wb.putInt(4, headerSize - 8 + dataBytes)
        "WAVE".toByteArray().copyInto(wav, 8)
        "fmt ".toByteArray().copyInto(wav, 12)
        wb.putInt(16, fmtChunkSize)
        wb.putShort(20, 0xFFFE.toShort()) // WAVE_FORMAT_EXTENSIBLE
        wb.putShort(22, 1) // Mono
        wb.putInt(24, srcRate)
        wb.putInt(28, srcRate * 3)
        wb.putShort(32, 3)
        wb.putShort(34, 24) // 24-bit!
        wb.putShort(36, 22) // cbSize
        wb.putShort(38, 24) // wValidBitsPerSample
        wb.putInt(40, 4) // dwChannelMask
        wb.putShort(44, 1) // SubFormat GUID = PCM (0x0001)
        "data".toByteArray().copyInto(wav, 12 + 8 + fmtChunkSize)
        wb.putInt(12 + 8 + fmtChunkSize + 4, dataBytes)

        val silenceFrames = (srcRate * 0.04).toInt()
        for (f in silenceFrames until numFrames) {
            val sample24 = (sin(2.0 * PI * 180.0 * f / srcRate) * 4_000_000.0).toInt()
            val pos = headerSize + f * 3
            wav[pos] = (sample24 and 0xFF).toByte()
            wav[pos + 1] = ((sample24 shr 8) and 0xFF).toByte()
            wav[pos + 2] = ((sample24 shr 16) and 0xFF).toByte()
        }

        val decoded44k = com.example.ai.ProSfxEngine.decodeWavToMono24kPcm(wav, StudioAudioMixer.MASTER_SAMPLE_RATE)
        assertTrue("24-bit 48kHz WAVE_FORMAT_EXTENSIBLE WAV must decode cleanly", decoded44k != null && decoded44k.size > 16_000)

        // preserveLeadIn = true must keep full pre-roll so wyzowl/sfx-kit `sync.at` stays accurate
        val polishedWyzowl = com.example.ai.ProSfxEngine.polishSfxPcm(
            pcmBytes = decoded44k!!,
            sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
            preserveLeadIn = true,
        )
        assertEquals("wyzowl/sfx-kit polish must preserve lead-in for sync.at alignment", decoded44k.size, polishedWyzowl.size)

        // preserveLeadIn = false trims dead leading silence for third-party SFX clips
        val polishedThirdParty = com.example.ai.ProSfxEngine.polishSfxPcm(
            pcmBytes = decoded44k,
            sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
            preserveLeadIn = false,
        )
        assertTrue("Leading silence should be trimmed cleanly for third-party SFX", polishedThirdParty.size < decoded44k.size)

        // 4. Mix real decoded studio SFX PCM with per-sound gainLinear into 44.1kHz director audio track
        val voicePcm = ByteArray(StudioAudioMixer.MASTER_SAMPLE_RATE * 2) // 1s voice track
        val mixed = StudioAudioMixer.mixWithDirectorAudio(
            voicePcm = voicePcm,
            mood = BackgroundMusicMood.NONE,
            genre = "action",
            sfxCues = listOf(
                StudioAudioMixer.TimedSfxCue(
                    sfxKeyword = "explosion boom",
                    startMs = 60L,
                    decodedPcm = polishedWyzowl,
                    gainLinear = boomGain,
                )
            ),
            sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
        )
        assertEquals(voicePcm.size, mixed.size)
        assertFalse("Real decoded studio SFX PCM must be mixed into output", mixed.contentEquals(voicePcm))

        // 5. Guaranteed GitHub wyzowl/sfx-kit genre fallback when creative keyword has no direct token match
        val genreFallback = com.example.ai.ProSfxEngine.pickGenreFallbackEntries(
            catalog = catalog,
            genre = "action",
            keyword = "quantum hypernova nebula",
            usedKeys = emptySet(),
        )
        assertTrue("Genre fallback must return real GitHub wyzowl/sfx-kit entries", genreFallback.isNotEmpty())
        assertEquals("impact-cinematic-boom-01", genreFallback.first().id)
    }

    @Test
    fun openSourceGitHubTtsSingleTakeActorAndProBgmEngine_validateGradioDiscoveryBreathSlicingAndMixing() {
        // 1. OpenSourceStudioTtsClient strictly locks gender-safe Indic Parler-TTS & Kokoro (never un-cloned Chatterbox)
        val hindiMaleSpaces = com.example.ai.OpenSourceStudioTtsClient.selectSpacesForRequest("Hindi", VoicePersona.STORYTELLER)
        assertEquals(
            listOf("ai4bharat/indic-parler-tts", "hexgrad/kokoro", "leonelhs/kokoro-tts-hindi"),
            hindiMaleSpaces.map { it.repoName },
        )

        val hindiFemaleSpaces = com.example.ai.OpenSourceStudioTtsClient.selectSpacesForRequest("Hindi", VoicePersona.WARM_FEMALE)
        assertEquals(
            listOf("ai4bharat/indic-parler-tts", "hexgrad/kokoro", "leonelhs/kokoro-tts-hindi"),
            hindiFemaleSpaces.map { it.repoName },
        )

        val enMaleSpaces = com.example.ai.OpenSourceStudioTtsClient.selectSpacesForRequest("English", VoicePersona.CINEMATIC_DEEP)
        assertEquals(
            listOf("hexgrad/kokoro", "ai4bharat/indic-parler-tts"),
            enMaleSpaces.map { it.repoName },
        )

        assertEquals("hm_omega", com.example.ai.OpenSourceStudioTtsClient.resolveKokoroVoice("Hindi", VoicePersona.STORYTELLER))
        assertEquals("hf_alpha", com.example.ai.OpenSourceStudioTtsClient.resolveKokoroVoice("Hindi", VoicePersona.WARM_FEMALE))
        assertEquals("bm_george", com.example.ai.OpenSourceStudioTtsClient.resolveKokoroVoice("English", VoicePersona.CINEMATIC_DEEP))
        assertEquals("af_heart", com.example.ai.OpenSourceStudioTtsClient.resolveKokoroVoice("English", VoicePersona.WARM_FEMALE))

        // Strict HTTPS-only allowlist & path-traversal rejection
        assertTrue(com.example.ai.OpenSourceStudioTtsClient.isAllowedStudioTtsUrl("https://resembleai-chatterbox-multilingual-tts.hf.space/gradio_api/info"))
        assertTrue(com.example.ai.OpenSourceStudioTtsClient.isAllowedStudioTtsUrl("https://hexgrad-kokoro-tts.hf.space/gradio_api/call/generate_first"))
        assertFalse(com.example.ai.OpenSourceStudioTtsClient.isAllowedStudioTtsUrl("http://hexgrad-kokoro-tts.hf.space/gradio_api/info"))
        assertFalse(com.example.ai.OpenSourceStudioTtsClient.isAllowedStudioTtsUrl("https://evil.example.com/audio.wav"))
        assertFalse(com.example.ai.OpenSourceStudioTtsClient.isAllowedStudioTtsUrl("https://hexgrad-kokoro-tts.hf.space/gradio_api/file=../../etc/passwd"))

        // Self-discovering Gradio 5 `/gradio_api/info` parser + dynamic payload + SSE audio URL extraction
        val mockChatterboxInfo = """
            {
              "named_endpoints": {
                "/load_sample": {
                  "parameters": [{"parameter_name": "lang", "label": "Language", "component": "Dropdown"}],
                  "returns": [{"component": "Audio", "type": {"type": "filepath"}}]
                },
                "/generate_tts_audio": {
                  "parameters": [
                    {"parameter_name": "text_input", "label": "Text to synthesize", "component": "Textbox"},
                    {"parameter_name": "language_id", "label": "Language", "component": "Dropdown", "type": {"enum": ["en", "hi", "fr"]}},
                    {"parameter_name": "audio_prompt_path_input", "label": "Reference Audio", "component": "Audio", "parameter_has_default": true, "parameter_default": null},
                    {"parameter_name": "exaggeration_input", "label": "Exaggeration", "component": "Slider", "parameter_has_default": true, "parameter_default": 0.5},
                    {"parameter_name": "temperature_input", "label": "Temperature", "component": "Slider", "parameter_has_default": true, "parameter_default": 0.8},
                    {"parameter_name": "seed_num_input", "label": "Random seed", "component": "Number", "parameter_has_default": true, "parameter_default": 0},
                    {"parameter_name": "cfgw_input", "label": "CFG/Pace", "component": "Slider", "parameter_has_default": true, "parameter_default": 0.5}
                  ],
                  "returns": [{"component": "Audio", "type": {"type": "filepath"}}]
                }
              }
            }
        """.trimIndent()
        val discovered = com.example.ai.OpenSourceStudioTtsClient.parseGradioInfoForTtsEndpoint(mockChatterboxInfo)
        assertTrue("Must discover /generate_tts_audio endpoint", discovered != null)
        assertEquals("/generate_tts_audio", discovered!!.apiName)

        val payloadJson = com.example.ai.OpenSourceStudioTtsClient.buildGradioCallPayload(
            endpoint = discovered,
            space = hindiMaleSpaces.first(),
            text = "आयरन मैन ने आसमान में छलांग लगाई!",
            language = "Hindi",
            persona = VoicePersona.STORYTELLER,
            speechRate = 1.05f,
            genre = "action",
        )
        assertTrue(payloadJson.contains("आयरन मैन"))
        assertTrue(payloadJson.contains("\"hi\""))
        assertTrue(payloadJson.contains("0.72"))

        val extractedUrl = com.example.ai.OpenSourceStudioTtsClient.extractAudioUrlFromGradioResult(
            dataJson = """[{"path": "/tmp/gradio/out.wav", "url": "https://resembleai-chatterbox-multilingual-tts.hf.space/gradio_api/file=/tmp/gradio/out.wav"}]""",
            spaceBaseUrl = "https://resembleai-chatterbox-multilingual-tts.hf.space",
        )
        assertEquals(
            "https://resembleai-chatterbox-multilingual-tts.hf.space/gradio_api/file=/tmp/gradio/out.wav",
            extractedUrl,
        )

        // Regression test: Kokoro Space must request CPU (use_gpu=false) to avoid ZeroGPU anonymous quota failures
        val mockKokoroInfo = """
            {
              "named_endpoints": {
                "/generate_first": {
                  "parameters": [
                    {"parameter_name": "text", "label": "Text", "component": "Textbox"},
                    {"parameter_name": "voice", "label": "Voice", "component": "Dropdown", "type": {"enum": ["hf_alpha", "hm_omega", "af_heart"]}},
                    {"parameter_name": "speed", "label": "Speed", "component": "Slider", "parameter_has_default": true, "parameter_default": 1.0},
                    {"parameter_name": "use_gpu", "label": "Use GPU", "component": "Checkbox", "parameter_has_default": true, "parameter_default": true}
                  ],
                  "returns": [{"component": "Audio", "type": {"type": "filepath"}}]
                }
              }
            }
        """.trimIndent()
        val kokoroTarget = hindiFemaleSpaces.first { it.repoName == "hexgrad/kokoro" }
        val kokoroEp = com.example.ai.OpenSourceStudioTtsClient.parseGradioInfoForTtsEndpoint(mockKokoroInfo)!!
        val kokoroPayload = com.example.ai.OpenSourceStudioTtsClient.buildGradioCallPayload(
            endpoint = kokoroEp,
            space = kokoroTarget,
            text = "एक जादुई कहानी शुरू होती है।",
            language = "Hindi",
            persona = VoicePersona.WARM_FEMALE,
            speechRate = 1.0f,
            genre = "cartoon",
        )
        assertTrue("Kokoro payload must pass use_gpu=false to avoid ZeroGPU quota blocks", kokoroPayload.contains("false"))
        assertTrue("Kokoro payload must select Hindi female voice hf_alpha", kokoroPayload.contains("hf_alpha"))

        // Regression test: Indic Parler-TTS description slot must NEVER steal the spoken text slot
        val mockParlerInfo = """
            {
              "named_endpoints": {
                "/predict": {
                  "parameters": [
                    {"parameter_name": "description", "label": "Description", "component": "Textbox"},
                    {"parameter_name": "prompt", "label": "Prompt", "component": "Textbox"}
                  ],
                  "returns": [{"component": "Audio", "type": {"type": "filepath"}}]
                }
              }
            }
        """.trimIndent()
        val parlerEp = com.example.ai.OpenSourceStudioTtsClient.parseGradioInfoForTtsEndpoint(mockParlerInfo)!!
        val parlerTarget = hindiFemaleSpaces.first { it.repoName == "ai4bharat/indic-parler-tts" }
        val parlerPayload = com.example.ai.OpenSourceStudioTtsClient.buildGradioCallPayload(
            endpoint = parlerEp,
            space = parlerTarget,
            text = "रात के तीन बजे दरवाज़ा खुला।",
            language = "Hindi",
            persona = VoicePersona.WARM_FEMALE,
            speechRate = 1.0f,
            genre = "horror",
            emotion = com.example.data.VoiceEmotion.DRAMATIC,
        )
        val parlerData = org.json.JSONObject(parlerPayload).getJSONArray("data")
        assertTrue("Slot 0 (description) must carry female Divya studio cue", parlerData.getString(0).contains("Divya") && parlerData.getString(0).contains("female"))
        assertEquals("Slot 1 (prompt) must carry exact spoken Hindi line", "रात के तीन बजे दरवाज़ा खुला।", parlerData.getString(1))

        // Regression test: long scripts split into <=240-char batches safely under Chatterbox's 300-char cap
        val longScriptScenes = (1..6).map { idx ->
            "Scene $idx features a dramatic superhero clash in the stormy night sky over Manhattan."
        }
        val batches = com.example.ai.OpenSourceStudioTtsClient.groupScenesForSpaceBatching(longScriptScenes, maxCharsPerBatch = 240)
        assertTrue("Long 6-scene script must split into multiple <=240-char batches", batches.size >= 2)
        assertEquals(6, batches.sumOf { it.size })

        // Regression test: 6-second voiceover WAV decodes in full when maxDurationSec=68f (not truncated at 2.8s!)
        val wavSampleRate = 24_000
        val wavFrames = wavSampleRate * 6
        val wavDataBytes = wavFrames * 2
        val wav6s = ByteArray(44 + wavDataBytes)
        val wBuf = ByteBuffer.wrap(wav6s).order(ByteOrder.LITTLE_ENDIAN)
        "RIFF".toByteArray().copyInto(wav6s, 0)
        wBuf.putInt(4, 36 + wavDataBytes)
        "WAVEfmt ".toByteArray().copyInto(wav6s, 8)
        wBuf.putInt(16, 16)
        wBuf.putShort(20, 1)
        wBuf.putShort(22, 1)
        wBuf.putInt(24, wavSampleRate)
        wBuf.putInt(28, wavSampleRate * 2)
        wBuf.putShort(32, 2)
        wBuf.putShort(34, 16)
        "data".toByteArray().copyInto(wav6s, 36)
        wBuf.putInt(40, wavDataBytes)
        val decodedFull = com.example.ai.ProSfxEngine.decodeWavToMono24kPcm(
            wavBytes = wav6s,
            targetSampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
            maxDurationSec = 68.0f,
        )
        assertTrue(
            "6-second studio voiceover WAV must not be truncated at 2.8s (got ${decodedFull?.size} bytes)",
            decodedFull != null && decodedFull.size >= StudioAudioMixer.MASTER_SAMPLE_RATE * 2 * 5,
        )

        // 2. Single-take continuous voice performance sliced cleanly at natural breath valleys
        val sr = StudioAudioMixer.MASTER_SAMPLE_RATE
        val totalSec = 4
        val continuousPcm = ByteArray(sr * totalSec * 2)
        val cBuf = ByteBuffer.wrap(continuousPcm).order(ByteOrder.LITTLE_ENDIAN)
        // Spoken burst 1: 0.1s..1.15s, breath pause: 1.15s..1.45s,
        // Spoken burst 2: 1.45s..2.55s, breath pause: 2.55s..2.85s,
        // Spoken burst 3: 2.85s..3.90s
        for (i in 0 until sr * totalSec) {
            val t = i.toDouble() / sr.toDouble()
            val isSpeaking = (t in 0.10..1.15) || (t in 1.45..2.55) || (t in 2.85..3.90)
            val amp = if (isSpeaking) 12_000.0 else 120.0
            val v = (sin(2.0 * PI * 210.0 * t) * amp).toInt().toShort()
            cBuf.putShort(i * 2, v)
        }
        val scenes = listOf(
            "Iron Man rockets into the dark stormy sky",
            "Doctor Doom unleashes emerald arcane lightning",
            "The final battle shakes the entire city",
        )
        val sliced = com.example.ai.VoiceoverSynthesizer.splitContinuousPerformanceAtBreathValleys(
            fullPcm = continuousPcm,
            sampleRate = sr,
            sceneTexts = scenes,
        )
        assertEquals(3, sliced.size)
        // First cut should land inside the 1.15s..1.45s breath valley (duration ~1150..1480ms)
        assertTrue(
            "Scene 1 duration should lock onto first breath valley (1100..1550ms), was ${sliced[0].durationMs}ms",
            sliced[0].durationMs in 1_100L..1_550L,
        )
        assertTrue(
            "Scene 2 duration should lock onto second breath valley (1100..1650ms), was ${sliced[1].durationMs}ms",
            sliced[1].durationMs in 1_100L..1_650L,
        )
        assertEquals(
            "Sliced PCM bytes must conserve the full continuous performance cleanly",
            continuousPcm.size,
            sliced.sumOf { it.pcmBytes?.size ?: 0 },
        )

        // 3. GitHub MoneyPrinterTurbo BGM catalog parser + traversal safety + Mixkit mood parser
        val mptJson = """
            [
              {
                "type": "file",
                "name": "output001_epic_action.mp3",
                "download_url": "https://raw.githubusercontent.com/harry0703/MoneyPrinterTurbo/main/resource/songs/output001_epic_action.mp3"
              },
              {
                "type": "file",
                "name": "../../evil.mp3",
                "download_url": "https://evil.example.com/evil.mp3"
              },
              {
                "type": "file",
                "name": "calm_lofi_chill.mp3",
                "download_url": "https://raw.githubusercontent.com/harry0703/MoneyPrinterTurbo/main/resource/songs/calm_lofi_chill.mp3"
              }
            ]
        """.trimIndent()
        val songs = com.example.ai.ProBgmEngine.parseGitHubSongsJson(mptJson)
        assertEquals(2, songs.size)
        assertFalse(songs.any { "evil" in it.fileName })
        assertTrue(com.example.ai.ProBgmEngine.isAllowedBgmUrl("https://cdn.jsdelivr.net/gh/harry0703/MoneyPrinterTurbo@main/resource/songs/a.mp3"))
        assertFalse(com.example.ai.ProBgmEngine.isAllowedBgmUrl("http://127.0.0.1/a.mp3"))

        val rankedSongs = com.example.ai.ProBgmEngine.rankGitHubSongs(songs, "action", BackgroundMusicMood.CINEMATIC, "epic battle")
        assertEquals("output001_epic_action.mp3", rankedSongs.first().fileName)

        val mixkitHtml = """
            <div data-audio="https://assets.mixkit.co/music/preview/mixkit-epic-hero-999.mp3"></div>
            <div data-audio="https://evil.example.com/hack.mp3"></div>
        """.trimIndent()
        val mixkitUrls = com.example.ai.ProBgmEngine.parseMixkitMusicUrls(mixkitHtml)
        assertEquals(listOf("https://assets.mixkit.co/music/preview/mixkit-epic-hero-999.mp3"), mixkitUrls)
        assertEquals("suspense", com.example.ai.ProBgmEngine.resolveMixkitMoodSlug("horror", BackgroundMusicMood.CINEMATIC, "dark eerie"))

        // 4. StudioAudioMixer loops, crossfades, and ducks real studio BGM PCM cleanly
        val voicePcm = ByteArray(sr * 2 * 2) // 2.0s voice
        val shortBgmPcm = ByteArray(sr * 2) // 1.0s studio BGM clip (forces seamless loop + crossfade!)
        val bgmBuf = ByteBuffer.wrap(shortBgmPcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sr) {
            val v = (sin(2.0 * PI * 330.0 * i / sr) * 9000.0).toInt().toShort()
            bgmBuf.putShort(i * 2, v)
        }
        val normalizedBgm = com.example.ai.ProBgmEngine.normalizeBgmBedPcm(shortBgmPcm)
        val mixedWithRealBgm = StudioAudioMixer.mixWithDirectorAudio(
            voicePcm = voicePcm,
            mood = BackgroundMusicMood.CINEMATIC,
            genre = "action",
            sfxCues = emptyList(),
            sampleRate = sr,
            bgmPcmBytes = normalizedBgm,
        )
        assertEquals(voicePcm.size, mixedWithRealBgm.size)
        assertFalse("Real studio BGM PCM must be audibly mixed into output", mixedWithRealBgm.contentEquals(voicePcm))
    }

    @Test
    fun captionSyncPrecision_snapsCommaPausesToSpeechIslandsAndRejectsLeadingSilenceJump() {
        val sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE
        val sceneSec = 3.0f
        val totalSamples = (sampleRate * sceneSec).toInt()
        val pcm = ByteArray(totalSamples * 2)
        val buf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)

        // Leading silence: 0.00s..0.35s
        // Clause 1 speech island: 0.35s..1.15s ("रात के तीन बजे,")
        // Real mid-scene breath pause: 1.15s..1.55s (400ms silence!)
        // Clause 2 speech island: 1.55s..2.65s ("दरवाजा खुद खुल गया")
        // Trailing silence: 2.65s..3.00s
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate.toDouble()
            val speaking = (t in 0.35..1.15) || (t in 1.55..2.65)
            val amp = if (speaking) 13_000.0 else 40.0
            buf.putShort(i * 2, (sin(2.0 * PI * 240.0 * t) * amp).toInt().toShort())
        }

        val narration = "रात के तीन बजे, दरवाजा खुद खुल गया"
        val timeline = AnimatedCaptionEngine.buildAudioAlignedTimeline(
            narration = narration,
            captionStyle = CaptionStyle.POP,
            pcmBytes = pcm,
            sampleRate = sampleRate,
            channelCount = 1,
            sceneDurationSec = sceneSec,
        )
        val words = timeline.flatMap { it.words }
        assertEquals(8, words.size)

        // Word 0 ("रात") must start near 0.35s (~0.116f minus 25ms priming lead), NOT at 0.0f
        val word0Sec = words[0].startFrac * sceneSec
        assertTrue(
            "Word 1 should lock near 0.35s speech onset (0.28..0.42s), was ${word0Sec}s",
            word0Sec in 0.28f..0.42f,
        )

        // Clause 1 last word ("बजे,") must finish before or right around 1.18s (Island 1 end)
        val clause1EndSec = words[3].endFrac * sceneSec
        assertTrue(
            "Clause 1 should finish at Island 1 end (<=1.28s), was ${clause1EndSec}s",
            clause1EndSec <= 1.28f,
        )

        // Clause 2 first word ("दरवाजा") must lock onto Island 2 onset near 1.55s (not bleed into the 400ms silence!)
        val clause2StartSec = words[4].startFrac * sceneSec
        assertTrue(
            "Clause 2 should snap onto Island 2 onset near 1.55s (1.45..1.65s), was ${clause2StartSec}s",
            clause2StartSec in 1.45f..1.65f,
        )

        // Final word ("गया") must finish near Island 2 end (~2.65s), NOT smeared across trailing silence to 3.00s
        val lastEndSec = words.last().endFrac * sceneSec
        assertTrue(
            "Final word should finish near 2.65s speech end (2.50..2.75s), was ${lastEndSec}s",
            lastEndSec in 2.50f..2.75f,
        )

        // Drawing during leading silence (progress=0.02f) and mid-scene pause (progress=0.45f) must render safely
        // without crashing or jumping to the final chunk.
        val bmp = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        try {
            for (p in listOf(0.01f, 0.12f, 0.45f, 0.65f, 0.98f)) {
                AnimatedCaptionEngine.drawAnimatedCaption(
                    canvas = canvas,
                    width = 360,
                    height = 640,
                    timeline = timeline,
                    sceneProgress = p,
                    sceneDurationSec = sceneSec,
                    captionStyle = CaptionStyle.POP,
                    textFontStyle = TextFontStyle.BOLD_IMPACT,
                )
            }
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun dpSilenceValleySlicer_ignoresShortConsonantDipsAndLocksOntoWideInterScenePause() {
        val sr = StudioAudioMixer.MASTER_SAMPLE_RATE
        val totalSec = 3.2
        val totalSamples = (sr * totalSec).toInt()
        val pcm = ByteArray(totalSamples * 2)
        val buf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)

        // Scene 1 spoken slowly: 0.08s..1.72s WITH a 30ms mid-word stop-consonant dip at 1.28s..1.31s
        // Wide inter-scene breath pause: 1.72s..2.02s (300ms silence!)
        // Scene 2 spoken faster: 2.02s..3.12s
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sr.toDouble()
            val inScene1 = t in 0.08..1.72 && t !in 1.28..1.31
            val inScene2 = t in 2.02..3.12
            val amp = if (inScene1 || inScene2) 13_000.0 else 60.0
            buf.putShort(i * 2, (sin(2.0 * PI * 220.0 * t) * amp).toInt().toShort())
        }

        // Equal word weights -> naive proportional midpoint is 1.60s (close to the 1.30s consonant dip too!)
        val sliced = com.example.ai.VoiceoverSynthesizer.splitContinuousPerformanceAtBreathValleys(
            fullPcm = pcm,
            sampleRate = sr,
            sceneTexts = listOf(
                "आयरन मैन आसमान में तेजी से उड़ा।",
                "डॉक्टर डूम ने हरी बिजली छोड़ दी।",
            ),
        )
        assertEquals(2, sliced.size)
        val cutSec = (sliced[0].pcmBytes!!.size / 2).toDouble() / sr.toDouble()
        assertTrue(
            "DP slicer must ignore 30ms consonant dip (1.30s) and cut inside wide 1.72..2.02s pause near Scene 2 onset, was ${cutSec}s",
            cutSec in 1.72..2.04,
        )
    }

    @Test
    fun captionTimeline_fullDurationSpeechAndTinyIslandsNeverThrowEmptyCoerceInRange() {
        val sr = StudioAudioMixer.MASTER_SAMPLE_RATE

        // Case 1: Speech runs edge-to-edge (0.0s..1.2s, ZERO trailing silence) with 12 Hinglish words!
        // Previously crashed with IllegalArgumentException: Cannot coerce value to an empty range (prevEnd > 0.992f).
        val shortSec = 1.2f
        val fullSamples = (sr * shortSec).toInt()
        val fullSpeechPcm = ByteArray(fullSamples * 2)
        val fullBuf = ByteBuffer.wrap(fullSpeechPcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until fullSamples) {
            val t = i.toDouble() / sr.toDouble()
            fullBuf.putShort(i * 2, (sin(2.0 * PI * 240.0 * t) * 14_000.0).toInt().toShort())
        }

        val hinglishLine = "Raat ke teen baje achanak kamre ka purana darwaza khud hi khul gaya"
        val fullTimeline = AnimatedCaptionEngine.buildAudioAlignedTimeline(
            narration = hinglishLine,
            captionStyle = CaptionStyle.POP,
            pcmBytes = fullSpeechPcm,
            sampleRate = sr,
            channelCount = 1,
            sceneDurationSec = shortSec,
        )
        val fullWords = fullTimeline.flatMap { it.words }
        assertEquals(13, fullWords.size)
        for (i in fullWords.indices) {
            assertTrue("Word $i must satisfy start < end", fullWords[i].startFrac < fullWords[i].endFrac)
            assertTrue("Word $i endFrac <= 1f", fullWords[i].endFrac <= 1.0f)
            if (i > 0) {
                assertTrue("Word $i must be monotonic", fullWords[i].startFrac >= fullWords[i - 1].startFrac)
            }
        }

        // Case 2: Two tiny 10ms speech islands paired with two multi-word clauses!
        // Previously crashed in alignWordSubsetToBinSpan when safeEnd - safeStart < 2.
        val tinySec = 1.4f
        val tinySamples = (sr * tinySec).toInt()
        val tinyPcm = ByteArray(tinySamples * 2)
        val tinyBuf = ByteBuffer.wrap(tinyPcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until tinySamples) {
            val t = i.toDouble() / sr.toDouble()
            val burst = (t in 0.20..0.21) || (t in 0.90..0.91)
            val amp = if (burst) 16_000.0 else 0.0
            tinyBuf.putShort(i * 2, (sin(2.0 * PI * 300.0 * t) * amp).toInt().toShort())
        }
        val tinyTimeline = AnimatedCaptionEngine.buildAudioAlignedTimeline(
            narration = "Ruko bhai suno, jaldi aao yahan.",
            captionStyle = CaptionStyle.HIGHLIGHT,
            pcmBytes = tinyPcm,
            sampleRate = sr,
            channelCount = 1,
            sceneDurationSec = tinySec,
        )
        val tinyWords = tinyTimeline.flatMap { it.words }
        assertEquals(6, tinyWords.size)
        assertTrue(tinyWords.all { it.startFrac in 0f..1f && it.endFrac in 0f..1f && it.startFrac < it.endFrac })
    }

    @Test
    fun dpSilenceValleySlicer_handlesShortClipsAndHeavilySkewedScenesWithoutThrowing() {
        val sr = StudioAudioMixer.MASTER_SAMPLE_RATE

        // Case 1: Very short 1.2s clip split across 10 scenes (previously crashed with NegativeArraySizeException / coerceIn!)
        val shortSamples = (sr * 1.2).toInt()
        val shortPcm = ByteArray(shortSamples * 2)
        val shortBuf = ByteBuffer.wrap(shortPcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until shortSamples) {
            val t = i.toDouble() / sr.toDouble()
            shortBuf.putShort(i * 2, (sin(2.0 * PI * 210.0 * t) * 11_000.0).toInt().toShort())
        }
        val tenScenes = List(10) { idx -> "Scene ${idx + 1} ka chhota beat." }
        val sliced10 = com.example.ai.VoiceoverSynthesizer.splitContinuousPerformanceAtBreathValleys(
            fullPcm = shortPcm,
            sampleRate = sr,
            sceneTexts = tenScenes,
        )
        assertEquals(10, sliced10.size)
        assertTrue(sliced10.all { (it.pcmBytes?.size ?: 0) > 0 && it.durationMs >= 1_100L })

        // Case 2: Heavily skewed word counts (1 word vs 24 words vs 1 word) in a 2.4s clip
        val skewedSamples = (sr * 2.4).toInt()
        val skewedPcm = ByteArray(skewedSamples * 2)
        val skewedBuf = ByteBuffer.wrap(skewedPcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until skewedSamples) {
            val t = i.toDouble() / sr.toDouble()
            skewedBuf.putShort(i * 2, (sin(2.0 * PI * 230.0 * t) * 12_000.0).toInt().toShort())
        }
        val skewedScenes = listOf(
            "Suno.",
            "Ek raat jab poora shehar so raha tha tab purane station par ek ajeeb si roshni chamki aur sab log dar kar bhaag gaye.",
            "Khatam.",
        )
        val slicedSkewed = com.example.ai.VoiceoverSynthesizer.splitContinuousPerformanceAtBreathValleys(
            fullPcm = skewedPcm,
            sampleRate = sr,
            sceneTexts = skewedScenes,
        )
        assertEquals(3, slicedSkewed.size)
        assertTrue(
            "Middle 24-word scene should receive the largest audio slice",
            slicedSkewed[1].pcmBytes!!.size > slicedSkewed[0].pcmBytes!!.size &&
                slicedSkewed[1].pcmBytes!!.size > slicedSkewed[2].pcmBytes!!.size,
        )
    }

    @Test
    fun hinglishMode_keepsCaptionsRomanizedAndRoutesVoiceoverToHindi() {
        VoicePersona.entries.forEach { persona ->
            val preview = persona.previewLine("Hinglish")
            val spoken = persona.spokenPreviewLine("Hinglish")
            assertFalse(
                "Hinglish display preview should stay Romanized: $preview",
                com.example.ai.AiStoryService.containsDevanagari(preview),
            )
            assertTrue(
                "Hinglish spoken preview should use Devanagari Hindi: $spoken",
                com.example.ai.AiStoryService.containsDevanagari(spoken),
            )
            assertEquals(persona.previewLine("Hindi"), spoken)
            assertEquals(persona.previewLine("English"), persona.spokenPreviewLine("English"))
        }

        val hinglishScene = EditableScene(
            narration = "Raat ke teen baje magic shuru hua.",
            voiceoverNarration = "रात के तीन बजे मैजिक शुरू हुआ।",
            visualKeyword = "night clock magic",
        )
        assertEquals(
            "रात के तीन बजे मैजिक शुरू हुआ।",
            hinglishScene.resolvedSpokenNarration("Hinglish"),
        )
        assertEquals(
            "Raat ke teen baje magic shuru hua.",
            hinglishScene.narration,
        )
        assertEquals(
            "Raat ke teen baje magic shuru hua.",
            hinglishScene.resolvedSpokenNarration("English"),
        )

        val fallbackScene = EditableScene(
            narration = "Ek naya safar shuru hota hai.",
            visualKeyword = "road sunrise",
        )
        assertEquals(
            "Ek naya safar shuru hota hai.",
            fallbackScene.resolvedSpokenNarration("Hinglish"),
        )

        val fastClitic = AnimatedCaptionEngine.estimateSpokenDurationUnits("hai")
        val contentWord = AnimatedCaptionEngine.estimateSpokenDurationUnits("kahani")
        assertTrue(
            "Fast Hinglish clitic ($fastClitic) should be shorter than content word ($contentWord)",
            fastClitic < contentWord,
        )
    }

    @Test
    fun videoUpgradeFeatures_respectQualityPositionVolumeAndCharacterAnchor() {
        assertEquals(720, com.example.data.ExportQuality.STANDARD.portraitWidth)
        assertEquals(24, com.example.data.ExportQuality.STANDARD.fps)
        assertEquals(1080, com.example.data.ExportQuality.HD.portraitWidth)
        assertEquals(30, com.example.data.ExportQuality.HD.fps)
        assertEquals(com.example.data.CaptionPosition.TOP, com.example.data.CaptionPosition.fromApi("top"))
        assertEquals(com.example.data.CaptionPosition.CENTER, com.example.data.CaptionPosition.fromApi("center"))
        assertEquals(com.example.data.CaptionPosition.BOTTOM, com.example.data.CaptionPosition.fromApi("unknown"))

        val scene = EditableScene(
            narration = "Rohan ran through the glowing forest.",
            visualKeyword = "boy running glowing forest",
        )
        val anchor = "12-year-old boy Rohan wearing a bright yellow raincoat and red sneakers"
        val prompt = SceneMediaFetcher.buildSceneArtworkPrompt(
            scene = scene,
            sceneIndex = 1,
            totalScenes = 5,
            storyTitle = "Lost in the Woods",
            isPortrait = true,
            style = VideoStyle.STORYBOOK,
            characterAnchor = anchor,
        )
        assertTrue(prompt.contains("Character consistency"))
        assertTrue(prompt.contains(anchor))

        // Zero music & SFX volume must leave voice PCM completely untouched
        val sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE
        val voice = ByteArray(sampleRate / 2 * 2)
        val buf = ByteBuffer.wrap(voice).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until voice.size / 2) {
            val s = (sin(2.0 * PI * 300.0 * i / sampleRate) * 6000.0).toInt().toShort()
            buf.putShort(i * 2, s)
        }
        val silentMix = StudioAudioMixer.mixWithDirectorAudio(
            voicePcm = voice,
            mood = BackgroundMusicMood.CINEMATIC,
            sfxCues = listOf(StudioAudioMixer.TimedSfxCue(sfxKeyword = "boom", startMs = 50L)),
            sampleRate = sampleRate,
            musicVolume = 0f,
            sfxVolume = 0f,
        )
        assertEquals(voice.size, silentMix.size)
        assertTrue(voice.contentEquals(silentMix))
    }

    @Test
    fun studioProVoiceOverUpgrades_masterDeEssEmotionAndLoudnessMatch() {
        // 1. Enum round-trips and safe defaults (Open-Source is default)
        assertEquals(com.example.data.VoiceEngineMode.OPEN_SOURCE, com.example.data.VoiceEngineMode.fromApi("unknown"))
        assertEquals(com.example.data.VoiceEngineMode.OPEN_SOURCE, com.example.data.VoiceEngineMode.fromApi("open_source"))
        assertEquals(com.example.data.VoiceEngineMode.STUDIO_PRO, com.example.data.VoiceEngineMode.fromApi("studio_pro"))
        assertEquals(com.example.data.VoiceEngineMode.OPEN_SOURCE, com.example.data.UserCreativePreferences().voiceEngineMode)
        assertEquals(com.example.data.VoiceEmotion.AUTO, com.example.data.VoiceEmotion.fromApi("invalid"))
        assertEquals(com.example.data.VoiceEmotion.DRAMATIC, com.example.data.VoiceEmotion.fromApi("dramatic"))

        // 2. Director prompt injects explicit VoiceEmotion acting direction
        val hypePrompt = com.example.ai.VoiceoverSynthesizer.buildDirectorTtsPrompt(
            transcript = "अब शुरू होता है असली जादू!",
            language = "Hindi",
            persona = VoicePersona.ENERGETIC,
            speechRate = 1.05f,
            genre = "facts",
            emotion = com.example.data.VoiceEmotion.EXCITED,
        )
        assertTrue(hypePrompt.contains("high-energy viral-reel excitement"))
        assertTrue(hypePrompt.contains("Vary vocal intensity naturally"))

        // 3. Punctuation acting normalization
        val cleaned = com.example.ai.VoiceoverSynthesizer.normalizeScriptPunctuationForActing(
            "रुको....ये  क्या   हुआ  ,सच में!"
        )
        assertEquals("रुको... ये क्या हुआ, सच में!", cleaned)

        // 4. Split-band dynamic de-esser reduces harsh 6.8 kHz sibilant energy without harming 250 Hz fundamentals
        val sr = StudioAudioMixer.MASTER_SAMPLE_RATE
        val n = sr / 2
        val harsh = FloatArray(n) { i -> (sin(2.0 * PI * 6800.0 * i / sr) * 0.45).toFloat() }
        val harshRmsBefore = kotlin.math.sqrt(harsh.map { it * it }.average()).toFloat()
        StudioAudioMixer.applyDynamicDeEsserInPlace(harsh, sr)
        val harshRmsAfter = kotlin.math.sqrt(harsh.map { it * it }.average()).toFloat()
        assertTrue(
            "De-esser must attenuate harsh 6.8 kHz sibilance (before=$harshRmsBefore, after=$harshRmsAfter)",
            harshRmsAfter < harshRmsBefore * 0.72f,
        )

        val vowel = FloatArray(n) { i -> (sin(2.0 * PI * 250.0 * i / sr) * 0.45).toFloat() }
        val vowelRmsBefore = kotlin.math.sqrt(vowel.map { it * it }.average()).toFloat()
        StudioAudioMixer.applyDynamicDeEsserInPlace(vowel, sr)
        val vowelRmsAfter = kotlin.math.sqrt(vowel.map { it * it }.average()).toFloat()
        assertTrue(
            "De-esser must leave 250 Hz vocal fundamentals untouched (before=$vowelRmsBefore, after=$vowelRmsAfter)",
            kotlin.math.abs(vowelRmsAfter - vowelRmsBefore) < 0.005f,
        )

        // 5. Upgraded masterVoicePcm preserves length and boosts quiet speech cleanly
        val quietPcm = ByteArray(n * 2)
        val qBuf = ByteBuffer.wrap(quietPcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
            qBuf.putShort(i * 2, (sin(2.0 * PI * 220.0 * i / sr) * 2800.0).toInt().toShort())
        }
        val mastered = StudioAudioMixer.masterVoicePcm(quietPcm, sr)
        assertEquals(quietPcm.size, mastered.size)
        val mBuf = ByteBuffer.wrap(mastered).order(ByteOrder.LITTLE_ENDIAN)
        var maxSample = 0
        var sumSq = 0.0
        for (i in 0 until n) {
            val s = mBuf.getShort(i * 2).toInt()
            maxSample = maxOf(maxSample, kotlin.math.abs(s))
            val f = s / 32768.0
            sumSq += f * f
        }
        val outRms = kotlin.math.sqrt(sumSq / n)
        assertTrue("Mastered voice must stay cleanly below clipping ($maxSample)", maxSample <= 32767)
        assertTrue("Mastered quiet voice should rise to broadcast loudness (rms=$outRms)", outRms > 0.10)

        // 6. Cross-half loudness matching lifts quieter second half cleanly
        val loudClip = SynthesizedAudioClip(
            pcmBytes = ByteArray(sr / 2 * 2).also { arr ->
                val b = ByteBuffer.wrap(arr).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until arr.size / 2) b.putShort(i * 2, (sin(2.0 * PI * 220.0 * i / sr) * 10000.0).toInt().toShort())
            },
            sampleRate = sr,
            channelCount = 1,
            durationMs = 500L,
        )
        val softClip = SynthesizedAudioClip(
            pcmBytes = ByteArray(sr / 2 * 2).also { arr ->
                val b = ByteBuffer.wrap(arr).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until arr.size / 2) b.putShort(i * 2, (sin(2.0 * PI * 220.0 * i / sr) * 8000.0).toInt().toShort())
            },
            sampleRate = sr,
            channelCount = 1,
            durationMs = 500L,
        )
        val matched = com.example.ai.VoiceoverSynthesizer.matchBatchLoudness(listOf(loudClip), listOf(softClip))
        val matchedBuf = ByteBuffer.wrap(matched.first().pcmBytes!!).order(ByteOrder.LITTLE_ENDIAN)
        val softBuf = ByteBuffer.wrap(softClip.pcmBytes!!).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(
            "Loudness matcher should raise softer second half toward first half",
            kotlin.math.abs(matchedBuf.getShort(sr / 8 * 2).toInt()) > kotlin.math.abs(softBuf.getShort(sr / 8 * 2).toInt()),
        )
    }

    @Test
    fun pipelineResilience_jsonExtractionQualityLadderAndFriendlyErrors() {
        // 1. Fenced + preamble JSON extraction
        val rawFenced = "Here is your story:\n```json\n{\"title\":\"Magic Night\",\"genre\":\"horror\",\"scenes\":[{\"narration\":\"Raat ko darwaza khula.\",\"voiceover_narration\":\"रात को दरवाज़ा खुला।\",\"visual_keyword\":\"creaky door night\"}]}\n```\nEnjoy!"
        val extracted = com.example.ai.AiStoryService.extractJsonObject(rawFenced)
        assertTrue(extracted.startsWith("{") && extracted.endsWith("}"))
        val story = com.example.ai.AiStoryService().parseGeneratedStoryJson(
            jsonString = rawFenced,
            cleanedInput = "Magic Night",
            mode = com.example.data.GenerationMode.TEXT_TO_VIDEO,
            language = "Hinglish",
            maxScenes = 5,
        )
        assertEquals("Magic Night", story.title)
        assertEquals(1, story.scenes.size)
        assertEquals("Raat ko darwaza khula.", story.scenes[0].narration)
        assertEquals("रात को दरवाज़ा खुला।", story.scenes[0].voiceoverNarration)

        // 2. Missing scenes throws descriptive incomplete error
        var missingScenesMsg = ""
        try {
            com.example.ai.AiStoryService().parseGeneratedStoryJson(
                jsonString = """{"title":"Oops"}""",
                cleanedInput = "Oops",
                mode = com.example.data.GenerationMode.TEXT_TO_VIDEO,
                language = "Hindi",
                maxScenes = 5,
            )
        } catch (e: Exception) {
            missingScenesMsg = e.message.orEmpty()
        }
        assertTrue(missingScenesMsg.contains("incomplete", ignoreCase = true))

        // 3. Export quality fallback ladder (16-pixel aligned)
        val renderer = com.example.ai.OnDeviceMp4Renderer()
        val hdPortrait = renderer.buildRenderQualityTiers(com.example.data.ExportQuality.HD, isPortrait = true)
        assertEquals(3, hdPortrait.size)
        assertEquals(1080, hdPortrait[0].width)
        assertEquals(1920, hdPortrait[0].height)
        assertEquals(720, hdPortrait[1].width)
        assertEquals(1280, hdPortrait[1].height)
        assertEquals(544, hdPortrait[2].width)
        assertEquals(960, hdPortrait[2].height)

        val stdLandscape = renderer.buildRenderQualityTiers(com.example.data.ExportQuality.STANDARD, isPortrait = false)
        assertEquals(2, stdLandscape.size)
        assertEquals(1280, stdLandscape[0].width)
        assertEquals(720, stdLandscape[0].height)
        assertEquals(960, stdLandscape[1].width)
        assertEquals(544, stdLandscape[1].height)

        // 4. Specific actionable error messages instead of blind generic fallback
        val errAppCheck = com.example.ui.ReelCraftViewModel.formatFriendlyPipelineError(
            IllegalStateException("HTTP 403 App Check token rejected")
        )
        assertTrue(errAppCheck.contains("verification", ignoreCase = true))

        val errCodec = com.example.ui.ReelCraftViewModel.formatFriendlyPipelineError(
            IllegalStateException("Video encoding failed across available codecs")
        )
        assertTrue(errCodec.contains("encoder", ignoreCase = true))

        val errScenes = com.example.ui.ReelCraftViewModel.formatFriendlyPipelineError(
            IllegalStateException(missingScenesMsg)
        )
        assertTrue(errScenes.contains("scenes", ignoreCase = true))

        val errUnknown = com.example.ui.ReelCraftViewModel.formatFriendlyPipelineError(
            UnsupportedOperationException("boom")
        )
        assertTrue(errUnknown.contains("UnsupportedOperationException"))
    }

    @Test
    fun ttsModelCandidatesAndDiagnosticsRecorderWork() {
        val candidates = com.example.ai.TTS_MODEL_CANDIDATES
        assertEquals("gemini-3.8-flash-tts", candidates.first())
        assertTrue(candidates.contains("gemini-3.8-flash-lite-tts"))
        assertEquals("gemini-3.1-flash-tts-preview", candidates.last())

        val diag = com.example.diagnostics.BideoDiagnostics
        diag.clear()
        assertEquals("No recent errors recorded.", diag.buildReportText())

        repeat(35) { idx ->
            diag.record(stage = "Stage$idx", message = "Event $idx", detail = "detail-$idx")
        }
        val entries = diag.getRecentEntries()
        assertEquals(30, entries.size)
        assertEquals("Stage34", entries.first().stage)
        assertEquals("Stage5", entries.last().stage)

        diag.recordError(
            stage = "Voiceover",
            throwable = IllegalStateException("model retired", IllegalArgumentException("HTTP 404")),
            extraMessage = "gemini-3.1-flash-tts-preview",
        )
        val report = diag.buildReportText()
        assertTrue(report.contains("Voiceover"))
        assertTrue(report.contains("gemini-3.1-flash-tts-preview"))
        assertTrue(report.contains("model retired"))
        assertTrue(report.contains("HTTP 404"))

        diag.clear()
        assertTrue(diag.getRecentEntries().isEmpty())
    }

    @Test
    fun voiceGenderLock_isConsistentAcrossEveryPersonaAndEngine() {
        val expectedFemaleGeminiVoices = setOf("Aoede", "Kore")
        val expectedMaleGeminiVoices = setOf("Charon", "Puck", "Fenrir")

        for (persona in VoicePersona.entries) {
            if (persona.isFemale) {
                assertEquals("Female", persona.genderLabel)
                assertTrue(
                    "Female persona $persona must use female Gemini voice",
                    persona.geminiVoiceName in expectedFemaleGeminiVoices,
                )
            } else {
                assertEquals("Male", persona.genderLabel)
                assertTrue(
                    "Male persona $persona must use male Gemini voice",
                    persona.geminiVoiceName in expectedMaleGeminiVoices,
                )
            }

            for (lang in listOf("Hindi", "Hinglish", "English")) {
                val spaces = com.example.ai.OpenSourceStudioTtsClient.selectSpacesForRequest(lang, persona)
                val expectedRepos = if (lang.equals("English", ignoreCase = true)) {
                    listOf("hexgrad/kokoro", "ai4bharat/indic-parler-tts")
                } else {
                    listOf("ai4bharat/indic-parler-tts", "hexgrad/kokoro", "leonelhs/kokoro-tts-hindi")
                }
                assertEquals(
                    "Open-source TTS must only use gender-locked engines (never un-cloned Chatterbox)",
                    expectedRepos,
                    spaces.map { it.repoName },
                )

                val parlerDesc = com.example.ai.OpenSourceStudioTtsClient.buildIndicParlerDescription(
                    language = lang,
                    persona = persona,
                    speechRate = 1.0f,
                    genre = "facts",
                )
                val expectedParlerGender = if (persona.isFemale) "female speaker" else "male speaker"
                assertTrue(
                    "Indic Parler description for $persona ($lang) must specify $expectedParlerGender",
                    parlerDesc.contains(expectedParlerGender),
                )

                val kokoroVoice = com.example.ai.OpenSourceStudioTtsClient.resolveKokoroVoice(lang, persona)
                val isFemaleKokoro = kokoroVoice.startsWith("hf_") || kokoroVoice.startsWith("af_") || kokoroVoice.startsWith("bf_")
                assertEquals(
                    "Kokoro voice $kokoroVoice for $persona ($lang) must match gender",
                    persona.isFemale,
                    isFemaleKokoro,
                )

                val prompt = com.example.ai.VoiceoverSynthesizer.buildDirectorTtsPrompt(
                    transcript = "Ek kahani shuru hoti hai.",
                    language = lang,
                    persona = persona,
                    speechRate = 1.0f,
                    genre = "facts",
                )
                val expectedGenderToken = if (persona.isFemale) "FEMALE" else "MALE"
                assertTrue(
                    "Prompt for $persona ($lang) must lock $expectedGenderToken voice",
                    prompt.contains("consistent $expectedGenderToken voice actor"),
                )
                assertTrue(
                    "Prompt for $persona ($lang) must include voice name ${persona.geminiVoiceName}",
                    prompt.contains("(${persona.geminiVoiceName})"),
                )
                assertTrue(prompt.contains("NEVER switch gender"))
            }
        }
    }

    @Test
    fun previewCacheKey_sharesHindiAndHinglishAndSeparatesEngineAndPersona() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val synth = com.example.ai.VoiceoverSynthesizer(context)

        val hiKey = synth.normalizedPreviewKey(
            VoicePersona.STORYTELLER,
            "Hindi",
            com.example.data.VoiceEngineMode.OPEN_SOURCE,
        )
        val hinglishKey = synth.normalizedPreviewKey(
            VoicePersona.STORYTELLER,
            "Hinglish",
            com.example.data.VoiceEngineMode.OPEN_SOURCE,
        )
        val enKey = synth.normalizedPreviewKey(
            VoicePersona.STORYTELLER,
            "English",
            com.example.data.VoiceEngineMode.OPEN_SOURCE,
        )
        val cloudKey = synth.normalizedPreviewKey(
            VoicePersona.STORYTELLER,
            "Hindi",
            com.example.data.VoiceEngineMode.STUDIO_PRO,
        )
        val femaleKey = synth.normalizedPreviewKey(
            VoicePersona.WARM_FEMALE,
            "Hindi",
            com.example.data.VoiceEngineMode.OPEN_SOURCE,
        )

        assertEquals("Hindi and Hinglish must reuse the exact same instant preview file", hiKey, hinglishKey)
        assertTrue(hiKey != enKey)
        assertTrue(hiKey != cloudKey)
        assertTrue(hiKey != femaleKey)
        assertFalse(synth.hasCachedPreview(VoicePersona.STORYTELLER, "Hindi", com.example.data.VoiceEngineMode.OPEN_SOURCE))
    }

    @Test
    fun onDeviceSupertonicEngine_speakerIdsStayGenderLockedAndPcmConversionIsAccurate() {
        // 1. The bundled voice.bin preset table splits cleanly into 5 female and 5 male speakers.
        assertEquals(listOf(0, 1, 2, 3, 4), com.example.ai.OfflineSupertonicTtsEngine.FEMALE_SUPERTONIC_SIDS)
        assertEquals(listOf(5, 6, 7, 8, 9), com.example.ai.OfflineSupertonicTtsEngine.MALE_SUPERTONIC_SIDS)

        // 2. Every persona resolves to a distinct preset of its own gender, so "Atlas" is never a
        //    female take and two personas never share the identical timbre.
        val assigned = VoicePersona.entries.map { persona ->
            val sid = com.example.ai.OfflineSupertonicTtsEngine.resolveSupertonicSid(persona)
            assertTrue("Persona $persona fell outside the 10 bundled presets: $sid", sid in 0..9)
            assertEquals(
                "Persona $persona must speak with a ${persona.genderLabel} preset",
                persona.isFemale,
                com.example.ai.OfflineSupertonicTtsEngine.isFemaleSpeaker(sid),
            )
            sid
        }
        assertEquals("Each persona needs its own studio voice", VoicePersona.entries.size, assigned.distinct().size)

        // 3. PCM conversion clamps and stays little-endian 16-bit.
        val pcm = com.example.ai.OfflineSupertonicTtsEngine.floatSamplesToPcm16Le(floatArrayOf(0f, 1.0f, -1.0f, 1.5f))
        assertEquals(8, pcm.size)
        val bb = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, bb.getShort(0).toInt())
        assertEquals(32767, bb.getShort(2).toInt())
        assertEquals(-32767, bb.getShort(4).toInt())
        assertEquals(32767, bb.getShort(6).toInt())
    }

    @Test
    fun onDeviceSupertonicEngine_recordsShortScriptsAsOneContinuousTakeAndStaysAboveTheQualityFloor() {
        // 1. Flow-matching steps must stay at the measured quality plateau; dropping back to the old
        //    5-step setting reintroduces the high-frequency buzz that makes the voice sound synthetic.
        assertEquals(10, com.example.ai.OfflineSupertonicTtsEngine.SUPERTONIC_NUM_STEPS)

        // 2. A multi-scene script inside the budget is eligible for the single continuous take.
        val scenes = listOf(
            "रात में अचानक मैजिक हुआ",
            "पूरा शहर एक पल के लिए रुक गया",
            "अब तुम्हारा वक़्त मेरा है।",
        )
        assertTrue(com.example.ai.OfflineSupertonicTtsEngine.continuousTakeFits(scenes))

        // 3. One scene has nothing to join, and an over-long script must stay on line-by-line so a
        //    single take never grows past the memory and wait-time budget.
        assertFalse(com.example.ai.OfflineSupertonicTtsEngine.continuousTakeFits(listOf("सिर्फ एक ही दृश्य")))
        assertFalse(com.example.ai.OfflineSupertonicTtsEngine.continuousTakeFits(emptyList()))
        val tooLong = List(31) { "यह दृश्य जानबूझकर लंबा लिखा गया है ताकि शब्द सीमा पार हो जाए" }
        assertFalse(com.example.ai.OfflineSupertonicTtsEngine.continuousTakeFits(tooLong))

        // 4. Every beat is forced onto sentence punctuation so the model hears a real pause instead
        //    of running one scene's last word into the next scene's first word.
        val script = com.example.ai.OfflineSupertonicTtsEngine.buildContinuousScript(scenes)
        assertEquals("रात में अचानक मैजिक हुआ. पूरा शहर एक पल के लिए रुक गया. अब तुम्हारा वक़्त मेरा है।", script)
        assertEquals(
            "Dramatic beats keep their own mark",
            "रुक जाओ! आगे बढ़ो.",
            com.example.ai.OfflineSupertonicTtsEngine.buildContinuousScript(listOf("रुक जाओ!", "आगे बढ़ो")),
        )
    }

    @Test
    fun voiceEmotion_profilesReshapeThePerformanceWhileAutoStaysNeutral() {
        val emotions = listOf(
            com.example.data.VoiceEmotion.AUTO,
            com.example.data.VoiceEmotion.CINEMATIC,
            com.example.data.VoiceEmotion.DRAMATIC,
            com.example.data.VoiceEmotion.EXCITED,
            com.example.data.VoiceEmotion.INTIMATE,
        )
        val profiles = emotions.map { com.example.ai.OfflineSupertonicTtsEngine.emotionPerformance(it) }
        assertEquals("Every emotion must sound like a different performance", emotions.size, profiles.distinct().size)

        // 1. AUTO is a documented no-op: no cue, no pace shift, no colour, no room.
        val auto = profiles.first()
        assertEquals("", auto.beatCue)
        assertEquals(1.0f, auto.paceAdjust, 0.0001f)
        assertEquals(0f, auto.warmthDb, 0.0001f)
        assertEquals(0f, auto.presenceDb, 0.0001f)
        assertEquals(0f, auto.airDb, 0.0001f)
        assertEquals(0f, auto.roomWet, 0.0001f)

        // 2. Everything stays inside safe, transparent bounds for a phone speaker under BGM.
        for (profile in profiles) {
            assertTrue("pace out of bounds: $profile", profile.paceAdjust in 0.90f..1.10f)
            assertTrue("room out of bounds: $profile", profile.roomWet in 0f..0.20f)
            assertTrue("decay out of bounds: $profile", profile.roomDecayMs in 0..2_000)
            assertTrue("EQ out of bounds: $profile", kotlin.math.abs(profile.warmthDb) <= 4f)
            assertTrue("EQ out of bounds: $profile", kotlin.math.abs(profile.presenceDb) <= 4f)
            assertTrue("EQ out of bounds: $profile", kotlin.math.abs(profile.airDb) <= 4f)
        }

        // 3. The grave emotions breathe slower and carry the "..." beat cue; excitement stays dry and quick.
        assertEquals("...", com.example.ai.OfflineSupertonicTtsEngine.emotionPerformance(com.example.data.VoiceEmotion.CINEMATIC).beatCue)
        assertEquals("...", com.example.ai.OfflineSupertonicTtsEngine.emotionPerformance(com.example.data.VoiceEmotion.DRAMATIC).beatCue)
        assertEquals(",", com.example.ai.OfflineSupertonicTtsEngine.emotionPerformance(com.example.data.VoiceEmotion.INTIMATE).beatCue)
        assertEquals("", com.example.ai.OfflineSupertonicTtsEngine.emotionPerformance(com.example.data.VoiceEmotion.EXCITED).beatCue)
        assertTrue(
            "Dramatic must read slower than excited",
            com.example.ai.OfflineSupertonicTtsEngine.emotionPerformance(com.example.data.VoiceEmotion.DRAMATIC).paceAdjust <
                com.example.ai.OfflineSupertonicTtsEngine.emotionPerformance(com.example.data.VoiceEmotion.EXCITED).paceAdjust,
        )
        assertTrue(
            "Excited must be the brightest profile",
            com.example.ai.OfflineSupertonicTtsEngine.emotionPerformance(com.example.data.VoiceEmotion.EXCITED).airDb >
                com.example.ai.OfflineSupertonicTtsEngine.emotionPerformance(com.example.data.VoiceEmotion.DRAMATIC).airDb,
        )
    }

    @Test
    fun voiceEmotion_beatCuesRePunctuateBeatsWithoutTouchingIntentOrTheFinalBeat() {
        val cinematic = com.example.data.VoiceEmotion.CINEMATIC
        val engine = com.example.ai.OfflineSupertonicTtsEngine

        assertEquals("रुक जाओ...", engine.withEmotionBeatCue("रुक जाओ", cinematic, isFinalBeat = false))
        assertEquals("रुक जाओ...", engine.withEmotionBeatCue("रुक जाओ।", cinematic, isFinalBeat = false))
        // The writer's own intent survives, and the last beat of the video still lands on a full stop.
        assertEquals("रुक जाओ!", engine.withEmotionBeatCue("रुक जाओ!", cinematic, isFinalBeat = false))
        assertEquals("क्या यह सच है?", engine.withEmotionBeatCue("क्या यह सच है?", cinematic, isFinalBeat = false))
        assertEquals("रुक जाओ.", engine.withEmotionBeatCue("रुक जाओ", cinematic, isFinalBeat = true))
        assertEquals("रुक जाओ।", engine.withEmotionBeatCue("रुक जाओ।", cinematic, isFinalBeat = true))
        assertEquals("आराम से.", engine.withEmotionBeatCue("  आराम से  ", cinematic, isFinalBeat = true))

        // Auto never rewrites anything beyond guaranteeing a stop.
        assertEquals(
            "धीरे चलो.",
            engine.withEmotionBeatCue("धीरे चलो", com.example.data.VoiceEmotion.AUTO, isFinalBeat = false),
        )

        // Full script: cue on every beat except the last, one paragraph.
        assertEquals(
            "पहला दृश्य... दूसरा दृश्य... तीसरा दृश्य।",
            engine.buildContinuousScript(listOf("पहला दृश्य", "दूसरा दृश्य", "तीसरा दृश्य।"), cinematic),
        )
    }

    @Test
    fun emotionColour_keepsLengthAndLevelWhileFillingTheRoomTail() {
        val rate = StudioAudioMixer.MASTER_SAMPLE_RATE
        // 0.35 s of 220 Hz voice followed by 0.65 s of true digital silence.
        val voiced = (rate * 0.35).toInt()
        val total = rate
        val pcm = ByteArray(total * 2)
        val buf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until total) {
            val v = if (i < voiced) (sin(2.0 * PI * i / (rate / 220.0)) * 0.30).toFloat() else 0f
            buf.putShort((v * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        }

        // 1. A neutral profile must be a literal no-op, so AUTO pays nothing and never drifts.
        val neutral = StudioAudioMixer.applyEmotionColour(pcm, rate, 0f, 0f, 0f, 0f, 0)
        assertTrue("Neutral emotion colour changed the audio", pcm.contentEquals(neutral))

        // 2. The cinematic profile keeps the byte length, never clips and lifts the silent tail
        //    (that is the room), while holding the overall level inside a few dB.
        val coloured = StudioAudioMixer.applyEmotionColour(pcm, rate, warmthDb = 1.6f, presenceDb = 0.4f, airDb = -0.8f, roomWet = 0.10f, roomDecayMs = 900)
        assertEquals(pcm.size, coloured.size)
        val cb = ByteBuffer.wrap(coloured).order(ByteOrder.LITTLE_ENDIAN)
        var dryTail = 0.0
        var wetTail = 0.0
        var colouredActive = 0.0
        var inputActive = 0.0
        for (i in 0 until total) {
            val s = cb.getShort(i * 2) / 32768f
            val input = (buf.getShort(i * 2) / 32768f).toDouble()
            assertTrue("emotion colour clipped a sample", s.isFinite() && s >= -1f && s <= 1f)
            if (i >= voiced) {
                dryTail += input * input
                wetTail += s.toDouble() * s
            } else {
                colouredActive += s.toDouble() * s
                inputActive += input * input
            }
        }
        assertTrue("Room tail never appeared", wetTail > dryTail * 5.0)
        val levelRatio = kotlin.math.sqrt(colouredActive / inputActive)
        assertTrue("Emotion colour moved the level too far: $levelRatio", levelRatio in 0.6..1.7)
    }

    @Test
    fun bundledVoicePack_isStagedIntoApkAssetsSoAFreshInstallNeedsNoDownload() {
        // The Gradle task owns the asset folder name, the engine owns the path it opens. This test is
        // the seam between them: it reads the merged assets the APK is actually packaged from.
        val staged = java.io.File(
            "build/intermediates/assets/debug/mergeDebugAssets",
            com.example.ai.OfflineSupertonicTtsEngine.ASSET_DIR,
        )
        org.junit.Assume.assumeTrue(
            "Run :app:assembleDebug without -PskipVoiceAssets=true to verify the packaged voice pack",
            staged.isDirectory,
        )

        assertEquals(
            com.example.ai.SUPERTONIC_PACK_ASSET_FILES.sorted(),
            (staged.list()?.toList() ?: emptyList()).sorted(),
        )
        // Guard against an empty/stub staging step shipping a "voice" that is 0 bytes.
        assertTrue(staged.resolve("text_encoder.int8.onnx").length() > 30_000_000L)
        assertTrue(staged.resolve("vocoder.int8.onnx").length() > 20_000_000L)
        assertTrue(staged.resolve("LICENSE").length() > 100L)

        // The pack ships deflated inside the APK (that is ~20 MB off the download), so its assets have
        // no openFd length to read and the progress label falls back to these pinned byte sizes.
        assertEquals(
            com.example.ai.SUPERTONIC_PACK_SIZE_BYTES,
            com.example.ai.SUPERTONIC_PACK_ASSET_FILES.associateWith { staged.resolve(it).length() },
        )
    }

    @Test
    fun onDeviceVoiceRouting_andHealthGuardAndSeamlessBgmLoopCrossfade() {
        // 1. Only language codes Supertonic actually accepts are sent — an unknown code makes
        //    sherpa-onnx return zero samples, which is exactly how Hindi broke on Kokoro.
        assertEquals("hi", com.example.ai.OfflineSupertonicTtsEngine.resolveLanguageCode("Hindi"))
        assertEquals("hi", com.example.ai.OfflineSupertonicTtsEngine.resolveLanguageCode("Hinglish"))
        assertEquals("en", com.example.ai.OfflineSupertonicTtsEngine.resolveLanguageCode("English"))
        assertEquals("en", com.example.ai.OfflineSupertonicTtsEngine.resolveLanguageCode(""))
        assertTrue(
            "Every routed code must exist in the model vocabulary",
            setOf("hi", "en").all { it in SUPERTONIC_SUPPORTED_LANGS },
        )

        // 2. The engine config points at the seven bundled files and keeps 2 CPU threads for INT8 stability
        val packDir = java.io.File("/data/voices/supertonic3")
        val modelConfig = com.example.ai.OfflineSupertonicTtsEngine.supertonicModelConfigFor(packDir)
        assertEquals(2, modelConfig.numThreads)
        assertEquals("cpu", modelConfig.provider)
        assertEquals("/data/voices/supertonic3/duration_predictor.int8.onnx", modelConfig.supertonic.durationPredictor)
        assertEquals("/data/voices/supertonic3/text_encoder.int8.onnx", modelConfig.supertonic.textEncoder)
        assertEquals("/data/voices/supertonic3/vector_estimator.int8.onnx", modelConfig.supertonic.vectorEstimator)
        assertEquals("/data/voices/supertonic3/vocoder.int8.onnx", modelConfig.supertonic.vocoder)
        assertEquals("/data/voices/supertonic3/tts.json", modelConfig.supertonic.ttsJson)
        assertEquals("/data/voices/supertonic3/unicode_indexer.bin", modelConfig.supertonic.unicodeIndexer)
        assertEquals("/data/voices/supertonic3/voice.bin", modelConfig.supertonic.voiceStyle)

        // 3. INT8 corruption guard catches NaN, rail-pinned ±1.0 static, silence, and DC latch
        val healthySine = FloatArray(1600) { i -> (sin(2.0 * PI * 240.0 * i / 24_000.0) * 0.35).toFloat() }
        val allNan = FloatArray(1600) { Float.NaN }
        val railStatic = FloatArray(1600) { if (it % 2 == 0) 1.0f else -1.0f }
        val silent = FloatArray(1600) { 0f }
        val dcLatched = FloatArray(1600) { 0.55f }
        assertTrue(com.example.ai.OfflineSupertonicTtsEngine.isHealthyGeneratedAudio(healthySine))
        assertFalse(com.example.ai.OfflineSupertonicTtsEngine.isHealthyGeneratedAudio(allNan))
        assertFalse(com.example.ai.OfflineSupertonicTtsEngine.isHealthyGeneratedAudio(railStatic))
        assertFalse(com.example.ai.OfflineSupertonicTtsEngine.isHealthyGeneratedAudio(silent))
        assertFalse(com.example.ai.OfflineSupertonicTtsEngine.isHealthyGeneratedAudio(dcLatched))

        // 4. NaN-safe PCM conversion emits 0 for non-finite values
        val nanPcm = com.example.ai.OfflineSupertonicTtsEngine.floatSamplesToPcm16Le(floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY))
        val nbb = ByteBuffer.wrap(nanPcm).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, nbb.getShort(0).toInt())
        assertEquals(0, nbb.getShort(2).toInt())

        // 5. BGM loop crossfade blends smoothly across the loop seam with zero hard jump
        val sr = 8_000
        val bgmSamples = sr * 2 // 2s track (loopCrossfade = 0.4s -> loopSpan = 1.6s)
        val bgmPcm = ByteArray(bgmSamples * 2)
        val bgmBuf = ByteBuffer.wrap(bgmPcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until bgmSamples) {
            val s = (sin(2.0 * PI * 110.0 * i / sr) * 18_000.0).toInt().toShort()
            bgmBuf.putShort(i * 2, s)
        }
        val voiceSamples = sr * 4 // 4s voice so BGM loops cleanly twice
        val silentVoice = ByteArray(voiceSamples * 2)
        val mixed = StudioAudioMixer.mixWithDirectorAudio(
            voicePcm = silentVoice,
            mood = BackgroundMusicMood.CINEMATIC,
            sfxCues = listOf(StudioAudioMixer.TimedSfxCue(sfxKeyword = "boom", startMs = 200L, gainLinear = 0.9f)),
            sampleRate = sr,
            bgmPcmBytes = bgmPcm,
            musicVolume = 0.70f,
            sfxVolume = 1.0f,
        )
        assertEquals(silentVoice.size, mixed.size)
        val mBuf = ByteBuffer.wrap(mixed).order(ByteOrder.LITTLE_ENDIAN)
        val loopSpanIdx = (sr * 1.6).toInt()
        var maxSeamDelta = 0
        for (i in (loopSpanIdx - 8)..(loopSpanIdx + 8)) {
            val delta = kotlin.math.abs(mBuf.getShort(i * 2).toInt() - mBuf.getShort((i - 1) * 2).toInt())
            if (delta > maxSeamDelta) maxSeamDelta = delta
        }
        assertTrue("BGM loop seam must transition smoothly without a click (delta=$maxSeamDelta)", maxSeamDelta < 600)
        var maxPeak = 0
        for (i in 0 until voiceSamples) {
            val a = kotlin.math.abs(mBuf.getShort(i * 2).toInt())
            if (a > maxPeak) maxPeak = a
        }
        assertTrue("Mix must preserve clean headroom without hard clipping ($maxPeak)", maxPeak < 32_000)
    }
}
