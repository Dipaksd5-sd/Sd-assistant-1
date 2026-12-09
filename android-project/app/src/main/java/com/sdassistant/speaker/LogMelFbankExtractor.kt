package com.sdassistant.speaker

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

data class FbankFeatures(
    val numFrames: Int,
    val numBins: Int,
    val flatData: FloatArray
)

/**
 * Pure-Kotlin Kaldi-compatible 80-dimensional Log-Mel Filterbank (Fbank) extractor.
 *
 * Matches the preprocessing contract of 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx:
 * - 16 kHz mono PCM16 scaled to [-1.0, 1.0]
 * - 25ms frame length (400 samples), 10ms hop (160 samples), snip_edges = true
 * - Frame DC offset removal, pre-emphasis (0.97), Povey window
 * - 512-point Radix-2 FFT -> power spectrum -> 80 Mel bins (20 Hz .. 7600 Hz) -> natural log
 * - Utterance-level Cepstral Mean Normalization (CMVN)
 */
class LogMelFbankExtractor(
    private val sampleRateHz: Int = VerifiedSpeakerModelSpec.SAMPLE_RATE_HZ,
    private val numMelBins: Int = VerifiedSpeakerModelSpec.FBANK_NUM_BINS,
    private val frameLengthSamples: Int = 400, // 25ms @ 16kHz
    private val frameShiftSamples: Int = 160,  // 10ms @ 16kHz
    private val fftSize: Int = 512,
    private val preEmphasisCoeff: Float = 0.97f,
    private val lowFreqHz: Double = 20.0,
    private val highFreqHz: Double = 7600.0
) {
    private val poveyWindow: FloatArray = FloatArray(frameLengthSamples) { i ->
        val hann = 0.5 - 0.5 * cos(2.0 * PI * i / (frameLengthSamples - 1))
        hann.pow(0.85).toFloat()
    }

    private val melFilterbank: Array<FloatArray> = buildMelFilterbank()

    fun extract(pcm16: ShortArray): FbankFeatures {
        if (pcm16.size < frameLengthSamples) {
            return FbankFeatures(0, numMelBins, FloatArray(0))
        }

        val numFrames = 1 + (pcm16.size - frameLengthSamples) / frameShiftSamples
        val output = FloatArray(numFrames * numMelBins)
        val real = DoubleArray(fftSize)
        val imag = DoubleArray(fftSize)
        val powerSpectrum = DoubleArray(fftSize / 2 + 1)
        val binSums = DoubleArray(numMelBins)

        for (frameIdx in 0 until numFrames) {
            val start = frameIdx * frameShiftSamples

            // 1. Scale PCM16 -> [-1, 1] and compute frame mean for DC offset removal
            var mean = 0.0
            for (i in 0 until frameLengthSamples) {
                mean += pcm16[start + i] / 32768.0
            }
            mean /= frameLengthSamples

            // 2. DC removal + pre-emphasis + Povey window
            var prevSample = (pcm16[start] / 32768.0) - mean
            for (i in 0 until frameLengthSamples) {
                val cur = (pcm16[start + i] / 32768.0) - mean
                val preEmph = if (i == 0) {
                    cur * (1.0 - preEmphasisCoeff)
                } else {
                    cur - preEmphasisCoeff * prevSample
                }
                prevSample = cur
                real[i] = preEmph * poveyWindow[i]
                imag[i] = 0.0
            }
            for (i in frameLengthSamples until fftSize) {
                real[i] = 0.0
                imag[i] = 0.0
            }

            // 3. In-place Radix-2 FFT
            fftRadix2(real, imag)

            // 4. Magnitude-squared power spectrum
            for (k in 0..fftSize / 2) {
                powerSpectrum[k] = real[k] * real[k] + imag[k] * imag[k]
            }

            // 5. Apply 80 Mel triangular filters + log energy
            val frameOffset = frameIdx * numMelBins
            for (m in 0 until numMelBins) {
                val weights = melFilterbank[m]
                var melEnergy = 0.0
                for (k in weights.indices) {
                    val w = weights[k]
                    if (w > 0f) {
                        melEnergy += powerSpectrum[k] * w
                    }
                }
                val logVal = ln(max(melEnergy, 1e-10))
                output[frameOffset + m] = logVal.toFloat()
                binSums[m] += logVal
            }
        }

        // 6. Utterance-level CMVN (per-bin mean subtraction)
        if (numFrames > 0) {
            for (m in 0 until numMelBins) {
                val mean = (binSums[m] / numFrames).toFloat()
                for (frameIdx in 0 until numFrames) {
                    val idx = frameIdx * numMelBins + m
                    output[idx] -= mean
                }
            }
        }

        return FbankFeatures(numFrames = numFrames, numBins = numMelBins, flatData = output)
    }

    private fun buildMelFilterbank(): Array<FloatArray> {
        val numSpectrumBins = fftSize / 2 + 1
        val lowMel = hzToMel(lowFreqHz)
        val highMel = hzToMel(highFreqHz)
        val melPoints = DoubleArray(numMelBins + 2) { i ->
            lowMel + (highMel - lowMel) * i / (numMelBins + 1)
        }
        val fftFreqStep = sampleRateHz.toDouble() / fftSize.toDouble()

        return Array(numMelBins) { m ->
            val leftHz = melToHz(melPoints[m])
            val centerHz = melToHz(melPoints[m + 1])
            val rightHz = melToHz(melPoints[m + 2])
            FloatArray(numSpectrumBins) { k ->
                val freq = k * fftFreqStep
                when {
                    freq <= leftHz || freq >= rightHz -> 0f
                    freq <= centerHz -> ((freq - leftHz) / max(centerHz - leftHz, 1e-9)).toFloat()
                    else -> ((rightHz - freq) / max(rightHz - centerHz, 1e-9)).toFloat()
                }
            }
        }
    }

    private fun hzToMel(hz: Double): Double = 1127.0 * ln(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (kotlin.math.exp(mel / 1127.0) - 1.0)

    private fun fftRadix2(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val angle = -2.0 * PI / len
            val wLenReal = cos(angle)
            val wLenImag = sin(angle)
            var i = 0
            while (i < n) {
                var wReal = 1.0
                var wImag = 0.0
                val half = len / 2
                for (k in 0 until half) {
                    val uReal = real[i + k]
                    val uImag = imag[i + k]
                    val vReal = real[i + k + half] * wReal - imag[i + k + half] * wImag
                    val vImag = real[i + k + half] * wImag + imag[i + k + half] * wReal

                    real[i + k] = uReal + vReal
                    imag[i + k] = uImag + vImag
                    real[i + k + half] = uReal - vReal
                    imag[i + k + half] = uImag - vImag

                    val nextWReal = wReal * wLenReal - wImag * wLenImag
                    wImag = wReal * wLenImag + wImag * wLenReal
                    wReal = nextWReal
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/**
 * Vector similarity helpers (L2 normalization, cosine similarity, centroid aggregation).
 */
object SpeakerVectorMath {
    fun l2Normalize(vector: FloatArray): FloatArray {
        var normSq = 0.0
        for (v in vector) normSq += v.toDouble() * v.toDouble()
        val norm = kotlin.math.sqrt(normSq)
        if (norm <= 1e-12) return FloatArray(vector.size)
        return FloatArray(vector.size) { i -> (vector[i] / norm).toFloat() }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val va = a[i].toDouble()
            val vb = b[i].toDouble()
            dot += va * vb
            normA += va * va
            normB += vb * vb
        }
        val denom = kotlin.math.sqrt(normA * normB)
        if (denom <= 1e-12) return 0f
        return (dot / denom).toFloat().coerceIn(-1f, 1f)
    }

    fun computeCentroid(embeddings: List<FloatArray>): FloatArray {
        if (embeddings.isEmpty()) return FloatArray(0)
        val dim = embeddings.first().size
        val sum = FloatArray(dim)
        for (emb in embeddings) {
            val normalized = l2Normalize(emb)
            for (i in 0 until dim) {
                sum[i] += normalized[i]
            }
        }
        return l2Normalize(sum)
    }
}
