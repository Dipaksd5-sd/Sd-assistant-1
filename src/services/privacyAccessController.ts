import {
  analyzeVoiceQuality,
  cosineSimilarity,
  extractLocalBrowserAcousticVector,
} from "../audio/voiceQualityAnalyzer";
import {
  LocalOwnerVoiceProfile,
  SpeakerVerificationOutcome,
  verifyBrowserVoiceSample,
} from "./speakerProfileStore";

export type PrivacyAccessState =
  | "VERIFIED_OWNER"
  | "UNKNOWN_SPEAKER"
  | "INSUFFICIENT_AUDIO"
  | "VERIFICATION_UNAVAILABLE";

export type AccessRequestCategory =
  | "NORMAL_CONVERSATION"
  | "GREETING"
  | "GENERAL_QUESTION"
  | "GENERAL_SUPPORT"
  | "PUBLIC_UTILITY"
  | "PERSONAL_MEMORY"
  | "PRIVATE_HISTORY"
  | "PRIVATE_FILES"
  | "PRIVATE_SETTINGS_ACCOUNT"
  | "OWNER_ONLY_ACTION"
  | "HIGH_SENSITIVITY_ACTION";

export interface PrivacyAccessDecision {
  allowed: boolean;
  accessState: PrivacyAccessState;
  category: AccessRequestCategory;
  requiresDeviceAuth: boolean;
  politeRefusalMessage?: string;
}

export const OWNER_PRIVATE_REFUSAL_MESSAGE =
  "Sorry, I can't share Dipak's personal information without verifying the owner.";

export function mapVerificationToAccessState(
  verification: SpeakerVerificationOutcome,
  hasProfile: boolean,
  replaySuspected = false
): PrivacyAccessState {
  if (!hasProfile) return "VERIFICATION_UNAVAILABLE";
  if (replaySuspected) return "UNKNOWN_SPEAKER";
  switch (verification.status) {
    case "VERIFIED_OWNER":
      return "VERIFIED_OWNER";
    case "UNKNOWN_SPEAKER":
      return "UNKNOWN_SPEAKER";
    case "INSUFFICIENT_AUDIO":
      return "INSUFFICIENT_AUDIO";
    case "NOT_ENROLLED":
    default:
      return "VERIFICATION_UNAVAILABLE";
  }
}

export function classifyToolCategory(
  toolName: string,
  scopeArg?: string
): AccessRequestCategory {
  if (toolName === "getOwnerPrivateContext") {
    const s = (scopeArg ?? "").toLowerCase();
    if (s === "history") return "PRIVATE_HISTORY";
    if (s === "files") return "PRIVATE_FILES";
    return "PERSONAL_MEMORY";
  }
  switch (toolName) {
    case "callContact":
    case "sendWhatsAppMessage":
    case "sendGmail":
      return "HIGH_SENSITIVITY_ACTION";
    case "rememberFact":
    case "updateMemory":
    case "forgetFact":
      return "PERSONAL_MEMORY";
    case "openWorkspaceItem":
    case "shareWorkspaceItem":
    case "saveToWorkspace":
      return "PRIVATE_FILES";
    case "searchContact":
    case "openSettings":
    case "openWifiSettings":
    case "openBluetoothSettings":
      return "OWNER_ONLY_ACTION";
    case "getBatteryInfo":
    case "toggleFlashlight":
    case "setMediaVolume":
    case "setAlarm":
    case "openCamera":
    case "openApp":
    case "generateWorkspaceContent":
    case "generateImageAsset":
      return "PUBLIC_UTILITY";
    default:
      return "NORMAL_CONVERSATION";
  }
}

export function classifyUtteranceCategory(text: string): AccessRequestCategory {
  const lower = text.trim().toLowerCase();
  if (!lower) return "NORMAL_CONVERSATION";

  if (
    /\b(chat history|conversation history|previous chat|past chat|pichli baat|last conversation|what did (i|dipak) say|private history)\b/.test(
      lower
    )
  ) {
    return "PRIVATE_HISTORY";
  }

  if (
    /\b(my files|dipak'?s files|private file|my notes|dipak'?s notes|my document|saved document|meri file|mere notes|private workspace)\b/.test(
      lower
    )
  ) {
    return "PRIVATE_FILES";
  }

  if (
    /\b(my account|dipak'?s account|my password|my email|my phone number|private settings|api key|bank|upi|address)\b/.test(
      lower
    )
  ) {
    return "PRIVATE_SETTINGS_ACCOUNT";
  }

  if (
    /\b(dipak'?s (personal|memory|memories|info|information|preferences|details|project|goal|schedule|secret)|personal (info|information|memory|memories|details|data)|what do you know about (me|dipak)|mere baare mein|meri personal|remembered about dipak)\b/.test(
      lower
    )
  ) {
    return "PERSONAL_MEMORY";
  }

  if (
    /^(hi|hello|hey|namaste|good morning|good evening|good afternoon)(\s+sd(\s+assistant)?)?[!?. ]*$/.test(
      lower
    )
  ) {
    return "GREETING";
  }

  if (/\b(help me|can you help|how do i|explain|guide me|support|assist me)\b/.test(lower)) {
    return "GENERAL_SUPPORT";
  }

  if (
    lower.endsWith("?") ||
    lower.startsWith("what ") ||
    lower.startsWith("why ") ||
    lower.startsWith("how ") ||
    lower.startsWith("who ") ||
    lower.startsWith("when ")
  ) {
    return "GENERAL_QUESTION";
  }

  return "NORMAL_CONVERSATION";
}

export function evaluateSmartPrivacyAccess(
  category: AccessRequestCategory,
  accessState: PrivacyAccessState,
  hasDeviceBiometricOrPinAuth: boolean
): PrivacyAccessDecision {
  // Public & normal conversation: ALWAYS allowed for everyone
  if (
    category === "NORMAL_CONVERSATION" ||
    category === "GREETING" ||
    category === "GENERAL_QUESTION" ||
    category === "GENERAL_SUPPORT" ||
    category === "PUBLIC_UTILITY"
  ) {
    return {
      allowed: true,
      accessState,
      category,
      requiresDeviceAuth: false,
    };
  }

  // High-sensitivity actions: voice matching alone is NEVER sufficient
  if (category === "HIGH_SENSITIVITY_ACTION") {
    if (hasDeviceBiometricOrPinAuth) {
      return {
        allowed: true,
        accessState,
        category,
        requiresDeviceAuth: false,
      };
    }
    return {
      allowed: false,
      accessState,
      category,
      requiresDeviceAuth: true,
      politeRefusalMessage:
        accessState === "VERIFIED_OWNER"
          ? "Voice verified for Dipak, but biometric/PIN fallback confirmation is still required for this sensitive action."
          : OWNER_PRIVATE_REFUSAL_MESSAGE,
    };
  }

  // Owner-private data & actions: strictly Dipak only (VERIFIED_OWNER or explicit device auth)
  if (accessState === "VERIFIED_OWNER" || hasDeviceBiometricOrPinAuth) {
    return {
      allowed: true,
      accessState,
      category,
      requiresDeviceAuth: false,
    };
  }

  return {
    allowed: false,
    accessState,
    category,
    requiresDeviceAuth: true,
    politeRefusalMessage: OWNER_PRIVATE_REFUSAL_MESSAGE,
  };
}

/**
 * Automatic background Voice ID evaluator for live browser calls.
 * Buffers speech-gated 2.0s windows silently during active voice sessions,
 * re-evaluates automatically on speaker turns/changes, checks for exact duplicate
 * replay clips, and zeroes temporary buffers immediately after processing.
 */
export class BackgroundVoiceVerifier {
  private readonly windowSamples = 32000; // 2.0s @ 16kHz
  private readonly minTurnSamples = 24000; // 1.5s
  private readonly preRollSamples = 3200; // 200ms pre-roll
  private buffer = new Float32Array(this.windowSamples);
  private preRoll = new Float32Array(this.preRollSamples);
  private preRollLen = 0;
  private offset = 0;
  private silenceFrames = 0;
  private hadSpeech = false;
  private lastEvalMs = 0;
  private recentVectors: number[][] = [];

  reset() {
    this.buffer.fill(0);
    this.preRoll.fill(0);
    this.preRollLen = 0;
    this.offset = 0;
    this.silenceFrames = 0;
    this.hadSpeech = false;
    this.lastEvalMs = 0;
    this.recentVectors = [];
  }

  pushChunk(
    chunk16k: Float32Array,
    profile: LocalOwnerVoiceProfile | null,
    currentAccessState: PrivacyAccessState,
    onResult: (
      outcome: SpeakerVerificationOutcome,
      accessState: PrivacyAccessState,
      replaySuspected: boolean
    ) => void,
    nowMs: number = Date.now()
  ) {
    if (!profile || chunk16k.length === 0) return;

    let sumSq = 0;
    for (let i = 0; i < chunk16k.length; i++) sumSq += chunk16k[i] * chunk16k[i];
    const rms = Math.sqrt(sumSq / chunk16k.length);
    const isSpeech = rms >= 0.018;

    let readyWindow: Float32Array | null = null;
    let isTurnBoundary = false;

    if (isSpeech) {
      if (!this.hadSpeech && this.preRollLen > 0) {
        this.append(this.preRoll.subarray(0, this.preRollLen));
        this.preRoll.fill(0);
        this.preRollLen = 0;
      }
      this.silenceFrames = 0;
      this.hadSpeech = true;
      this.append(chunk16k);
    } else if (this.hadSpeech) {
      this.silenceFrames++;
      if (this.silenceFrames <= 6) {
        this.append(chunk16k);
      } else {
        if (this.offset >= this.minTurnSamples) {
          readyWindow = this.buffer.slice(0, this.offset);
          isTurnBoundary = true;
        }
        this.clearBuffer();
      }
    } else {
      this.updatePreRoll(chunk16k);
    }

    if (!readyWindow && this.offset >= this.windowSamples) {
      readyWindow = this.buffer.slice(0, this.windowSamples);
      this.clearBuffer();
    }

    if (!readyWindow) return;

    const cooldown =
      isTurnBoundary || currentAccessState !== "VERIFIED_OWNER" ? 1500 : 3500;
    if (nowMs - this.lastEvalMs < cooldown) {
      readyWindow.fill(0);
      return;
    }
    this.lastEvalMs = nowMs;

    try {
      const quality = analyzeVoiceQuality(readyWindow);
      const outcome = verifyBrowserVoiceSample(profile, readyWindow);
      let replaySuspected = false;

      if (quality.isAcceptable && outcome.status === "VERIFIED_OWNER") {
        const vec = extractLocalBrowserAcousticVector(readyWindow);
        replaySuspected = this.recentVectors.some(
          (prev) => cosineSimilarity(vec, prev) >= 0.997
        );
        this.recentVectors = [...this.recentVectors.slice(-4), vec];
      }

      const nextState = mapVerificationToAccessState(
        outcome,
        true,
        replaySuspected
      );
      onResult(outcome, nextState, replaySuspected);
    } finally {
      // Wipe temporary audio immediately after processing
      readyWindow.fill(0);
    }
  }

  private updatePreRoll(chunk: Float32Array) {
    if (chunk.length >= this.preRollSamples) {
      this.preRoll.set(chunk.subarray(chunk.length - this.preRollSamples), 0);
      this.preRollLen = this.preRollSamples;
      return;
    }
    const overflow = this.preRollLen + chunk.length - this.preRollSamples;
    if (overflow > 0) {
      this.preRoll.copyWithin(0, overflow, this.preRollLen);
      this.preRollLen -= overflow;
    }
    this.preRoll.set(chunk, this.preRollLen);
    this.preRollLen += chunk.length;
  }

  private append(chunk: Float32Array) {
    const remaining = this.windowSamples - this.offset;
    if (remaining <= 0) return;
    const toCopy = Math.min(chunk.length, remaining);
    this.buffer.set(chunk.subarray(0, toCopy), this.offset);
    this.offset += toCopy;
  }

  private clearBuffer() {
    this.buffer.fill(0);
    this.offset = 0;
    this.silenceFrames = 0;
    this.hadSpeech = false;
  }
}
