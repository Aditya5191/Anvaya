package com.androidmcp.companion.handlers

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony
import com.androidmcp.companion.accessibility.McpAccessibilityService
import com.androidmcp.companion.models.ActionDispatchDto
import com.androidmcp.companion.models.AppInfoDto
import com.androidmcp.companion.models.AppMatchDto
import com.androidmcp.companion.models.DeepLinkRequest
import com.androidmcp.companion.models.ForegroundAppDto
import com.androidmcp.companion.models.LaunchAppRequest
import com.androidmcp.companion.policy.CompanionPolicyStore
import java.time.Instant
import kotlin.math.max

/**
 * Implements Set 1 (App management) on the Android device.
 */
class AppManagementHandler(
    private val context: Context,
    private val policy: CompanionPolicyStore,
) {
    private val pm: PackageManager = context.packageManager

    private val spokenAliasBuckets: Map<String, Set<String>> = mapOf(
        "messages" to setOf("messages", "sms", "text", "messaging"),
        "phone" to setOf("phone", "dialer", "call", "calls"),
        "browser" to setOf("browser", "chrome", "web", "internet"),
        "camera" to setOf("camera", "photo", "photos"),
        "settings" to setOf("settings", "preferences", "system settings"),
        "calendar" to setOf("calendar", "schedule", "events"),
        "contacts" to setOf("contacts", "people", "address book"),
        "clock" to setOf("clock", "alarm", "timer"),
        "files" to setOf("files", "file manager", "documents"),
    )

    fun listInstalledApps(
        includeSystem: Boolean,
        launchableOnly: Boolean,
        query: String?,
        includeVersion: Boolean = true,
    ): List<AppInfoDto> {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val launchActivities = pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            .associateBy { it.activityInfo.packageName }
        val q = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        if (launchableOnly) {
            return launchActivities.values.mapNotNull { resolveInfo ->
                val appInfo = resolveInfo.activityInfo.applicationInfo
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val label = pm.getApplicationLabel(appInfo).toString()
                if (q != null) {
                    val hay = "$label ${appInfo.packageName}".lowercase()
                    if (!hay.contains(q)) return@mapNotNull null
                }
                val versionName = if (includeVersion) {
                    runCatching { pm.getPackageInfo(appInfo.packageName, 0)?.versionName }.getOrNull()
                } else {
                    null
                }
                AppInfoDto(
                    packageName = appInfo.packageName,
                    appName = label,
                    launchable = true,
                    enabled = appInfo.enabled,
                    isSystem = isSystem,
                    versionName = versionName,
                    mainActivity = resolveInfo.activityInfo.name,
                )
            }.sortedBy { it.appName.lowercase() }
        }

        val packages = pm.getInstalledApplications(0)

        return packages.mapNotNull { appInfo ->
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val resolveInfo = launchActivities[appInfo.packageName]
            val launchable = resolveInfo != null

            if (!includeSystem && isSystem && !launchable) return@mapNotNull null

            val label = pm.getApplicationLabel(appInfo).toString()
            if (q != null) {
                val hay = "$label ${appInfo.packageName}".lowercase()
                if (!hay.contains(q)) return@mapNotNull null
            }
            val versionName = if (includeVersion) {
                runCatching { pm.getPackageInfo(appInfo.packageName, 0)?.versionName }.getOrNull()
            } else {
                null
            }
            AppInfoDto(
                packageName = appInfo.packageName,
                appName = label,
                launchable = launchable,
                enabled = appInfo.enabled,
                isSystem = isSystem,
                versionName = versionName,
                mainActivity = resolveInfo?.activityInfo?.name,
            )
        }.sortedBy { it.appName.lowercase() }
    }

    fun resolveApp(query: String, limit: Int = 5): List<AppMatchDto> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return emptyList()

        val apps = listInstalledApps(
            includeSystem = true,
            launchableOnly = true,
            query = null,
            includeVersion = false,
        )
        val defaultSmsPkg = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()
        val defaultBrowserPkg = resolveDefaultHandlerPackage(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
        )
        val defaultDialerPkg = resolveDefaultHandlerPackage(
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:123456"))
        )
        val defaultCameraPkg = resolveDefaultHandlerPackage(
            Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        )

        val expandedTerms = mutableSetOf(needle)
        spokenAliasBuckets.forEach { (canonical, aliases) ->
            if (needle == canonical || needle in aliases) {
                expandedTerms.add(canonical)
                expandedTerms.addAll(aliases)
            }
        }

        val matches = apps.mapNotNull { app ->
            if (!app.enabled) return@mapNotNull null
            val labelL = app.appName.lowercase()
            val pkgL = app.packageName.lowercase()

            when {
                needle == pkgL -> AppMatchDto(app, 1.0, "exact_package")
                needle == labelL -> AppMatchDto(app, 0.98, "exact_label")
                (needle in spokenAliasBuckets["messages"].orEmpty() && app.packageName == defaultSmsPkg) ->
                    AppMatchDto(app, 0.96, "default_sms_role")
                (needle in spokenAliasBuckets["browser"].orEmpty() && app.packageName == defaultBrowserPkg) ->
                    AppMatchDto(app, 0.96, "default_browser_role")
                (needle in spokenAliasBuckets["phone"].orEmpty() && app.packageName == defaultDialerPkg) ->
                    AppMatchDto(app, 0.96, "default_dialer_role")
                (needle in spokenAliasBuckets["camera"].orEmpty() && app.packageName == defaultCameraPkg) ->
                    AppMatchDto(app, 0.96, "default_camera_role")
                expandedTerms.any { it == labelL || labelL.contains(it) || pkgL.contains(it) } ->
                    AppMatchDto(app, 0.88, "alias_or_substring")
                else -> {
                    val ratio = similarity(needle, labelL)
                    if (ratio >= 0.55) AppMatchDto(app, ratio * 0.8, "fuzzy_label") else null
                }
            }
        }

        return matches.sortedByDescending { it.score }.take(max(1, limit))
    }

    fun launchApp(req: LaunchAppRequest): ActionDispatchDto {
        val targetPkg = req.packageName?.trim()?.takeIf { it.isNotEmpty() }
            ?: req.aliasOrName?.let { resolveApp(it, limit = 1).firstOrNull()?.app?.packageName }
            ?: return ActionDispatchDto(
                ok = false,
                message = "No matching launchable app found.",
            )

        if (policy.isPackageBlocked(targetPkg)) {
            return ActionDispatchDto(
                ok = false,
                message = "Package '$targetPkg' is blocked by on-device Companion policy.",
                packageName = targetPkg,
            )
        }

        val intent = if (!req.activityName.isNullOrBlank()) {
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName(targetPkg, req.activityName)
            }
        } else {
            pm.getLaunchIntentForPackage(targetPkg)
        } ?: return ActionDispatchDto(
            ok = false,
            message = "Package '$targetPkg' has no launchable intent.",
            packageName = targetPkg,
        )

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val launchCtx = McpAccessibilityService.instance.get() ?: context
        return runCatching {
            launchCtx.startActivity(intent)
            ActionDispatchDto(
                ok = true,
                message = "Launched $targetPkg.",
                packageName = targetPkg,
                activityName = intent.component?.className,
            )
        }.getOrElse { exc ->
            ActionDispatchDto(
                ok = false,
                message = "Failed to launch $targetPkg: ${exc.message}",
                packageName = targetPkg,
            )
        }
    }

    fun getForegroundApp(): ForegroundAppDto {
        val service = McpAccessibilityService.instance.get()
        return service?.currentForeground() ?: ForegroundAppDto(
            packageName = null,
            activityName = null,
            windowTitle = null,
            source = "accessibility_disabled",
            observedAt = Instant.now().toString(),
        )
    }

    fun openAppSettings(packageName: String): ActionDispatchDto {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchCtx = McpAccessibilityService.instance.get() ?: context
        return runCatching {
            launchCtx.startActivity(intent)
            ActionDispatchDto(
                ok = true,
                message = "Opened app settings for $packageName.",
                packageName = "com.android.settings",
                details = mapOf("target_package" to packageName),
            )
        }.getOrElse { exc ->
            ActionDispatchDto(
                ok = false,
                message = "Failed to open settings for $packageName: ${exc.message}",
            )
        }
    }

    fun launchDeepLink(req: DeepLinkRequest): ActionDispatchDto {
        val parsed = runCatching { Uri.parse(req.uri.trim()) }.getOrNull()
            ?: return ActionDispatchDto(ok = false, message = "Malformed URI: ${req.uri}")
        val scheme = parsed.scheme?.lowercase().orEmpty()
        if (scheme !in policy.allowedDeepLinkSchemes) {
            return ActionDispatchDto(
                ok = false,
                message = "URI scheme '$scheme' is blocked by on-device policy.",
            )
        }
        if (!req.packageName.isNullOrBlank() && policy.isPackageBlocked(req.packageName)) {
            return ActionDispatchDto(
                ok = false,
                message = "Target package '${req.packageName}' is blocked by on-device policy.",
                packageName = req.packageName,
            )
        }

        val intent = Intent(req.action ?: Intent.ACTION_VIEW, parsed).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!req.packageName.isNullOrBlank()) {
                setPackage(req.packageName)
            }
        }
        val resolved = intent.resolveActivity(pm)
            ?: return ActionDispatchDto(
                ok = false,
                message = "No Android activity can handle URI '${req.uri}'.",
            )
        if (policy.isPackageBlocked(resolved.packageName)) {
            return ActionDispatchDto(
                ok = false,
                message = "Resolved handler '${resolved.packageName}' is blocked by policy.",
                packageName = resolved.packageName,
            )
        }

        val launchCtx = McpAccessibilityService.instance.get() ?: context
        return runCatching {
            launchCtx.startActivity(intent)
            ActionDispatchDto(
                ok = true,
                message = "Launched deep link via ${resolved.packageName}.",
                packageName = resolved.packageName,
                activityName = resolved.className,
                details = mapOf("uri" to req.uri),
            )
        }.getOrElse { exc ->
            ActionDispatchDto(
                ok = false,
                message = "Failed to launch deep link: ${exc.message}",
            )
        }
    }

    private fun resolveDefaultHandlerPackage(intent: Intent): String? =
        pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName

    private fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost,
                )
            }
        }
        val maxLen = max(a.length, b.length).toDouble()
        return 1.0 - (dp[a.length][b.length] / maxLen)
    }
}
