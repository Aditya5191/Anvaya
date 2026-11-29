package com.androidmcp.companion.handlers

import android.Manifest
import android.app.RemoteInput
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.androidmcp.companion.TrampolineActivity
import com.androidmcp.companion.accessibility.McpAccessibilityService
import com.androidmcp.companion.models.ActionDispatchDto
import com.androidmcp.companion.models.CalendarEventDto
import com.androidmcp.companion.models.ContactMatchDto
import com.androidmcp.companion.models.CreateCalendarEventRequest
import com.androidmcp.companion.models.DialContactRequest
import com.androidmcp.companion.models.NotificationEventsResponse
import com.androidmcp.companion.models.OpenUriRequest
import com.androidmcp.companion.models.PickDocumentRequest
import com.androidmcp.companion.models.PickDocumentResponse
import com.androidmcp.companion.models.PrepareSmsRequest
import com.androidmcp.companion.models.ReplyNotificationRequest
import com.androidmcp.companion.models.ShareDocumentRequest
import com.androidmcp.companion.notifications.McpNotificationListenerService
import com.androidmcp.companion.notifications.NotificationEventStore
import com.androidmcp.companion.policy.CompanionPolicyStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.TimeZone

/**
 * Implements Set 5 (Native Android integrations) using ContactsContract, CalendarContract,
 * Notification RemoteInput, Intents, and Storage Access Framework.
 */
class NativeIntegrationsHandler(
    private val context: Context,
    private val policy: CompanionPolicyStore,
) {
    private fun launchContext(): Context = McpAccessibilityService.instance.get() ?: context

    private fun requirePermission(permission: String, friendlyName: String) {
        if (ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException(
                "$friendlyName permission ($permission) is not granted. Open Android MCP Companion and tap 'Grant Runtime Permissions'."
            )
        }
    }

    fun searchContacts(query: String, limit: Int = 10): List<ContactMatchDto> {
        requirePermission(Manifest.permission.READ_CONTACTS, "Contacts")
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return emptyList()

        val resolver = context.contentResolver
        val matchesById = LinkedHashMap<String, ContactMatchDto>()

        // 1. Nicknames / aliases via ContactsContract.Data
        val nicknamesById = HashMap<String, String>()
        runCatching {
            val nickProjection = arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.CommonDataKinds.Nickname.NAME,
            )
            val nickSel = "${ContactsContract.Data.MIMETYPE} = ?"
            val nickArgs = arrayOf(ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE)
            resolver.query(ContactsContract.Data.CONTENT_URI, nickProjection, nickSel, nickArgs, null)
                ?.use { c ->
                    while (c.moveToNext()) {
                        val cid = c.getString(0) ?: continue
                        val nick = c.getString(1) ?: continue
                        if (nick.isNotBlank()) nicknamesById[cid] = nick
                    }
                }
        }

        // 2. Display names + phone numbers
        val phoneProj = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        resolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            phoneProj,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val cid = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                val number = cursor.getString(2)?.trim().orEmpty()
                val nick = nicknamesById[cid]
                val matchesQuery = name.lowercase().contains(needle) ||
                    (nick != null && nick.lowercase().contains(needle)) ||
                    number.replace(" ", "").contains(needle.replace(" ", ""))
                if (!matchesQuery) continue

                val existing = matchesById[cid]
                if (existing == null) {
                    if (matchesById.size >= limit.coerceAtLeast(1)) continue
                    matchesById[cid] = ContactMatchDto(
                        contactId = cid,
                        displayName = name,
                        nickname = nick,
                        phoneNumbers = if (number.isNotEmpty()) listOf(number) else emptyList(),
                    )
                } else if (number.isNotEmpty() && number !in existing.phoneNumbers) {
                    matchesById[cid] = existing.copy(phoneNumbers = existing.phoneNumbers + number)
                }
            }
        }

        // 3. Attach emails for matched contacts
        if (matchesById.isNotEmpty()) {
            val emailProj = arrayOf(
                ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                ContactsContract.CommonDataKinds.Email.ADDRESS,
            )
            resolver.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI, emailProj, null, null, null)
                ?.use { ec ->
                    while (ec.moveToNext()) {
                        val cid = ec.getString(0) ?: continue
                        val addr = ec.getString(1)?.trim().orEmpty()
                        val existing = matchesById[cid]
                        if (existing != null && addr.isNotEmpty() && addr !in existing.emails) {
                            matchesById[cid] = existing.copy(emails = existing.emails + addr)
                        }
                    }
                }
        }

        return matchesById.values.toList()
    }

    fun dialContact(req: DialContactRequest): ActionDispatchDto {
        val number = req.phoneNumber?.trim()?.takeIf { it.isNotEmpty() } ?: run {
            val name = req.contactName?.trim()?.takeIf { it.isNotEmpty() }
                ?: return ActionDispatchDto(ok = false, message = "Provide phone_number or contact_name.")
            val contacts = searchContacts(name, limit = 5)
            val withPhone = contacts.filter { it.phoneNumbers.isNotEmpty() }
            if (withPhone.isEmpty()) {
                return ActionDispatchDto(ok = false, message = "No contact with a phone number matched '$name'.")
            }
            if (withPhone.size > 1 && withPhone.none { it.displayName.equals(name, ignoreCase = true) }) {
                return ActionDispatchDto(
                    ok = false,
                    message = "Multiple contacts matched '$name': ${withPhone.joinToString { it.displayName }}. Specify phone_number or exact name.",
                )
            }
            val exact = withPhone.firstOrNull { it.displayName.equals(name, ignoreCase = true) } ?: withPhone.first()
            exact.phoneNumbers.first()
        }

        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(number)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            launchContext().startActivity(intent)
            ActionDispatchDto(
                ok = true,
                message = "Opened dialer with $number.",
                details = mapOf("phone_number" to number),
            )
        }.getOrElse { exc ->
            ActionDispatchDto(ok = false, message = "Failed to open dialer: ${exc.message}")
        }
    }

    fun readNotifications(
        packageName: String?,
        includeOngoing: Boolean,
        limit: Int,
    ): NotificationEventsResponse {
        val list = NotificationEventStore.query(
            sinceSeq = 0L,
            packageName = packageName,
            activeOnly = true,
            allowedPackages = policy.getAllowedNotificationPackages(),
            allowNonBlockedDefault = policy.isAllowAllNonBlockedNotifications(),
            blockedPackages = policy.getBlockedPackages(),
            limit = limit * 2,
        ).filter { includeOngoing || !it.ongoing }
            .take(limit.coerceAtLeast(1))

        return NotificationEventsResponse(
            latestSeq = NotificationEventStore.currentSeq(),
            listenerEnabled = McpNotificationListenerService.isConnected(),
            events = list,
        )
    }

    fun replyToNotification(req: ReplyNotificationRequest): ActionDispatchDto {
        val sbn = NotificationEventStore.getActiveSbn(req.notificationKey)
            ?: return ActionDispatchDto(
                ok = false,
                message = "Active notification '${req.notificationKey}' not found.",
            )
        if (policy.isPackageBlocked(sbn.packageName)) {
            return ActionDispatchDto(
                ok = false,
                message = "Replies to blocked package '${sbn.packageName}' are denied by policy.",
                packageName = sbn.packageName,
            )
        }
        val actions = sbn.notification?.actions ?: emptyArray()
        val replyAction = actions.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
            ?: return ActionDispatchDto(
                ok = false,
                message = "Notification '${req.notificationKey}' does not expose a RemoteInput reply action.",
                packageName = sbn.packageName,
            )

        val remoteInputs = replyAction.remoteInputs!!
        val bundle = Bundle().apply {
            for (ri in remoteInputs) {
                putCharSequence(ri.resultKey, req.replyText)
            }
        }
        val fillInIntent = Intent()
        RemoteInput.addResultsToIntent(remoteInputs, fillInIntent, bundle)

        return runCatching {
            replyAction.actionIntent.send(context, 0, fillInIntent)
            ActionDispatchDto(
                ok = true,
                message = "Sent RemoteInput reply to ${sbn.packageName}.",
                packageName = sbn.packageName,
                details = mapOf("notification_key" to req.notificationKey),
            )
        }.getOrElse { exc ->
            ActionDispatchDto(ok = false, message = "RemoteInput reply failed: ${exc.message}")
        }
    }

    fun prepareSms(req: PrepareSmsRequest): ActionDispatchDto {
        val number = req.recipient?.trim()?.takeIf { it.isNotEmpty() } ?: run {
            val name = req.contactName?.trim()?.takeIf { it.isNotEmpty() }
                ?: return ActionDispatchDto(ok = false, message = "Provide recipient or contact_name.")
            val contacts = searchContacts(name, limit = 5).filter { it.phoneNumbers.isNotEmpty() }
            if (contacts.isEmpty()) {
                return ActionDispatchDto(ok = false, message = "No contact with a phone number matched '$name'.")
            }
            val exact = contacts.firstOrNull { it.displayName.equals(name, ignoreCase = true) } ?: contacts.first()
            exact.phoneNumbers.first()
        }

        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}")).apply {
            putExtra("sms_body", req.body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            launchContext().startActivity(intent)
            ActionDispatchDto(
                ok = true,
                message = "Opened prefilled SMS composer for review ($number).",
                details = mapOf("recipient" to number),
            )
        }.getOrElse { exc ->
            ActionDispatchDto(ok = false, message = "Failed to open SMS composer: ${exc.message}")
        }
    }

    private fun parseIsoMillis(raw: String): Long =
        runCatching { Instant.parse(raw).toEpochMilli() }
            .getOrElse { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }

    fun queryCalendar(
        startIso: String?,
        endIso: String?,
        query: String?,
        limit: Int = 25,
    ): List<CalendarEventDto> {
        requirePermission(Manifest.permission.READ_CALENDAR, "Calendar")
        val now = Instant.now()
        val startMs = startIso?.let { parseIsoMillis(it) } ?: now.toEpochMilli()
        val endMs = endIso?.let { parseIsoMillis(it) }
            ?: now.plus(7, ChronoUnit.DAYS).toEpochMilli()

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
            android.content.ContentUris.appendId(this, startMs)
            android.content.ContentUris.appendId(this, endMs)
        }.build()

        val proj = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
        )

        val q = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val results = mutableListOf<CalendarEventDto>()
        context.contentResolver.query(
            uri,
            proj,
            null,
            null,
            "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext() && results.size < limit.coerceAtLeast(1)) {
                val title = c.getString(2) ?: "(No title)"
                val desc = c.getString(3)
                val loc = c.getString(4)
                if (q != null) {
                    val hay = "$title ${desc.orEmpty()} ${loc.orEmpty()}".lowercase()
                    if (!hay.contains(q)) continue
                }
                results.add(
                    CalendarEventDto(
                        eventId = c.getLong(0),
                        calendarId = c.getLong(1),
                        title = title,
                        description = desc,
                        location = loc,
                        startIso = Instant.ofEpochMilli(c.getLong(5)).toString(),
                        endIso = Instant.ofEpochMilli(c.getLong(6)).toString(),
                        allDay = c.getInt(7) != 0,
                    )
                )
            }
        }
        return results
    }

    fun createCalendarEvent(req: CreateCalendarEventRequest): ActionDispatchDto {
        val startMs = runCatching { parseIsoMillis(req.startIso) }.getOrElse {
            return ActionDispatchDto(ok = false, message = "Invalid start_iso timestamp: ${req.startIso}")
        }
        val endMs = runCatching { parseIsoMillis(req.endIso) }.getOrElse {
            return ActionDispatchDto(ok = false, message = "Invalid end_iso timestamp: ${req.endIso}")
        }

        if (req.mode.lowercase() == "prepare") {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
                putExtra(CalendarContract.Events.TITLE, req.title)
                req.description?.let { putExtra(CalendarContract.Events.DESCRIPTION, it) }
                req.location?.let { putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching {
                launchContext().startActivity(intent)
                ActionDispatchDto(
                    ok = true,
                    message = "Opened Calendar event composer for '${req.title}'.",
                    details = mapOf("mode" to "prepare"),
                )
            }.getOrElse { exc ->
                ActionDispatchDto(ok = false, message = "Failed to open Calendar composer: ${exc.message}")
            }
        }

        requirePermission(Manifest.permission.READ_CALENDAR, "Calendar")
        requirePermission(Manifest.permission.WRITE_CALENDAR, "Calendar")

        val calId = req.calendarId ?: findPrimaryCalendarId()
            ?: return ActionDispatchDto(ok = false, message = "No writable calendar found on device.")

        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.TITLE, req.title)
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, endMs)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            req.description?.let { put(CalendarContract.Events.DESCRIPTION, it) }
            req.location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
        }
        val insertedUri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            ?: return ActionDispatchDto(ok = false, message = "CalendarProvider insert returned null.")

        return ActionDispatchDto(
            ok = true,
            message = "Created calendar event '${req.title}'.",
            details = mapOf(
                "mode" to "create",
                "event_uri" to insertedUri.toString(),
                "calendar_id" to calId.toString(),
            ),
        )
    }

    private fun findPrimaryCalendarId(): Long? {
        val proj = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.VISIBLE,
        )
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, proj, null, null, null)
            ?.use { c ->
                var fallbackId: Long? = null
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val isPrimary = c.getInt(1) == 1
                    val visible = c.getInt(2) == 1
                    if (isPrimary && visible) return id
                    if (fallbackId == null && visible) fallbackId = id
                }
                return fallbackId
            }
        return null
    }

    suspend fun pickDocument(req: PickDocumentRequest): PickDocumentResponse {
        val deferred = CompletableDeferred<PickDocumentResponse>()
        TrampolineActivity.pendingPick.set(deferred)

        val intent = Intent(context, TrampolineActivity::class.java).apply {
            putExtra(TrampolineActivity.EXTRA_MIME_TYPES, req.mimeTypes.ifEmpty { listOf("*/*") }.toTypedArray())
            putExtra(TrampolineActivity.EXTRA_ALLOW_MULTIPLE, req.allowMultiple)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        runCatching { launchContext().startActivity(intent) }.onFailure { exc ->
            TrampolineActivity.pendingPick.compareAndSet(deferred, null)
            return PickDocumentResponse(
                ok = false,
                cancelled = true,
                message = "Could not launch Storage Access Framework picker: ${exc.message}",
            )
        }

        return withTimeoutOrNull(req.timeoutMs.coerceIn(5_000L, 300_000L)) {
            deferred.await()
        } ?: run {
            TrampolineActivity.pendingPick.compareAndSet(deferred, null)
            PickDocumentResponse(
                ok = false,
                cancelled = true,
                message = "Timed out waiting for user to select a document.",
            )
        }
    }

    fun shareDocument(req: ShareDocumentRequest): ActionDispatchDto {
        val parsed = runCatching { Uri.parse(req.uri.trim()) }.getOrNull()
            ?: return ActionDispatchDto(ok = false, message = "Invalid URI: ${req.uri}")
        if (parsed.scheme?.lowercase() != "content") {
            return ActionDispatchDto(
                ok = false,
                message = "Only authorized content:// URIs can be shared (got '${parsed.scheme}').",
            )
        }
        if (!req.targetPackage.isNullOrBlank() && policy.isPackageBlocked(req.targetPackage)) {
            return ActionDispatchDto(
                ok = false,
                message = "Target package '${req.targetPackage}' is blocked by policy.",
                packageName = req.targetPackage,
            )
        }

        val mime = req.mimeType ?: context.contentResolver.getType(parsed) ?: "*/*"
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, parsed)
            req.text?.let { putExtra(Intent.EXTRA_TEXT, it) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (!req.targetPackage.isNullOrBlank()) {
                setPackage(req.targetPackage)
            }
        }
        val finalIntent = if (req.targetPackage.isNullOrBlank()) {
            Intent.createChooser(shareIntent, req.title).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            shareIntent.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        }

        return runCatching {
            launchContext().startActivity(finalIntent)
            ActionDispatchDto(
                ok = true,
                message = "Opened share sheet for document URI.",
                packageName = req.targetPackage,
                details = mapOf("uri" to req.uri, "mime_type" to mime),
            )
        }.getOrElse { exc ->
            ActionDispatchDto(ok = false, message = "Failed to share document: ${exc.message}")
        }
    }

    fun openUri(req: OpenUriRequest): ActionDispatchDto {
        val parsed = runCatching { Uri.parse(req.uri.trim()) }.getOrNull()
            ?: return ActionDispatchDto(ok = false, message = "Invalid URI: ${req.uri}")
        val scheme = parsed.scheme?.lowercase().orEmpty()
        if (scheme !in setOf("content", "https", "http")) {
            return ActionDispatchDto(
                ok = false,
                message = "URI scheme '$scheme' is not permitted in open_uri (allowed: content, https, http).",
            )
        }
        if (!req.packageName.isNullOrBlank() && policy.isPackageBlocked(req.packageName)) {
            return ActionDispatchDto(
                ok = false,
                message = "Package '${req.packageName}' is blocked by policy.",
                packageName = req.packageName,
            )
        }

        val mime = req.mimeType ?: if (scheme == "content") context.contentResolver.getType(parsed) else null
        val intent = Intent(Intent.ACTION_VIEW).apply {
            if (mime != null) setDataAndType(parsed, mime) else data = parsed
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (!req.packageName.isNullOrBlank()) setPackage(req.packageName)
        }
        val resolved = intent.resolveActivity(context.packageManager)
            ?: return ActionDispatchDto(ok = false, message = "No app found on device to open '${req.uri}'.")
        if (policy.isPackageBlocked(resolved.packageName)) {
            return ActionDispatchDto(
                ok = false,
                message = "Resolved handler '${resolved.packageName}' is blocked by policy.",
                packageName = resolved.packageName,
            )
        }

        return runCatching {
            launchContext().startActivity(intent)
            ActionDispatchDto(
                ok = true,
                message = "Opened URI via ${resolved.packageName}.",
                packageName = resolved.packageName,
                activityName = resolved.className,
                details = mapOf("uri" to req.uri),
            )
        }.getOrElse { exc ->
            ActionDispatchDto(ok = false, message = "Failed to open URI: ${exc.message}")
        }
    }
}
