package com.example.ai

import com.example.data.BackgroundMusicMood
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Broadcast-grade on-device PCM voice mastering and MoneyPrinterTurbo-inspired
 * ambient background music mixer with automatic voice-activity ducking.
 */
object StudioAudioMixer {

    const val MASTER_SAMPLE_RATE = 44_100

    /**
     * Converts mono or stereo 16-bit signed LE PCM at any sample rate into studio-grade
     * 16-bit mono LE PCM at [targetRate] using 4-point Catmull-Rom cubic interpolation
     * (preserves crisp vocal consonants and high-frequency SFX transients without aliasing haze).
     */
    fun resampleToMono16Bit(
        pcmBytes: ByteArray,
        srcSampleRate: Int,
        srcChannels: Int,
        targetRate: Int = MASTER_SAMPLE_RATE,
    ): ByteArray {
        val safeChannels = srcChannels.coerceIn(1, 2)
        val safeSrcRate = srcSampleRate.coerceIn(8_000, 96_000)
        val bytesPerFrame = safeChannels * 2
        val srcFrameCount = pcmBytes.size / bytesPerFrame
        if (srcFrameCount <= 0) return ByteArray(0)

        val srcMono = FloatArray(srcFrameCount)
        val inBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until srcFrameCount) {
            if (safeChannels == 1) {
                srcMono[i] = inBuf.getShort(i * 2) / 32768f
            } else {
                val left = inBuf.getShort(i * 4) / 32768f
                val right = inBuf.getShort(i * 4 + 2) / 32768f
                srcMono[i] = (left + right) * 0.5f
            }
        }

        val outFloat = if (safeSrcRate == targetRate) {
            srcMono
        } else {
            val ratio = safeSrcRate.toDouble() / targetRate.toDouble()
            val outCount = max(1, (srcFrameCount / ratio).toInt())
            val lastIdx = srcFrameCount - 1
            FloatArray(outCount) { i ->
                val srcPos = i * ratio
                val idx1 = srcPos.toInt().coerceIn(0, lastIdx)
                val t = (srcPos - idx1).toFloat()
                val y0 = srcMono[(idx1 - 1).coerceIn(0, lastIdx)]
                val y1 = srcMono[idx1]
                val y2 = srcMono[(idx1 + 1).coerceIn(0, lastIdx)]
                val y3 = srcMono[(idx1 + 2).coerceIn(0, lastIdx)]
                val t2 = t * t
                val t3 = t2 * t
                val interpolated = 0.5f * (
                    (2f * y1) +
                        (-y0 + y2) * t +
                        (2f * y0 - 5f * y1 + 4f * y2 - y3) * t2 +
                        (-y0 + 3f * y1 - 3f * y2 + y3) * t3
                    )
                interpolated.coerceIn(-1f, 1f)
            }
        }

        return floatsToPcm16(outFloat)
    }

    /**
     * Trims excessive leading/trailing dead air while preserving a natural 70ms breath cushion.
     */
    fun trimEdgeSilence(
        pcmBytes: ByteArray,
        sampleRate: Int = MASTER_SAMPLE_RATE,
        threshold: Float = 0.012f,
    ): ByteArray {
        val samples = pcm16ToFloats(pcmBytes)
        if (samples.size < sampleRate / 4) return pcmBytes

        var first = 0
        while (first < samples.size && abs(samples[first]) < threshold) {
            first++
        }
        var last = samples.size - 1
        while (last > first && abs(samples[last]) < threshold) {
            last--
        }
        if (last <= first) return pcmBytes

        val pad = (sampleRate * 0.07f).toInt()
        val start = max(0, first - pad)
        val end = min(samples.size - 1, last + pad)
        if (end - start < sampleRate / 5) return pcmBytes

        return floatsToPcm16(samples.copyOfRange(start, end + 1))
    }

    /**
     * Applies clean, transparent broadcast vocal mastering tuned for neural TTS:
     * 1. Gentle 60 Hz high-pass filter (removes DC offset & sub-rumble)
     * 2. Ultra-soft downward breath-floor cleaner below -50 dBFS (preserves soft Hindi consonants)
     * 3. Subtle tonal balance (+1.0 dB @ 150 Hz warmth, -1.0 dB @ 380 Hz mud cut, +0.8 dB @ 3.5 kHz clarity)
     * 4. Gentle split-band dynamic de-esser (~6.8 kHz) to tame harsh Hindi/English sibilance (स/श/s/sh)
     * 5. Transparent opto-style compression (1.6:1 above -14 dBFS) with zero harmonic grit/saturation
     * 6. Clean active-speech loudness leveling (~-16.2 dBFS RMS) with generous headroom for BGM/SFX
     * 7. Transparent soft-knee limiter + 12ms click-free fades
     */
    fun masterVoicePcm(
        pcmBytes: ByteArray,
        sampleRate: Int = MASTER_SAMPLE_RATE,
    ): ByteArray {
        val samples = pcm16ToFloats(pcmBytes)
        if (samples.isEmpty()) return pcmBytes

        // 1. Clean 60 Hz high-pass filter for DC & sub-rumble removal
        val rc = 1.0 / (2.0 * PI * 60.0)
        val dt = 1.0 / sampleRate.toDouble()
        val alpha = (rc / (rc + dt)).toFloat()
        var prevIn = 0f
        var prevOut = 0f
        for (i in samples.indices) {
            val x = samples[i]
            val hp = alpha * (prevOut + x - prevIn)
            prevIn = x
            prevOut = hp
            samples[i] = hp
        }

        // 2. Ultra-soft downward expander below -50 dBFS (never chops soft Hindi aspirates/consonants)
        val gateAttack = exp(-1.0 / (sampleRate * 0.004)).toFloat()
        val gateRelease = exp(-1.0 / (sampleRate * 0.110)).toFloat()
        val gateThreshold = 0.003f
        var gateEnv = 0f
        for (i in samples.indices) {
            val mag = abs(samples[i])
            gateEnv = if (mag > gateEnv) {
                gateAttack * gateEnv + (1f - gateAttack) * mag
            } else {
                gateRelease * gateEnv + (1f - gateRelease) * mag
            }
            if (gateEnv < gateThreshold) {
                val ratio = (gateEnv / gateThreshold).coerceIn(0f, 1f)
                val gateGain = 0.55f + 0.45f * (ratio * ratio)
                samples[i] *= gateGain
            }
        }

        // 3. Transparent tonal shaping (gentle warmth & clarity without boominess or metallic top-end)
        applyPeakingEqInPlace(samples, sampleRate, freqHz = 150.0, q = 0.90, gainDb = 1.0)
        applyPeakingEqInPlace(samples, sampleRate, freqHz = 380.0, q = 1.20, gainDb = -1.0)
        if (sampleRate >= 16_000) {
            applyPeakingEqInPlace(samples, sampleRate, freqHz = 3500.0, q = 1.10, gainDb = 0.8)
        }

        // 4. Gentle split-band dynamic de-esser (~6.8 kHz) so Hindi/English sibilants stay silky
        if (sampleRate >= 20_000) {
            applyDynamicDeEsserInPlace(samples, sampleRate)
        }

        // 5. Transparent opto-style compression (1.6:1 above -14 dBFS), zero harsh saturation
        val compAttack = exp(-1.0 / (sampleRate * 0.016)).toFloat()
        val compRelease = exp(-1.0 / (sampleRate * 0.165)).toFloat()
        val threshold = 0.20f
        var env = 0f
        var sumSq = 0.0
        var activeCount = 0

        for (i in samples.indices) {
            val x = samples[i]
            val mag = abs(x)
            env = if (mag > env) {
                compAttack * env + (1f - compAttack) * mag
            } else {
                compRelease * env + (1f - compRelease) * mag
            }
            val compGain = if (env > threshold) {
                val compressed = threshold + (env - threshold) / 1.6f
                compressed / env
            } else {
                1.0f
            }
            val compOut = x * compGain
            samples[i] = compOut
            if (abs(compOut) > 0.014f) {
                sumSq += (compOut * compOut).toDouble()
                activeCount++
            }
        }

        // 6. Active-speech RMS leveling toward clean broadcast headroom (~-16.2 dBFS)
        // so voice stays crisp and natural even when layered with BGM and SFX hits.
        val denom = max(activeCount, samples.size / 4).coerceAtLeast(1)
        val rms = sqrt(sumSq / denom).toFloat()
        val gain = if (rms > 0.008f) {
            (0.155f / rms).coerceIn(0.75f, 1.85f)
        } else {
            1.0f
        }

        // 7. Transparent soft-knee peak limiter (linear below 0.88, smooth ceiling at 0.97)
        for (i in samples.indices) {
            samples[i] = transparentLimit(samples[i] * gain)
        }

        // 8. Short 12ms fade-in/out to prevent clicks between scenes
        val fadeSamples = min((sampleRate * 0.012f).toInt(), samples.size / 4)
        for (i in 0 until fadeSamples) {
            val fadeEnv = i.toFloat() / fadeSamples.coerceAtLeast(1)
            samples[i] *= fadeEnv
            samples[samples.size - 1 - i] *= fadeEnv
        }

        return floatsToPcm16(samples)
    }

    /**
     * Emotional performance colour, applied on top of [masterVoicePcm] so the built-in voice reads as
     * an acted take instead of one fixed neutral timbre:
     * 1. low body weight at 170 Hz — the "chest" of a grave or intimate read
     * 2. presence at 2.4 kHz — intelligibility and push for an energetic read
     * 3. air at 7.5 kHz — sheen that excitement opens up and cinematic gravity pulls back
     * 4. a small damped room tail, loudness-matched to the dry signal so the voice never jumps in level
     *
     * Zero on every parameter returns the input bytes untouched, so the AUTO profile costs nothing.
     */
    fun applyEmotionColour(
        pcmBytes: ByteArray,
        sampleRate: Int = MASTER_SAMPLE_RATE,
        warmthDb: Float = 0f,
        presenceDb: Float = 0f,
        airDb: Float = 0f,
        roomWet: Float = 0f,
        roomDecayMs: Int = 0,
    ): ByteArray {
        if (pcmBytes.size < 8) return pcmBytes
        if (warmthDb == 0f && presenceDb == 0f && airDb == 0f && roomWet <= 0f) return pcmBytes

        val samples = pcm16ToFloats(pcmBytes)
        if (warmthDb != 0f) applyPeakingEqInPlace(samples, sampleRate, freqHz = 170.0, q = 0.80, gainDb = warmthDb.toDouble())
        if (presenceDb != 0f) applyPeakingEqInPlace(samples, sampleRate, freqHz = 2400.0, q = 1.00, gainDb = presenceDb.toDouble())
        if (airDb != 0f) applyPeakingEqInPlace(samples, sampleRate, freqHz = 7500.0, q = 0.70, gainDb = airDb.toDouble())
        if (roomWet > 0f && roomDecayMs >= 80) applyRoomInPlace(samples, sampleRate, roomWet, roomDecayMs)

        // Keep the take click-free and inside the codec ceiling even with a hot EQ/room setting.
        for (i in samples.indices) {
            val v = samples[i]
            samples[i] = if (!v.isFinite()) 0f else transparentLimit(v)
        }
        return floatsToPcm16(samples)
    }

    /**
     * Cheap diffuse room: 18 ms predelay plus four damped parallel comb filters (29/37/41/53 ms base
     * delays, prime offsets so no modal ringing builds up), summed and loudness-matched to the dry
     * voice before the wet mix is crossfaded in.
     */
    private fun applyRoomInPlace(
        samples: FloatArray,
        sampleRate: Int,
        wet: Float,
        decayMs: Int,
    ) {
        val mix = wet.coerceIn(0f, 0.40f)
        val decaySamples = max(1, (sampleRate * decayMs / 1000.0).toInt())
        val preDelay = (sampleRate * 0.018f).toInt().coerceAtLeast(1)
        // -60 dB of decay spread over one comb delay period.
        val dampCoef = exp(-2.0 * PI * 4200.0 / sampleRate.toDouble()).toFloat()
        val baseMs = intArrayOf(29, 37, 41, 53)
        val wetSum = DoubleArray(samples.size)

        for (tap in baseMs.indices) {
            val delay = max(2, (sampleRate * baseMs[tap] / 1000.0).toInt() + tap * 7)
            val feedback = Math.pow(0.001, delay.toDouble() / decaySamples).toFloat()
            val buffer = FloatArray(delay)
            var index = 0
            var dampStore = 0f
            for (i in samples.indices) {
                val delayed = buffer[index]
                dampStore = (1f - dampCoef) * delayed + dampCoef * dampStore
                buffer[index] = samples[i] + feedback * dampStore
                val echoAt = i + preDelay
                if (echoAt < samples.size) wetSum[echoAt] += delayed.toDouble()
                index = if (index + 1 >= delay) 0 else index + 1
            }
        }

        var dryEnergy = 0.0
        var wetEnergy = 0.0
        for (i in samples.indices) {
            dryEnergy += samples[i].toDouble() * samples[i]
            wetEnergy += wetSum[i] / baseMs.size
        }
        val dryRms = sqrt(dryEnergy / samples.size).toFloat()
        val wetRms = sqrt(wetEnergy / samples.size).toFloat()
        val wetGain = if (wetRms > 0.000001f) (dryRms / wetRms).coerceAtMost(4f) else 0f

        val fade = min(samples.size / 4, (sampleRate * 0.030f).toInt())
        for (i in samples.indices) {
            val ramp = if (i < fade) i.toFloat() / fade.coerceAtLeast(1) else 1f
            val wetSample = (wetSum[i] / baseMs.size * wetGain * ramp).toFloat()
            samples[i] = samples[i] * (1f - mix) + wetSample * mix
        }
    }

    /**
     * Split-band dynamic de-esser centered at 6.8 kHz (Q=1.6).
     * Only attenuates harsh high-frequency sibilant spikes relative to overall speech energy
     * so vowels stay bright and open while sharp `स/श/ष` and `s/sh` sounds feel silky.
     */
    internal fun applyDynamicDeEsserInPlace(
        samples: FloatArray,
        sampleRate: Int,
        centerHz: Double = 6800.0,
        q: Double = 1.6,
    ) {
        if (centerHz >= sampleRate * 0.42 || samples.isEmpty()) return
        val w0 = 2.0 * PI * centerHz / sampleRate.toDouble()
        val cosW0 = kotlin.math.cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)

        val a0 = 1.0 + alpha
        val nb0 = (alpha / a0).toFloat()
        val nb2 = (-alpha / a0).toFloat()
        val na1 = (-2.0 * cosW0 / a0).toFloat()
        val na2 = ((1.0 - alpha) / a0).toFloat()

        val attack = exp(-1.0 / (sampleRate * 0.002)).toFloat()
        val release = exp(-1.0 / (sampleRate * 0.045)).toFloat()
        var x1 = 0f
        var x2 = 0f
        var y1 = 0f
        var y2 = 0f
        var sibEnv = 0f
        var wideEnv = 0f

        for (i in samples.indices) {
            val x0 = samples[i]
            val band = nb0 * x0 + nb2 * x2 - na1 * y1 - na2 * y2
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = band

            val sibMag = abs(band)
            val wideMag = abs(x0)
            sibEnv = if (sibMag > sibEnv) {
                attack * sibEnv + (1f - attack) * sibMag
            } else {
                release * sibEnv + (1f - release) * sibMag
            }
            wideEnv = if (wideMag > wideEnv) {
                attack * wideEnv + (1f - attack) * wideMag
            } else {
                release * wideEnv + (1f - release) * wideMag
            }

            if (sibEnv > 0.028f && sibEnv > wideEnv * 0.40f) {
                val excess = ((sibEnv - wideEnv * 0.40f) / (sibEnv + 1e-5f)).coerceIn(0f, 1f)
                val reduction = (excess * 0.72f).coerceIn(0f, 0.45f)
                samples[i] = x0 - band * reduction
            }
        }
    }

    /**
     * Audio EQ Cookbook Peaking EQ biquad filter (zero-distortion, studio-smooth phase response).
     */
    private fun applyPeakingEqInPlace(
        samples: FloatArray,
        sampleRate: Int,
        freqHz: Double,
        q: Double,
        gainDb: Double,
    ) {
        if (freqHz >= sampleRate * 0.45) return
        val a = Math.pow(10.0, gainDb / 40.0)
        val w0 = 2.0 * PI * freqHz / sampleRate.toDouble()
        val cosW0 = kotlin.math.cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)

        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW0
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha / a

        val nb0 = (b0 / a0).toFloat()
        val nb1 = (b1 / a0).toFloat()
        val nb2 = (b2 / a0).toFloat()
        val na1 = (a1 / a0).toFloat()
        val na2 = (a2 / a0).toFloat()

        var x1 = 0f
        var x2 = 0f
        var y1 = 0f
        var y2 = 0f
        for (i in samples.indices) {
            val x0 = samples[i]
            val y0 = nb0 * x0 + nb1 * x1 + nb2 * x2 - na1 * y1 - na2 * y2
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
            samples[i] = y0
        }
    }

    private fun transparentLimit(x: Float): Float {
        val a = abs(x)
        if (a <= 0.88f) return x
        val excess = a - 0.88f
        val limited = 0.88f + 0.09f * tanh(excess / 0.09f)
        return if (x >= 0f) limited else -limited
    }

    data class TimedSfxCue(
        val sfxKeyword: String,
        val startMs: Long,
        val decodedPcm: ByteArray? = null,
        val gainLinear: Float = 0.30f,
    )

    /**
     * Mixes the combined scene voiceover PCM with a procedurally synthesized ambient soundtrack
     * matching [mood], with smooth sidechain voice ducking so speech always stays crisp and upfront.
     */
    fun mixWithAmbientMusic(
        voicePcm: ByteArray,
        mood: BackgroundMusicMood,
        sampleRate: Int = MASTER_SAMPLE_RATE,
    ): ByteArray = mixWithDirectorAudio(
        voicePcm = voicePcm,
        mood = mood,
        genre = null,
        sfxCues = emptyList(),
        sampleRate = sampleRate,
    )

    /**
     * 3-Layer Professional Audio Mix:
     * 1. Primary voiceover at 100% volume (1.0)
     * 2. Real studio MP3 BGM bed (from GitHub `MoneyPrinterTurbo` / Mixkit) seamlessly looped with
     *    0.4s crossfade and sidechain-ducked smoothly during speech (fallback to ambient bed only if offline)
     * 3. Real studio SFX (GitHub `wyzowl/sfx-kit` WAVs) placed at exact transient-synced millisecond timestamps
     */
    fun mixWithDirectorAudio(
        voicePcm: ByteArray,
        mood: BackgroundMusicMood,
        genre: String? = null,
        sfxCues: List<TimedSfxCue> = emptyList(),
        sampleRate: Int = MASTER_SAMPLE_RATE,
        bgmPcmBytes: ByteArray? = null,
        musicVolume: Float = 0.70f,
        sfxVolume: Float = 0.75f,
    ): ByteArray {
        val clampedMusicVol = musicVolume.coerceIn(0f, 1f)
        val clampedSfxVol = sfxVolume.coerceIn(0f, 1f)
        val includeBgm = mood != BackgroundMusicMood.NONE && clampedMusicVol > 0.01f
        val activeSfx = if (clampedSfxVol > 0.01f) sfxCues else emptyList()
        if (!includeBgm && activeSfx.isEmpty()) return voicePcm
        if (voicePcm.isEmpty()) return voicePcm

        val voice = pcm16ToFloats(voicePcm)
        val n = voice.size
        if (n == 0) return voicePcm

        // Build smooth voice-activity envelope for automatic sidechain ducking
        val duckEnv = FloatArray(n)
        val attackCoeff = exp(-1.0 / (sampleRate * 0.025)).toFloat()
        val releaseCoeff = exp(-1.0 / (sampleRate * 0.35)).toFloat()
        var env = 0f
        for (i in 0 until n) {
            val level = abs(voice[i])
            env = if (level > env) {
                attackCoeff * env + (1f - attackCoeff) * level
            } else {
                releaseCoeff * env + (1f - releaseCoeff) * level
            }
            duckEnv[i] = env
        }

        // Layer 3 buffer: mix real studio SFX PCM (GitHub wyzowl/sfx-kit)
        // at exact millisecond offsets (studio punch), falling back to procedural synth only if offline
        val sfxScale = clampedSfxVol / 0.75f
        val sfxTrack = FloatArray(n)
        for (cue in activeSfx) {
            if (cue.sfxKeyword.isBlank() && cue.decodedPcm == null) continue
            val startIdx = ((cue.startMs.coerceAtLeast(0L) * sampleRate) / 1000L).toInt()
            if (startIdx >= n) continue
            val realPcm = cue.decodedPcm
            val cueGain = (cue.gainLinear * sfxScale).coerceIn(0.0f, 0.36f)
            if (cueGain <= 0.001f) continue
            if (realPcm != null && realPcm.size >= 200) {
                val clipFloats = pcm16ToFloats(realPcm)
                val len = min(clipFloats.size, n - startIdx)
                for (j in 0 until len) {
                    sfxTrack[startIdx + j] += clipFloats[j] * cueGain
                }
            } else {
                addProceduralSfxBurst(
                    buffer = sfxTrack,
                    startIndex = startIdx,
                    keyword = cue.sfxKeyword,
                    sampleRate = sampleRate,
                    gain = cueGain.coerceAtMost(0.28f),
                )
            }
        }

        val realBgmFloats = if (includeBgm && bgmPcmBytes != null && bgmPcmBytes.size >= 4_000) {
            pcm16ToFloats(bgmPcmBytes)
        } else {
            null
        }

        val normalizedGenre = genre?.trim()?.lowercase()
        val chords = when (normalizedGenre) {
            "action" -> arrayOf(
                floatArrayOf(73.42f, 110.00f, 146.83f, 220.00f), // D5 power chord
                floatArrayOf(58.27f, 87.31f, 116.54f, 174.61f),  // Bb5
                floatArrayOf(65.41f, 98.00f, 130.81f, 196.00f),  // C5
                floatArrayOf(55.00f, 82.41f, 110.00f, 164.81f),  // A5
            )

            "horror" -> arrayOf(
                floatArrayOf(65.41f, 92.50f, 130.81f, 155.56f),  // Cm(b5) eerie drone
                floatArrayOf(61.74f, 87.31f, 123.47f, 146.83f),  // B diminished dark drone
                floatArrayOf(65.41f, 98.00f, 138.59f, 155.56f),  // C Phrygian tension
                floatArrayOf(58.27f, 82.41f, 116.54f, 138.59f),  // Dark sub drone
            )

            "cartoon", "comedy" -> arrayOf(
                floatArrayOf(130.81f, 164.81f, 196.00f, 261.63f), // Bright C
                floatArrayOf(174.61f, 220.00f, 261.63f, 349.23f), // Bright F
                floatArrayOf(196.00f, 246.94f, 293.66f, 392.00f), // Bright G
                floatArrayOf(130.81f, 164.81f, 196.00f, 329.63f), // Bright C6
            )

            "motivational" -> arrayOf(
                floatArrayOf(130.81f, 196.00f, 246.94f, 293.66f), // Cmaj9
                floatArrayOf(110.00f, 164.81f, 220.00f, 261.63f), // Am7
                floatArrayOf(87.31f, 130.81f, 174.61f, 220.00f),  // Fmaj7
                floatArrayOf(98.00f, 146.83f, 196.00f, 261.63f),  // Gsus4
            )

            else -> when (mood) {
                BackgroundMusicMood.CINEMATIC -> arrayOf(
                    floatArrayOf(130.81f, 196.00f, 246.94f, 293.66f),
                    floatArrayOf(110.00f, 164.81f, 220.00f, 261.63f),
                    floatArrayOf(87.31f, 130.81f, 174.61f, 220.00f),
                    floatArrayOf(98.00f, 146.83f, 196.00f, 246.94f),
                )

                BackgroundMusicMood.LOFI -> arrayOf(
                    floatArrayOf(146.83f, 220.00f, 261.63f, 329.63f),
                    floatArrayOf(98.00f, 174.61f, 246.94f, 293.66f),
                    floatArrayOf(130.81f, 196.00f, 246.94f, 329.63f),
                    floatArrayOf(110.00f, 164.81f, 196.00f, 261.63f),
                )

                BackgroundMusicMood.UPBEAT -> arrayOf(
                    floatArrayOf(130.81f, 164.81f, 196.00f, 261.63f),
                    floatArrayOf(146.83f, 185.00f, 220.00f, 293.66f),
                    floatArrayOf(164.81f, 196.00f, 246.94f, 329.63f),
                    floatArrayOf(146.83f, 196.00f, 246.94f, 293.66f),
                )

                BackgroundMusicMood.NONE -> arrayOf(floatArrayOf(130.81f, 196.00f, 246.94f, 293.66f))
            }
        }

        val chordDurationSec = when (normalizedGenre) {
            "action", "comedy" -> 2.0
            "cartoon" -> 2.4
            "horror" -> 5.0
            "motivational" -> 4.2
            else -> when (mood) {
                BackgroundMusicMood.CINEMATIC -> 4.0
                BackgroundMusicMood.LOFI -> 3.2
                BackgroundMusicMood.UPBEAT -> 2.0
                BackgroundMusicMood.NONE -> 4.0
            }
        }
        val musicScale = clampedMusicVol / 0.70f
        val baseMusicGain = (if (!includeBgm) {
            0f
        } else if (realBgmFloats != null) {
            // Real studio MP3 BGM sits cleanly at ~13.5-15.5% and ducks smoothly under speech
            when (normalizedGenre) {
                "action" -> 0.155f
                "horror" -> 0.145f
                "cartoon", "comedy" -> 0.135f
                else -> 0.140f
            }
        } else when (normalizedGenre) {
            "action" -> 0.125f
            "horror" -> 0.115f
            "cartoon", "comedy" -> 0.105f
            else -> when (mood) {
                BackgroundMusicMood.CINEMATIC -> 0.120f
                BackgroundMusicMood.LOFI -> 0.110f
                BackgroundMusicMood.UPBEAT -> 0.105f
                BackgroundMusicMood.NONE -> 0f
            }
        }) * musicScale

        val fadeInSamples = min((sampleRate * 0.65).toInt(), n / 4)
        val fadeOutSamples = min((sampleRate * 1.5).toInt(), n / 3)
        val twoPi = 2.0 * PI
        val out = FloatArray(n)

        val bgmLen = realBgmFloats?.size ?: 0
        val loopCrossfade = if (bgmLen > sampleRate) min((sampleRate * 0.4).toInt(), bgmLen / 6) else 0
        val loopSpan = if (bgmLen > loopCrossfade) bgmLen - loopCrossfade else bgmLen

        for (i in 0 until n) {
            var musicSample = 0f
            if (includeBgm && baseMusicGain > 0f) {
                val rawBed = if (realBgmFloats != null && loopSpan > 0) {
                    val pos = i % loopSpan
                    if (loopCrossfade > 0 && i >= loopSpan && pos < loopCrossfade) {
                        val xf = pos.toFloat() / loopCrossfade.toFloat()
                        val tailIdx = (loopSpan + pos).coerceIn(0, bgmLen - 1)
                        realBgmFloats[tailIdx] * (1f - xf) + realBgmFloats[pos] * xf
                    } else {
                        realBgmFloats[pos]
                    }
                } else {
                    val t = i.toDouble() / sampleRate.toDouble()
                    val chordPos = t / chordDurationSec
                    val chordIdx = chordPos.toInt() % chords.size
                    val nextIdx = (chordIdx + 1) % chords.size
                    val localFrac = (chordPos - chordPos.toInt()).toFloat()
                    val crossfade = if (localFrac > 0.82f) (localFrac - 0.82f) / 0.18f else 0f

                    val cNow = chords[chordIdx]
                    val cNext = chords[nextIdx]
                    var bed = 0f
                    for (k in cNow.indices) {
                        val fNow = cNow[k].toDouble()
                        val fNext = cNext[k].toDouble()
                        val weight = if (k == 0) 0.42f else 0.19f
                        val sigNow = (sin(twoPi * fNow * t) * 0.78 + sin(twoPi * fNow * 2.0 * t) * 0.22).toFloat()
                        val sigNext = (sin(twoPi * fNext * t) * 0.78 + sin(twoPi * fNext * 2.0 * t) * 0.22).toFloat()
                        bed += (sigNow * (1f - crossfade) + sigNext * crossfade) * weight
                    }

                    val motion = when (normalizedGenre) {
                        "action" -> {
                            val pulse = (t * 2.4) % 1.0
                            (0.65 + 0.35 * exp(-pulse * 5.2)).toFloat()
                        }
                        "horror" -> (0.72 + 0.28 * sin(twoPi * 0.16 * t)).toFloat()
                        "cartoon", "comedy" -> {
                            val bounce = (t * 2.3) % 1.0
                            (0.68 + 0.32 * exp(-bounce * 4.8)).toFloat()
                        }
                        else -> when (mood) {
                            BackgroundMusicMood.CINEMATIC -> (0.85 + 0.15 * sin(twoPi * 0.22 * t)).toFloat()
                            BackgroundMusicMood.LOFI -> {
                                val beat = (t * 1.45) % 1.0
                                (0.74 + 0.26 * exp(-beat * 3.8)).toFloat()
                            }
                            BackgroundMusicMood.UPBEAT -> {
                                val beat = (t * 2.15) % 1.0
                                (0.68 + 0.32 * exp(-beat * 5.0)).toFloat()
                            }
                            BackgroundMusicMood.NONE -> 0f
                        }
                    }
                    bed * motion
                }

                // Smooth sidechain ducking: drop BGM cleanly whenever speech is active
                val speechActivity = ((duckEnv[i] - 0.015f) / 0.085f).coerceIn(0f, 1f)
                val duckFactor = 1f - speechActivity * 0.68f

                val fadeIn = if (i < fadeInSamples) i.toFloat() / fadeInSamples.coerceAtLeast(1) else 1f
                val remain = n - 1 - i
                val fadeOut = if (remain < fadeOutSamples) remain.toFloat() / fadeOutSamples.coerceAtLeast(1) else 1f

                musicSample = rawBed * baseMusicGain * duckFactor * fadeIn * fadeOut
            }

            val mixed = voice[i] + musicSample + sfxTrack[i]
            out[i] = transparentLimit(mixed)
        }

        return floatsToPcm16(out)
    }

    private fun addProceduralSfxBurst(
        buffer: FloatArray,
        startIndex: Int,
        keyword: String,
        sampleRate: Int,
        gain: Float,
    ) {
        val kw = keyword.lowercase()
        val twoPi = 2.0 * PI
        var phase = 0.0
        var noiseState = (kw.hashCode() and 0x7FFFFFFF).coerceAtLeast(1)
        fun nextNoise(): Float {
            noiseState = (noiseState * 1103515245 + 12345) and 0x7FFFFFFF
            return ((noiseState.toFloat() / 0x7FFFFFFF.toFloat()) * 2f) - 1f
        }

        when {
            listOf("boom", "explosion", "bass", "hit", "impact", "drop", "punch", "vine").any { it in kw } -> {
                val len = min((sampleRate * 0.48).toInt(), buffer.size - startIndex)
                var lp = 0f
                for (j in 0 until len) {
                    val t = j.toDouble() / sampleRate.toDouble()
                    val freq = 135.0 * exp(-t * 6.5) + 34.0
                    phase += twoPi * freq / sampleRate.toDouble()
                    val sub = sin(phase).toFloat() * exp(-t * 5.2).toFloat()
                    lp = lp * 0.84f + nextNoise() * 0.16f
                    val burst = lp * exp(-t * 14.0).toFloat() * 0.55f
                    buffer[startIndex + j] += (sub * 0.85f + burst) * gain
                }
            }

            listOf("pop", "boing", "cartoon", "sparkle", "magic", "horn").any { it in kw } -> {
                val len = min((sampleRate * 0.26).toInt(), buffer.size - startIndex)
                for (j in 0 until len) {
                    val t = j.toDouble() / sampleRate.toDouble()
                    val freq = 320.0 + 480.0 * sin(min(1.0, t / 0.14) * PI * 0.5)
                    phase += twoPi * freq / sampleRate.toDouble()
                    val env = sin(min(1.0, t / 0.02) * PI * 0.5).toFloat() * exp(-t * 13.0).toFloat()
                    buffer[startIndex + j] += sin(phase).toFloat() * env * gain * 0.82f
                }
            }

            listOf("heart", "eerie", "sting", "horror", "creepy", "tense").any { it in kw } -> {
                val len = min((sampleRate * 0.56).toInt(), buffer.size - startIndex)
                for (j in 0 until len) {
                    val t = j.toDouble() / sampleRate.toDouble()
                    val beat1 = exp(-((t - 0.08) * (t - 0.08)) / 0.0018).toFloat()
                    val beat2 = exp(-((t - 0.27) * (t - 0.27)) / 0.0022).toFloat() * 0.72f
                    val thump = sin(twoPi * 58.0 * t).toFloat() * (beat1 + beat2)
                    buffer[startIndex + j] += thump * gain * 0.95f
                }
            }

            listOf("click", "ui", "digital", "ding", "blip", "tech").any { it in kw } -> {
                val len = min((sampleRate * 0.13).toInt(), buffer.size - startIndex)
                for (j in 0 until len) {
                    val t = j.toDouble() / sampleRate.toDouble()
                    val env = exp(-t * 28.0).toFloat()
                    val tone = (sin(twoPi * 960.0 * t) * 0.6 + sin(twoPi * 1440.0 * t) * 0.4).toFloat()
                    buffer[startIndex + j] += tone * env * gain * 0.62f
                }
            }

            listOf("laser", "energy", "zap", "beam", "sci-fi", "scifi").any { it in kw } -> {
                val len = min((sampleRate * 0.38).toInt(), buffer.size - startIndex)
                for (j in 0 until len) {
                    val t = j.toDouble() / sampleRate.toDouble()
                    val freq = 1480.0 * exp(-t * 9.5) + 140.0
                    phase += twoPi * freq / sampleRate.toDouble()
                    val env = exp(-t * 7.5).toFloat()
                    val sig = (sin(phase) * 0.72 + sin(phase * 2.0) * 0.28).toFloat()
                    buffer[startIndex + j] += sig * env * gain * 0.76f
                }
            }

            listOf("scratch", "vinyl", "record", "glitch").any { it in kw } -> {
                val len = min((sampleRate * 0.30).toInt(), buffer.size - startIndex)
                for (j in 0 until len) {
                    val t = j.toDouble() / sampleRate.toDouble()
                    val freq = 420.0 + 980.0 * abs(sin(twoPi * 7.5 * t))
                    phase += twoPi * freq / sampleRate.toDouble()
                    val env = sin((j.toDouble() / len.coerceAtLeast(1)) * PI).toFloat()
                    buffer[startIndex + j] += (sin(phase).toFloat() * 0.65f + nextNoise() * 0.20f) * env * gain * 0.72f
                }
            }

            listOf("riser", "swell", "rise").any { it in kw } -> {
                val len = min((sampleRate * 0.62).toInt(), buffer.size - startIndex)
                for (j in 0 until len) {
                    val frac = j.toDouble() / len.coerceAtLeast(1).toDouble()
                    val freq = 120.0 + 360.0 * frac * frac
                    phase += twoPi * freq / sampleRate.toDouble()
                    val env = (frac * (1.0 - max(0.0, (frac - 0.88) / 0.12))).toFloat()
                    buffer[startIndex + j] += sin(phase).toFloat() * env * gain * 0.55f
                }
            }

            else -> {
                // Default smooth transition whoosh
                val len = min((sampleRate * 0.34).toInt(), buffer.size - startIndex)
                var lp = 0f
                for (j in 0 until len) {
                    val frac = j.toDouble() / len.coerceAtLeast(1).toDouble()
                    val arch = sin(frac * PI).toFloat()
                    val cutoff = 0.08f + 0.28f * arch
                    lp = lp * (1f - cutoff) + nextNoise() * cutoff
                    buffer[startIndex + j] += lp * arch * gain * 0.78f
                }
            }
        }
    }

    /**
     * Concatenates multiple resampled mono 16-bit scene clips padded/trimmed to exact scene lengths.
     */
    fun assembleSceneVoiceTrack(
        clips: List<SynthesizedAudioClip>,
        targetSampleRate: Int = MASTER_SAMPLE_RATE,
    ): ByteArray = assembleSceneVoiceTrackExact(
        clips = clips,
        exactSceneDurationsMs = clips.map { it.durationMs.coerceAtLeast(2000L) },
        targetSampleRate = targetSampleRate,
    )

    /**
     * Concatenates scene clips aligned to the EXACT video frame durations (0ms audio-video drift
     * across rapid word-matched scene cuts).
     */
    fun assembleSceneVoiceTrackExact(
        clips: List<SynthesizedAudioClip>,
        exactSceneDurationsMs: List<Long>,
        targetSampleRate: Int = MASTER_SAMPLE_RATE,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        clips.forEachIndexed { idx, clip ->
            val sceneMs = exactSceneDurationsMs.getOrElse(idx) { clip.durationMs.coerceAtLeast(1_200L) }
            val targetFrames = ((sceneMs * targetSampleRate) / 1000L).toInt().coerceAtLeast(1)
            val targetBytes = targetFrames * 2
            val raw = clip.pcmBytes
            val normalized = if (raw != null && raw.isNotEmpty()) {
                resampleToMono16Bit(raw, clip.sampleRate, clip.channelCount, targetSampleRate)
            } else {
                ByteArray(0)
            }
            if (normalized.size >= targetBytes) {
                out.write(normalized, 0, targetBytes)
            } else {
                if (normalized.isNotEmpty()) {
                    out.write(normalized)
                }
                val pad = targetBytes - normalized.size
                if (pad > 0) {
                    out.write(ByteArray(pad))
                }
            }
        }
        return out.toByteArray()
    }

    private fun pcm16ToFloats(pcmBytes: ByteArray): FloatArray {
        val count = pcmBytes.size / 2
        if (count <= 0) return FloatArray(0)
        val buf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(count) { i -> buf.getShort(i * 2) / 32768f }
    }

    private fun floatsToPcm16(samples: FloatArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in samples.indices) {
            val clamped = samples[i].coerceIn(-1f, 1f)
            buf.putShort(i * 2, (clamped * 32767f).toInt().toShort())
        }
        return out
    }
}
