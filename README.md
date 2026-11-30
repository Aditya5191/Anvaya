# Anvaya

**A voice-first, multilingual accessibility assistant that operates your Android phone for you.**

Anvaya is built for people who are blind or have low vision, elderly users, and people with limited hand movement in India. You say what you want — *"message Rochelle that I'm running late"*, *"what's on my screen?"*, *"kal ka calendar batao"* — and Anvaya opens the apps, reads the screen, taps, types, and speaks back the result in natural Indian English or Hindi.

Under the hood, Anvaya runs on the **Android-MCP automation engine** (also in this repo): an accessibility-first, policy-enforced layer that gives an AI structured awareness of the screen and safe control of the phone — without screenshots or silent background actions.

---

## Highlights

- **Talk from anywhere** — hold the power button (Anvaya is the phone's default digital assistant) and a floating panel drops down over whatever app you're in.
- **Does the work for you** — opens apps, reads and describes screens, taps buttons, types messages, makes calls, sends SMS and WhatsApp messages, checks the calendar and notifications.
- **Fast and decisive** — acts immediately with the fewest steps, and only asks when something is ambiguous (two contacts with the same name), missing, or irreversible (payments, deletions).
- **Remembers you** — on-device memory of your profile, contact nicknames ("mom", "my boss"), and past conversations.
- **Natural Indian voices** — Indian English and Hindi voices, with Hindi replies spoken in a Hindi voice automatically.
- **Hands-free friendly** — dictate with Wispr Flow (or any voice keyboard); requests send automatically when you stop speaking.
- **Private by design** — no audio recording, memory stays on the phone, and banking, payment, password, and 2FA apps are off-limits.

---

## How Anvaya Works

```mermaid
flowchart LR
    Trigger["Hold power button<br/>(default digital assistant)"] --> Panel["Floating assistant panel<br/>(over any app)"]
    Panel -- "dictated text<br/>(Wispr Flow / voice keyboard)" --> Agent["On-device agent<br/>(system prompt + memory)"]
    Agent <-- "HTTPS, text only" --> LLM["LLM provider<br/>(OpenAI-compatible endpoint)"]
    Agent --> Tools["Tool executor<br/>(Android-MCP handlers)"]
    Tools --> A11y["Accessibility service<br/>(read screen, tap, type)"]
    Agent --> Voice["Spoken reply<br/>(Indian English / Hindi TTS)"]
```

- **Standalone agent on the phone.** The agent loop runs inside the app and calls the device handlers directly (apps, UI tree, touch, contacts, SMS, calendar, notifications). No PC or MCP round-trip is needed to control the phone.
- **Fast, screen-aware actions.** Every action (launch, click, type, scroll, back) returns a compact description of the updated screen, so the model acts on it immediately instead of spending extra steps re-reading the UI.
- **Standing system prompt.** The agent always follows the same instructions ([`SystemPrompt.kt`](android-companion/app/src/main/java/com/androidmcp/companion/anvaya/agent/SystemPrompt.kt)): act immediately, use the fewest steps, keep spoken replies short, and only confirm when a contact is ambiguous, information is missing, or an action is irreversible.
- **Personal memory.** Local SQLite + FTS4 stores the user profile, contact nicknames, and past conversations; relevant memories are added to each request.
- **Conversational onboarding.** First launch asks for your name, language, speech pace, accessibility needs, and what to call the assistant.
- **Natural voices.** Replies are spoken with Indian English / Hindi voices (Sarvam Bulbul speakers via an optional TTS endpoint, falling back to the phone's Google TTS voices).

### Opening Anvaya

| Trigger | Notes |
| --- | --- |
| **Hold the power button** | Set Anvaya as the default assistant (Settings → Default apps → Digital assistant app), and set the power button's press-and-hold action to *Voice assistant*. The bottom-corner assistant swipe works too. |
| **Notification "Talk" button** | Anvaya keeps a small ongoing notification with a Talk action. |
| **Open the app** | Full chat view with history, settings, and the voice picker. |

A floating panel drops down over the current app with a text box. Dictate your request; it's sent automatically when you stop speaking. While Anvaya works, the panel shrinks to a status pill ("Thinking…", "Working: launch app") so the app underneath stays usable, then it shows and speaks the reply. If the phone is locked, Anvaya opens as soon as it's unlocked.

---

## Getting Started

### Prerequisites

- **Phone:** Android **10+** (API 29+), USB Debugging enabled for the first install.
- **PC (to build):** JDK **21** and the Android SDK (Android Studio installs both).
- **An LLM endpoint** the phone can reach, compatible with OpenAI chat completions and tool calling.

### 1. Build & install

Connect your phone over USB and run:

```powershell
.\scripts\build-and-install.ps1 -Install
```

This builds the APK, archives a versioned copy into `build/`, and installs it. If Gradle isn't on your PATH, build with the bundled wrapper instead:

```powershell
cd android-companion
.\gradlew.bat assembleDebug
```

### 2. Set up Anvaya on the phone

1. Open **Anvaya** and answer the onboarding questions.
2. Accept the prompts Anvaya shows: **Display over other apps**, the **Android MCP Accessibility Bridge** accessibility service, Contacts, Calendar, and Notifications. *(On Android 13–15 sideloads, if the accessibility toggle is greyed out, open App Info → `⋮` → **Allow restricted settings** first.)*
3. Make Anvaya the default assistant: **Settings → Default apps → Digital assistant app → Anvaya**, then set the power button's press-and-hold to **Voice assistant**.
4. Install **Wispr Flow** (or use any voice keyboard) for dictation.

### 3. Connect it to an LLM

In **⚙ Settings**, set the **LLM Server URL** (plus API key and model if your endpoint needs them). Anvaya calls:

- `POST {url}/v1/chat/completions` — OpenAI-compatible chat completions with function/tool calling.
- *(Optional)* `POST {url}/v1/tts` — JSON `{"text", "speaker", "language_code", "pace"}` → `audio/mpeg`, used for the Sarvam voices.

Then pick a voice under **⚙ → Choose voice** (tap to preview).

---

## Privacy

- No audio is recorded or stored by Anvaya; speech-to-text happens in your keyboard (Wispr Flow).
- Memory, profile, and conversation history stay on the device.
- Only the request text, a short memory context, and compact screen descriptions are sent to the configured LLM endpoint; reply text is sent to the TTS endpoint when a cloud voice is selected.
- Password managers, 2FA apps, banking, and payment apps are blocked; Anvaya hands those steps back to you.

---

## Under the Hood: Android-MCP Automation Engine

Anvaya's device control comes from **Android-MCP**, which can also be used on its own: a Python **`FastMCP`** stdio host server (`host-mcp/`) paired with the unrooted Kotlin companion app (`android-companion/`, Android 10+ / target SDK 35). It gives any MCP client (Claude Desktop, Cursor, Antigravity, custom agents) structured semantic UI awareness, touch & navigation control, real-time accessibility event streaming, guarded native Android intents, persisted task recovery, and multi-step workflow execution.

### Engine highlights

- **56 MCP Tools across 7 Capability Sets + Diagnostics** — from semantic UI tree inspection and snapshot diffs to multi-stroke gestures, declarative JSON workflows, and user intervention handoff. See [docs/TOOLS_REFERENCE.md](docs/TOOLS_REFERENCE.md).
- **Three Connection Modes**:
  - **`adb`** (USB): Connects over `adb forward tcp:8765 tcp:8765` to the companion bound strictly to `127.0.0.1:8765`.
  - **`wifi`** (Wireless LAN): Direct connection to the phone over Wi-Fi protected by a constant-time Bearer pairing token (`Authorization: Bearer <token>` / `X-MCP-Token`) across HTTP and `/ws/events`.
  - **`mock`** (Local Simulator): Deterministic in-memory `MockDeviceBridge` for Windows/Linux development and CI without a physical phone.
- **No Silent Mutations by Default**: `ANDROID_MCP_ALLOW_SILENT_MUTATIONS=false` blocks hidden background calendar creation (`mode="create"`) and background notification replies so actions execute visibly on screen or via user-confirmed prepare screens.
- **Dual Policy Engine (Host + On-Device)**: Blocks password managers, 2FA authenticators, and payment/UPI apps by default, redacts `isPassword` UI nodes and trace secrets before SQLite persistence, and restricts dangerous URI schemes (`file`, `javascript`, `data`).
- **Snapshot-Scoped Stability & Safe Retry Gating**: Clicks and text edits validate `(snapshot_id, element_id)` pairs to avoid stale-screen mis-taps, while `retry_safe_action` blocks blind retries of mutating clicks or text entry unless explicitly marked safe.

### Engine architecture

```mermaid
flowchart LR
    Client["MCP Client<br/>(Claude Desktop / Antigravity / Cursor / Python)"] <-- "stdio (JSON-RPC)" --> Host["Python Host MCP Server<br/>(FastMCP + PolicyEngine + SQLite)"]
    Host -- "mock mode" --> Mock["MockDeviceBridge"]
    Host <-- "ADB / Wi-Fi HTTP + WebSocket (/ws/events)" --> Companion["Kotlin Companion App<br/>(LocalMcpBridgeServer)"]
    Companion --> A11y["McpAccessibilityService<br/>(UI Tree, Focus, Dispatch Gestures)"]
    Companion --> Notif["McpNotificationListenerService"]
    Companion --> System["Android Handlers<br/>(Apps, Contacts, Calendar, SAF, Intervention)"]
```

For transport details, snapshot diff mechanics, and security enforcement layers, read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

### Capability Sets (56 Tools)

| Set | Count | Summary | Reference Module |
| --- | :---: | --- | --- |
| **Diagnostics** | 1 | Bridge readiness, transport mode, SDK & service status | [server.py](host-mcp/src/android_mcp/server.py) |
| **1. App Management** | 6 | List apps, fuzzy/alias resolution, launch, foreground inspection, settings, deep links | [app_management.py](host-mcp/src/android_mcp/tools/app_management.py) |
| **2. UI Understanding** | 8 | Pruned/raw semantic UI tree, search, element details, focus, windows, actions, UI diffs, waits | [ui_understanding.py](host-mcp/src/android_mcp/tools/ui_understanding.py) |
| **3. Touch & Navigation** | 11 | Snapshot-scoped clicks, long-clicks, text input, scrolling, bounded taps/swipes, global navigation | [touch_navigation.py](host-mcp/src/android_mcp/tools/touch_navigation.py) |
| **4. Events & Observation** | 6 | Real-time `/ws/events` subscriptions, UI wait conditions, notifications, post-action verification, SQLite trace queries | [events_observation.py](host-mcp/src/android_mcp/tools/events_observation.py) |
| **5. Native Integrations** | 10 | Contacts search, dialer prep, notifications, SMS composer, calendar query/prep, SAF document pick/share, safe URI open | [native_integrations.py](host-mcp/src/android_mcp/tools/native_integrations.py) |
| **6. Execution & Recovery** | 9 | Persisted SQLite tasks (`start`, `pause`, `resume`, `cancel`, `status`), preconditions, postconditions, typed dispatch, safe retries | [execution_recovery.py](host-mcp/src/android_mcp/tools/execution_recovery.py) |
| **7. Advanced Controls** | 5 | Multi-stroke gestures, shortcut/deep-link discovery, declarative JSON workflows, device context, user intervention UI | [advanced_controls.py](host-mcp/src/android_mcp/tools/advanced_controls.py) |

Full tool signatures and parameter tables are documented in [docs/TOOLS_REFERENCE.md](docs/TOOLS_REFERENCE.md).

### Running the MCP server (developers)

Requires Python **3.10+** (and `adb` for USB mode).

```powershell
cd host-mcp
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -e ".[dev]"
```

Run the automated test suite in **Mock Mode** (no phone required):

```powershell
cd ..
.\scripts\run-tests.ps1
```

Or run the interactive REPL / smoke runner against the mock device:

```powershell
cd host-mcp
.\.venv\Scripts\python.exe scripts\manual_test.py --mode mock --smoke-set7
.\.venv\Scripts\python.exe scripts\manual_test.py --mode mock --repl
```

To connect a real phone, open the **MCP Bridge Setup** screen (`adb shell am start -n com.androidmcp.companion/.MainActivity`), enable the accessibility service there (and optionally **Notification Access** for `get_notification_events` / `read_notifications`), then choose a transport:

**USB ADB mode (default)** — keep **USB Mode (`127.0.0.1`)** selected, tap **Start Bridge**, install with `.\scripts\build-and-install.ps1 -Install -Forward` (or run `adb forward tcp:8765 tcp:8765`), and verify:

```powershell
.\scripts\run-tests.ps1 -Mode adb -SmokeSet 7
```

**Wi-Fi mode (no cable)** — switch to **Wi-Fi Mode (`0.0.0.0`)**, tap **Start Bridge**, note the **Phone Wi-Fi IP** and **Pairing Token** shown on screen, unplug USB, and verify:

```powershell
.\scripts\run-tests.ps1 -Mode wifi -PhoneHost <PHONE_WIFI_IP> -Token <PAIRING_TOKEN> -SmokeSet 7
```

### MCP client configuration

Update the path placeholders in the template matching your client (`<PATH_TO_ANDROID_MCP>` -> your local checkout path, and `<PHONE_WIFI_IP>` / `<PAIRING_TOKEN>` for Wi-Fi mode):

- **Claude Desktop (Windows / macOS):**
  - USB ADB: [configs/claude_desktop_config.json](configs/claude_desktop_config.json)
  - Wi-Fi: [configs/claude_desktop_config.wifi.json](configs/claude_desktop_config.wifi.json)
  - *(Windows Store / MSIX Claude Desktop stores config under `%LOCALAPPDATA%\Packages\Claude_pzs8sxrjxfjjc\LocalCache\Roaming\Claude\claude_desktop_config.json` — save UTF-8 without BOM.)*
- **Antigravity IDE:** [configs/antigravity_mcp_config.json](configs/antigravity_mcp_config.json)
- **Cursor / VS Code:** [configs/cursor_mcp.json](configs/cursor_mcp.json)
- **Custom Python Client:** See runnable example in [examples/python_client.py](examples/python_client.py):

```powershell
$env:ANDROID_MCP_MODE = "mock"
.\host-mcp\.venv\Scripts\python.exe examples\python_client.py
```

### Configuration reference

See [.env.example](.env.example) for all supported runtime flags:

| Variable | Default | Description |
| --- | --- | --- |
| `ANDROID_MCP_MODE` | `adb` | Transport adapter: `adb`, `wifi`, or `mock` |
| `ANDROID_MCP_HOST` | `127.0.0.1` | Companion IP (`127.0.0.1` for ADB, phone LAN IP for Wi-Fi) |
| `ANDROID_MCP_PORT` | `8765` | Companion HTTP/WebSocket port |
| `ANDROID_MCP_TOKEN` | *unset* | Required Bearer pairing token in `wifi` mode |
| `ANDROID_MCP_AUTO_FORWARD` | `true` | Automatically run `adb forward tcp:8765 tcp:8765` in `adb` mode |
| `ANDROID_MCP_STRICT_TASKS` | `false` | Require `start_task()` authorization before any mutating tool call |
| `ANDROID_MCP_ALLOW_SILENT_MUTATIONS` | `false` | Keep `false` to block silent background calendar inserts and notification replies |
| `ANDROID_MCP_DATA_DIR` | `~/.android-mcp` | Directory for SQLite (`traces.db`) and custom workflows (`workflows/*.json`) |

### Declarative saved workflows

Workflows live in `~/.android-mcp/workflows/` (with bundled examples in [host-mcp/workflows/](host-mcp/workflows)) and run via `run_saved_workflow(workflow_name, variables=..., dry_run=...)`:

```json
{
  "name": "open_settings_wifi",
  "description": "Open Android Settings, wait for it to render, and verify Settings is in the foreground.",
  "steps": [
    {
      "action_type": "launch_app",
      "params": { "package_name": "com.android.settings" },
      "stop_on_failure": true
    },
    {
      "action_type": "wait_for_ui_change",
      "params": { "package_name": "com.android.settings", "timeout_ms": 4000, "settle_ms": 250 },
      "postcondition": { "expected_package": "com.android.settings", "state": "present" },
      "stop_on_failure": true
    }
  ]
}
```

---

## Repository Structure

```text
Anvaya/
├── README.md
├── CLAUDE.md                          # Project guide
├── .env.example                       # Supported ANDROID_MCP_* environment variables
├── .mcp.json                          # Workspace MCP stdio definition template
├── docs/
│   ├── ARCHITECTURE.md                # Engine topology, protocols, and security design
│   └── TOOLS_REFERENCE.md             # Complete 56-tool parameter & behavior reference
├── configs/                           # Claude Desktop / Antigravity / Cursor MCP configs
├── examples/
│   └── python_client.py               # Minimal async MCP Python client example
├── scripts/
│   ├── build-and-install.ps1          # Build, version-archive, install APK, and forward ADB
│   └── run-tests.ps1                  # Run pytest suite or per-set smoke tests
├── host-mcp/                          # Android-MCP Python server (FastMCP, policy engine, SQLite, tool sets, tests)
└── android-companion/
    ├── gradlew / gradlew.bat          # Gradle wrapper (no global Gradle install needed)
    └── app/                           # Kotlin Android app (minSdk 29, targetSdk 35)
        └── src/main/java/com/androidmcp/companion/
            ├── anvaya/                # Anvaya assistant
            │   ├── agent/             # Agent loop, system prompt, tool definitions & executor, LLM client
            │   ├── assist/            # Default digital assistant integration
            │   ├── context/           # On-device memory (SQLite + FTS4)
            │   ├── onboarding/        # Conversational onboarding
            │   ├── service/           # Foreground service + floating assistant panel
            │   └── voice/             # Text-to-speech (cloud voices + phone fallback)
            └── handlers/ accessibility/ server/ ...   # Android-MCP bridge + device handlers
```

---

## Troubleshooting

- **Anvaya panel doesn't appear:** Allow **Display over other apps** for Anvaya, and check it's the default digital assistant with the power button's press-and-hold set to *Voice assistant*.
- **Anvaya says it can't reach the AI server:** Make sure the phone can reach the LLM endpoint (same network, or a public URL) and that **⚙ → LLM Server URL** is correct.
- **Anvaya can't tap or type in other apps:** Turn on **Android MCP Accessibility Bridge** in Accessibility settings.
- **Accessibility toggle greyed out ("Restricted settings") on Android 13–15:** Go to **Settings → Apps → Anvaya → `⋮` (top right) → Allow restricted settings**, then re-enable Accessibility.
- **`INSTALL_FAILED_VERIFICATION_FAILURE` (ColorOS / OxygenOS):** The phone shows an "Install via USB" prompt during `adb install`; tap **Install** before it times out.
- **`401 Unauthorized` in Wi-Fi mode (MCP server):** Verify the latest Pairing Token shown in MCP Bridge Setup matches `ANDROID_MCP_TOKEN` (the token rotates when switching/restarting Wi-Fi mode or if regenerated).
- **Phone unreachable over Wi-Fi (MCP server):** Ensure your PC and phone are on the same LAN/subnet without AP client isolation, and that the companion foreground service is running.
- **`adb forward` fails on USB:** Check `adb devices` shows `<serial> device` (not `unauthorized`) and re-run `adb forward tcp:8765 tcp:8765`.
