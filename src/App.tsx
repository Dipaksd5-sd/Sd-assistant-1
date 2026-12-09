import { useCallback, useEffect, useRef, useState } from "react";
import { AudioStreamManager } from "./audio/AudioStreamManager";
import { WakeWordListener } from "./audio/WakeWordListener";
import {
  KeypadDrawer,
  LanguageMode,
  VoiceOption,
} from "./components/KeypadDrawer";
import {
  executeDeviceToolInWebRuntime,
  formatConfirmationSummary,
  SimulatedAndroidDeviceState,
  ToolCallPayload,
  ToolExecutionLog,
} from "./services/browserToolExecutor";
import {
  clearAllMemory,
  loadMemory,
  PersistentMemoryState,
  saveMemory,
  summarizeMemoryWithGemini,
} from "./services/memoryStore";

type CallStatus = "idle" | "connecting" | "active" | "reconnecting";

function formatCallDuration(seconds: number): string {
  const m = String(Math.floor(seconds / 60)).padStart(2, "0");
  const s = String(seconds % 60).padStart(2, "0");
  return `${m}:${s}`;
}

export default function App() {
  const [callStatus, setCallStatus] = useState<CallStatus>("idle");
  const [elapsedSeconds, setElapsedSeconds] = useState(0);
  const [isMuted, setIsMuted] = useState(false);
  const [liveCaption, setLiveCaption] = useState("“Hello Boss!\nTap call to talk…”");
  const [orbScale, setOrbScale] = useState(1);
  const [drawerOpen, setDrawerOpen] = useState(false);

  // Voice, language, wake word settings
  const [voices, setVoices] = useState<VoiceOption[]>([]);
  const [selectedVoice, setSelectedVoice] = useState<string>(() => {
    return localStorage.getItem("sd_voice_name") ?? "";
  });
  const [languageMode, setLanguageMode] = useState<LanguageMode>(() => {
    return (
      (localStorage.getItem("sd_language_mode") as LanguageMode) ?? "auto"
    );
  });
  const [wakeWordEnabled, setWakeWordEnabled] = useState(false);
  const wakeWordSupported = WakeWordListener.isSupported();

  // Persistent memory & tools
  const [memory, setMemory] = useState<PersistentMemoryState>(() =>
    loadMemory()
  );
  const [isSummarizing, setIsSummarizing] = useState(false);
  const [toolLogs, setToolLogs] = useState<ToolExecutionLog[]>([]);
  const [pendingConfirmation, setPendingConfirmation] =
    useState<ToolCallPayload | null>(null);
  const [deviceState, setDeviceState] = useState<SimulatedAndroidDeviceState>({
    flashlightOn: false,
    mediaVolume: 70,
    alarms: [],
    lastOpenedApp: null,
  });

  // Mutable refs to prevent stale closures inside WebSocket & onaudioprocess callbacks
  const wsRef = useRef<WebSocket | null>(null);
  const audioRef = useRef<AudioStreamManager | null>(null);
  const wakeWordRef = useRef<WakeWordListener | null>(null);
  const userStoppedRef = useRef(false);
  const reconnectAttemptsRef = useRef(0);
  const reconnectTimerRef = useRef<number | null>(null);
  const inputTranscriptBufRef = useRef("");
  const outputTranscriptBufRef = useRef("");
  const memoryRef = useRef(memory);
  const deviceStateRef = useRef(deviceState);
  const selectedVoiceRef = useRef(selectedVoice);
  const languageModeRef = useRef(languageMode);

  useEffect(() => {
    memoryRef.current = memory;
  }, [memory]);

  useEffect(() => {
    deviceStateRef.current = deviceState;
  }, [deviceState]);

  useEffect(() => {
    selectedVoiceRef.current = selectedVoice;
    localStorage.setItem("sd_voice_name", selectedVoice);
  }, [selectedVoice]);

  useEffect(() => {
    languageModeRef.current = languageMode;
    localStorage.setItem("sd_language_mode", languageMode);
  }, [languageMode]);

  // Load dynamic Gemini Live voices
  useEffect(() => {
    fetch("/api/voices")
      .then((r) => r.json())
      .then((data) => {
        if (Array.isArray(data.voices)) {
          setVoices(data.voices);
        }
      })
      .catch(() => {
        // fallback handled server-side
      });
  }, []);

  // Call duration timer
  useEffect(() => {
    if (callStatus !== "active") {
      if (callStatus === "idle") setElapsedSeconds(0);
      return;
    }
    const id = window.setInterval(() => {
      setElapsedSeconds((prev) => prev + 1);
    }, 1000);
    return () => window.clearInterval(id);
  }, [callStatus]);

  const appendMemoryTurn = useCallback(
    (role: "user" | "assistant" | "tool", text: string) => {
      const cleaned = text.trim();
      if (!cleaned) return;
      setMemory((prev) => {
        const next: PersistentMemoryState = {
          ...prev,
          turns: [
            ...prev.turns.slice(-60),
            {
              id: `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
              role,
              text: cleaned,
              timestamp: Date.now(),
            },
          ],
        };
        saveMemory(next);
        return next;
      });
    },
    []
  );

  const flushTranscriptBuffers = useCallback(() => {
    if (inputTranscriptBufRef.current.trim()) {
      appendMemoryTurn("user", inputTranscriptBufRef.current);
      inputTranscriptBufRef.current = "";
    }
    if (outputTranscriptBufRef.current.trim()) {
      appendMemoryTurn("assistant", outputTranscriptBufRef.current);
      outputTranscriptBufRef.current = "";
    }
  }, [appendMemoryTurn]);

  const sendToolResponseToServer = useCallback(
    (
      call: ToolCallPayload,
      result: { success: boolean; message: string; data?: Record<string, unknown> }
    ) => {
      const ws = wsRef.current;
      if (ws && ws.readyState === WebSocket.OPEN) {
        ws.send(
          JSON.stringify({
            type: "tool_response",
            responses: [
              {
                id: call.id,
                name: call.name,
                response: {
                  success: result.success,
                  message: result.message,
                  ...(result.data ?? {}),
                },
              },
            ],
          })
        );
      }
      setToolLogs((prev) => [
        {
          id: `${Date.now()}-${call.id}`,
          name: call.name,
          args: call.args,
          success: result.success,
          message: result.message,
          timestamp: Date.now(),
        },
        ...prev.slice(0, 29),
      ]);
      appendMemoryTurn("tool", `${call.name}: ${result.message}`);
    },
    [appendMemoryTurn]
  );

  const handleConfirmSensitiveTool = useCallback(
    async (approved: boolean) => {
      const call = pendingConfirmation;
      if (!call) return;
      setPendingConfirmation(null);

      if (!approved) {
        sendToolResponseToServer(call, {
          success: false,
          message: `Boss cancelled ${call.name}.`,
        });
        setLiveCaption("“Cancelled, Boss.”");
        return;
      }

      const result = await executeDeviceToolInWebRuntime(
        call,
        deviceStateRef.current,
        (patch) => setDeviceState((prev) => ({ ...prev, ...patch }))
      );
      sendToolResponseToServer(call, result);
      setLiveCaption(`“${result.message}”`);
    },
    [pendingConfirmation, sendToolResponseToServer]
  );

  const stopSession = useCallback(
    (silent = false) => {
      userStoppedRef.current = true;
      if (reconnectTimerRef.current !== null) {
        window.clearTimeout(reconnectTimerRef.current);
        reconnectTimerRef.current = null;
      }
      audioRef.current?.stop();
      audioRef.current = null;

      const ws = wsRef.current;
      if (ws) {
        try {
          if (ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ type: "stop" }));
          }
          ws.close();
        } catch {
          // ignore
        }
        wsRef.current = null;
      }

      flushTranscriptBuffers();
      setPendingConfirmation(null);
      setOrbScale(1);
      setCallStatus("idle");
      if (!silent) {
        setLiveCaption("“Call ended, Boss.\nTap call anytime.”");
      }

      // Summarize conversation quietly in background after call ends
      if (memoryRef.current.turns.length >= 2) {
        summarizeMemoryWithGemini(memoryRef.current)
          .then((updated) => setMemory(updated))
          .catch(() => {
            // keep existing memory on transient failure
          });
      }
    },
    [flushTranscriptBuffers]
  );

  const startSession = useCallback(async () => {
    wakeWordRef.current?.stop();
    userStoppedRef.current = false;
    setCallStatus("connecting");
    setLiveCaption("“Connecting to\nSD Assistant…”");

    const audioManager = new AudioStreamManager();
    audioRef.current = audioManager;
    audioManager.setMuted(isMuted);

    const micOk = await audioManager.start({
      onPcm16Base64: (base64) => {
        const ws = wsRef.current;
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: "audio", data: base64 }));
        }
      },
      onAmplitude: (level) => {
        setOrbScale(1 + Math.min(0.22, level * 0.65));
      },
      onLocalInterruption: () => {
        setLiveCaption("“Listening, Boss…”");
      },
      onError: (msg) => {
        setLiveCaption(`“${msg}”`);
      },
    });

    if (!micOk) {
      setCallStatus("idle");
      return;
    }

    const protocol = window.location.protocol === "https:" ? "wss:" : "ws:";
    const ws = new WebSocket(`${protocol}//${window.location.host}/api/live`);
    wsRef.current = ws;

    ws.onopen = () => {
      const mem = memoryRef.current;
      const recentContext = mem.turns
        .slice(-8)
        .map((t) => `${t.role === "user" ? "Boss" : "SD"}: ${t.text}`)
        .join("\n");
      const combinedSummary = [mem.summary, recentContext]
        .filter(Boolean)
        .join("\n\n");

      ws.send(
        JSON.stringify({
          type: "start",
          voiceName: selectedVoiceRef.current || undefined,
          languageMode: languageModeRef.current,
          memorySummary: combinedSummary,
          preferences: mem.preferences,
        })
      );
    };

    ws.onmessage = async (event) => {
      let msg: Record<string, unknown>;
      try {
        msg = JSON.parse(event.data);
      } catch {
        return;
      }

      switch (msg.type) {
        case "connected":
          reconnectAttemptsRef.current = 0;
          setCallStatus("active");
          setLiveCaption("“Hello Boss!\nI’m listening…”");
          break;

        case "audio":
          if (typeof msg.data === "string") {
            audioRef.current?.playPcm24kBase64(msg.data);
          }
          break;

        case "interrupted":
          audioRef.current?.interruptPlayback();
          flushTranscriptBuffers();
          break;

        case "input_transcript":
          if (typeof msg.text === "string") {
            inputTranscriptBufRef.current += msg.text;
          }
          break;

        case "output_transcript":
          if (typeof msg.text === "string") {
            outputTranscriptBufRef.current += msg.text;
            const snippet = outputTranscriptBufRef.current.trim();
            if (snippet) {
              setLiveCaption(`“${snippet.slice(-110)}”`);
            }
          }
          break;

        case "turn_complete":
          flushTranscriptBuffers();
          break;

        case "tool_call": {
          const calls = Array.isArray(msg.calls)
            ? (msg.calls as ToolCallPayload[])
            : [];
          for (const call of calls) {
            if (call.sensitive) {
              setPendingConfirmation(call);
              setLiveCaption(`“${formatConfirmationSummary(call)}”`);
            } else {
              const result = await executeDeviceToolInWebRuntime(
                call,
                deviceStateRef.current,
                (patch) => setDeviceState((prev) => ({ ...prev, ...patch }))
              );
              sendToolResponseToServer(call, result);
            }
          }
          break;
        }

        case "error":
          setLiveCaption(
            `“${typeof msg.message === "string" ? msg.message : "Connection error"}”`
          );
          break;

        case "session_closed":
          if (!userStoppedRef.current) {
            if (reconnectAttemptsRef.current < 3) {
              reconnectAttemptsRef.current += 1;
              setCallStatus("reconnecting");
              setLiveCaption("“Reconnecting,\nBoss…”");
              audioRef.current?.stop();
              reconnectTimerRef.current = window.setTimeout(() => {
                void startSession();
              }, 1500 * reconnectAttemptsRef.current);
            } else {
              stopSession(true);
              setLiveCaption("“Connection lost.\nTap call to retry.”");
            }
          }
          break;
      }
    };

    ws.onerror = () => {
      if (!userStoppedRef.current) {
        setLiveCaption("“Voice link error.\nRetrying…”");
      }
    };

    ws.onclose = () => {
      if (!userStoppedRef.current && wsRef.current === ws) {
        audioRef.current?.stop();
      }
    };
  }, [flushTranscriptBuffers, isMuted, sendToolResponseToServer, stopSession]);

  // Wake word listener while idle
  useEffect(() => {
    if (wakeWordEnabled && callStatus === "idle" && wakeWordSupported) {
      const listener = new WakeWordListener();
      wakeWordRef.current = listener;
      listener.start(() => {
        void startSession();
      });
      return () => {
        listener.stop();
        wakeWordRef.current = null;
      };
    }
    wakeWordRef.current?.stop();
    wakeWordRef.current = null;
  }, [wakeWordEnabled, callStatus, wakeWordSupported, startSession]);

  // Cleanup on unmount
  useEffect(() => {
    return () => {
      userStoppedRef.current = true;
      wakeWordRef.current?.stop();
      audioRef.current?.stop();
      wsRef.current?.close();
    };
  }, []);

  const handleToggleCall = () => {
    if (callStatus === "idle") {
      void startSession();
    } else {
      stopSession(false);
    }
  };

  const handleToggleMute = () => {
    setIsMuted((prev) => {
      const next = !prev;
      audioRef.current?.setMuted(next);
      return next;
    });
  };

  const handleSummarizeMemory = async () => {
    setIsSummarizing(true);
    try {
      const updated = await summarizeMemoryWithGemini(memory);
      setMemory(updated);
    } catch {
      // ignore error
    } finally {
      setIsSummarizing(false);
    }
  };

  const handleDeleteTurn = (id: string) => {
    setMemory((prev) => {
      const next = { ...prev, turns: prev.turns.filter((t) => t.id !== id) };
      saveMemory(next);
      return next;
    });
  };

  const handleClearMemory = () => {
    setMemory(clearAllMemory());
  };

  const handleSendTextCommand = (text: string) => {
    const ws = wsRef.current;
    if (!ws || ws.readyState !== WebSocket.OPEN) return;
    ws.send(JSON.stringify({ type: "text", text }));
    appendMemoryTurn("user", text);
  };

  const isCallActive = callStatus !== "idle";

  return (
    <div className="flex min-h-screen w-full items-center justify-center bg-[#eef1f7]">
      {/* Screen only: no phone border, no status bar, no notch */}
      <div className="relative h-[791px] w-[366px] flex-none overflow-hidden bg-[#eef1f7]">
        {/* Blurred blue call card */}
        <div className="absolute top-[40px] left-[20px] h-[586px] w-[326px] rounded-[78px] bg-[linear-gradient(180deg,#6fcdfb_0%,#86dcff_14%,#4aaef2_38%,#1d6fdc_62%,#0d2da8_82%,#17247f_100%)] blur-[9px]" />
        <div className="absolute top-[54px] left-[34px] h-[558px] w-[298px] rounded-[66px] bg-[radial-gradient(ellipse_at_50%_12%,rgba(140,230,255,0.85)_0%,rgba(140,230,255,0)_55%)] blur-[14px]" />

        {/* Name + timer */}
        <div className="absolute top-[100px] left-0 w-[366px] text-center text-[18px] leading-[24px] font-medium text-[#4f86c9]">
          sd assistant
        </div>
        <div className="absolute top-[132px] left-0 w-[366px] text-center text-[15px] leading-[20px] font-normal text-[#6aa6df]">
          {callStatus === "active"
            ? formatCallDuration(elapsedSeconds)
            : callStatus === "connecting"
              ? "connecting…"
              : callStatus === "reconnecting"
                ? "reconnecting…"
                : wakeWordEnabled
                  ? 'say "Hey SD"'
                  : "00:00"}
        </div>

        {/* Live caption */}
        <div className="absolute top-[268px] left-[24px] w-[318px] text-center text-[24px] leading-[31px] font-medium tracking-[-0.2px] whitespace-pre-line text-white">
          {liveCaption}
        </div>

        {/* Orb (reactive subtle scale driven by live PCM audio amplitude) */}
        <button
          type="button"
          onClick={() => {
            if (callStatus === "idle") {
              void startSession();
            } else {
              audioRef.current?.interruptPlayback();
            }
          }}
          aria-label={
            callStatus === "idle"
              ? "Start SD Assistant voice call"
              : "Interrupt assistant audio"
          }
          style={{ transform: `scale(${orbScale.toFixed(3)})` }}
          className="absolute top-[428px] left-[120px] h-[130px] w-[130px] cursor-pointer rounded-full border-0 bg-[radial-gradient(circle_at_42%_38%,#5ee2ff_0%,#25b4f5_38%,#1470e0_68%,#0d3fb8_100%)] p-0 shadow-[0_0_40px_rgba(60,170,255,0.55)] blur-[1.5px] transition-transform duration-75 ease-out"
        />
        <div className="pointer-events-none absolute top-[452px] left-[150px] h-[60px] w-[70px] rounded-full bg-[radial-gradient(circle,rgba(190,245,255,0.75)_0%,rgba(190,245,255,0)_70%)] blur-[6px]" />

        {/* Sensitive Action Confirmation Card */}
        {pendingConfirmation && (
          <div className="absolute right-[32px] bottom-[172px] left-[32px] z-20 rounded-[26px] border border-white/30 bg-[#0d2369]/90 p-4 text-white shadow-xl backdrop-blur-md">
            <p className="text-[11px] font-semibold tracking-wider text-[#86dcff] uppercase">
              Boss Confirmation Required
            </p>
            <p className="mt-1 text-[13px] leading-snug font-medium">
              {formatConfirmationSummary(pendingConfirmation)}
            </p>
            <div className="mt-3 flex gap-2">
              <button
                type="button"
                onClick={() => void handleConfirmSensitiveTool(false)}
                className="flex-1 cursor-pointer rounded-xl bg-white/15 py-2 text-[12px] font-semibold text-white transition hover:bg-white/25"
              >
                Cancel
              </button>
              <button
                type="button"
                onClick={() => void handleConfirmSensitiveTool(true)}
                className="flex-1 cursor-pointer rounded-xl bg-[#4aaef2] py-2 text-[12px] font-semibold text-white transition hover:bg-[#5ec0ff]"
              >
                Approve
              </button>
            </div>
          </div>
        )}

        {/* Bottom control bar */}
        <div className="absolute top-[652px] left-[32px] h-[90px] w-[302px] rounded-[45px] bg-[#e7ebf3]" />

        {/* Mute */}
        <button
          type="button"
          onClick={handleToggleMute}
          aria-label={isMuted ? "Unmute microphone" : "Mute microphone"}
          className={`absolute top-[659px] left-[38px] flex h-[76px] w-[76px] cursor-pointer items-center justify-center rounded-full border-0 p-0 transition active:scale-95 ${
            isMuted ? "bg-[#cfd8ea]" : "bg-[#e3e7f0]"
          }`}
        >
          <svg
            aria-hidden="true"
            width="30"
            height="30"
            viewBox="0 0 24 24"
            fill="none"
            stroke={isMuted ? "#d94857" : "#586178"}
            strokeWidth="1.8"
            strokeLinecap="round"
            strokeLinejoin="round"
          >
            <path d="M9 9.3V6a3 3 0 0 1 5.9-.8" />
            <path d="M15 9.5V11a3 3 0 0 1-4.6 2.5" />
            <path d="M5.5 11a6.5 6.5 0 0 0 10.2 5.3" />
            <path d="M18.5 11a6.5 6.5 0 0 1-.6 2.7" />
            <path d="M12 17.5V21" />
            <path d="M9 21h6" />
            <path d="M3.5 3.5l17 17" />
          </svg>
        </button>

        {/* End / Start Call */}
        <button
          type="button"
          onClick={handleToggleCall}
          aria-label={isCallActive ? "End call" : "Start call"}
          className="absolute top-[668px] left-[136px] flex h-[86px] w-[86px] cursor-pointer items-center justify-center rounded-full border-0 bg-[linear-gradient(180deg,#ff7a52_0%,#f0566a_100%)] p-0 shadow-[0_8px_18px_rgba(240,86,90,0.35)] transition active:scale-95"
        >
          <svg aria-hidden="true" width="34" height="34" viewBox="0 0 24 24" fill="#ffffff">
            <path d="M12 9c-2.3 0-4.5.4-6.4 1.2-.9.4-1.4 1.3-1.4 2.2v1.3c0 .7.8 1.2 1.5.9l2.6-1.1c.5-.2.8-.7.8-1.2v-.9c1.5-.4 3.1-.4 4.6 0v.9c0 .5.3 1 .8 1.2l2.6 1.1c.7.3 1.5-.2 1.5-.9v-1.3c0-.9-.5-1.8-1.4-2.2C16.5 9.4 14.3 9 12 9z" />
          </svg>
        </button>

        {/* Keypad (opens Android Kotlin ZIP + Voice + Memory + Tools sheet) */}
        <button
          type="button"
          onClick={() => setDrawerOpen(true)}
          aria-label="Open keypad"
          className="absolute top-[659px] left-[244px] flex h-[76px] w-[76px] cursor-pointer items-center justify-center rounded-full border-0 bg-[#e3e7f0] p-0 transition active:scale-95"
        >
          <svg aria-hidden="true" width="30" height="34" viewBox="0 0 30 34" fill="#4d5575">
            <circle cx="5" cy="5" r="3.2" />
            <circle cx="15" cy="5" r="3.2" />
            <circle cx="25" cy="5" r="3.2" />
            <circle cx="5" cy="14" r="3.2" />
            <circle cx="15" cy="14" r="3.2" />
            <circle cx="25" cy="14" r="3.2" />
            <circle cx="5" cy="23" r="3.2" />
            <circle cx="15" cy="23" r="3.2" />
            <circle cx="25" cy="23" r="3.2" />
          </svg>
        </button>

        {/* Slide-up Controls & Android Kotlin ZIP Sheet */}
        <KeypadDrawer
          open={drawerOpen}
          onClose={() => setDrawerOpen(false)}
          voices={voices}
          selectedVoice={selectedVoice}
          onSelectVoice={setSelectedVoice}
          languageMode={languageMode}
          onSelectLanguageMode={setLanguageMode}
          wakeWordEnabled={wakeWordEnabled}
          wakeWordSupported={wakeWordSupported}
          onToggleWakeWord={setWakeWordEnabled}
          memory={memory}
          isSummarizing={isSummarizing}
          onSummarizeMemory={handleSummarizeMemory}
          onDeleteTurn={handleDeleteTurn}
          onClearMemory={handleClearMemory}
          toolLogs={toolLogs}
          deviceState={deviceState}
          isConnected={callStatus === "active"}
          onSendTextCommand={handleSendTextCommand}
        />
      </div>
    </div>
  );
}
