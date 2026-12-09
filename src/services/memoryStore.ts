export interface ConversationTurn {
  id: string;
  role: "user" | "assistant" | "tool";
  text: string;
  timestamp: number;
}

export type LongTermMemoryCategory =
  | "preference"
  | "identity"
  | "project"
  | "configuration"
  | "workflow"
  | "instruction"
  | "goal"
  | "decision";

export interface LongTermMemoryItem {
  id: string;
  key: string;
  category: LongTermMemoryCategory;
  fact: string;
  explicit: boolean;
  createdAt: number;
  updatedAt: number;
}

export interface TemporaryContextItem {
  key: string;
  value: string;
  expiresAt: number;
  updatedAt: number;
}

export interface PersistentMemoryState {
  turns: ConversationTurn[];
  longTerm: LongTermMemoryItem[];
  tempContext: TemporaryContextItem[];
  summary: string;
  preferences: string[];
  updatedAt: number | null;
}

const STORAGE_KEY = "sd_assistant_memory_v1";
const DEFAULT_TEMP_TTL_MS = 10 * 60 * 1000;

const TEMPORARY_PATTERNS: RegExp[] = [
  /\bbattery\b.*\b(\d+%|percent|charging|level|low|full)\b/i,
  /\b(\d+%)\s*(battery|charge|charging)\b/i,
  /\bcurrent\s+(time|date|temperature|weather|battery|volume|status)\b/i,
  /\bwhat\s+time\s+is\s+it\b/i,
  /\bkitne\s+baje\b/i,
  /\bflashlight\s+(is\s+)?(on|off)\b/i,
  /\bvolume\s+(is\s+|set\s+to\s+)?\d+/i,
  /\balarm\s+set\s+for\b/i,
  /\b\d+\s*[+\-*/x]\s*\d+\s*=/i,
  /\bweather\s+(today|right\s+now|currently)\b/i,
];

export function isTemporaryInfo(text: string): boolean {
  const cleaned = text.trim();
  if (!cleaned) return true;
  return TEMPORARY_PATTERNS.some((re) => re.test(cleaned));
}

export function normalizeMemoryKey(raw: string): string {
  return raw
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "_")
    .replace(/^_+|_+$/g, "")
    .slice(0, 48);
}

function pruneExpiredTemp(
  items: TemporaryContextItem[],
  now = Date.now()
): TemporaryContextItem[] {
  return items.filter((item) => item.expiresAt > now);
}

export function loadMemory(): PersistentMemoryState {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) {
      return {
        turns: [],
        longTerm: [],
        tempContext: [],
        summary: "",
        preferences: [],
        updatedAt: null,
      };
    }
    const parsed = JSON.parse(raw) as Partial<PersistentMemoryState>;
    return {
      turns: Array.isArray(parsed.turns) ? parsed.turns : [],
      longTerm: Array.isArray(parsed.longTerm) ? parsed.longTerm : [],
      tempContext: pruneExpiredTemp(
        Array.isArray(parsed.tempContext) ? parsed.tempContext : []
      ),
      summary: typeof parsed.summary === "string" ? parsed.summary : "",
      preferences: Array.isArray(parsed.preferences) ? parsed.preferences : [],
      updatedAt: typeof parsed.updatedAt === "number" ? parsed.updatedAt : null,
    };
  } catch {
    return {
      turns: [],
      longTerm: [],
      tempContext: [],
      summary: "",
      preferences: [],
      updatedAt: null,
    };
  }
}

export function saveMemory(state: PersistentMemoryState) {
  try {
    const cleaned: PersistentMemoryState = {
      ...state,
      tempContext: pruneExpiredTemp(state.tempContext),
    };
    localStorage.setItem(STORAGE_KEY, JSON.stringify(cleaned));
  } catch {
    // ignore storage quota errors
  }
}

export function clearAllMemory(): PersistentMemoryState {
  const empty: PersistentMemoryState = {
    turns: [],
    longTerm: [],
    tempContext: [],
    summary: "",
    preferences: [],
    updatedAt: null,
  };
  saveMemory(empty);
  return empty;
}

export function recordTempContext(
  state: PersistentMemoryState,
  key: string,
  value: string,
  ttlMs = DEFAULT_TEMP_TTL_MS
): PersistentMemoryState {
  const now = Date.now();
  const normKey = normalizeMemoryKey(key) || "temp_context";
  const active = pruneExpiredTemp(state.tempContext, now).filter(
    (t) => t.key !== normKey
  );
  const next: PersistentMemoryState = {
    ...state,
    tempContext: [
      { key: normKey, value: value.trim(), expiresAt: now + ttlMs, updatedAt: now },
      ...active,
    ].slice(0, 12),
  };
  saveMemory(next);
  return next;
}

export function rememberLongTermFact(
  state: PersistentMemoryState,
  rawKey: string,
  category: LongTermMemoryCategory,
  fact: string,
  explicit = true
): { state: PersistentMemoryState; saved: boolean; message: string } {
  const cleaned = fact.trim();
  if (!cleaned) {
    return { state, saved: false, message: "Memory content cannot be empty." };
  }
  if (isTemporaryInfo(cleaned)) {
    const nextWithTemp = recordTempContext(state, rawKey || "temp_reading", cleaned);
    return {
      state: nextWithTemp,
      saved: false,
      message:
        "Kept only in auto-expiring Temporary Context — temporary device/time readings are not saved as permanent memory.",
    };
  }

  const key = normalizeMemoryKey(rawKey || cleaned.slice(0, 32));
  const now = Date.now();

  // Prevent exact duplicate fact across keys
  const exactDup = state.longTerm.find(
    (m) => m.fact.toLowerCase() === cleaned.toLowerCase()
  );
  if (exactDup) {
    return {
      state,
      saved: true,
      message: `Already saved in long-term memory under '${exactDup.key}'.`,
    };
  }

  const existingIdx = state.longTerm.findIndex((m) => m.key === key);
  let nextLongTerm: LongTermMemoryItem[];
  if (existingIdx >= 0) {
    nextLongTerm = state.longTerm.map((item, idx) =>
      idx === existingIdx
        ? {
            ...item,
            category,
            fact: cleaned,
            explicit: item.explicit || explicit,
            updatedAt: now,
          }
        : item
    );
  } else {
    nextLongTerm = [
      {
        id: `ltm_${now}_${Math.random().toString(36).slice(2, 6)}`,
        key,
        category,
        fact: cleaned,
        explicit,
        createdAt: now,
        updatedAt: now,
      },
      ...state.longTerm,
    ];
  }

  const nextState: PersistentMemoryState = {
    ...state,
    longTerm: nextLongTerm,
    updatedAt: now,
  };
  saveMemory(nextState);
  return {
    state: nextState,
    saved: true,
    message: `Saved to long-term memory [${category}/${key}]: ${cleaned}`,
  };
}

export function updateLongTermFact(
  state: PersistentMemoryState,
  keyOrQuery: string,
  newFact: string
): { state: PersistentMemoryState; updated: boolean; message: string } {
  const cleaned = newFact.trim();
  if (!cleaned || isTemporaryInfo(cleaned)) {
    return {
      state,
      updated: false,
      message: "Cannot update permanent memory with empty or temporary info.",
    };
  }
  const qNorm = normalizeMemoryKey(keyOrQuery);
  const existing = state.longTerm.find(
    (m) =>
      m.key === qNorm ||
      m.key.includes(qNorm) ||
      m.fact.toLowerCase().includes(keyOrQuery.trim().toLowerCase())
  );
  const targetKey = existing?.key ?? qNorm;
  const targetCat = existing?.category ?? "preference";
  const result = rememberLongTermFact(state, targetKey, targetCat, cleaned, true);
  return {
    state: result.state,
    updated: result.saved,
    message: result.saved
      ? `Updated memory [${targetKey}] to: ${cleaned}`
      : result.message,
  };
}

export function forgetLongTermFact(
  state: PersistentMemoryState,
  query: string
): { state: PersistentMemoryState; deletedCount: number; message: string } {
  const q = query.trim().toLowerCase();
  if (!q) {
    return { state, deletedCount: 0, message: "Specify what memory to forget." };
  }
  const qNorm = normalizeMemoryKey(q);
  const remaining = state.longTerm.filter(
    (m) =>
      !(
        m.key === qNorm ||
        m.key.includes(qNorm) ||
        m.fact.toLowerCase().includes(q) ||
        m.category.toLowerCase() === q
      )
  );
  const deletedCount = state.longTerm.length - remaining.length;
  if (deletedCount === 0) {
    return {
      state,
      deletedCount: 0,
      message: `No stored long-term memory matched '${query}'.`,
    };
  }
  const nextState: PersistentMemoryState = {
    ...state,
    longTerm: remaining,
    updatedAt: Date.now(),
  };
  saveMemory(nextState);
  return {
    state: nextState,
    deletedCount,
    message: `Permanently removed ${deletedCount} stored memory entry(s) matching '${query}'.`,
  };
}

export function deleteLongTermFactById(
  state: PersistentMemoryState,
  id: string
): PersistentMemoryState {
  const next: PersistentMemoryState = {
    ...state,
    longTerm: state.longTerm.filter((m) => m.id !== id),
    updatedAt: Date.now(),
  };
  saveMemory(next);
  return next;
}

export function clearLongTermMemories(
  state: PersistentMemoryState
): PersistentMemoryState {
  const next: PersistentMemoryState = {
    ...state,
    longTerm: [],
    summary: "",
    preferences: [],
    updatedAt: Date.now(),
  };
  saveMemory(next);
  return next;
}

export async function summarizeMemoryWithGemini(
  state: PersistentMemoryState
): Promise<PersistentMemoryState> {
  if (state.turns.length === 0) return state;
  const response = await fetch("/api/memory/extract", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      turns: state.turns.map((t) => ({ role: t.role, text: t.text })),
      existingMemories: state.longTerm.map((m) => ({
        key: m.key,
        category: m.category,
        fact: m.fact,
      })),
    }),
  });
  if (!response.ok) {
    throw new Error("Smart memory extraction failed.");
  }
  const data = (await response.json()) as {
    summary?: string;
    upserts?: Array<{
      key: string;
      category: LongTermMemoryCategory;
      fact: string;
    }>;
  };

  let next = state;
  for (const item of data.upserts ?? []) {
    const res = rememberLongTermFact(
      next,
      item.key,
      item.category,
      item.fact,
      false
    );
    next = res.state;
  }

  const finalState: PersistentMemoryState = {
    ...next,
    summary: data.summary?.trim() || next.summary,
    updatedAt: Date.now(),
  };
  saveMemory(finalState);
  return finalState;
}
