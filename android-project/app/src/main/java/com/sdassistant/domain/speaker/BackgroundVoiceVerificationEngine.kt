package com.sdassistant.domain.speaker

import com.sdassistant.domain.privacy.PrivacyAccessController
import com.sdassistant.domain.privacy.PrivacyAccessState
import com.sdassistant.speaker.ReplayCheckResult
import com.sdassistant.speaker.ReplayProtectionAnalyzer
import com.sdassistant.speaker.SpeakerVerificationStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Automatic background Voice ID engine that runs silently alongside live microphone audio.
 *
 * Key properties:
 * - Zero manual Voice ID screen needed: verifies automatically whenever voice input is received.
 * - Battery & CPU efficient: skips inference during silence and uses speech-gated 2.0s windows.
 * - Dynamic speaker-change re-evaluation: detects turn pauses (>= 600ms silence) and periodic
 *   rechecks (~3.5s during continuous speech) so:
 *     * If an unknown person starts a call, normal chat works while private info stays locked.
 *     * If Dipak joins later, verification succeeds automatically and unlocks Dipak-only access.
 *     * If another person starts speaking during Dipak's call, identity is re-evaluated and
 *       private access is immediately locked.
 * - Deletes temporary PCM audio from memory immediately after inference (zero-fills buffer).
 * - Runs simple replay-protection heuristics and updates [PrivacyAccessController] silently
 *   without interrupting the ongoing conversation.
 */
class BackgroundVoiceVerificationEngine(
    private val speakerVerificationManager: SpeakerVerificationManager,
    private val privacyAccessController: PrivacyAccessController,
    private val replayProtectionAnalyzer: ReplayProtectionAnalyzer = ReplayProtectionAnalyzer(),
    private val inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val scope = CoroutineScope(SupervisorJob() + inferenceDispatcher)
    private val bufferLock = Any()
    private val windowBuffer = ShortArray(WINDOW_SAMPLES)
    private val preRollBuffer = ShortArray(PRE_ROLL_SAMPLES)
    private var preRollLength = 0
    private var windowOffset = 0
    private var silenceChunksSinceSpeech = 0
    private var hadSpeechInWindow = false
    private var lastInferenceMs = 0L
    private var consecutiveUncertainCount = 0
    private val isEvaluating = AtomicBoolean(false)

    private val _lastReplayCheck = MutableStateFlow(ReplayCheckResult(suspectedReplay = false))
    val lastReplayCheck: StateFlow<ReplayCheckResult> = _lastReplayCheck.asStateFlow()

    /**
     * Initializes session privacy state cleanly when a voice conversation starts.
     * Never assumes an unverified speaker is Dipak.
     */
    fun onConversationStarted() {
        resetBuffers()
        replayProtectionAnalyzer.resetSessionHistory()
        consecutiveUncertainCount = 0
        _lastReplayCheck.value = ReplayCheckResult(suspectedReplay = false)

        if (!speakerVerificationManager.isOwnerEnrolled() || !speakerVerificationManager.isModelAvailable()) {
            privacyAccessController.markVerificationUnavailable()
        } else {
            speakerVerificationManager.resetSessionVerification()
            privacyAccessController.lockPrivateAccessTemporarily(PrivacyAccessState.INSUFFICIENT_AUDIO)
        }
    }

    /**
     * Releases and wipes all temporary audio buffers when a voice conversation ends.
     */
    fun onConversationStopped() {
        resetBuffers()
        replayProtectionAnalyzer.resetSessionHistory()
        consecutiveUncertainCount = 0
    }

    /**
     * Feeds a 16 kHz PCM16 audio chunk from the live microphone pipeline.
     * Non-blocking on the audio capture thread; launches background inference only when
     * sufficient speech audio has accumulated or a new speaker turn begins.
     */
    fun onAudioChunk(pcm16Chunk: ShortArray) {
        if (pcm16Chunk.isEmpty()) return
        if (!speakerVerificationManager.isOwnerEnrolled() || !speakerVerificationManager.isModelAvailable()) {
            privacyAccessController.markVerificationUnavailable()
            return
        }

        val rms = computeRms(pcm16Chunk)
        val isSpeechChunk = rms >= SPEECH_START_RMS
        var windowToVerify: ShortArray? = null
        var isTurnBoundary = false

        synchronized(bufferLock) {
            if (isSpeechChunk) {
                if (!hadSpeechInWindow && preRollLength > 0) {
                    appendToWindow(preRollBuffer.copyOf(preRollLength))
                    preRollBuffer.fill(0)
                    preRollLength = 0
                }
                silenceChunksSinceSpeech = 0
                hadSpeechInWindow = true
                appendToWindow(pcm16Chunk)
            } else {
                if (hadSpeechInWindow) {
                    silenceChunksSinceSpeech++
                    // Include brief natural pauses inside an utterance, but on >=600ms pause
                    // treat the utterance as complete and re-evaluate speaker on next turn!
                    if (silenceChunksSinceSpeech <= MAX_PAUSE_CHUNKS) {
                        appendToWindow(pcm16Chunk)
                    } else {
                        if (windowOffset >= MIN_TURN_END_SAMPLES) {
                            windowToVerify = windowBuffer.copyOf(windowOffset)
                            isTurnBoundary = true
                        } else if (windowOffset > 0) {
                            // Short/unclear utterance: keep normal chat working, lock private if uncertain
                            consecutiveUncertainCount++
                            if (consecutiveUncertainCount >= 2 &&
                                privacyAccessController.accessState.value == PrivacyAccessState.VERIFIED_OWNER
                            ) {
                                privacyAccessController.lockPrivateAccessTemporarily(
                                    PrivacyAccessState.INSUFFICIENT_AUDIO
                                )
                            }
                        }
                        clearWindowLocked()
                    }
                } else {
                    updatePreRollLocked(pcm16Chunk)
                }
            }

            // Full 2.0s speech window ready -> trigger immediate verification / speaker-change recheck
            if (windowToVerify == null && windowOffset >= WINDOW_SAMPLES) {
                windowToVerify = windowBuffer.copyOf(WINDOW_SAMPLES)
                clearWindowLocked()
            }
        }

        val ready = windowToVerify ?: return
        val now = clockMs()
        val currentState = privacyAccessController.accessState.value
        val minIntervalMs = if (!isTurnBoundary && currentState == PrivacyAccessState.VERIFIED_OWNER) {
            RECHECK_INTERVAL_VERIFIED_MS
        } else {
            RECHECK_INTERVAL_UNVERIFIED_MS
        }

        if (now - lastInferenceMs < minIntervalMs) {
            ready.fill(0) // wipe temporary audio immediately
            return
        }

        if (isEvaluating.compareAndSet(false, true)) {
            lastInferenceMs = now
            scope.launch {
                try {
                    evaluateWindowSuspend(ready)
                } finally {
                    // Delete temporary audio from memory immediately after processing
                    ready.fill(0)
                    isEvaluating.set(false)
                }
            }
        } else {
            ready.fill(0)
        }
    }

    /**
     * Direct suspend evaluation entry point (also used by deterministic JVM unit tests).
     */
    suspend fun evaluateWindowSuspend(pcm16Window: ShortArray): PrivacyAccessState {
        return try {
            val profile = speakerVerificationManager.profile.value
            if (profile == null || !speakerVerificationManager.isModelAvailable()) {
                privacyAccessController.markVerificationUnavailable()
                return PrivacyAccessState.VERIFICATION_UNAVAILABLE
            }

            val verification = speakerVerificationManager.verifySpeaker(pcm16Window)
            if (verification.status == SpeakerVerificationStatus.INSUFFICIENT_AUDIO) {
                consecutiveUncertainCount++
                // If already verified and audio is merely brief/unclear, temporarily lock private access
                // while keeping normal conversation fully available.
                privacyAccessController.updateFromVerification(verification, replaySuspected = false)
                return privacyAccessController.accessState.value
            }

            if (verification.status == SpeakerVerificationStatus.VERIFIED_OWNER) {
                // Run lightweight acoustic replay protection heuristic on verified clips
                val latestEmbedding = speakerVerificationManager.lastExtractedEmbeddingForReplayCheck()
                val replayCheck = if (latestEmbedding != null) {
                    replayProtectionAnalyzer.inspect(
                        pcm16 = pcm16Window,
                        embedding = latestEmbedding,
                        enrolledSampleEmbeddings = profile.sampleEmbeddings.map { it.toFloatArray() }
                    )
                } else {
                    ReplayCheckResult(suspectedReplay = false)
                }
                _lastReplayCheck.value = replayCheck
                consecutiveUncertainCount = 0
                return privacyAccessController.updateFromVerification(
                    result = verification,
                    replaySuspected = replayCheck.suspectedReplay
                )
            }

            // UNKNOWN_SPEAKER or MODEL_NOT_INSTALLED -> immediately protect Dipak's private data
            consecutiveUncertainCount = 0
            privacyAccessController.updateFromVerification(verification, replaySuspected = false)
        } finally {
            // Ensure temporary window audio is wiped immediately after processing
            pcm16Window.fill(0)
        }
    }

    private fun appendToWindow(chunk: ShortArray) {
        val remaining = WINDOW_SAMPLES - windowOffset
        if (remaining <= 0) return
        val toCopy = minOf(chunk.size, remaining)
        chunk.copyInto(windowBuffer, destinationOffset = windowOffset, startIndex = 0, endIndex = toCopy)
        windowOffset += toCopy
    }

    private fun updatePreRollLocked(chunk: ShortArray) {
        if (chunk.size >= PRE_ROLL_SAMPLES) {
            chunk.copyInto(
                destination = preRollBuffer,
                destinationOffset = 0,
                startIndex = chunk.size - PRE_ROLL_SAMPLES,
                endIndex = chunk.size
            )
            preRollLength = PRE_ROLL_SAMPLES
            return
        }
        val overflow = preRollLength + chunk.size - PRE_ROLL_SAMPLES
        if (overflow > 0) {
            preRollBuffer.copyInto(
                destination = preRollBuffer,
                destinationOffset = 0,
                startIndex = overflow,
                endIndex = preRollLength
            )
            preRollLength -= overflow
        }
        chunk.copyInto(preRollBuffer, destinationOffset = preRollLength)
        preRollLength += chunk.size
    }

    private fun clearWindowLocked() {
        windowBuffer.fill(0)
        windowOffset = 0
        silenceChunksSinceSpeech = 0
        hadSpeechInWindow = false
    }

    private fun resetBuffers() {
        synchronized(bufferLock) {
            clearWindowLocked()
            preRollBuffer.fill(0)
            preRollLength = 0
        }
        lastInferenceMs = 0L
    }

    private fun computeRms(pcm16: ShortArray): Float {
        var sumSq = 0.0
        for (s in pcm16) {
            val norm = s / 32768.0
            sumSq += norm * norm
        }
        return sqrt(sumSq / pcm16.size).toFloat()
    }

    companion object {
        private const val WINDOW_SAMPLES = 32_000        // 2.0s @ 16kHz
        private const val PRE_ROLL_SAMPLES = 3_200       // 200ms ambient pre-roll
        private const val MIN_TURN_END_SAMPLES = 24_000  // 1.5s minimum utterance on pause
        private const val SPEECH_START_RMS = 0.018f
        private const val MAX_PAUSE_CHUNKS = 6           // ~600ms silence triggers speaker turn boundary
        private const val RECHECK_INTERVAL_VERIFIED_MS = 3_500L
        private const val RECHECK_INTERVAL_UNVERIFIED_MS = 1_600L
    }
}
