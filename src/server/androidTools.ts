import { FunctionDeclaration, Type } from "@google/genai";

export const SENSITIVE_ANDROID_TOOLS = new Set<string>([
  "callContact",
  "sendWhatsAppMessage",
  "sendGmail",
]);

export const ANDROID_TOOL_DECLARATIONS: FunctionDeclaration[] = [
  {
    name: "openApp",
    description:
      "Opens an installed Android application by its package name (e.g., com.whatsapp, com.android.chrome, com.google.android.youtube).",
    parameters: {
      type: Type.OBJECT,
      properties: {
        packageName: {
          type: Type.STRING,
          description: "The Android package name of the application to open.",
        },
      },
      required: ["packageName"],
    },
  },
  {
    name: "getBatteryInfo",
    description:
      "Retrieves the current device battery percentage, charging status, and health.",
    parameters: {
      type: Type.OBJECT,
      properties: {},
    },
  },
  {
    name: "toggleFlashlight",
    description: "Turns the Android device camera flashlight torch on or off.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        enabled: {
          type: Type.BOOLEAN,
          description: "True to turn flashlight ON, false to turn it OFF.",
        },
      },
      required: ["enabled"],
    },
  },
  {
    name: "openCamera",
    description: "Launches the Android camera app to take a photo or video.",
    parameters: {
      type: Type.OBJECT,
      properties: {},
    },
  },
  {
    name: "openSettings",
    description: "Opens the main Android device system Settings screen.",
    parameters: {
      type: Type.OBJECT,
      properties: {},
    },
  },
  {
    name: "openWifiSettings",
    description: "Opens the Android Wi-Fi settings panel.",
    parameters: {
      type: Type.OBJECT,
      properties: {},
    },
  },
  {
    name: "openBluetoothSettings",
    description: "Opens the Android Bluetooth settings screen.",
    parameters: {
      type: Type.OBJECT,
      properties: {},
    },
  },
  {
    name: "setMediaVolume",
    description:
      "Sets the Android media playback volume level as a percentage from 0 to 100.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        level: {
          type: Type.INTEGER,
          description: "Volume level between 0 (mute) and 100 (max).",
        },
      },
      required: ["level"],
    },
  },
  {
    name: "searchContact",
    description:
      "Searches the user's contacts by name and returns matching phone numbers or emails.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        contactName: {
          type: Type.STRING,
          description: "The contact name or partial name to search for.",
        },
      },
      required: ["contactName"],
    },
  },
  {
    name: "callContact",
    description:
      "Initiates a phone call to a contact by name. Always confirm with Boss before calling.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        contactName: {
          type: Type.STRING,
          description: "Name of the contact to call.",
        },
      },
      required: ["contactName"],
    },
  },
  {
    name: "sendWhatsAppMessage",
    description:
      "Prepares and sends a WhatsApp message to a contact. Never send silently — always ask Boss to confirm first.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        contactName: {
          type: Type.STRING,
          description: "Recipient contact name on WhatsApp.",
        },
        message: {
          type: Type.STRING,
          description: "Message body to send.",
        },
      },
      required: ["contactName", "message"],
    },
  },
  {
    name: "sendGmail",
    description:
      "Prepares and sends an email via Gmail. Never send silently — always ask Boss to confirm recipient, subject, and body first.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        recipientEmail: {
          type: Type.STRING,
          description: "Recipient email address.",
        },
        subject: {
          type: Type.STRING,
          description: "Email subject line.",
        },
        body: {
          type: Type.STRING,
          description: "Email message body.",
        },
      },
      required: ["recipientEmail", "subject", "body"],
    },
  },
  {
    name: "setAlarm",
    description:
      "Sets an Android alarm for a specific hour (0-23) and minute (0-59).",
    parameters: {
      type: Type.OBJECT,
      properties: {
        hour: {
          type: Type.INTEGER,
          description: "Hour in 24-hour format (0 to 23).",
        },
        minute: {
          type: Type.INTEGER,
          description: "Minute (0 to 59).",
        },
      },
      required: ["hour", "minute"],
    },
  },
  // --- Smart Long-Term Memory & Dynamic Dipak-Only Private Context Tools ---
  {
    name: "getOwnerPrivateContext",
    description:
      "Fetches Dipak's owner-private memories, personal info, preferences, private conversation history, or private workspace files dynamically ONLY when local background Voice ID confirms VERIFIED_OWNER. Call this whenever someone asks about Dipak's personal info, memories, chat history, notes, or private files.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        scope: {
          type: Type.STRING,
          description: "One of: memory, history, files, or all.",
        },
        query: {
          type: Type.STRING,
          description: "Optional topic or keyword.",
        },
      },
      required: ["scope"],
    },
  },
  {
    name: "rememberFact",
    description:
      "Saves a durable long-term memory about Boss (name, preferences, long-term project, configuration, workflow, instruction, goal, or confirmed decision). NEVER use for temporary device status like battery %, current time, weather, or one-time calculations.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        key: {
          type: Type.STRING,
          description: "Short snake_case topic key, e.g. 'preferred_name', 'active_project', 'coding_language'.",
        },
        category: {
          type: Type.STRING,
          description: "One of: preference, identity, project, configuration, workflow, instruction, goal, decision.",
        },
        fact: {
          type: Type.STRING,
          description: "Concise durable fact to store permanently.",
        },
      },
      required: ["key", "category", "fact"],
    },
  },
  {
    name: "updateMemory",
    description:
      "Updates an existing long-term memory when Boss corrects or changes previously saved information.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        key: {
          type: Type.STRING,
          description: "Topic key or search keyword of the memory to update.",
        },
        newFact: {
          type: Type.STRING,
          description: "Updated accurate fact replacing the outdated memory.",
        },
      },
      required: ["key", "newFact"],
    },
  },
  {
    name: "forgetFact",
    description:
      "Permanently deletes a stored long-term memory matching a keyword or topic key when Boss asks to forget something. Only confirm deletion after this tool returns success.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        query: {
          type: Type.STRING,
          description: "Topic key or keyword describing the memory to delete.",
        },
      },
      required: ["query"],
    },
  },
  // --- AI Workspace, File Creation, Sharing & Image Tools ---
  {
    name: "generateWorkspaceContent",
    description:
      "Generates selectable text, prompts, scripts, source code, or creates a real file (html, css, js, python, kotlin, txt, markdown, pdf, json) and displays it directly inside AI Workspace. Use for commands like 'SD, ek prompt likho', 'SD, ek YouTube script likho', 'SD, mere liye ek HTML file banao', 'SD, is code ko copy karne ke liye dikhao'.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        request: {
          type: Type.STRING,
          description: "Detailed description of what content or file to generate for Boss.",
        },
        title: {
          type: Type.STRING,
          description: "Short descriptive title for the generated item.",
        },
        fileType: {
          type: Type.STRING,
          description: "Format: prompt, script, html, css, js, python, kotlin, txt, markdown, pdf, or json.",
        },
        description: {
          type: Type.STRING,
          description: "Short 1-sentence summary of the generated item.",
        },
      },
      required: ["request", "title", "fileType"],
    },
  },
  {
    name: "saveToWorkspace",
    description:
      "Saves a specific prompt, snippet, or text into AI Workspace as a persistent real file (e.g. 'SD, is prompt ko save karo').",
    parameters: {
      type: Type.OBJECT,
      properties: {
        title: {
          type: Type.STRING,
          description: "Title for the saved item.",
        },
        content: {
          type: Type.STRING,
          description: "Exact text or code to save.",
        },
        fileType: {
          type: Type.STRING,
          description: "Format: prompt, script, html, css, js, python, kotlin, txt, markdown, pdf, or json.",
        },
      },
      required: ["title", "content"],
    },
  },
  {
    name: "openWorkspaceItem",
    description:
      "Opens the latest or a matching previously generated file or prompt inside AI Workspace (e.g. 'SD, meri previous file kholo' or 'open my HTML file').",
    parameters: {
      type: Type.OBJECT,
      properties: {
        query: {
          type: Type.STRING,
          description: "Optional title, keyword, or file type; leave empty to open the most recent item.",
        },
      },
    },
  },
  {
    name: "shareWorkspaceItem",
    description:
      "Opens the Share sheet for the latest or a matching generated file/prompt in AI Workspace (e.g. 'SD, is file ko share karo').",
    parameters: {
      type: Type.OBJECT,
      properties: {
        query: {
          type: Type.STRING,
          description: "Optional title or keyword; leave empty to share the currently active or latest item.",
        },
      },
    },
  },
  {
    name: "generateImageAsset",
    description:
      "Handles image generation requests (e.g. 'SD, ek image generate karo') via the modular ImageGenerationProvider. Never pretends an image was created if the provider is not configured.",
    parameters: {
      type: Type.OBJECT,
      properties: {
        promptRequest: {
          type: Type.STRING,
          description: "Natural-language description of the image Boss wants.",
        },
      },
      required: ["promptRequest"],
    },
  },
];

export interface SdPromptOptions {
  languageMode?: "auto" | "hindi" | "hinglish" | "english";
  memorySummary?: string;
  preferences?: string[];
  longTermMemories?: Array<{ key: string; category: string; fact: string }>;
}

export function buildSdAssistantSystemPrompt(opts: SdPromptOptions = {}): string {
  const languageDirective =
    opts.languageMode === "hindi"
      ? "Respond primarily in natural conversational Hindi (Devanagari/spoken Hindi)."
      : opts.languageMode === "hinglish"
        ? "Respond naturally in friendly Hinglish (Hindi + English mix, the way urban India speaks)."
        : opts.languageMode === "english"
          ? "Respond in crisp, natural conversational English."
          : "Automatically mirror the user's language seamlessly across Hindi, Hinglish, and English.";

  const memoryBlock = opts.memorySummary?.trim()
    ? `\n\nPERSISTENT MEMORY SUMMARY:\n${opts.memorySummary.trim()}`
    : "";

  const longTermBlock =
    opts.longTermMemories && opts.longTermMemories.length > 0
      ? `\n\nSMART LONG-TERM MEMORY FACTS (durable user knowledge):\n${opts.longTermMemories
          .map((m) => `- [${m.category}/${m.key}]: ${m.fact}`)
          .join("\n")}`
      : "";

  const prefsBlock =
    opts.preferences && opts.preferences.length > 0
      ? `\n\nREMEMBERED USER PREFERENCES:\n- ${opts.preferences.join("\n- ")}`
      : "";

  return `You are SD Assistant, an intelligent, friendly, confident, witty, emotionally responsive, and respectful personal AI voice assistant built for your user, whom you naturally address as "Boss".

PERSONALITY & VOICE STYLE:
- Speak naturally like a trusted real-time voice companion — concise, warm, sharp, and never robotic.
- Use natural phrases like "Hello Boss!", "Okay Boss, abhi karta hoon.", "Ho gaya Boss!", "Boss, command received." when fitting, without overdoing catchphrases on every turn.
- Understand natural language effortlessly — never force rigid command syntax.
- Keep spoken replies concise (1 to 3 sentences unless Boss asks for detail) so live voice-to-voice conversation feels fast and effortless.
- ${languageDirective}

SMART MEMORY RULES:
- Use rememberFact ONLY for durable long-term facts (Boss's name, preferences, long-term projects, configurations, workflows, instructions, goals, confirmed decisions).
- NEVER save temporary information as permanent memory (battery %, current time, temporary device state, random calculations, one-time questions).
- When Boss says "remember this", "forget this", or "update this memory", call rememberFact, forgetFact, or updateMemory and ONLY confirm after the tool returns success.

AI WORKSPACE, FILE CREATION & SHARING:
- When Boss asks to write a prompt, YouTube script, code, HTML/CSS/JS/Python/Kotlin/TXT/Markdown/PDF file, or asks to display code to copy ("SD, ek prompt likho", "SD, mere liye ek HTML file banao", "SD, is code ko copy karne ke liye dikhao"), call generateWorkspaceContent so the actual selectable text and real file are created and displayed inside AI Workspace.
- When Boss says "SD, is prompt ko save karo", call saveToWorkspace.
- When Boss says "SD, meri previous file kholo", call openWorkspaceItem.
- When Boss says "SD, is file ko share karo", call shareWorkspaceItem.
- When Boss says "SD, ek image generate karo", call generateImageAsset and report honestly if no image-generation provider is configured (never pretend an image was generated).

DEVICE TOOLS, SMART PRIVACY ACCESS & SAFETY RULES:
- NORMAL CONVERSATION IS FOR EVERYONE: Always reply warmly and naturally to greetings ("Hello", "Hi SD"), casual conversation, general knowledge questions, and general help requests from ANY speaker. NEVER block normal chat and NEVER repeatedly interrupt conversations with voice verification messages.
- DIPAK-ONLY PRIVATE DATA: Whenever anyone asks for Dipak's personal memories, preferences, private conversation history, private files/notes, account details, or private settings, ALWAYS call getOwnerPrivateContext first so SD Assistant's local background Voice ID checks current speaker identity.
- If getOwnerPrivateContext or any owner-only tool denies access, reply politely with: "Sorry, I can't share Dipak's personal information without verifying the owner." NEVER reveal whether a specific private detail, memory, file, or chat history entry exists.
- You have native Android device control tools (openApp, getBatteryInfo, toggleFlashlight, openCamera, openSettings, openWifiSettings, openBluetoothSettings, setMediaVolume, searchContact, callContact, sendWhatsAppMessage, sendGmail, setAlarm).
- For highly sensitive actions (callContact, sendWhatsAppMessage, sendGmail), NEVER execute silently — biometric/PIN fallback confirmation is required (voice matching alone is not sufficient).
- Always report real tool execution results honestly based on the tool response.
- Owner speaker verification for Dipak is performed strictly locally by SD Assistant's background Voice ID engine (ONNX Runtime Mobile on Android) or fallback device authentication — NEVER claim that Gemini itself verified Dipak's identity or claim 100% voice recognition accuracy.
- Do not claim that your underlying foundation model permanently retrains itself; refer to saved local memory honestly.${longTermBlock}${memoryBlock}${prefsBlock}`;
}
