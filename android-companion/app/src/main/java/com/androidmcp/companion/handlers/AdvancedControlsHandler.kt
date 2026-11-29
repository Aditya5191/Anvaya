package com.androidmcp.companion.handlers

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Path
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.androidmcp.companion.InterventionActivity
import com.androidmcp.companion.accessibility.McpAccessibilityService
import com.androidmcp.companion.models.DeviceContextDto
import com.androidmcp.companion.models.MultiStepGestureRequest
import com.androidmcp.companion.models.ShortcutRouteDto
import com.androidmcp.companion.models.TouchActionResultDto
import com.androidmcp.companion.models.UserInterventionRequest
import com.androidmcp.companion.models.UserInterventionResponse
import com.androidmcp.companion.notifications.McpNotificationListenerService
import com.androidmcp.companion.policy.CompanionPolicyStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Implements Set 7 (Advanced controls): multi-step gestures, shortcuts discovery,
 * non-sensitive device context, and user intervention handoff.
 */
class AdvancedControlsHandler(
    private val context: Context,
    private val policy: CompanionPolicyStore,
) {
    private val gestureSeq = AtomicInteger(0)

    private fun launchContext(): Context = McpAccessibilityService.instance.get() ?: context

    private fun requireService(): McpAccessibilityService =
        McpAccessibilityService.instance.get()
            ?: throw IllegalStateException(
                "Accessibility service is not enabled. Enable 'Android MCP Accessibility Bridge' on the phone."
            )

    suspend fun performMultiStepGesture(req: MultiStepGestureRequest): TouchActionResultDto {
        val service = requireService()
        val pkg = service.currentForeground().packageName
        if (pkg != null && policy.isPackageBlocked(pkg)) {
            return TouchActionResultDto(
                ok = false,
                action = "multi_step_gesture",
                message = "Active package '$pkg' is blocked by Companion policy.",
                dispatched = false,
                packageName = pkg,
            )
        }
        if (req.strokes.isEmpty() || req.strokes.size > 10) {
            return TouchActionResultDto(
                ok = false,
                action = "multi_step_gesture",
                message = "Provide between 1 and 10 gesture strokes.",
                dispatched = false,
            )
        }

        val (w, h) = displaySize()
        val builder = GestureDescription.Builder()
        var maxEndMs = 0L

        for (stroke in req.strokes) {
            if (stroke.points.size < 2) {
                return TouchActionResultDto(
                    ok = false,
                    action = "multi_step_gesture",
                    message = "Each stroke requires at least 2 [x, y] points.",
                    dispatched = false,
                )
            }
            for (pt in stroke.points) {
                if (pt.size != 2 || pt[0] !in 0 until w || pt[1] !in 0 until h) {
                    return TouchActionResultDto(
                        ok = false,
                        action = "multi_step_gesture",
                        message = "Stroke point $pt is outside display bounds ${w}x${h}.",
                        dispatched = false,
                    )
                }
            }
            val startMs = stroke.startTimeMs.coerceIn(0L, 10_000L)
            val durMs = stroke.durationMs.coerceIn(50L, 5_000L)
            maxEndMs = maxOf(maxEndMs, startMs + durMs)
            if (maxEndMs > 10_000L) {
                return TouchActionResultDto(
                    ok = false,
                    action = "multi_step_gesture",
                    message = "Total multi-step gesture duration exceeds 10000ms safety cap.",
                    dispatched = false,
                )
            }
            val path = Path().apply {
                moveTo(stroke.points[0][0].toFloat(), stroke.points[0][1].toFloat())
                for (i in 1 until stroke.points.size) {
                    lineTo(stroke.points[i][0].toFloat(), stroke.points[i][1].toFloat())
                }
            }
            builder.addStroke(GestureDescription.StrokeDescription(path, startMs, durMs))
        }

        val deferred = CompletableDeferred<Boolean>()
        val dispatched = service.dispatchGesture(
            builder.build(),
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    deferred.complete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    deferred.complete(false)
                }
            },
            null,
        )
        val ok = if (dispatched) {
            withTimeoutOrNull(maxEndMs + 3000L) { deferred.await() } ?: false
        } else {
            false
        }

        return TouchActionResultDto(
            ok = ok,
            action = "multi_step_gesture",
            message = if (ok) "Completed ${req.strokes.size}-stroke gesture." else "Multi-step gesture failed or cancelled.",
            dispatched = ok,
            actionId = "gest_${gestureSeq.incrementAndGet()}",
            packageName = pkg,
            details = mapOf("stroke_count" to req.strokes.size.toString()),
        )
    }

    fun inspectSupportedShortcuts(packageName: String?, query: String?): List<ShortcutRouteDto> {
        val pm = context.packageManager
        val q = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val results = mutableListOf<ShortcutRouteDto>()

        // 1. LauncherApps pinned/manifest shortcuts if caller has permission (default launcher or own app)
        runCatching {
            val la = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            if (la != null && la.hasShortcutHostPermission()) {
                val queryObj = LauncherApps.ShortcutQuery().apply {
                    setQueryFlags(
                        LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                            LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                            LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                    )
                    if (!packageName.isNullOrBlank()) setPackage(packageName)
                }
                la.getShortcuts(queryObj, Process.myUserHandle())?.forEach { sc ->
                    val label = sc.shortLabel?.toString() ?: sc.longLabel?.toString() ?: sc.id
                    results.add(
                        ShortcutRouteDto(
                            packageName = sc.`package`,
                            kind = "app_shortcut",
                            id = sc.id,
                            label = label,
                            activityName = sc.activity?.className,
                        )
                    )
                }
            }
        }

        // 2. Exported intent routes & shortcut activities from PackageManager
        val intentSpecs = listOf(
            "launcher" to Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            "create_shortcut" to Intent(Intent.ACTION_CREATE_SHORTCUT),
            "share_target" to Intent(Intent.ACTION_SEND).setType("text/plain"),
            "browsable_https" to Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
                .addCategory(Intent.CATEGORY_BROWSABLE),
        )
        val seen = HashSet<String>()
        for ((kind, intent) in intentSpecs) {
            if (!packageName.isNullOrBlank()) {
                intent.setPackage(packageName)
            }
            val resolved = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            for (ri in resolved) {
                val ai = ri.activityInfo ?: continue
                if (policy.isPackageBlocked(ai.packageName)) continue
                val key = "$kind|${ai.packageName}|${ai.name}"
                if (!seen.add(key)) continue
                val appLabel = runCatching {
                    pm.getApplicationLabel(ai.applicationInfo).toString()
                }.getOrNull()
                val actLabel = runCatching { ri.loadLabel(pm).toString() }.getOrNull() ?: ai.name
                results.add(
                    ShortcutRouteDto(
                        packageName = ai.packageName,
                        appName = appLabel,
                        kind = kind,
                        label = actLabel,
                        action = intent.action,
                        activityName = ai.name,
                        schemes = if (kind == "browsable_https") listOf("https", "http") else emptyList(),
                    )
                )
            }
        }

        return if (q != null) {
            results.filter {
                "${it.packageName} ${it.appName.orEmpty()} ${it.label} ${it.kind} ${it.activityName.orEmpty()}"
                    .lowercase()
                    .contains(q)
            }
        } else {
            results
        }.take(100)
    }

    fun getDeviceContext(): DeviceContextDto {
        val (w, h) = displaySize()
        val densityDpi = context.resources.displayMetrics.densityDpi
        val orientation = if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            "landscape"
        } else {
            "portrait"
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

        val batIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val transport = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }

        return DeviceContextDto(
            sdkInt = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE,
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            screenWidthPx = w,
            screenHeightPx = h,
            densityDpi = densityDpi,
            orientation = orientation,
            screenInteractive = pm.isInteractive,
            deviceLocked = km.isKeyguardLocked,
            batteryPercent = pct,
            isCharging = charging,
            networkTransport = transport,
            accessibilityEnabled = McpAccessibilityService.isEnabled(),
            notificationListenerEnabled = McpNotificationListenerService.isConnected(),
        )
    }

    suspend fun requestUserIntervention(req: UserInterventionRequest): UserInterventionResponse {
        val deferred = CompletableDeferred<UserInterventionResponse>()
        InterventionActivity.pendingIntervention.set(deferred)

        val intent = Intent(context, InterventionActivity::class.java).apply {
            putExtra(InterventionActivity.EXTRA_REASON, req.reason)
            putExtra(InterventionActivity.EXTRA_INSTRUCTIONS, req.instructions)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        postInterventionNotification(req.reason, req.instructions, intent)

        runCatching { launchContext().startActivity(intent) }.onFailure { exc ->
            InterventionActivity.pendingIntervention.compareAndSet(deferred, null)
            return UserInterventionResponse(
                ok = false,
                status = "launch_failed",
                completed = false,
                message = "Could not display intervention UI: ${exc.message}",
            )
        }

        if (!req.waitForCompletion) {
            return UserInterventionResponse(
                ok = true,
                status = "pending_user",
                completed = false,
                message = "User intervention prompt displayed on device.",
            )
        }

        return withTimeoutOrNull(req.timeoutMs.coerceIn(5_000L, 300_000L)) {
            deferred.await()
        } ?: run {
            InterventionActivity.pendingIntervention.compareAndSet(deferred, null)
            UserInterventionResponse(
                ok = false,
                status = "timeout",
                completed = false,
                message = "Timed out waiting for user intervention.",
            )
        }
    }

    private fun postInterventionNotification(reason: String, instructions: String, intent: Intent) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    "android_mcp_intervention",
                    "User Intervention",
                    NotificationManager.IMPORTANCE_HIGH,
                )
            )
        }
        val pi = PendingIntent.getActivity(
            context,
            2002,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(context, "android_mcp_intervention")
            .setContentTitle("Action Needed: $reason")
            .setContentText(instructions)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(2002, notif) }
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
}
