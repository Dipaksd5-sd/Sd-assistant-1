import {
  analyzeVoiceQuality,
  computeCentroid,
  cosineSimilarity,
  extractLocalBrowserAcousticVector,
  l2Normalize,
  VoiceQualityReport,
} from "../audio/voiceQualityAnalyzer";

export const OWNER_DISPLAY_NAME = "Dipak";
export const MIN_ENROLLMENT_SAMPLES = 5;
export const MAX_ENROLLMENT_SAMPLES = 10;

export const VERIFIED_ANDROID_ONNX_MODEL = {
  modelName: "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx",
  architecture: "Alibaba 3D-Speaker CAM++ (VoxCeleb 16 kHz)",
  sourceRepo: "k2-fsa/sherpa-onnx",
  downloadUrl:
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx",
  license: "Apache-2.0",
  sizeLabel: "~29.6 MB (29,596,978 bytes)",
  embeddingDim: 512,
};

export const ANTI_SPOOFING_DISCLAIMER =
  "Voice matching verifies speaker characteristics locally and is NOT liveness detection. Recorded playback/replay attacks are a known risk — use fallback PIN/device authentication for sensitive actions.";

export const DIPAK_ENROLLMENT_PROMPTS = [
  "Hello SD Assistant, main Dipak bol raha hoon, aaj ka schedule check karo.",
  "SD, please verify my voice profile for private assistant commands.",
  "Hey SD, aaj ka mausam aur mere important reminders batao.",
  "SD Assistant, mere personal workspace aur long-term notes secure rakho.",
  "Good morning SD, open my project notes and keep everything local.",
  "Boss Dipak speaking, confirm karne ke baad hi calls ya messages bhejna.",
  "SD, mere coding projects aur preferences hamesha yaad rakhna.",
  "Hey SD, set a reminder for tomorrow morning at seven thirty.",
  "SD Assistant, mera voice profile on-device encrypted rehna chahiye.",
  "Thank you SD, yeh mera final voice enrollment sample hai.",
];

export type SpeakerVerificationStatus =
  | "VERIFIED_OWNER"
  | "UNKNOWN_SPEAKER"
  | "INSUFFICIENT_AUDIO"
  | "NOT_ENROLLED";

export interface LocalOwnerVoiceProfile {
  ownerName: string;
  centroid: number[];
  sampleVectors: number[][];
  configuredThreshold: number;
  recommendedThreshold: number;
  intraOwnerMean: number;
  intraOwnerMin: number;
  enrolledAt: number;
  updatedAt: number;
  saveRawSamplesOptIn: boolean;
}

export interface SpeakerVerificationOutcome {
  status: SpeakerVerificationStatus;
  ownerName: string;
  similarityScore: number | null;
  threshold: number;
  qualityReport: VoiceQualityReport | null;
  message: string;
  checkedAt: number;
}

const STORAGE_KEY = "sd_assistant_dipak_voice_profile_v1";

export function loadOwnerVoiceProfile(): LocalOwnerVoiceProfile | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as LocalOwnerVoiceProfile;
    if (!Array.isArray(parsed.centroid) || parsed.centroid.length === 0) {
      return null;
    }
    return parsed;
  } catch {
    return null;
  }
}

export function saveOwnerVoiceProfile(profile: LocalOwnerVoiceProfile): void {
  localStorage.setItem(STORAGE_KEY, JSON.stringify(profile));
}

export function deleteOwnerVoiceProfile(): void {
  localStorage.removeItem(STORAGE_KEY);
}

export function buildCalibratedProfile(
  sampleVectors: number[][],
  saveRawSamplesOptIn: boolean,
  customThresholdOverride?: number,
  existingEnrolledAt?: number
): LocalOwnerVoiceProfile {
  const normalized = sampleVectors.map((v) => l2Normalize(v));
  const centroid = computeCentroid(normalized);
  const scores = normalized.map((v) => cosineSimilarity(v, centroid));
  const mean = scores.reduce((a, b) => a + b, 0) / scores.length;
  const minScore = Math.min(...scores);
  const variance =
    scores.reduce((acc, s) => acc + (s - mean) * (s - mean), 0) / scores.length;
  const stdDev = Math.sqrt(variance);

  const recommended = Math.max(
    0.5,
    Math.min(0.92, Number((minScore - Math.max(0.06, stdDev * 1.6)).toFixed(2)))
  );
  const configured =
    typeof customThresholdOverride === "number"
      ? Math.max(0.45, Math.min(0.95, customThresholdOverride))
      : recommended;

  const now = Date.now();
  return {
    ownerName: OWNER_DISPLAY_NAME,
    centroid,
    sampleVectors: normalized,
    configuredThreshold: configured,
    recommendedThreshold: recommended,
    intraOwnerMean: Number(mean.toFixed(3)),
    intraOwnerMin: Number(minScore.toFixed(3)),
    enrolledAt: existingEnrolledAt ?? now,
    updatedAt: now,
    saveRawSamplesOptIn,
  };
}

export function verifyBrowserVoiceSample(
  profile: LocalOwnerVoiceProfile | null,
  pcm16k: Float32Array
): SpeakerVerificationOutcome {
  if (!profile) {
    return {
      status: "NOT_ENROLLED",
      ownerName: OWNER_DISPLAY_NAME,
      similarityScore: null,
      threshold: 0.72,
      qualityReport: null,
      message: `No voice profile enrolled for ${OWNER_DISPLAY_NAME}.`,
      checkedAt: Date.now(),
    };
  }

  const quality = analyzeVoiceQuality(pcm16k);
  if (!quality.isAcceptable) {
    return {
      status: "INSUFFICIENT_AUDIO",
      ownerName: profile.ownerName,
      similarityScore: null,
      threshold: profile.configuredThreshold,
      qualityReport: quality,
      message: quality.message,
      checkedAt: Date.now(),
    };
  }

  const vec = extractLocalBrowserAcousticVector(pcm16k);
  const centroidSim = cosineSimilarity(vec, profile.centroid);
  const bestSampleSim = profile.sampleVectors.reduce(
    (best, s) => Math.max(best, cosineSimilarity(vec, s)),
    centroidSim
  );
  const score = Number((0.8 * centroidSim + 0.2 * bestSampleSim).toFixed(3));

  if (score >= profile.configuredThreshold) {
    return {
      status: "VERIFIED_OWNER",
      ownerName: profile.ownerName,
      similarityScore: score,
      threshold: profile.configuredThreshold,
      qualityReport: quality,
      message: `Verified ${profile.ownerName} locally (score ${score.toFixed(2)} >= ${profile.configuredThreshold.toFixed(2)}).`,
      checkedAt: Date.now(),
    };
  }

  return {
    status: "UNKNOWN_SPEAKER",
    ownerName: profile.ownerName,
    similarityScore: score,
    threshold: profile.configuredThreshold,
    qualityReport: quality,
    message: `Unknown speaker (score ${score.toFixed(2)} < ${profile.configuredThreshold.toFixed(2)}). Privileged commands restricted.`,
    checkedAt: Date.now(),
  };
}
