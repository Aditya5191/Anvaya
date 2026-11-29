# Architecture

Android-MCP splits responsibility cleanly between a **host-side Python MCP server** (`host-mcp/`) and an **on-device Kotlin Companion App** (`android-companion/`) using Android's accessibility, notification, and intent APIs without root access or screenshot polling.

## System Topology

```mermaid
flowchart LR
    Client["MCP Client<br/>(Claude Desktop / Antigravity / Cursor / Python)"] <-- "MCP stdio" --> Server["Host MCP Server<br/>(FastMCP + Dual Policy + SQLite)"]
    Server -- "Mock Mode" --> Mock["MockDeviceBridge<br/>(Deterministic Simulator)"]
    Server <-- "USB ADB<br/>127.0.0.1:8765" --> Bridge["Ktor CIO Server<br/>(LocalMcpBridgeServer)"]
    Server <-- "Wi-Fi + Bearer Token<br/>0.0.0.0:8765 + /ws/events" --> Bridge
    Bridge --> A11y["McpAccessibilityService<br/>(Snapshots, Actions, Gestures)"]
    Bridge --> Notif["McpNotificationListenerService<br/>(Authorized Notification Stream)"]
    Bridge --> Intents["Android Platform Handlers<br/>(PackageManager, Contacts, Calendar, SAF, Intervention)"]
```

## Components

### 1. Host MCP Server (`host-mcp/src/android_mcp/`)
- **`server.py`**: Initializes `FastMCP`, `Settings`, `PolicyEngine`, `TraceStore`, and selects either `MockDeviceBridge` or `AdbCompanionBridge` (`adb` / `wifi`).
- **`bridge/`**:
  - `base.py`: Abstract `DeviceBridge` interface implemented identically by both adapters.
  - `adb_bridge.py`: Async `httpx` HTTP + `websockets` client talking to the phone over `adb forward tcp:8765 tcp:8765` or direct Wi-Fi with `Authorization: Bearer <token>`.
  - `mock_bridge.py`: Stateful in-memory phone simulator for offline development and automated pytest suites.
- **`policy/engine.py`**: Host-side half of the Dual Policy Engine:
  - Blocks password managers, 2FA authenticators, and payment/UPI apps by default (`DEFAULT_BLOCKED_PACKAGES`).
  - Blocks dangerous URI schemes (`file`, `javascript`, `data`) and validates deep-link schemes.
  - Redacts `isPassword` fields and secrets matching `SENSITIVE_KEY_RE` before persisting traces.
  - Enforces **no silent background mutations** by default (`allow_silent_mutations=False`).
  - Optionally enforces task scoping (`strict_task_mode=True`) requiring `start_task()` capabilities & package allowlists.
- **`storage/db.py`**: SQLite database (`~/.android-mcp/traces.db`) storing sanitized `traces`, persisted `tasks`, and per-step `task_actions`.

### 2. Android Companion App (`android-companion/`)
- **Minimum SDK 29, Target SDK 35** (`Android 15`), packaged as `com.androidmcp.companion`.
- **`McpForegroundService` & `LocalMcpBridgeServer`**:
  - USB ADB mode binds strictly to `127.0.0.1:8765`.
  - Wi-Fi mode binds to `0.0.0.0:8765` and enforces a constant-time pairing token check on `Authorization: Bearer <token>` or `X-MCP-Token` across every HTTP and `/ws/events` WebSocket call.
- **`UiSnapshotStore` & `UiTreeHandler`**: Captures semantic accessibility node hierarchies (`raw=false` pruned by default, with optional `max_depth`), assigns snapshot-scoped `element_id` + `snapshot_id` pairs, redacts password inputs, and preserves stable structural keys (`package|structural_path|resource_id|class_name`) across recycled list items for `get_ui_diff`.
- **`UiEventStore` & `NotificationEventStore`**: Ring-buffered event queues supporting both HTTP long-polling (`wait_for_ui_change`) and real-time WebSocket streaming (`/ws/events`).
- **`TrampolineActivity` & `InterventionActivity`**:
  - `TrampolineActivity` launches user-facing pickers such as Storage Access Framework (`pick_document`) cleanly from background service context.
  - `InterventionActivity` displays a blocking/non-blocking prompt on-device so the user can handle biometrics, 2FA, CAPTCHAs, or payments and tap **Done — Hand Back Control**.

## Safety & Execution Model

1. **Dual Enforcement:** Policy checks run on both the host (`PolicyEngine`) and the phone (`CompanionPolicyStore`) so bypassing host checks still fails on-device.
2. **Visible-First Automation:** `create_calendar_event(mode="create")` and `reply_to_notification` are denied unless `ANDROID_MCP_ALLOW_SILENT_MUTATIONS=true`, encouraging visible foreground UI steps or user-confirmed prepare/draft flows.
3. **Snapshot-Scoped Actions:** Every `click_element`, `long_click_element`, or `set_text` targets a verified `(snapshot_id, element_id)` pair so stale views fail deterministically instead of mis-tapping.
4. **Safe Retry Gating:** `retry_safe_action` only allows idempotent navigation/wait actions (`SAFE_RETRYABLE_ACTIONS`) by default and blocks blind retries of `click_element`, `set_text`, or `tap_coordinates` unless `safe_to_retry=True` is explicitly provided.
