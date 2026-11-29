package com.androidmcp.companion.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ContactMatchDto(
    @SerialName("contact_id") val contactId: String,
    @SerialName("display_name") val displayName: String,
    val nickname: String? = null,
    @SerialName("phone_numbers") val phoneNumbers: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
)

@Serializable
data class SearchContactsResponse(
    val contacts: List<ContactMatchDto>,
)

@Serializable
data class DialContactRequest(
    @SerialName("phone_number") val phoneNumber: String? = null,
    @SerialName("contact_name") val contactName: String? = null,
)

@Serializable
data class ReplyNotificationRequest(
    @SerialName("notification_key") val notificationKey: String,
    @SerialName("reply_text") val replyText: String,
)

@Serializable
data class PrepareSmsRequest(
    val recipient: String? = null,
    @SerialName("contact_name") val contactName: String? = null,
    val body: String = "",
)

@Serializable
data class CalendarEventDto(
    @SerialName("event_id") val eventId: Long,
    @SerialName("calendar_id") val calendarId: Long,
    val title: String,
    val description: String? = null,
    val location: String? = null,
    @SerialName("start_iso") val startIso: String,
    @SerialName("end_iso") val endIso: String,
    @SerialName("all_day") val allDay: Boolean = false,
)

@Serializable
data class QueryCalendarResponse(
    val events: List<CalendarEventDto>,
)

@Serializable
data class CreateCalendarEventRequest(
    val title: String,
    @SerialName("start_iso") val startIso: String,
    @SerialName("end_iso") val endIso: String,
    val description: String? = null,
    val location: String? = null,
    val mode: String = "prepare",
    @SerialName("calendar_id") val calendarId: Long? = null,
)

@Serializable
data class PickDocumentRequest(
    @SerialName("mime_types") val mimeTypes: List<String> = listOf("*/*"),
    @SerialName("allow_multiple") val allowMultiple: Boolean = false,
    @SerialName("timeout_ms") val timeoutMs: Long = 60_000L,
)

@Serializable
data class DocumentInfoDto(
    val uri: String,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("size_bytes") val sizeBytes: Long? = null,
)

@Serializable
data class PickDocumentResponse(
    val ok: Boolean,
    val cancelled: Boolean = false,
    val message: String,
    val documents: List<DocumentInfoDto> = emptyList(),
)

@Serializable
data class ShareDocumentRequest(
    val uri: String,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("target_package") val targetPackage: String? = null,
    val text: String? = null,
    val title: String = "Share document",
)

@Serializable
data class OpenUriRequest(
    val uri: String,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("package_name") val packageName: String? = null,
)
