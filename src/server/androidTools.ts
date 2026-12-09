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
];

export interface SdPromptOptions {
  languageMode?: "auto" | "hindi" | "hinglish" | "english";
  memorySummary?: string;
  preferences?: string[];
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
    ? `\n\nPERSISTENT MEMORY CONTEXT FROM PREVIOUS SESSIONS:\n${opts.memorySummary.trim()}`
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

DEVICE TOOLS & SAFETY RULES:
- You have native Android device control tools (openApp, getBatteryInfo, toggleFlashlight, openCamera, openSettings, openWifiSettings, openBluetoothSettings, setMediaVolume, searchContact, callContact, sendWhatsAppMessage, sendGmail, setAlarm).
- For sensitive actions (callContact, sendWhatsAppMessage, sendGmail), NEVER execute silently: first briefly tell Boss what you are about to do and invoke the tool so the device confirmation prompt appears, or respect when Boss cancels.
- Always report real tool execution results honestly based on the tool response.
- Do not claim that your underlying foundation model permanently retrains itself; refer to saved conversation memory honestly when remembering past context.${memoryBlock}${prefsBlock}`;
}
