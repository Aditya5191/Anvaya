# Android-Mcp

Accessibility-first Android MCP server (`host-mcp/`) paired with a Kotlin Android Companion App (`android-companion/`) over `adb forward`.

## Architecture

- **`host-mcp/`**: Python `FastMCP` stdio server + Dual Policy Engine + SQLite trace store + Mock Device Adapter (`ANDROID_MCP_MODE=mock|adb`).
- **`android-companion/`**: Kotlin Android app (`minSdk 29`) with `AccessibilityService`, `NotificationListenerService`, and an embedded Ktor HTTP + WebSocket server bound strictly to `127.0.0.1:8765`.

## Implemented Sets

- **Set 1 — App management**:
  - `list_installed_apps`, `resolve_app`, `launch_app`, `get_foreground_app`, `open_app_settings`, `launch_deep_link`
- **Set 2 — UI understanding (no screenshots)**:
  - `get_ui_tree`, `find_elements`, `get_element_details`, `get_focused_element`, `get_window_info`, `get_available_actions`, `get_ui_diff`, `wait_for_element`
- **Set 3 — Touch and navigation**:
  - `click_element`, `long_click_element`, `set_text`, `scroll_element`, `tap_coordinates`, `swipe`, `press_back`, `press_home`, `open_recents`, `open_notifications`, `open_quick_settings`
- **Set 4 — Events and observation**:
  - `subscribe_ui_events`, `wait_for_ui_change`, `get_notification_events`, `get_action_result`, `verify_ui_condition`, `get_execution_trace`
- **Set 5 — Native Android integrations**:
  - `search_contacts`, `dial_contact`, `read_notifications`, `reply_to_notification`, `prepare_sms`, `query_calendar`, `create_calendar_event`, `pick_document`, `share_document`, `open_uri`
- **Set 6 — Execution and recovery**:
  - `start_task`, `execute_action`, `check_precondition`, `verify_postcondition`, `retry_safe_action`, `pause_task`, `resume_task`, `cancel_task`, `get_task_status`
- **Set 7 — Advanced controls**:
  - `perform_multi_step_gesture`, `inspect_supported_shortcuts`, `run_saved_workflow`, `get_device_context`, `request_user_intervention`
- **Diagnostics**:
  - `get_bridge_health`

## Manual Testing (All 7 Sets)

### 1. Host Setup (venv)

```powershell
cd host-mcp
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -e ".[dev]"
```

### 2. Run Automated Tests (Mock Mode)

```powershell
pytest -v
```

### 3. Run Manual Smoke Test or Interactive REPL

```powershell
# Mock device smoke test
python scripts/manual_test.py --mode mock --smoke-set1

# Interactive REPL against mock device
python scripts/manual_test.py --mode mock --repl
```

### 4. Test on a Real Android Phone (USB or Wi-Fi)

1. Build & install the Companion APK once via USB (`.\scripts\build-and-install.ps1 -Install`).
2. **USB ADB mode**: Keep **USB Mode (127.0.0.1)** enabled, start the bridge, enable Accessibility Service, and run `adb forward tcp:8765 tcp:8765`.
3. **Wi-Fi mode (no USB cable needed after install)**:
   - Open **Android MCP Companion** on your phone → tap **Switch to Wi-Fi Mode (No USB)** → tap **Start Bridge**.
   - Note your **Phone Wi-Fi IP** and **Pairing Token** shown in the app.
   - Unplug USB! Run `python scripts/manual_test.py --mode wifi --host <PHONE_IP> --token <TOKEN> --smoke-set7`, or update your MCP client config using [claude_desktop_config.wifi.json](file:///C:/Users/rushi/Documents/Android-Mcp/configs/claude_desktop_config.wifi.json).

### 5. MCP Client Integration (Claude Desktop / Antigravity / Cursor / Python)

- **Claude Desktop (Windows MSIX)** / **Antigravity IDE** / **Cursor & VS Code**: See [configs/claude_desktop_config.json](file:///C:/Users/rushi/Documents/Android-Mcp/configs/claude_desktop_config.json) (USB ADB), [configs/claude_desktop_config.wifi.json](file:///C:/Users/rushi/Documents/Android-Mcp/configs/claude_desktop_config.wifi.json) (Wi-Fi), and [configs/cursor_mcp.json](file:///C:/Users/rushi/Documents/Android-Mcp/configs/cursor_mcp.json).
- **Custom Python MCP Client**: Connect via `mcp.client.stdio.stdio_client` launching `c:\Users\rushi\Documents\Android-Mcp\host-mcp\.venv\Scripts\python.exe -m android_mcp.server`.
