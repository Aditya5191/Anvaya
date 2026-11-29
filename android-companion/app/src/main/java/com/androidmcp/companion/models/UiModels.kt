package com.androidmcp.companion.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class BoundsRectDto(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

@Serializable
data class UiActionInfoDto(
    val id: Int,
    val name: String,
    val label: String? = null,
    val arguments: List<String> = emptyList(),
)

@Serializable
data class UiNodeDto(
    @SerialName("element_id") val elementId: String,
    @SerialName("class_name") val className: String? = null,
    @SerialName("package_name") val packageName: String? = null,
    @SerialName("resource_id") val resourceId: String? = null,
    val text: String? = null,
    @SerialName("content_description") val contentDescription: String? = null,
    @SerialName("hint_text") val hintText: String? = null,
    @SerialName("state_description") val stateDescription: String? = null,
    val bounds: BoundsRectDto? = null,
    val clickable: Boolean = false,
    @SerialName("long_clickable") val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val focusable: Boolean = false,
    val focused: Boolean = false,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val visible: Boolean = true,
    @SerialName("is_password") val isPassword: Boolean = false,
    val actions: List<String> = emptyList(),
    @SerialName("structural_path") val structuralPath: String = "0",
    val children: List<UiNodeDto> = emptyList(),
)

@Serializable
data class UiTreeSnapshotDto(
    @SerialName("snapshot_id") val snapshotId: String,
    @SerialName("package_name") val packageName: String? = null,
    @SerialName("activity_name") val activityName: String? = null,
    @SerialName("window_id") val windowId: Int? = null,
    @SerialName("window_title") val windowTitle: String? = null,
    @SerialName("blocked_by_policy") val blockedByPolicy: Boolean = false,
    @SerialName("node_count") val nodeCount: Int = 0,
    @SerialName("captured_at") val capturedAt: String,
    val root: UiNodeDto? = null,
)

@Serializable
data class FindElementsRequest(
    val text: String? = null,
    @SerialName("content_description") val contentDescription: String? = null,
    @SerialName("resource_id") val resourceId: String? = null,
    @SerialName("class_name") val className: String? = null,
    val clickable: Boolean? = null,
    val editable: Boolean? = null,
    val scrollable: Boolean? = null,
    val enabled: Boolean? = null,
    val checked: Boolean? = null,
    val exact: Boolean = false,
    @SerialName("snapshot_id") val snapshotId: String? = null,
    val limit: Int = 25,
)

@Serializable
data class FindElementsResponse(
    @SerialName("snapshot_id") val snapshotId: String,
    val elements: List<UiNodeDto>,
)

@Serializable
data class ElementDetailsResponse(
    @SerialName("snapshot_id") val snapshotId: String,
    val element: UiNodeDto,
    val parent: UiNodeDto? = null,
    val children: List<UiNodeDto> = emptyList(),
    @SerialName("available_actions") val availableActions: List<UiActionInfoDto> = emptyList(),
)

@Serializable
data class AvailableActionsResponse(
    @SerialName("snapshot_id") val snapshotId: String,
    @SerialName("element_id") val elementId: String,
    val actions: List<UiActionInfoDto>,
)

@Serializable
data class FocusedElementResponse(
    @SerialName("snapshot_id") val snapshotId: String,
    @SerialName("focused_element") val focusedElement: UiNodeDto? = null,
    @SerialName("focus_type") val focusType: String = "none",
)

@Serializable
data class WindowMetadataDto(
    @SerialName("window_id") val windowId: Int,
    val title: String? = null,
    @SerialName("package_name") val packageName: String? = null,
    @SerialName("window_type") val windowType: String = "application",
    val layer: Int = 0,
    val active: Boolean = false,
    val focused: Boolean = false,
    val bounds: BoundsRectDto? = null,
)

@Serializable
data class WindowInfoResponse(
    @SerialName("active_window") val activeWindow: WindowMetadataDto? = null,
    val windows: List<WindowMetadataDto> = emptyList(),
)

@Serializable
data class UiDiffRequest(
    @SerialName("from_snapshot_id") val fromSnapshotId: String? = null,
    @SerialName("to_snapshot_id") val toSnapshotId: String? = null,
)

@Serializable
data class UiDiffChangeDto(
    val key: String,
    @SerialName("element_id") val elementId: String? = null,
    @SerialName("class_name") val className: String? = null,
    @SerialName("resource_id") val resourceId: String? = null,
    val before: Map<String, String> = emptyMap(),
    val after: Map<String, String> = emptyMap(),
)

@Serializable
data class UiDiffResponse(
    @SerialName("from_snapshot_id") val fromSnapshotId: String,
    @SerialName("to_snapshot_id") val toSnapshotId: String,
    @SerialName("window_changed") val windowChanged: Boolean = false,
    @SerialName("from_package") val fromPackage: String? = null,
    @SerialName("to_package") val toPackage: String? = null,
    val added: List<UiNodeDto> = emptyList(),
    val removed: List<UiNodeDto> = emptyList(),
    val modified: List<UiDiffChangeDto> = emptyList(),
    val summary: String = "",
)
