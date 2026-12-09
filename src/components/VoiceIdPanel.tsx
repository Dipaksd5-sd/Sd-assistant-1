import { useState } from "react";
import {
  AlertTriangle,
  CheckCircle2,
  Lock,
  Mic,
  Plus,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
  Trash2,
  Unlock,
} from "lucide-react";
import {
  analyzeVoiceQuality,
  extractLocalBrowserAcousticVector,
  recordLocalVoiceSample16k,
} from "../audio/voiceQualityAnalyzer";
import {
  ANTI_SPOOFING_DISCLAIMER,
  buildCalibratedProfile,
  DIPAK_ENROLLMENT_PROMPTS,
  LocalOwnerVoiceProfile,
  MAX_ENROLLMENT_SAMPLES,
  MIN_ENROLLMENT_SAMPLES,
  OWNER_DISPLAY_NAME,
  SpeakerVerificationOutcome,
  VERIFIED_ANDROID_ONNX_MODEL,
  verifyBrowserVoiceSample,
} from "../services/speakerProfileStore";
import { PrivacyAccessState } from "../services/privacyAccessController";

interface VoiceIdPanelProps {
  profile: LocalOwnerVoiceProfile | null;
  verification: SpeakerVerificationOutcome;
  privacyAccessState: PrivacyAccessState;
  fallbackUnlocked: boolean;
  onSaveProfile: (profile: LocalOwnerVoiceProfile) => void;
  onDeleteProfile: () => void;
  onVerificationResult: (result: SpeakerVerificationOutcome) => void;
  onUpdateThreshold: (threshold: number) => void;
  onToggleFallbackUnlock: (unlocked: boolean) => void;
}

export function VoiceIdPanel({
  profile,
  verification,
  privacyAccessState,
  fallbackUnlocked,
  onSaveProfile,
  onDeleteProfile,
  onVerificationResult,
  onUpdateThreshold,
  onToggleFallbackUnlock,
}: VoiceIdPanelProps) {
  const [enrolling, setEnrolling] = useState(false);
  const [stagedVectors, setStagedVectors] = useState<number[][]>([]);
  const [saveRawOptIn, setSaveRawOptIn] = useState(
    profile?.saveRawSamplesOptIn ?? false
  );
  const [isRecording, setIsRecording] = useState(false);
  const [micLevel, setMicLevel] = useState(0);
  const [feedback, setFeedback] = useState<string | null>(null);

  const handleRecordEnrollmentSample = async () => {
    setFeedback(null);
    setIsRecording(true);
    try {
      const pcm = await recordLocalVoiceSample16k(3000, setMicLevel);
      const quality = analyzeVoiceQuality(pcm);
      if (!quality.isAcceptable) {
        setFeedback(quality.message);
        return;
      }
      const vec = extractLocalBrowserAcousticVector(pcm);
      const next = [...stagedVectors, vec];
      setStagedVectors(next);
      if (next.length >= MIN_ENROLLMENT_SAMPLES) {
        setFeedback(
          `Sample ${next.length} accepted (${quality.activeSpeechMs}ms speech). Ready to save ${OWNER_DISPLAY_NAME}'s profile or add up to ${MAX_ENROLLMENT_SAMPLES}.`
        );
      } else {
        setFeedback(
          `Sample ${next.length} of ${MIN_ENROLLMENT_SAMPLES} accepted (${quality.activeSpeechMs}ms speech, SNR ${quality.snrDb.toFixed(1)} dB).`
        );
      }
    } catch (err) {
      setFeedback(
        err instanceof Error
          ? err.message
          : "Microphone permission denied or unavailable."
      );
    } finally {
      setIsRecording(false);
      setMicLevel(0);
    }
  };

  const handleFinalizeEnrollment = () => {
    if (stagedVectors.length < MIN_ENROLLMENT_SAMPLES) return;
    const newProfile = buildCalibratedProfile(stagedVectors, saveRawOptIn);
    onSaveProfile(newProfile);
    onVerificationResult({
      status: "VERIFIED_OWNER",
      ownerName: OWNER_DISPLAY_NAME,
      similarityScore: newProfile.intraOwnerMean,
      threshold: newProfile.configuredThreshold,
      qualityReport: null,
      message: `${OWNER_DISPLAY_NAME}'s voice profile enrolled (${newProfile.sampleVectors.length} samples, calibrated threshold ${newProfile.configuredThreshold.toFixed(2)}).`,
      checkedAt: Date.now(),
    });
    setStagedVectors([]);
    setEnrolling(false);
    setFeedback(
      `Enrolled ${OWNER_DISPLAY_NAME} locally (calibrated threshold ${newProfile.recommendedThreshold.toFixed(2)}).`
    );
  };

  const handleAddSampleToExisting = async () => {
    if (!profile) return;
    setFeedback(null);
    setIsRecording(true);
    try {
      const pcm = await recordLocalVoiceSample16k(3000, setMicLevel);
      const quality = analyzeVoiceQuality(pcm);
      if (!quality.isAcceptable) {
        setFeedback(quality.message);
        return;
      }
      const vec = extractLocalBrowserAcousticVector(pcm);
      const merged = [
        ...profile.sampleVectors.slice(-(MAX_ENROLLMENT_SAMPLES - 1)),
        vec,
      ];
      const updated = buildCalibratedProfile(
        merged,
        profile.saveRawSamplesOptIn,
        profile.configuredThreshold,
        profile.enrolledAt
      );
      onSaveProfile(updated);
      setFeedback(
        `Added new sample for ${OWNER_DISPLAY_NAME} (${updated.sampleVectors.length} total samples).`
      );
    } catch (err) {
      setFeedback(
        err instanceof Error ? err.message : "Microphone access failed."
      );
    } finally {
      setIsRecording(false);
      setMicLevel(0);
    }
  };

  const handleTestVoice = async () => {
    setFeedback(null);
    setIsRecording(true);
    try {
      const pcm = await recordLocalVoiceSample16k(2800, setMicLevel);
      const res = verifyBrowserVoiceSample(profile, pcm);
      onVerificationResult(res);
      setFeedback(res.message);
    } catch (err) {
      setFeedback(
        err instanceof Error ? err.message : "Microphone permission denied."
      );
    } finally {
      setIsRecording(false);
      setMicLevel(0);
    }
  };

  const statusTone =
    verification.status === "VERIFIED_OWNER" || fallbackUnlocked
      ? "border-[#b7e4c7] bg-[#edfbf2] text-[#146c43]"
      : verification.status === "UNKNOWN_SPEAKER"
        ? "border-[#f5c2c7] bg-[#fff1f2] text-[#b42334]"
        : "border-[#d6e2f5] bg-white text-[#33445c]";

  const currentPrompt =
    DIPAK_ENROLLMENT_PROMPTS[
      stagedVectors.length % DIPAK_ENROLLMENT_PROMPTS.length
    ];

  return (
    <div className="space-y-3">
      {/* Live Microphone Recording Banner */}
      {isRecording && (
        <div className="flex items-center justify-between rounded-2xl border border-[#f0566a] bg-[#fff0f2] px-3 py-2 text-[#c81e3a]">
          <span className="flex items-center gap-2 text-[11px] font-semibold">
            <Mic className="h-3.5 w-3.5 animate-pulse" />
            Mic Recording Locally (3s)… Speak naturally
          </span>
          <span className="text-[10px] font-semibold">
            {Math.round(micLevel * 100)}%
          </span>
        </div>
      )}

      {/* Current Verification Status Card */}
      <div className={`rounded-2xl border p-3 ${statusTone}`}>
        <div className="flex items-center justify-between gap-2">
          <div className="flex items-center gap-1.5">
            {verification.status === "VERIFIED_OWNER" || fallbackUnlocked ? (
              <ShieldCheck className="h-4 w-4 shrink-0" />
            ) : (
              <ShieldAlert className="h-4 w-4 shrink-0" />
            )}
            <span className="text-[11px] font-semibold uppercase">
              {fallbackUnlocked
                ? `Fallback Auth Unlocked (${OWNER_DISPLAY_NAME})`
                : verification.status.replace("_", " ")}
            </span>
          </div>
          {verification.similarityScore !== null && (
            <span className="text-[10px] font-semibold">
              Score {verification.similarityScore.toFixed(2)} /{" "}
              {verification.threshold.toFixed(2)}
            </span>
          )}
        </div>
        <p className="mt-1 text-[11px] leading-snug opacity-90">
          {verification.message}
        </p>
        <div className="mt-2 flex flex-wrap items-center justify-between gap-1 border-t border-current/15 pt-1.5 text-[10px]">
          <span>
            Privacy State:{" "}
            <strong className="font-semibold">{privacyAccessState}</strong>
          </span>
          <span>Normal chat: Open • Private info: Dipak only</span>
        </div>
      </div>

      {/* Feedback Banner */}
      {feedback && (
        <p className="rounded-xl border border-[#d6e2f5] bg-[#eef5ff] px-3 py-2 text-[11px] leading-snug text-[#164a96]">
          {feedback}
        </p>
      )}

      {/* Enrollment Wizard OR Enrolled Management */}
      {enrolling || !profile ? (
        <div className="space-y-2.5 rounded-2xl border border-[#dde5f2] bg-white p-3">
          <div className="flex items-center justify-between">
            <p className="text-[12px] font-semibold text-[#17212e]">
              Enroll Owner: {OWNER_DISPLAY_NAME}
            </p>
            <span className="text-[10px] font-semibold text-[#1d6fdc]">
              {stagedVectors.length} / {MIN_ENROLLMENT_SAMPLES}–
              {MAX_ENROLLMENT_SAMPLES} samples
            </span>
          </div>

          <div className="rounded-xl bg-[#f4f7fc] p-2.5">
            <p className="text-[10px] font-semibold uppercase text-[#5e718c]">
              Read naturally (Sample {stagedVectors.length + 1})
            </p>
            <p className="mt-1 text-[11.5px] leading-snug font-medium text-[#17212e]">
              &ldquo;{currentPrompt}&rdquo;
            </p>
          </div>

          {/* Privacy opt-in checkbox (OFF by default) */}
          <label className="flex cursor-pointer items-start gap-2 text-[10.5px] text-[#4f607a]">
            <input
              type="checkbox"
              checked={saveRawOptIn}
              onChange={(e) => setSaveRawOptIn(e.target.checked)}
              className="mt-0.5 rounded"
            />
            <span>
              Allow optional local raw recording storage on Android (OFF by
              default; audio is never uploaded to Gemini or any cloud).
            </span>
          </label>

          <div className="flex gap-1.5">
            <button
              type="button"
              disabled={
                isRecording || stagedVectors.length >= MAX_ENROLLMENT_SAMPLES
              }
              onClick={() => void handleRecordEnrollmentSample()}
              className="flex flex-1 cursor-pointer items-center justify-center gap-1.5 rounded-xl bg-[#1d6fdc] py-2 text-[11px] font-semibold text-white transition hover:bg-[#175ec0] disabled:opacity-45"
            >
              <Mic className="h-3.5 w-3.5" />
              {isRecording ? "Recording…" : "Record Sample"}
            </button>
            {stagedVectors.length >= MIN_ENROLLMENT_SAMPLES && (
              <button
                type="button"
                disabled={isRecording}
                onClick={handleFinalizeEnrollment}
                className="flex cursor-pointer items-center justify-center gap-1 rounded-xl bg-[#15803d] px-3 py-2 text-[11px] font-semibold text-white transition hover:bg-[#166534]"
              >
                <CheckCircle2 className="h-3.5 w-3.5" />
                Save
              </button>
            )}
          </div>

          {profile && enrolling && (
            <button
              type="button"
              onClick={() => {
                setEnrolling(false);
                setStagedVectors([]);
              }}
              className="w-full cursor-pointer text-center text-[10.5px] font-medium text-[#5e718c]"
            >
              Cancel re-enrollment
            </button>
          )}
        </div>
      ) : (
        <div className="space-y-2.5 rounded-2xl border border-[#dde5f2] bg-white p-3">
          <div className="flex items-center justify-between">
            <div>
              <p className="text-[12px] font-semibold text-[#17212e]">
                Enrolled Owner: {profile.ownerName}
              </p>
              <p className="text-[10px] text-[#5e718c]">
                {profile.sampleVectors.length} voice samples • Local-only
                profile
              </p>
            </div>
            <button
              type="button"
              onClick={() => onToggleFallbackUnlock(!fallbackUnlocked)}
              className={`flex cursor-pointer items-center gap-1 rounded-lg px-2 py-1 text-[10px] font-semibold ${
                fallbackUnlocked
                  ? "bg-[#edfbf2] text-[#146c43]"
                  : "bg-[#eef2f8] text-[#4d5575]"
              }`}
            >
              {fallbackUnlocked ? (
                <>
                  <Unlock className="h-3 w-3" />
                  Unlocked
                </>
              ) : (
                <>
                  <Lock className="h-3 w-3" />
                  Fallback Auth
                </>
              )}
            </button>
          </div>

          {/* Action Buttons: Test / Add Sample / Re-enroll / Delete */}
          <div className="grid grid-cols-2 gap-1.5">
            <button
              type="button"
              disabled={isRecording}
              onClick={() => void handleTestVoice()}
              className="flex cursor-pointer items-center justify-center gap-1.5 rounded-xl bg-[#1d6fdc] py-2 text-[11px] font-semibold text-white transition hover:bg-[#175ec0] disabled:opacity-45"
            >
              <Mic className="h-3.5 w-3.5" />
              Test Voice
            </button>
            <button
              type="button"
              disabled={isRecording}
              onClick={() => void handleAddSampleToExisting()}
              className="flex cursor-pointer items-center justify-center gap-1 rounded-xl border border-[#d6e2f5] bg-[#f4f7fc] py-2 text-[11px] font-semibold text-[#1d6fdc] transition hover:bg-[#e7f1ff] disabled:opacity-45"
            >
              <Plus className="h-3.5 w-3.5" />
              Add Sample
            </button>
            <button
              type="button"
              disabled={isRecording}
              onClick={() => {
                setStagedVectors([]);
                setEnrolling(true);
              }}
              className="flex cursor-pointer items-center justify-center gap-1 rounded-xl border border-[#dde5f2] bg-white py-2 text-[11px] font-medium text-[#33445c] transition hover:bg-[#f4f7fc]"
            >
              <RefreshCw className="h-3.5 w-3.5" />
              Re-enroll
            </button>
            <button
              type="button"
              disabled={isRecording}
              onClick={() => {
                onDeleteProfile();
                setFeedback("Owner voice profile deleted from device storage.");
              }}
              className="flex cursor-pointer items-center justify-center gap-1 rounded-xl border border-[#f5c2c7] bg-[#fff5f6] py-2 text-[11px] font-medium text-[#c81e3a] transition hover:bg-[#ffe4e7]"
            >
              <Trash2 className="h-3.5 w-3.5" />
              Delete Profile
            </button>
          </div>

          {/* Configurable Calibrated Threshold */}
          <div className="rounded-xl bg-[#f7f9fd] p-2.5">
            <div className="flex items-center justify-between text-[10.5px]">
              <span className="font-semibold text-[#33445c]">
                Verification Threshold
              </span>
              <span className="font-semibold text-[#1d6fdc]">
                {profile.configuredThreshold.toFixed(2)} (cal:{" "}
                {profile.recommendedThreshold.toFixed(2)})
              </span>
            </div>
            <input
              type="range"
              min={0.45}
              max={0.95}
              step={0.01}
              value={profile.configuredThreshold}
              onChange={(e) => onUpdateThreshold(Number(e.target.value))}
              aria-label="Speaker verification threshold"
              className="mt-1.5 w-full accent-[#1d6fdc]"
            />
            <div className="flex justify-between text-[9.5px] text-[#6d7f99]">
              <span>More tolerant (0.45)</span>
              <span>Stricter (0.95)</span>
            </div>
          </div>
        </div>
      )}

      {/* Honest Runtime + Verified Android ONNX Model Card */}
      <div className="space-y-1.5 rounded-2xl border border-[#dde5f2] bg-white p-3 text-[10.5px] text-[#4f607a]">
        <p className="font-semibold text-[#17212e]">
          Android ONNX Runtime Mobile Model
        </p>
        <p className="leading-snug">
          <span className="font-medium text-[#17212e]">Model:</span>{" "}
          {VERIFIED_ANDROID_ONNX_MODEL.modelName}
        </p>
        <p className="leading-snug">
          <span className="font-medium text-[#17212e]">License &amp; Size:</span>{" "}
          {VERIFIED_ANDROID_ONNX_MODEL.license} •{" "}
          {VERIFIED_ANDROID_ONNX_MODEL.sizeLabel}
        </p>
        <p className="leading-snug text-[#5e718c]">
          Browser preview runs local 16 kHz spectral acoustic profiling. The
          Native Android APK runs ONNX Runtime Mobile (512-dim CAM++ embeddings
          encrypted in Android Keystore + BiometricPrompt fallback).
        </p>
      </div>

      {/* Explicit Anti-Spoofing / Replay Risk Warning */}
      <div className="flex items-start gap-2 rounded-2xl border border-[#fde68a] bg-[#fffbeb] p-2.5 text-[10.5px] leading-snug text-[#92400e]">
        <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
        <span>{ANTI_SPOOFING_DISCLAIMER}</span>
      </div>
    </div>
  );
}
