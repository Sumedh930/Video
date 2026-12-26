package com.example.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import com.example.data.CaptionPosition
import com.example.data.CaptionStyle
import com.example.data.EditingBlueprint
import com.example.data.SceneAnimation
import com.example.data.TextFontStyle
import com.example.data.VideoStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

private const val PAINTER_TAG = "SceneFramePainter"

internal data class SceneRenderPlan(
    val index: Int,
    val scene: RenderedSceneInput,
    val timeline: List<AnimatedCaptionEngine.TimedChunk>,
    val durationSec: Float,
    val frameCount: Int,
    val startColor: Int,
    val endColor: Int,
)

/**
 * Pure Canvas frame composer for on-device MP4 rendering:
 * draws scene backdrops with Topic-Aware AI Director camera motion,
 * genre-matched transitions (wipeleft, slideup, radial flash, fadeblack, fade, hard cut),
 * cinematic color grading + vignette overlays, and animated captions.
 */
internal object SceneFramePainter {

    const val CROSSFADE_FRAMES = 6
    const val SLIDE_TRANSITION_FRAMES = 7
    const val DIP_BLACK_TRANSITION_FRAMES = 8
    const val FLASH_TRANSITION_FRAMES = 6

    fun renderFrame(
        canvas: Canvas,
        width: Int,
        height: Int,
        plan: SceneRenderPlan,
        previousPlan: SceneRenderPlan?,
        localFrame: Int,
        progress: Float,
        videoStyle: VideoStyle,
        sceneAnimation: SceneAnimation,
        captionStyle: CaptionStyle,
        textFontStyle: TextFontStyle,
        colorFilter: ColorMatrixColorFilter?,
        liveVideoBitmap: Bitmap? = null,
        liveVideoRotationDeg: Int = 0,
        previousEndBitmap: Bitmap? = null,
        previousEndRotationDeg: Int = 0,
        editingBlueprint: EditingBlueprint? = null,
        captionPosition: CaptionPosition = CaptionPosition.BOTTOM,
        hookTitleText: String? = null,
        globalTimeSec: Float = 0f,
        globalProgress: Float = 0f,
        showProgressBar: Boolean = false,
        watermarkText: String? = null,
    ) {
        val currentIsVideo = liveVideoBitmap != null && !liveVideoBitmap.isRecycled
        val prevIsVideo = previousEndBitmap != null && !previousEndBitmap.isRecycled

        val effectiveTransition = when {
            sceneAnimation == SceneAnimation.SLIDE_SWIPE -> "wipeleft"
            editingBlueprint != null -> editingBlueprint.transitionType.lowercase()
            else -> "fade"
        }

        if (previousPlan != null && effectiveTransition == "none") {
            // Rapid-fire hard jump cut (Comedy / Viral)
            drawSceneBackdrop(
                canvas = canvas,
                width = width,
                height = height,
                plan = plan,
                progress = progress,
                alpha = 255,
                sceneAnimation = sceneAnimation,
                colorFilter = colorFilter,
                overrideBitmap = liveVideoBitmap,
                rotationDegrees = liveVideoRotationDeg,
                isLiveVideo = currentIsVideo,
            )
        } else if (previousPlan != null &&
            effectiveTransition == "fadeblack" &&
            localFrame < DIP_BLACK_TRANSITION_FRAMES
        ) {
            // Horror / Mystery dip-to-black transition
            val half = DIP_BLACK_TRANSITION_FRAMES / 2f
            canvas.drawColor(Color.BLACK)
            if (localFrame < half) {
                val outAlpha = ((1f - (localFrame + 1f) / half) * 255f).toInt().coerceIn(0, 255)
                drawSceneBackdrop(
                    canvas = canvas,
                    width = width,
                    height = height,
                    plan = previousPlan,
                    progress = 1f,
                    alpha = outAlpha,
                    sceneAnimation = sceneAnimation,
                    colorFilter = colorFilter,
                    overrideBitmap = previousEndBitmap,
                    rotationDegrees = previousEndRotationDeg,
                    isLiveVideo = prevIsVideo,
                )
            } else {
                val inAlpha = (((localFrame - half + 1f) / half) * 255f).toInt().coerceIn(0, 255)
                drawSceneBackdrop(
                    canvas = canvas,
                    width = width,
                    height = height,
                    plan = plan,
                    progress = progress,
                    alpha = inAlpha,
                    sceneAnimation = sceneAnimation,
                    colorFilter = colorFilter,
                    overrideBitmap = liveVideoBitmap,
                    rotationDegrees = liveVideoRotationDeg,
                    isLiveVideo = currentIsVideo,
                )
            }
        } else if (previousPlan != null &&
            (effectiveTransition == "wipeleft" || effectiveTransition == "slideup") &&
            localFrame < SLIDE_TRANSITION_FRAMES
        ) {
            val rawT = (localFrame + 1).toFloat() / SLIDE_TRANSITION_FRAMES.toFloat()
            val eased = 1f - (1f - rawT).pow(3)
            val vertical = effectiveTransition == "slideup"
            val direction = if (vertical) 1f else if (plan.index % 2 == 0) 1f else -1f

            // Outgoing scene glides cleanly out
            canvas.save()
            if (vertical) {
                canvas.translate(0f, -height * 0.24f * eased)
            } else {
                canvas.translate(-direction * width * 0.28f * eased, 0f)
            }
            drawSceneBackdrop(
                canvas = canvas,
                width = width,
                height = height,
                plan = previousPlan,
                progress = 1f,
                alpha = 255,
                sceneAnimation = sceneAnimation,
                colorFilter = colorFilter,
                overrideBitmap = previousEndBitmap,
                rotationDegrees = previousEndRotationDeg,
                isLiveVideo = prevIsVideo,
            )
            canvas.restore()

            // Incoming scene whips cleanly into view
            canvas.save()
            if (vertical) {
                canvas.translate(0f, height * (1f - eased))
            } else {
                canvas.translate(direction * width * (1f - eased), 0f)
            }
            drawSceneBackdrop(
                canvas = canvas,
                width = width,
                height = height,
                plan = plan,
                progress = progress,
                alpha = 255,
                sceneAnimation = sceneAnimation,
                colorFilter = colorFilter,
                overrideBitmap = liveVideoBitmap,
                rotationDegrees = liveVideoRotationDeg,
                isLiveVideo = currentIsVideo,
            )
            canvas.restore()
        } else if (previousPlan != null &&
            effectiveTransition == "radial" &&
            localFrame < FLASH_TRANSITION_FRAMES
        ) {
            // High-energy Action flash + punch crossfade
            val t = (localFrame + 1).toFloat() / FLASH_TRANSITION_FRAMES.toFloat()
            drawSceneBackdrop(
                canvas = canvas,
                width = width,
                height = height,
                plan = previousPlan,
                progress = 1f,
                alpha = 255,
                sceneAnimation = sceneAnimation,
                colorFilter = colorFilter,
                overrideBitmap = previousEndBitmap,
                rotationDegrees = previousEndRotationDeg,
                isLiveVideo = prevIsVideo,
            )
            drawSceneBackdrop(
                canvas = canvas,
                width = width,
                height = height,
                plan = plan,
                progress = progress,
                alpha = (t * 255f).toInt().coerceIn(0, 255),
                sceneAnimation = sceneAnimation,
                colorFilter = colorFilter,
                overrideBitmap = liveVideoBitmap,
                rotationDegrees = liveVideoRotationDeg,
                isLiveVideo = currentIsVideo,
            )
            // Crisp impact flash peaking at midpoint then dissolving instantly
            val flashPeak = sin(t * PI).toFloat().pow(2)
            val flashAlpha = (flashPeak * 115f).toInt().coerceIn(0, 140)
            if (flashAlpha > 4) {
                val flashPaint = Paint().apply {
                    color = Color.argb(flashAlpha, 255, 248, 232)
                }
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), flashPaint)
            }
        } else if (previousPlan != null && localFrame < CROSSFADE_FRAMES) {
            val rawBlend = (localFrame + 1).toFloat() / (CROSSFADE_FRAMES + 1).toFloat()
            val eased = 1f - (1f - rawBlend).pow(3)
            drawSceneBackdrop(
                canvas = canvas,
                width = width,
                height = height,
                plan = previousPlan,
                progress = 1f,
                alpha = 255,
                sceneAnimation = sceneAnimation,
                colorFilter = colorFilter,
                overrideBitmap = previousEndBitmap,
                rotationDegrees = previousEndRotationDeg,
                isLiveVideo = prevIsVideo,
            )
            // Subtle zoom-through settle on incoming crossfade makes cuts feel noticeably smoother
            val incomingScale = 1f + (1f - eased) * 0.055f
            canvas.save()
            canvas.scale(incomingScale, incomingScale, width / 2f, height / 2f)
            drawSceneBackdrop(
                canvas = canvas,
                width = width,
                height = height,
                plan = plan,
                progress = progress,
                alpha = (eased * 255f).toInt().coerceIn(0, 255),
                sceneAnimation = sceneAnimation,
                colorFilter = colorFilter,
                overrideBitmap = liveVideoBitmap,
                rotationDegrees = liveVideoRotationDeg,
                isLiveVideo = currentIsVideo,
            )
            canvas.restore()
        } else {
            drawSceneBackdrop(
                canvas = canvas,
                width = width,
                height = height,
                plan = plan,
                progress = progress,
                alpha = 255,
                sceneAnimation = sceneAnimation,
                colorFilter = colorFilter,
                overrideBitmap = liveVideoBitmap,
                rotationDegrees = liveVideoRotationDeg,
                isLiveVideo = currentIsVideo,
            )
        }

        drawStyleOverlay(canvas, width, height, videoStyle, editingBlueprint?.colorGrade)
        if (!hookTitleText.isNullOrBlank() && globalTimeSec < 1.8f) {
            drawHookTitleCard(
                canvas = canvas,
                width = width,
                height = height,
                title = hookTitleText,
                globalTimeSec = globalTimeSec,
                captionPosition = captionPosition,
            )
        }
        if (captionStyle != CaptionStyle.OFF) {
            AnimatedCaptionEngine.drawAnimatedCaption(
                canvas = canvas,
                width = width,
                height = height,
                timeline = plan.timeline,
                sceneProgress = progress,
                sceneDurationSec = plan.durationSec,
                captionStyle = captionStyle,
                textFontStyle = textFontStyle,
                captionPosition = captionPosition,
            )
        }
        if (!watermarkText.isNullOrBlank()) {
            drawWatermarkBadge(
                canvas = canvas,
                width = width,
                height = height,
                watermarkText = watermarkText,
            )
        }
        if (showProgressBar) {
            drawTimelineProgressBar(
                canvas = canvas,
                width = width,
                height = height,
                globalProgress = globalProgress,
            )
        }
    }

    fun buildDirectorColorFilter(
        colorGrade: String?,
        fallbackStyle: VideoStyle,
    ): ColorMatrixColorFilter? {
        // Explicit monochrome Noir style always wins if the user selected it.
        if (fallbackStyle == VideoStyle.NOIR) {
            return buildStyleColorFilter(VideoStyle.NOIR)
        }
        return when (colorGrade?.trim()?.lowercase()) {
            "cinematic_contrast" -> {
                val cm = ColorMatrix().apply { setSaturation(1.16f) }
                val contrast = ColorMatrix(
                    floatArrayOf(
                        1.14f, 0f, 0f, 0f, -14f,
                        0f, 1.13f, 0f, 0f, -14f,
                        0f, 0f, 1.16f, 0f, -10f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
                cm.postConcat(contrast)
                ColorMatrixColorFilter(cm)
            }

            "vibrant" -> {
                val cm = ColorMatrix().apply { setSaturation(1.36f) }
                val lift = ColorMatrix(
                    floatArrayOf(
                        1.05f, 0f, 0f, 0f, 5f,
                        0f, 1.05f, 0f, 0f, 5f,
                        0f, 0f, 1.05f, 0f, 5f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
                cm.postConcat(lift)
                ColorMatrixColorFilter(cm)
            }

            "dark_cold" -> {
                val cm = ColorMatrix().apply { setSaturation(0.56f) }
                val coldDark = ColorMatrix(
                    floatArrayOf(
                        0.96f, 0f, 0f, 0f, -22f,
                        0f, 1.02f, 0f, 0f, -16f,
                        0f, 0f, 1.14f, 0f, -8f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
                cm.postConcat(coldDark)
                ColorMatrixColorFilter(cm)
            }

            "warm_golden" -> {
                val cm = ColorMatrix().apply { setSaturation(1.12f) }
                val golden = ColorMatrix(
                    floatArrayOf(
                        1.10f, 0.03f, 0f, 0f, 6f,
                        0f, 1.04f, 0f, 0f, 3f,
                        0f, 0f, 0.91f, 0f, -4f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
                cm.postConcat(golden)
                ColorMatrixColorFilter(cm)
            }

            "natural" -> {
                val cm = ColorMatrix().apply { setSaturation(1.06f) }
                val crisp = ColorMatrix(
                    floatArrayOf(
                        1.05f, 0f, 0f, 0f, -4f,
                        0f, 1.05f, 0f, 0f, -4f,
                        0f, 0f, 1.05f, 0f, -4f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
                cm.postConcat(crisp)
                ColorMatrixColorFilter(cm)
            }

            else -> buildStyleColorFilter(fallbackStyle)
        }
    }

    fun buildStyleColorFilter(style: VideoStyle): ColorMatrixColorFilter? {
        return when (style) {
            VideoStyle.NOIR -> {
                val cm = ColorMatrix().apply { setSaturation(0f) }
                val contrast = ColorMatrix(
                    floatArrayOf(
                        1.18f, 0f, 0f, 0f, -18f,
                        0f, 1.18f, 0f, 0f, -18f,
                        0f, 0f, 1.18f, 0f, -18f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
                cm.postConcat(contrast)
                ColorMatrixColorFilter(cm)
            }

            VideoStyle.VIBRANT -> {
                val cm = ColorMatrix().apply { setSaturation(1.36f) }
                ColorMatrixColorFilter(cm)
            }

            VideoStyle.STORYBOOK -> {
                val cm = ColorMatrix(
                    floatArrayOf(
                        1.08f, 0.04f, 0f, 0f, 6f,
                        0f, 1.03f, 0f, 0f, 4f,
                        0f, 0f, 0.92f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
                ColorMatrixColorFilter(cm)
            }

            VideoStyle.CINEMATIC, VideoStyle.MINIMAL -> null
        }
    }

    fun parseSafeColor(hex: String, fallback: Int): Int {
        return runCatching {
            val normalized = if (hex.startsWith("#")) hex else "#$hex"
            Color.parseColor(normalized)
        }.onFailure {
            Log.d(PAINTER_TAG, "Invalid hex color '$hex', using fallback")
        }.getOrDefault(fallback)
    }

    private fun drawSceneBackdrop(
        canvas: Canvas,
        width: Int,
        height: Int,
        plan: SceneRenderPlan,
        progress: Float,
        alpha: Int,
        sceneAnimation: SceneAnimation,
        colorFilter: ColorMatrixColorFilter?,
        overrideBitmap: Bitmap? = null,
        rotationDegrees: Int = 0,
        isLiveVideo: Boolean = false,
    ) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.alpha = alpha
            this.colorFilter = colorFilter
            shader = LinearGradient(
                0f,
                0f,
                width.toFloat(),
                height.toFloat(),
                plan.startColor,
                plan.endColor,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val bmp: Bitmap? = overrideBitmap?.takeIf { !it.isRecycled }
            ?: plan.scene.bitmap?.takeIf { !it.isRecycled }
        if (bmp != null) {
            val isEven = plan.index % 2 == 0
            val wave = sin(progress * 2.0 * PI).toFloat()
            val beatCycles = max(2f, plan.durationSec * 1.6f)
            val beatWave = abs(sin(progress * beatCycles * PI)).toFloat()
            val directorMotion = plan.scene.cameraMotion?.trim()?.lowercase()

            val zoom: Float
            val panX: Float
            val panY: Float
            val extraRotationDeg: Float

            if (sceneAnimation == SceneAnimation.STATIC) {
                zoom = 1.01f
                panX = 0f
                panY = 0f
                extraRotationDeg = 0f
            } else if (isLiveVideo) {
                // Real moving video footage already has camera motion; apply tasteful director punch/shake/zoom.
                when (directorMotion) {
                    "punch_zoom" -> {
                        val punch = exp(-progress * 6.5).toFloat() * sin(progress * PI * 3.0).toFloat()
                        zoom = 1.03f + abs(punch) * 0.08f + (0.03f * progress)
                        panX = 0f
                        panY = 0f
                        extraRotationDeg = 0f
                    }

                    "shake" -> {
                        val damp = exp(-progress * 3.5).toFloat()
                        zoom = 1.07f
                        panX = sin(progress * 34.0).toFloat() * width * 0.012f * damp
                        panY = sin(progress * 47.0).toFloat() * height * 0.010f * damp
                        extraRotationDeg = sin(progress * 29.0).toFloat() * 0.9f * damp
                    }

                    "slow_zoom_out" -> {
                        zoom = 1.08f - (0.06f * progress)
                        panX = 0f
                        panY = 0f
                        extraRotationDeg = 0f
                    }

                    else -> {
                        zoom = when (sceneAnimation) {
                            SceneAnimation.PULSE_BEAT -> 1.01f + (0.04f * beatWave * beatWave)
                            else -> 1.01f + (0.04f * progress)
                        }
                        panX = 0f
                        panY = 0f
                        extraRotationDeg = 0f
                    }
                }
            } else if (directorMotion != null && sceneAnimation == SceneAnimation.ZOOM_IN) {
                // Default ZOOM_IN allows the AI Director's per-scene camera_motion to shine dynamically.
                when (directorMotion) {
                    "punch_zoom" -> {
                        val snap = if (progress < 0.20f) {
                            val k = progress / 0.20f
                            1.04f + 0.16f * (1f - (1f - k).pow(3))
                        } else {
                            1.20f - 0.06f * ((progress - 0.20f) / 0.80f)
                        }
                        zoom = snap
                        panX = 0f
                        panY = 0f
                        extraRotationDeg = 0f
                    }

                    "slow_zoom_out" -> {
                        zoom = 1.18f - (0.14f * progress)
                        panX = 0f
                        panY = 0f
                        extraRotationDeg = 0f
                    }

                    "pan_right" -> {
                        zoom = 1.18f
                        val panRange = width * 0.075f
                        panX = -panRange + (2f * panRange * progress)
                        panY = 0f
                        extraRotationDeg = 0f
                    }

                    "shake" -> {
                        val damp = 0.35f + 0.65f * exp(-progress * 3.0).toFloat()
                        zoom = 1.12f + (0.04f * progress)
                        panX = sin(progress * 38.0).toFloat() * width * 0.016f * damp
                        panY = sin(progress * 51.0).toFloat() * height * 0.012f * damp
                        extraRotationDeg = sin(progress * 31.0).toFloat() * 1.4f * damp
                    }

                    else -> {
                        // slow_zoom_in
                        zoom = 1.04f + (0.14f * progress)
                        val panRange = width * 0.02f
                        panX = if (isEven) -panRange + (2f * panRange * progress) else panRange - (2f * panRange * progress)
                        panY = 0f
                        extraRotationDeg = 0f
                    }
                }
            } else {
                when (sceneAnimation) {
                    SceneAnimation.ZOOM_IN -> {
                        zoom = if (isEven) 1.04f + (0.14f * progress) else 1.18f - (0.14f * progress)
                        val panRange = width * 0.025f
                        panX = if (isEven) -panRange + (2f * panRange * progress) else panRange - (2f * panRange * progress)
                        panY = 0f
                        extraRotationDeg = 0f
                    }

                    SceneAnimation.PAN_DRIFT -> {
                        zoom = 1.20f
                        val panRange = width * 0.085f
                        panX = if (isEven) -panRange + (2f * panRange * progress) else panRange - (2f * panRange * progress)
                        panY = 0f
                        extraRotationDeg = 0f
                    }

                    SceneAnimation.PULSE_BEAT -> {
                        zoom = 1.04f + (0.11f * beatWave * beatWave)
                        panX = 0f
                        panY = 0f
                        extraRotationDeg = 0f
                    }

                    SceneAnimation.FLOAT_WAVE -> {
                        zoom = 1.14f
                        panX = sin(progress * PI).toFloat() * width * 0.02f
                        panY = wave * height * 0.024f
                        extraRotationDeg = wave * 2.0f
                    }

                    SceneAnimation.SLIDE_SWIPE -> {
                        zoom = 1.06f + (0.06f * progress)
                        panX = 0f
                        panY = 0f
                        extraRotationDeg = 0f
                    }

                    SceneAnimation.STATIC -> {
                        zoom = 1.01f
                        panX = 0f
                        panY = 0f
                        extraRotationDeg = 0f
                    }
                }
            }

            val normRot = ((rotationDegrees % 360) + 360) % 360
            val swapAxes = normRot == 90 || normRot == 270
            val effectiveSrcW = if (swapAxes) bmp.height.toFloat() else bmp.width.toFloat()
            val effectiveSrcH = if (swapAxes) bmp.width.toFloat() else bmp.height.toFloat()

            val baseScale = max(
                width.toFloat() / effectiveSrcW,
                height.toFloat() / effectiveSrcH,
            )
            val scale = baseScale * zoom
            val matrix = Matrix().apply {
                postTranslate(-bmp.width / 2f, -bmp.height / 2f)
                if (normRot != 0) {
                    postRotate(normRot.toFloat())
                }
                postScale(scale, scale)
                if (extraRotationDeg != 0f) {
                    postRotate(extraRotationDeg)
                }
                postTranslate(width / 2f + panX, height / 2f + panY)
            }
            val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
                this.alpha = alpha
                this.colorFilter = colorFilter
            }
            canvas.drawBitmap(bmp, matrix, imgPaint)
        }
    }

    private fun drawStyleOverlay(
        canvas: Canvas,
        width: Int,
        height: Int,
        style: VideoStyle,
        colorGrade: String? = null,
    ) {
        // Keep the center focal area bright and crisp while framing the top subtly
        // and anchoring contrast behind the lower caption safe zone.
        val colors = when (style) {
            VideoStyle.CINEMATIC -> intArrayOf(0x2E060A14, 0x00000000, 0x16060A14, 0x9E04070E.toInt())
            VideoStyle.STORYBOOK -> intArrayOf(0x1E382210, 0x00000000, 0x141A1008, 0x8A120A05.toInt())
            VideoStyle.MINIMAL -> intArrayOf(0x1A101218, 0x00000000, 0x12101218, 0x72101218)
            VideoStyle.VIBRANT -> intArrayOf(0x18000000, 0x00000000, 0x10000000, 0x82000000.toInt())
            VideoStyle.NOIR -> intArrayOf(0x38000000, 0x12000000, 0x26000000, 0xB2000000.toInt())
        }
        val scrimPaint = Paint(Paint.DITHER_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                0f,
                height.toFloat(),
                colors,
                floatArrayOf(0f, 0.22f, 0.62f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

        // Add atmospheric dark radial vignette for Horror (dark_cold) and subtle cinematic edge framing for Action
        val normalizedGrade = colorGrade?.trim()?.lowercase()
        if (normalizedGrade == "dark_cold" || normalizedGrade == "cinematic_contrast") {
            val edgeAlpha = if (normalizedGrade == "dark_cold") 0xB8 else 0x58
            val radius = max(width, height) * 0.72f
            val vignettePaint = Paint(Paint.DITHER_FLAG).apply {
                shader = RadialGradient(
                    width / 2f,
                    height / 2f,
                    radius,
                    intArrayOf(0x00000000, 0x00000000, Color.argb(edgeAlpha, 2, 5, 12)),
                    floatArrayOf(0f, 0.56f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), vignettePaint)
        }
    }

    private fun drawHookTitleCard(
        canvas: Canvas,
        width: Int,
        height: Int,
        title: String,
        globalTimeSec: Float,
        captionPosition: CaptionPosition,
    ) {
        val cleaned = title.trim().take(54)
        if (cleaned.isEmpty()) return
        val fadeIn = (globalTimeSec / 0.24f).coerceIn(0f, 1f)
        val fadeOut = if (globalTimeSec > 1.35f) (1f - (globalTimeSec - 1.35f) / 0.45f).coerceIn(0f, 1f) else 1f
        val alphaFactor = fadeIn * fadeOut
        if (alphaFactor <= 0.02f) return

        val scale = (min(width, height).toFloat() / 720f).coerceIn(0.85f, 2.0f)
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((alphaFactor * 255f).toInt().coerceIn(0, 255), 255, 255, 255)
            textSize = (if (height > width) 38f else 32f) * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(8f * scale, 0f, 2f * scale, Color.argb((alphaFactor * 180f).toInt(), 0, 0, 0))
        }
        val maxTextW = (width * 0.78f).toInt().coerceAtLeast(160)
        val layout = StaticLayout.Builder.obtain(cleaned, 0, cleaned.length, textPaint, maxTextW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .setIncludePad(false)
            .build()

        val cardW = (0 until layout.lineCount).maxOfOrNull { layout.getLineWidth(it) } ?: maxTextW.toFloat()
        val padH = 26f * scale
        val padV = 16f * scale
        val boxW = min(width * 0.88f, cardW + padH * 2f)
        val boxH = layout.height + padV * 2f
        val anchorCenterY = if (captionPosition == CaptionPosition.TOP) {
            height * 0.36f
        } else {
            height * 0.16f
        }
        val slideOffset = (1f - fadeIn) * 18f * scale
        val rect = RectF(
            (width - boxW) / 2f,
            anchorCenterY - boxH / 2f + slideOffset,
            (width + boxW) / 2f,
            anchorCenterY + boxH / 2f + slideOffset,
        )

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((alphaFactor * 188f).toInt().coerceIn(0, 200), 10, 14, 22)
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * scale
            color = Color.argb((alphaFactor * 115f).toInt().coerceIn(0, 140), 255, 255, 255)
        }
        val radius = 20f * scale
        canvas.drawRoundRect(rect, radius, radius, bgPaint)
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        canvas.save()
        canvas.translate((width - maxTextW) / 2f, rect.top + padV)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawWatermarkBadge(
        canvas: Canvas,
        width: Int,
        height: Int,
        watermarkText: String,
    ) {
        val cleaned = watermarkText.trim().take(28)
        if (cleaned.isEmpty()) return
        val scale = (min(width, height).toFloat() / 720f).coerceIn(0.85f, 2.0f)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 255, 255, 255)
            textSize = 22f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(4f * scale, 0f, 1f * scale, Color.argb(140, 0, 0, 0))
        }
        val tw = textPaint.measureText(cleaned)
        val padH = 14f * scale
        val padV = 7f * scale
        val margin = 24f * scale
        val top = margin + (if (height > width) 28f * scale else 12f * scale)
        val rect = RectF(
            width - margin - tw - padH * 2f,
            top,
            width - margin,
            top + textPaint.textSize + padV * 2f,
        )
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(104, 8, 12, 18)
        }
        canvas.drawRoundRect(rect, 999f, 999f, bgPaint)
        val fm = textPaint.fontMetrics
        val baseline = rect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(cleaned, rect.left + padH, baseline, textPaint)
    }

    private fun drawTimelineProgressBar(
        canvas: Canvas,
        width: Int,
        height: Int,
        globalProgress: Float,
    ) {
        val scale = (min(width, height).toFloat() / 720f).coerceIn(0.85f, 2.0f)
        val barH = 8f * scale
        val trackPaint = Paint().apply {
            color = Color.argb(95, 255, 255, 255)
        }
        val fillPaint = Paint().apply {
            color = Color.rgb(16, 185, 129)
        }
        val top = height - barH
        canvas.drawRect(0f, top, width.toFloat(), height.toFloat(), trackPaint)
        val fillW = (width * globalProgress.coerceIn(0.01f, 1f))
        canvas.drawRect(0f, top, fillW, height.toFloat(), fillPaint)
    }
}
