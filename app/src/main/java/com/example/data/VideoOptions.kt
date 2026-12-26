package com.example.data

import java.util.UUID

enum class VideoStyle(
    val apiValue: String,
    val label: String,
    val promptDirection: String,
) {
    CINEMATIC(
        apiValue = "cinematic",
        label = "Cinematic",
        promptDirection = "photorealistic 35mm cinema still, dramatic volumetric lighting, shallow depth of field, rich film color grading, atmospheric mood",
    ),
    STORYBOOK(
        apiValue = "storybook",
        label = "Storybook",
        promptDirection = "lush hand-painted storybook illustration, warm golden-hour lighting, expressive characters, magical rich detail, Studio Ghibli inspired painterly textures",
    ),
    MINIMAL(
        apiValue = "minimal",
        label = "Minimal",
        promptDirection = "clean editorial fine-art photography, uncluttered composition, soft diffused natural light, calm refined color palette",
    ),
    VIBRANT(
        apiValue = "vibrant",
        label = "Vibrant",
        promptDirection = "vivid ultra-crisp 3D animated film still, saturated lively colors, dynamic composition, glowing sunlit energy, expressive detail",
    ),
    NOIR(
        apiValue = "noir",
        label = "Noir",
        promptDirection = "high-contrast neo-noir monochrome film photography, dramatic chiaroscuro shadows, rain-slicked reflections, moody mystery atmosphere",
    );

    companion object {
        fun fromApi(value: String?): VideoStyle =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: CINEMATIC
    }
}

enum class SceneAnimation(
    val apiValue: String,
    val label: String,
    val shortHint: String,
) {
    ZOOM_IN("zoom", "Zoom", "Smooth push-in"),
    PAN_DRIFT("pan", "Pan", "Side glide"),
    PULSE_BEAT("beat", "Beat", "Rhythmic pulse"),
    FLOAT_WAVE("float", "Float", "Gentle sway"),
    SLIDE_SWIPE("slide", "Slide", "Swipe reveal"),
    STATIC("still", "Still", "Calm fade");

    companion object {
        fun fromApi(value: String?): SceneAnimation =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: ZOOM_IN
    }
}

enum class CaptionStyle(
    val apiValue: String,
    val label: String,
) {
    POP("pop", "Pop"),
    HIGHLIGHT("highlight", "Pill"),
    NEON("neon", "Neon"),
    TYPEWRITER("typewriter", "Type"),
    WAVE("wave", "Wave"),
    CLASSIC("classic", "Classic"),
    MINIMAL("minimal", "Bar"),
    OFF("off", "Off");

    companion object {
        fun fromApi(value: String?): CaptionStyle =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: POP
    }
}

enum class TextFontStyle(
    val apiValue: String,
    val label: String,
) {
    BOLD_IMPACT("bold", "Bold"),
    EDITORIAL_SERIF("serif", "Serif"),
    PLAYFUL_ITALIC("dynamic", "Dynamic"),
    TYPEWRITER_MONO("mono", "Mono"),
    CLEAN_LIGHT("clean", "Clean");

    companion object {
        fun fromApi(value: String?): TextFontStyle =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: BOLD_IMPACT
    }
}

enum class VoicePersona(
    val apiValue: String,
    val englishName: String,
    val hindiName: String,
    val toneLabel: String,
    val geminiVoiceName: String,
    val isFemale: Boolean,
    val deliveryCue: String,
) {
    STORYTELLER(
        apiValue = "storyteller",
        englishName = "Atlas",
        hindiName = "Aarav",
        toneLabel = "Deep",
        geminiVoiceName = "Charon",
        isFemale = false,
        deliveryCue = "warm, deep, expressive cinematic male storyteller voice with natural studio breath and dramatic pauses",
    ),
    WARM_FEMALE(
        apiValue = "warm_female",
        englishName = "Aria",
        hindiName = "Meera",
        toneLabel = "Warm",
        geminiVoiceName = "Aoede",
        isFemale = true,
        deliveryCue = "warm, expressive, crystal-clear female narrator voice with engaging emotional flow",
    ),
    ENERGETIC(
        apiValue = "energetic",
        englishName = "Leo",
        hindiName = "Kabir",
        toneLabel = "Energetic",
        geminiVoiceName = "Puck",
        isFemale = false,
        deliveryCue = "energetic, charismatic, upbeat male short-video creator voice with punchy rhythm",
    ),
    CINEMATIC_DEEP(
        apiValue = "cinematic_deep",
        englishName = "Marcus",
        hindiName = "Vikram",
        toneLabel = "Cinema",
        geminiVoiceName = "Fenrir",
        isFemale = false,
        deliveryCue = "rich, resonant male movie-trailer baritone voice with commanding cinematic depth",
    ),
    CALM_CLEAR(
        apiValue = "calm_clear",
        englishName = "Clara",
        hindiName = "Ananya",
        toneLabel = "Calm",
        geminiVoiceName = "Kore",
        isFemale = true,
        deliveryCue = "calm, soothing, studio-quality female documentary narrator voice with effortless clarity",
    );

    val genderLabel: String
        get() = if (isFemale) "Female" else "Male"

    fun displayName(language: String): String =
        if (language.equals("Hindi", ignoreCase = true) || language.equals("Hinglish", ignoreCase = true)) {
            hindiName
        } else {
            englishName
        }

    fun previewLine(language: String): String = when {
        language.equals("Hindi", ignoreCase = true) -> when (this) {
            STORYTELLER -> "एक ऐसी कहानी, जो हर पल को खास बना दे।"
            WARM_FEMALE -> "आइए, आज कुछ बेहद खूबसूरत महसूस करते हैं।"
            ENERGETIC -> "तैयार हो जाइए, अब शुरू होता है असली जादू!"
            CINEMATIC_DEEP -> "अंधेरे के पार, एक नई दुनिया इंतज़ार कर रही है।"
            CALM_CLEAR -> "गहरी सांस लीजिए, और इस शांत सफ़र का आनंद लें।"
        }

        language.equals("Hinglish", ignoreCase = true) -> when (this) {
            STORYTELLER -> "Ek aisi kahani, jo har pal ko yaadgar bana de."
            WARM_FEMALE -> "Chaliye, aaj kuch behad khoobsurat mehsoos karte hain."
            ENERGETIC -> "Taiyaar ho jao, ab shuru hota hai asli magic!"
            CINEMATIC_DEEP -> "Andhere ke paar, ek nayi duniya intezaar kar rahi hai."
            CALM_CLEAR -> "Gehri saans lijiye, aur is shaant safar ka maza lein."
        }

        else -> when (this) {
            STORYTELLER -> "Every unforgettable story begins with a single spark."
            WARM_FEMALE -> "Let's step into a world full of wonder and warmth."
            ENERGETIC -> "Get ready, because this next moment changes everything!"
            CINEMATIC_DEEP -> "Beyond the horizon lies a mystery waiting to unfold."
            CALM_CLEAR -> "Take a quiet breath and follow the journey ahead."
        }
    }

    /**
     * When Hinglish mode is active, studio voiceover previews speak the natural Devanagari Hindi
     * version so TTS audio sounds authentic while keeping Hinglish script/captions intact.
     */
    fun spokenPreviewLine(language: String): String =
        if (language.equals("Hinglish", ignoreCase = true)) {
            previewLine("Hindi")
        } else {
            previewLine(language)
        }

    companion object {
        fun fromApi(value: String?): VoicePersona =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: STORYTELLER
    }
}

enum class BackgroundMusicMood(
    val apiValue: String,
    val label: String,
) {
    CINEMATIC("cinematic", "Cinematic"),
    LOFI("lofi", "Lo-Fi"),
    UPBEAT("upbeat", "Upbeat"),
    NONE("none", "Off");

    companion object {
        fun fromApi(value: String?): BackgroundMusicMood =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: CINEMATIC
    }
}

enum class VoicePace(
    val apiValue: String,
    val label: String,
    val speechRate: Float,
) {
    SLOW("slow", "Slow", 0.85f),
    NORMAL("normal", "Normal", 1.0f),
    FAST("fast", "Fast", 1.18f);

    companion object {
        fun fromApi(value: String?): VoicePace =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: NORMAL
    }
}

enum class VideoLength(
    val apiValue: String,
    val label: String,
    val badge: String,
    val sceneCount: Int,
    val wordRange: String,
) {
    SHORT("short", "Short", "15s", 5, "32-42"),
    MEDIUM("medium", "Medium", "30s", 8, "58-70"),
    LONG("long", "Long", "45s", 11, "88-105");

    companion object {
        fun fromApi(value: String?): VideoLength =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: MEDIUM
    }
}

enum class CaptionPosition(
    val apiValue: String,
    val label: String,
) {
    TOP("top", "Top"),
    CENTER("center", "Center"),
    BOTTOM("bottom", "Bottom");

    companion object {
        fun fromApi(value: String?): CaptionPosition =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: BOTTOM
    }
}

enum class ExportQuality(
    val apiValue: String,
    val label: String,
    val shortBadge: String,
    val portraitWidth: Int,
    val portraitHeight: Int,
    val fps: Int,
    val bitRateBps: Int,
) {
    STANDARD(
        apiValue = "720p",
        label = "720p Fast",
        shortBadge = "24fps",
        portraitWidth = 720,
        portraitHeight = 1280,
        fps = 24,
        bitRateBps = 3_400_000,
    ),
    HD(
        apiValue = "1080p",
        label = "1080p HD",
        shortBadge = "30fps",
        portraitWidth = 1080,
        portraitHeight = 1920,
        fps = 30,
        bitRateBps = 5_600_000,
    );

    companion object {
        fun fromApi(value: String?): ExportQuality =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: STANDARD
    }
}

data class EditingBlueprint(
    val genre: String = "facts",
    val colorGrade: String = "natural",
    val transitionType: String = "fade",
    val bgmMoodHint: String = "cinematic",
    val characterAnchor: String = "",
)

data class EditableScene(
    val id: String = UUID.randomUUID().toString(),
    val narration: String,
    val voiceoverNarration: String = "",
    val visualKeyword: String,
    val fallbackKeyword: String = "",
    val visualPrompt: String = "",
    val bgStartHex: String = "#182235",
    val bgEndHex: String = "#2B1F3D",
    val visualType: String = "stock",
    val cameraMotion: String = "slow_zoom_in",
    val sfxKeyword: String? = null,
    val sfxTiming: String = "start",
) {
    fun resolvedSpokenNarration(language: String): String =
        if (language.equals("Hinglish", ignoreCase = true) && voiceoverNarration.isNotBlank()) {
            voiceoverNarration
        } else {
            narration
        }
}

data class StoryboardDraft(
    val title: String,
    val scenes: List<EditableScene>,
    val editingBlueprint: EditingBlueprint? = null,
)

enum class VoiceEngineMode(
    val apiValue: String,
    val label: String,
    val shortHint: String,
) {
    OPEN_SOURCE("open_source", "Built-in Voice", "On-device · Unlimited"),
    STUDIO_PRO("studio_pro", "Cloud Backup", "Backup AI voice");

    companion object {
        fun fromApi(value: String?): VoiceEngineMode =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: OPEN_SOURCE
    }
}

enum class VoiceEmotion(
    val apiValue: String,
    val label: String,
    val directorCue: String,
    val chatterboxExaggeration: Double,
    val chatterboxCfgWeight: Double,
) {
    AUTO(
        apiValue = "auto",
        label = "Auto",
        directorCue = "",
        chatterboxExaggeration = 0.58,
        chatterboxCfgWeight = 0.45,
    ),
    CINEMATIC(
        apiValue = "cinematic",
        label = "Cinema",
        directorCue = "Deliver like a prestigious documentary & cinema narrator — rich gravitas, dramatic micro-pauses before key words, and smooth emotional swells.",
        chatterboxExaggeration = 0.65,
        chatterboxCfgWeight = 0.48,
    ),
    EXCITED(
        apiValue = "excited",
        label = "Hype",
        directorCue = "Deliver with infectious high-energy viral-reel excitement — bright vocal smile, punchy stress on hook words, lively momentum, zero flatness.",
        chatterboxExaggeration = 0.78,
        chatterboxCfgWeight = 0.38,
    ),
    INTIMATE(
        apiValue = "intimate",
        label = "Warm",
        directorCue = "Deliver with intimate late-night podcast warmth — close-mic breathiness, gentle sincerity, conversational phrasing like speaking to one close friend.",
        chatterboxExaggeration = 0.52,
        chatterboxCfgWeight = 0.50,
    ),
    DRAMATIC(
        apiValue = "dramatic",
        label = "Suspense",
        directorCue = "Deliver with spine-tingling suspense and controlled tension — hushed drops, deliberate beats before reveals, intense resonant punchlines.",
        chatterboxExaggeration = 0.72,
        chatterboxCfgWeight = 0.52,
    );

    companion object {
        fun fromApi(value: String?): VoiceEmotion =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: AUTO
    }
}

data class UserCreativePreferences(
    val language: String = "Hindi",
    val aspectRatio: String = "9:16",
    val videoStyle: VideoStyle = VideoStyle.CINEMATIC,
    val sceneAnimation: SceneAnimation = SceneAnimation.ZOOM_IN,
    val captionStyle: CaptionStyle = CaptionStyle.POP,
    val captionPosition: CaptionPosition = CaptionPosition.BOTTOM,
    val textFontStyle: TextFontStyle = TextFontStyle.BOLD_IMPACT,
    val voicePersona: VoicePersona = VoicePersona.STORYTELLER,
    val voiceEngineMode: VoiceEngineMode = VoiceEngineMode.OPEN_SOURCE,
    val voiceEmotion: VoiceEmotion = VoiceEmotion.AUTO,
    val backgroundMusic: BackgroundMusicMood = BackgroundMusicMood.CINEMATIC,
    val musicVolume: Float = 0.70f,
    val sfxEnabled: Boolean = true,
    val sfxVolume: Float = 0.75f,
    val voicePace: VoicePace = VoicePace.NORMAL,
    val videoLength: VideoLength = VideoLength.MEDIUM,
    val exportQuality: ExportQuality = ExportQuality.STANDARD,
    val hookTitleEnabled: Boolean = false,
    val progressBarEnabled: Boolean = false,
    val watermarkText: String = "",
)
