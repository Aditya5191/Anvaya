package com.androidmcp.companion.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ClickElementRequest(
    @SerialName("element_id") val elementId: String,
    @SerialName("snapshot_id") val snapshotId: String? = null,
    @SerialName("fallback_to_ancestor") val fallbackToAncestor: Boolean = true,
)

@Serializable
data class SetTextRequest(
    @SerialName("element_id") val elementId: String,
    val text: String,
    @SerialName("snapshot_id") val snapshotId: String? = null,
    @SerialName("clear_first") val clearFirst: Boolean = true,
    val submit: Boolean = false,
)

@Serializable
data class ScrollElementRequest(
    @SerialName("element_id") val elementId: String? = null,
    val direction: String = "down",
    @SerialName("snapshot_id") val snapshotId: String? = null,
)

@Serializable
data class TapCoordinatesRequest(
    val x: Int,
    val y: Int,
)

@Serializable
data class SwipeRequest(
    @SerialName("start_x") val startX: Int,
    @SerialName("start_y") val startY: Int,
    @SerialName("end_x") val endX: Int,
    @SerialName("end_y") val endY: Int,
    @SerialName("duration_ms") val durationMs: Long = 300L,
)

@Serializable
data class GlobalActionRequest(
    val action: String,
)

@Serializable
data class TouchActionResultDto(
    val ok: Boolean,
    val action: String,
    val message: String,
    val dispatched: Boolean = true,
    @SerialName("action_id") val actionId: String? = null,
    @SerialName("snapshot_id") val snapshotId: String? = null,
    @SerialName("element_id") val elementId: String? = null,
    @SerialName("resolved_element_id") val resolvedElementId: String? = null,
    @SerialName("package_name") val packageName: String? = null,
    val details: Map<String, String> = emptyMap(),
)
