package com.androidmcp.companion.handlers

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import com.androidmcp.companion.accessibility.CachedLiveNode
import com.androidmcp.companion.accessibility.CachedSnapshot
import com.androidmcp.companion.accessibility.McpAccessibilityService
import com.androidmcp.companion.accessibility.RecordedActionEntry
import com.androidmcp.companion.accessibility.UiEventStore
import com.androidmcp.companion.accessibility.UiSnapshotStore
import com.androidmcp.companion.models.ClickElementRequest
import com.androidmcp.companion.models.GlobalActionRequest
import com.androidmcp.companion.models.ScrollElementRequest
import com.androidmcp.companion.models.SetTextRequest
import com.androidmcp.companion.models.SwipeRequest
import com.androidmcp.companion.models.TapCoordinatesRequest
import com.androidmcp.companion.models.TouchActionResultDto
import com.androidmcp.companion.policy.CompanionPolicyStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Implements Set 3 (Touch and navigation) using AccessibilityNodeInfo actions and GestureDescription.
 */
class TouchNavigationHandler(
    private val context: Context,
    private val policy: CompanionPolicyStore,
    private val uiHandler: UiTreeHandler,
) {
    private val actionSeq = AtomicInteger(0)

    private fun nextActionId(): String = "act_${actionSeq.incrementAndGet()}"

    private fun recordAndReturn(
        preSeq: Long,
        prePkg: String?,
        result: TouchActionResultDto,
    ): TouchActionResultDto {
        val aid = result.actionId ?: nextActionId()
        val withId = if (result.actionId != null) result else result.copy(actionId = aid)
        UiEventStore.recordAction(
            RecordedActionEntry(
                actionId = aid,
                action = withId.action,
                dispatched = withId.dispatched,
                message = withId.message,
                prePackage = prePkg,
                preSeq = preSeq,
            )
        )
        return withId
    }

    private fun requireService(): McpAccessibilityService =
        McpAccessibilityService.instance.get()
            ?: throw IllegalStateException(
                "Accessibility service is not enabled. Enable 'Android MCP Accessibility Bridge' on the phone."
            )

    private fun checkActivePackageAllowed(service: McpAccessibilityService): String? {
        val pkg = service.currentForeground().packageName ?: return null
        if (policy.isPackageBlocked(pkg)) {
            return "Active package '$pkg' is protected/blocked by on-device Companion policy."
        }
        return null
    }

    private fun resolveCachedNode(
        elementId: String,
        snapshotId: String?,
    ): Pair<CachedSnapshot, CachedLiveNode> {
        val cached = UiSnapshotStore.get(snapshotId)
            ?: throw IllegalArgumentException("Snapshot not found. Call get_ui_tree first.")
        val node = cached.nodesById[elementId]
            ?: throw IllegalArgumentException(
                "Element '$elementId' not found in snapshot '${cached.snapshot.snapshotId}'."
            )
        if (!UiSnapshotStore.verifyNodeStillFresh(node)) {
            throw IllegalStateException(
                "Element '$elementId' in snapshot '${cached.snapshot.snapshotId}' is stale (UI changed). Call get_ui_tree again."
            )
        }
        return cached to node
    }

    fun clickElement(req: ClickElementRequest): TouchActionResultDto {
        return performNodeClick(req, longClick = false)
    }

    fun longClickElement(req: ClickElementRequest): TouchActionResultDto {
        return performNodeClick(req, longClick = true)
    }

    private fun performNodeClick(
        req: ClickElementRequest,
        longClick: Boolean,
    ): TouchActionResultDto {
        val service = requireService()
        checkActivePackageAllowed(service)?.let { blocked ->
            return TouchActionResultDto(
                ok = false,
                action = if (longClick) "long_click" else "click",
                message = blocked,
                dispatched = false,
            )
        }

        val (snap, cachedNode) = resolveCachedNode(req.elementId, req.snapshotId)
        val actionFlag = if (longClick) {
            AccessibilityNodeInfo.ACTION_LONG_CLICK
        } else {
            AccessibilityNodeInfo.ACTION_CLICK
        }
        val actionName = if (longClick) "long_click" else "click"

        var targetNode: AccessibilityNodeInfo? = cachedNode.nodeInfo
        var resolvedId: String? = cachedNode.dto.elementId

        val supportsDirectly = targetNode != null && (
            (if (longClick) targetNode.isLongClickable else targetNode.isClickable) ||
                targetNode.actionList.any { it.id == actionFlag }
            )

        if (!supportsDirectly && req.fallbackToAncestor) {
            var cur = targetNode?.parent
            var depth = 0
            while (cur != null && depth < 8) {
                val okAncestor = (if (longClick) cur.isLongClickable else cur.isClickable) ||
                    cur.actionList.any { it.id == actionFlag }
                if (okAncestor) {
                    targetNode = cur
                    resolvedId = snap.nodesById.values.firstOrNull { it.nodeInfo == cur }?.dto?.elementId
                        ?: "ancestor_$depth"
                    break
                }
                cur = cur.parent
                depth++
            }
        }

        val finalTarget = targetNode
            ?: return TouchActionResultDto(
                ok = false,
                action = actionName,
                message = "Target node '${req.elementId}' is no longer available.",
                dispatched = false,
                snapshotId = snap.snapshot.snapshotId,
                elementId = req.elementId,
            )

        val preSeq = UiEventStore.currentSeq()
        val prePkg = service.currentForeground().packageName
        val ok = finalTarget.performAction(actionFlag)
        return recordAndReturn(
            preSeq,
            prePkg,
            TouchActionResultDto(
                ok = ok,
                action = actionName,
                message = if (ok) {
                    "Performed $actionName on '${resolvedId ?: req.elementId}'."
                } else {
                    "AccessibilityNodeInfo.performAction($actionName) returned false for '${resolvedId ?: req.elementId}'."
                },
                dispatched = ok,
                actionId = nextActionId(),
                snapshotId = snap.snapshot.snapshotId,
                elementId = req.elementId,
                resolvedElementId = resolvedId,
                packageName = service.currentForeground().packageName,
            ),
        )
    }

    fun setText(req: SetTextRequest): TouchActionResultDto {
        val service = requireService()
        checkActivePackageAllowed(service)?.let { blocked ->
            return TouchActionResultDto(
                ok = false,
                action = "set_text",
                message = blocked,
                dispatched = false,
            )
        }

        val (snap, cachedNode) = resolveCachedNode(req.elementId, req.snapshotId)
        val node = cachedNode.nodeInfo
        val isPassword = node.isPassword

        val supportsSetText = node.isEditable ||
            node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        if (!supportsSetText) {
            return TouchActionResultDto(
                ok = false,
                action = "set_text",
                message = "Element '${req.elementId}' is not editable and does not support ACTION_SET_TEXT.",
                dispatched = false,
                snapshotId = snap.snapshot.snapshotId,
                elementId = req.elementId,
            )
        }

        val preSeq = UiEventStore.currentSeq()
        val prePkg = service.currentForeground().packageName
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val newText = if (!req.clearFirst && !isPassword) {
            (node.text?.toString().orEmpty()) + req.text
        } else {
            req.text
        }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        val setOk = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        var submitted = false
        if (setOk && req.submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            submitted = node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }

        return recordAndReturn(
            preSeq,
            prePkg,
            TouchActionResultDto(
                ok = setOk,
                action = "set_text",
                message = if (setOk) {
                    "Set text on '${req.elementId}'." + if (submitted) " (IME submitted)" else ""
                } else {
                    "ACTION_SET_TEXT failed on '${req.elementId}'."
                },
                dispatched = setOk,
                actionId = nextActionId(),
                snapshotId = snap.snapshot.snapshotId,
                elementId = req.elementId,
                resolvedElementId = req.elementId,
                packageName = service.currentForeground().packageName,
                details = mapOf(
                    "submitted" to submitted.toString(),
                    "is_password" to isPassword.toString(),
                ),
            ),
        )
    }

    fun scrollElement(req: ScrollElementRequest): TouchActionResultDto {
        val service = requireService()
        checkActivePackageAllowed(service)?.let { blocked ->
            return TouchActionResultDto(
                ok = false,
                action = "scroll",
                message = blocked,
                dispatched = false,
            )
        }

        val snap = if (req.snapshotId != null) {
            UiSnapshotStore.get(req.snapshotId)
                ?: throw IllegalArgumentException("Snapshot '${req.snapshotId}' not found.")
        } else {
            val fresh = uiHandler.captureUiTree()
            UiSnapshotStore.get(fresh.snapshotId)!!
        }

        val target = if (!req.elementId.isNullOrBlank()) {
            val node = snap.nodesById[req.elementId]
                ?: throw IllegalArgumentException(
                    "Element '${req.elementId}' not found in snapshot '${snap.snapshot.snapshotId}'."
                )
            if (!UiSnapshotStore.verifyNodeStillFresh(node)) {
                throw IllegalStateException("Element '${req.elementId}' is stale. Call get_ui_tree again.")
            }
            node
        } else {
            snap.nodesById.values.firstOrNull { it.dto.scrollable }
                ?: return TouchActionResultDto(
                    ok = false,
                    action = "scroll",
                    message = "No scrollable container found on the current screen.",
                    dispatched = false,
                    snapshotId = snap.snapshot.snapshotId,
                )
        }

        val dir = req.direction.lowercase()
        val actionIds = when (dir) {
            "down", "forward" -> listOf(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id,
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            )
            "up", "backward" -> listOf(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
            )
            "right" -> listOf(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id,
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            )
            "left" -> listOf(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id,
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
            )
            else -> throw IllegalArgumentException("Unsupported scroll direction: '${req.direction}'.")
        }

        val preSeq = UiEventStore.currentSeq()
        val prePkg = service.currentForeground().packageName
        val supportedIds = target.nodeInfo.actionList.map { it.id }.toSet()
        val chosenAction = actionIds.firstOrNull { it in supportedIds } ?: actionIds.last()
        val ok = target.nodeInfo.performAction(chosenAction)

        return recordAndReturn(
            preSeq,
            prePkg,
            TouchActionResultDto(
                ok = ok,
                action = "scroll",
                message = if (ok) {
                    "Scrolled '${target.dto.elementId}' $dir."
                } else {
                    "Scroll $dir returned false (container may already be at edge)."
                },
                dispatched = ok,
                actionId = nextActionId(),
                snapshotId = snap.snapshot.snapshotId,
                elementId = req.elementId ?: target.dto.elementId,
                resolvedElementId = target.dto.elementId,
                packageName = service.currentForeground().packageName,
                details = mapOf("direction" to dir),
            ),
        )
    }

    suspend fun tapCoordinates(req: TapCoordinatesRequest): TouchActionResultDto {
        val service = requireService()
        checkActivePackageAllowed(service)?.let { blocked ->
            return TouchActionResultDto(
                ok = false,
                action = "tap_coordinates",
                message = blocked,
                dispatched = false,
            )
        }
        val (w, h) = displaySize()
        if (req.x !in 0 until w || req.y !in 0 until h) {
            return TouchActionResultDto(
                ok = false,
                action = "tap_coordinates",
                message = "Coordinates (${req.x}, ${req.y}) outside screen bounds ${w}x${h}.",
                dispatched = false,
            )
        }

        val path = Path().apply { moveTo(req.x.toFloat(), req.y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()

        val preSeq = UiEventStore.currentSeq()
        val prePkg = service.currentForeground().packageName
        val ok = dispatchGestureAsync(service, gesture)
        return recordAndReturn(
            preSeq,
            prePkg,
            TouchActionResultDto(
                ok = ok,
                action = "tap_coordinates",
                message = if (ok) "Tapped (${req.x}, ${req.y})." else "Gesture tap failed or was cancelled.",
                dispatched = ok,
                actionId = nextActionId(),
                packageName = service.currentForeground().packageName,
                details = mapOf("x" to req.x.toString(), "y" to req.y.toString()),
            ),
        )
    }

    suspend fun swipe(req: SwipeRequest): TouchActionResultDto {
        val service = requireService()
        checkActivePackageAllowed(service)?.let { blocked ->
            return TouchActionResultDto(
                ok = false,
                action = "swipe",
                message = blocked,
                dispatched = false,
            )
        }
        val (w, h) = displaySize()
        if (req.startX !in 0 until w || req.startY !in 0 until h ||
            req.endX !in 0 until w || req.endY !in 0 until h
        ) {
            return TouchActionResultDto(
                ok = false,
                action = "swipe",
                message = "Swipe coordinates outside screen bounds ${w}x${h}.",
                dispatched = false,
            )
        }

        val dur = req.durationMs.coerceIn(50L, 5000L)
        val path = Path().apply {
            moveTo(req.startX.toFloat(), req.startY.toFloat())
            lineTo(req.endX.toFloat(), req.endY.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, dur))
            .build()

        val preSeq = UiEventStore.currentSeq()
        val prePkg = service.currentForeground().packageName
        val ok = dispatchGestureAsync(service, gesture)
        return recordAndReturn(
            preSeq,
            prePkg,
            TouchActionResultDto(
                ok = ok,
                action = "swipe",
                message = if (ok) {
                    "Swiped (${req.startX},${req.startY}) -> (${req.endX},${req.endY}) in ${dur}ms."
                } else {
                    "Gesture swipe failed or was cancelled."
                },
                dispatched = ok,
                actionId = nextActionId(),
                packageName = service.currentForeground().packageName,
            ),
        )
    }

    fun globalAction(req: GlobalActionRequest): TouchActionResultDto {
        val service = requireService()
        val code = when (req.action.lowercase()) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> return TouchActionResultDto(
                ok = false,
                action = req.action,
                message = "Unsupported global action '${req.action}'.",
                dispatched = false,
            )
        }
        val preSeq = UiEventStore.currentSeq()
        val prePkg = service.currentForeground().packageName
        val ok = service.performGlobalAction(code)
        return recordAndReturn(
            preSeq,
            prePkg,
            TouchActionResultDto(
                ok = ok,
                action = req.action,
                message = if (ok) "Dispatched global action '${req.action}'." else "performGlobalAction(${req.action}) returned false.",
                dispatched = ok,
                actionId = nextActionId(),
                packageName = service.currentForeground().packageName,
            ),
        )
    }

    private fun displaySize(): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = context.resources.displayMetrics
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private suspend fun dispatchGestureAsync(
        service: McpAccessibilityService,
        gesture: GestureDescription,
    ): Boolean {
        val result = CompletableDeferred<Boolean>()
        val dispatched = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    result.complete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    result.complete(false)
                }
            },
            null,
        )
        if (!dispatched) return false
        return withTimeoutOrNull(6000L) { result.await() } ?: false
    }
}
