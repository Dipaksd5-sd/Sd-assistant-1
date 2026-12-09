import { useCallback, useEffect, useRef, useState } from "react";
import { AudioStreamManager } from "./audio/AudioStreamManager";
import { WakeWordListener } from "./audio/WakeWordListener";
import {
  DrawerTab,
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
  clearLongTermMemories,
  deleteLongTermFactById,
  forgetLongTermFact,
  loadMemory,
  LongTermMemoryCategory,
  PersistentMemoryState,
  recordTempContext,
  rememberLongTermFact,
  saveMemory,
  summarizeMemoryWithGemini,
  updateLongTermFact,
} from "./services/memoryStore";
import {
  deleteWorkspaceFileOnServer,
  generateWorkspaceItemViaApi,
  ImageGenerationNotice,
  loadWorkspaceItems,
  requestImageGenerationViaApi,
  saveManualWorkspaceFileViaApi,
  saveWorkspaceItems,
  shareWorkspaceItemNatively,
  WorkspaceFileType,
  WorkspaceItem,
} from "./services/workspaceStore";
import {
  deleteOwnerVoiceProfile,
  loadOwnerVoiceProfile,
  LocalOwnerVoiceProfile,
  OWNER_DISPLAY_NAME,
  saveOwnerVoiceProfile,
  SpeakerVerificationOutcome,
} from "./services/speakerProfileStore";
import {
  BackgroundVoiceVerifier,
  classifyToolCategory,
  evaluateSmartPrivacyAccess,
  mapVerificationToAccessState,
  OWNER_PRIVATE_REFUSAL_MESSAGE,
  PrivacyAccessState,
} from "./services/privacyAccessController";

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
  const [liveCaption, setLiveCaption] = useState(
    "“Hello Boss!\nTap call to talk…”"
  );
  const [orbScale, setOrbScale] = useState(1);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [drawerTab, setDrawerTab] = useState<DrawerTab>("workspace");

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

  // Smart 3-tier memory & device tools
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

  // Separate persistent AI Workspace state (isolated from Long-Term User Memory)
  const [workspaceItems, setWorkspaceItems] = useState<WorkspaceItem[]>(() =>
    loadWorkspaceItems()
  );
  const [activeWorkspaceId, setActiveWorkspaceId] = useState<string | null>(
    () => loadWorkspaceItems()[0]?.id ?? null
  );
  const [isGeneratingWorkspace, setIsGeneratingWorkspace] = useState(false);
  const [imageNotice, setImageNotice] = useState<ImageGenerationNotice | null>(
    null
  );

  // Dipak local speaker verification profile & status
  const [ownerVoiceProfile, setOwnerVoiceProfile] =
    useState<LocalOwnerVoiceProfile | null>(() => loadOwnerVoiceProfile());
  const [fallbackOwnerUnlocked, setFallbackOwnerUnlocked] = useState(false);
  const [speakerVerification, setSpeakerVerification] =
    useState<SpeakerVerificationOutcome>(() => {
      const existing = loadOwnerVoiceProfile();
      return existing
        ? {
            status: "INSUFFICIENT_AUDIO",
            ownerName: existing.ownerName,
            similarityScore: null,
            threshold: existing.configuredThreshold,
            qualityReport: null,
            message: `Background Voice ID ready for ${existing.ownerName}. Normal conversation works for everyone; private data locks until owner is verified.`,
            checkedAt: Date.now(),
          }
        : {
            status: "NOT_ENROLLED",
            ownerName: OWNER_DISPLAY_NAME,
            similarityScore: null,
            threshold: 0.72,
            qualityReport: null,
            message: `Enroll ${OWNER_DISPLAY_NAME}'s voice (5–10 samples) to protect private data & owner commands.`,
            checkedAt: Date.now(),
          };
    });
  const [privacyAccessState, setPrivacyAccessState] =
    useState<PrivacyAccessState>(() =>
      loadOwnerVoiceProfile() ? "INSUFFICIENT_AUDIO" : "VERIFICATION_UNAVAILABLE"
    );

  // Mutable refs to prevent stale closures inside WebSocket & onaudioprocess callbacks
  const wsRef = useRef<WebSocket | null>(null);
  const audioRef = useRef<AudioStreamManager | null>(null);
  const wakeWordRef = useRef<WakeWordListener | null>(null);
  const bgVoiceVerifierRef = useRef<BackgroundVoiceVerifier>(
    new BackgroundVoiceVerifier()
  );
  const userStoppedRef = useRef(false);
  const reconnectAttemptsRef = useRef(0);
  const reconnectTimerRef = useRef<number | null>(null);
  const inputTranscriptBufRef = useRef("");
  const outputTranscriptBufRef = useRef("");
  const memoryRef = useRef(memory);
  const workspaceRef = useRef(workspaceItems);
  const activeWorkspaceIdRef = useRef(activeWorkspaceId);
  const deviceStateRef = useRef(deviceState);
  const selectedVoiceRef = useRef(selectedVoice);
  const languageModeRef = useRef(languageMode);
  const ownerVoiceProfileRef = useRef(ownerVoiceProfile);
  const speakerVerificationRef = useRef(speakerVerification);
  const privacyAccessStateRef = useRef(privacyAccessState);
  const fallbackOwnerUnlockedRef = useRef(fallbackOwnerUnlocked);

  useEffect(() => {
    ownerVoiceProfileRef.current = ownerVoiceProfile;
  }, [ownerVoiceProfile]);

  useEffect(() => {
    speakerVerificationRef.current = speakerVerification;
  }, [speakerVerification]);

  useEffect(() => {
    privacyAccessStateRef.current = privacyAccessState;
  }, [privacyAccessState]);

  useEffect(() => {
    fallbackOwnerUnlockedRef.current = fallbackOwnerUnlocked;
  }, [fallbackOwnerUnlocked]);

  useEffect(() => {
    memoryRef.current = memory;
  }, [memory]);

  useEffect(() => {
    workspaceRef.current = workspaceItems;
  }, [workspaceItems]);

  useEffect(() => {
    activeWorkspaceIdRef.current = activeWorkspaceId;
  }, [activeWorkspaceId]);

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

  const upsertWorkspaceItem = useCallback((item: WorkspaceItem) => {
    setWorkspaceItems((prev) => {
      const next = [item, ...prev.filter((i) => i.id !== item.id)];
      saveWorkspaceItems(next);
      return next;
    });
    setActiveWorkspaceId(item.id);
  }, []);

  const handleGenerateWorkspaceContent = useCallback(
    async (
      request: string,
      title: string,
      fileType: WorkspaceFileType,
      description?: string
    ) => {
      setIsGeneratingWorkspace(true);
      try {
        const created = await generateWorkspaceItemViaApi({
          request,
          title,
          fileType,
          description,
        });
        upsertWorkspaceItem(created);
        return created;
      } finally {
        setIsGeneratingWorkspace(false);
      }
    },
    [upsertWorkspaceItem]
  );

  const handleSaveWorkspaceEdits = useCallback(
    async (item: WorkspaceItem, newTitle: string, newContent: string) => {
      const saved = await saveManualWorkspaceFileViaApi({
        id: item.id,
        title: newTitle,
        content: newContent,
        fileType: item.fileType,
        description: item.description,
        previousFileName: item.fileName,
      });
      upsertWorkspaceItem({ ...saved, createdAt: item.createdAt });
    },
    [upsertWorkspaceItem]
  );

  const handleDeleteWorkspaceItem = useCallback(async (item: WorkspaceItem) => {
    await deleteWorkspaceFileOnServer(item.fileName);
    setWorkspaceItems((prev) => {
      const remaining = prev.filter((i) => i.id !== item.id);
      saveWorkspaceItems(remaining);
      if (activeWorkspaceIdRef.current === item.id) {
        setActiveWorkspaceId(remaining[0]?.id ?? null);
      }
      return remaining;
    });
  }, []);

  const handleGenerateImage = useCallback(
    async (promptRequest: string) => {
      setIsGeneratingWorkspace(true);
      try {
        const notice = await requestImageGenerationViaApi(promptRequest);
        setImageNotice(notice);
        if (notice.configured && notice.item) {
          upsertWorkspaceItem(notice.item);
        }
        return notice;
      } finally {
        setIsGeneratingWorkspace(false);
      }
    },
    [upsertWorkspaceItem]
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
      result: {
        success: boolean;
        message: string;
        data?: Record<string, unknown>;
      }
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
      // Temporary device readings like battery go ONLY to auto-expiring Temporary Context
      if (call.name === "getBatteryInfo") {
        setMemory((prev) =>
          recordTempContext(prev, "battery_status", result.message)
        );
      } else {
        appendMemoryTurn("tool", `${call.name}: ${result.message}`);
      }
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

      // Extract ONLY durable long-term facts (excluding temporary device info) after call ends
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

  const handleToolCallExecution = useCallback(
    async (call: ToolCallPayload) => {
      const args = call.args ?? {};

      // Central Smart Privacy Access enforcement whenever Dipak's Voice ID is enrolled
      const hasProfile = ownerVoiceProfileRef.current !== null;
      if (hasProfile) {
        const category = classifyToolCategory(
          call.name,
          typeof args.scope === "string" ? args.scope : undefined
        );
        const decision = evaluateSmartPrivacyAccess(
          category,
          privacyAccessStateRef.current,
          fallbackOwnerUnlockedRef.current
        );
        if (!decision.allowed) {
          sendToolResponseToServer(call, {
            success: false,
            message:
              decision.politeRefusalMessage ?? OWNER_PRIVATE_REFUSAL_MESSAGE,
            data: {
              accessState: decision.accessState,
              requiresDeviceAuth: decision.requiresDeviceAuth,
            },
          });
          return;
        }
      }

      // Dynamic Owner-Private Context Retrieval (Dipak-only when enrolled)
      if (call.name === "getOwnerPrivateContext") {
        const scopeArg = String(args.scope ?? "all").toLowerCase();
        const mem = memoryRef.current;
        const parts: string[] = [];

        if (scopeArg === "memory" || scopeArg === "all") {
          if (mem.longTerm.length > 0) {
            parts.push(
              `DIPAK LONG-TERM MEMORIES:\n${mem.longTerm
                .map((m) => `- [${m.category}/${m.key}]: ${m.fact}`)
                .join("\n")}`
            );
          }
          if (mem.preferences.length > 0) {
            parts.push(
              `DIPAK PREFERENCES:\n${mem.preferences.map((p) => `- ${p}`).join("\n")}`
            );
          }
        }
        if (scopeArg === "history" || scopeArg === "all") {
          const recent = mem.turns
            .slice(-10)
            .map((t) => `${t.role === "user" ? "Dipak" : "SD"}: ${t.text}`)
            .join("\n");
          if (mem.summary || recent) {
            parts.push(
              `PRIVATE CONVERSATION HISTORY:\n${[mem.summary, recent]
                .filter(Boolean)
                .join("\n")}`
            );
          }
        }
        if (scopeArg === "files" || scopeArg === "all") {
          const files = workspaceRef.current.slice(0, 8);
          if (files.length > 0) {
            parts.push(
              `DIPAK PRIVATE WORKSPACE FILES:\n${files
                .map((f) => `- ${f.title} (${f.fileName})`)
                .join("\n")}`
            );
          }
        }

        sendToolResponseToServer(call, {
          success: true,
          message:
            parts.join("\n\n") ||
            `Owner verified (${OWNER_DISPLAY_NAME}). No saved items matched that private category yet.`,
          data: { accessState: privacyAccessStateRef.current },
        });
        return;
      }

      // Smart Memory Voice Tools
      if (call.name === "rememberFact") {
        const res = rememberLongTermFact(
          memoryRef.current,
          String(args.key ?? ""),
          (String(args.category ?? "preference") as LongTermMemoryCategory),
          String(args.fact ?? ""),
          true
        );
        setMemory(res.state);
        sendToolResponseToServer(call, {
          success: res.saved,
          message: res.message,
        });
        return;
      }

      if (call.name === "updateMemory") {
        const res = updateLongTermFact(
          memoryRef.current,
          String(args.key ?? ""),
          String(args.newFact ?? "")
        );
        setMemory(res.state);
        sendToolResponseToServer(call, {
          success: res.updated,
          message: res.message,
        });
        return;
      }

      if (call.name === "forgetFact") {
        const res = forgetLongTermFact(
          memoryRef.current,
          String(args.query ?? "")
        );
        setMemory(res.state);
        sendToolResponseToServer(call, {
          success: res.deletedCount > 0,
          message: res.message,
        });
        return;
      }

      // AI Workspace Voice Tools
      if (call.name === "generateWorkspaceContent") {
        try {
          setDrawerTab("workspace");
          setDrawerOpen(true);
          const created = await handleGenerateWorkspaceContent(
            String(args.request ?? ""),
            String(args.title ?? "SD Output"),
            (String(args.fileType ?? "prompt") as WorkspaceFileType),
            typeof args.description === "string" ? args.description : undefined
          );
          sendToolResponseToServer(call, {
            success: true,
            message: `Generated ${created.fileName} and opened it in AI Workspace ready to copy, download, or share.`,
            data: { fileName: created.fileName, title: created.title },
          });
        } catch (err) {
          sendToolResponseToServer(call, {
            success: false,
            message:
              err instanceof Error ? err.message : "Failed to generate file.",
          });
        }
        return;
      }

      if (call.name === "saveToWorkspace") {
        try {
          const saved = await saveManualWorkspaceFileViaApi({
            title: String(args.title ?? "Saved Prompt"),
            content: String(args.content ?? ""),
            fileType: String(args.fileType ?? "prompt"),
          });
          upsertWorkspaceItem(saved);
          setDrawerTab("workspace");
          setDrawerOpen(true);
          sendToolResponseToServer(call, {
            success: true,
            message: `Saved "${saved.title}" as real file ${saved.fileName} in AI Workspace.`,
          });
        } catch (err) {
          sendToolResponseToServer(call, {
            success: false,
            message:
              err instanceof Error ? err.message : "Failed to save to workspace.",
          });
        }
        return;
      }

      if (call.name === "openWorkspaceItem") {
        const q = String(args.query ?? "").trim().toLowerCase();
        const list = workspaceRef.current;
        const found = !q
          ? list[0]
          : list.find(
              (item) =>
                item.title.toLowerCase().includes(q) ||
                item.fileName.toLowerCase().includes(q) ||
                item.fileType.toLowerCase().includes(q)
            ) ?? list[0];

        if (!found) {
          sendToolResponseToServer(call, {
            success: false,
            message: "No saved files exist in AI Workspace yet.",
          });
          return;
        }
        setActiveWorkspaceId(found.id);
        setDrawerTab("workspace");
        setDrawerOpen(true);
        sendToolResponseToServer(call, {
          success: true,
          message: `Opened "${found.title}" (${found.fileName}) in AI Workspace.`,
        });
        return;
      }

      if (call.name === "shareWorkspaceItem") {
        const q = String(args.query ?? "").trim().toLowerCase();
        const list = workspaceRef.current;
        const target = !q
          ? list.find((i) => i.id === activeWorkspaceIdRef.current) ?? list[0]
          : list.find(
              (item) =>
                item.title.toLowerCase().includes(q) ||
                item.fileName.toLowerCase().includes(q)
            ) ?? list[0];

        if (!target) {
          sendToolResponseToServer(call, {
            success: false,
            message: "No generated file available to share in AI Workspace.",
          });
          return;
        }
        const shared = await shareWorkspaceItemNatively(target);
        sendToolResponseToServer(call, {
          success: shared.ok,
          message: shared.message,
        });
        return;
      }

      if (call.name === "generateImageAsset") {
        try {
          setDrawerTab("workspace");
          setDrawerOpen(true);
          const notice = await handleGenerateImage(
            String(args.promptRequest ?? "")
          );
          sendToolResponseToServer(call, {
            success: notice.configured,
            message: notice.message,
            data: {
              configured: notice.configured,
              refinedPrompt: notice.refinedPrompt,
            },
          });
        } catch (err) {
          sendToolResponseToServer(call, {
            success: false,
            message:
              err instanceof Error ? err.message : "Image generation error.",
          });
        }
        return;
      }

      // Existing 13 Native Android Device Tools (preserved untouched)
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
    },
    [
      handleGenerateImage,
      handleGenerateWorkspaceContent,
      sendToolResponseToServer,
      upsertWorkspaceItem,
    ]
  );

  const startSession = useCallback(async () => {
    wakeWordRef.current?.stop();
    userStoppedRef.current = false;
    setCallStatus("connecting");
    setLiveCaption("“Connecting to\nSD Assistant…”");

    const audioManager = new AudioStreamManager();
    audioRef.current = audioManager;
    audioManager.setMuted(isMuted);
    bgVoiceVerifierRef.current.reset();
    if (ownerVoiceProfileRef.current) {
      setPrivacyAccessState("INSUFFICIENT_AUDIO");
    } else {
      setPrivacyAccessState("VERIFICATION_UNAVAILABLE");
    }

    const micOk = await audioManager.start({
      onPcm16Base64: (base64) => {
        const ws = wsRef.current;
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: "audio", data: base64 }));
        }
      },
      onLocalPcm16Float: (samples16k) => {
        // Automatic background Voice ID without interrupting conversation or opening a separate screen
        bgVoiceVerifierRef.current.pushChunk(
          samples16k,
          ownerVoiceProfileRef.current,
          privacyAccessStateRef.current,
          (outcome, nextAccessState) => {
            setSpeakerVerification(outcome);
            setPrivacyAccessState(nextAccessState);
          }
        );
      },
      onAmplitude: (level) => {
        setOrbScale(1 + Math.min(0.22, level * 0.65));
      },
      onLocalInterruption: () => {
        setLiveCaption("“Listening…”");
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
      // Smart Privacy Access: When Dipak's Voice ID is enrolled, NEVER pre-load private memories
      // into the static session prompt — fetch dynamically via getOwnerPrivateContext so
      // mid-conversation speaker switches immediately lock private data.
      const preLoadPrivateMemory = ownerVoiceProfileRef.current === null;

      const mem = memoryRef.current;
      const recentContext = preLoadPrivateMemory
        ? mem.turns
            .slice(-8)
            .map((t) => `${t.role === "user" ? "Boss" : "SD"}: ${t.text}`)
            .join("\n")
        : "";
      const combinedSummary = preLoadPrivateMemory
        ? [mem.summary, recentContext].filter(Boolean).join("\n\n")
        : "";

      ws.send(
        JSON.stringify({
          type: "start",
          voiceName: selectedVoiceRef.current || undefined,
          languageMode: languageModeRef.current,
          memorySummary: combinedSummary,
          preferences: preLoadPrivateMemory ? mem.preferences : [],
          longTermMemories: preLoadPrivateMemory
            ? mem.longTerm.map((m) => ({
                key: m.key,
                category: m.category,
                fact: m.fact,
              }))
            : [],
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
            await handleToolCallExecution(call);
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
  }, [flushTranscriptBuffers, handleToolCallExecution, isMuted, stopSession]);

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

  const handleAddLongTermMemory = (
    key: string,
    category: LongTermMemoryCategory,
    fact: string
  ) => {
    const res = rememberLongTermFact(memory, key, category, fact, true);
    setMemory(res.state);
    return { saved: res.saved, message: res.message };
  };

  const handleDeleteLongTermMemory = (id: string) => {
    setMemory((prev) => deleteLongTermFactById(prev, id));
  };

  const handleClearLongTermMemory = () => {
    setMemory((prev) => clearLongTermMemories(prev));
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
      {/* Screen only: no phone border, no status bar, no notch — UNCHANGED */}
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

        {/* Orb */}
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

        {/* Keypad (opens Toolbox with AI Workspace, Smart Memory, Voice, Tools, Android ZIP) */}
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

        {/* Slide-up Toolbox Sheet */}
        <KeypadDrawer
          open={drawerOpen}
          activeTab={drawerTab}
          onChangeTab={setDrawerTab}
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
          onAddLongTermMemory={handleAddLongTermMemory}
          onDeleteLongTermMemory={handleDeleteLongTermMemory}
          onClearLongTermMemory={handleClearLongTermMemory}
          onDeleteTurn={handleDeleteTurn}
          onClearMemory={handleClearMemory}
          toolLogs={toolLogs}
          deviceState={deviceState}
          isConnected={callStatus === "active"}
          onSendTextCommand={handleSendTextCommand}
          workspaceItems={workspaceItems}
          activeWorkspaceId={activeWorkspaceId}
          onSelectWorkspaceItem={setActiveWorkspaceId}
          isGeneratingWorkspace={isGeneratingWorkspace}
          onGenerateWorkspaceContent={async (req, title, type) => {
            await handleGenerateWorkspaceContent(req, title, type);
          }}
          onSaveWorkspaceEdits={handleSaveWorkspaceEdits}
          onDeleteWorkspaceItem={handleDeleteWorkspaceItem}
          imageNotice={imageNotice}
          onGenerateImage={async (req) => {
            await handleGenerateImage(req);
          }}
          ownerVoiceProfile={ownerVoiceProfile}
          speakerVerification={speakerVerification}
          privacyAccessState={privacyAccessState}
          fallbackOwnerUnlocked={fallbackOwnerUnlocked}
          onSaveOwnerVoiceProfile={(prof) => {
            saveOwnerVoiceProfile(prof);
            setOwnerVoiceProfile(prof);
            setPrivacyAccessState("VERIFIED_OWNER");
          }}
          onDeleteOwnerVoiceProfile={() => {
            deleteOwnerVoiceProfile();
            setOwnerVoiceProfile(null);
            setFallbackOwnerUnlocked(false);
            setPrivacyAccessState("VERIFICATION_UNAVAILABLE");
            setSpeakerVerification({
              status: "NOT_ENROLLED",
              ownerName: OWNER_DISPLAY_NAME,
              similarityScore: null,
              threshold: 0.72,
              qualityReport: null,
              message: `Owner voice profile for ${OWNER_DISPLAY_NAME} deleted.`,
              checkedAt: Date.now(),
            });
          }}
          onSpeakerVerificationResult={(res) => {
            setSpeakerVerification(res);
            setPrivacyAccessState(
              mapVerificationToAccessState(
                res,
                ownerVoiceProfileRef.current !== null
              )
            );
          }}
          onUpdateSpeakerThreshold={(threshold) => {
            setOwnerVoiceProfile((prev) => {
              if (!prev) return prev;
              const updated = {
                ...prev,
                configuredThreshold: threshold,
                updatedAt: Date.now(),
              };
              saveOwnerVoiceProfile(updated);
              return updated;
            });
          }}
          onToggleFallbackOwnerUnlock={setFallbackOwnerUnlocked}
        />
      </div>
    </div>
  );
}
