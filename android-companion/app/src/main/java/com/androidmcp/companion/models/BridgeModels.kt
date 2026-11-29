package com.androidmcp.companion.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AppInfoDto(
    @SerialName("package_name") val packageName: String,
    @SerialName("app_name") val appName: String,
    val launchable: Boolean = true,
    val enabled: Boolean = true,
    @SerialName("is_system") val isSystem: Boolean = false,
    @SerialName("version_name") val versionName: String? = null,
    @SerialName("main_activity") val mainActivity: String? = null,
    val categories: List<String> = emptyList(),
    val aliases: List<String> = emptyList(),
)

@Serializable
data class AppListResponse(
    val apps: List<AppInfoDto>,
)

@Serializable
data class ResolveAppRequest(
    val query: String,
    val limit: Int = 5,
)

@Serializable
data class AppMatchDto(
    val app: AppInfoDto,
    val score: Double,
    @SerialName("matched_by") val matchedBy: String,
)

@Serializable
data class ResolveAppResponse(
    val matches: List<AppMatchDto>,
)

@Serializable
data class LaunchAppRequest(
    @SerialName("package_name") val packageName: String? = null,
    @SerialName("alias_or_name") val aliasOrName: String? = null,
    @SerialName("activity_name") val activityName: String? = null,
)

@Serializable
data class AppSettingsRequest(
    @SerialName("package_name") val packageName: String,
)

@Serializable
data class DeepLinkRequest(
    val uri: String,
    @SerialName("package_name") val packageName: String? = null,
    val action: String? = null,
)

@Serializable
data class ForegroundAppDto(
    @SerialName("package_name") val packageName: String? = null,
    @SerialName("activity_name") val activityName: String? = null,
    @SerialName("window_title") val windowTitle: String? = null,
    val source: String = "accessibility",
    @SerialName("observed_at") val observedAt: String,
)

@Serializable
data class ActionDispatchDto(
    val ok: Boolean,
    val message: String,
    @SerialName("package_name") val packageName: String? = null,
    @SerialName("activity_name") val activityName: String? = null,
    val details: Map<String, String> = emptyMap(),
)

@Serializable
data class HealthResponse(
    val status: String,
    val mode: String = "adb",
    @SerialName("accessibility_enabled") val accessibilityEnabled: Boolean,
    @SerialName("notification_listener_enabled") val notificationListenerEnabled: Boolean,
    @SerialName("sdk_int") val sdkInt: Int,
)

@Serializable
data class ErrorResponse(
    val error: String,
)
