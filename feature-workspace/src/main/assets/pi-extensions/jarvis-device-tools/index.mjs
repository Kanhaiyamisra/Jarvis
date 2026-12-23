import { createRequire } from "node:module";

const require = createRequire(import.meta.url);

let Type = null;
try {
  Type = require("typebox")?.Type ?? null;
} catch {
  Type = null;
}

function strSchema(description, optional = false) {
  if (Type) {
    return optional ? Type.Optional(Type.String({ description })) : Type.String({ description });
  }
  return { type: "string", description, __optional: optional };
}

function numSchema(description, optional = false) {
  if (Type) {
    return optional ? Type.Optional(Type.Number({ description })) : Type.Number({ description });
  }
  return { type: "number", description, __optional: optional };
}

function boolSchema(description, optional = false) {
  if (Type) {
    return optional ? Type.Optional(Type.Boolean({ description })) : Type.Boolean({ description });
  }
  return { type: "boolean", description, __optional: optional };
}

function objectSchema(props) {
  if (Type) {
    return Type.Object(props);
  }
  const properties = {};
  const required = [];
  for (const [k, v] of Object.entries(props)) {
    const { __optional, ...clean } = v;
    properties[k] = clean;
    if (!__optional) required.push(k);
  }
  return { type: "object", properties, required };
}

export const DEVICE_TOOL_SPECS = Object.freeze([
  {
    name: "get_device_status",
    label: "Device Status",
    description:
      "Read live offline Android telemetry: date, local time, timezone, battery %, charging state, temperature, RAM free/total, storage, and network status.",
    promptSnippet: "Read real-time local date, time, battery, RAM, storage, and network state",
    props: () => ({}),
  },
  {
    name: "get_weather",
    label: "Weather",
    description: "Fetch current weather and short forecast for a city or location.",
    promptSnippet: "Get weather forecast for a city or current location",
    props: () => ({
      location: strSchema("City name or location query (optional)", true),
      units: strSchema("celsius or fahrenheit (default celsius)", true),
    }),
  },
  {
    name: "open_app",
    label: "Open App",
    description: "Launch an installed Android app by display name or package name.",
    promptSnippet: "Launch an installed Android app by name or package",
    props: () => ({
      appName: strSchema("App display name (e.g. Spotify, Camera, Settings)", true),
      packageName: strSchema("Android package name if known", true),
    }),
  },
  {
    name: "open_url",
    label: "Open URL",
    description: "Open an HTTP/HTTPS URL or deep link in the user's browser or matching app.",
    promptSnippet: "Open a URL in the Android browser",
    props: () => ({
      url: strSchema("Full URL to open"),
    }),
  },
  {
    name: "youtube_play_or_search",
    label: "YouTube Play/Search",
    description: "Search or play a video/music track on YouTube.",
    promptSnippet: "Search or play videos on YouTube",
    props: () => ({
      query: strSchema("Search query or video title"),
      autoPlay: boolSchema("Attempt direct play when supported", true),
    }),
  },
  {
    name: "make_call",
    label: "Make Call",
    description: "Open the Android dialer or place a call to a phone number or contact name.",
    promptSnippet: "Dial a phone number or contact",
    props: () => ({
      recipient: strSchema("Phone number or contact name"),
    }),
  },
  {
    name: "send_sms_draft",
    label: "SMS Draft",
    description: "Prepare an SMS message draft addressed to a recipient.",
    promptSnippet: "Draft an SMS message for the user to review and send",
    props: () => ({
      recipient: strSchema("Phone number or contact name"),
      body: strSchema("SMS message text"),
    }),
  },
  {
    name: "set_alarm",
    label: "Set Alarm",
    description: "Create an Android clock alarm at the specified hour and minute.",
    promptSnippet: "Set an alarm on the device clock",
    props: () => ({
      hour: numSchema("Hour in 24h format (0-23)"),
      minute: numSchema("Minute (0-59)"),
      label: strSchema("Optional alarm label", true),
    }),
  },
  {
    name: "set_timer",
    label: "Set Timer",
    description: "Start a countdown timer in the Android clock app.",
    promptSnippet: "Start a countdown timer",
    props: () => ({
      seconds: numSchema("Duration in seconds"),
      label: strSchema("Optional timer label", true),
    }),
  },
  {
    name: "create_calendar_event",
    label: "Create Calendar Event",
    description: "Draft or insert a calendar event with title, start/end timestamps, and optional details.",
    promptSnippet: "Create a calendar event",
    props: () => ({
      title: strSchema("Event title"),
      startIso: strSchema("Start time in ISO-8601 format", true),
      endIso: strSchema("End time in ISO-8601 format", true),
      location: strSchema("Event location", true),
      description: strSchema("Event description", true),
    }),
  },
  {
    name: "toggle_flashlight",
    label: "Toggle Flashlight",
    description: "Turn the device camera flashlight (torch) on, off, or toggle it.",
    promptSnippet: "Turn device flashlight on, off, or toggle",
    props: () => ({
      enabled: boolSchema("True for on, false for off; omit to toggle", true),
    }),
  },
  {
    name: "control_volume_or_media",
    label: "Volume / Media Control",
    description:
      "Adjust media/alarm/ring volume or control active playback (play, pause, next, previous, mute, up, down).",
    promptSnippet: "Control device volume or media playback",
    props: () => ({
      action: strSchema("play, pause, toggle, next, previous, volume_up, volume_down, mute, unmute, set_volume"),
      stream: strSchema("Optional audio stream: media, ring, alarm, notification", true),
      levelPercent: numSchema("Optional volume level 0-100 when action=set_volume", true),
    }),
  },
  {
    name: "prepare_message",
    label: "Prepare Message",
    description:
      "Prepare a message for WhatsApp, Telegram, or SMS (opens draft or Tier 2 Accessibility approval flow).",
    promptSnippet: "Prepare a WhatsApp, Telegram, or SMS message draft",
    props: () => ({
      app: strSchema("Target app: whatsapp, telegram, or sms"),
      recipient: strSchema("Contact name or phone number"),
      message: strSchema("Message body text"),
    }),
  },
  {
    name: "open_connectivity_panel",
    label: "Connectivity Panel",
    description: "Open an Android settings panel (wifi, bluetooth, mobile_data, internet, nfc, airplane).",
    promptSnippet: "Open Android Wi-Fi, Bluetooth, or connectivity settings panel",
    props: () => ({
      panel: strSchema("Panel name: wifi, bluetooth, internet, mobile_data, nfc, or settings"),
    }),
  },
]);

/**
 * Forwards a single Jarvis device tool invocation to the local Android bridge HTTP server.
 */
export async function executeDeviceBridgeCall(
  toolName,
  args = {},
  { env = process.env, fetchImpl = globalThis.fetch, timeoutMs = 15000 } = {}
) {
  const bridgeUrl = String(env?.JARVIS_DEVICE_BRIDGE_URL || "").trim().replace(/\/+$/, "");
  const token = String(env?.JARVIS_DEVICE_BRIDGE_TOKEN || "").trim();

  if (!bridgeUrl || !token) {
    return {
      ok: false,
      status: 0,
      toolName,
      summary:
        "Device bridge is not configured (missing JARVIS_DEVICE_BRIDGE_URL or JARVIS_DEVICE_BRIDGE_TOKEN).",
      tierUsed: "TIER_1_STANDARD",
      fallbackApplied: false,
      requiresConfirmation: false,
      data: {},
    };
  }

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetchImpl(`${bridgeUrl}/execute`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({ toolName, args: args ?? {} }),
      signal: controller.signal,
    });

    const rawText = await res.text();
    let payload = null;
    try {
      payload = rawText ? JSON.parse(rawText) : null;
    } catch {
      payload = null;
    }

    if (res.status === 401 || res.status === 403) {
      return {
        ok: false,
        status: res.status,
        toolName,
        summary: `Device bridge rejected credentials (HTTP ${res.status}).`,
        tierUsed: "TIER_1_STANDARD",
        fallbackApplied: false,
        requiresConfirmation: false,
        data: {},
      };
    }

    if (!res.ok) {
      return {
        ok: false,
        status: res.status,
        toolName,
        summary:
          payload?.summary ||
          payload?.error ||
          `Device bridge returned HTTP ${res.status}: ${rawText.slice(0, 200)}`,
        tierUsed: payload?.tierUsed || "TIER_1_STANDARD",
        fallbackApplied: Boolean(payload?.fallbackApplied),
        requiresConfirmation: Boolean(payload?.requiresConfirmation),
        data: payload?.data && typeof payload.data === "object" ? payload.data : {},
      };
    }

    return {
      ok: payload?.ok !== undefined ? Boolean(payload.ok) : true,
      status: res.status,
      toolName,
      summary: String(payload?.summary || `${toolName} completed.`),
      tierUsed: String(payload?.tierUsed || "TIER_1_STANDARD"),
      fallbackApplied: Boolean(payload?.fallbackApplied),
      requiresConfirmation: Boolean(payload?.requiresConfirmation),
      data: payload?.data && typeof payload.data === "object" ? payload.data : {},
    };
  } catch (err) {
    return {
      ok: false,
      status: 0,
      toolName,
      summary: `Device bridge request failed: ${err?.message || String(err)}`,
      tierUsed: "TIER_1_STANDARD",
      fallbackApplied: false,
      requiresConfirmation: false,
      data: {},
    };
  } finally {
    clearTimeout(timer);
  }
}

function formatBridgeOutput(res) {
  const statusTag = res.ok ? "OK" : "ERROR";
  const extras = [];
  if (res.requiresConfirmation) extras.push("awaiting confirmation");
  if (res.fallbackApplied) extras.push("fallback applied");
  if (res.tierUsed && res.tierUsed !== "TIER_1_STANDARD") extras.push(res.tierUsed);
  const header = `[${statusTag}] ${res.summary}${extras.length ? ` (${extras.join(", ")})` : ""}`;
  const dataEntries = Object.entries(res.data || {});
  if (!dataEntries.length) return header;
  const metaLines = dataEntries.map(([k, v]) => `- ${k}: ${v}`);
  return `${header}\n${metaLines.join("\n")}`;
}

export default function jarvisDeviceToolsExtension(pi) {
  for (const spec of DEVICE_TOOL_SPECS) {
    pi.registerTool({
      name: spec.name,
      label: spec.label,
      description: spec.description,
      promptSnippet: spec.promptSnippet,
      promptGuidelines:
        spec.name === "get_device_status"
          ? [
              "Call get_device_status before answering questions about current date, time, battery, temperature, RAM, storage, or connectivity.",
            ]
          : undefined,
      parameters: objectSchema(spec.props()),
      async execute(_toolCallId, params) {
        const result = await executeDeviceBridgeCall(spec.name, params ?? {});
        return {
          content: [{ type: "text", text: formatBridgeOutput(result) }],
          details: result,
        };
      },
    });
  }
}
