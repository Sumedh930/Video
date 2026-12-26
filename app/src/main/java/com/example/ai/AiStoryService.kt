package com.example.ai

import android.util.Log
import com.example.data.EditingBlueprint
import com.example.data.GenerationMode
import com.example.data.VideoLength
import com.example.data.VideoStyle
import com.example.diagnostics.BideoDiagnostics
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "AiStoryService"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class StoryScene(
    val narration: String,
    val voiceoverNarration: String = "",
    val visualKeyword: String,
    val fallbackKeyword: String = "",
    val visualPrompt: String = "",
    val bgStartHex: String,
    val bgEndHex: String,
    val visualType: String = "stock",
    val cameraMotion: String = "slow_zoom_in",
    val sfxKeyword: String? = null,
    val sfxTiming: String = "start",
)

data class GeneratedStory(
    val title: String,
    val scenes: List<StoryScene>,
    val editingBlueprint: EditingBlueprint = EditingBlueprint(),
)

class AiStoryService {

    private val storySchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Short catchy title for the video"),
            "genre" to Schema.string(
                description = "Detected topic mood/genre: one of 'action', 'cartoon', 'horror', 'facts', 'motivational', or 'comedy'"
            ),
            "color_grade" to Schema.string(
                description = "Topic-matched color grade: one of 'cinematic_contrast', 'vibrant', 'dark_cold', 'warm_golden', or 'natural'"
            ),
            "transition_type" to Schema.string(
                description = "Topic-matched scene transition: one of 'fade', 'wipeleft', 'slideup', 'radial', 'fadeblack', or 'none'"
            ),
            "bgm_mood_hint" to Schema.string(
                description = "Short BGM vibe label matching genre (e.g., 'epic action', 'playful cartoon', 'dark horror drone', 'tech lofi', 'emotional piano', 'quirky comedy')"
            ),
            "visual_style_bible" to Schema.string(
                description = "One concise English sentence defining consistent character look, color palette, and setting across all scenes"
            ),
            "character_anchor" to Schema.string(
                description = "Fixed concise English character bible describing the recurring main character's exact face, age, hair, outfit, and colors (kept IDENTICAL across every scene); empty string '' if there is no recurring character"
            ),
            "scenes" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "narration" to Schema.string(
                            description = "Short punchy beat (6-11 words) representing ONE clear visual moment (in Hinglish Roman script when language is Hinglish, shown as script and on-screen subtitles/captions)"
                        ),
                        "voiceover_narration" to Schema.string(
                            description = "Word-for-word spoken Hindi (Devanagari script) equivalent of 'narration' ONLY when language is Hinglish (e.g. for 'Raat ke teen baje magic shuru hua', output 'रात के तीन बजे मैजिक शुरू हुआ'); empty string '' when language is Hindi or English"
                        ),
                        "visual_prompt" to Schema.string(
                            description = "Detailed 18-30 word English film-still prompt LITERALLY illustrating the exact nouns, character, and action spoken in THIS narration line (translate Hindi/Hinglish spoken words into exact visual objects), consistent with visual_style_bible, zero text or watermarks"
                        ),
                        "visual_keyword" to Schema.string(
                            description = "2-4 concrete English photo search words naming the EXACT literal object, character, or action spoken in this narration (unique per scene, never abstract words)"
                        ),
                        "fallback_keyword" to Schema.string(
                            description = "1-2 pure concrete English subject nouns ONLY (no adjectives, e.g. 'wall clock', 'rainy street', 'astronaut', 'blue robot') matching the main spoken word"
                        ),
                        "visual_type" to Schema.string(
                            description = "Routing hint: 'pop_culture' for superheroes/movies/cartoons/anime/celebrities/games, 'stock' for real-world scenes/nature/tech/facts, or 'ai_scene' for imaginary battles/fantasy scenes"
                        ),
                        "camera_motion" to Schema.string(
                            description = "Per-scene camera movement matching the beat: 'punch_zoom', 'slow_zoom_in', 'slow_zoom_out', 'pan_right', or 'shake'"
                        ),
                        "sfx_keyword" to Schema.string(
                            description = "Short SFX cue matching the beat (e.g. 'explosion boom', 'whoosh transition', 'cartoon pop', 'heartbeat', 'ui click', 'cinematic riser', or 'none')"
                        ),
                        "sfx_timing" to Schema.string(
                            description = "When the SFX hits during this scene: 'start' or 'middle'"
                        ),
                        "bg_start_hex" to Schema.string(
                            description = "Rich dark hex color like #162238 matching the scene mood"
                        ),
                        "bg_end_hex" to Schema.string(
                            description = "Complementary dark hex color like #2E1F47 matching the scene mood"
                        ),
                    )
                ),
                description = "Tight sequential visual beats where each beat matches one spoken visual moment",
            ),
        )
    )

    private fun buildConfig(level: ThinkingLevel, temperatureValue: Float) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = storySchema
        maxOutputTokens = 8192
        temperature = temperatureValue
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun buildTextConfig(level: ThinkingLevel, temperatureValue: Float) = generationConfig {
        maxOutputTokens = 1024
        temperature = temperatureValue
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun buildTopicModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = buildConfig(level, temperatureValue = 0.8f),
            systemInstruction = content {
                text(
                    "You are an award-winning short-form AI Video Director & Editor who adapts pacing, color grading, camera motion, transitions, and sound effects to the topic genre, while synchronizing visuals WORD-FOR-WORD with narration. " +
                        "FIRST detect the topic 'genre' ('action', 'cartoon', 'horror', 'facts', 'motivational', or 'comedy') and choose matching 'color_grade' ('cinematic_contrast', 'vibrant', 'dark_cold', 'warm_golden', 'natural') and 'transition_type' ('radial'/'wipeleft' for action, 'slideup'/'fade' for cartoon, 'fadeblack' for horror, 'wipeleft' for facts, 'fade' for motivational, 'none' hard jump cuts for comedy). " +
                        "Expand even a 2-3 word topic into a gripping spoken story matching the requested scene count, word range, and visual style. " +
                        "If language is Hindi, write 'narration' in natural, expressive Devanagari Hindi and leave 'voiceover_narration' as empty string ''. " +
                        "If language is Hinglish, write 'narration' in natural, conversational Indian Hinglish using clean Roman English letters (e.g. 'Raat ke teen baje achanak darwaza khula', mixing everyday Hindi and English naturally — NEVER Devanagari script in 'narration') so script and captions stay in crisp Hinglish, AND ALSO write 'voiceover_narration' as the EXACT parallel Devanagari Hindi spoken line matching 'narration' word-for-word (transliterating Roman Hindi words to pure Devanagari and common English loanwords into natural Hindi Devanagari phonetics, e.g. 'रात के तीन बजे अचानक दरवाज़ा खुला', so the audio voiceover speaks pure natural Hindi). " +
                        "If language is English, write 'narration' in vivid, natural English and leave 'voiceover_narration' as empty string ''. " +
                        "STRICT WORD-TO-VISUAL & DIRECTOR RULES (CRITICAL): " +
                        "1. Keep each scene's 'narration' short and focused on ONE single visual beat (6-10 words) so the visual cuts right as the spoken subject changes. " +
                        "2. Write 'visual_style_bible' and 'character_anchor' in English so main characters' exact face, hair, outfit, colors, and world stay 100% consistent across all scenes. " +
                        "3. For EVERY scene, 'visual_prompt' MUST literally depict the EXACT words spoken in that scene's narration (translate Hindi/Hinglish into exact visual objects; zero text or watermarks). " +
                        "4. Write a distinct 2-4 word concrete English 'visual_keyword' AND a 1-2 word pure-noun 'fallback_keyword' literally naming the main spoken subject of that beat, plus accurate 'visual_type' ('pop_culture', 'stock', or 'ai_scene'). " +
                        "5. Assign dynamic per-scene 'camera_motion' ('punch_zoom' or 'shake' for impacts/action, 'slow_zoom_in' for suspense, 'slow_zoom_out' for emotional reveals, 'pan_right' for scenic/educational shots) and matching 'sfx_keyword' + 'sfx_timing' ('start' or 'middle'). " +
                        "6. In 'narration' and 'voiceover_narration', output ONLY pure spoken words for the viewer — NEVER include scene numbers, stage directions, brackets, 'Prompt:', 'Visual:', 'Narrator:', or repeat the user's request instructions. " +
                        "7. NAMED CHARACTERS & POP CULTURE (CRITICAL): If the topic mentions specific characters, movies, anime, superheroes, cartoons, games, sports stars, or landmarks (e.g., 'Iron Man', 'Doctor Doom', 'Doraemon', 'Spider-Man', 'Naruto', 'Virat Kohli'), ALWAYS keep those EXACT names inside 'visual_keyword', 'fallback_keyword', and 'visual_prompt' and set 'visual_type' to 'pop_culture' (or 'ai_scene' for imaginary versus battles) — NEVER dilute them into generic words like 'armored warrior' or 'man'. " +
                        "Return strict JSON matching the schema."
                )
            },
        )

    private fun buildScriptSplitterModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = buildConfig(level, temperatureValue = 0.2f),
            systemInstruction = content {
                text(
                    "You are a precision AI Video Director & Editor. The user provides their FINAL, COMPLETE narration script. " +
                        "STRICT RULE 1: Do NOT rewrite, paraphrase, summarize, translate, add, or remove ANY words from the user's text. " +
                        "Keep every single word of the user's original script verbatim in exact order across the scenes. " +
                        "STRICT RULE 2 (TOPIC-AWARE DIRECTION): Detect the script's 'genre' ('action', 'cartoon', 'horror', 'facts', 'motivational', 'comedy') and set matching 'color_grade', 'transition_type', and 'bgm_mood_hint'. " +
                        "STRICT RULE 3 (TIGHT VISUAL BEATS): Split the exact original text into 5 to 12 tight, natural visual beats (roughly 1 short clause / 6-14 words per scene) — ALWAYS start a new scene whenever the spoken words introduce a new object, character, place, emotion, or action so the video matches word-by-word! " +
                        "Put each exact verbatim chunk in 'narration'. " +
                        "STRICT RULE 4 (HINGLISH AUDIO SYNC): If Voice/Subtitle Language is Hinglish (or the chunk uses Romanized Hindi words), populate 'voiceover_narration' with the exact word-for-word Devanagari Hindi phonetic equivalent of that 'narration' chunk so the audio voiceover pronounces Hindi naturally (e.g. 'Raat me achanak magic hua' -> 'रात में अचानक मैजिक हुआ'), while keeping 'narration' 100% verbatim Hinglish for subtitles/captions. For Hindi or English, leave 'voiceover_narration' empty ''. " +
                        "Define a cohesive English 'visual_style_bible', and for EACH beat write: " +
                        "- 'visual_prompt': a vivid 18-30 word English film-still prompt LITERALLY depicting the exact spoken nouns/actions in that verbatim chunk (translate Hindi/Hinglish words into exact English visuals; no generic filler, no text or watermarks). " +
                        "- 'visual_keyword': 2-4 distinct concrete English search words naming the literal subject or exact character/person/movie/anime name of that chunk (NEVER replace named characters like 'Iron Man' or 'Doctor Doom' with generic words like 'warrior' or 'man'). " +
                        "- 'fallback_keyword': 1-3 exact core subject/character nouns matching the main spoken words. " +
                        "- 'visual_type': 'pop_culture', 'stock', or 'ai_scene'. " +
                        "- 'camera_motion': 'punch_zoom', 'slow_zoom_in', 'slow_zoom_out', 'pan_right', or 'shake'. " +
                        "- 'sfx_keyword': short SFX cue matching the beat (or 'none') and 'sfx_timing' ('start' or 'middle'). " +
                        "Return strict JSON matching the schema."
                )
            },
        )

    private fun buildHelperModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = buildTextConfig(level, temperatureValue = 0.7f),
            systemInstruction = content {
                text(
                    "You are a concise creative script assistant for short-form video creators. " +
                        "Return ONLY the requested plain text with no quotes, markdown, labels, or commentary."
                )
            },
        )

    private val primaryTopicModel by lazy {
        buildTopicModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackTopicModel by lazy {
        buildTopicModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    private val primaryScriptModel by lazy {
        buildScriptSplitterModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackScriptModel by lazy {
        buildScriptSplitterModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    private val primaryHelperModel by lazy {
        buildHelperModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackHelperModel by lazy {
        buildHelperModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    private val transliterationSchema = Schema.obj(
        properties = mapOf(
            "lines" to Schema.array(
                items = Schema.string(description = "Devanagari Hindi spoken equivalent matching input line word-for-word"),
                description = "Exact 1-to-1 ordered list matching the input array length",
            )
        )
    )

    private fun buildTransliterationModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = transliterationSchema
                maxOutputTokens = 4096
                temperature = 0.1f
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = content {
                text(
                    "Convert each Romanized Hinglish narration line into natural Devanagari Hindi (देवनागरी) script " +
                        "for Indian studio voiceover synthesis. Preserve exact word order, meaning, and tone word-for-word; " +
                        "transliterate everyday English loanwords phonetically into clean Devanagari (e.g. 'magic' -> 'मैजिक', 'video' -> 'वीडियो', 'mobile' -> 'मोबाइल'). " +
                        "Output JSON with 'lines' having the exact same number of items as input."
                )
            },
        )

    // gemini-4-hydrogen rejects ThinkingLevel.MINIMAL with HTTP 400; use LOW on primary and MINIMAL on Flash-Lite fallback.
    private val primaryTranslitModel by lazy { buildTransliterationModel("gemini-4-hydrogen", ThinkingLevel.LOW) }
    private val fallbackTranslitModel by lazy { buildTransliterationModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL) }

    private fun shouldFallbackToSecondary(e: Exception): Boolean {
        val message = e.message.orEmpty().lowercase()
        // Never mask authentication / App Check configuration errors
        if ("app check" in message ||
            "unauthenticated" in message ||
            "permission_denied" in message ||
            NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)
        ) {
            return false
        }
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                "500" in message ||
                "502" in message ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        // Recover from truncated/stopped primary output, malformed JSON, or transient transport errors
        return true
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T,
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
            BideoDiagnostics.recordError("Story", e, "primary timeout ${PRIMARY_TIMEOUT_MS}ms")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            BideoDiagnostics.recordError("Story", e, "primary")
            if (!shouldFallbackToSecondary(e)) {
                throw e
            }
            Log.w(TAG, "Primary model failed (${e::class.simpleName}: ${e.message}); falling back to secondary model", e)
        }
        return try {
            withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Fallback model failed (${e::class.simpleName}: ${e.message})", e)
            BideoDiagnostics.recordError("Story", e, "fallback")
            throw e
        }
    }

    suspend fun generateStory(
        mode: GenerationMode,
        text: String,
        language: String,
        aspectRatio: String,
        style: VideoStyle = VideoStyle.CINEMATIC,
        videoLength: VideoLength = VideoLength.MEDIUM,
    ): GeneratedStory {
        val cleaned = text.trim()
        val (primary, fallback, maxScenes, userPrompt) = when (mode) {
            GenerationMode.TEXT_TO_VIDEO -> Quadruple(
                primaryTopicModel,
                fallbackTopicModel,
                videoLength.sceneCount,
                buildString {
                    append("Topic: ").append(cleaned).append('\n')
                    append("Voice Language: ").append(language).append('\n')
                    append("Video Format: ").append(aspectRatio).append('\n')
                    append("Visual Style: ").append(style.label)
                        .append(" (").append(style.promptDirection).append(")\n")
                    append("Write a brand-new ").append(videoLength.badge)
                        .append(" story (").append(videoLength.wordRange)
                        .append(" words total) divided into exactly ")
                        .append(videoLength.sceneCount).append(" scenes.")
                },
            )

            GenerationMode.SCRIPT_TO_VIDEO -> Quadruple(
                primaryScriptModel,
                fallbackScriptModel,
                12,
                buildString {
                    append("Split the following user script into 5-12 tight word-matched visual beats WITHOUT changing a single word.\n")
                    append("Start a new beat whenever the spoken words shift to a new object, place, character, or action.\n")
                    append("Voice/Subtitle Language: ").append(language).append('\n')
                    append("Video Format: ").append(aspectRatio).append('\n')
                    append("Visual Style Direction: ").append(style.label)
                        .append(" (").append(style.promptDirection).append(")\n\n")
                    append(cleaned)
                },
            )
        }

        val generated = runWithFallback(primary, fallback) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(userPrompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                }
            }
            val jsonString = buffer.toString().trim()
            if (jsonString.isBlank()) {
                error("Empty response from story generator.")
            }
            parseGeneratedStoryJson(
                jsonString = jsonString,
                cleanedInput = cleaned,
                mode = mode,
                language = language,
                maxScenes = maxScenes,
            )
        }

        if (!language.equals("Hinglish", ignoreCase = true)) {
            return generated
        }

        // Guarantee every Hinglish scene has clean Devanagari Hindi voiceover text for natural audio
        val missingIdx = generated.scenes.indices.filter { idx ->
            val vo = generated.scenes[idx].voiceoverNarration
            vo.isBlank() || !containsDevanagari(vo)
        }
        if (missingIdx.isEmpty()) return generated

        val converted = runCatching {
            transliterateHinglishLinesToHindi(missingIdx.map { generated.scenes[it].narration })
        }.getOrNull() ?: return generated

        val updatedScenes = generated.scenes.toMutableList()
        missingIdx.forEachIndexed { pos, sceneIdx ->
            val hindiVo = converted.getOrNull(pos)?.trim().orEmpty()
            if (hindiVo.isNotBlank()) {
                updatedScenes[sceneIdx] = updatedScenes[sceneIdx].copy(voiceoverNarration = hindiVo)
            }
        }
        return generated.copy(scenes = updatedScenes)
    }

    internal fun parseGeneratedStoryJson(
        jsonString: String,
        cleanedInput: String,
        mode: GenerationMode,
        language: String,
        maxScenes: Int,
    ): GeneratedStory {
        val cleanedJson = extractJsonObject(jsonString)
        val root = JSONObject(cleanedJson)
        val title = root.optString("title", cleanedInput.take(40)).trim().ifBlank { cleanedInput.take(40) }
        val styleBible = root.optString("visual_style_bible", "").trim()
        val characterAnchor = root.optString("character_anchor", "").trim()
        val genre = sanitizeGenre(root.optString("genre", ""))
        val defaultBlueprint = defaultBlueprintForGenre(genre)
        val blueprint = EditingBlueprint(
            genre = genre,
            colorGrade = sanitizeColorGrade(root.optString("color_grade", ""), defaultBlueprint.colorGrade),
            transitionType = sanitizeTransitionType(root.optString("transition_type", ""), defaultBlueprint.transitionType),
            bgmMoodHint = root.optString("bgm_mood_hint", "").trim().ifBlank { defaultBlueprint.bgmMoodHint },
            characterAnchor = characterAnchor,
        )

        val scenesArray = root.optJSONArray("scenes")
            ?: error("Story generator JSON response was incomplete (missing scenes).")
        val scenes = mutableListOf<StoryScene>()
        for (i in 0 until minOf(scenesArray.length(), maxScenes)) {
            val item = scenesArray.optJSONObject(i) ?: continue
            val rawNarration = item.optString("narration", "").trim()
            val narration = if (mode == GenerationMode.TEXT_TO_VIDEO) {
                VoiceoverSynthesizer.sanitizeSpokenNarration(rawNarration)
            } else {
                rawNarration
            }
            val rawVoiceoverNarration = item.optString("voiceover_narration", "").trim()
            val voiceoverNarration = if (language.equals("Hinglish", ignoreCase = true)) {
                VoiceoverSynthesizer.sanitizeSpokenNarration(rawVoiceoverNarration)
            } else {
                ""
            }
            val keyword = item.optString("visual_keyword", "").trim()
            val fallbackKw = item.optString("fallback_keyword", "").trim()
            val rawVisualPrompt = item.optString("visual_prompt", "").trim()
            val startHex = item.optString("bg_start_hex", "#182235").trim()
            val endHex = item.optString("bg_end_hex", "#2B1F3D").trim()
            val visualType = sanitizeVisualType(item.optString("visual_type", ""))
            val cameraMotion = sanitizeCameraMotion(
                item.optString("camera_motion", ""),
                defaultMotionForGenre(genre, i),
            )
            val rawSfx = item.optString("sfx_keyword", "").trim()
            val sfxKeyword = rawSfx.takeIf {
                it.isNotBlank() && !it.equals("none", ignoreCase = true) && !it.equals("null", ignoreCase = true)
            } ?: defaultSfxForGenre(genre, i)
            val sfxTiming = sanitizeSfxTiming(item.optString("sfx_timing", ""))
            if (narration.isNotBlank()) {
                val combinedVisualPrompt = buildString {
                    if (rawVisualPrompt.isNotBlank()) {
                        append(rawVisualPrompt)
                    } else if (keyword.isNotBlank()) {
                        append(keyword)
                    }
                    if (styleBible.isNotBlank() &&
                        (rawVisualPrompt.isBlank() || !rawVisualPrompt.contains(styleBible.take(24), ignoreCase = true))
                    ) {
                        if (isNotEmpty()) append(". ")
                        append(styleBible)
                    }
                }.trim()
                scenes.add(
                    StoryScene(
                        narration = narration,
                        voiceoverNarration = voiceoverNarration,
                        visualKeyword = keyword.ifBlank { fallbackKw.ifBlank { "cinematic landscape" } },
                        fallbackKeyword = fallbackKw,
                        visualPrompt = combinedVisualPrompt,
                        bgStartHex = startHex,
                        bgEndHex = endHex,
                        visualType = visualType,
                        cameraMotion = cameraMotion,
                        sfxKeyword = sfxKeyword,
                        sfxTiming = sfxTiming,
                    )
                )
            }
        }
        if (scenes.isEmpty()) {
            error("No scenes generated.")
        }
        return GeneratedStory(
            title = title,
            scenes = scenes,
            editingBlueprint = blueprint,
        )
    }

    private fun sanitizeGenre(raw: String): String = when (raw.trim().lowercase()) {
        "action", "cartoon", "horror", "facts", "motivational", "comedy" -> raw.trim().lowercase()
        else -> "facts"
    }

    private fun sanitizeColorGrade(raw: String, fallback: String): String = when (raw.trim().lowercase()) {
        "cinematic_contrast", "vibrant", "dark_cold", "warm_golden", "natural" -> raw.trim().lowercase()
        else -> fallback
    }

    private fun sanitizeTransitionType(raw: String, fallback: String): String = when (raw.trim().lowercase()) {
        "fade", "wipeleft", "slideup", "radial", "fadeblack", "none" -> raw.trim().lowercase()
        else -> fallback
    }

    private fun sanitizeVisualType(raw: String): String = when (raw.trim().lowercase()) {
        "pop_culture", "stock", "ai_scene" -> raw.trim().lowercase()
        else -> "stock"
    }

    private fun sanitizeCameraMotion(raw: String, fallback: String): String = when (raw.trim().lowercase()) {
        "punch_zoom", "slow_zoom_in", "slow_zoom_out", "pan_right", "shake" -> raw.trim().lowercase()
        else -> fallback
    }

    private fun sanitizeSfxTiming(raw: String): String =
        if (raw.trim().equals("middle", ignoreCase = true)) "middle" else "start"

    private fun defaultBlueprintForGenre(genre: String): EditingBlueprint = when (genre) {
        "action" -> EditingBlueprint("action", "cinematic_contrast", "radial", "epic action")
        "cartoon" -> EditingBlueprint("cartoon", "vibrant", "slideup", "playful cartoon")
        "horror" -> EditingBlueprint("horror", "dark_cold", "fadeblack", "dark horror drone")
        "motivational" -> EditingBlueprint("motivational", "warm_golden", "fade", "emotional piano")
        "comedy" -> EditingBlueprint("comedy", "vibrant", "none", "quirky comedy")
        else -> EditingBlueprint("facts", "natural", "wipeleft", "tech lofi")
    }

    private fun defaultMotionForGenre(genre: String, idx: Int): String = when (genre) {
        "action" -> if (idx % 2 == 0) "punch_zoom" else "shake"
        "cartoon" -> if (idx % 2 == 0) "pan_right" else "punch_zoom"
        "horror" -> "slow_zoom_in"
        "motivational" -> if (idx % 2 == 0) "slow_zoom_out" else "slow_zoom_in"
        "comedy" -> "punch_zoom"
        else -> if (idx % 2 == 0) "pan_right" else "slow_zoom_in"
    }

    private fun defaultSfxForGenre(genre: String, idx: Int): String? = when (genre) {
        "action" -> if (idx % 2 == 0) "explosion boom" else "whoosh transition"
        "cartoon" -> if (idx % 2 == 0) "cartoon pop" else "whoosh transition"
        "horror" -> if (idx % 2 == 0) "heartbeat" else "whoosh transition"
        "motivational" -> if (idx == 0) "cinematic riser" else null
        "comedy" -> if (idx % 2 == 0) "cartoon pop" else "boom"
        else -> if (idx % 2 == 0) "ui click" else "whoosh transition"
    }

    suspend fun polishScript(
        script: String,
        language: String,
    ): String {
        val cleaned = script.trim()
        if (cleaned.length < 4) return cleaned
        val prompt = buildString {
            append("Polish this short video voiceover script so it sounds smooth, punchy, and engaging when spoken aloud.\n")
            append("Keep the original language and meaning (").append(language).append(").\n")
            if (language.equals("Hinglish", ignoreCase = true)) {
                append("Write ONLY in clean Romanized Hinglish letters (Hindi + everyday English mixed naturally, NO Devanagari script).\n")
            }
            append("Keep it under 220 words. Return ONLY the polished script text.\n\n")
            append(cleaned)
        }
        val polished = runWithFallback(primaryHelperModel, fallbackHelperModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) buffer.append(delta)
            }
            buffer.toString().trim()
        }
        return polished.ifBlank { cleaned }
    }

    suspend fun transliterateHinglishLinesToHindi(lines: List<String>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val inputJson = JSONObject().put("lines", org.json.JSONArray(lines)).toString()
        val prompt = "Convert every item in `lines` to natural Devanagari Hindi spoken script word-for-word:\n$inputJson"
        return runWithFallback(primaryTranslitModel, fallbackTranslitModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) buffer.append(delta)
            }
            val cleanedJson = extractJsonObject(buffer.toString())
            val arr = JSONObject(cleanedJson).optJSONArray("lines")
                ?: error("Transliteration JSON response was incomplete (missing lines).")
            List(lines.size) { idx ->
                VoiceoverSynthesizer.sanitizeSpokenNarration(arr.optString(idx, ""))
                    .ifBlank { lines[idx] }
            }
        }
    }

    companion object {
        fun containsDevanagari(text: String): Boolean =
            text.any { ch -> ch in '\u0900'..'\u097F' }

        /**
         * Safely extracts a JSON object even if a model wraps output in markdown fences or
         * includes accidental leading/trailing commentary around the braces.
         */
        internal fun extractJsonObject(raw: String): String {
            var trimmed = raw.trim()
            if (trimmed.startsWith("```")) {
                trimmed = trimmed
                    .removePrefix("```json")
                    .removePrefix("```JSON")
                    .removePrefix("```")
                    .trim()
                if (trimmed.endsWith("```")) {
                    trimmed = trimmed.removeSuffix("```").trim()
                }
            }
            val firstBrace = trimmed.indexOf('{')
            val lastBrace = trimmed.lastIndexOf('}')
            return if (firstBrace >= 0 && lastBrace > firstBrace) {
                trimmed.substring(firstBrace, lastBrace + 1)
            } else {
                trimmed
            }
        }
    }

    suspend fun generateSurpriseTopic(language: String): String {
        val prompt = when {
            language.equals("Hindi", ignoreCase = true) ->
                "Give 1 fresh, viral short-video story idea in 4-7 words (simple Hindi or Hinglish). Return ONLY the short topic."
            language.equals("Hinglish", ignoreCase = true) ->
                "Give 1 fresh, viral short-video story idea in 4-7 words in Roman Hinglish (e.g. 'Raat ke 3 baje ka raaz'). Return ONLY the short topic."
            else ->
                "Give 1 fresh, viral short-video story idea in 4-7 words in English. Return ONLY the short topic."
        }
        val topic = runWithFallback(primaryHelperModel, fallbackHelperModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) buffer.append(delta)
            }
            buffer.toString().trim().trim('"', '\'', '“', '”')
        }
        return topic.take(120).ifBlank {
            if (language.equals("English", ignoreCase = true)) {
                "Hidden secrets of the deep ocean"
            } else {
                "Raat ke 3 baje ka rahasya"
            }
        }
    }

    private data class Quadruple<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
    )
}
