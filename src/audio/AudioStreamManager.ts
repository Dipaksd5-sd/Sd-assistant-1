/**
 * Browser PCM16 AudioStreamManager for Gemini Live API.
 * - Captures microphone audio and downsamples to 16 kHz Mono PCM16 little-endian
 * - Plays back 24 kHz Mono PCM16 output with gapless nextStartTime scheduling
 * - Supports instant mute/unmute, barge-in playback interruption, and amplitude metering
 */

export interface AudioStreamCallbacks {
  onPcm16Base64: (base64: string) => void;
  onLocalPcm16Float?: (samples16k: Float32Array) => void;
  onAmplitude: (level: number) => void;
  onLocalInterruption?: () => void;
  onError?: (message: string) => void;
}

function downsampleTo16k(
  input: Float32Array,
  inputSampleRate: number
): Float32Array {
  if (inputSampleRate === 16000) return input;
  const ratio = inputSampleRate / 16000;
  const outputLength = Math.floor(input.length / ratio);
  const output = new Float32Array(outputLength);
  for (let i = 0; i < outputLength; i++) {
    const start = Math.floor(i * ratio);
    const end = Math.min(Math.floor((i + 1) * ratio), input.length);
    let sum = 0;
    let count = 0;
    for (let j = start; j < end; j++) {
      sum += input[j];
      count++;
    }
    output[i] = count > 0 ? sum / count : 0;
  }
  return output;
}

function float32ToPcm16Base64(samples: Float32Array): string {
  const buffer = new ArrayBuffer(samples.length * 2);
  const view = new DataView(buffer);
  for (let i = 0; i < samples.length; i++) {
    const s = Math.max(-1, Math.min(1, samples[i]));
    view.setInt16(i * 2, s < 0 ? s * 0x8000 : s * 0x7fff, true);
  }
  const bytes = new Uint8Array(buffer);
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunkSize));
  }
  return btoa(binary);
}

function base64Pcm16ToFloat32(base64: string): Float32Array<ArrayBuffer> {
  const binary = atob(base64);
  const len = binary.length;
  const bytes = new Uint8Array(len);
  for (let i = 0; i < len; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  const view = new DataView(bytes.buffer);
  const sampleCount = Math.floor(len / 2);
  const floats = new Float32Array(new ArrayBuffer(sampleCount * 4));
  for (let i = 0; i < sampleCount; i++) {
    floats[i] = view.getInt16(i * 2, true) / 32768;
  }
  return floats;
}

function computeRms(samples: Float32Array): number {
  if (samples.length === 0) return 0;
  let sum = 0;
  for (let i = 0; i < samples.length; i++) {
    sum += samples[i] * samples[i];
  }
  return Math.min(1, Math.sqrt(sum / samples.length));
}

export class AudioStreamManager {
  private inputCtx: AudioContext | null = null;
  private outputCtx: AudioContext | null = null;
  private mediaStream: MediaStream | null = null;
  private sourceNode: MediaStreamAudioSourceNode | null = null;
  private processorNode: ScriptProcessorNode | null = null;
  private silentGain: GainNode | null = null;

  private activeSources = new Set<AudioBufferSourceNode>();
  private nextStartTime = 0;
  private muted = false;
  private running = false;
  private bargeInFrames = 0;
  private callbacks: AudioStreamCallbacks | null = null;

  async start(callbacks: AudioStreamCallbacks): Promise<boolean> {
    this.stop();
    this.callbacks = callbacks;

    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        audio: {
          channelCount: 1,
          echoCancellation: true,
          noiseSuppression: true,
          autoGainControl: true,
        },
      });

      this.mediaStream = stream;
      this.inputCtx = new AudioContext({ sampleRate: 16000 });
      this.outputCtx = new AudioContext({ sampleRate: 24000 });
      if (this.inputCtx.state === "suspended") await this.inputCtx.resume();
      if (this.outputCtx.state === "suspended") await this.outputCtx.resume();

      this.nextStartTime = this.outputCtx.currentTime;
      this.sourceNode = this.inputCtx.createMediaStreamSource(stream);
      this.processorNode = this.inputCtx.createScriptProcessor(2048, 1, 1);
      this.silentGain = this.inputCtx.createGain();
      this.silentGain.gain.value = 0;

      this.processorNode.onaudioprocess = (event) => {
        if (!this.running) return;
        if (this.muted) {
          if (this.activeSources.size === 0) {
            this.callbacks?.onAmplitude(0);
          }
          return;
        }
        const channelData = event.inputBuffer.getChannelData(0);
        const resampled = downsampleTo16k(
          channelData,
          this.inputCtx?.sampleRate ?? 16000
        );
        const rms = computeRms(resampled);

        // Local barge-in: stop assistant audio immediately if user speaks strongly
        if (this.activeSources.size > 0 && rms > 0.12) {
          this.bargeInFrames++;
          if (this.bargeInFrames >= 3) {
            this.interruptPlayback();
            this.callbacks?.onLocalInterruption?.();
            this.bargeInFrames = 0;
          }
        } else {
          this.bargeInFrames = 0;
        }

        if (this.activeSources.size === 0) {
          this.callbacks?.onAmplitude(rms);
        }

        const base64 = float32ToPcm16Base64(resampled);
        this.callbacks?.onPcm16Base64(base64);
        this.callbacks?.onLocalPcm16Float?.(resampled);
      };

      this.sourceNode.connect(this.processorNode);
      this.processorNode.connect(this.silentGain);
      this.silentGain.connect(this.inputCtx.destination);
      this.running = true;
      return true;
    } catch (err) {
      const msg =
        err instanceof Error
          ? err.message
          : "Microphone access denied or unavailable.";
      this.callbacks?.onError?.(msg);
      this.stop();
      return false;
    }
  }

  playPcm24kBase64(base64: string) {
    if (!this.outputCtx || !this.running) return;
    if (this.outputCtx.state === "suspended") {
      void this.outputCtx.resume();
    }

    const floats = base64Pcm16ToFloat32(base64);
    if (floats.length === 0) return;

    const rms = computeRms(floats);
    this.callbacks?.onAmplitude(Math.min(1, rms * 1.4));

    const audioBuffer = this.outputCtx.createBuffer(1, floats.length, 24000);
    audioBuffer.copyToChannel(floats, 0);

    const source = this.outputCtx.createBufferSource();
    source.buffer = audioBuffer;
    source.connect(this.outputCtx.destination);

    const now = this.outputCtx.currentTime;
    const startAt = Math.max(now + 0.01, this.nextStartTime);
    this.nextStartTime = startAt + audioBuffer.duration;

    this.activeSources.add(source);
    source.onended = () => {
      this.activeSources.delete(source);
      if (this.activeSources.size === 0) {
        this.callbacks?.onAmplitude(0);
      }
    };
    source.start(startAt);
  }

  interruptPlayback() {
    for (const source of this.activeSources) {
      try {
        source.stop();
        source.disconnect();
      } catch {
        // ignore already stopped source
      }
    }
    this.activeSources.clear();
    if (this.outputCtx) {
      this.nextStartTime = this.outputCtx.currentTime;
    }
    this.callbacks?.onAmplitude(0);
  }

  setMuted(muted: boolean) {
    this.muted = muted;
  }

  isMuted(): boolean {
    return this.muted;
  }

  stop() {
    this.running = false;
    this.interruptPlayback();

    try {
      this.processorNode?.disconnect();
      this.sourceNode?.disconnect();
      this.silentGain?.disconnect();
    } catch {
      // ignore disconnect errors
    }
    this.processorNode = null;
    this.sourceNode = null;
    this.silentGain = null;

    if (this.mediaStream) {
      for (const track of this.mediaStream.getTracks()) {
        track.stop();
      }
      this.mediaStream = null;
    }

    if (this.inputCtx) {
      void this.inputCtx.close();
      this.inputCtx = null;
    }
    if (this.outputCtx) {
      void this.outputCtx.close();
      this.outputCtx = null;
    }
    this.callbacks?.onAmplitude(0);
  }
}
