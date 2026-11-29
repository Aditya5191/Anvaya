package com.androidmcp.companion.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.androidmcp.companion.models.ForegroundAppDto
import com.androidmcp.companion.policy.CompanionPolicyStore
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

/**
 * Core AccessibilityService for UI observation, foreground tracking, event streaming, and touch/gesture dispatch.
 */
class McpAccessibilityService : AccessibilityService() {

    private var policy: CompanionPolicyStore? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        policy = CompanionPolicyStore(applicationContext)
        instance.set(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        val cls = event.className?.toString()
        val nowIso = Instant.now().toString()

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !pkg.isNullOrBlank()) {
            val title = event.text?.firstOrNull()?.toString()
            lastForeground.set(
                ForegroundAppDto(
                    packageName = pkg,
                    activityName = cls,
                    windowTitle = title,
                    source = "accessibility",
                    observedAt = nowIso,
                )
            )
        }

        val mappedType = mapEventType(event.eventType) ?: return
        val blocked = pkg != null && (policy?.isPackageBlocked(pkg) == true)
        val safeText = when {
            blocked || event.isPassword -> "[REDACTED]"
            else -> event.text?.joinToString(" ")?.takeIf { it.isNotBlank() }
        }
        val safeDesc = if (blocked) "[REDACTED]" else event.contentDescription?.toString()

        UiEventStore.append(
            eventType = mappedType,
            rawType = event.eventType,
            packageName = pkg,
            className = cls,
            text = safeText,
            contentDescription = safeDesc,
            timestamp = nowIso,
        )
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        instance.compareAndSet(this, null)
        super.onDestroy()
    }

    fun currentForeground(): ForegroundAppDto {
        val cached = lastForeground.get()
        val rootPkg = rootInActiveWindow?.packageName?.toString()
        if (rootPkg != null && rootPkg != cached?.packageName) {
            return ForegroundAppDto(
                packageName = rootPkg,
                activityName = cached?.activityName,
                windowTitle = cached?.windowTitle,
                source = "accessibility",
                observedAt = Instant.now().toString(),
            )
        }
        return cached ?: ForegroundAppDto(
            packageName = rootPkg,
            activityName = null,
            windowTitle = null,
            source = "accessibility",
            observedAt = Instant.now().toString(),
        )
    }

    private fun mapEventType(eventType: Int): String? = when (eventType) {
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "window_changed"
        AccessibilityEvent.TYPE_WINDOWS_CHANGED -> "windows_changed"
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> "content_changed"
        AccessibilityEvent.TYPE_VIEW_FOCUSED,
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> "focus_changed"
        AccessibilityEvent.TYPE_VIEW_CLICKED,
        AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> "view_clicked"
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
        AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> "text_changed"
        AccessibilityEvent.TYPE_VIEW_SCROLLED -> "scroll_changed"
        AccessibilityEvent.TYPE_VIEW_SELECTED,
        AccessibilityEvent.TYPE_ANNOUNCEMENT -> "state_changed"
        else -> null
    }

    companion object {
        val instance = AtomicReference<McpAccessibilityService?>(null)
        private val lastForeground = AtomicReference<ForegroundAppDto?>(null)

        fun isEnabled(): Boolean = instance.get() != null
    }
}
