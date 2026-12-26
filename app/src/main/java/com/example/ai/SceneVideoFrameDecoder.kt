package com.example.ai

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.util.Log
import java.io.Closeable
import java.io.File
import kotlin.math.max

private const val DECODER_TAG = "SceneVideoFrameDecoder"

internal data class VideoClipProbe(
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val durationMs: Long,
    val posterFrame: Bitmap,
)

/**
 * Fast, pure-YUV420 on-device video frame decoder (no EGL/OpenGL surface required)
 * that streams real moving frames sequentially from downloaded MP4/WebM stock clips
 * directly into OnDeviceMp4Renderer with seamless looping and MediaMetadataRetriever fallback.
 */
internal class SceneVideoFrameReader(
    private val file: File,
    private val maxDecodeEdge: Int = 720,
    private val fallbackPoster: Bitmap? = null,
) : Closeable {

    val rotationDegrees: Int
    val durationUs: Long

    private var extractor: MediaExtractor? = null
    private var decoder: MediaCodec? = null
    private var retriever: MediaMetadataRetriever? = null
    private var useRetrieverFallback = false
    private var usePosterOnlyFallback = false

    private val bufferInfo = MediaCodec.BufferInfo()
    private var inputEos = false
    private var outputEos = false
    private var loopOffsetUs = 0L
    private var lastDecodedPtsUs = -1L
    private var lastFrameBitmap: Bitmap? = null
    private var reusableBitmap: Bitmap? = null
    private var argbScratch: IntArray = IntArray(0)
    private var lastRetrieverBucket = -1L

    init {
        var detectedRotation = 0
        var detectedDurationUs = 4_000_000L

        val setupOk = runCatching {
            val ext = MediaExtractor()
            ext.setDataSource(file.absolutePath)
            val trackIdx = findVideoTrackIndex(ext)
            if (trackIdx < 0) {
                ext.release()
                error("No video track in ${file.name}")
            }
            ext.selectTrack(trackIdx)
            val format = ext.getTrackFormat(trackIdx)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: error("Missing MIME type in ${file.name}")

            if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                detectedRotation = format.getInteger(MediaFormat.KEY_ROTATION)
            }
            if (format.containsKey(MediaFormat.KEY_DURATION)) {
                val dur = format.getLong(MediaFormat.KEY_DURATION)
                if (dur > 200_000L) detectedDurationUs = dur
            }

            format.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            )

            val codec = StudioCodecFactory.createDecoder(mime, allowHardwareFallback = false)
            codec.configure(format, null, null, 0)
            codec.start()

            extractor = ext
            decoder = codec
            true
        }.onFailure { err ->
            Log.w(DECODER_TAG, "Sequential MediaCodec init failed for ${file.name}: ${err.message}")
            releaseMediaCodecOnly()
            if (StudioCodecFactory.isResourceReclaimedError(err)) {
                usePosterOnlyFallback = true
            }
        }.getOrDefault(false)

        if (!setupOk && !usePosterOnlyFallback) {
            useRetrieverFallback = true
            runCatching {
                val mmr = MediaMetadataRetriever()
                mmr.setDataSource(file.absolutePath)
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull()?.let { detectedRotation = it }
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.let { ms -> if (ms > 200L) detectedDurationUs = ms * 1000L }
                retriever = mmr
            }.onFailure {
                Log.w(DECODER_TAG, "Retriever init also failed for ${file.name}")
                usePosterOnlyFallback = true
            }
        }

        rotationDegrees = ((detectedRotation % 360) + 360) % 360
        durationUs = detectedDurationUs.coerceAtLeast(1_000_000L)
    }

    /**
     * Returns the moving video frame corresponding to [targetTimeUs] (monotonically increasing).
     * Automatically loops shorter clips smoothly and never returns null when a poster frame exists.
     */
    fun frameAt(targetTimeUs: Long): Bitmap? {
        if (usePosterOnlyFallback) {
            return lastFrameBitmap?.takeIf { !it.isRecycled } ?: fallbackPoster
        }
        if (!useRetrieverFallback) {
            val sequential = decodeUpTo(targetTimeUs)
            if (sequential != null && !sequential.isRecycled) {
                return sequential
            }
            if (usePosterOnlyFallback) {
                return lastFrameBitmap?.takeIf { !it.isRecycled } ?: fallbackPoster
            }
            // If MediaCodec returned nothing, promote cleanly to retriever fallback
            if (!useRetrieverFallback && lastFrameBitmap == null) {
                promoteToRetrieverFallback("MediaCodec yielded no initial frame")
            } else if (!useRetrieverFallback) {
                return lastFrameBitmap
            }
        }

        val mmr = retriever ?: return lastFrameBitmap?.takeIf { !it.isRecycled } ?: fallbackPoster
        val wrappedUs = if (durationUs > 0L) targetTimeUs % durationUs else targetTimeUs
        // Quantize retriever fallback to ~10 fps (100ms buckets) to stay fast & smooth
        val bucket = wrappedUs / 100_000L
        if (bucket == lastRetrieverBucket && lastFrameBitmap != null && !lastFrameBitmap!!.isRecycled) {
            return lastFrameBitmap
        }
        lastRetrieverBucket = bucket
        val fetched = runCatching {
            mmr.getFrameAtTime(wrappedUs, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: mmr.getFrameAtTime(wrappedUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }.getOrNull()

        if (fetched != null && !fetched.isRecycled) {
            if (lastFrameBitmap != null && lastFrameBitmap !== fallbackPoster && lastFrameBitmap !== reusableBitmap) {
                runCatching { lastFrameBitmap?.recycle() }
            }
            lastFrameBitmap = fetched
            return fetched
        }
        return lastFrameBitmap ?: fallbackPoster
    }

    private fun promoteToRetrieverFallback(reason: String) {
        Log.d(DECODER_TAG, "Switching ${file.name} to fallback frame reader ($reason)")
        releaseMediaCodecOnly()
        useRetrieverFallback = true
        if (retriever == null) {
            runCatching {
                retriever = MediaMetadataRetriever().apply { setDataSource(file.absolutePath) }
            }.onFailure {
                usePosterOnlyFallback = true
            }
        }
    }

    private fun decodeUpTo(targetTimeUs: Long): Bitmap? {
        val ext = extractor ?: return lastFrameBitmap
        val codec = decoder ?: return lastFrameBitmap

        if (lastFrameBitmap != null && lastDecodedPtsUs >= targetTimeUs) {
            return lastFrameBitmap
        }

        return try {
            var iterations = 0
            while (iterations < 90) {
                iterations++

                // 1. Feed compressed video packets into decoder
                if (!inputEos) {
                    val inIdx = codec.dequeueInputBuffer(4_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = ext.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            } else {
                                val ptsUs = ext.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                                ext.advance()
                            }
                        }
                    }
                }

                // 2. Drain decoded YUV frame
                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 8_000L)
                when {
                    outIdx >= 0 -> {
                        val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val effectivePtsUs = loopOffsetUs + bufferInfo.presentationTimeUs.coerceAtLeast(0L)
                        val shouldConvert = !isEos && (lastFrameBitmap == null || effectivePtsUs + 22_000L >= targetTimeUs)

                        if (shouldConvert) {
                            val image = runCatching { codec.getOutputImage(outIdx) }.getOrNull()
                            if (image != null) {
                                val bmp = convertYuvImageToBitmap(image)
                                runCatching { image.close() }
                                if (bmp != null) {
                                    lastFrameBitmap = bmp
                                    lastDecodedPtsUs = effectivePtsUs
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)

                        if (isEos) {
                            outputEos = true
                            // Loop the clip seamlessly if scene duration exceeds clip duration
                            loopOffsetUs = max(lastDecodedPtsUs + 41_667L, targetTimeUs)
                            runCatching {
                                ext.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                                codec.flush()
                                inputEos = false
                                outputEos = false
                            }.onFailure {
                                return lastFrameBitmap
                            }
                        }

                        if (lastFrameBitmap != null && lastDecodedPtsUs >= targetTimeUs) {
                            return lastFrameBitmap
                        }
                    }

                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // Format updated; continue draining
                    }

                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (outputEos) break
                    }
                }
            }
            lastFrameBitmap
        } catch (e: Exception) {
            Log.w(DECODER_TAG, "Video decoder reclaimed or interrupted for ${file.name}: ${e.message}")
            if (StudioCodecFactory.isResourceReclaimedError(e)) {
                // Do not immediately spawn a second MediaMetadataRetriever codec while the encoder
                // is already contending with Android's MediaResourceManager; smoothly hold the
                // latest decoded frame / poster with Ken Burns motion instead.
                releaseMediaCodecOnly()
                usePosterOnlyFallback = true
                return lastFrameBitmap?.takeIf { !it.isRecycled } ?: fallbackPoster
            }
            promoteToRetrieverFallback(e.message ?: "codec error")
            null
        }
    }

    private fun convertYuvImageToBitmap(image: Image): Bitmap? {
        val planes = image.planes
        if (planes.size < 3) return null

        val crop = image.cropRect
        val srcLeft = crop.left.coerceAtLeast(0)
        val srcTop = crop.top.coerceAtLeast(0)
        val srcWidth = crop.width().coerceAtLeast(2)
        val srcHeight = crop.height().coerceAtLeast(2)

        val maxSrc = max(srcWidth, srcHeight)
        val step = if (maxSrc > maxDecodeEdge) max(1, maxSrc / maxDecodeEdge) else 1
        val outWidth = (srcWidth / step).coerceAtLeast(2)
        val outHeight = (srcHeight / step).coerceAtLeast(2)

        val neededPixels = outWidth * outHeight
        if (argbScratch.size < neededPixels) {
            argbScratch = IntArray(neededPixels)
        }
        val bmp = reusableBitmap?.takeIf { !it.isRecycled && it.width == outWidth && it.height == outHeight }
            ?: Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888).also {
                runCatching { reusableBitmap?.recycle() }
                reusableBitmap = it
            }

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

        var dstIdx = 0
        for (outY in 0 until outHeight) {
            val sy = srcTop + outY * step
            val yRowOffset = sy * yRowStride
            val uvRow = sy shr 1
            val uRowOffset = uvRow * uRowStride
            val vRowOffset = uvRow * vRowStride

            for (outX in 0 until outWidth) {
                val sx = srcLeft + outX * step
                val yPos = yRowOffset + sx * yPixelStride
                val uvCol = sx shr 1
                val uPos = uRowOffset + uvCol * uPixelStride
                val vPos = vRowOffset + uvCol * vPixelStride

                val yVal = if (yPos in 0 until yCap) (yBuf.get(yPos).toInt() and 0xFF) else 16
                val uVal = if (uPos in 0 until uCap) (uBuf.get(uPos).toInt() and 0xFF) - 128 else 0
                val vVal = if (vPos in 0 until vCap) (vBuf.get(vPos).toInt() and 0xFF) - 128 else 0

                val c = (yVal - 16).coerceAtLeast(0)
                val r = ((298 * c + 409 * vVal + 128) shr 8).coerceIn(0, 255)
                val g = ((298 * c - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255)
                val b = ((298 * c + 516 * uVal + 128) shr 8).coerceIn(0, 255)

                argbScratch[dstIdx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        bmp.setPixels(argbScratch, 0, outWidth, 0, 0, outWidth, outHeight)
        return bmp
    }

    private fun releaseMediaCodecOnly() {
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        decoder = null
        runCatching { extractor?.release() }
        extractor = null
    }

    override fun close() {
        releaseMediaCodecOnly()
        runCatching { retriever?.release() }
        retriever = null
        if (lastFrameBitmap != null && lastFrameBitmap !== fallbackPoster && lastFrameBitmap !== reusableBitmap) {
            runCatching { lastFrameBitmap?.recycle() }
        }
        lastFrameBitmap = null
        runCatching { reusableBitmap?.recycle() }
        reusableBitmap = null
    }

    companion object {
        private fun findVideoTrackIndex(extractor: MediaExtractor): Int {
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/", ignoreCase = true)) {
                    return i
                }
            }
            return -1
        }

        /**
         * Quickly validates that [file] is a real, decodable video file with a visible first frame
         * and sufficient resolution/duration before accepting it for a scene.
         * Serialized so parallel scene downloads never open multiple concurrent codecs.
         */
        fun probeClip(file: File): VideoClipProbe? {
            if (!file.exists() || file.length() < 20_000L) return null
            return synchronized(StudioCodecFactory.videoCodecLock) {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(file.absolutePath)
                    val durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: 0L
                    val rotation = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                        ?.toIntOrNull() ?: 0
                    val frame = mmr.getFrameAtTime(300_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: return@synchronized null
                    if (frame.width < 240 || frame.height < 240) {
                        frame.recycle()
                        return@synchronized null
                    }
                    if (durationMs in 1L..999L) {
                        frame.recycle()
                        return@synchronized null
                    }
                    VideoClipProbe(
                        width = frame.width,
                        height = frame.height,
                        rotationDegrees = ((rotation % 360) + 360) % 360,
                        durationMs = if (durationMs > 0L) durationMs else 4_000L,
                        posterFrame = frame,
                    )
                } catch (e: Exception) {
                    Log.d(DECODER_TAG, "Clip probe rejected ${file.name}: ${e.message}")
                    null
                } finally {
                    runCatching { mmr.release() }
                }
            }
        }
    }
}
