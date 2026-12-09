/**
 * Lightweight browser wake-word listener for "Hey SD" and "SD".
 * Runs only while SD Assistant is in standby so the microphone is released cleanly
 * before activating the Gemini Live audio stream.
 */

interface SpeechRecognitionEventLike {
  results: ArrayLike<{
    0: { transcript: string };
  }>;
}

interface SpeechRecognitionLike {
  continuous: boolean;
  interimResults: boolean;
  lang: string;
  onresult: ((event: SpeechRecognitionEventLike) => void) | null;
  onend: (() => void) | null;
  onerror: ((event: { error: string }) => void) | null;
  start: () => void;
  stop: () => void;
}

const WAKE_PHRASES = ["hey sd", "hey s d", "sd assistant", "hey esdee", "sd"];

export class WakeWordListener {
  private recognition: SpeechRecognitionLike | null = null;
  private active = false;
  private restartTimer: number | null = null;

  static isSupported(): boolean {
    const win = window as unknown as Record<string, unknown>;
    return Boolean(win.SpeechRecognition || win.webkitSpeechRecognition);
  }

  start(onDetected: (phrase: string) => void) {
    if (this.active || !WakeWordListener.isSupported()) return;
    const win = window as unknown as Record<string, new () => SpeechRecognitionLike>;
    const Ctor = win.SpeechRecognition || win.webkitSpeechRecognition;
    if (!Ctor) return;

    this.active = true;
    const rec = new Ctor();
    rec.continuous = true;
    rec.interimResults = true;
    rec.lang = "en-IN";

    rec.onresult = (event) => {
      if (!this.active) return;
      for (let i = 0; i < event.results.length; i++) {
        const transcript = event.results[i]?.[0]?.transcript?.toLowerCase().trim() ?? "";
        if (!transcript) continue;
        const matched = WAKE_PHRASES.some(
          (p) =>
            transcript === p ||
            transcript.endsWith(` ${p}`) ||
            transcript.startsWith(`${p} `) ||
            transcript.includes("hey sd")
        );
        if (matched) {
          this.stop();
          onDetected(transcript);
          return;
        }
      }
    };

    rec.onerror = () => {
      // Quietly pause and retry on transient no-speech errors
    };

    rec.onend = () => {
      if (this.active) {
        this.restartTimer = window.setTimeout(() => {
          if (this.active) {
            try {
              rec.start();
            } catch {
              // ignore restart race
            }
          }
        }, 600);
      }
    };

    this.recognition = rec;
    try {
      rec.start();
    } catch {
      this.active = false;
    }
  }

  stop() {
    this.active = false;
    if (this.restartTimer !== null) {
      window.clearTimeout(this.restartTimer);
      this.restartTimer = null;
    }
    if (this.recognition) {
      try {
        this.recognition.onend = null;
        this.recognition.stop();
      } catch {
        // ignore
      }
      this.recognition = null;
    }
  }
}
