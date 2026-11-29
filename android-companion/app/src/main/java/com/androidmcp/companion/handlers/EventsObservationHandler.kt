package com.androidmcp.companion.handlers

import com.androidmcp.companion.accessibility.McpAccessibilityService
import com.androidmcp.companion.accessibility.UiEventStore
import com.androidmcp.companion.models.ActionResultDto
import com.androidmcp.companion.models.FindElementsRequest
import com.androidmcp.companion.models.NotificationEventsResponse
import com.androidmcp.companion.models.UiEventsResponse
import com.androidmcp.companion.models.VerifyUiConditionRequest
import com.androidmcp.companion.models.VerifyUiConditionResponse
import com.androidmcp.companion.notifications.McpNotificationListenerService
import com.androidmcp.companion.notifications.NotificationEventStore
import com.androidmcp.companion.policy.CompanionPolicyStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Implements Set 4 (Events and observation) on the Android device.
 */
class EventsObservationHandler(
    private val policy: CompanionPolicyStore,
    private val uiHandler: UiTreeHandler,
) {
    fun getUiEvents(
        sinceSeq: Long = 0L,
        eventTypes: Set<String>? = null,
        packageName: String? = null,
        limit: Int = 50,
    ): UiEventsResponse {
        val events = UiEventStore.query(
            sinceSeq = sinceSeq,
            eventTypes = eventTypes,
            packageName = packageName,
            limit = limit,
        )
        return UiEventsResponse(
            latestSeq = UiEventStore.currentSeq(),
            events = events,
        )
    }

    suspend fun waitForUiChange(
        sinceSeq: Long? = null,
        eventTypes: Set<String>? = null,
        packageName: String? = null,
        timeoutMs: Long = 5000L,
        settleMs: Long = 200L,
    ): UiEventsResponse {
        val baselineSeq = sinceSeq ?: UiEventStore.currentSeq()
        val existing = UiEventStore.query(
            sinceSeq = baselineSeq,
            eventTypes = eventTypes,
            packageName = packageName,
            limit = 50,
        )
        if (existing.isEmpty()) {
            withTimeoutOrNull(timeoutMs.coerceIn(50L, 60_000L)) {
                UiEventStore.stream
                    .filter { ev ->
                        ev.seq > baselineSeq &&
                            (eventTypes == null || ev.eventType in eventTypes) &&
                            (packageName == null || ev.packageName == packageName)
                    }
                    .firstOrNull()
            }
        }
        if (settleMs > 0L) {
            delay(settleMs.coerceIn(0L, 2000L))
        }
        val collected = UiEventStore.query(
            sinceSeq = baselineSeq,
            eventTypes = eventTypes,
            packageName = packageName,
            limit = 100,
        )
        return UiEventsResponse(
            latestSeq = UiEventStore.currentSeq(),
            events = collected,
        )
    }

    fun getNotificationEvents(
        sinceSeq: Long = 0L,
        packageName: String? = null,
        activeOnly: Boolean = true,
        limit: Int = 30,
    ): NotificationEventsResponse {
        val events = NotificationEventStore.query(
            sinceSeq = sinceSeq,
            packageName = packageName,
            activeOnly = activeOnly,
            allowedPackages = policy.getAllowedNotificationPackages(),
            allowNonBlockedDefault = policy.isAllowAllNonBlockedNotifications(),
            blockedPackages = policy.getBlockedPackages(),
            limit = limit,
        )
        return NotificationEventsResponse(
            latestSeq = NotificationEventStore.currentSeq(),
            listenerEnabled = McpNotificationListenerService.isConnected(),
            events = events,
        )
    }

    suspend fun getActionResult(
        actionId: String?,
        waitSettleMs: Long = 250L,
    ): ActionResultDto {
        if (waitSettleMs > 0L) {
            delay(waitSettleMs.coerceIn(0L, 3000L))
        }
        val postPkg = McpAccessibilityService.instance.get()?.currentForeground()?.packageName
        return UiEventStore.getActionResult(actionId, postPkg)
            ?: throw IllegalArgumentException(
                if (actionId != null) "Action '$actionId' not found in recent history."
                else "No actions have been dispatched yet."
            )
    }

    fun verifyUiCondition(req: VerifyUiConditionRequest): VerifyUiConditionResponse {
        val snap = uiHandler.captureUiTree()
        val checks = mutableListOf<String>()
        var passed = true
        val reasons = mutableListOf<String>()

        if (!req.expectedPackage.isNullOrBlank()) {
            val pkgOk = snap.packageName == req.expectedPackage
            checks.add("package==${req.expectedPackage}:${if (pkgOk) "pass" else "fail(${snap.packageName})"}")
            if (!pkgOk) {
                passed = false
                reasons.add("Expected package '${req.expectedPackage}', got '${snap.packageName}'.")
            }
        }

        val hasElementQuery = listOf(req.text, req.contentDescription, req.resourceId).any { !it.isNullOrBlank() }
        if (hasElementQuery) {
            val found = uiHandler.findElements(
                FindElementsRequest(
                    text = req.text,
                    contentDescription = req.contentDescription,
                    resourceId = req.resourceId,
                    exact = req.exact,
                    snapshotId = snap.snapshotId,
                    limit = 20,
                )
            )
            val stateOk = when (req.state.lowercase()) {
                "absent" -> found.elements.isEmpty()
                "present" -> found.elements.isNotEmpty()
                "enabled" -> found.elements.any { it.enabled }
                "focused" -> found.elements.any { it.focused }
                "checked" -> found.elements.any { it.checked }
                else -> throw IllegalArgumentException("Unsupported condition state '${req.state}'.")
            }
            checks.add("element[${req.state}]:${if (stateOk) "pass" else "fail(matches=${found.elements.size})"}")
            if (!stateOk) {
                passed = false
                reasons.add("Element condition state='${req.state}' was not satisfied.")
            }
        }

        return VerifyUiConditionResponse(
            ok = true,
            passed = passed,
            snapshotId = snap.snapshotId,
            activePackage = snap.packageName,
            checks = checks,
            reason = reasons.joinToString("; ").takeIf { it.isNotEmpty() },
        )
    }
}
