package com.androidmcp.companion.notifications

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.androidmcp.companion.models.NotificationEventDto
import com.androidmcp.companion.policy.CompanionPolicyStore
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/**
 * NotificationListenerService capturing notification events and action metadata for Sets 4 & 5.
 */
class McpNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected.set(true)
        runCatching {
            activeNotifications?.forEach { sbn ->
                ingest(sbn)
            }
        }
    }

    override fun onListenerDisconnected() {
        connected.set(false)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) {
            ingest(sbn)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null) {
            NotificationEventStore.recordRemoved(
                key = sbn.key,
                packageName = sbn.packageName,
                postedAt = Instant.now().toString(),
            )
        }
    }

    private fun ingest(sbn: StatusBarNotification) {
        val policy = CompanionPolicyStore(applicationContext)
        val pkg = sbn.packageName
        if (policy.isPackageBlocked(pkg)) return

        val notif = sbn.notification ?: return
        val extras = notif.extras
        val secret = notif.visibility == Notification.VISIBILITY_SECRET
        val title = if (secret) "[REDACTED]" else extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = if (secret) "[REDACTED]" else (
            extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
                ?: extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            )
        val subText = if (secret) null else extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()

        val appLabel = runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrNull()

        val actions = notif.actions?.mapNotNull { it.title?.toString() } ?: emptyList()
        val hasReply = notif.actions?.any { action ->
            !action.remoteInputs.isNullOrEmpty()
        } == true

        NotificationEventStore.recordPosted(
            NotificationEventDto(
                seq = 0L,
                key = sbn.key,
                packageName = pkg,
                appName = appLabel,
                title = title,
                text = text,
                subText = subText,
                status = "posted",
                ongoing = sbn.isOngoing,
                hasReplyAction = hasReply,
                actions = actions,
                postedAt = Instant.ofEpochMilli(sbn.postTime).toString(),
            ),
            sbn = sbn,
        )
    }

    companion object {
        private val connected = AtomicBoolean(false)
        fun isConnected(): Boolean = connected.get()
    }
}
