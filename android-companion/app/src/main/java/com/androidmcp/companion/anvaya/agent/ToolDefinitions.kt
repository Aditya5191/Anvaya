package com.androidmcp.companion.anvaya.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

private val json = Json { ignoreUnknownKeys = true }
private fun schema(raw: String): JsonElement = json.parseToJsonElement(raw)

fun getAllToolDefinitions(): List<ToolDef> = listOf(
    // --- App Management ---
    ToolDef(function = ToolFunctionDef(
        name = "resolve_app",
        description = "Fuzzy-match an app name or alias to installed packages. Use before launch_app when you only have a spoken name.",
        parameters = schema("""{"type":"object","properties":{"query":{"type":"string","description":"App name, alias, or spoken label"},"limit":{"type":"integer","default":5}},"required":["query"]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "launch_app",
        description = "Launch an app by package name or spoken alias.",
        parameters = schema("""{"type":"object","properties":{"package_name":{"type":"string"},"alias_or_name":{"type":"string"},"activity_name":{"type":"string"}},"required":[]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "get_foreground_app",
        description = "Get the currently visible foreground app's package, activity, and window title.",
        parameters = schema("""{"type":"object","properties":{}}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "launch_deep_link",
        description = "Open a URI/deep link in the appropriate app.",
        parameters = schema("""{"type":"object","properties":{"uri":{"type":"string"},"package_name":{"type":"string"},"action":{"type":"string"}},"required":["uri"]}"""),
    )),

    // --- UI Understanding ---
    ToolDef(function = ToolFunctionDef(
        name = "get_ui_tree",
        description = "Read the current screen. Only needed when you have no recent screen (actions already return the updated screen).",
        parameters = schema("""{"type":"object","properties":{"raw":{"type":"boolean","default":false},"max_depth":{"type":"integer","default":15},"include_invisible":{"type":"boolean","default":false}},"required":[]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "find_elements",
        description = "Search the current UI for elements matching text, content description, resource ID, or state filters.",
        parameters = schema("""{"type":"object","properties":{"text":{"type":"string"},"content_description":{"type":"string"},"resource_id":{"type":"string"},"class_name":{"type":"string"},"clickable":{"type":"boolean"},"editable":{"type":"boolean"},"scrollable":{"type":"boolean"},"exact":{"type":"boolean","default":false},"limit":{"type":"integer","default":25}},"required":[]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "get_element_details",
        description = "Get full details and available actions for a specific UI element.",
        parameters = schema("""{"type":"object","properties":{"element_id":{"type":"string"},"snapshot_id":{"type":"string"}},"required":["element_id"]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "get_focused_element",
        description = "Get the currently focused UI element.",
        parameters = schema("""{"type":"object","properties":{}}"""),
    )),

    // --- Touch & Navigation ---
    ToolDef(function = ToolFunctionDef(
        name = "click_element",
        description = "Click a UI element by element_id, with the snapshot_id of the screen it came from. Returns the updated screen.",
        parameters = schema("""{"type":"object","properties":{"element_id":{"type":"string"},"snapshot_id":{"type":"string"}},"required":["element_id"]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "long_click_element",
        description = "Long-press a UI element.",
        parameters = schema("""{"type":"object","properties":{"element_id":{"type":"string"},"snapshot_id":{"type":"string"}},"required":["element_id"]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "set_text",
        description = "Type text into an editable UI element.",
        parameters = schema("""{"type":"object","properties":{"element_id":{"type":"string"},"text":{"type":"string"},"snapshot_id":{"type":"string"},"clear_first":{"type":"boolean","default":true},"submit":{"type":"boolean","default":false}},"required":["element_id","text"]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "scroll_element",
        description = "Scroll a scrollable element in a direction (up/down/left/right).",
        parameters = schema("""{"type":"object","properties":{"element_id":{"type":"string"},"direction":{"type":"string","enum":["up","down","left","right"],"default":"down"},"snapshot_id":{"type":"string"}},"required":[]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "tap_coordinates",
        description = "Tap at exact screen coordinates. Use only when semantic elements are unavailable.",
        parameters = schema("""{"type":"object","properties":{"x":{"type":"integer"},"y":{"type":"integer"}},"required":["x","y"]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "swipe",
        description = "Swipe from one point to another on screen.",
        parameters = schema("""{"type":"object","properties":{"start_x":{"type":"integer"},"start_y":{"type":"integer"},"end_x":{"type":"integer"},"end_y":{"type":"integer"},"duration_ms":{"type":"integer","default":300}},"required":["start_x","start_y","end_x","end_y"]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "global_action",
        description = "Perform a global navigation action: back, home, recents, notifications, quick_settings, power_dialog, lock_screen.",
        parameters = schema("""{"type":"object","properties":{"action":{"type":"string","enum":["back","home","recents","notifications","quick_settings","power_dialog","lock_screen"]}},"required":["action"]}"""),
    )),

    // --- Events & Observation ---
    ToolDef(function = ToolFunctionDef(
        name = "get_notification_events",
        description = "Get recent notification events, optionally filtered by package.",
        parameters = schema("""{"type":"object","properties":{"package_name":{"type":"string"},"active_only":{"type":"boolean","default":true},"limit":{"type":"integer","default":30}},"required":[]}"""),
    )),

    // --- Native Integrations ---
    ToolDef(function = ToolFunctionDef(
        name = "search_contacts",
        description = "Search phone contacts by name, nickname, or phone number.",
        parameters = schema("""{"type":"object","properties":{"query":{"type":"string","description":"Name, nickname, or phone number to search"},"limit":{"type":"integer","default":10}},"required":["query"]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "dial_contact",
        description = "Open the phone dialer with a number pre-filled, or look up a contact by name. Does NOT auto-call.",
        parameters = schema("""{"type":"object","properties":{"phone_number":{"type":"string"},"contact_name":{"type":"string"}},"required":[]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "read_notifications",
        description = "Read active notifications from the status bar.",
        parameters = schema("""{"type":"object","properties":{"package_name":{"type":"string"},"include_ongoing":{"type":"boolean","default":false},"limit":{"type":"integer","default":20}},"required":[]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "prepare_sms",
        description = "Open the SMS compose screen with recipient and body pre-filled. User must confirm send.",
        parameters = schema("""{"type":"object","properties":{"recipient":{"type":"string","description":"Phone number"},"contact_name":{"type":"string","description":"Look up number by contact name"},"body":{"type":"string"}},"required":[]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "query_calendar",
        description = "Query calendar events in a date range or by keyword.",
        parameters = schema("""{"type":"object","properties":{"start_iso":{"type":"string","description":"ISO 8601 start datetime"},"end_iso":{"type":"string","description":"ISO 8601 end datetime"},"query":{"type":"string"},"limit":{"type":"integer","default":25}},"required":[]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "create_calendar_event",
        description = "Create a calendar event. mode='prepare' opens the edit screen for user confirmation (default). mode='create' inserts directly (blocked by default policy).",
        parameters = schema("""{"type":"object","properties":{"title":{"type":"string"},"start_iso":{"type":"string"},"end_iso":{"type":"string"},"description":{"type":"string"},"location":{"type":"string"},"mode":{"type":"string","enum":["prepare","create"],"default":"prepare"}},"required":["title","start_iso","end_iso"]}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "open_uri",
        description = "Open a URL or URI in the appropriate app.",
        parameters = schema("""{"type":"object","properties":{"uri":{"type":"string"},"mime_type":{"type":"string"},"package_name":{"type":"string"}},"required":["uri"]}"""),
    )),

    // --- Advanced ---
    ToolDef(function = ToolFunctionDef(
        name = "get_device_context",
        description = "Get device info: screen size, orientation, battery, network, lock state.",
        parameters = schema("""{"type":"object","properties":{}}"""),
    )),
    ToolDef(function = ToolFunctionDef(
        name = "request_user_intervention",
        description = "Show a prompt on the phone asking the user to handle something manually (biometrics, 2FA, payment, CAPTCHA).",
        parameters = schema("""{"type":"object","properties":{"reason":{"type":"string"},"instructions":{"type":"string"},"timeout_ms":{"type":"integer","default":120000}},"required":["reason","instructions"]}"""),
    )),
)
