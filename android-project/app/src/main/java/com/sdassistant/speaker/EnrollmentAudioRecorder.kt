package com.sdassistant.speaker

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Short-lived on-device 16 kHz PCM16 microphone recorder for Dipak voice enrollment & testing.
 * Clearly exposes [isRecording] so the UI always indicates when the mic is active,
 * and releases AudioRecord immediately after capture (no continuous background CPU load).
 */
class EnrollmentAudioRecorder {

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _liveLevel = MutableStateFlow(0f)
    val liveLevel: StateFlow<Float> = _liveLevel.asStateFlow()

    private val cancelRequested = AtomicBoolean(false)

    fun cancelRecording() {
        cancelRequested.set(true)
    }

    @SuppressLint("MissingPermission")
    suspend fun recordSample(durationMs: Int = DEFAULT_SAMPLE_DURATION_MS): ShortArray? =
        withContext(Dispatchers.IO) {
            cancelRequested.set(false)
            val sampleRate = VerifiedSpeakerModelSpec.SAMPLE_RATE_HZ
            val targetSamples = (sampleRate * durationMs) / 1000
            val minBufBytes = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufBytes <= 0) return@withContext null

            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBufBytes * 2, 6400)
                )
            }.getOrNull() ?: return@withContext null

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@withContext null
            }

            val collected = ShortArray(targetSamples)
            var offset = 0
            val chunk = ShortArray(1600) // 100ms chunks

            try {
                recorder.startRecording()
                _isRecording.value = true
                while (isActive && !cancelRequested.get() && offset < targetSamples) {
                    val toRead = minOf(chunk.size, targetSamples - offset)
                    val read = recorder.read(chunk, 0, toRead)
                    if (read > 0) {
                        chunk.copyInto(collected, destinationOffset = offset, startIndex = 0, endIndex = read)
                        offset += read
                        _liveLevel.value = computeRms(chunk, read)
                    } else if (read < 0) {
                        break
                    }
                }
            } finally {
                _isRecording.value = false
                _liveLevel.value = 0f
                runCatching {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                    recorder.release()
                }
            }

            if (cancelRequested.get() || offset == 0) {
                null
            } else if (offset == targetSamples) {
                collected
            } else {
                collected.copyOf(offset)
            }
        }

    private fun computeRms(samples: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until count) {
            val norm = samples[i] / 32768.0
            sumSq += norm * norm
        }
        return sqrt(sumSq / count).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val DEFAULT_SAMPLE_DURATION_MS = 3_200
    }
}
