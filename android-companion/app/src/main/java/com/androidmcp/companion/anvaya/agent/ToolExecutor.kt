package com.androidmcp.companion.anvaya.agent

import android.content.Context
import com.androidmcp.companion.accessibility.UiEventStore
import com.androidmcp.companion.handlers.AppManagementHandler
import com.androidmcp.companion.handlers.AdvancedControlsHandler
import com.androidmcp.companion.handlers.EventsObservationHandler
import com.androidmcp.companion.handlers.NativeIntegrationsHandler
import com.androidmcp.companion.handlers.TouchNavigationHandler
import com.androidmcp.companion.handlers.UiTreeHandler
import com.androidmcp.companion.models.*
import com.androidmcp.companion.policy.CompanionPolicyStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull

class ToolExecutor(context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val policy = CompanionPolicyStore(context.applicationContext)
    private val appHandler = AppManagementHandler(context.applicationContext, policy)
    private val uiHandler = UiTreeHandler(policy)
    private val touchHandler = TouchNavigationHandler(context.applicationContext, policy, uiHandler)
    private val eventsHandler = EventsObservationHandler(policy, uiHandler)
    private val nativeHandler = NativeIntegrationsHandler(context.applicationContext, policy)
    private val advancedHandler = AdvancedControlsHandler(context.applicationContext, policy)

    // Actions that change the screen; their result includes the settled screen so the agent skips a round-trip.
    private val observingTools = setOf(
        "launch_app", "launch_deep_link", "open_app_settings", "open_uri",
        "click_element", "long_click_element", "set_text", "scroll_element",
        "tap_coordinates", "swipe", "global_action", "dial_contact", "prepare_sms",
    )

    suspend fun execute(toolName: String, argsJson: String): String {
        return try {
            val args = json.parseToJsonElement(argsJson.ifBlank { "{}" }).jsonObject
            val seqBefore = UiEventStore.currentSeq()
            val result = dispatch(toolName, args)
            if (toolName in observingTools) {
                result + "\n\nSCREEN AFTER ACTION:\n" + observeScreen(seqBefore, toolName)
            } else {
                result
            }
        } catch (e: Exception) {
            json.encodeToString(JsonElement.serializer(),
                JsonObject(mapOf(
                    "ok" to kotlinx.serialization.json.JsonPrimitive(false),
                    "error" to kotlinx.serialization.json.JsonPrimitive(e.message ?: "Unknown error"),
                ))
            )
        }
    }

    private suspend fun observeScreen(sinceSeq: Long, toolName: String): String = try {
        val slowLoad = toolName.startsWith("launch") || toolName.startsWith("open") ||
            toolName == "dial_contact" || toolName == "prepare_sms"
        eventsHandler.waitForUiChange(
            sinceSeq = sinceSeq,
            timeoutMs = if (slowLoad) 4000L else 2500L,
            settleMs = if (slowLoad) 1200L else 600L,
        )
        compactScreen(uiHandler.captureUiTree(maxDepth = 30))
    } catch (e: Exception) {
        "(screen unavailable: ${e.message})"
    }

    private fun nodeLine(n: UiNodeDto): String? {
        val label = listOfNotNull(
            n.text?.takeIf { it.isNotBlank() }?.let { "\"${it.replace('\n', ' ').take(80)}\"" },
            n.contentDescription?.takeIf { it.isNotBlank() }?.let { "desc=\"${it.replace('\n', ' ').take(60)}\"" },
            n.hintText?.takeIf { it.isNotBlank() }?.let { "hint=\"${it.take(40)}\"" },
        ).joinToString(" ")
        val flags = buildList {
            if (n.clickable) add("click")
            if (n.editable) add("edit")
            if (n.scrollable) add("scroll")
            if (n.checkable) add(if (n.checked) "checked" else "unchecked")
            if (n.selected) add("selected")
            if (n.focused) add("focused")
            if (!n.enabled) add("disabled")
        }
        if (label.isEmpty() && !n.clickable && !n.editable && !n.scrollable) return null
        val cls = n.className?.substringAfterLast('.') ?: "View"
        return buildString {
            append('[').append(n.elementId).append("] ").append(cls)
            if (label.isNotEmpty()) append(' ').append(label)
            if (flags.isNotEmpty()) append(" (").append(flags.joinToString(",")).append(')')
        }
    }

    private fun compactScreen(s: UiTreeSnapshotDto, maxNodes: Int = 150): String {
        val sb = StringBuilder("package=${s.packageName} snapshot_id=${s.snapshotId}\n")
        if (s.blockedByPolicy) return sb.append("(screen content blocked by policy)").toString()
        var count = 0
        fun visit(n: UiNodeDto, depth: Int) {
            if (count >= maxNodes) return
            var childDepth = depth
            nodeLine(n)?.let {
                sb.append("  ".repeat(depth.coerceAtMost(4))).append(it).append('\n')
                count++
                childDepth = depth + 1
            }
            n.children.forEach { visit(it, childDepth) }
        }
        s.root?.let { visit(it, 0) }
        if (count >= maxNodes) sb.append("...more elements not shown; use find_elements to search\n")
        if (count == 0) sb.append("(no readable elements)\n")
        return sb.toString()
    }

    private suspend fun dispatch(name: String, args: JsonObject): String = when (name) {
        // --- App Management ---
        "list_apps" -> {
            val apps = appHandler.listInstalledApps(
                includeSystem = args.boolOr("include_system", false),
                launchableOnly = args.boolOr("launchable_only", true),
                query = args.strOrNull("query"),
            )
            json.encodeToString(AppListResponse.serializer(), AppListResponse(apps))
        }
        "resolve_app" -> {
            val matches = appHandler.resolveApp(
                query = args.str("query"),
                limit = args.intOr("limit", 5),
            )
            json.encodeToString(ResolveAppResponse.serializer(), ResolveAppResponse(matches))
        }
        "launch_app" -> {
            val req = LaunchAppRequest(
                packageName = args.strOrNull("package_name"),
                aliasOrName = args.strOrNull("alias_or_name"),
                activityName = args.strOrNull("activity_name"),
            )
            json.encodeToString(ActionDispatchDto.serializer(), appHandler.launchApp(req))
        }
        "get_foreground_app" -> {
            json.encodeToString(ForegroundAppDto.serializer(), appHandler.getForegroundApp())
        }
        "open_app_settings" -> {
            json.encodeToString(ActionDispatchDto.serializer(),
                appHandler.openAppSettings(args.str("package_name")))
        }
        "launch_deep_link" -> {
            val req = DeepLinkRequest(
                uri = args.str("uri"),
                packageName = args.strOrNull("package_name"),
                action = args.strOrNull("action"),
            )
            json.encodeToString(ActionDispatchDto.serializer(), appHandler.launchDeepLink(req))
        }

        // --- UI Understanding ---
        "get_ui_tree" -> {
            val tree = uiHandler.captureUiTree(
                raw = args.boolOr("raw", false),
                maxDepth = args.intOr("max_depth", 30),
                includeInvisible = args.boolOr("include_invisible", false),
                windowId = args.intOrNull("window_id"),
            )
            compactScreen(tree)
        }
        "find_elements" -> {
            val req = FindElementsRequest(
                text = args.strOrNull("text"),
                contentDescription = args.strOrNull("content_description"),
                resourceId = args.strOrNull("resource_id"),
                className = args.strOrNull("class_name"),
                clickable = args.boolOrNull("clickable"),
                editable = args.boolOrNull("editable"),
                scrollable = args.boolOrNull("scrollable"),
                enabled = args.boolOrNull("enabled"),
                checked = args.boolOrNull("checked"),
                exact = args.boolOr("exact", false),
                limit = args.intOr("limit", 25),
            )
            val found = uiHandler.findElements(req)
            buildString {
                append("snapshot_id=").append(found.snapshotId).append(" matches=").append(found.elements.size).append('\n')
                found.elements.forEach { n -> append(nodeLine(n) ?: "[${n.elementId}] ${n.className}").append('\n') }
            }
        }
        "get_element_details" -> {
            json.encodeToString(ElementDetailsResponse.serializer(),
                uiHandler.getElementDetails(args.str("element_id"), args.strOrNull("snapshot_id")))
        }
        "get_focused_element" -> {
            json.encodeToString(FocusedElementResponse.serializer(), uiHandler.getFocusedElement())
        }
        "get_window_info" -> {
            json.encodeToString(WindowInfoResponse.serializer(),
                uiHandler.getWindowInfo(args.boolOr("include_all", false)))
        }
        "get_ui_diff" -> {
            val req = UiDiffRequest(
                fromSnapshotId = args.strOrNull("from_snapshot_id"),
                toSnapshotId = args.strOrNull("to_snapshot_id"),
            )
            json.encodeToString(UiDiffResponse.serializer(), uiHandler.getUiDiff(req))
        }

        // --- Touch & Navigation ---
        "click_element" -> {
            val req = ClickElementRequest(
                elementId = args.str("element_id"),
                snapshotId = args.strOrNull("snapshot_id"),
            )
            json.encodeToString(TouchActionResultDto.serializer(), touchHandler.clickElement(req))
        }
        "long_click_element" -> {
            val req = ClickElementRequest(
                elementId = args.str("element_id"),
                snapshotId = args.strOrNull("snapshot_id"),
            )
            json.encodeToString(TouchActionResultDto.serializer(), touchHandler.longClickElement(req))
        }
        "set_text" -> {
            val req = SetTextRequest(
                elementId = args.str("element_id"),
                text = args.str("text"),
                snapshotId = args.strOrNull("snapshot_id"),
                clearFirst = args.boolOr("clear_first", true),
                submit = args.boolOr("submit", false),
            )
            json.encodeToString(TouchActionResultDto.serializer(), touchHandler.setText(req))
        }
        "scroll_element" -> {
            val req = ScrollElementRequest(
                elementId = args.strOrNull("element_id"),
                direction = args.strOr("direction", "down"),
                snapshotId = args.strOrNull("snapshot_id"),
            )
            json.encodeToString(TouchActionResultDto.serializer(), touchHandler.scrollElement(req))
        }
        "tap_coordinates" -> {
            val req = TapCoordinatesRequest(
                x = args.int("x"),
                y = args.int("y"),
            )
            json.encodeToString(TouchActionResultDto.serializer(), touchHandler.tapCoordinates(req))
        }
        "swipe" -> {
            val req = SwipeRequest(
                startX = args.int("start_x"),
                startY = args.int("start_y"),
                endX = args.int("end_x"),
                endY = args.int("end_y"),
                durationMs = args.longOr("duration_ms", 300L),
            )
            json.encodeToString(TouchActionResultDto.serializer(), touchHandler.swipe(req))
        }
        "global_action" -> {
            val req = GlobalActionRequest(action = args.str("action"))
            json.encodeToString(TouchActionResultDto.serializer(), touchHandler.globalAction(req))
        }

        // --- Events & Observation ---
        "wait_for_ui_change" -> {
            val result = eventsHandler.waitForUiChange(
                sinceSeq = args.longOrNull("since_seq"),
                eventTypes = null,
                packageName = args.strOrNull("package_name"),
                timeoutMs = args.longOr("timeout_ms", 5000L),
                settleMs = args.longOr("settle_ms", 200L),
            )
            json.encodeToString(UiEventsResponse.serializer(), result)
        }
        "get_notification_events" -> {
            val result = eventsHandler.getNotificationEvents(
                sinceSeq = args.longOr("since_seq", 0L),
                packageName = args.strOrNull("package_name"),
                activeOnly = args.boolOr("active_only", true),
                limit = args.intOr("limit", 30),
            )
            json.encodeToString(NotificationEventsResponse.serializer(), result)
        }
        "verify_ui_condition" -> {
            val req = VerifyUiConditionRequest(
                expectedPackage = args.strOrNull("expected_package"),
                text = args.strOrNull("text"),
                contentDescription = args.strOrNull("content_description"),
                resourceId = args.strOrNull("resource_id"),
                state = args.strOr("state", "present"),
                exact = args.boolOr("exact", false),
            )
            json.encodeToString(VerifyUiConditionResponse.serializer(), eventsHandler.verifyUiCondition(req))
        }

        // --- Native Integrations ---
        "search_contacts" -> {
            val contacts = nativeHandler.searchContacts(
                query = args.strOr("query", ""),
                limit = args.intOr("limit", 10),
            )
            json.encodeToString(SearchContactsResponse.serializer(), SearchContactsResponse(contacts))
        }
        "dial_contact" -> {
            val req = DialContactRequest(
                phoneNumber = args.strOrNull("phone_number"),
                contactName = args.strOrNull("contact_name"),
            )
            json.encodeToString(ActionDispatchDto.serializer(), nativeHandler.dialContact(req))
        }
        "read_notifications" -> {
            val result = nativeHandler.readNotifications(
                packageName = args.strOrNull("package_name"),
                includeOngoing = args.boolOr("include_ongoing", false),
                limit = args.intOr("limit", 20),
            )
            json.encodeToString(NotificationEventsResponse.serializer(), result)
        }
        "prepare_sms" -> {
            val req = PrepareSmsRequest(
                recipient = args.strOrNull("recipient"),
                contactName = args.strOrNull("contact_name"),
                body = args.strOr("body", ""),
            )
            json.encodeToString(ActionDispatchDto.serializer(), nativeHandler.prepareSms(req))
        }
        "query_calendar" -> {
            val events = nativeHandler.queryCalendar(
                startIso = args.strOrNull("start_iso"),
                endIso = args.strOrNull("end_iso"),
                query = args.strOrNull("query"),
                limit = args.intOr("limit", 25),
            )
            json.encodeToString(QueryCalendarResponse.serializer(), QueryCalendarResponse(events))
        }
        "create_calendar_event" -> {
            val req = CreateCalendarEventRequest(
                title = args.str("title"),
                startIso = args.str("start_iso"),
                endIso = args.str("end_iso"),
                description = args.strOrNull("description"),
                location = args.strOrNull("location"),
                mode = args.strOr("mode", "prepare"),
            )
            json.encodeToString(ActionDispatchDto.serializer(), nativeHandler.createCalendarEvent(req))
        }
        "open_uri" -> {
            val req = OpenUriRequest(
                uri = args.str("uri"),
                mimeType = args.strOrNull("mime_type"),
                packageName = args.strOrNull("package_name"),
            )
            json.encodeToString(ActionDispatchDto.serializer(), nativeHandler.openUri(req))
        }

        // --- Advanced Controls ---
        "get_device_context" -> {
            json.encodeToString(DeviceContextDto.serializer(), advancedHandler.getDeviceContext())
        }
        "request_user_intervention" -> {
            val req = UserInterventionRequest(
                reason = args.str("reason"),
                instructions = args.str("instructions"),
                timeoutMs = args.longOr("timeout_ms", 120_000L),
            )
            json.encodeToString(UserInterventionResponse.serializer(),
                advancedHandler.requestUserIntervention(req))
        }

        else -> """{"ok":false,"error":"Unknown tool: $name"}"""
    }

    // --- JSON helpers ---
    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing required param: $key")

    private fun JsonObject.strOrNull(key: String): String? =
        this[key]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }

    private fun JsonObject.strOr(key: String, default: String): String =
        strOrNull(key) ?: default

    private fun JsonObject.boolOr(key: String, default: Boolean): Boolean =
        this[key]?.jsonPrimitive?.booleanOrNull ?: default

    private fun JsonObject.boolOrNull(key: String): Boolean? =
        this[key]?.jsonPrimitive?.booleanOrNull

    private fun JsonObject.int(key: String): Int =
        this[key]?.jsonPrimitive?.int ?: throw IllegalArgumentException("Missing required param: $key")

    private fun JsonObject.intOr(key: String, default: Int): Int =
        this[key]?.jsonPrimitive?.intOrNull ?: default

    private fun JsonObject.intOrNull(key: String): Int? =
        this[key]?.jsonPrimitive?.intOrNull

    private fun JsonObject.longOr(key: String, default: Long): Long =
        this[key]?.jsonPrimitive?.longOrNull ?: default

    private fun JsonObject.longOrNull(key: String): Long? =
        this[key]?.jsonPrimitive?.longOrNull
}
