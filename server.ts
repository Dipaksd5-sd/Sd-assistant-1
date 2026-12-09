import "dotenv/config";
import express from "express";
import fs from "fs";
import http from "http";
import path from "path";
import { fileURLToPath } from "url";
import { createServer as createViteServer } from "vite";
import { WebSocketServer, WebSocket } from "ws";
import { LiveServerMessage, Modality } from "@google/genai";
import { ai, assertApiKey, liveAi } from "./src/server/geminiClient.ts";
import {
  ANDROID_TOOL_DECLARATIONS,
  buildSdAssistantSystemPrompt,
  SENSITIVE_ANDROID_TOOLS,
} from "./src/server/androidTools.ts";
import { buildDirectoryZipBuffer } from "./src/server/zipBuilder.ts";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const ANDROID_PROJECT_DIR = path.resolve(__dirname, "android-project");

const LIVE_MODEL = "gemini-4-live";
const SUMMARY_MODEL = "gemini-4-hydrogen";

function collectFilesRecursively(
  dir: string,
  baseDir: string
): Array<{ path: string; size: number }> {
  if (!fs.existsSync(dir)) return [];
  const entries = fs.readdirSync(dir, { withFileTypes: true });
  const results: Array<{ path: string; size: number }> = [];
  for (const entry of entries) {
    const fullPath = path.join(dir, entry.name);
    const relPath = path.relative(baseDir, fullPath).replace(/\\/g, "/");
    if (entry.isDirectory()) {
      results.push(...collectFilesRecursively(fullPath, baseDir));
    } else if (entry.isFile()) {
      const stat = fs.statSync(fullPath);
      results.push({ path: relPath, size: stat.size });
    }
  }
  return results.sort((a, b) => a.path.localeCompare(b.path));
}

async function startServer() {
  const app = express();
  app.use(express.json({ limit: "2mb" }));

  // 1. Dynamic voice catalog from Gemini Live API (no forced gender or hardcoded identity)
  app.get("/api/voices", async (_req, res) => {
    try {
      assertApiKey();
      const result = await liveAi.voices.list({
        type: ["prebuilt"],
        page_size: 40,
      });
      const voices = (result.voices ?? []).map((v) => ({
        id: v.id ?? "",
        displayName: v.display_name ?? v.id ?? "Voice",
        description: v.description ?? "",
        gender: v.gender ?? "neutral",
        languageCode: v.language_code ?? "",
        accent: v.accent ?? "",
      }));
      res.json({ voices });
    } catch (err) {
      const message =
        err instanceof Error ? err.message : "Failed to load Gemini voices";
      // Provide fallback list of valid Live API voice IDs while surfacing notice
      res.json({
        voices: [
          { id: "Zephyr", displayName: "Zephyr", description: "Balanced natural voice", gender: "neutral", languageCode: "en-US", accent: "" },
          { id: "Puck", displayName: "Puck", description: "Upbeat expressive voice", gender: "neutral", languageCode: "en-US", accent: "" },
          { id: "Charon", displayName: "Charon", description: "Calm informative voice", gender: "neutral", languageCode: "en-US", accent: "" },
          { id: "Kore", displayName: "Kore", description: "Clear steady voice", gender: "neutral", languageCode: "en-US", accent: "" },
          { id: "Fenrir", displayName: "Fenrir", description: "Confident warm voice", gender: "neutral", languageCode: "en-US", accent: "" },
        ],
        warning: message,
      });
    }
  });

  // 2. Persistent memory summarization endpoint using Gemini 4 Hydrogen
  app.post("/api/memory/summarize", async (req, res) => {
    try {
      assertApiKey();
      const { messages, existingSummary, existingPreferences } = req.body as {
        messages?: Array<{ role: string; text: string }>;
        existingSummary?: string;
        existingPreferences?: string[];
      };

      if (!Array.isArray(messages) || messages.length === 0) {
        return res.status(400).json({ error: "No conversation turns provided." });
      }

      const transcript = messages
        .slice(-30)
        .map((m) => `${m.role === "user" ? "Boss" : "SD Assistant"}: ${m.text}`)
        .join("\n");

      const prompt = `Summarize the following SD Assistant conversation for future session recall.
Existing summary: ${existingSummary || "None"}
Existing preferences: ${(existingPreferences ?? []).join("; ") || "None"}

Recent conversation:
${transcript}

Return ONLY valid JSON with:
{
  "summary": "2-4 concise sentences capturing key context and open tasks",
  "preferences": ["short preference strings learned about Boss"]
}`;

      const response = await ai.models.generateContent({
        model: SUMMARY_MODEL,
        contents: prompt,
        config: {
          responseMimeType: "application/json",
        },
      });

      const parsed = JSON.parse((response.text ?? "{}").trim());
      return res.json({
        summary: typeof parsed.summary === "string" ? parsed.summary : existingSummary ?? "",
        preferences: Array.isArray(parsed.preferences)
          ? parsed.preferences.filter((p: unknown) => typeof p === "string").slice(0, 12)
          : existingPreferences ?? [],
      });
    } catch (err) {
      const message =
        err instanceof Error ? err.message : "Failed to summarize memory";
      return res.status(500).json({ error: message });
    }
  });

  // 3. Native Android Kotlin Clean Architecture project inspection & ZIP download
  app.get("/api/android-project/files", (_req, res) => {
    const files = collectFilesRecursively(ANDROID_PROJECT_DIR, ANDROID_PROJECT_DIR);
    res.json({
      projectName: "SD-Assistant-Android",
      totalFiles: files.length,
      apkBuilt: false,
      buildNote:
        "This environment does not include Android SDK/Gradle, so no APK binary was compiled here. Download the complete project ZIP and build in Android Studio or Termux.",
      files,
    });
  });

  app.get("/api/android-project/file", (req, res) => {
    const rel = typeof req.query.path === "string" ? req.query.path : "";
    if (!rel || rel.includes("..")) {
      return res.status(400).json({ error: "Invalid file path." });
    }
    const targetPath = path.resolve(ANDROID_PROJECT_DIR, rel);
    if (!targetPath.startsWith(ANDROID_PROJECT_DIR + path.sep)) {
      return res.status(403).json({ error: "Access denied." });
    }
    if (!fs.existsSync(targetPath) || !fs.statSync(targetPath).isFile()) {
      return res.status(404).json({ error: "File not found." });
    }
    const content = fs.readFileSync(targetPath, "utf8");
    return res.json({ path: rel, content });
  });

  app.get("/api/android-project.zip", (_req, res) => {
    if (!fs.existsSync(ANDROID_PROJECT_DIR)) {
      return res.status(404).json({ error: "Android project directory not found." });
    }
    try {
      const zipBuffer = buildDirectoryZipBuffer(
        ANDROID_PROJECT_DIR,
        "SD-Assistant-Android"
      );
      res.setHeader("Content-Type", "application/zip");
      res.setHeader(
        "Content-Disposition",
        'attachment; filename="SD-Assistant-Android.zip"'
      );
      res.setHeader("Content-Length", String(zipBuffer.length));
      return res.send(zipBuffer);
    } catch (err) {
      const message =
        err instanceof Error ? err.message : "Failed to package Android ZIP.";
      return res.status(500).json({ error: message });
    }
  });

  // 4. Vite middleware in dev or static dist in production
  const isProd = process.env.NODE_ENV === "production";
  if (!isProd) {
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: "spa",
    });
    app.use(vite.middlewares);
  } else {
    const distDir = path.resolve(__dirname, "dist");
    app.use(express.static(distDir));
    app.get("*", (_req, res) => {
      res.sendFile(path.join(distDir, "index.html"));
    });
  }

  // 5. HTTP Server + WebSocket Bridge for Gemini Live API (/api/live)
  const server = http.createServer(app);
  const wss = new WebSocketServer({ noServer: true });

  server.on("upgrade", (request, socket, head) => {
    const urlPath = request.url?.split("?")[0];
    if (urlPath === "/api/live") {
      wss.handleUpgrade(request, socket, head, (ws) => {
        wss.emit("connection", ws, request);
      });
    } else {
      socket.destroy();
    }
  });

  wss.on("connection", (clientWs: WebSocket) => {
    let liveSession: Awaited<ReturnType<typeof liveAi.live.connect>> | null = null;
    let isClosing = false;

    const safeSend = (payload: Record<string, unknown>) => {
      if (clientWs.readyState === WebSocket.OPEN) {
        clientWs.send(JSON.stringify(payload));
      }
    };

    const closeSession = () => {
      if (liveSession) {
        try {
          liveSession.close();
        } catch {
          // ignore close errors
        }
        liveSession = null;
      }
    };

    clientWs.on("message", async (raw) => {
      let msg: Record<string, unknown>;
      try {
        msg = JSON.parse(raw.toString());
      } catch {
        return;
      }

      const type = msg.type as string | undefined;

      if (type === "start") {
        closeSession();
        try {
          assertApiKey();
        } catch (err) {
          safeSend({
            type: "error",
            message:
              err instanceof Error
                ? err.message
                : "Missing GEMINI_API_KEY in Settings > Secrets.",
          });
          return;
        }

        const voiceName =
          typeof msg.voiceName === "string" && msg.voiceName.trim()
            ? msg.voiceName.trim()
            : undefined;
        const languageMode =
          (msg.languageMode as "auto" | "hindi" | "hinglish" | "english") ??
          "auto";
        const memorySummary =
          typeof msg.memorySummary === "string" ? msg.memorySummary : undefined;
        const preferences = Array.isArray(msg.preferences)
          ? (msg.preferences as string[])
          : undefined;

        const systemInstruction = buildSdAssistantSystemPrompt({
          languageMode,
          memorySummary,
          preferences,
        });

        try {
          liveSession = await liveAi.live.connect({
            model: LIVE_MODEL,
            config: {
              responseModalities: [Modality.AUDIO],
              inputAudioTranscription: {},
              outputAudioTranscription: {},
              ...(voiceName
                ? {
                    speechConfig: {
                      voiceConfig: {
                        prebuiltVoiceConfig: { voiceName },
                      },
                    },
                  }
                : {}),
              systemInstruction,
              tools: [{ functionDeclarations: ANDROID_TOOL_DECLARATIONS }],
            },
            callbacks: {
              onopen: () => {
                safeSend({ type: "connected", model: LIVE_MODEL });
              },
              onmessage: (message: LiveServerMessage) => {
                const content = message.serverContent;
                if (content?.modelTurn?.parts) {
                  for (const part of content.modelTurn.parts) {
                    if (part.inlineData?.data) {
                      safeSend({
                        type: "audio",
                        data: part.inlineData.data,
                      });
                    }
                  }
                }
                if (content?.interrupted) {
                  safeSend({ type: "interrupted" });
                }
                if (content?.inputTranscription?.text) {
                  safeSend({
                    type: "input_transcript",
                    text: content.inputTranscription.text,
                  });
                }
                if (content?.outputTranscription?.text) {
                  safeSend({
                    type: "output_transcript",
                    text: content.outputTranscription.text,
                  });
                }
                if (content?.turnComplete) {
                  safeSend({ type: "turn_complete" });
                }
                if (message.toolCall?.functionCalls?.length) {
                  const calls = message.toolCall.functionCalls.map((call) => ({
                    id: call.id ?? "",
                    name: call.name ?? "",
                    args: call.args ?? {},
                    sensitive: SENSITIVE_ANDROID_TOOLS.has(call.name ?? ""),
                  }));
                  safeSend({ type: "tool_call", calls });
                }
              },
              onerror: (event: ErrorEvent) => {
                safeSend({
                  type: "error",
                  message:
                    event?.message || "Gemini Live WebSocket error occurred.",
                });
              },
              onclose: (event: CloseEvent) => {
                if (!isClosing) {
                  safeSend({
                    type: "session_closed",
                    code: event?.code ?? 1000,
                    reason: event?.reason ?? "",
                  });
                }
              },
            },
          });
        } catch (err) {
          const errMessage =
            err instanceof Error
              ? err.message
              : "Failed to connect to Gemini Live API.";
          safeSend({ type: "error", message: errMessage });
        }
        return;
      }

      if (type === "audio" && liveSession && typeof msg.data === "string") {
        try {
          liveSession.sendRealtimeInput({
            audio: {
              data: msg.data,
              mimeType: "audio/pcm;rate=16000",
            },
          });
        } catch {
          // ignore transient send error during teardown
        }
        return;
      }

      if (type === "text" && liveSession && typeof msg.text === "string") {
        try {
          liveSession.sendRealtimeInput({ text: msg.text });
        } catch {
          // ignore
        }
        return;
      }

      if (
        type === "tool_response" &&
        liveSession &&
        Array.isArray(msg.responses)
      ) {
        try {
          liveSession.sendToolResponse({
            functionResponses: msg.responses as Array<{
              id: string;
              name: string;
              response: Record<string, unknown>;
            }>,
          });
        } catch (err) {
          safeSend({
            type: "error",
            message:
              err instanceof Error
                ? err.message
                : "Failed to send tool response to Gemini Live.",
          });
        }
        return;
      }

      if (type === "stop") {
        isClosing = true;
        closeSession();
        safeSend({ type: "stopped" });
        isClosing = false;
      }
    });

    clientWs.on("close", () => {
      isClosing = true;
      closeSession();
    });
  });

  const PORT = 3000;
  server.listen(PORT, "0.0.0.0", () => {
    console.log(`SD Assistant server listening on http://0.0.0.0:${PORT}`);
  });
}

startServer().catch((err) => {
  console.error("Failed to start SD Assistant server:", err);
  process.exit(1);
});
