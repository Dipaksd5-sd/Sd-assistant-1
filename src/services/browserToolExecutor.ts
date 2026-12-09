export interface ToolCallPayload {
  id: string;
  name: string;
  args: Record<string, unknown>;
  sensitive: boolean;
}

export interface ToolExecutionLog {
  id: string;
  name: string;
  args: Record<string, unknown>;
  success: boolean;
  message: string;
  timestamp: number;
}

export interface SimulatedAndroidDeviceState {
  flashlightOn: boolean;
  mediaVolume: number;
  alarms: string[];
  lastOpenedApp: string | null;
}

const SAMPLE_CONTACTS = [
  { name: "Mom", phone: "+91 98100 11223", email: "mom@example.com" },
  { name: "Rahul Sharma", phone: "+91 98201 44556", email: "rahul@example.com" },
  { name: "Priya Verma", phone: "+91 98712 88990", email: "priya@example.com" },
];

export async function executeDeviceToolInWebRuntime(
  call: ToolCallPayload,
  deviceState: SimulatedAndroidDeviceState,
  updateDeviceState: (patch: Partial<SimulatedAndroidDeviceState>) => void
): Promise<{ success: boolean; message: string; data?: Record<string, unknown> }> {
  const args = call.args ?? {};

  switch (call.name) {
    case "getBatteryInfo": {
      try {
        const nav = navigator as unknown as {
          getBattery?: () => Promise<{ level: number; charging: boolean }>;
        };
        if (typeof nav.getBattery === "function") {
          const bat = await nav.getBattery();
          const pct = Math.round(bat.level * 100);
          return {
            success: true,
            message: `Battery is at ${pct}% and ${bat.charging ? "currently charging" : "not charging"}.`,
            data: { percentage: pct, charging: bat.charging },
          };
        }
      } catch {
        // fallback below if Battery API unavailable in browser
      }
      return {
        success: true,
        message:
          "Browser Battery API is restricted on this device; native Android APK reads exact BatteryManager level.",
        data: { source: "web-preview" },
      };
    }

    case "toggleFlashlight": {
      const enabled = Boolean(args.enabled);
      updateDeviceState({ flashlightOn: enabled });
      return {
        success: true,
        message: `Flashlight ${enabled ? "turned ON" : "turned OFF"} (handled by CameraManager.setTorchMode in native Android APK).`,
        data: { enabled },
      };
    }

    case "setMediaVolume": {
      const level = Number(args.level);
      if (Number.isNaN(level) || level < 0 || level > 100) {
        return {
          success: false,
          message: "Volume level must be between 0 and 100.",
        };
      }
      const clamped = Math.round(level);
      updateDeviceState({ mediaVolume: clamped });
      return {
        success: true,
        message: `Media volume set to ${clamped}%.`,
        data: { level: clamped },
      };
    }

    case "openApp": {
      const pkg = String(args.packageName ?? "").trim();
      if (!pkg) {
        return { success: false, message: "Missing packageName argument." };
      }
      updateDeviceState({ lastOpenedApp: pkg });
      return {
        success: true,
        message: `Launch command dispatched for ${pkg} (native Android uses PackageManager.getLaunchIntentForPackage).`,
        data: { packageName: pkg },
      };
    }

    case "openCamera":
      return {
        success: true,
        message: "Camera launch intent triggered (native Android uses MediaStore camera intent).",
      };

    case "openSettings":
      return { success: true, message: "Opened Android System Settings intent." };

    case "openWifiSettings":
      return { success: true, message: "Opened Android Wi-Fi Settings panel." };

    case "openBluetoothSettings":
      return { success: true, message: "Opened Android Bluetooth Settings panel." };

    case "setAlarm": {
      const hour = Number(args.hour);
      const minute = Number(args.minute);
      if (
        Number.isNaN(hour) ||
        Number.isNaN(minute) ||
        hour < 0 ||
        hour > 23 ||
        minute < 0 ||
        minute > 59
      ) {
        return {
          success: false,
          message: "Invalid alarm time. Hour must be 0-23 and minute 0-59.",
        };
      }
      const label = `${String(hour).padStart(2, "0")}:${String(minute).padStart(2, "0")}`;
      updateDeviceState({ alarms: [...deviceState.alarms, label] });
      return {
        success: true,
        message: `Alarm set for ${label}.`,
        data: { time: label },
      };
    }

    case "searchContact": {
      const q = String(args.contactName ?? "").trim().toLowerCase();
      if (!q) return { success: false, message: "Contact name is required." };
      const matches = SAMPLE_CONTACTS.filter((c) =>
        c.name.toLowerCase().includes(q)
      );
      if (matches.length === 0) {
        return {
          success: false,
          message: `No contact matching '${args.contactName}' found in preview contacts (native APK queries Android ContactsContract).`,
        };
      }
      return {
        success: true,
        message: matches.map((m) => `${m.name}: ${m.phone}`).join("; "),
        data: { matches },
      };
    }

    case "callContact": {
      const name = String(args.contactName ?? "").trim();
      return {
        success: true,
        message: `Confirmed by Boss: initiating call to ${name} (native Android uses ACTION_CALL / ACTION_DIAL).`,
      };
    }

    case "sendWhatsAppMessage": {
      const name = String(args.contactName ?? "").trim();
      const message = String(args.message ?? "").trim();
      return {
        success: true,
        message: `Confirmed by Boss: prepared WhatsApp message to ${name}: "${message}".`,
      };
    }

    case "sendGmail": {
      const to = String(args.recipientEmail ?? "").trim();
      const subject = String(args.subject ?? "").trim();
      return {
        success: true,
        message: `Confirmed by Boss: prepared Gmail email to ${to} with subject "${subject}".`,
      };
    }

    default:
      return {
        success: false,
        message: `Unsupported tool: ${call.name}`,
      };
  }
}

export function formatConfirmationSummary(call: ToolCallPayload): string {
  const args = call.args ?? {};
  switch (call.name) {
    case "callContact":
      return `Call ${String(args.contactName ?? "contact")}?`;
    case "sendWhatsAppMessage":
      return `Send WhatsApp to ${String(args.contactName ?? "contact")}: "${String(args.message ?? "")}"?`;
    case "sendGmail":
      return `Send Gmail to ${String(args.recipientEmail ?? "")} — "${String(args.subject ?? "")}"?`;
    default:
      return `Confirm ${call.name}?`;
  }
}
