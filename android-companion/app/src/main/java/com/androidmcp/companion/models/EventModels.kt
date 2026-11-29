package com.androidmcp.companion.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class UiEventDto(
    val seq: Long,
    @SerialName("event_type") val eventType: String,
    @SerialName("raw_type") val rawType: Int,
    @SerialName("package_name") val packageName: String? = null,
    @SerialName("class_name") val className: String? = null,
    val text: String? = null,
    @SerialName("content_description") val contentDescription: String? = null,
    val timestamp: String,
)

@Serializable
data class UiEventsResponse(
    @SerialName("latest_seq") val latestSeq: Long,
    val events: List<UiEventDto>,
)

@Serializable
data class NotificationEventDto(
    val seq: Long,
    val key: String,
    @SerialName("package_name") val packageName: String,
    @SerialName("app_name") val appName: String? = null,
    val title: String? = null,
    val text: String? = null,
    @SerialName("sub_text") val subText: String? = null,
    val status: String = "posted",
    val ongoing: Boolean = false,
    @SerialName("has_reply_action") val hasReplyAction: Boolean = false,
    val actions: List<String> = emptyList(),
    @SerialName("posted_at") val postedAt: String,
)

@Serializable
data class NotificationEventsResponse(
    @SerialName("latest_seq") val latestSeq: Long,
    @SerialName("listener_enabled") val listenerEnabled: Boolean,
    val events: List<NotificationEventDto>,
)

@Serializable
data class ActionResultDto(
    val ok: Boolean,
    @SerialName("action_id") val actionId: String,
    val action: String,
    val dispatched: Boolean,
    val message: String,
    @SerialName("pre_package") val prePackage: String? = null,
    @SerialName("post_package") val postPackage: String? = null,
    @SerialName("pre_seq") val preSeq: Long,
    @SerialName("post_seq") val postSeq: Long,
    @SerialName("ui_changed") val uiChanged: Boolean,
    @SerialName("observed_events") val observedEvents: List<UiEventDto> = emptyList(),
)

@Serializable
data class VerifyUiConditionRequest(
    @SerialName("expected_package") val expectedPackage: String? = null,
    val text: String? = null,
    @SerialName("content_description") val contentDescription: String? = null,
    @SerialName("resource_id") val resourceId: String? = null,
    val state: String = "present",
    val exact: Boolean = false,
)

@Serializable
data class VerifyUiConditionResponse(
    val ok: Boolean,
    val passed: Boolean,
    @SerialName("snapshot_id") val snapshotId: String,
    @SerialName("active_package") val activePackage: String? = null,
    val checks: List<String> = emptyList(),
    val reason: String? = null,
)
