package com.androidmcp.companion.server

import android.content.Context
import android.os.Build
import com.androidmcp.companion.accessibility.McpAccessibilityService
import com.androidmcp.companion.accessibility.UiEventStore
import com.androidmcp.companion.handlers.AdvancedControlsHandler
import com.androidmcp.companion.handlers.AppManagementHandler
import com.androidmcp.companion.handlers.EventsObservationHandler
import com.androidmcp.companion.handlers.NativeIntegrationsHandler
import com.androidmcp.companion.handlers.TouchNavigationHandler
import com.androidmcp.companion.handlers.UiTreeHandler
import com.androidmcp.companion.models.AppListResponse
import com.androidmcp.companion.models.AppSettingsRequest
import com.androidmcp.companion.models.ClickElementRequest
import com.androidmcp.companion.models.CreateCalendarEventRequest
import com.androidmcp.companion.models.DeepLinkRequest
import com.androidmcp.companion.models.DialContactRequest
import com.androidmcp.companion.models.ErrorResponse
import com.androidmcp.companion.models.FindElementsRequest
import com.androidmcp.companion.models.GlobalActionRequest
import com.androidmcp.companion.models.HealthResponse
import com.androidmcp.companion.models.InspectShortcutsResponse
import com.androidmcp.companion.models.LaunchAppRequest
import com.androidmcp.companion.models.MultiStepGestureRequest
import com.androidmcp.companion.models.OpenUriRequest
import com.androidmcp.companion.models.PickDocumentRequest
import com.androidmcp.companion.models.PrepareSmsRequest
import com.androidmcp.companion.models.QueryCalendarResponse
import com.androidmcp.companion.models.ReplyNotificationRequest
import com.androidmcp.companion.models.ResolveAppRequest
import com.androidmcp.companion.models.ResolveAppResponse
import com.androidmcp.companion.models.ScrollElementRequest
import com.androidmcp.companion.models.SearchContactsResponse
import com.androidmcp.companion.models.SetTextRequest
import com.androidmcp.companion.models.ShareDocumentRequest
import com.androidmcp.companion.models.SwipeRequest
import com.androidmcp.companion.models.TapCoordinatesRequest
import com.androidmcp.companion.models.UiDiffRequest
import com.androidmcp.companion.models.UserInterventionRequest
import com.androidmcp.companion.models.VerifyUiConditionRequest
import com.androidmcp.companion.notifications.McpNotificationListenerService
import com.androidmcp.companion.notifications.NotificationEventStore
import com.androidmcp.companion.policy.CompanionPolicyStore
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * Embedded HTTP + WebSocket server bound either to 127.0.0.1 (USB ADB) or 0.0.0.0 (Wi-Fi LAN with Bearer token).
 */
class LocalMcpBridgeServer(
    context: Context,
    private val host: String = "127.0.0.1",
    private val port: Int = 8765,
    private val requireToken: Boolean = false,
) {
    private val jsonCodec = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val policy = CompanionPolicyStore(context.applicationContext)
    private val appHandler = AppManagementHandler(context.applicationContext, policy)
    private val uiHandler = UiTreeHandler(policy)
    private val touchHandler = TouchNavigationHandler(context.applicationContext, policy, uiHandler)
    private val eventsHandler = EventsObservationHandler(policy, uiHandler)
    private val nativeHandler = NativeIntegrationsHandler(context.applicationContext, policy)
    private val advancedHandler = AdvancedControlsHandler(context.applicationContext, policy)
    private var engine: ApplicationEngine? = null

    fun isRunning(): Boolean = engine != null

    fun start() {
        if (engine != null) return
        engine = embeddedServer(CIO, host = host, port = port) {
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        encodeDefaults = true
                    }
                )
            }
            install(WebSockets)

            if (requireToken) {
                intercept(ApplicationCallPipeline.Plugins) {
                    val expected = policy.getOrCreatePairingToken()
                    val authHeader = call.request.headers["Authorization"]
                    val bearer = authHeader?.removePrefix("Bearer ")?.trim()
                    val altToken = call.request.headers["X-MCP-Token"]?.trim()
                    val provided = bearer ?: altToken ?: ""
                    val valid = provided.isNotEmpty() && MessageDigest.isEqual(
                        provided.toByteArray(Charsets.UTF_8),
                        expected.toByteArray(Charsets.UTF_8),
                    )
                    if (!valid) {
                        call.respond(
                            HttpStatusCode.Unauthorized,
                            ErrorResponse("Unauthorized: valid Bearer pairing token required in Wi-Fi mode."),
                        )
                        finish()
                    }
                }
            }

            routing {
                get("/health") {
                    call.respond(
                        HealthResponse(
                            status = "ok",
                            mode = if (requireToken) "wifi" else "adb",
                            accessibilityEnabled = McpAccessibilityService.isEnabled(),
                            notificationListenerEnabled = McpNotificationListenerService.isConnected(),
                            sdkInt = Build.VERSION.SDK_INT,
                        )
                    )
                }

                get("/v1/apps") {
                    val includeSystem = call.request.queryParameters["include_system"]?.toBoolean() ?: false
                    val launchableOnly = call.request.queryParameters["launchable_only"]?.toBoolean() ?: true
                    val query = call.request.queryParameters["query"]
                    val apps = appHandler.listInstalledApps(includeSystem, launchableOnly, query)
                    call.respond(AppListResponse(apps = apps))
                }

                post("/v1/apps/resolve") {
                    val req = call.receive<ResolveAppRequest>()
                    val matches = appHandler.resolveApp(req.query, req.limit)
                    call.respond(ResolveAppResponse(matches = matches))
                }

                post("/v1/apps/launch") {
                    val req = call.receive<LaunchAppRequest>()
                    call.respond(appHandler.launchApp(req))
                }

                get("/v1/apps/foreground") {
                    call.respond(appHandler.getForegroundApp())
                }

                post("/v1/apps/settings") {
                    val req = call.receive<AppSettingsRequest>()
                    if (req.packageName.isBlank()) {
                        call.respond(HttpStatusCode.BadRequest, ErrorResponse("package_name required"))
                        return@post
                    }
                    call.respond(appHandler.openAppSettings(req.packageName))
                }

                post("/v1/apps/deep-link") {
                    val req = call.receive<DeepLinkRequest>()
                    call.respond(appHandler.launchDeepLink(req))
                }

                // --- Set 2: UI understanding ---

                get("/v1/ui/tree") {
                    val raw = call.request.queryParameters["raw"]?.toBoolean() ?: false
                    val maxDepth = call.request.queryParameters["max_depth"]?.toIntOrNull() ?: 15
                    val includeInvisible = call.request.queryParameters["include_invisible"]?.toBoolean() ?: false
                    val windowId = call.request.queryParameters["window_id"]?.toIntOrNull()
                    runCatching {
                        uiHandler.captureUiTree(raw, maxDepth, includeInvisible, windowId)
                    }.onSuccess {
                        call.respond(it)
                    }.onFailure { err ->
                        call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "UI tree error"))
                    }
                }

                post("/v1/ui/find") {
                    val req = call.receive<FindElementsRequest>()
                    runCatching { uiHandler.findElements(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Find error"))
                        }
                }

                get("/v1/ui/elements/{elementId}") {
                    val elementId = call.parameters["elementId"].orEmpty()
                    val snapshotId = call.request.queryParameters["snapshot_id"]
                    runCatching { uiHandler.getElementDetails(elementId, snapshotId) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.NotFound, ErrorResponse(err.message ?: "Element not found"))
                        }
                }

                get("/v1/ui/elements/{elementId}/actions") {
                    val elementId = call.parameters["elementId"].orEmpty()
                    val snapshotId = call.request.queryParameters["snapshot_id"]
                    runCatching { uiHandler.getAvailableActions(elementId, snapshotId) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.NotFound, ErrorResponse(err.message ?: "Element not found"))
                        }
                }

                get("/v1/ui/focused") {
                    runCatching { uiHandler.getFocusedElement() }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Focus query error"))
                        }
                }

                get("/v1/ui/windows") {
                    val includeAll = call.request.queryParameters["include_all"]?.toBoolean() ?: false
                    runCatching { uiHandler.getWindowInfo(includeAll) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Window query error"))
                        }
                }

                post("/v1/ui/diff") {
                    val req = call.receive<UiDiffRequest>()
                    runCatching { uiHandler.getUiDiff(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "UI diff error"))
                        }
                }

                // --- Set 3: Touch and navigation ---

                post("/v1/touch/click") {
                    val req = call.receive<ClickElementRequest>()
                    runCatching { touchHandler.clickElement(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Click error"))
                        }
                }

                post("/v1/touch/long-click") {
                    val req = call.receive<ClickElementRequest>()
                    runCatching { touchHandler.longClickElement(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Long click error"))
                        }
                }

                post("/v1/touch/set-text") {
                    val req = call.receive<SetTextRequest>()
                    runCatching { touchHandler.setText(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Set text error"))
                        }
                }

                post("/v1/touch/scroll") {
                    val req = call.receive<ScrollElementRequest>()
                    runCatching { touchHandler.scrollElement(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Scroll error"))
                        }
                }

                post("/v1/touch/tap") {
                    val req = call.receive<TapCoordinatesRequest>()
                    runCatching { touchHandler.tapCoordinates(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Tap error"))
                        }
                }

                post("/v1/touch/swipe") {
                    val req = call.receive<SwipeRequest>()
                    runCatching { touchHandler.swipe(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Swipe error"))
                        }
                }

                post("/v1/touch/global") {
                    val req = call.receive<GlobalActionRequest>()
                    runCatching { touchHandler.globalAction(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Global action error"))
                        }
                }

                // --- Set 4: Events and observation ---

                get("/v1/events/ui") {
                    val sinceSeq = call.request.queryParameters["since_seq"]?.toLongOrNull() ?: 0L
                    val types = call.request.queryParameters["event_types"]
                        ?.split(",")
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        ?.toSet()
                        ?.takeIf { it.isNotEmpty() }
                    val pkg = call.request.queryParameters["package_name"]?.takeIf { it.isNotBlank() }
                    val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
                    call.respond(eventsHandler.getUiEvents(sinceSeq, types, pkg, limit))
                }

                get("/v1/events/wait") {
                    val sinceSeq = call.request.queryParameters["since_seq"]?.toLongOrNull()
                    val types = call.request.queryParameters["event_types"]
                        ?.split(",")
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        ?.toSet()
                        ?.takeIf { it.isNotEmpty() }
                    val pkg = call.request.queryParameters["package_name"]?.takeIf { it.isNotBlank() }
                    val timeoutMs = call.request.queryParameters["timeout_ms"]?.toLongOrNull() ?: 5000L
                    val settleMs = call.request.queryParameters["settle_ms"]?.toLongOrNull() ?: 200L
                    call.respond(eventsHandler.waitForUiChange(sinceSeq, types, pkg, timeoutMs, settleMs))
                }

                get("/v1/events/notifications") {
                    val sinceSeq = call.request.queryParameters["since_seq"]?.toLongOrNull() ?: 0L
                    val pkg = call.request.queryParameters["package_name"]?.takeIf { it.isNotBlank() }
                    val activeOnly = call.request.queryParameters["active_only"]?.toBoolean() ?: true
                    val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 30
                    call.respond(eventsHandler.getNotificationEvents(sinceSeq, pkg, activeOnly, limit))
                }

                get("/v1/actions/latest/result") {
                    val waitMs = call.request.queryParameters["wait_settle_ms"]?.toLongOrNull() ?: 250L
                    runCatching { eventsHandler.getActionResult(null, waitMs) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.NotFound, ErrorResponse(err.message ?: "No action found"))
                        }
                }

                get("/v1/actions/{actionId}/result") {
                    val actionId = call.parameters["actionId"]
                    val waitMs = call.request.queryParameters["wait_settle_ms"]?.toLongOrNull() ?: 250L
                    runCatching { eventsHandler.getActionResult(actionId, waitMs) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.NotFound, ErrorResponse(err.message ?: "Action not found"))
                        }
                }

                post("/v1/ui/verify") {
                    val req = call.receive<VerifyUiConditionRequest>()
                    runCatching { eventsHandler.verifyUiCondition(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Verify error"))
                        }
                }

                // --- Set 5: Native Android integrations ---

                get("/v1/native/contacts") {
                    val query = call.request.queryParameters["query"].orEmpty()
                    val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 10
                    runCatching { nativeHandler.searchContacts(query, limit) }
                        .onSuccess { call.respond(SearchContactsResponse(contacts = it)) }
                        .onFailure { err ->
                            val status = if (err is SecurityException) HttpStatusCode.Forbidden else HttpStatusCode.BadRequest
                            call.respond(status, ErrorResponse(err.message ?: "Contacts error"))
                        }
                }

                post("/v1/native/dial") {
                    val req = call.receive<DialContactRequest>()
                    runCatching { nativeHandler.dialContact(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Dial error"))
                        }
                }

                get("/v1/native/notifications") {
                    val pkg = call.request.queryParameters["package_name"]?.takeIf { it.isNotBlank() }
                    val includeOngoing = call.request.queryParameters["include_ongoing"]?.toBoolean() ?: false
                    val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 20
                    call.respond(nativeHandler.readNotifications(pkg, includeOngoing, limit))
                }

                post("/v1/native/notifications/reply") {
                    val req = call.receive<ReplyNotificationRequest>()
                    call.respond(nativeHandler.replyToNotification(req))
                }

                post("/v1/native/sms/prepare") {
                    val req = call.receive<PrepareSmsRequest>()
                    runCatching { nativeHandler.prepareSms(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "SMS prepare error"))
                        }
                }

                get("/v1/native/calendar") {
                    val startIso = call.request.queryParameters["start_iso"]?.takeIf { it.isNotBlank() }
                    val endIso = call.request.queryParameters["end_iso"]?.takeIf { it.isNotBlank() }
                    val query = call.request.queryParameters["query"]?.takeIf { it.isNotBlank() }
                    val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 25
                    runCatching { nativeHandler.queryCalendar(startIso, endIso, query, limit) }
                        .onSuccess { call.respond(QueryCalendarResponse(events = it)) }
                        .onFailure { err ->
                            val status = if (err is SecurityException) HttpStatusCode.Forbidden else HttpStatusCode.BadRequest
                            call.respond(status, ErrorResponse(err.message ?: "Calendar query error"))
                        }
                }

                post("/v1/native/calendar/events") {
                    val req = call.receive<CreateCalendarEventRequest>()
                    runCatching { nativeHandler.createCalendarEvent(req) }
                        .onSuccess { call.respond(it) }
                        .onFailure { err ->
                            val status = if (err is SecurityException) HttpStatusCode.Forbidden else HttpStatusCode.BadRequest
                            call.respond(status, ErrorResponse(err.message ?: "Calendar create error"))
                        }
                }

                post("/v1/native/documents/pick") {
                    val req = call.receive<PickDocumentRequest>()
                    call.respond(nativeHandler.pickDocument(req))
                }

                post("/v1/native/documents/share") {
                    val req = call.receive<ShareDocumentRequest>()
                    call.respond(nativeHandler.shareDocument(req))
                }

                post("/v1/native/uri/open") {
                    val req = call.receive<OpenUriRequest>()
                    call.respond(nativeHandler.openUri(req))
                }

                // Set 7: Advanced controls
                post("/v1/advanced/gesture") {
                    val req = call.receive<MultiStepGestureRequest>()
                    call.respond(advancedHandler.performMultiStepGesture(req))
                }

                get("/v1/advanced/shortcuts") {
                    val pkg = call.request.queryParameters["package_name"]
                    val query = call.request.queryParameters["query"]
                    call.respond(InspectShortcutsResponse(advancedHandler.inspectSupportedShortcuts(pkg, query)))
                }

                get("/v1/advanced/context") {
                    call.respond(advancedHandler.getDeviceContext())
                }

                post("/v1/advanced/intervention") {
                    val req = call.receive<UserInterventionRequest>()
                    call.respond(advancedHandler.requestUserIntervention(req))
                }

                webSocket("/ws/events") {
                    send(Frame.Text("""{"type":"connected","port":$port}"""))
                    val uiJob = launch {
                        UiEventStore.stream.collect { ev ->
                            val payload = jsonCodec.encodeToString(ev)
                            send(Frame.Text("""{"type":"ui_event","data":$payload}"""))
                        }
                    }
                    val notifJob = launch {
                        NotificationEventStore.stream.collect { ev ->
                            if (!policy.isPackageBlocked(ev.packageName) &&
                                (policy.isAllowAllNonBlockedNotifications() || ev.packageName in policy.getAllowedNotificationPackages())
                            ) {
                                val payload = jsonCodec.encodeToString(ev)
                                send(Frame.Text("""{"type":"notification_event","data":$payload}"""))
                            }
                        }
                    }
                    try {
                        incoming.consumeEach { }
                    } finally {
                        uiJob.cancel()
                        notifJob.cancel()
                    }
                }
            }
        }.start(wait = false)
    }

    fun stop() {
        engine?.stop(gracePeriodMillis = 250, timeoutMillis = 1000)
        engine = null
    }
}
