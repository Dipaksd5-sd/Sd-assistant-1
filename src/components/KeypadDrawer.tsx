import { useEffect, useState } from "react";
import {
  Brain,
  Check,
  Code2,
  Download,
  FileCode,
  FolderArchive,
  Send,
  Sliders,
  Sparkles,
  Trash2,
  Wrench,
  X,
} from "lucide-react";
import {
  PersistentMemoryState,
} from "../services/memoryStore";
import {
  SimulatedAndroidDeviceState,
  ToolExecutionLog,
} from "../services/browserToolExecutor";

export interface VoiceOption {
  id: string;
  displayName: string;
  description: string;
  gender: string;
  languageCode: string;
  accent: string;
}

export type LanguageMode = "auto" | "hindi" | "hinglish" | "english";

interface AndroidProjectFile {
  path: string;
  size: number;
}

interface KeypadDrawerProps {
  open: boolean;
  onClose: () => void;
  voices: VoiceOption[];
  selectedVoice: string;
  onSelectVoice: (voiceId: string) => void;
  languageMode: LanguageMode;
  onSelectLanguageMode: (mode: LanguageMode) => void;
  wakeWordEnabled: boolean;
  wakeWordSupported: boolean;
  onToggleWakeWord: (enabled: boolean) => void;
  memory: PersistentMemoryState;
  isSummarizing: boolean;
  onSummarizeMemory: () => void;
  onDeleteTurn: (id: string) => void;
  onClearMemory: () => void;
  toolLogs: ToolExecutionLog[];
  deviceState: SimulatedAndroidDeviceState;
  isConnected: boolean;
  onSendTextCommand: (text: string) => void;
}

type DrawerTab = "android" | "voice" | "memory" | "tools";

export function KeypadDrawer({
  open,
  onClose,
  voices,
  selectedVoice,
  onSelectVoice,
  languageMode,
  onSelectLanguageMode,
  wakeWordEnabled,
  wakeWordSupported,
  onToggleWakeWord,
  memory,
  isSummarizing,
  onSummarizeMemory,
  onDeleteTurn,
  onClearMemory,
  toolLogs,
  deviceState,
  isConnected,
  onSendTextCommand,
}: KeypadDrawerProps) {
  const [tab, setTab] = useState<DrawerTab>("android");
  const [androidFiles, setAndroidFiles] = useState<AndroidProjectFile[]>([]);
  const [buildNote, setBuildNote] = useState<string>("");
  const [selectedFilePath, setSelectedFilePath] = useState<string | null>(null);
  const [selectedFileContent, setSelectedFileContent] = useState<string>("");
  const [loadingFile, setLoadingFile] = useState(false);
  const [textInput, setTextInput] = useState("");

  useEffect(() => {
    if (!open || androidFiles.length > 0) return;
    fetch("/api/android-project/files")
      .then((r) => r.json())
      .then((data) => {
        setAndroidFiles(Array.isArray(data.files) ? data.files : []);
        setBuildNote(typeof data.buildNote === "string" ? data.buildNote : "");
      })
      .catch(() => {
        // ignore fetch error
      });
  }, [open, androidFiles.length]);

  const handleInspectFile = async (filePath: string) => {
    setSelectedFilePath(filePath);
    setLoadingFile(true);
    try {
      const res = await fetch(
        `/api/android-project/file?path=${encodeURIComponent(filePath)}`
      );
      const data = await res.json();
      setSelectedFileContent(
        typeof data.content === "string" ? data.content : ""
      );
    } catch {
      setSelectedFileContent("Failed to load file preview.");
    } finally {
      setLoadingFile(false);
    }
  };

  if (!open) return null;

  return (
    <div className="absolute inset-0 z-30 flex flex-col justify-end bg-[#0f1c2e]/40 backdrop-blur-sm">
      <div className="flex h-[670px] w-full flex-col rounded-t-[36px] bg-[#f4f7fc] text-[#17212e] shadow-[0_-16px_40px_rgba(13,45,168,0.18)]">
        {/* Header */}
        <div className="flex items-center justify-between border-b border-[#dde5f2] px-5 pt-4 pb-3">
          <div>
            <h2 className="text-[15px] font-semibold text-[#17212e]">
              SD Assistant Controls
            </h2>
            <p className="text-[11px] text-[#5e718c]">
              Android Kotlin Export, Voice, Memory &amp; Tools
            </p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close controls"
            className="flex h-8 w-8 cursor-pointer items-center justify-center rounded-full bg-[#e3e9f4] text-[#4d5575] transition hover:bg-[#d5dfef]"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {/* Tabs */}
        <div className="grid grid-cols-4 gap-1 border-b border-[#dde5f2] bg-[#ebf0f9] p-1.5">
          {(
            [
              { id: "android", label: "Android", icon: FolderArchive },
              { id: "voice", label: "Voice", icon: Sliders },
              { id: "memory", label: "Memory", icon: Brain },
              { id: "tools", label: "Tools", icon: Wrench },
            ] as const
          ).map(({ id, label, icon: Icon }) => {
            const active = tab === id;
            return (
              <button
                key={id}
                type="button"
                onClick={() => setTab(id)}
                className={`flex cursor-pointer flex-col items-center justify-center gap-0.5 rounded-2xl py-2 text-[11px] font-medium transition ${
                  active
                    ? "bg-white text-[#1d6fdc] shadow-sm"
                    : "text-[#586780] hover:text-[#17212e]"
                }`}
              >
                <Icon className="h-3.5 w-3.5" />
                {label}
              </button>
            );
          })}
        </div>

        {/* Content */}
        <div className="flex-1 overflow-y-auto px-4 py-3">
          {tab === "android" && (
            <div className="space-y-3">
              <div className="rounded-2xl bg-gradient-to-br from-[#1d6fdc] to-[#0d2da8] p-4 text-white shadow-sm">
                <div className="flex items-start justify-between gap-2">
                  <div>
                    <p className="text-[13px] font-semibold">
                      Native Android Kotlin Project
                    </p>
                    <p className="mt-0.5 text-[11px] text-white/80">
                      Clean Architecture + MVVM • {androidFiles.length} files
                      ready for Android Studio &amp; Termux
                    </p>
                  </div>
                  <Code2 className="h-5 w-5 shrink-0 text-[#86dcff]" />
                </div>
                <a
                  href="/api/android-project.zip"
                  download="SD-Assistant-Android.zip"
                  className="mt-3 flex w-full items-center justify-center gap-2 rounded-xl bg-white py-2.5 text-[12px] font-semibold text-[#0d2da8] shadow-sm transition hover:bg-[#eef5ff]"
                >
                  <Download className="h-4 w-4" />
                  Download SD-Assistant-Android.zip
                </a>
              </div>

              {buildNote && (
                <p className="rounded-xl border border-[#d6e2f5] bg-white px-3 py-2 text-[11px] leading-relaxed text-[#4f607a]">
                  {buildNote}
                </p>
              )}

              {selectedFilePath ? (
                <div className="space-y-2">
                  <div className="flex items-center justify-between">
                    <button
                      type="button"
                      onClick={() => setSelectedFilePath(null)}
                      className="cursor-pointer text-[11px] font-semibold text-[#1d6fdc]"
                    >
                      &larr; Back to files
                    </button>
                    <span className="max-w-[200px] truncate text-[10px] font-medium text-[#5e718c]">
                      {selectedFilePath}
                    </span>
                  </div>
                  <pre className="max-h-[340px] overflow-auto rounded-xl bg-[#141a26] p-3 text-[10px] leading-relaxed text-[#dce7ff]">
                    {loadingFile ? "Loading..." : selectedFileContent}
                  </pre>
                </div>
              ) : (
                <div className="space-y-1.5">
                  <p className="text-[11px] font-semibold tracking-wide text-[#5e718c] uppercase">
                    Included Source Files
                  </p>
                  {androidFiles.map((file) => (
                    <button
                      key={file.path}
                      type="button"
                      onClick={() => handleInspectFile(file.path)}
                      className="flex w-full cursor-pointer items-center justify-between rounded-xl border border-[#e0e8f5] bg-white px-3 py-2 text-left transition hover:border-[#4aaef2]"
                    >
                      <span className="flex min-w-0 items-center gap-2">
                        <FileCode className="h-3.5 w-3.5 shrink-0 text-[#1d6fdc]" />
                        <span className="truncate text-[11px] font-medium text-[#1e2c40]">
                          {file.path}
                        </span>
                      </span>
                      <span className="ml-2 shrink-0 text-[10px] text-[#7a8ca6]">
                        {(file.size / 1024).toFixed(1)} KB
                      </span>
                    </button>
                  ))}
                </div>
              )}
            </div>
          )}

          {tab === "voice" && (
            <div className="space-y-4">
              {/* Language */}
              <div>
                <p className="mb-1.5 text-[11px] font-semibold tracking-wide text-[#5e718c] uppercase">
                  Language Mode
                </p>
                <div className="grid grid-cols-2 gap-1.5">
                  {(
                    [
                      { id: "auto", label: "Auto (Hi / En)" },
                      { id: "hinglish", label: "Hinglish" },
                      { id: "hindi", label: "Hindi" },
                      { id: "english", label: "English" },
                    ] as const
                  ).map((item) => (
                    <button
                      key={item.id}
                      type="button"
                      onClick={() => onSelectLanguageMode(item.id)}
                      className={`cursor-pointer rounded-xl border px-3 py-2 text-[12px] font-medium transition ${
                        languageMode === item.id
                          ? "border-[#1d6fdc] bg-[#e7f1ff] text-[#1d6fdc]"
                          : "border-[#dde5f2] bg-white text-[#33445c]"
                      }`}
                    >
                      {item.label}
                    </button>
                  ))}
                </div>
              </div>

              {/* Wake Word */}
              <div className="flex items-center justify-between rounded-2xl border border-[#dde5f2] bg-white p-3">
                <div>
                  <p className="text-[12px] font-semibold text-[#17212e]">
                    Wake Word (&ldquo;Hey SD&rdquo; / &ldquo;SD&rdquo;)
                  </p>
                  <p className="text-[10px] text-[#5e718c]">
                    {wakeWordSupported
                      ? "Listens locally in standby to start a live call"
                      : "Browser speech recognition unavailable; full native engine in Android APK"}
                  </p>
                </div>
                <button
                  type="button"
                  disabled={!wakeWordSupported}
                  onClick={() => onToggleWakeWord(!wakeWordEnabled)}
                  className={`h-6 w-11 shrink-0 cursor-pointer rounded-full p-0.5 transition disabled:opacity-40 ${
                    wakeWordEnabled ? "bg-[#1d6fdc]" : "bg-[#cbd5e1]"
                  }`}
                >
                  <div
                    className={`h-5 w-5 rounded-full bg-white shadow transition-transform ${
                      wakeWordEnabled ? "translate-x-5" : "translate-x-0"
                    }`}
                  />
                </button>
              </div>

              {/* Flexible Voice Selection */}
              <div>
                <p className="mb-1 text-[11px] font-semibold tracking-wide text-[#5e718c] uppercase">
                  Flexible Voice Configuration
                </p>
                <p className="mb-2 text-[10px] text-[#667892]">
                  No forced gender identity — leave Default or pick any Gemini
                  Live voice. Applies on next call.
                </p>
                <div className="space-y-1.5">
                  <button
                    type="button"
                    onClick={() => onSelectVoice("")}
                    className={`flex w-full cursor-pointer items-center justify-between rounded-xl border px-3 py-2 text-left ${
                      selectedVoice === ""
                        ? "border-[#1d6fdc] bg-[#e7f1ff]"
                        : "border-[#dde5f2] bg-white"
                    }`}
                  >
                    <div>
                      <p className="text-[12px] font-semibold text-[#17212e]">
                        Default (Unforced)
                      </p>
                      <p className="text-[10px] text-[#5e718c]">
                        Uses Gemini Live default voice configuration
                      </p>
                    </div>
                    {selectedVoice === "" && (
                      <Check className="h-4 w-4 text-[#1d6fdc]" />
                    )}
                  </button>

                  {voices.map((v) => (
                    <button
                      key={v.id}
                      type="button"
                      onClick={() => onSelectVoice(v.id)}
                      className={`flex w-full cursor-pointer items-center justify-between rounded-xl border px-3 py-2 text-left ${
                        selectedVoice === v.id
                          ? "border-[#1d6fdc] bg-[#e7f1ff]"
                          : "border-[#dde5f2] bg-white"
                      }`}
                    >
                      <div className="min-w-0 pr-2">
                        <p className="truncate text-[12px] font-semibold text-[#17212e]">
                          {v.displayName}
                        </p>
                        <p className="truncate text-[10px] text-[#5e718c]">
                          {v.description || v.accent || v.languageCode}
                        </p>
                      </div>
                      {selectedVoice === v.id && (
                        <Check className="h-4 w-4 shrink-0 text-[#1d6fdc]" />
                      )}
                    </button>
                  ))}
                </div>
              </div>
            </div>
          )}

          {tab === "memory" && (
            <div className="space-y-3">
              <div className="rounded-2xl border border-[#dde5f2] bg-white p-3">
                <div className="flex items-center justify-between">
                  <p className="text-[11px] font-semibold tracking-wide text-[#5e718c] uppercase">
                    Session Memory Summary
                  </p>
                  <button
                    type="button"
                    disabled={isSummarizing || memory.turns.length === 0}
                    onClick={onSummarizeMemory}
                    className="flex cursor-pointer items-center gap-1 rounded-lg bg-[#e7f1ff] px-2.5 py-1 text-[10px] font-semibold text-[#1d6fdc] disabled:opacity-40"
                  >
                    <Sparkles className="h-3 w-3" />
                    {isSummarizing ? "Updating..." : "Summarize"}
                  </button>
                </div>
                <p className="mt-2 text-[12px] leading-relaxed text-[#25364d]">
                  {memory.summary ||
                    "No memory summary saved yet. Start a conversation and SD Assistant will remember useful context across sessions."}
                </p>
                {memory.preferences.length > 0 && (
                  <div className="mt-2.5 flex flex-wrap gap-1">
                    {memory.preferences.map((pref, i) => (
                      <span
                        key={i}
                        className="rounded-lg bg-[#eef4ff] px-2 py-0.5 text-[10px] font-medium text-[#1d6fdc]"
                      >
                        {pref}
                      </span>
                    ))}
                  </div>
                )}
              </div>

              <div className="flex items-center justify-between">
                <p className="text-[11px] font-semibold tracking-wide text-[#5e718c] uppercase">
                  Saved Turns ({memory.turns.length})
                </p>
                {memory.turns.length > 0 && (
                  <button
                    type="button"
                    onClick={onClearMemory}
                    className="flex cursor-pointer items-center gap-1 text-[11px] font-medium text-[#e04f5f]"
                  >
                    <Trash2 className="h-3 w-3" />
                    Clear Memory
                  </button>
                )}
              </div>

              {memory.turns.length === 0 ? (
                <p className="rounded-xl border border-dashed border-[#cbd5e1] p-4 text-center text-[11px] text-[#6d7f99]">
                  Conversation history will appear here automatically.
                </p>
              ) : (
                <div className="space-y-1.5">
                  {[...memory.turns].reverse().map((turn) => (
                    <div
                      key={turn.id}
                      className="flex items-start justify-between gap-2 rounded-xl border border-[#e2e9f5] bg-white p-2.5"
                    >
                      <div className="min-w-0">
                        <span className="text-[10px] font-semibold uppercase text-[#1d6fdc]">
                          {turn.role === "user"
                            ? "Boss"
                            : turn.role === "tool"
                              ? "Device Tool"
                              : "SD Assistant"}
                        </span>
                        <p className="mt-0.5 text-[11px] leading-snug text-[#25364d]">
                          {turn.text}
                        </p>
                      </div>
                      <button
                        type="button"
                        onClick={() => onDeleteTurn(turn.id)}
                        aria-label="Delete conversation turn"
                        className="shrink-0 cursor-pointer p-1 text-[#8da0ba] hover:text-[#e04f5f]"
                      >
                        <Trash2 className="h-3 w-3" />
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}

          {tab === "tools" && (
            <div className="space-y-3">
              {/* Quick text command during live session */}
              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  if (!textInput.trim() || !isConnected) return;
                  onSendTextCommand(textInput.trim());
                  setTextInput("");
                }}
                className="flex gap-1.5"
              >
                <input
                  type="text"
                  value={textInput}
                  onChange={(e) => setTextInput(e.target.value)}
                  disabled={!isConnected}
                  placeholder={
                    isConnected
                      ? 'Send text command (e.g. "Battery check karo")'
                      : "Start call first to send commands"
                  }
                  className="flex-1 rounded-xl border border-[#d6e2f5] bg-white px-3 py-2 text-[12px] text-[#17212e] outline-none focus:border-[#1d6fdc] disabled:opacity-50"
                />
                <button
                  type="submit"
                  disabled={!isConnected || !textInput.trim()}
                  className="flex h-9 w-9 cursor-pointer items-center justify-center rounded-xl bg-[#1d6fdc] text-white disabled:opacity-40"
                >
                  <Send className="h-3.5 w-3.5" />
                </button>
              </form>

              {/* Device State Snapshot */}
              <div className="grid grid-cols-3 gap-1.5 text-center">
                <div className="rounded-xl border border-[#dde5f2] bg-white p-2">
                  <p className="text-[10px] text-[#667892]">Flashlight</p>
                  <p className="text-[12px] font-semibold text-[#17212e]">
                    {deviceState.flashlightOn ? "ON" : "OFF"}
                  </p>
                </div>
                <div className="rounded-xl border border-[#dde5f2] bg-white p-2">
                  <p className="text-[10px] text-[#667892]">Volume</p>
                  <p className="text-[12px] font-semibold text-[#17212e]">
                    {deviceState.mediaVolume}%
                  </p>
                </div>
                <div className="rounded-xl border border-[#dde5f2] bg-white p-2">
                  <p className="text-[10px] text-[#667892]">Alarms</p>
                  <p className="text-[12px] font-semibold text-[#17212e]">
                    {deviceState.alarms.length}
                  </p>
                </div>
              </div>

              {/* Execution log */}
              <div>
                <p className="mb-1.5 text-[11px] font-semibold tracking-wide text-[#5e718c] uppercase">
                  Tool Execution Log ({toolLogs.length})
                </p>
                {toolLogs.length === 0 ? (
                  <p className="rounded-xl border border-dashed border-[#cbd5e1] p-4 text-center text-[11px] text-[#6d7f99]">
                    Ask SD Assistant to check battery, toggle flashlight, set an
                    alarm, set volume, or send a message (confirmation required).
                  </p>
                ) : (
                  <div className="space-y-1.5">
                    {toolLogs.map((log) => (
                      <div
                        key={log.id}
                        className="rounded-xl border border-[#e0e8f5] bg-white p-2.5"
                      >
                        <div className="flex items-center justify-between">
                          <span className="text-[11px] font-semibold text-[#1d6fdc]">
                            {log.name}
                          </span>
                          <span
                            className={`text-[10px] font-semibold ${
                              log.success ? "text-[#178a4e]" : "text-[#d94857]"
                            }`}
                          >
                            {log.success ? "OK" : "Cancelled / Err"}
                          </span>
                        </div>
                        <p className="mt-1 text-[11px] text-[#33445c]">
                          {log.message}
                        </p>
                      </div>
                    ))}
                  </div>
                )}
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
