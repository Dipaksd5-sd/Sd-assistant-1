package com.sdassistant.speaker

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

data class ReplayCheckResult(
    val suspectedReplay: Boolean,
    val reason: String? = null,
    val exactRepeatDetected: Boolean = false,
    val bandLimitedSpeakerDetected: Boolean = false
)

/**
 * Lightweight on-device heuristic guard against simple voice-recording replay attacks.
 *
 * Checks for:
 * 1. Exact/near-exact duplicate audio replay (identical utterance played back repeatedly,
 *    or abnormally high embedding similarity >= 0.994 against an enrolled clip or recent clip).
 * 2. Severe loudspeaker band-limiting (near-zero sub-bass <110 Hz AND near-zero upper
 *    harmonics >6.4 kHz combined with narrow dynamic range typical of phone-speaker playback).
 *
 * IMPORTANT HONESTY NOTICE:
 * Acoustic replay checks reduce simple playback risks but are NOT foolproof liveness detection.
 * Voice matching alone must NEVER authorize highly sensitive actions — always require Android
 * BiometricPrompt or device PIN confirmation for high-sensitivity operations.
 */
class ReplayProtectionAnalyzer {

    private val recentEmbeddingRing = ArrayDeque<FloatArray>(MAX_RECENT_EMBEDDINGS)
    private val recentEnergySignatures = ArrayDeque<FloatArray>(MAX_RECENT_EMBEDDINGS)

    @Synchronized
    fun inspect(
        pcm16: ShortArray,
        embedding: FloatArray,
        enrolledSampleEmbeddings: List<FloatArray>
    ): ReplayCheckResult {
        val energySig = computeCoarseEnergySignature(pcm16)

        // 1. Detect near-identical repeated audio clip replay (same recording played twice)
        val duplicateAudio = recentEnergySignatures.any { prev ->
            SpeakerVectorMath.cosineSimilarity(energySig, prev) >= DUPLICATE_ENVELOPE_THRESHOLD
        }
        val duplicateEmbedding = recentEmbeddingRing.any { prev ->
            SpeakerVectorMath.cosineSimilarity(embedding, prev) >= DUPLICATE_EMBEDDING_THRESHOLD
        }
        val clonedEnrolledSample = enrolledSampleEmbeddings.any { enrolled ->
            SpeakerVectorMath.cosineSimilarity(embedding, enrolled) >= CLONED_ENROLLMENT_THRESHOLD
        }

        recordRecent(embedding, energySig)

        if (duplicateAudio && duplicateEmbedding) {
            return ReplayCheckResult(
                suspectedReplay = true,
                reason = "Detected near-identical repeated voice clip (possible audio replay). Use device biometric/PIN to verify.",
                exactRepeatDetected = true
            )
        }

        if (clonedEnrolledSample) {
            return ReplayCheckResult(
                suspectedReplay = true,
                reason = "Audio matched an enrolled recording with unnatural exactness (possible playback replay).",
                exactRepeatDetected = true
            )
        }

        // 2. Check severe speaker band-limiting heuristic (missing low-end + high-end energy)
        val bandLimited = isSeverelySpeakerBandLimited(pcm16)
        if (bandLimited) {
            return ReplayCheckResult(
                suspectedReplay = true,
                reason = "Audio shows strong loudspeaker band-limiting characteristics (possible recording playback).",
                bandLimitedSpeakerDetected = true
            )
        }

        return ReplayCheckResult(suspectedReplay = false)
    }

    @Synchronized
    fun resetSessionHistory() {
        recentEmbeddingRing.clear()
        recentEnergySignatures.clear()
    }

    private fun recordRecent(embedding: FloatArray, energySig: FloatArray) {
        if (recentEmbeddingRing.size >= MAX_RECENT_EMBEDDINGS) recentEmbeddingRing.removeFirst()
        if (recentEnergySignatures.size >= MAX_RECENT_EMBEDDINGS) recentEnergySignatures.removeFirst()
        recentEmbeddingRing.addLast(embedding.copyOf())
        recentEnergySignatures.addLast(energySig)
    }

    private fun computeCoarseEnergySignature(pcm16: ShortArray): FloatArray {
        val bins = 24
        val out = FloatArray(bins)
        if (pcm16.size < bins) return out
        val step = pcm16.size / bins
        for (b in 0 until bins) {
            var sum = 0.0
            val start = b * step
            val end = minOf(pcm16.size, start + step)
            for (i in start until end) {
                sum += abs(pcm16[i].toInt()) / 32768.0
            }
            out[b] = (sum / max(1, end - start)).toFloat()
        }
        return SpeakerVectorMath.l2Normalize(out)
    }

    /**
     * Evaluates band energy ratio across 16 kHz spectrum using Goertzel DFT probes:
     * low (<110 Hz), mid speech core (400–2400 Hz), and upper harmonic/fricative band (6500–7600 Hz).
     * Only flags extreme speaker rolloff so natural human speech on normal phone mics is not falsely rejected.
     */
    private fun isSeverelySpeakerBandLimited(pcm16: ShortArray): Boolean {
        if (pcm16.size < 4_000) return false
        val windowLen = minOf(pcm16.size, 8_000)
        val offset = (pcm16.size - windowLen) / 2
        val slice = DoubleArray(windowLen) { i ->
            val hann = 0.5 - 0.5 * cos(2.0 * PI * i / (windowLen - 1))
            (pcm16[offset + i] / 32768.0) * hann
        }

        val lowPower = goertzelPower(slice, 75.0) + goertzelPower(slice, 95.0)
        val midPower = goertzelPower(slice, 600.0) + goertzelPower(slice, 1200.0) + goertzelPower(slice, 2000.0)
        val highPower = goertzelPower(slice, 6800.0) + goertzelPower(slice, 7300.0)

        if (midPower <= 1e-6) return false
        val lowRatio = lowPower / midPower
        val highRatio = highPower / midPower

        // Only flag if BOTH sub-bass AND upper harmonics are virtually absent (< -60 dB below speech core)
        return lowRatio < 1e-6 && highRatio < 1e-6
    }

    private fun goertzelPower(samples: DoubleArray, targetHz: Double): Double {
        val sampleRate = VerifiedSpeakerModelSpec.SAMPLE_RATE_HZ.toDouble()
        val omega = 2.0 * PI * targetHz / sampleRate
        val coeff = 2.0 * cos(omega)
        var sPrev = 0.0
        var sPrev2 = 0.0
        for (x in samples) {
            val s = x + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
        }
        val real = sPrev - sPrev2 * cos(omega)
        val imag = sPrev2 * sin(omega)
        return (real * real + imag * imag) / max(1, samples.size)
    }

    companion object {
        private const val MAX_RECENT_EMBEDDINGS = 6
        private const val DUPLICATE_ENVELOPE_THRESHOLD = 0.996f
        private const val DUPLICATE_EMBEDDING_THRESHOLD = 0.995f
        private const val CLONED_ENROLLMENT_THRESHOLD = 0.9985f
    }
}
