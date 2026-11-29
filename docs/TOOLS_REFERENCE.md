# MCP Tools Reference (56 Tools)

Android-MCP exposes **55 core automation tools across 7 capability sets** plus **1 diagnostic tool (`get_bridge_health`)**.

---

## Diagnostics

| Tool | Description |
| --- | --- |
| `get_bridge_health` | Check Companion server reachability, transport mode (`adb`, `wifi`, `mock`), Android SDK level, and Accessibility / Notification listener status. |

---

## Set 1 — App Management (`host-mcp/src/android_mcp/tools/app_management.py`)

| Tool | Description | Key Parameters |
| --- | --- | --- |
| `list_installed_apps` | List installed apps with package name, label, launcher status, and version. | `include_system`, `launchable_only`, `query` |
| `resolve_app` | Resolve a spoken alias or partial name (e.g., `"messages"`, `"calendar"`, `"camera"`) to candidate packages. | `alias_or_name`, `limit` |
| `launch_app` | Launch an app visibly in the foreground by package name or alias, gated by policy & task scope. | `package_name`, `alias_or_name`, `activity_name` |
| `get_foreground_app` | Return active foreground package, activity, and window title. | — |
| `open_app_settings` | Open Android's system Application Details page for a package. | `package_name` |
| `launch_deep_link` | Launch a validated URI / deep link (blocking restricted schemes and blocked targets). | `uri`, `package_name`, `action` |

---

## Set 2 — UI Understanding (`host-mcp/src/android_mcp/tools/ui_understanding.py`)

| Tool | Description | Key Parameters |
| --- | --- | --- |
| `get_ui_tree` | Capture semantic accessibility tree (`raw=false` pruned by default) and store a `snapshot_id`. | `raw`, `max_depth`, `include_invisible` |
| `find_elements` | Search current/fresh UI hierarchy by text, content description, resource ID, class, or flags. | `text`, `content_description`, `resource_id`, `class_name`, `clickable_only`, `editable_only`, `exact`, `max_results`, `refresh` |
| `get_element_details` | Inspect detailed node bounds, state, actions, and text for an `element_id`. | `element_id`, `snapshot_id` |
| `get_focused_element` | Return currently input-focused or accessibility-focused UI node. | — |
| `get_window_info` | Inspect active window (and optionally all visible windows). | `include_all_windows` |
| `get_available_actions` | List supported accessibility actions on an `element_id`. | `element_id`, `snapshot_id` |
| `get_ui_diff` | Compare two snapshots (added, removed, modified elements and window transitions). | `from_snapshot_id`, `to_snapshot_id` |
| `wait_for_element` | Poll until a matching UI element appears or timeout expires. | `text`, `content_description`, `resource_id`, `class_name`, `exact`, `timeout_ms`, `poll_interval_ms` |

---

## Set 3 — Touch & Navigation (`host-mcp/src/android_mcp/tools/touch_navigation.py`)

| Tool | Description | Key Parameters |
| --- | --- | --- |
| `click_element` | Click an element by `element_id`, optionally falling back to its clickable ancestor. | `element_id`, `snapshot_id`, `fallback_to_ancestor` |
| `long_click_element` | Long-press an element (context menus, multi-select). | `element_id`, `snapshot_id`, `fallback_to_ancestor` |
| `set_text` | Enter text into an editable field (`isPassword` inputs redacted in traces). | `element_id`, `text`, `snapshot_id`, `clear_first`, `submit` |
| `scroll_element` | Scroll a container or primary scrollable node (`up`, `down`, `left`, `right`, `forward`, `backward`). | `element_id`, `direction`, `snapshot_id` |
| `tap_coordinates` | Tap explicit bounded screen coordinates `(x, y)`. | `x`, `y` |
| `swipe` | Perform a single bounded swipe gesture between two screen coordinates. | `start_x`, `start_y`, `end_x`, `end_y`, `duration_ms` |
| `press_back` | Trigger global Android Back navigation. | — |
| `press_home` | Trigger global Android Home action. | — |
| `open_recents` | Open the Android Overview / Recents screen. | — |
| `open_notifications` | Pull down the system notification shade. | — |
| `open_quick_settings` | Expand system Quick Settings tiles. | — |

---

## Set 4 — Events & Observation (`host-mcp/src/android_mcp/tools/events_observation.py`)

| Tool | Description | Key Parameters |
| --- | --- | --- |
| `subscribe_ui_events` | Drain or stream recent UI accessibility events via `/ws/events` (with HTTP fallback). | `since_seq`, `event_types`, `package_name`, `duration_ms`, `limit`, `use_websocket` |
| `wait_for_ui_change` | Block until a UI event occurs, optional package/type filter matches, or timeout expires. | `since_seq`, `event_types`, `package_name`, `timeout_ms`, `settle_ms` |
| `get_notification_events` | Fetch recent authorized notifications (excluding blocked packages). | `since_seq`, `package_name`, `active_only`, `limit` |
| `get_action_result` | Inspect post-action telemetry (pre/post package, sequence numbers, observed UI events). | `action_id`, `wait_settle_ms` |
| `verify_ui_condition` | Assert foreground package and/or element presence/absence against live UI state. | `expected_package`, `text`, `content_description`, `resource_id`, `state`, `exact` |
| `get_execution_trace` | Read recent host-side SQLite tool execution records (sensitive fields redacted). | `limit`, `task_id` |

---

## Set 5 — Native Android Integrations (`host-mcp/src/android_mcp/tools/native_integrations.py`)

| Tool | Description | Key Parameters |
| --- | --- | --- |
| `search_contacts` | Search device contacts via `ContactsContract` (`READ_CONTACTS`). | `query`, `limit` |
| `dial_contact` | Open the dialer UI pre-populated (`mode="prepare"`) for a contact or phone number. | `phone_number`, `contact_query`, `mode` |
| `read_notifications` | Read filtered active/recent notifications. | `package_name`, `query`, `active_only`, `limit` |
| `reply_to_notification` | Send inline notification reply *(blocked by default unless `ANDROID_MCP_ALLOW_SILENT_MUTATIONS=true`)*. | `key`, `reply_text` |
| `prepare_sms` | Open the default SMS app compose screen with pre-filled recipient and body (`ACTION_SENDTO`). | `phone_number`, `message` |
| `query_calendar` | Query calendar events between optional ISO-8601 timestamps. | `start_iso`, `end_iso`, `query`, `limit` |
| `create_calendar_event` | Open visible calendar insert UI (`mode="prepare"`); `"create"` mode blocked unless silent mutations enabled. | `title`, `start_iso`, `end_iso`, `description`, `location`, `mode`, `calendar_id` |
| `pick_document` | Launch Android Storage Access Framework document picker (`ACTION_OPEN_DOCUMENT`). | `mime_types`, `allow_multiple`, `timeout_ms` |
| `share_document` | Open Android share sheet for a previously authorized `content://` URI. | `uri`, `mime_type`, `target_package`, `text`, `title` |
| `open_uri` | Open an authorized `content://` or web `http(s)://` URI via intent. | `uri`, `mime_type`, `package_name` |

---

## Set 6 — Execution & Recovery (`host-mcp/src/android_mcp/tools/execution_recovery.py`)

| Tool | Description | Key Parameters |
| --- | --- | --- |
| `start_task` | Create a persisted SQLite task session with goal, capability permissions, allowed packages, and step budget. | `goal`, `permissions`, `allowed_packages`, `max_steps` |
| `check_precondition` | Verify UI state condition before running an action. | `expected_package`, `text`, `content_description`, `resource_id`, `state`, `exact` |
| `verify_postcondition` | Verify UI state condition after running an action. | `expected_package`, `text`, `content_description`, `resource_id`, `state`, `exact` |
| `execute_action` | Dispatch a typed action (`launch_app`, `click_element`, `set_text`, `swipe`, etc.) with optional pre/postconditions and checkpoint tracking. | `action_type`, `params`, `precondition`, `postcondition`, `task_id`, `checkpoint_label` |
| `retry_safe_action` | Bounded retry wrapper allowing idempotent navigation/wait actions while blocking blind click/text retries unless `safe_to_retry=True`. | `action_type`, `params`, `max_attempts`, `delay_ms`, `safe_to_retry`, `postcondition`, `task_id` |
| `pause_task` | Pause an active persisted task and record reason. | `task_id`, `reason` |
| `resume_task` | Resume a paused task session cleanly. | `task_id` |
| `cancel_task` | Cancel a task and mark final status in SQLite. | `task_id`, `reason` |
| `get_task_status` | Return task metadata, status, step counts, checkpoints, and recorded `task_actions`. | `task_id` |

---

## Set 7 — Advanced Controls (`host-mcp/src/android_mcp/tools/advanced_controls.py`)

| Tool | Description | Key Parameters |
| --- | --- | --- |
| `perform_multi_step_gesture` | Execute 1–10 multi-point touch strokes (pinch, zoom, multi-segment drags) via `GestureDescription`. | `strokes` (`[{"points": [[x, y], ...], "start_time_ms": 0, "duration_ms": 300}]`) |
| `inspect_supported_shortcuts` | Discover launcher shortcuts, `CREATE_SHORTCUT` activities, and browsable deep-link schemes. | `package_name`, `query` |
| `run_saved_workflow` | Execute a reusable JSON workflow from `~/.android-mcp/workflows` (or bundled `host-mcp/workflows/`) with `{var}` substitution and pre/postconditions. | `workflow_name`, `variables`, `dry_run` |
| `get_device_context` | Return non-sensitive device SDK, display metrics, orientation, lock/screen state, battery, transport, and service readiness. | — |
| `request_user_intervention` | Present an on-device prompt (`InterventionActivity`) asking the user to handle 2FA, biometrics, CAPTCHA, or payments and hand control back. | `reason`, `instructions`, `timeout_ms`, `wait_for_completion`, `task_id` |
