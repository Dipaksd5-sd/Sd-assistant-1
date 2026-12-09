package com.sdassistant.audio

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Battery-conscious two-stage local wake-word detector for "Hey SD" and "SD".
 * Stage 1: Ultra-low-power AudioRecord energy VAD (keeps CPU wakeups minimal).
 * Stage 2: Triggered only when voice energy exceeds threshold, runs on-device
 * SpeechRecognizer to verify "Hey SD" / "SD" before handing off microphone exclusively
 * to AudioStreamManager for the Gemini Live session.
 */
class WakeWordDetector(
    private val context: Context,
    private val onWakeWordDetected: (matchedPhrase: String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isRunning = AtomicBoolean(false)
    private val isRecognizingPhrase = AtomicBoolean(false)

    private var vadJob: Job? = null
    private var vadRecord: AudioRecord? = null
    private var speechRecognizer: SpeechRecognizer? = null

    fun start() {
        if (!isRunning.compareAndSet(false, true)) return
        startEnergyVadLoop()
    }

    fun stop() {
        if (!isRunning.compareAndSet(true, false)) return
        vadJob?.cancel()
        vadJob = null
        releaseVadRecord()
        releaseSpeechRecognizer()
    }

    @SuppressLint("MissingPermission")
    private fun startEnergyVadLoop() {
        vadJob?.cancel()
        vadJob = scope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                16_000,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) return@launch

            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    16_000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            } catch (_: Exception) {
                return@launch
            }
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@launch
            }

            vadRecord = recorder
            recorder.startRecording()

            val buf = ShortArray(1600) // 100ms window
            while (isActive && isRunning.get()) {
                if (isRecognizingPhrase.get()) {
                    delay(120)
                    continue
                }
                val read = recorder.read(buf, 0, buf.size)
                if (read > 0) {
                    val rms = computeRms(buf, read)
                    if (rms > VAD_ENERGY_THRESHOLD) {
                        // Release AudioRecord briefly so SpeechRecognizer can access mic cleanly
                        releaseVadRecord()
                        triggerLocalPhraseCheck()
                        return@launch
                    }
                }
                delay(40) // Duty-cycled read to preserve battery
            }
            releaseVadRecord()
        }
    }

    private fun triggerLocalPhraseCheck() {
        if (!isRunning.get() || !isRecognizingPhrase.compareAndSet(false, true)) return
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                isRecognizingPhrase.set(false)
                if (isRunning.get()) startEnergyVadLoop()
                return@post
            }

            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onPartialResults(partialResults: Bundle?) {
                    checkMatches(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
                }

                override fun onResults(results: Bundle?) {
                    val matched = checkMatches(
                        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    )
                    finishCheck(resumeVad = !matched)
                }

                override fun onError(error: Int) {
                    finishCheck(resumeVad = true)
                }
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            }
            runCatching { recognizer.startListening(intent) }.onFailure {
                finishCheck(resumeVad = true)
            }
        }
    }

    private fun checkMatches(candidates: List<String>?): Boolean {
        if (candidates.isNullOrEmpty()) return false
        for (raw in candidates) {
            val normalized = raw.lowercase().trim()
            val matched = WAKE_PATTERNS.any { pattern ->
                normalized == pattern ||
                    normalized.startsWith("$pattern ") ||
                    normalized.contains(" $pattern")
            }
            if (matched) {
                stop()
                onWakeWordDetected(raw)
                return true
            }
        }
        return false
    }

    private fun finishCheck(resumeVad: Boolean) {
        releaseSpeechRecognizer()
        isRecognizingPhrase.set(false)
        if (resumeVad && isRunning.get()) {
            scope.launch {
                delay(350)
                if (isRunning.get()) startEnergyVadLoop()
            }
        }
    }

    private fun releaseVadRecord() {
        vadRecord?.let { rec ->
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop()
                rec.release()
            }
        }
        vadRecord = null
    }

    private fun releaseSpeechRecognizer() {
        mainHandler.post {
            speechRecognizer?.let { rec ->
                runCatching {
                    rec.stopListening()
                    rec.cancel()
                    rec.destroy()
                }
            }
            speechRecognizer = null
        }
    }

    private fun computeRms(samples: ShortArray, count: Int): Float {
        var sum = 0.0
        for (i in 0 until count) {
            val norm = samples[i] / 32768.0
            sum += norm * norm
        }
        return sqrt(sum / count).toFloat()
    }

    companion object {
        private const val VAD_ENERGY_THRESHOLD = 0.055f
        private val WAKE_PATTERNS = listOf(
            "hey sd",
            "hey s d",
            "hay sd",
            "sd",
            "s d",
            "hey esdee",
            "sd assistant"
        )
    }
}
