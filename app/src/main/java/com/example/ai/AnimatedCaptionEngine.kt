package com.example.ai

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.example.data.CaptionStyle
import com.example.data.TextFontStyle
import java.util.Locale
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * Word-level animated caption rendering engine modeled on open-source short-form caption
 * engines (Capite / OpenCaptions / Hormozi / MrBeast / TikTok Karaoke styles):
 * - Word-level proportional speech timing with natural punctuation pauses
 * - Spring pop-in chunk entrance + per-word active scale bounce
 * - Smooth sliding active-word pill (Highlight), electric color pop (Pop),
 *   luminous karaoke glow sweep (Neon), bold bounce (Classic), and safe-zone frosted bar (Minimal)
 * - Full Unicode support for both English and Devanagari Hindi scripts
 */
object AnimatedCaptionEngine {

    data class TimedWord(
        val text: String,
        val startFrac: Float,
        val endFrac: Float,
        val globalIndex: Int,
    )

    data class TimedChunk(
        val words: List<TimedWord>,
        val startFrac: Float,
        val endFrac: Float,
    )

    private data class WordBox(
        val word: TimedWord,
        val displayText: String,
        val left: Float,
        val baselineY: Float,
        val width: Float,
        val top: Float,
        val bottom: Float,
    ) {
        val centerX: Float get() = left + width / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }

    /**
     * Builds a word-level timeline across 0f..1f of a scene's duration,
     * grouping words into punchy 2-3 word chunks (or 3-4 words for Minimal/Classic).
     */
    fun buildSceneTimeline(
        narration: String,
        captionStyle: CaptionStyle,
    ): List<TimedChunk> = buildAudioAlignedTimeline(
        narration = narration,
        captionStyle = captionStyle,
        pcmBytes = null,
        sampleRate = StudioAudioMixer.MASTER_SAMPLE_RATE,
        channelCount = 1,
        sceneDurationSec = 0f,
    )

    /**
     * Aligns spoken words directly onto the actual PCM voiceover waveform using:
     * 1. 10ms adaptive Voice Activity Detection (VAD) with zero fake mass on dead air
     * 2. Accurate Hindi Devanagari akshara/clitic & English syllable phonetic duration weights
     * 3. Mid-scene silence-island snapping for commas/clause pauses
     * 4. Local energy-trough word-boundary snapping (±55ms) so every highlight flips right at onset
     */
    fun buildAudioAlignedTimeline(
        narration: String,
        captionStyle: CaptionStyle,
        pcmBytes: ByteArray?,
        sampleRate: Int,
        channelCount: Int,
        sceneDurationSec: Float,
    ): List<TimedChunk> {
        val rawWords = narration.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (rawWords.isEmpty()) return emptyList()

        val maxWordsPerChunk = when (captionStyle) {
            CaptionStyle.POP, CaptionStyle.HIGHLIGHT, CaptionStyle.NEON, CaptionStyle.WAVE -> 3
            CaptionStyle.TYPEWRITER, CaptionStyle.CLASSIC, CaptionStyle.MINIMAL -> 4
            CaptionStyle.OFF -> return emptyList()
        }

        val envelope = if (pcmBytes != null && pcmBytes.size >= 400 && sampleRate >= 8_000 && sceneDurationSec > 0.1f) {
            analyzeSpeechEnvelope(
                pcmBytes = pcmBytes,
                sampleRate = sampleRate,
                channelCount = channelCount,
                sceneDurationSec = sceneDurationSec,
            )
        } else {
            null
        }

        val timedWords = if (envelope != null) {
            alignWordsToSpeechEnvelope(rawWords, envelope, sceneDurationSec)
        } else {
            // Text-only proportional fallback (used in preview/unit tests without PCM)
            val weights = rawWords.map { word -> estimateSpokenDurationUnits(word, includePunctuationPause = true) }
            val totalWeight = weights.sum().coerceAtLeast(1f)
            var acc = 0f
            rawWords.mapIndexed { idx, w ->
                val startFrac = (acc / totalWeight).coerceIn(0f, 0.995f)
                acc += weights[idx]
                val endFrac = max(startFrac + 0.005f, (acc / totalWeight).coerceAtMost(1f))
                TimedWord(text = w, startFrac = startFrac, endFrac = endFrac, globalIndex = idx)
            }
        }

        val chunks = mutableListOf<TimedChunk>()
        var i = 0
        while (i < timedWords.size) {
            val group = mutableListOf<TimedWord>()
            var charBudget = 0
            while (i < timedWords.size && group.size < maxWordsPerChunk) {
                val candidate = timedWords[i]
                if (group.isNotEmpty() && charBudget + candidate.text.length > 22 && maxWordsPerChunk <= 3) {
                    break
                }
                group.add(candidate)
                charBudget += candidate.text.length + 1
                i++
                val w = candidate.text
                if (group.size >= 2 && (w.endsWith(".") || w.endsWith("!") || w.endsWith("?") || w.endsWith("।") || w.endsWith(","))) {
                    break
                }
            }
            if (group.isNotEmpty()) {
                chunks.add(
                    TimedChunk(
                        words = group,
                        startFrac = group.first().startFrac,
                        endFrac = group.last().endFrac,
                    )
                )
            }
        }
        return chunks
    }

    private val FAST_HINDI_CLITICS = setOf(
        "का", "की", "के", "को", "में", "ने", "से", "पर", "है", "हैं", "था", "थी", "थे",
        "भी", "तो", "ही", "या", "और", "एक", "यह", "वह", "ये", "वे", "कि", "जो", "न", "ना",
    )

    private val FAST_ENGLISH_CLITICS = setOf(
        "a", "an", "the", "to", "of", "in", "on", "at", "by", "is", "it", "as", "or",
        "and", "for", "but", "his", "her", "its", "our", "was", "are", "be", "he", "we", "me",
    )

    private val FAST_HINGLISH_CLITICS = setOf(
        "ka", "ki", "ke", "ko", "me", "mein", "ne", "se", "par", "pe", "hai", "hain",
        "tha", "thi", "the", "bhi", "to", "toh", "hi", "ya", "aur", "ek", "ye", "yeh",
        "wo", "woh", "jo", "na", "ab", "jab", "tab", "kya", "kyun", "kuch", "sab",
    )

    /**
     * Estimates spoken phonetic duration units for Hindi Devanagari (handling halant conjuncts,
     * long matras, and fast clitics) and English (counting vowel-cluster syllables + fast articles).
     * Shared by both word-level caption sync and multi-scene breath-valley boundary alignment.
     */
    internal fun estimateSpokenDurationUnits(
        word: String,
        includePunctuationPause: Boolean = false,
    ): Float {
        val stripped = word.trim().trim('.', ',', '!', '?', '।', ';', ':', '"', '\'', '—', '-', '(', ')')
        if (stripped.isEmpty()) return 0.9f

        var devanagariConsonants = 0
        var devanagariIndepVowels = 0
        var devanagariLongMatras = 0
        var devanagariHalants = 0
        var latinCount = 0

        for (ch in stripped) {
            when {
                ch in '\u0915'..'\u0939' || ch in '\u0958'..'\u095F' -> devanagariConsonants++
                ch in '\u0904'..'\u0914' || ch == '\u0960' || ch == '\u0961' -> devanagariIndepVowels++
                ch == '\u093E' || ch == '\u0940' || ch == '\u0942' ||
                    ch == '\u0947' || ch == '\u0948' || ch == '\u094B' || ch == '\u094C' -> devanagariLongMatras++
                ch == '\u094D' -> devanagariHalants++
                ch.isLetterOrDigit() -> latinCount++
            }
        }

        val baseUnits = if (devanagariConsonants + devanagariIndepVowels > 0) {
            if (stripped in FAST_HINDI_CLITICS) {
                1.05f
            } else {
                // Halant fuses two consonants into one syllable cluster; long matras add slight vowel hold.
                val effectiveAksharas = (devanagariConsonants + devanagariIndepVowels - devanagariHalants * 0.65f)
                    .coerceAtLeast(1.0f)
                (effectiveAksharas * 1.15f + devanagariLongMatras * 0.28f).coerceIn(1.1f, 11.0f)
            }
        } else {
            val lower = stripped.lowercase(Locale.US)
            if (lower in FAST_ENGLISH_CLITICS || lower in FAST_HINGLISH_CLITICS) {
                0.98f
            } else {
                val syllables = estimateEnglishSyllables(lower)
                // Combine syllable nuclei with mild consonant-cluster length weighting
                (syllables * 1.35f + (latinCount.coerceAtMost(12) * 0.18f)).coerceIn(1.15f, 11.0f)
            }
        }

        val pauseBonus = if (includePunctuationPause) {
            when {
                word.endsWith(".") || word.endsWith("!") || word.endsWith("?") || word.endsWith("।") -> 1.8f
                word.endsWith(",") || word.endsWith(";") || word.endsWith(":") || word.endsWith("—") -> 0.9f
                else -> 0f
            }
        } else {
            0f
        }
        return baseUnits + pauseBonus
    }

    private fun estimateEnglishSyllables(lowerWord: String): Int {
        if (lowerWord.length <= 2) return 1
        var groups = 0
        var inVowel = false
        for (ch in lowerWord) {
            val isVowel = ch == 'a' || ch == 'e' || ch == 'i' || ch == 'o' || ch == 'u' || ch == 'y'
            if (isVowel && !inVowel) {
                groups++
                inVowel = true
            } else if (!isVowel) {
                inVowel = false
            }
        }
        // Adjust common silent trailing 'e' (e.g., "time", "strike", "blade")
        if (lowerWord.endsWith("e") && !lowerWord.endsWith("le") && groups > 1) {
            groups--
        }
        return groups.coerceAtLeast(1)
    }

    internal data class SpeechEnvelope(
        val rmsBins: FloatArray,
        val voicedFlags: BooleanArray,
        val peakRms: Float,
        val binDurationSec: Float,
    )

    private data class VoicedIsland(
        val startBin: Int,
        val endBin: Int, // exclusive
    )

    /**
     * Extracts a 10ms RMS envelope + adaptive VAD voiced mask spanning [0..sceneDurationSec].
     */
    internal fun analyzeSpeechEnvelope(
        pcmBytes: ByteArray,
        sampleRate: Int,
        channelCount: Int,
        sceneDurationSec: Float,
    ): SpeechEnvelope? {
        if (pcmBytes.size < 400 || sampleRate < 8_000 || sceneDurationSec <= 0.1f) return null
        val safeChannels = channelCount.coerceIn(1, 2)
        val bytesPerFrame = safeChannels * 2
        val totalAudioFrames = pcmBytes.size / bytesPerFrame
        if (totalAudioFrames < 64) return null

        val totalSceneFrames = max(totalAudioFrames, (sceneDurationSec * sampleRate).toInt())
        val windowFrames = max(80, (sampleRate * 0.010f).toInt()) // 10ms high-precision bins
        val binCount = (totalSceneFrames / windowFrames).coerceIn(16, 2_400)
        val rmsBins = FloatArray(binCount)
        var peakRms = 0f

        for (b in 0 until binCount) {
            val startFrame = (b.toLong() * totalSceneFrames / binCount).toInt()
            val endFrame = minOf(totalAudioFrames, ((b + 1).toLong() * totalSceneFrames / binCount).toInt())
            if (endFrame <= startFrame) {
                rmsBins[b] = 0f
                continue
            }
            var sumSq = 0.0
            var count = 0
            var f = startFrame
            while (f < endFrame) {
                val bytePos = f * bytesPerFrame
                if (bytePos + 1 < pcmBytes.size) {
                    val lo = pcmBytes[bytePos].toInt() and 0xFF
                    val hi = pcmBytes[bytePos + 1].toInt()
                    val sample = ((hi shl 8) or lo).toFloat() / 32768f
                    sumSq += (sample * sample).toDouble()
                    count++
                }
                f += 2
            }
            val rms = if (count > 0) kotlin.math.sqrt(sumSq / count).toFloat() else 0f
            rmsBins[b] = rms
            if (rms > peakRms) peakRms = rms
        }

        if (peakRms < 0.012f) return null

        // Adaptive voice threshold with short 30ms attack/hangover smoothing so soft consonant onsets
        // and trailing vowels stay attached to speech without stretching into real pauses.
        val sorted = rmsBins.copyOf().apply { sort() }
        val noiseFloor = sorted[(binCount * 0.15f).toInt().coerceIn(0, binCount - 1)]
        val voiceThreshold = max(0.012f, max(noiseFloor * 2.2f, peakRms * 0.11f))

        val rawVoiced = BooleanArray(binCount) { b -> rmsBins[b] >= voiceThreshold }
        val voiced = BooleanArray(binCount)
        val hangoverBins = 3 // 30ms consonant/tail bridge
        for (b in 0 until binCount) {
            if (rawVoiced[b]) {
                voiced[b] = true
            } else {
                // Bridge tiny <=30ms stop-consonant closures inside words, keep >=90ms pauses intact
                var leftVoiced = false
                var rightVoiced = false
                for (d in 1..hangoverBins) {
                    if (b - d >= 0 && rawVoiced[b - d]) leftVoiced = true
                    if (b + d < binCount && rawVoiced[b + d]) rightVoiced = true
                }
                voiced[b] = leftVoiced && rightVoiced
            }
        }

        if (!voiced.any { it }) return null
        return SpeechEnvelope(
            rmsBins = rmsBins,
            voicedFlags = voiced,
            peakRms = peakRms,
            binDurationSec = sceneDurationSec / binCount.toFloat(),
        )
    }

    /**
     * Backward-compatible helper returning a normalized flat-VAD speech CDF (zero fake mass on dead air).
     */
    internal fun buildSpeechEnergyCdf(
        pcmBytes: ByteArray?,
        sampleRate: Int,
        channelCount: Int,
        sceneDurationSec: Float,
    ): FloatArray? {
        if (pcmBytes == null) return null
        val env = analyzeSpeechEnvelope(pcmBytes, sampleRate, channelCount, sceneDurationSec) ?: return null
        val n = env.voicedFlags.size
        val cdf = FloatArray(n + 1)
        var acc = 0f
        for (b in 0 until n) {
            if (env.voicedFlags[b]) acc += 1.0f
            cdf[b + 1] = acc
        }
        if (acc <= 0f) return null
        for (i in cdf.indices) cdf[i] /= acc
        return cdf
    }

    /**
     * Aligns [rawWords] onto [envelope] by:
     * 1. Grouping consecutive voiced bins into Speech Islands separated by real pauses (>=90ms).
     * 2. Matching internal punctuation clause breaks to real mid-scene pauses when present.
     * 3. Mapping words uniformly across voiced speech time (never loudness-biased!) and snapping
     *    word transitions gently (±55ms) onto local RMS troughs for crisp word-onset pop.
     */
    private fun alignWordsToSpeechEnvelope(
        rawWords: List<String>,
        envelope: SpeechEnvelope,
        sceneDurationSec: Float,
    ): List<TimedWord> {
        val nBins = envelope.rmsBins.size
        val minPauseBins = max(6, (0.090f / envelope.binDurationSec).toInt()) // >=90ms real pause

        // Build voiced islands separated by pauses >= minPauseBins
        val islands = mutableListOf<VoicedIsland>()
        var b = 0
        while (b < nBins) {
            while (b < nBins && !envelope.voicedFlags[b]) b++
            if (b >= nBins) break
            val start = b
            var end = b + 1
            while (b < nBins) {
                if (envelope.voicedFlags[b]) {
                    end = b + 1
                    b++
                } else {
                    var gap = 0
                    while (b + gap < nBins && !envelope.voicedFlags[b + gap]) gap++
                    if (gap < minPauseBins && b + gap < nBins) {
                        b += gap
                    } else {
                        b += gap
                        break
                    }
                }
            }
            if (end > start) {
                islands.add(VoicedIsland(start, end))
            }
        }

        if (islands.isEmpty()) {
            return rawWords.mapIndexed { idx, w ->
                TimedWord(w, idx.toFloat() / rawWords.size, (idx + 1).toFloat() / rawWords.size, idx)
            }
        }

        // Split words into punctuation clauses (e.g., comma or sentence break inside the scene)
        val clauses = mutableListOf<List<Int>>()
        var curClause = mutableListOf<Int>()
        rawWords.forEachIndexed { idx, w ->
            curClause.add(idx)
            val endsClause = w.endsWith(",") || w.endsWith(";") || w.endsWith(":") ||
                w.endsWith("—") || w.endsWith(".") || w.endsWith("!") || w.endsWith("?") || w.endsWith("।")
            if (endsClause && idx < rawWords.lastIndex) {
                clauses.add(curClause)
                curClause = mutableListOf()
            }
        }
        if (curClause.isNotEmpty()) clauses.add(curClause)

        // If clause count matches detected real speech-island count (e.g. 2 clauses & 2 islands),
        // align each clause directly to its own speech island! Otherwise align across the combined voiced span.
        val wordRanges = Array(rawWords.size) { 0f to 1f }
        if (clauses.size > 1 && clauses.size == islands.size) {
            for (cIdx in clauses.indices) {
                alignWordSubsetToBinSpan(
                    wordIndices = clauses[cIdx],
                    rawWords = rawWords,
                    envelope = envelope,
                    startBin = islands[cIdx].startBin,
                    endBin = islands[cIdx].endBin,
                    sceneDurationSec = sceneDurationSec,
                    outRanges = wordRanges,
                )
            }
        } else {
            // Flat-VAD CDF across ALL voiced bins (zero mass on dead air / pauses!)
            alignWordSubsetToBinSpan(
                wordIndices = rawWords.indices.toList(),
                rawWords = rawWords,
                envelope = envelope,
                startBin = islands.first().startBin,
                endBin = islands.last().endBin,
                sceneDurationSec = sceneDurationSec,
                outRanges = wordRanges,
            )
        }

        // Gentle ~25ms visual lead aligns caption highlight with human audiovisual perception & AAC priming
        val leadFrac = (0.025f / sceneDurationSec.coerceAtLeast(0.5f)).coerceIn(0f, 0.025f)
        val result = mutableListOf<TimedWord>()
        var prevEnd = 0f
        val maxStartCap = 0.992f
        for (idx in rawWords.indices) {
            val (rawStart, rawEnd) = wordRanges[idx]
            val safeMinStart = prevEnd.coerceIn(0f, maxStartCap)
            val shiftedStart = (rawStart - leadFrac).coerceIn(safeMinStart, maxStartCap)
            val minEnd = max(shiftedStart + 0.004f, 0.01f).coerceAtMost(1.0f)
            val shiftedEnd = (rawEnd - leadFrac).coerceIn(minEnd, 1.0f)
            result.add(
                TimedWord(
                    text = rawWords[idx],
                    startFrac = shiftedStart,
                    endFrac = shiftedEnd,
                    globalIndex = idx,
                )
            )
            // Keep prevEnd strictly within [0f, maxStartCap] so the next word's coerceIn range is never empty
            prevEnd = shiftedEnd.coerceAtMost(maxStartCap)
        }
        return result
    }

    private fun alignWordSubsetToBinSpan(
        wordIndices: List<Int>,
        rawWords: List<String>,
        envelope: SpeechEnvelope,
        startBin: Int,
        endBin: Int,
        sceneDurationSec: Float,
        outRanges: Array<Pair<Float, Float>>,
    ) {
        if (wordIndices.isEmpty()) return
        val nBins = envelope.rmsBins.size
        if (nBins <= 0) return
        val safeStart = startBin.coerceIn(0, nBins - 1)
        val safeEnd = endBin.coerceIn(safeStart + 1, nBins)
        val spanBins = (safeEnd - safeStart).coerceAtLeast(1)

        // Build flat-VAD local CDF: voiced bins carry uniform speech-time weight (1.0f),
        // silent pauses carry 0.0f so pauses never eat spoken-word duration and loudness never skews timing!
        val localCdf = FloatArray(spanBins + 1)
        var voicedSum = 0f
        for (i in 0 until spanBins) {
            if (envelope.voicedFlags[safeStart + i]) {
                voicedSum += 1.0f
            }
            localCdf[i + 1] = voicedSum
        }
        val useFlatCdf = voicedSum >= 1f
        if (useFlatCdf) {
            for (i in localCdf.indices) localCdf[i] /= voicedSum
        }

        val weights = wordIndices.map { idx ->
            estimateSpokenDurationUnits(rawWords[idx], includePunctuationPause = false)
        }
        val totalWeight = weights.sum().coerceAtLeast(1f)
        val snapRadiusBins = max(2, (0.055f / envelope.binDurationSec.coerceAtLeast(0.005f)).toInt()) // ±55ms onset trough snap

        val cutBins = FloatArray(wordIndices.size + 1)
        cutBins[0] = safeStart.toFloat()
        cutBins[wordIndices.size] = safeEnd.toFloat()

        // When the voiced island is shorter than 1 discrete 10ms bin per word (e.g., rapid multi-word
        // phrase or tiny speech island), use smooth sub-bin CDF interpolation instead of integer snapping
        // so discrete range bounds never collapse or throw IllegalArgumentException.
        val canSnapIntegerBins = spanBins >= wordIndices.size + 1 && safeEnd - safeStart >= 2
        var accW = 0f
        for (k in 0 until wordIndices.size - 1) {
            accW += weights[k]
            val targetMass = (accW / totalWeight).coerceIn(0.001f, 0.999f)
            val estLocal = if (useFlatCdf) {
                mapMassToLocalBin(targetMass, localCdf)
            } else {
                targetMass * spanBins
            }
            if (!canSnapIntegerBins) {
                val minF = cutBins[k]
                val maxF = safeEnd.toFloat()
                cutBins[k + 1] = (safeStart + estLocal).coerceIn(minF, maxF)
                continue
            }

            val estGlobal = (safeStart + estLocal).toInt().coerceIn(safeStart + 1, safeEnd - 1)
            val minAllowed = (cutBins[k].toInt() + 1).coerceIn(safeStart + 1, safeEnd - 1)
            val maxAllowed = (safeEnd - (wordIndices.size - 1 - k)).coerceIn(minAllowed, safeEnd - 1)
            val lo = max(minAllowed, estGlobal - snapRadiusBins).coerceAtMost(maxAllowed)
            val hi = minOf(maxAllowed, estGlobal + snapRadiusBins).coerceAtLeast(lo)

            // Snap word boundary onto the clearest local energy dip/onset trough near estGlobal
            var bestBin = estGlobal.coerceIn(minAllowed, maxAllowed)
            var bestScore = Float.MAX_VALUE
            val searchSpan = max(1, hi - lo).toFloat()
            for (cand in lo..hi) {
                if (cand !in 0 until nBins) continue
                val energyNorm = envelope.rmsBins[cand] / envelope.peakRms.coerceAtLeast(1e-4f)
                val distNorm = kotlin.math.abs(cand - estGlobal) / searchSpan
                val score = energyNorm + distNorm * distNorm * 0.45f
                if (score < bestScore) {
                    bestScore = score
                    bestBin = cand
                }
            }
            cutBins[k + 1] = bestBin.toFloat()
        }

        for (k in wordIndices.indices) {
            val sFrac = (cutBins[k] / nBins.toFloat()).coerceIn(0f, 0.992f)
            val minEFrac = (sFrac + 0.004f).coerceAtMost(1f)
            val eFrac = (cutBins[k + 1] / nBins.toFloat()).coerceIn(minEFrac, 1f)
            outRanges[wordIndices[k]] = sFrac to eFrac
        }
    }

    private fun mapMassToLocalBin(targetMass: Float, cdf: FloatArray): Float {
        val n = cdf.size - 1
        var lo = 0
        var hi = n
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cdf[mid] < targetMass) lo = mid + 1 else hi = mid
        }
        if (lo <= 0) return 0f
        val prev = cdf[lo - 1]
        val cur = cdf[lo]
        val span = (cur - prev).coerceAtLeast(1e-6f)
        val sub = ((targetMass - prev) / span).coerceIn(0f, 1f)
        return (lo - 1 + sub).coerceIn(0f, n.toFloat())
    }

    fun drawAnimatedCaption(
        canvas: Canvas,
        width: Int,
        height: Int,
        timeline: List<TimedChunk>,
        sceneProgress: Float,
        sceneDurationSec: Float,
        captionStyle: CaptionStyle,
        textFontStyle: TextFontStyle = TextFontStyle.BOLD_IMPACT,
        captionPosition: com.example.data.CaptionPosition = com.example.data.CaptionPosition.BOTTOM,
    ) {
        if (captionStyle == CaptionStyle.OFF || timeline.isEmpty()) return

        val clampedProgress = sceneProgress.coerceIn(0f, 0.9999f)
        // Fix leading-silence & inter-chunk pause bug: NEVER fall back to timeline.last() when
        // clampedProgress sits before the first chunk or in a brief breath gap between chunks!
        val chunk = when {
            clampedProgress < timeline.first().startFrac -> timeline.first()
            else -> timeline.lastOrNull { clampedProgress >= it.startFrac } ?: timeline.first()
        }

        val chunkElapsedSec = ((clampedProgress - chunk.startFrac) * sceneDurationSec).coerceAtLeast(0f)
        val entranceT = (chunkElapsedSec / 0.16f).coerceIn(0f, 1f)
        val chunkScale = when (captionStyle) {
            CaptionStyle.POP, CaptionStyle.HIGHLIGHT, CaptionStyle.NEON, CaptionStyle.WAVE -> {
                springPopScale(entranceT, start = 0.78f, peak = 1.08f)
            }

            CaptionStyle.CLASSIC -> springPopScale(entranceT, start = 0.88f, peak = 1.04f)
            CaptionStyle.TYPEWRITER, CaptionStyle.MINIMAL, CaptionStyle.OFF -> 1f
        }
        val resolutionScale = (minOf(width, height).toFloat() / 720f).coerceIn(0.85f, 2.0f)
        val slideUpPx = when (captionStyle) {
            CaptionStyle.TYPEWRITER -> 0f
            CaptionStyle.MINIMAL -> (1f - easeOutCubic(entranceT)) * 18f * resolutionScale
            else -> (1f - easeOutCubic(entranceT)) * 14f * resolutionScale
        }
        val chunkAlpha = (easeOutCubic((chunkElapsedSec / 0.09f).coerceIn(0f, 1f)) * 255f).toInt().coerceIn(0, 255)

        // Pick the most-recently-started word cleanly (never jump to lastIndex during leading/gap silence!)
        val activeIdxInChunk = chunk.words.indexOfLast { clampedProgress >= it.startFrac }
            .coerceAtLeast(0)

        val activeWord = chunk.words[activeIdxInChunk]
        val wordSpan = max(0.001f, activeWord.endFrac - activeWord.startFrac)
        val wordProgress = ((clampedProgress - activeWord.startFrac) / wordSpan).coerceIn(0f, 1f)

        val isPortrait = height > width
        val fontSizeScale = when (textFontStyle) {
            TextFontStyle.TYPEWRITER_MONO -> 0.88f
            TextFontStyle.CLEAN_LIGHT -> 0.94f
            else -> 1.0f
        }
        val textSizePx = when (captionStyle) {
            CaptionStyle.POP -> if (isPortrait) 44f else 38f
            CaptionStyle.HIGHLIGHT -> if (isPortrait) 40f else 34f
            CaptionStyle.NEON -> if (isPortrait) 43f else 37f
            CaptionStyle.TYPEWRITER -> if (isPortrait) 36f else 31f
            CaptionStyle.WAVE -> if (isPortrait) 42f else 36f
            CaptionStyle.CLASSIC -> if (isPortrait) 39f else 33f
            CaptionStyle.MINIMAL -> if (isPortrait) 30f else 26f
            CaptionStyle.OFF -> return
        } * fontSizeScale * resolutionScale

        val uppercaseLatin = captionStyle == CaptionStyle.POP || captionStyle == CaptionStyle.NEON
        val resolvedTypeface = resolveTypeface(textFontStyle, captionStyle)
        val resolvedLetterSpacing = when (textFontStyle) {
            TextFontStyle.BOLD_IMPACT -> if (uppercaseLatin) 0.045f else 0.02f
            TextFontStyle.EDITORIAL_SERIF -> 0.02f
            TextFontStyle.PLAYFUL_ITALIC -> 0.025f
            TextFontStyle.TYPEWRITER_MONO -> 0.01f
            TextFontStyle.CLEAN_LIGHT -> 0.035f
        }

        val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            typeface = resolvedTypeface
            letterSpacing = resolvedLetterSpacing
        }

        val maxRowWidth = width * 0.84f
        val centerAnchorY = when (captionPosition) {
            com.example.data.CaptionPosition.TOP -> {
                if (isPortrait) height * 0.20f else height * 0.18f
            }

            com.example.data.CaptionPosition.CENTER -> height * 0.50f

            com.example.data.CaptionPosition.BOTTOM -> when (captionStyle) {
                CaptionStyle.MINIMAL -> height - (if (isPortrait) 118f else 62f) * resolutionScale
                else -> if (isPortrait) height * 0.65f else height * 0.75f
            }
        }

        val wordBoxes = layoutWordBoxes(
            words = chunk.words,
            paint = measurePaint,
            canvasWidth = width.toFloat(),
            maxRowWidth = maxRowWidth,
            centerY = centerAnchorY,
            uppercaseLatin = uppercaseLatin,
        )
        if (wordBoxes.isEmpty()) return

        val groupTop = wordBoxes.minOf { it.top }
        val groupBottom = wordBoxes.maxOf { it.bottom }
        val groupLeft = wordBoxes.minOf { it.left }
        val groupRight = wordBoxes.maxOf { it.left + it.width }
        val groupCenterX = width / 2f
        val groupCenterY = (groupTop + groupBottom) / 2f

        canvas.save()
        canvas.translate(0f, slideUpPx)
        canvas.scale(chunkScale, chunkScale, groupCenterX, groupCenterY)

        when (captionStyle) {
            CaptionStyle.POP -> drawPopStyle(
                canvas = canvas,
                boxes = wordBoxes,
                activeIdx = activeIdxInChunk,
                wordProgress = wordProgress,
                textSizePx = textSizePx,
                typeface = resolvedTypeface,
                chunkAlpha = chunkAlpha,
            )

            CaptionStyle.HIGHLIGHT -> drawHighlightPillStyle(
                canvas = canvas,
                boxes = wordBoxes,
                activeIdx = activeIdxInChunk,
                wordProgress = wordProgress,
                textSizePx = textSizePx,
                typeface = resolvedTypeface,
                chunkAlpha = chunkAlpha,
            )

            CaptionStyle.NEON -> drawNeonKaraokeStyle(
                canvas = canvas,
                boxes = wordBoxes,
                activeIdx = activeIdxInChunk,
                wordProgress = wordProgress,
                textSizePx = textSizePx,
                typeface = resolvedTypeface,
                chunkAlpha = chunkAlpha,
            )

            CaptionStyle.TYPEWRITER -> drawTypewriterStyle(
                canvas = canvas,
                boxes = wordBoxes,
                activeIdx = activeIdxInChunk,
                wordProgress = wordProgress,
                textSizePx = textSizePx,
                typeface = resolvedTypeface,
                chunkAlpha = chunkAlpha,
            )

            CaptionStyle.WAVE -> drawWaveBounceStyle(
                canvas = canvas,
                boxes = wordBoxes,
                activeIdx = activeIdxInChunk,
                wordProgress = wordProgress,
                textSizePx = textSizePx,
                typeface = resolvedTypeface,
                chunkAlpha = chunkAlpha,
            )

            CaptionStyle.CLASSIC -> drawClassicBounceStyle(
                canvas = canvas,
                boxes = wordBoxes,
                activeIdx = activeIdxInChunk,
                wordProgress = wordProgress,
                textSizePx = textSizePx,
                typeface = resolvedTypeface,
                chunkAlpha = chunkAlpha,
            )

            CaptionStyle.MINIMAL -> drawMinimalBarStyle(
                canvas = canvas,
                boxes = wordBoxes,
                activeIdx = activeIdxInChunk,
                groupLeft = groupLeft,
                groupTop = groupTop,
                groupRight = groupRight,
                groupBottom = groupBottom,
                textSizePx = textSizePx,
                typeface = resolvedTypeface,
                chunkAlpha = chunkAlpha,
            )

            CaptionStyle.OFF -> Unit
        }

        canvas.restore()
    }

    private fun resolveTypeface(
        fontStyle: TextFontStyle,
        captionStyle: CaptionStyle,
    ): Typeface {
        return when (fontStyle) {
            TextFontStyle.BOLD_IMPACT -> Typeface.create(
                Typeface.SANS_SERIF,
                if (captionStyle == CaptionStyle.MINIMAL) Typeface.NORMAL else Typeface.BOLD,
            )

            TextFontStyle.EDITORIAL_SERIF -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            TextFontStyle.PLAYFUL_ITALIC -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
            TextFontStyle.TYPEWRITER_MONO -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            TextFontStyle.CLEAN_LIGHT -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    }

    /**
     * Viral Hormozi / Submagic style:
     * Heavy rounded black outline, deep shadow, active word pops larger (1.17x)
     * with alternating electric yellow (#FFE600) and vivid mint-green (#39FF88).
     */
    private fun drawPopStyle(
        canvas: Canvas,
        boxes: List<WordBox>,
        activeIdx: Int,
        wordProgress: Float,
        textSizePx: Float,
        typeface: Typeface,
        chunkAlpha: Int,
    ) {
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            letterSpacing = 0.04f
            style = Paint.Style.STROKE
            strokeWidth = textSizePx * 0.24f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = Color.BLACK
            alpha = chunkAlpha
            setShadowLayer(10f, 0f, 6f, Color.argb((chunkAlpha * 0.85f).toInt(), 0, 0, 0))
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            letterSpacing = 0.04f
            style = Paint.Style.FILL
        }

        boxes.forEachIndexed { idx, box ->
            val isActive = idx == activeIdx
            val wordScale = if (isActive) activeWordPop(wordProgress, peak = 1.18f, settle = 1.07f) else 1f
            val accentColor = if (box.word.globalIndex % 2 == 0) 0xFFFFE600.toInt() else 0xFF39FF88.toInt()
            fillPaint.color = if (isActive) accentColor else Color.WHITE
            fillPaint.alpha = chunkAlpha

            canvas.save()
            if (isActive) {
                canvas.scale(wordScale, wordScale, box.centerX, box.centerY)
            }
            canvas.drawText(box.displayText, box.left, box.baselineY, strokePaint)
            canvas.drawText(box.displayText, box.left, box.baselineY, fillPaint)
            canvas.restore()
        }
    }

    /**
     * Capite / OpusClip sliding active-word pill style:
     * Crisp white bold words with a vibrant electric-indigo pill smoothly sliding
     * and snapping behind the currently spoken word!
     */
    private fun drawHighlightPillStyle(
        canvas: Canvas,
        boxes: List<WordBox>,
        activeIdx: Int,
        wordProgress: Float,
        textSizePx: Float,
        typeface: Typeface,
        chunkAlpha: Int,
    ) {
        val activeBox = boxes[activeIdx]
        val prevBox = boxes.getOrNull(activeIdx - 1)
        val slideT = easeOutCubic((wordProgress / 0.28f).coerceIn(0f, 1f))

        // Slide smoothly from previous word pill if on the same line
        val pillPadX = 14f
        val pillPadY = 8f
        val canSlide = prevBox != null && kotlin.math.abs(prevBox.baselineY - activeBox.baselineY) < 4f
        val pillLeft = if (canSlide) lerp(prevBox.left, activeBox.left, slideT) - pillPadX else activeBox.left - pillPadX
        val pillRight = if (canSlide) {
            lerp(prevBox.left + prevBox.width, activeBox.left + activeBox.width, slideT) + pillPadX
        } else {
            activeBox.left + activeBox.width + pillPadX
        }
        val pillRect = RectF(
            pillLeft,
            activeBox.top - pillPadY,
            pillRight,
            activeBox.bottom + pillPadY,
        )

        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF5B4BFF.toInt()
            alpha = (chunkAlpha * 0.96f).toInt()
            setShadowLayer(12f, 0f, 4f, Color.argb((chunkAlpha * 0.5f).toInt(), 91, 75, 255))
        }
        canvas.drawRoundRect(pillRect, 14f, 14f, pillPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            style = Paint.Style.STROKE
            strokeWidth = textSizePx * 0.17f
            strokeJoin = Paint.Join.ROUND
            color = 0xDD0A0B10.toInt()
            alpha = chunkAlpha
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            style = Paint.Style.FILL
            color = Color.WHITE
            alpha = chunkAlpha
        }

        boxes.forEachIndexed { idx, box ->
            val isActive = idx == activeIdx
            val scale = if (isActive) activeWordPop(wordProgress, peak = 1.09f, settle = 1.03f) else 1f
            canvas.save()
            if (isActive) canvas.scale(scale, scale, box.centerX, box.centerY)
            if (!isActive) {
                canvas.drawText(box.displayText, box.left, box.baselineY, strokePaint)
            }
            fillPaint.alpha = if (isActive) chunkAlpha else (chunkAlpha * 0.92f).toInt()
            canvas.drawText(box.displayText, box.left, box.baselineY, fillPaint)
            canvas.restore()
        }
    }

    /**
     * Glowing Karaoke / MrBeast style:
     * Upcoming words stay softly dimmed; as each word is spoken it pops and glows
     * with luminous cyan/gold neon energy.
     */
    private fun drawNeonKaraokeStyle(
        canvas: Canvas,
        boxes: List<WordBox>,
        activeIdx: Int,
        wordProgress: Float,
        textSizePx: Float,
        typeface: Typeface,
        chunkAlpha: Int,
    ) {
        val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            letterSpacing = 0.04f
            style = Paint.Style.STROKE
            strokeWidth = textSizePx * 0.20f
            strokeJoin = Paint.Join.ROUND
            color = 0xFF07111F.toInt()
            alpha = chunkAlpha
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            letterSpacing = 0.04f
            style = Paint.Style.FILL
        }

        boxes.forEachIndexed { idx, box ->
            val isActive = idx == activeIdx
            val isSpoken = idx < activeIdx
            val scale = if (isActive) activeWordPop(wordProgress, peak = 1.15f, settle = 1.05f) else 1f

            if (isActive) {
                fillPaint.color = 0xFF00F0FF.toInt()
                fillPaint.alpha = chunkAlpha
                fillPaint.setShadowLayer(18f, 0f, 0f, Color.argb(chunkAlpha, 0, 240, 255))
            } else if (isSpoken) {
                fillPaint.color = Color.WHITE
                fillPaint.alpha = chunkAlpha
                fillPaint.setShadowLayer(8f, 0f, 0f, Color.argb((chunkAlpha * 0.45f).toInt(), 0, 240, 255))
            } else {
                fillPaint.color = Color.WHITE
                fillPaint.alpha = (chunkAlpha * 0.55f).toInt()
                fillPaint.clearShadowLayer()
            }

            canvas.save()
            if (isActive) canvas.scale(scale, scale, box.centerX, box.centerY)
            outlinePaint.alpha = if (idx <= activeIdx) chunkAlpha else (chunkAlpha * 0.65f).toInt()
            canvas.drawText(box.displayText, box.left, box.baselineY, outlinePaint)
            canvas.drawText(box.displayText, box.left, box.baselineY, fillPaint)
            canvas.restore()
        }
    }

    /**
     * Typewriter Reveal:
     * Words appear sequentially as they are spoken with a dark frosted backdrop
     * and an animated mint-glowing typing cursor after the active word.
     */
    private fun drawTypewriterStyle(
        canvas: Canvas,
        boxes: List<WordBox>,
        activeIdx: Int,
        wordProgress: Float,
        textSizePx: Float,
        typeface: Typeface,
        chunkAlpha: Int,
    ) {
        val visibleBoxes = boxes.take(activeIdx + 1)
        if (visibleBoxes.isEmpty()) return

        val bgRect = RectF(
            visibleBoxes.minOf { it.left } - 20f,
            visibleBoxes.minOf { it.top } - 12f,
            visibleBoxes.maxOf { it.left + it.width } + 28f,
            visibleBoxes.maxOf { it.bottom } + 12f,
        )
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF0C1018.toInt()
            alpha = (chunkAlpha * 0.80f).toInt()
        }
        canvas.drawRoundRect(bgRect, 14f, 14f, bgPaint)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            style = Paint.Style.FILL
        }

        visibleBoxes.forEachIndexed { idx, box ->
            val isActive = idx == activeIdx
            fillPaint.color = if (isActive) 0xFF7CFFCB.toInt() else Color.WHITE
            fillPaint.alpha = chunkAlpha
            canvas.drawText(box.displayText, box.left, box.baselineY, fillPaint)
        }

        // Animated blinking cursor bar right after the active word
        val cursorVisible = ((wordProgress * 4f).toInt() % 2) == 0
        if (cursorVisible) {
            val activeBox = visibleBoxes.last()
            val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF7CFFCB.toInt()
                alpha = chunkAlpha
            }
            val cursorX = activeBox.left + activeBox.width + 6f
            canvas.drawRoundRect(
                RectF(cursorX, activeBox.top + 3f, cursorX + 4.5f, activeBox.bottom - 2f),
                2f,
                2f,
                cursorPaint,
            )
        }
    }

    /**
     * Wave Bounce:
     * Active word leaps upward in a playful sinusoidal wave arc with vivid magenta glow
     * and crisp black rounded outline.
     */
    private fun drawWaveBounceStyle(
        canvas: Canvas,
        boxes: List<WordBox>,
        activeIdx: Int,
        wordProgress: Float,
        textSizePx: Float,
        typeface: Typeface,
        chunkAlpha: Int,
    ) {
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            style = Paint.Style.STROKE
            strokeWidth = textSizePx * 0.22f
            strokeJoin = Paint.Join.ROUND
            color = Color.BLACK
            alpha = chunkAlpha
            setShadowLayer(10f, 0f, 5f, Color.argb((chunkAlpha * 0.85f).toInt(), 0, 0, 0))
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            style = Paint.Style.FILL
        }

        boxes.forEachIndexed { idx, box ->
            val isActive = idx == activeIdx
            val jumpY = if (isActive) -sin(wordProgress.coerceIn(0f, 1f) * PI).toFloat() * 16f else 0f
            val scale = if (isActive) activeWordPop(wordProgress, peak = 1.14f, settle = 1.05f) else 1f
            fillPaint.color = if (isActive) 0xFFFF7AE0.toInt() else Color.WHITE
            fillPaint.alpha = chunkAlpha

            canvas.save()
            canvas.translate(0f, jumpY)
            if (isActive) {
                canvas.scale(scale, scale, box.centerX, box.centerY)
            }
            canvas.drawText(box.displayText, box.left, box.baselineY, strokePaint)
            canvas.drawText(box.displayText, box.left, box.baselineY, fillPaint)
            canvas.restore()
        }
    }

    /**
     * Classic Bold Bounce:
     * Crisp bold white captions with thick rounded black outline + gentle active-word golden glow.
     */
    private fun drawClassicBounceStyle(
        canvas: Canvas,
        boxes: List<WordBox>,
        activeIdx: Int,
        wordProgress: Float,
        textSizePx: Float,
        typeface: Typeface,
        chunkAlpha: Int,
    ) {
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            style = Paint.Style.STROKE
            strokeWidth = textSizePx * 0.22f
            strokeJoin = Paint.Join.ROUND
            color = Color.BLACK
            alpha = chunkAlpha
            setShadowLayer(8f, 0f, 4f, Color.argb((chunkAlpha * 0.8f).toInt(), 0, 0, 0))
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            style = Paint.Style.FILL
        }

        boxes.forEachIndexed { idx, box ->
            val isActive = idx == activeIdx
            val scale = if (isActive) activeWordPop(wordProgress, peak = 1.08f, settle = 1.02f) else 1f
            fillPaint.color = if (isActive) 0xFFFFF3B0.toInt() else Color.WHITE
            fillPaint.alpha = chunkAlpha

            canvas.save()
            if (isActive) canvas.scale(scale, scale, box.centerX, box.centerY)
            canvas.drawText(box.displayText, box.left, box.baselineY, strokePaint)
            canvas.drawText(box.displayText, box.left, box.baselineY, fillPaint)
            canvas.restore()
        }
    }

    /**
     * Minimal Editorial Lower-Third:
     * Sleek translucent frosted bar with hairline border and crisp word-by-word illumination.
     */
    private fun drawMinimalBarStyle(
        canvas: Canvas,
        boxes: List<WordBox>,
        activeIdx: Int,
        groupLeft: Float,
        groupTop: Float,
        groupRight: Float,
        groupBottom: Float,
        textSizePx: Float,
        typeface: Typeface,
        chunkAlpha: Int,
    ) {
        val rect = RectF(
            groupLeft - 22f,
            groupTop - 14f,
            groupRight + 22f,
            groupBottom + 14f,
        )
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF111216.toInt()
            alpha = (chunkAlpha * 0.78f).toInt()
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = (chunkAlpha * 0.24f).toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(rect, 18f, 18f, bgPaint)
        canvas.drawRoundRect(rect, 18f, 18f, borderPaint)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            style = Paint.Style.FILL
        }

        boxes.forEachIndexed { idx, box ->
            val isLit = idx <= activeIdx
            fillPaint.color = Color.WHITE
            fillPaint.alpha = if (isLit) chunkAlpha else (chunkAlpha * 0.55f).toInt()
            canvas.drawText(box.displayText, box.left, box.baselineY, fillPaint)
        }
    }

    private fun layoutWordBoxes(
        words: List<TimedWord>,
        paint: Paint,
        canvasWidth: Float,
        maxRowWidth: Float,
        centerY: Float,
        uppercaseLatin: Boolean,
    ): List<WordBox> {
        val spaceW = paint.measureText(" ") * 1.15f
        val fm = paint.fontMetrics
        val lineHeight = (fm.descent - fm.ascent) * 1.24f

        val formatted = words.map { w ->
            val display = if (uppercaseLatin && isMostlyLatin(w.text)) {
                w.text.uppercase(Locale.US)
            } else {
                w.text
            }
            w to display
        }

        // Wrap words into centered rows
        val rows = mutableListOf<MutableList<Pair<TimedWord, String>>>()
        var currentRow = mutableListOf<Pair<TimedWord, String>>()
        var currentWidth = 0f

        for (pair in formatted) {
            val wWidth = paint.measureText(pair.second)
            val needed = if (currentRow.isEmpty()) wWidth else currentWidth + spaceW + wWidth
            if (currentRow.isNotEmpty() && needed > maxRowWidth) {
                rows.add(currentRow)
                currentRow = mutableListOf(pair)
                currentWidth = wWidth
            } else {
                currentRow.add(pair)
                currentWidth = needed
            }
        }
        if (currentRow.isNotEmpty()) rows.add(currentRow)

        val totalBlockH = rows.size * lineHeight
        val startTop = centerY - totalBlockH / 2f
        val result = mutableListOf<WordBox>()

        rows.forEachIndexed { rowIdx, row ->
            val widths = row.map { paint.measureText(it.second) }
            val totalRowW = widths.sum() + spaceW * max(0, row.size - 1)
            var cursorX = (canvasWidth - totalRowW) / 2f
            val rowTop = startTop + rowIdx * lineHeight
            val baselineY = rowTop - fm.ascent

            row.forEachIndexed { colIdx, (timedWord, displayText) ->
                val wW = widths[colIdx]
                result.add(
                    WordBox(
                        word = timedWord,
                        displayText = displayText,
                        left = cursorX,
                        baselineY = baselineY,
                        width = wW,
                        top = baselineY + fm.ascent,
                        bottom = baselineY + fm.descent,
                    )
                )
                cursorX += wW + spaceW
            }
        }
        return result
    }

    private fun isMostlyLatin(text: String): Boolean {
        var latinCount = 0
        var letterCount = 0
        for (ch in text) {
            if (ch.isLetter()) {
                letterCount++
                if (ch in 'A'..'Z' || ch in 'a'..'z') latinCount++
            }
        }
        return letterCount > 0 && latinCount == letterCount
    }

    private fun springPopScale(t: Float, start: Float, peak: Float): Float {
        if (t <= 0f) return start
        if (t >= 1f) return 1f
        return if (t < 0.55f) {
            val p = easeOutCubic(t / 0.55f)
            lerp(start, peak, p)
        } else {
            val p = (t - 0.55f) / 0.45f
            lerp(peak, 1f, easeOutCubic(p))
        }
    }

    private fun activeWordPop(wordProgress: Float, peak: Float, settle: Float): Float {
        val t = wordProgress.coerceIn(0f, 1f)
        return when {
            t < 0.22f -> lerp(1f, peak, sin((t / 0.22f) * (PI / 2.0)).toFloat())
            t < 0.55f -> lerp(peak, settle, easeOutCubic((t - 0.22f) / 0.33f))
            else -> settle
        }
    }

    private fun easeOutCubic(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        return 1f - (1f - clamped).pow(3)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
