import { ai } from "./geminiClient.ts";

export type LongTermMemoryCategory =
  | "preference"
  | "identity"
  | "project"
  | "configuration"
  | "workflow"
  | "instruction"
  | "goal"
  | "decision";

export interface ExtractedLongTermFact {
  key: string;
  category: LongTermMemoryCategory;
  fact: string;
}

/**
 * Deterministic filter preventing transient/temporary info from ever becoming permanent memory.
 */
const TEMPORARY_PATTERNS: RegExp[] = [
  /\bbattery\b.*\b(\d+%|percent|charging|level|low|full)\b/i,
  /\b(\d+%)\s*(battery|charge|charging)\b/i,
  /\bcurrent\s+(time|date|temperature|weather|battery|volume|status)\b/i,
  /\bwhat\s+time\s+is\s+it\b/i,
  /\bkitne\s+baje\b/i,
  /\bflashlight\s+(is\s+)?(on|off)\b/i,
  /\bvolume\s+(is\s+|set\s+to\s+)?\d+/i,
  /\balarm\s+set\s+for\b/i,
  /\b\d+\s*[\+\-\*\/x]\s*\d+\s*=/i,
  /\bweather\s+(today|right\s+now|currently)\b/i,
  /\b(today'?s|right\s+now)\s+(status|temperature|battery)\b/i,
];

export function isTemporaryInformation(text: string): boolean {
  const cleaned = text.trim();
  if (!cleaned) return true;
  return TEMPORARY_PATTERNS.some((pattern) => pattern.test(cleaned));
}

export function normalizeMemoryKey(rawKey: string): string {
  return rawKey
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "_")
    .replace(/^_+|_+$/g, "")
    .slice(0, 48);
}

/**
 * Uses Gemini 4 Hydrogen to extract ONLY durable long-term facts (projects, preferences,
 * identity, goals, instructions, confirmed decisions) while strictly rejecting temporary facts.
 */
export async function extractSmartLongTermMemories(
  turns: Array<{ role: string; text: string }>,
  existingMemories: Array<{ key: string; category: string; fact: string }>
): Promise<{
  summary: string;
  upserts: ExtractedLongTermFact[];
  rejectedTemporaryNotes: string[];
}> {
  const transcript = turns
    .slice(-30)
    .filter((t) => t.role !== "tool")
    .map((t) => `${t.role === "user" ? "Boss" : "SD Assistant"}: ${t.text}`)
    .join("\n");

  const existingBlock =
    existingMemories.length > 0
      ? existingMemories
          .map((m) => `- [${m.key}] (${m.category}): ${m.fact}`)
          .join("\n")
      : "None";

  const prompt = `You are the Smart Memory Extractor for SD Assistant.
Analyze the conversation and extract ONLY durable, long-term important facts about the user ("Boss").

ALLOWED categories:
- preference (language, style, assistant behavior preferences)
- identity (user's name or preferred way of addressing them)
- project (long-term projects the user is building)
- configuration (important project/dev stack configurations)
- workflow (frequently used tools and workflows)
- instruction (explicit standing instructions from Boss)
- goal (long-term goals)
- decision (confirmed architectural or personal decisions)

STRICT EXCLUSIONS — NEVER save temporary information:
- Current battery percentage, charging state, or device readings
- Current time, date, or weather
- Random arithmetic calculations or one-time trivia questions
- Temporary flashlight/volume/alarm states or transient troubleshooting errors
- Short-lived casual chatter

If Boss corrects an existing memory, reuse the EXACT same "key" so it updates instead of duplicating.
Never create duplicate entries for facts already captured in Existing Long-Term Memories unless updating them.

Existing Long-Term Memories:
${existingBlock}

Recent Conversation:
${transcript}

Return ONLY valid JSON:
{
  "summary": "1-3 concise sentences summarizing durable user context only (omit temporary device status)",
  "upserts": [
    { "key": "snake_case_topic_key", "category": "preference|identity|project|configuration|workflow|instruction|goal|decision", "fact": "Concise durable fact" }
  ],
  "rejectedTemporaryNotes": ["optional short description of temporary info intentionally excluded"]
}`;

  const response = await ai.models.generateContent({
    model: "gemini-4-hydrogen",
    contents: prompt,
    config: {
      responseMimeType: "application/json",
    },
  });

  const parsed = JSON.parse((response.text ?? "{}").trim()) as {
    summary?: unknown;
    upserts?: Array<{ key?: unknown; category?: unknown; fact?: unknown }>;
    rejectedTemporaryNotes?: unknown[];
  };

  const validCategories = new Set<LongTermMemoryCategory>([
    "preference",
    "identity",
    "project",
    "configuration",
    "workflow",
    "instruction",
    "goal",
    "decision",
  ]);

  const upserts: ExtractedLongTermFact[] = [];
  for (const item of Array.isArray(parsed.upserts) ? parsed.upserts : []) {
    const rawFact = typeof item.fact === "string" ? item.fact.trim() : "";
    const rawKey = typeof item.key === "string" ? item.key.trim() : "";
    const rawCat = typeof item.category === "string" ? item.category.trim() : "preference";
    if (!rawFact || isTemporaryInformation(rawFact)) continue;
    const key = normalizeMemoryKey(rawKey || rawFact.slice(0, 32));
    if (!key) continue;
    const category = validCategories.has(rawCat as LongTermMemoryCategory)
      ? (rawCat as LongTermMemoryCategory)
      : "preference";
    upserts.push({ key, category, fact: rawFact });
  }

  return {
    summary: typeof parsed.summary === "string" ? parsed.summary.trim() : "",
    upserts,
    rejectedTemporaryNotes: Array.isArray(parsed.rejectedTemporaryNotes)
      ? parsed.rejectedTemporaryNotes.filter((x): x is string => typeof x === "string")
      : [],
  };
}
