package com.sdassistant.speaker

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Pure-Kotlin 16 kHz PCM16 audio quality analyzer.
 * Rejects recordings that are empty, too short, silent/quiet, overly noisy, or heavily clipped
 * before passing frames into the ONNX speaker encoder.
 */
class AudioQualityAnalyzer(
    private val sampleRateHz: Int = VerifiedSpeakerModelSpec.SAMPLE_RATE_HZ,
    private val minTotalDurationMs: Int = 1_500,
    private val minActiveSpeechMs: Int = 900,
    private val minSpeechRmsDb: Float = -38.0f,
    private val maxNoiseFloorDb: Float = -22.0f,
    private val minSnrDb: Float = 6.0f,
    private val maxClippedRatio: Float = 0.05f
) {

    fun analyze(pcm16: ShortArray): AudioQualityReport {
        if (pcm16.isEmpty()) {
            return AudioQualityReport(
                isAcceptable = false,
                issue = AudioQualityIssue.EMPTY,
                totalDurationMs = 0,
                activeSpeechMs = 0,
                speechRmsDb = -96f,
                noiseFloorDb = -96f,
                snrDb = 0f,
                clippedRatio = 0f,
                message = "No audio captured. Please speak clearly into the microphone."
            )
        }

        val totalDurationMs = ((pcm16.size.toLong() * 1000L) / sampleRateHz).toInt()
        if (totalDurationMs < minTotalDurationMs) {
            return AudioQualityReport(
                isAcceptable = false,
                issue = AudioQualityIssue.TOO_SHORT,
                totalDurationMs = totalDurationMs,
                activeSpeechMs = 0,
                speechRmsDb = -96f,
                noiseFloorDb = -96f,
                snrDb = 0f,
                clippedRatio = 0f,
                message = "Recording too short (${totalDurationMs}ms). Speak naturally for at least ${minTotalDurationMs / 1000.0}s."
            )
        }

        // Clipping check
        var clippedSamples = 0
        for (s in pcm16) {
            if (abs(s.toInt()) >= CLIP_THRESHOLD_PCM16) {
                clippedSamples++
            }
        }
        val clippedRatio = clippedSamples.toFloat() / pcm16.size.toFloat()

        // 20ms frame RMS energy analysis
        val frameSize = (sampleRateHz * FRAME_MS) / 1000
        val frameCount = pcm16.size / frameSize
        if (frameCount <= 0) {
            return AudioQualityReport(
                isAcceptable = false,
                issue = AudioQualityIssue.TOO_SHORT,
                totalDurationMs = totalDurationMs,
                activeSpeechMs = 0,
                speechRmsDb = -96f,
                noiseFloorDb = -96f,
                snrDb = 0f,
                clippedRatio = clippedRatio,
                message = "Insufficient speech frames."
            )
        }

        val frameRmsList = FloatArray(frameCount)
        for (f in 0 until frameCount) {
            val offset = f * frameSize
            var sumSq = 0.0
            for (i in 0 until frameSize) {
                val norm = pcm16[offset + i] / 32768.0
                sumSq += norm * norm
            }
            frameRmsList[f] = sqrt(sumSq / frameSize).toFloat()
        }

        val sortedRms = frameRmsList.sortedArray()
        val noiseIdx = ((frameCount - 1) * 0.05f).toInt().coerceIn(0, frameCount - 1)
        val speechPeakIdx = ((frameCount - 1) * 0.90f).toInt().coerceIn(0, frameCount - 1)

        val noiseFloorRms = max(sortedRms[noiseIdx], EPSILON)
        val speechRefRms = max(sortedRms[speechPeakIdx], EPSILON)
        val noiseFloorDb = toDbfs(noiseFloorRms)
        val speechPeakDb = toDbfs(speechRefRms)

        // Adaptive voice activity gate bounded below peak speech energy
        val vadThreshold = max(MIN_ACTIVE_FRAME_RMS, minOf(noiseFloorRms * 1.6f, speechRefRms * 0.55f))
        var activeFrames = 0
        var activeEnergySum = 0.0
        for (rms in frameRmsList) {
            if (rms >= vadThreshold) {
                activeFrames++
                activeEnergySum += rms * rms
            }
        }

        val activeSpeechMs = activeFrames * FRAME_MS
        val speechRms = if (activeFrames > 0) {
            sqrt(activeEnergySum / activeFrames).toFloat()
        } else {
            speechRefRms
        }
        val speechRmsDb = toDbfs(max(speechRms, EPSILON))
        val snrDb = speechRmsDb - noiseFloorDb

        if (clippedRatio > maxClippedRatio) {
            return AudioQualityReport(
                isAcceptable = false,
                issue = AudioQualityIssue.CLIPPED,
                totalDurationMs = totalDurationMs,
                activeSpeechMs = activeSpeechMs,
                speechRmsDb = speechRmsDb,
                noiseFloorDb = noiseFloorDb,
                snrDb = snrDb,
                clippedRatio = clippedRatio,
                message = "Audio is distorted/clipping. Hold the phone slightly further from your mouth."
            )
        }

        if (speechPeakDb < minSpeechRmsDb || speechRmsDb < minSpeechRmsDb) {
            return AudioQualityReport(
                isAcceptable = false,
                issue = AudioQualityIssue.TOO_QUIET,
                totalDurationMs = totalDurationMs,
                activeSpeechMs = activeSpeechMs,
                speechRmsDb = speechRmsDb,
                noiseFloorDb = noiseFloorDb,
                snrDb = snrDb,
                clippedRatio = clippedRatio,
                message = "Speech is too quiet or silent (${speechRmsDb.toInt()} dBFS). Speak at a normal volume."
            )
        }

        var zeroCrossings = 0
        for (i in 1 until pcm16.size) {
            if ((pcm16[i] >= 0) != (pcm16[i - 1] >= 0)) {
                zeroCrossings++
            }
        }
        val zcr = zeroCrossings.toFloat() / max(1, pcm16.size - 1).toFloat()
        val activeRatio = activeFrames.toFloat() / frameCount.toFloat()
        val dynamicRangeDb = speechPeakDb - noiseFloorDb
        val isContinuousVoicedSpeech =
            activeRatio >= 0.85f &&
                zcr in 0.012f..0.26f &&
                dynamicRangeDb >= 2.0f &&
                speechRmsDb >= -34.0f

        if ((noiseFloorDb > maxNoiseFloorDb || snrDb < minSnrDb) && !isContinuousVoicedSpeech) {
            return AudioQualityReport(
                isAcceptable = false,
                issue = AudioQualityIssue.TOO_NOISY,
                totalDurationMs = totalDurationMs,
                activeSpeechMs = activeSpeechMs,
                speechRmsDb = speechRmsDb,
                noiseFloorDb = noiseFloorDb,
                snrDb = snrDb,
                clippedRatio = clippedRatio,
                message = "Too much background noise (SNR ${"%.1f".format(snrDb)} dB). Try speaking in a quieter spot."
            )
        }

        if (activeSpeechMs < minActiveSpeechMs) {
            return AudioQualityReport(
                isAcceptable = false,
                issue = AudioQualityIssue.TOO_SHORT,
                totalDurationMs = totalDurationMs,
                activeSpeechMs = activeSpeechMs,
                speechRmsDb = speechRmsDb,
                noiseFloorDb = noiseFloorDb,
                snrDb = snrDb,
                clippedRatio = clippedRatio,
                message = "Not enough active speech (${activeSpeechMs}ms). Speak a full short sentence."
            )
        }

        return AudioQualityReport(
            isAcceptable = true,
            issue = AudioQualityIssue.OK,
            totalDurationMs = totalDurationMs,
            activeSpeechMs = activeSpeechMs,
            speechRmsDb = speechRmsDb,
            noiseFloorDb = noiseFloorDb,
            snrDb = snrDb,
            clippedRatio = clippedRatio,
            message = "Audio quality good (${activeSpeechMs}ms speech, SNR ${"%.1f".format(snrDb)} dB)."
        )
    }

    private fun toDbfs(rms: Float): Float = (20.0 * log10(max(rms.toDouble(), EPSILON.toDouble()))).toFloat()

    companion object {
        private const val FRAME_MS = 20
        private const val CLIP_THRESHOLD_PCM16 = 32_400
        private const val MIN_ACTIVE_FRAME_RMS = 0.012f
        private const val EPSILON = 1e-6f
    }
}
