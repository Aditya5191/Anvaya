package com.androidmcp.companion.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GestureStrokeDto(
    val points: List<List<Int>>,
    @SerialName("start_time_ms") val startTimeMs: Long = 0L,
    @SerialName("duration_ms") val durationMs: Long = 300L,
)

@Serializable
data class MultiStepGestureRequest(
    val strokes: List<GestureStrokeDto>,
)

@Serializable
data class ShortcutRouteDto(
    @SerialName("package_name") val packageName: String,
    @SerialName("app_name") val appName: String? = null,
    val kind: String,
    val id: String? = null,
    val label: String,
    val action: String? = null,
    @SerialName("activity_name") val activityName: String? = null,
    val schemes: List<String> = emptyList(),
)

@Serializable
data class InspectShortcutsResponse(
    val shortcuts: List<ShortcutRouteDto>,
)

@Serializable
data class DeviceContextDto(
    @SerialName("sdk_int") val sdkInt: Int,
    @SerialName("android_release") val androidRelease: String,
    val manufacturer: String,
    val model: String,
    @SerialName("screen_width_px") val screenWidthPx: Int,
    @SerialName("screen_height_px") val screenHeightPx: Int,
    @SerialName("density_dpi") val densityDpi: Int,
    val orientation: String,
    @SerialName("screen_interactive") val screenInteractive: Boolean,
    @SerialName("device_locked") val deviceLocked: Boolean,
    @SerialName("battery_percent") val batteryPercent: Int,
    @SerialName("is_charging") val isCharging: Boolean,
    @SerialName("network_transport") val networkTransport: String,
    @SerialName("accessibility_enabled") val accessibilityEnabled: Boolean,
    @SerialName("notification_listener_enabled") val notificationListenerEnabled: Boolean,
)

@Serializable
data class UserInterventionRequest(
    val reason: String,
    val instructions: String,
    @SerialName("timeout_ms") val timeoutMs: Long = 120_000L,
    @SerialName("wait_for_completion") val waitForCompletion: Boolean = true,
)

@Serializable
data class UserInterventionResponse(
    val ok: Boolean,
    val status: String,
    val completed: Boolean,
    val message: String,
)
