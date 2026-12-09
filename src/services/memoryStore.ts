export interface ConversationTurn {
  id: string;
  role: "user" | "assistant" | "tool";
  text: string;
  timestamp: number;
}

export interface PersistentMemoryState {
  turns: ConversationTurn[];
  summary: string;
  preferences: string[];
  updatedAt: number | null;
}

const STORAGE_KEY = "sd_assistant_memory_v1";

export function loadMemory(): PersistentMemoryState {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) {
      return { turns: [], summary: "", preferences: [], updatedAt: null };
    }
    const parsed = JSON.parse(raw) as Partial<PersistentMemoryState>;
    return {
      turns: Array.isArray(parsed.turns) ? parsed.turns : [],
      summary: typeof parsed.summary === "string" ? parsed.summary : "",
      preferences: Array.isArray(parsed.preferences) ? parsed.preferences : [],
      updatedAt: typeof parsed.updatedAt === "number" ? parsed.updatedAt : null,
    };
  } catch {
    return { turns: [], summary: "", preferences: [], updatedAt: null };
  }
}

export function saveMemory(state: PersistentMemoryState) {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(state));
  } catch {
    // ignore storage quota errors
  }
}

export function clearAllMemory(): PersistentMemoryState {
  const empty: PersistentMemoryState = {
    turns: [],
    summary: "",
    preferences: [],
    updatedAt: null,
  };
  saveMemory(empty);
  return empty;
}

export async function summarizeMemoryWithGemini(
  state: PersistentMemoryState
): Promise<PersistentMemoryState> {
  if (state.turns.length === 0) return state;
  const response = await fetch("/api/memory/summarize", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      messages: state.turns.map((t) => ({ role: t.role, text: t.text })),
      existingSummary: state.summary,
      existingPreferences: state.preferences,
    }),
  });
  if (!response.ok) {
    throw new Error("Memory summary request failed.");
  }
  const data = (await response.json()) as {
    summary?: string;
    preferences?: string[];
  };
  const updated: PersistentMemoryState = {
    ...state,
    summary: data.summary ?? state.summary,
    preferences: data.preferences ?? state.preferences,
    updatedAt: Date.now(),
  };
  saveMemory(updated);
  return updated;
}
