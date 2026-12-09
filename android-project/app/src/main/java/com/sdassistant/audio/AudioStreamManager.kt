package com.sdassistant.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Thread-safe bidirectional PCM16 audio engine for Gemini Live API:
 * - Captures 16 kHz Mono PCM16 microphone audio with hardware AEC/NS when available
 * - Plays back 24 kHz Mono PCM16 Gemini Live output smoothly via buffered AudioTrack
 * - Supports instant mute/unmute, speech-barge-in interruption, and clean resource release
 */
class AudioStreamManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    private var captureJob: Job? = null
    private var playbackJob: Job? = null
    private var playbackChannel = Channel<ByteArray>(capacity = 64)

    private val isMutedFlag = AtomicBoolean(false)
    private val isCapturingFlag = AtomicBoolean(false)
    private val isAssistantSpeakingFlag = AtomicBoolean(false)

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _inputAmplitude = MutableStateFlow(0f)
    val inputAmplitude: StateFlow<Float> = _inputAmplitude.asStateFlow()

    private val _outputAmplitude = MutableStateFlow(0f)
    val outputAmplitude: StateFlow<Float> = _outputAmplitude.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @SuppressLint("MissingPermission")
    fun start(
        onPcm16ChunkEncoded: (base64Pcm: String) -> Unit,
        onUserSpeechInterrupted: () -> Unit,
        onLocalPcm16Shorts: ((ShortArray) -> Unit)? = null
    ): Boolean {
        stop()
        _lastError.value = null

        val minCaptureBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minCaptureBuf == AudioRecord.ERROR || minCaptureBuf == AudioRecord.ERROR_BAD_VALUE) {
            _lastError.value = "AudioRecord unsupported for 16kHz PCM16 on this device."
            return false
        }

        val captureBufferSize = maxOf(minCaptureBuf * 2, CHUNK_BYTES * 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                captureBufferSize
            )
        } catch (e: Exception) {
            _lastError.value = "Microphone initialization failed: ${e.message}"
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            _lastError.value = "Microphone failed to initialize."
            return false
        }

        attachHardwareAudioEffects(recorder.audioSessionId)
        audioRecord = recorder

        val track = createPlaybackTrack() ?: run {
            stop()
            return false
        }
        audioTrack = track
        playbackChannel = Channel(capacity = 64)

        recorder.startRecording()
        track.play()
        isCapturingFlag.set(true)

        captureJob = scope.launch {
            val buffer = ByteArray(CHUNK_BYTES)
            var consecutiveSpeechFrames = 0
            while (isActive && isCapturingFlag.get()) {
                val read = try {
                    recorder.read(buffer, 0, buffer.size)
                } catch (e: Exception) {
                    _lastError.value = "Mic capture error: ${e.message}"
                    break
                }
                if (read > 0) {
                    if (isMutedFlag.get()) {
                        _inputAmplitude.value = 0f
                        continue
                    }
                    val rms = computeRmsNormalized(buffer, read)
                    _inputAmplitude.value = rms

                    // Local barge-in detection: immediately halt assistant playback when user speaks loudly
                    if (isAssistantSpeakingFlag.get() && rms > BARGE_IN_THRESHOLD) {
                        consecutiveSpeechFrames++
                        if (consecutiveSpeechFrames >= 3) {
                            interruptPlayback()
                            onUserSpeechInterrupted()
                            consecutiveSpeechFrames = 0
                        }
                    } else {
                        consecutiveSpeechFrames = 0
                    }

                    val chunk = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                    val b64 = Base64.encodeToString(chunk, Base64.NO_WRAP)
                    onPcm16ChunkEncoded(b64)

                    if (onLocalPcm16Shorts != null && read >= 2) {
                        val sampleCount = read / 2
                        val shorts = ShortArray(sampleCount)
                        var idx = 0
                        while (idx < sampleCount) {
                            val lo = chunk[idx * 2].toInt() and 0xFF
                            val hi = chunk[idx * 2 + 1].toInt()
                            shorts[idx] = ((hi shl 8) or lo).toShort()
                            idx++
                        }
                        onLocalPcm16Shorts(shorts)
                    }
                }
            }
        }

        playbackJob = scope.launch {
            for (pcmBytes in playbackChannel) {
                if (!isActive) break
                val currentTrack = audioTrack ?: continue
                try {
                    isAssistantSpeakingFlag.set(true)
                    _outputAmplitude.value = computeRmsNormalized(pcmBytes, pcmBytes.size)
                    currentTrack.write(pcmBytes, 0, pcmBytes.size, AudioTrack.WRITE_BLOCKING)
                } catch (e: Exception) {
                    _lastError.value = "Audio playback error: ${e.message}"
                } finally {
                    if (playbackChannel.isEmpty) {
                        isAssistantSpeakingFlag.set(false)
                        _outputAmplitude.value = 0f
                    }
                }
            }
        }

        return true
    }

    fun enqueuePlaybackBase64(base64Pcm24k: String) {
        val bytes = try {
            Base64.decode(base64Pcm24k, Base64.DEFAULT)
        } catch (_: Exception) {
            return
        }
        if (bytes.isNotEmpty()) {
            playbackChannel.trySend(bytes)
        }
    }

    fun setMuted(muted: Boolean) {
        isMutedFlag.set(muted)
        _isMuted.value = muted
        if (muted) _inputAmplitude.value = 0f
    }

    fun toggleMute(): Boolean {
        val next = !isMutedFlag.get()
        setMuted(next)
        return next
    }

    /**
     * Immediately stops active audio output and flushes queued PCM chunks on interruption.
     */
    fun interruptPlayback() {
        while (playbackChannel.tryReceive().isSuccess) {
            // drain queued output
        }
        isAssistantSpeakingFlag.set(false)
        _outputAmplitude.value = 0f
        audioTrack?.let { track ->
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.play()
                }
            }
        }
    }

    fun stop() {
        isCapturingFlag.set(false)
        isAssistantSpeakingFlag.set(false)
        _inputAmplitude.value = 0f
        _outputAmplitude.value = 0f

        captureJob?.cancel()
        playbackJob?.cancel()
        captureJob = null
        playbackJob = null
        playbackChannel.close()

        runCatching { echoCanceler?.release() }
        runCatching { noiseSuppressor?.release() }
        echoCanceler = null
        noiseSuppressor = null

        audioRecord?.let { rec ->
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop()
                rec.release()
            }
        }
        audioRecord = null

        audioTrack?.let { track ->
            runCatching {
                track.pause()
                track.flush()
                track.stop()
                track.release()
            }
        }
        audioTrack = null
    }

    suspend fun stopAndJoin() {
        isCapturingFlag.set(false)
        captureJob?.cancelAndJoin()
        playbackJob?.cancelAndJoin()
        stop()
    }

    private fun createPlaybackTrack(): AudioTrack? {
        val minPlayBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minPlayBuf == AudioTrack.ERROR || minPlayBuf == AudioTrack.ERROR_BAD_VALUE) {
            _lastError.value = "AudioTrack unsupported for 24kHz PCM16 playback."
            return null
        }

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(OUTPUT_SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        return try {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minPlayBuf * 3)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            _lastError.value = "AudioTrack creation failed: ${e.message}"
            null
        }
    }

    private fun attachHardwareAudioEffects(sessionId: Int) {
        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
        }
    }

    private fun computeRmsNormalized(pcm16Le: ByteArray, length: Int): Float {
        var sumSquares = 0.0
        val samples = length / 2
        if (samples <= 0) return 0f
        var i = 0
        while (i + 1 < length) {
            val lo = pcm16Le[i].toInt() and 0xFF
            val hi = pcm16Le[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val normalized = sample / 32768.0
            sumSquares += normalized * normalized
            i += 2
        }
        return sqrt(sumSquares / samples).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val INPUT_SAMPLE_RATE = 16_000
        const val OUTPUT_SAMPLE_RATE = 24_000
        private const val CHUNK_BYTES = 3_200 // 100ms of 16kHz PCM16 mono
        private const val BARGE_IN_THRESHOLD = 0.14f
    }
}
