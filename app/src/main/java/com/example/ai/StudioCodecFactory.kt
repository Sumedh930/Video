package com.example.ai

import android.media.MediaCodec
import android.media.MediaCodecList

/**
 * Selects software-backed MediaCodec instances (c2.android.* / OMX.google.*) first for
 * auxiliary clip/audio decoding and AAC encoding so scarce hardware codec slots stay free for
 * foreground VideoView playback and primary AVC video encoding, preventing "Released by resource manager".
 */
internal object StudioCodecFactory {

    /**
     * Serializes auxiliary audio decode/encode MediaCodec allocations so parallel coroutine
     * branches (BGM + SFX + TTS + AAC export) never compete for scarce codec slots.
     */
    val audioCodecLock = Any()

    /**
     * Serializes video probe/metadata codec allocations so concurrent downloads never fight
     * with playback or MP4 encoding for scarce hardware MediaCodec slots.
     */
    val videoCodecLock = Any()

    fun isSoftwareCodec(name: String): Boolean =
        name.startsWith("c2.android.", ignoreCase = true) ||
            name.startsWith("OMX.google.", ignoreCase = true)

    fun isResourceReclaimedError(error: Throwable?): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth++ < 6) {
            if (cur is MediaCodec.CodecException &&
                cur.errorCode == MediaCodec.CodecException.ERROR_RECLAIMED
            ) {
                return true
            }
            val msg = cur.message.orEmpty().lowercase()
            if ("released by resource manager" in msg ||
                "reclaimed" in msg ||
                "insufficient resources" in msg ||
                "no codec available" in msg
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    fun createDecoder(mime: String, allowHardwareFallback: Boolean = true): MediaCodec {
        val softwareNames = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { info ->
                    !info.isEncoder &&
                        info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                        isSoftwareCodec(info.name)
                }
                .map { it.name }
        }.getOrDefault(emptyList())

        for (softwareName in softwareNames) {
            val created = runCatching { MediaCodec.createByCodecName(softwareName) }.getOrNull()
            if (created != null) return created
        }
        if (!allowHardwareFallback) {
            throw IllegalStateException("No software decoder available for $mime")
        }
        return MediaCodec.createDecoderByType(mime)
    }

    fun createAudioEncoder(mime: String): MediaCodec {
        val softwareNames = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { info ->
                    info.isEncoder &&
                        info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                        isSoftwareCodec(info.name)
                }
                .map { it.name }
        }.getOrDefault(emptyList())

        for (softwareName in softwareNames) {
            val created = runCatching { MediaCodec.createByCodecName(softwareName) }.getOrNull()
            if (created != null) return created
        }
        return MediaCodec.createEncoderByType(mime)
    }
}
