package com.example.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.Mp4Muxer
import com.example.data.BackgroundMusicMood
import com.example.data.CaptionPosition
import com.example.data.CaptionStyle
import com.example.data.EditingBlueprint
import com.example.data.ExportQuality
import com.example.data.SceneAnimation
import com.example.data.TextFontStyle
import com.example.data.VideoStyle
import com.example.diagnostics.BideoDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToLong

private const val TAG = "OnDeviceMp4Renderer"

data class RenderedSceneInput(
    val narration: String,
    val bitmap: Bitmap?,
    val bgStartHex: String,
    val bgEndHex: String,
    val audio: SynthesizedAudioClip,
    val videoFile: File? = null,
    val videoRotationDegrees: Int = 0,
    val cameraMotion: String? = null,
    val sfxKeyword: String? = null,
    val sfxTiming: String = "start",
    val sfxPcmBytes: ByteArray? = null,
    val sfxSyncAtMs: Long = 0L,
    val sfxGainLinear: Float = 0.30f,
)

/**
 * Encodes a genuine, playable, shareable MP4 file on-device using MediaCodec +
 * Jetpack Media3's pure-JVM Mp4Muxer (completely eliminating native Stagefright
 * MediaMuxer / MPEG4Writer track lifecycle errors on emulators and physical devices).
 */
@OptIn(UnstableApi::class)
class OnDeviceMp4Renderer {

    suspend fun renderToMp4(
        scenes: List<RenderedSceneInput>,
        aspectRatio: String,
        outputFile: File,
        videoStyle: VideoStyle = VideoStyle.CINEMATIC,
        sceneAnimation: SceneAnimation = SceneAnimation.ZOOM_IN,
        captionStyle: CaptionStyle = CaptionStyle.POP,
        captionPosition: CaptionPosition = CaptionPosition.BOTTOM,
        textFontStyle: TextFontStyle = TextFontStyle.BOLD_IMPACT,
        backgroundMusic: BackgroundMusicMood = BackgroundMusicMood.CINEMATIC,
        musicVolume: Float = 0.70f,
        sfxVolume: Float = 0.75f,
        exportQuality: ExportQuality = ExportQuality.STANDARD,
        hookTitleText: String? = null,
        showProgressBar: Boolean = false,
        watermarkText: String? = null,
        editingBlueprint: EditingBlueprint? = null,
        bgmPcmBytes: ByteArray? = null,
        onProgress: (Float) -> Unit = {},
    ): File = withContext(Dispatchers.Default) {
        val isPortrait = aspectRatio == "9:16"
        val tmpOut = File(outputFile.parentFile, "${outputFile.name}.tmp")
        if (tmpOut.exists()) tmpOut.delete()

        val styleColorFilter = SceneFramePainter.buildDirectorColorFilter(
            colorGrade = editingBlueprint?.colorGrade,
            fallbackStyle = videoStyle,
        )

        val qualityTiers = buildRenderQualityTiers(exportQuality, isPortrait)
        val baseEncoders = selectCandidateAvcEncoders()
        val encoderAttempts = if (baseEncoders.firstOrNull() != null) {
            baseEncoders + listOf(baseEncoders.first())
        } else {
            baseEncoders
        }

        // Give any just-disposed ExoPlayer preview screen a moment to release its codec slot
        // before opening the AVC encoder on resource-constrained devices/emulators.
        delay(180L)

        val cachedAudioByFps = mutableMapOf<Int, Pair<List<SceneRenderPlan>, EncodedAudioTrack?>>()
        var lastError: Throwable? = null
        var succeeded = false

        outer@ for ((tierIdx, tier) in qualityTiers.withIndex()) {
            val (scenePlans, encodedAudio) = cachedAudioByFps.getOrPut(tier.fps) {
                preparePlansAndAudio(
                    scenes = scenes,
                    fps = tier.fps,
                    captionStyle = captionStyle,
                    backgroundMusic = backgroundMusic,
                    musicVolume = musicVolume,
                    sfxVolume = sfxVolume,
                    editingBlueprint = editingBlueprint,
                    bgmPcmBytes = bgmPcmBytes,
                )
            }
            val totalFrames = scenePlans.sumOf { it.frameCount }.coerceAtLeast(1)

            for ((attemptIdx, codecName) in encoderAttempts.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (tmpOut.exists()) tmpOut.delete()
                try {
                    encodeVideoAndMux(
                        codecName = codecName,
                        width = tier.width,
                        height = tier.height,
                        fps = tier.fps,
                        bitRateBps = tier.bitRateBps,
                        scenePlans = scenePlans,
                        totalFrames = totalFrames,
                        videoStyle = videoStyle,
                        sceneAnimation = sceneAnimation,
                        captionStyle = captionStyle,
                        captionPosition = captionPosition,
                        textFontStyle = textFontStyle,
                        hookTitleText = hookTitleText,
                        showProgressBar = showProgressBar,
                        watermarkText = watermarkText,
                        styleColorFilter = styleColorFilter,
                        editingBlueprint = editingBlueprint,
                        encodedAudio = encodedAudio,
                        tmpOut = tmpOut,
                        onProgress = onProgress,
                    )
                    if (tmpOut.exists() && tmpOut.length() >= 1024) {
                        succeeded = true
                        if (tierIdx > 0) {
                            Log.i(TAG, "Video rendered cleanly on fallback tier ${tier.width}x${tier.height}@${tier.fps}fps")
                        }
                        break@outer
                    }
                } catch (oom: OutOfMemoryError) {
                    currentCoroutineContext().ensureActive()
                    lastError = RuntimeException("Out of memory encoding ${tier.width}x${tier.height}", oom)
                    Log.w(TAG, "OOM at ${tier.width}x${tier.height} with '${codecName ?: "default"}'; stepping down quality", oom)
                    BideoDiagnostics.recordError("Render", oom, "${codecName ?: "default"} ${tier.width}x${tier.height}")
                    System.gc()
                    break
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    lastError = e
                    Log.w(
                        TAG,
                        "AVC encoder '${codecName ?: "default"}' failed at ${tier.width}x${tier.height}@${tier.fps}fps (attempt ${attemptIdx + 1}); backing off",
                        e,
                    )
                    BideoDiagnostics.recordError("Render", e, "${codecName ?: "default"} ${tier.width}x${tier.height}@${tier.fps}fps")
                    if (attemptIdx < encoderAttempts.lastIndex) {
                        val backoffMs = if (StudioCodecFactory.isResourceReclaimedError(e)) 650L else 280L
                        delay(backoffMs)
                    }
                }
            }
            if (tierIdx < qualityTiers.lastIndex) {
                Log.w(TAG, "Stepping down export tier from ${tier.width}x${tier.height}@${tier.fps}fps for encoder compatibility")
                delay(200L)
            }
        }

        if (!succeeded || !tmpOut.exists() || tmpOut.length() < 1024) {
            runCatching { tmpOut.delete() }
            val reason = lastError?.message?.take(80)?.let { " ($it)" }.orEmpty()
            throw IllegalStateException(
                "Video encoding failed across available codecs$reason",
                lastError,
            )
        }

        if (outputFile.exists()) outputFile.delete()
        if (!tmpOut.renameTo(outputFile)) {
            tmpOut.copyTo(outputFile, overwrite = true)
            tmpOut.delete()
        }
        outputFile
    }

    internal data class RenderQualityTier(
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitRateBps: Int,
    )

    internal fun buildRenderQualityTiers(
        requested: ExportQuality,
        isPortrait: Boolean,
    ): List<RenderQualityTier> {
        fun tierOf(wPortrait: Int, hPortrait: Int, fps: Int, bitRate: Int): RenderQualityTier =
            if (isPortrait) {
                RenderQualityTier(wPortrait, hPortrait, fps, bitRate)
            } else {
                RenderQualityTier(hPortrait, wPortrait, fps, bitRate)
            }

        val tiers = mutableListOf<RenderQualityTier>()
        if (requested == ExportQuality.HD) {
            tiers.add(
                tierOf(
                    wPortrait = ExportQuality.HD.portraitWidth,
                    hPortrait = ExportQuality.HD.portraitHeight,
                    fps = ExportQuality.HD.fps,
                    bitRate = ExportQuality.HD.bitRateBps,
                )
            )
        }
        tiers.add(
            tierOf(
                wPortrait = ExportQuality.STANDARD.portraitWidth,
                hPortrait = ExportQuality.STANDARD.portraitHeight,
                fps = ExportQuality.STANDARD.fps,
                bitRate = ExportQuality.STANDARD.bitRateBps,
            )
        )
        // Compact 16-pixel-aligned emergency tier for constrained devices/emulators
        tiers.add(tierOf(wPortrait = 544, hPortrait = 960, fps = 24, bitRate = 2_000_000))
        return tiers
    }

    private fun preparePlansAndAudio(
        scenes: List<RenderedSceneInput>,
        fps: Int,
        captionStyle: CaptionStyle,
        backgroundMusic: BackgroundMusicMood,
        musicVolume: Float,
        sfxVolume: Float,
        editingBlueprint: EditingBlueprint?,
        bgmPcmBytes: ByteArray?,
    ): Pair<List<SceneRenderPlan>, EncodedAudioTrack?> {
        // 1. Plan frame-locked scene durations so video cuts, spoken audio, and word-level captions
        // stay 100% locked with 0ms cumulative drift across rapid word-matched visual beats.
        val scenePlans = scenes.mapIndexed { idx, scene ->
            val minDurationSec = 1.2f
            val pcmSec = scene.audio.pcmBytes?.let { bytes ->
                val bytesPerSec = scene.audio.sampleRate.coerceAtLeast(8_000) *
                    scene.audio.channelCount.coerceIn(1, 2) * 2
                bytes.size.toFloat() / bytesPerSec.toFloat()
            } ?: 0f
            val rawDurationSec = max(minDurationSec, max(scene.audio.durationMs / 1000f, pcmSec))
            val frameCount = max((fps * minDurationSec).toInt(), ceil(rawDurationSec * fps).toInt())
            val exactDurationSec = frameCount.toFloat() / fps.toFloat()
            val timeline = AnimatedCaptionEngine.buildAudioAlignedTimeline(
                narration = scene.narration,
                captionStyle = captionStyle,
                pcmBytes = scene.audio.pcmBytes,
                sampleRate = scene.audio.sampleRate,
                channelCount = scene.audio.channelCount,
                sceneDurationSec = exactDurationSec,
            )
            SceneRenderPlan(
                index = idx,
                scene = scene,
                timeline = timeline,
                durationSec = exactDurationSec,
                frameCount = frameCount,
                startColor = SceneFramePainter.parseSafeColor(scene.bgStartHex, 0xFF16213E.toInt()),
                endColor = SceneFramePainter.parseSafeColor(scene.bgEndHex, 0xFF0F3460.toInt()),
            )
        }
        val exactSceneDurationsMs = scenePlans.map { plan ->
            ((plan.frameCount.toDouble() * 1000.0) / fps.toDouble()).roundToLong().coerceAtLeast(1_200L)
        }

        // 2. Assemble uniformly resampled mastered voiceover + genre-tuned ducked BGM + timed per-scene SFX.
        val sfxCues = buildList {
            var cursorMs = 0L
            scenes.forEachIndexed { idx, scene ->
                val durMs = exactSceneDurationsMs.getOrElse(idx) { 1_500L }
                val kw = scene.sfxKeyword?.trim()
                if (!kw.isNullOrBlank()) {
                    val offsetMs = if (scene.sfxTiming.equals("middle", ignoreCase = true)) {
                        (durMs * 42L) / 100L
                    } else {
                        60L
                    }
                    val targetMs = cursorMs + offsetMs
                    val alignedStartMs = (targetMs - scene.sfxSyncAtMs.coerceIn(0L, 1_200L)).coerceAtLeast(0L)
                    add(
                        StudioAudioMixer.TimedSfxCue(
                            sfxKeyword = kw,
                            startMs = alignedStartMs,
                            decodedPcm = scene.sfxPcmBytes,
                            gainLinear = scene.sfxGainLinear,
                        )
                    )
                }
                cursorMs += durMs
            }
        }
        val hasAudioOrMusic = scenes.any { it.audio.pcmBytes != null && it.audio.pcmBytes.isNotEmpty() } ||
            backgroundMusic != BackgroundMusicMood.NONE ||
            sfxCues.isNotEmpty()
        val encodedAudio = if (hasAudioOrMusic) {
            val masterRate = StudioAudioMixer.MASTER_SAMPLE_RATE
            val assembledVoice = StudioAudioMixer.assembleSceneVoiceTrackExact(
                clips = scenes.map { it.audio },
                exactSceneDurationsMs = exactSceneDurationsMs,
                targetSampleRate = masterRate,
            )
            val mixedPcm = StudioAudioMixer.mixWithDirectorAudio(
                voicePcm = assembledVoice,
                mood = backgroundMusic,
                genre = editingBlueprint?.genre,
                sfxCues = sfxCues,
                sampleRate = masterRate,
                bgmPcmBytes = bgmPcmBytes,
                musicVolume = musicVolume,
                sfxVolume = sfxVolume,
            )
            if (mixedPcm.isNotEmpty()) {
                encodeAacTrackSafely(
                    pcmBytes = mixedPcm,
                    sampleRate = masterRate,
                    channels = 1,
                )
            } else {
                null
            }
        } else {
            null
        }
        return scenePlans to encodedAudio
    }

    private suspend fun encodeVideoAndMux(
        codecName: String?,
        width: Int,
        height: Int,
        fps: Int,
        bitRateBps: Int,
        scenePlans: List<SceneRenderPlan>,
        totalFrames: Int,
        videoStyle: VideoStyle,
        sceneAnimation: SceneAnimation,
        captionStyle: CaptionStyle,
        captionPosition: CaptionPosition,
        textFontStyle: TextFontStyle,
        hookTitleText: String?,
        showProgressBar: Boolean,
        watermarkText: String?,
        styleColorFilter: ColorMatrixColorFilter?,
        editingBlueprint: EditingBlueprint?,
        encodedAudio: EncodedAudioTrack?,
        tmpOut: File,
        onProgress: (Float) -> Unit,
    ) {
        val videoEncoder = if (codecName != null) {
            MediaCodec.createByCodecName(codecName)
        } else {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        }

        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitRateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }

        val frameBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val frameCanvas = Canvas(frameBitmap)
        val argbPixels = IntArray(width * height)

        var videoOutputFormat: MediaFormat? = null
        var videoCodecConfigBytes: ByteArray? = null
        var lastVideoPtsUs = -1L
        val videoBufferInfo = MediaCodec.BufferInfo()
        val videoPackets = mutableListOf<EncodedPacket>()

        fun onVideoSampleEncoded(data: ByteArray, info: MediaCodec.BufferInfo) {
            val isKeyFrame = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
            // Drop any leading delta frames before the initial IDR sync frame.
            if (videoPackets.isEmpty() && !isKeyFrame) return
            val safePts = max(lastVideoPtsUs + 1L, max(0L, info.presentationTimeUs))
            lastVideoPtsUs = safePts
            val flags = if (isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            videoPackets.add(EncodedPacket(bytes = data, ptsUs = safePts, flags = flags))
        }

        var previousEndFrame: Bitmap? = null
        var previousEndRotation = 0

        try {
            videoEncoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            videoEncoder.start()

            var renderedFrames = 0
            var lastReportedPct = -1

            for ((planIdx, plan) in scenePlans.withIndex()) {
                val previousPlan = scenePlans.getOrNull(planIdx - 1)
                val clipFile = plan.scene.videoFile?.takeIf { it.exists() && it.length() > 0L }
                val videoReader = if (clipFile != null) {
                    SceneVideoFrameReader(
                        file = clipFile,
                        maxDecodeEdge = max(width, height),
                        fallbackPoster = plan.scene.bitmap,
                    )
                } else {
                    null
                }
                val activeRotation = videoReader?.rotationDegrees ?: plan.scene.videoRotationDegrees
                var lastDrawnVideoFrame: Bitmap? = null

                try {
                    for (localFrame in 0 until plan.frameCount) {
                        currentCoroutineContext().ensureActive()

                        // Sample captions & motion at the exact audio midpoint of this 41.67ms frame slice
                        val progress = (localFrame + 0.5f) / max(1, plan.frameCount).toFloat()
                        val sceneTimeUs = (localFrame.toLong() * 1_000_000L) / fps.toLong()
                        val liveFrame = videoReader?.frameAt(sceneTimeUs)
                        if (liveFrame != null && !liveFrame.isRecycled) {
                            lastDrawnVideoFrame = liveFrame
                        }

                        val globalTimeSec = renderedFrames.toFloat() / fps.toFloat()
                        val globalProgress = renderedFrames.toFloat() / totalFrames.coerceAtLeast(1).toFloat()
                        SceneFramePainter.renderFrame(
                            canvas = frameCanvas,
                            width = width,
                            height = height,
                            plan = plan,
                            previousPlan = previousPlan,
                            localFrame = localFrame,
                            progress = progress,
                            videoStyle = videoStyle,
                            sceneAnimation = sceneAnimation,
                            captionStyle = captionStyle,
                            textFontStyle = textFontStyle,
                            colorFilter = styleColorFilter,
                            liveVideoBitmap = liveFrame,
                            liveVideoRotationDeg = activeRotation,
                            previousEndBitmap = previousEndFrame,
                            previousEndRotationDeg = previousEndRotation,
                            editingBlueprint = editingBlueprint,
                            captionPosition = captionPosition,
                            hookTitleText = hookTitleText,
                            globalTimeSec = globalTimeSec,
                            globalProgress = globalProgress,
                            showProgressBar = showProgressBar,
                            watermarkText = watermarkText,
                        )

                        frameBitmap.getPixels(argbPixels, 0, width, 0, 0, width, height)
                        val ptsUs = (renderedFrames.toLong() * 1_000_000L) / fps.toLong()

                        queueVideoFrame(
                            encoder = videoEncoder,
                            argb = argbPixels,
                            width = width,
                            height = height,
                            ptsUs = ptsUs,
                            bufferInfo = videoBufferInfo,
                            onFormatChanged = { fmt -> if (videoOutputFormat == null) videoOutputFormat = fmt },
                            onCodecConfig = { cfg -> if (videoCodecConfigBytes == null) videoCodecConfigBytes = cfg },
                            onSample = ::onVideoSampleEncoded,
                        )

                        drainEncoder(
                            encoder = videoEncoder,
                            bufferInfo = videoBufferInfo,
                            endOfStream = false,
                            onFormatChanged = { fmt -> if (videoOutputFormat == null) videoOutputFormat = fmt },
                            onCodecConfig = { cfg -> if (videoCodecConfigBytes == null) videoCodecConfigBytes = cfg },
                            onSample = ::onVideoSampleEncoded,
                        )

                        renderedFrames++
                        val pct = (renderedFrames * 92) / totalFrames
                        if (pct != lastReportedPct && (pct % 4 == 0 || pct >= 92)) {
                            lastReportedPct = pct
                            onProgress(pct / 100f)
                        }
                    }

                    // Snapshot the final frame of this video clip so the next scene transitions cleanly out of it.
                    val newPrevSnapshot = lastDrawnVideoFrame?.takeIf { !it.isRecycled }?.let { src ->
                        runCatching { src.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                    }
                    runCatching { previousEndFrame?.recycle() }
                    previousEndFrame = newPrevSnapshot
                    previousEndRotation = if (newPrevSnapshot != null) activeRotation else 0
                } finally {
                    runCatching { videoReader?.close() }
                }
            }

            queueVideoEos(
                encoder = videoEncoder,
                ptsUs = (renderedFrames.toLong() * 1_000_000L) / fps.toLong(),
                bufferInfo = videoBufferInfo,
                onFormatChanged = { fmt -> if (videoOutputFormat == null) videoOutputFormat = fmt },
                onCodecConfig = { cfg -> if (videoCodecConfigBytes == null) videoCodecConfigBytes = cfg },
                onSample = ::onVideoSampleEncoded,
            )

            drainEncoder(
                encoder = videoEncoder,
                bufferInfo = videoBufferInfo,
                endOfStream = true,
                onFormatChanged = { fmt -> if (videoOutputFormat == null) videoOutputFormat = fmt },
                onCodecConfig = { cfg -> if (videoCodecConfigBytes == null) videoCodecConfigBytes = cfg },
                onSample = ::onVideoSampleEncoded,
            )
        } finally {
            runCatching { previousEndFrame?.recycle() }
            runCatching { frameBitmap.recycle() }
            runCatching { videoEncoder.stop() }
            runCatching { videoEncoder.release() }
        }

        if (videoPackets.isEmpty()) {
            error("AVC encoder produced zero video frames.")
        }

        val media3VideoFormat = buildVideoTrackFormat(
            mediaFormat = videoOutputFormat,
            fallbackConfigBytes = videoCodecConfigBytes,
            width = width,
            height = height,
            fps = fps,
        )

        // 3. Mux encoded video (+ optional AAC audio) using Media3's pure-JVM Mp4Muxer.
        // If audio track muxing fails for any reason, retry cleanly video-only.
        val muxWithAudioResult = runCatching {
            muxTracksWithMedia3(
                outputFile = tmpOut,
                videoFormat = media3VideoFormat,
                videoPackets = videoPackets,
                audioTrack = encodedAudio,
            )
        }
        if (muxWithAudioResult.isFailure && encodedAudio != null) {
            Log.w(TAG, "Muxing with audio failed; retrying video-only MP4", muxWithAudioResult.exceptionOrNull())
            if (tmpOut.exists()) tmpOut.delete()
            muxTracksWithMedia3(
                outputFile = tmpOut,
                videoFormat = media3VideoFormat,
                videoPackets = videoPackets,
                audioTrack = null,
            )
        } else {
            muxWithAudioResult.getOrThrow()
        }
        onProgress(1f)
    }

    internal fun muxTracksWithMedia3(
        outputFile: File,
        videoFormat: Format,
        videoPackets: List<EncodedPacket>,
        audioTrack: EncodedAudioTrack?,
    ) {
        val fos = FileOutputStream(outputFile)
        var muxer: Mp4Muxer? = null
        try {
            val mp4Muxer = Mp4Muxer.Builder(fos)
                .setSampleCopyingEnabled(true)
                .build()
            muxer = mp4Muxer

            val videoTrackId = mp4Muxer.addTrack(videoFormat)
            val audioTrackId = if (audioTrack != null && audioTrack.packets.isNotEmpty()) {
                mp4Muxer.addTrack(audioTrack.format)
            } else {
                -1
            }

            // Interleave video and audio packets in chronological PTS order for smooth streaming playback.
            var vIdx = 0
            var aIdx = 0
            val audioPackets = if (audioTrackId >= 0) audioTrack!!.packets else emptyList()

            val sampleInfo = MediaCodec.BufferInfo()
            while (vIdx < videoPackets.size || aIdx < audioPackets.size) {
                val writeVideo = when {
                    vIdx >= videoPackets.size -> false
                    aIdx >= audioPackets.size -> true
                    else -> videoPackets[vIdx].ptsUs <= audioPackets[aIdx].ptsUs
                }
                if (writeVideo) {
                    val pkt = videoPackets[vIdx++]
                    sampleInfo.set(0, pkt.bytes.size, pkt.ptsUs, pkt.flags)
                    mp4Muxer.writeSampleData(
                        videoTrackId,
                        ByteBuffer.wrap(pkt.bytes),
                        sampleInfo,
                    )
                } else {
                    val pkt = audioPackets[aIdx++]
                    sampleInfo.set(0, pkt.bytes.size, pkt.ptsUs, pkt.flags)
                    mp4Muxer.writeSampleData(
                        audioTrackId,
                        ByteBuffer.wrap(pkt.bytes),
                        sampleInfo,
                    )
                }
            }
        } finally {
            runCatching { muxer?.close() }
                .onFailure {
                    Log.w(TAG, "Mp4Muxer close warning", it)
                    BideoDiagnostics.recordError("Render", it, "Mp4Muxer.close")
                }
            runCatching { fos.close() }
        }
    }

    private fun buildVideoTrackFormat(
        mediaFormat: MediaFormat?,
        fallbackConfigBytes: ByteArray?,
        width: Int,
        height: Int,
        fps: Int,
    ): Format {
        val rawCsd = if (mediaFormat != null) extractInitializationData(mediaFormat) else emptyList()
        val splitCsd = normalizeAvcInitData(
            if (rawCsd.isNotEmpty()) rawCsd else listOfNotNull(fallbackConfigBytes),
        )
        return Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(width)
            .setHeight(height)
            .setFrameRate(fps.toFloat())
            .setInitializationData(splitCsd)
            .build()
    }

    private fun queueVideoFrame(
        encoder: MediaCodec,
        argb: IntArray,
        width: Int,
        height: Int,
        ptsUs: Long,
        bufferInfo: MediaCodec.BufferInfo,
        onFormatChanged: (MediaFormat) -> Unit,
        onCodecConfig: (ByteArray) -> Unit,
        onSample: (ByteArray, MediaCodec.BufferInfo) -> Unit,
    ) {
        var attempts = 0
        while (attempts < 400) {
            val inIdx = encoder.dequeueInputBuffer(10_000L)
            if (inIdx >= 0) {
                // Request getInputImage() FIRST without calling getInputBuffer() beforehand,
                // because Android MediaCodec invalidates prior Buffer/Image handles on the same index.
                val image = runCatching { encoder.getInputImage(inIdx) }.getOrNull()
                if (image != null) {
                    writeArgbToYuv420Image(argb, width, height, image)
                    encoder.queueInputBuffer(inIdx, 0, width * height * 3 / 2, ptsUs, 0)
                } else {
                    val inBuf = encoder.getInputBuffer(inIdx)
                        ?: error("MediaCodec returned null input buffer")
                    inBuf.clear()
                    val written = writeArgbToNv12Buffer(argb, width, height, inBuf)
                    encoder.queueInputBuffer(inIdx, 0, written, ptsUs, 0)
                }
                return
            }
            drainEncoder(
                encoder = encoder,
                bufferInfo = bufferInfo,
                endOfStream = false,
                onFormatChanged = onFormatChanged,
                onCodecConfig = onCodecConfig,
                onSample = onSample,
            )
            attempts++
        }
        error("Timed out waiting for video encoder input buffer.")
    }

    private fun queueVideoEos(
        encoder: MediaCodec,
        ptsUs: Long,
        bufferInfo: MediaCodec.BufferInfo,
        onFormatChanged: (MediaFormat) -> Unit,
        onCodecConfig: (ByteArray) -> Unit,
        onSample: (ByteArray, MediaCodec.BufferInfo) -> Unit,
    ) {
        var attempts = 0
        while (attempts < 200) {
            val inIdx = encoder.dequeueInputBuffer(10_000L)
            if (inIdx >= 0) {
                encoder.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                return
            }
            drainEncoder(
                encoder = encoder,
                bufferInfo = bufferInfo,
                endOfStream = false,
                onFormatChanged = onFormatChanged,
                onCodecConfig = onCodecConfig,
                onSample = onSample,
            )
            attempts++
        }
    }

    private fun writeArgbToYuv420Image(
        argb: IntArray,
        width: Int,
        height: Int,
        image: Image,
    ) {
        val planes = image.planes
        val yBuf = planes[0].buffer
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer

        val yRowStride = planes[0].rowStride
        val yPixelStride = planes[0].pixelStride
        val uRowStride = planes[1].rowStride
        val uPixelStride = planes[1].pixelStride
        val vRowStride = planes[2].rowStride
        val vPixelStride = planes[2].pixelStride

        val yCap = yBuf.capacity()
        val uCap = uBuf.capacity()
        val vCap = vBuf.capacity()
        val yRowBytes = if (yPixelStride == 1) ByteArray(width) else null

        var argbIdx = 0
        for (j in 0 until height) {
            val yRowOffset = j * yRowStride
            val evenRow = (j and 1) == 0
            val uvRow = j shr 1
            val uRowOffset = uvRow * uRowStride
            val vRowOffset = uvRow * vRowStride

            for (i in 0 until width) {
                val pixel = argb[argbIdx++]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF

                val y = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255).toByte()
                if (yRowBytes != null) {
                    yRowBytes[i] = y
                } else {
                    val yPos = yRowOffset + i * yPixelStride
                    if (yPos < yCap) yBuf.put(yPos, y)
                }

                if (evenRow && (i and 1) == 0) {
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                    val uvCol = i shr 1
                    val uPos = uRowOffset + uvCol * uPixelStride
                    val vPos = vRowOffset + uvCol * vPixelStride
                    if (uPos < uCap) uBuf.put(uPos, u)
                    if (vPos < vCap) vBuf.put(vPos, v)
                }
            }

            if (yRowBytes != null && yRowOffset + width <= yCap) {
                yBuf.position(yRowOffset)
                yBuf.put(yRowBytes, 0, width)
            }
        }
    }

    private fun writeArgbToNv12Buffer(
        argb: IntArray,
        width: Int,
        height: Int,
        outBuf: ByteBuffer,
    ): Int {
        val frameSize = width * height
        var yIndex = 0
        var uvIndex = frameSize
        var argbIdx = 0
        val cap = outBuf.capacity()

        for (j in 0 until height) {
            for (i in 0 until width) {
                val pixel = argb[argbIdx++]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF

                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                if (yIndex < cap) outBuf.put(yIndex, y.coerceIn(0, 255).toByte())
                yIndex++

                if ((j and 1) == 0 && (i and 1) == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    if (uvIndex + 1 < cap) {
                        outBuf.put(uvIndex, u.coerceIn(0, 255).toByte())
                        outBuf.put(uvIndex + 1, v.coerceIn(0, 255).toByte())
                    }
                    uvIndex += 2
                }
            }
        }
        return minOf(frameSize * 3 / 2, cap)
    }

    private fun selectCandidateAvcEncoders(): List<String?> {
        val codecs = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { info ->
                    info.isEncoder &&
                        info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
                }
                .filter { info ->
                    runCatching {
                        val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                        caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                    }.getOrDefault(false)
                }
                .map { it.name }
        }.getOrDefault(emptyList())

        val software = codecs.filter {
            it.startsWith("c2.android.", ignoreCase = true) ||
                it.startsWith("OMX.google.", ignoreCase = true)
        }
        val hardware = codecs.filterNot { it in software }
        return (software + hardware + listOf<String?>(null)).distinct()
    }

    private fun encodeAacTrackSafely(
        pcmBytes: ByteArray,
        sampleRate: Int,
        channels: Int,
    ): EncodedAudioTrack? = synchronized(StudioCodecFactory.audioCodecLock) {
        var audioEncoder: MediaCodec? = null
        return@synchronized runCatching {
            val bitrates = listOf(192_000, 128_000)
            var activeEncoder: MediaCodec? = null
            for (rateBps in bitrates) {
                var candidate: MediaCodec? = null
                val attempt = runCatching {
                    val created = StudioCodecFactory.createAudioEncoder(MediaFormat.MIMETYPE_AUDIO_AAC)
                    candidate = created
                    val audioFormat = MediaFormat.createAudioFormat(
                        MediaFormat.MIMETYPE_AUDIO_AAC,
                        sampleRate,
                        channels,
                    ).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        setInteger(MediaFormat.KEY_BIT_RATE, rateBps)
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32768)
                    }
                    created.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    created.start()
                    created
                }
                if (attempt.isSuccess) {
                    activeEncoder = attempt.getOrNull()
                    break
                } else {
                    runCatching { candidate?.stop() }
                    runCatching { candidate?.release() }
                }
            }
            val encoder = activeEncoder ?: error("Unable to configure AAC encoder at 192k/128k")
            audioEncoder = encoder

            val bufferInfo = MediaCodec.BufferInfo()
            var outputFormat: MediaFormat? = null
            var audioConfigBytes: ByteArray? = null
            val packets = mutableListOf<EncodedPacket>()
            val bytesPerFrame = (channels * 2).coerceAtLeast(2)
            var pcmOffset = 0
            var totalAudioFrames = 0L
            var lastAudioPtsUs = -1L
            var inputDone = false

            fun collectPacket(data: ByteArray, info: MediaCodec.BufferInfo) {
                val safePts = max(lastAudioPtsUs + 1L, max(0L, info.presentationTimeUs))
                lastAudioPtsUs = safePts
                packets.add(EncodedPacket(bytes = data, ptsUs = safePts, flags = MediaCodec.BUFFER_FLAG_KEY_FRAME))
            }

            while (!inputDone) {
                val inIdx = encoder.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val inBuf = encoder.getInputBuffer(inIdx)
                    if (inBuf == null) {
                        inputDone = true
                        break
                    }
                    inBuf.clear()
                    val remaining = pcmBytes.size - pcmOffset
                    if (remaining < bytesPerFrame) {
                        encoder.queueInputBuffer(
                            inIdx,
                            0,
                            0,
                            (totalAudioFrames * 1_000_000L) / sampleRate,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                        )
                        inputDone = true
                    } else {
                        val rawToWrite = minOf(remaining, inBuf.capacity())
                        val toWrite = (rawToWrite - (rawToWrite % bytesPerFrame)).coerceAtLeast(bytesPerFrame)
                        inBuf.put(pcmBytes, pcmOffset, toWrite)
                        val ptsUs = (totalAudioFrames * 1_000_000L) / sampleRate
                        encoder.queueInputBuffer(inIdx, 0, toWrite, ptsUs, 0)
                        pcmOffset += toWrite
                        totalAudioFrames += (toWrite / bytesPerFrame)
                    }
                }

                drainEncoder(
                    encoder = encoder,
                    bufferInfo = bufferInfo,
                    endOfStream = false,
                    onFormatChanged = { fmt -> if (outputFormat == null) outputFormat = fmt },
                    onCodecConfig = { cfg -> if (audioConfigBytes == null) audioConfigBytes = cfg },
                    onSample = ::collectPacket,
                )
            }

            drainEncoder(
                encoder = encoder,
                bufferInfo = bufferInfo,
                endOfStream = true,
                onFormatChanged = { fmt -> if (outputFormat == null) outputFormat = fmt },
                onCodecConfig = { cfg -> if (audioConfigBytes == null) audioConfigBytes = cfg },
                onSample = ::collectPacket,
            )

            val initData = outputFormat?.let { extractInitializationData(it) }.orEmpty()
                .ifEmpty { listOfNotNull(audioConfigBytes) }
            if (initData.isNotEmpty() && packets.isNotEmpty()) {
                val media3AudioFormat = Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_AAC)
                    .setSampleRate(sampleRate)
                    .setChannelCount(channels)
                    .setInitializationData(initData)
                    .build()
                EncodedAudioTrack(format = media3AudioFormat, packets = packets)
            } else {
                null
            }
        }.onFailure { err ->
            Log.w(TAG, "Audio encoding unavailable on this device; continuing video-only", err)
        }.also {
            runCatching { audioEncoder?.stop() }
            runCatching { audioEncoder?.release() }
        }.getOrNull()
    }

    internal data class EncodedAudioTrack(
        val format: Format,
        val packets: List<EncodedPacket>,
    )

    internal data class EncodedPacket(
        val bytes: ByteArray,
        val ptsUs: Long,
        val flags: Int,
    )

    private fun drainEncoder(
        encoder: MediaCodec,
        bufferInfo: MediaCodec.BufferInfo,
        endOfStream: Boolean,
        onFormatChanged: (MediaFormat) -> Unit,
        onCodecConfig: (ByteArray) -> Unit,
        onSample: (ByteArray, MediaCodec.BufferInfo) -> Unit,
    ) {
        val timeoutUs = if (endOfStream) 10_000L else 0L
        var emptyLoops = 0
        while (true) {
            val outIdx = encoder.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++emptyLoops > 200) break
                }

                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    onFormatChanged(encoder.outputFormat)
                }

                outIdx >= 0 -> {
                    emptyLoops = 0
                    val encodedBuf = encoder.getOutputBuffer(outIdx)
                    if (encodedBuf != null && bufferInfo.size > 0) {
                        encodedBuf.position(bufferInfo.offset)
                        encodedBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val copy = ByteArray(bufferInfo.size)
                        encodedBuf.get(copy)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            onCodecConfig(copy)
                        } else {
                            onSample(copy, bufferInfo)
                        }
                    }
                    encoder.releaseOutputBuffer(outIdx, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
    }

    private fun extractInitializationData(format: MediaFormat): List<ByteArray> {
        val initData = mutableListOf<ByteArray>()
        var i = 0
        while (true) {
            val key = "csd-$i"
            if (!format.containsKey(key)) break
            val buf = format.getByteBuffer(key) ?: break
            val dup = buf.duplicate()
            val bytes = ByteArray(dup.remaining())
            dup.get(bytes)
            if (bytes.isNotEmpty()) {
                initData.add(bytes)
            }
            i++
        }
        return initData
    }

    /**
     * Splits combined Annex-B SPS+PPS buffers into individual NAL units (each prefixed with
     * 00 00 00 01) so Media3's Mp4Muxer builds a spec-compliant avcC box across all encoders.
     */
    internal fun normalizeAvcInitData(rawBuffers: List<ByteArray>): List<ByteArray> {
        val result = mutableListOf<ByteArray>()
        for (buf in rawBuffers) {
            val split = splitAnnexBNalUnits(buf)
            if (split.isNotEmpty()) {
                result.addAll(split)
            } else if (buf.isNotEmpty()) {
                result.add(buf)
            }
        }
        return result
    }

    private fun splitAnnexBNalUnits(data: ByteArray): List<ByteArray> {
        val starts = mutableListOf<Int>()
        var i = 0
        while (i <= data.size - 3) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                if (i + 3 < data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) {
                    starts.add(i)
                    i += 4
                    continue
                } else if (data[i + 2] == 1.toByte()) {
                    starts.add(i)
                    i += 3
                    continue
                }
            }
            i++
        }
        if (starts.isEmpty()) return emptyList()
        return starts.mapIndexed { idx, start ->
            val end = if (idx + 1 < starts.size) starts[idx + 1] else data.size
            val slice = data.copyOfRange(start, end)
            // Normalize 3-byte 00 00 01 start code to 4-byte 00 00 00 01
            if (slice.size >= 3 && slice[0] == 0.toByte() && slice[1] == 0.toByte() && slice[2] == 1.toByte()) {
                byteArrayOf(0) + slice
            } else {
                slice
            }
        }
    }
}
