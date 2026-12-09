export type VoiceQualityIssue =
  | "ok"
  | "empty"
  | "too_short"
  | "too_quiet"
  | "too_noisy"
  | "clipped";

export interface VoiceQualityReport {
  isAcceptable: boolean;
  issue: VoiceQualityIssue;
  totalDurationMs: number;
  activeSpeechMs: number;
  speechRmsDb: number;
  noiseFloorDb: number;
  snrDb: number;
  clippedRatio: number;
  message: string;
}

export const SPEAKER_SAMPLE_RATE = 16000;

/**
 * Analyzes 16 kHz mono PCM float32 audio ([-1, 1]) locally in browser.
 * Rejects empty, short, silent/quiet, noisy, or clipped voice samples.
 */
export function analyzeVoiceQuality(samples: Float32Array): VoiceQualityReport {
  if (!samples || samples.length === 0) {
    return {
      isAcceptable: false,
      issue: "empty",
      totalDurationMs: 0,
      activeSpeechMs: 0,
      speechRmsDb: -96,
      noiseFloorDb: -96,
      snrDb: 0,
      clippedRatio: 0,
      message: "No audio captured. Please speak clearly into your microphone.",
    };
  }

  const totalDurationMs = Math.round((samples.length / SPEAKER_SAMPLE_RATE) * 1000);
  if (totalDurationMs < 1500) {
    return {
      isAcceptable: false,
      issue: "too_short",
      totalDurationMs,
      activeSpeechMs: 0,
      speechRmsDb: -96,
      noiseFloorDb: -96,
      snrDb: 0,
      clippedRatio: 0,
      message: `Recording too short (${totalDurationMs}ms). Speak naturally for at least 1.5s.`,
    };
  }

  let clipped = 0;
  for (let i = 0; i < samples.length; i++) {
    if (Math.abs(samples[i]) >= 0.985) clipped++;
  }
  const clippedRatio = clipped / samples.length;

  const frameSize = 320; // 20ms @ 16kHz
  const frameCount = Math.floor(samples.length / frameSize);
  const frameRms: number[] = new Array(frameCount);
  for (let f = 0; f < frameCount; f++) {
    const start = f * frameSize;
    let sumSq = 0;
    for (let i = 0; i < frameSize; i++) {
      const s = samples[start + i];
      sumSq += s * s;
    }
    frameRms[f] = Math.sqrt(sumSq / frameSize);
  }

  const sorted = [...frameRms].sort((a, b) => a - b);
  const noiseFloorRms = Math.max(sorted[Math.floor((frameCount - 1) * 0.05)] ?? 1e-6, 1e-6);
  const speechPeakRms = Math.max(sorted[Math.floor((frameCount - 1) * 0.9)] ?? 1e-6, 1e-6);
  const noiseFloorDb = 20 * Math.log10(noiseFloorRms);
  const speechPeakDb = 20 * Math.log10(speechPeakRms);

  const vadThreshold = Math.max(0.012, Math.min(noiseFloorRms * 1.6, speechPeakRms * 0.55));
  let activeFrames = 0;
  let activeEnergy = 0;
  for (const r of frameRms) {
    if (r >= vadThreshold) {
      activeFrames++;
      activeEnergy += r * r;
    }
  }

  const activeSpeechMs = activeFrames * 20;
  const speechRms = activeFrames > 0 ? Math.sqrt(activeEnergy / activeFrames) : speechPeakRms;
  const speechRmsDb = 20 * Math.log10(Math.max(speechRms, 1e-6));
  const snrDb = speechRmsDb - noiseFloorDb;

  if (clippedRatio > 0.05) {
    return {
      isAcceptable: false,
      issue: "clipped",
      totalDurationMs,
      activeSpeechMs,
      speechRmsDb,
      noiseFloorDb,
      snrDb,
      clippedRatio,
      message: "Audio is clipping/distorted. Hold the microphone slightly further away.",
    };
  }

  if (speechPeakDb < -38 || speechRmsDb < -38) {
    return {
      isAcceptable: false,
      issue: "too_quiet",
      totalDurationMs,
      activeSpeechMs,
      speechRmsDb,
      noiseFloorDb,
      snrDb,
      clippedRatio,
      message: `Speech too quiet or silent (${Math.round(speechRmsDb)} dBFS). Speak normally.`,
    };
  }

  let zeroCrossings = 0;
  for (let i = 1; i < samples.length; i++) {
    if ((samples[i] >= 0) !== (samples[i - 1] >= 0)) zeroCrossings++;
  }
  const zcr = zeroCrossings / Math.max(1, samples.length - 1);
  const activeRatio = frameCount > 0 ? activeFrames / frameCount : 0;
  const dynamicRangeDb = speechPeakDb - noiseFloorDb;
  const isContinuousVoicedSpeech =
    activeRatio >= 0.85 &&
    zcr >= 0.012 &&
    zcr <= 0.26 &&
    dynamicRangeDb >= 2.0 &&
    speechRmsDb >= -34;

  if ((noiseFloorDb > -22 || snrDb < 6) && !isContinuousVoicedSpeech) {
    return {
      isAcceptable: false,
      issue: "too_noisy",
      totalDurationMs,
      activeSpeechMs,
      speechRmsDb,
      noiseFloorDb,
      snrDb,
      clippedRatio,
      message: `Background noise too high (SNR ${snrDb.toFixed(1)} dB). Try a quieter spot.`,
    };
  }

  if (activeSpeechMs < 900) {
    return {
      isAcceptable: false,
      issue: "too_short",
      totalDurationMs,
      activeSpeechMs,
      speechRmsDb,
      noiseFloorDb,
      snrDb,
      clippedRatio,
      message: `Not enough active speech (${activeSpeechMs}ms). Speak a full short phrase.`,
    };
  }

  return {
    isAcceptable: true,
    issue: "ok",
    totalDurationMs,
    activeSpeechMs,
    speechRmsDb,
    noiseFloorDb,
    snrDb,
    clippedRatio,
    message: `Good audio (${activeSpeechMs}ms speech, SNR ${snrDb.toFixed(1)} dB).`,
  };
}

/**
 * Computes a local 40-dimensional acoustic spectral profile (log-mel band mean + std)
 * from 16kHz PCM audio strictly on device for browser enrollment/calibration preview.
 * Note: The native Android Kotlin app uses ONNX Runtime Mobile with the verified
 * Apache-2.0 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx (512-dim CAM++ embedding).
 */
export function extractLocalBrowserAcousticVector(samples: Float32Array): number[] {
  const numBands = 20;
  const frameLen = 400; // 25ms
  const hop = 160; // 10ms
  const fftSize = 512;
  const numFrames = Math.max(0, Math.floor((samples.length - frameLen) / hop) + 1);
  if (numFrames < 10) return new Array(numBands * 2).fill(0);

  // Build 20 triangular mel filters over 257 FFT bins
  const lowMel = 1127 * Math.log(1 + 80 / 700);
  const highMel = 1127 * Math.log(1 + 7600 / 700);
  const melPts = Array.from({ length: numBands + 2 }, (_, i) =>
    lowMel + ((highMel - lowMel) * i) / (numBands + 1)
  );
  const hzPts = melPts.map((m) => 700 * (Math.exp(m / 1127) - 1));
  const freqStep = SPEAKER_SAMPLE_RATE / fftSize;

  const means = new Float64Array(numBands);
  const sqMeans = new Float64Array(numBands);
  const bandFrame = new Float64Array(numBands);
  const real = new Float64Array(fftSize);
  const imag = new Float64Array(fftSize);

  let activeCount = 0;

  for (let f = 0; f < numFrames; f++) {
    const start = f * hop;
    let rmsSq = 0;
    for (let i = 0; i < frameLen; i++) {
      const s = samples[start + i];
      rmsSq += s * s;
    }
    if (Math.sqrt(rmsSq / frameLen) < 0.012) continue;
    activeCount++;

    // Pre-emphasis + Hann window
    let prev = samples[start];
    for (let i = 0; i < frameLen; i++) {
      const cur = samples[start + i];
      const pe = i === 0 ? cur * 0.03 : cur - 0.97 * prev;
      prev = cur;
      const win = 0.5 - 0.5 * Math.cos((2 * Math.PI * i) / (frameLen - 1));
      real[i] = pe * win;
      imag[i] = 0;
    }
    for (let i = frameLen; i < fftSize; i++) {
      real[i] = 0;
      imag[i] = 0;
    }

    fft512(real, imag);

    for (let b = 0; b < numBands; b++) {
      const lHz = hzPts[b];
      const cHz = hzPts[b + 1];
      const rHz = hzPts[b + 2];
      let e = 0;
      for (let k = 1; k <= fftSize / 2; k++) {
        const freq = k * freqStep;
        if (freq <= lHz || freq >= rHz) continue;
        const w =
          freq <= cHz
            ? (freq - lHz) / Math.max(cHz - lHz, 1e-6)
            : (rHz - freq) / Math.max(rHz - cHz, 1e-6);
        e += (real[k] * real[k] + imag[k] * imag[k]) * w;
      }
      const lv = Math.log(Math.max(e, 1e-10));
      bandFrame[b] = lv;
      means[b] += lv;
      sqMeans[b] += lv * lv;
    }
  }

  if (activeCount < 5) return new Array(numBands * 2).fill(0);

  const raw: number[] = [];
  let frameMeanAvg = 0;
  for (let b = 0; b < numBands; b++) {
    means[b] /= activeCount;
    frameMeanAvg += means[b];
  }
  frameMeanAvg /= numBands;

  for (let b = 0; b < numBands; b++) {
    const variance = Math.max(0, sqMeans[b] / activeCount - means[b] * means[b]);
    // Relative spectral shape (volume-invariant) + spectral dynamics
    raw.push(means[b] - frameMeanAvg);
    raw.push(Math.sqrt(variance));
  }

  return l2Normalize(raw);
}

export function l2Normalize(vec: number[]): number[] {
  let normSq = 0;
  for (const v of vec) normSq += v * v;
  const norm = Math.sqrt(normSq);
  if (norm <= 1e-12) return vec.map(() => 0);
  return vec.map((v) => v / norm);
}

export function cosineSimilarity(a: number[], b: number[]): number {
  if (a.length === 0 || a.length !== b.length) return 0;
  let dot = 0;
  let na = 0;
  let nb = 0;
  for (let i = 0; i < a.length; i++) {
    dot += a[i] * b[i];
    na += a[i] * a[i];
    nb += b[i] * b[i];
  }
  const denom = Math.sqrt(na * nb);
  if (denom <= 1e-12) return 0;
  return Math.max(-1, Math.min(1, dot / denom));
}

export function computeCentroid(vectors: number[][]): number[] {
  if (vectors.length === 0) return [];
  const dim = vectors[0].length;
  const sum = new Array(dim).fill(0);
  for (const v of vectors) {
    const n = l2Normalize(v);
    for (let i = 0; i < dim; i++) sum[i] += n[i];
  }
  return l2Normalize(sum);
}

function fft512(real: Float64Array, imag: Float64Array): void {
  const n = real.length;
  let j = 0;
  for (let i = 1; i < n; i++) {
    let bit = n >> 1;
    while ((j & bit) !== 0) {
      j ^= bit;
      bit >>= 1;
    }
    j ^= bit;
    if (i < j) {
      const tr = real[i];
      real[i] = real[j];
      real[j] = tr;
      const ti = imag[i];
      imag[i] = imag[j];
      imag[j] = ti;
    }
  }
  for (let len = 2; len <= n; len <<= 1) {
    const ang = (-2 * Math.PI) / len;
    const wLenR = Math.cos(ang);
    const wLenI = Math.sin(ang);
    for (let i = 0; i < n; i += len) {
      let wR = 1;
      let wI = 0;
      const half = len >> 1;
      for (let k = 0; k < half; k++) {
        const uR = real[i + k];
        const uI = imag[i + k];
        const vR = real[i + k + half] * wR - imag[i + k + half] * wI;
        const vI = real[i + k + half] * wI + imag[i + k + half] * wR;
        real[i + k] = uR + vR;
        imag[i + k] = uI + vI;
        real[i + k + half] = uR - vR;
        imag[i + k + half] = uI - vI;
        const nextR = wR * wLenR - wI * wLenI;
        wI = wR * wLenI + wI * wLenR;
        wR = nextR;
      }
    }
  }
}

/**
 * Records a short local 16kHz PCM audio clip from the browser microphone without
 * uploading any audio anywhere, reporting live input level and releasing the mic immediately.
 */
export async function recordLocalVoiceSample16k(
  durationMs = 3000,
  onLevel?: (level: number) => void
): Promise<Float32Array> {
  if (!navigator.mediaDevices?.getUserMedia) {
    throw new Error("Microphone API unavailable in this browser.");
  }
  const stream = await navigator.mediaDevices.getUserMedia({
    audio: {
      channelCount: 1,
      echoCancellation: true,
      noiseSuppression: true,
      autoGainControl: false,
    },
  });

  const ctx = new AudioContext();
  const source = ctx.createMediaStreamSource(stream);
  const processor = ctx.createScriptProcessor(4096, 1, 1);
  const chunks: Float32Array[] = [];
  const srcRate = ctx.sampleRate;

  return new Promise<Float32Array>((resolve, reject) => {
    const cleanup = () => {
      try {
        processor.disconnect();
        source.disconnect();
        stream.getTracks().forEach((t) => t.stop());
        void ctx.close();
      } catch {
        // ignore
      }
      onLevel?.(0);
    };

    processor.onaudioprocess = (e) => {
      const input = e.inputBuffer.getChannelData(0);
      chunks.push(new Float32Array(input));
      if (onLevel) {
        let sumSq = 0;
        for (let i = 0; i < input.length; i++) sumSq += input[i] * input[i];
        onLevel(Math.min(1, Math.sqrt(sumSq / input.length) * 3));
      }
    };

    try {
      source.connect(processor);
      processor.connect(ctx.destination);
    } catch (err) {
      cleanup();
      reject(err);
      return;
    }

    window.setTimeout(() => {
      cleanup();
      const totalLen = chunks.reduce((acc, c) => acc + c.length, 0);
      const merged = new Float32Array(totalLen);
      let off = 0;
      for (const c of chunks) {
        merged.set(c, off);
        off += c.length;
      }
      resolve(downsampleFloat32(merged, srcRate, SPEAKER_SAMPLE_RATE));
    }, durationMs);
  });
}

function downsampleFloat32(
  input: Float32Array,
  fromRate: number,
  toRate: number
): Float32Array {
  if (fromRate === toRate) return input;
  const ratio = fromRate / toRate;
  const outLen = Math.floor(input.length / ratio);
  const out = new Float32Array(outLen);
  for (let i = 0; i < outLen; i++) {
    const start = Math.floor(i * ratio);
    const end = Math.min(input.length, Math.floor((i + 1) * ratio));
    let sum = 0;
    let count = 0;
    for (let j = start; j < end; j++) {
      sum += input[j];
      count++;
    }
    out[i] = count > 0 ? sum / count : 0;
  }
  return out;
}
