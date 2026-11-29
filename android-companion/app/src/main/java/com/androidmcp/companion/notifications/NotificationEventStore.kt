package com.androidmcp.companion.notifications

import android.service.notification.StatusBarNotification
import com.androidmcp.companion.models.NotificationEventDto
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe ring buffer of user-authorized notification events and active SBN handles.
 */
object NotificationEventStore {
    private const val MAX_EVENTS = 250
    private val seq = AtomicLong(0L)
    private val lock = Any()
    private val events = ArrayDeque<NotificationEventDto>(MAX_EVENTS)
    private val activeByKey = LinkedHashMap<String, StatusBarNotification>()
    private val _stream = MutableSharedFlow<NotificationEventDto>(extraBufferCapacity = 64)
    val stream: SharedFlow<NotificationEventDto> = _stream.asSharedFlow()

    fun currentSeq(): Long = seq.get()

    fun recordPosted(dtoWithoutSeq: NotificationEventDto, sbn: StatusBarNotification?): NotificationEventDto {
        val dto = dtoWithoutSeq.copy(seq = seq.incrementAndGet())
        synchronized(lock) {
            if (events.size >= MAX_EVENTS) {
                events.removeFirst()
            }
            events.addLast(dto)
            if (sbn != null) {
                activeByKey[dto.key] = sbn
            }
        }
        _stream.tryEmit(dto)
        return dto
    }

    fun recordRemoved(key: String, packageName: String, postedAt: String) {
        val dto = NotificationEventDto(
            seq = seq.incrementAndGet(),
            key = key,
            packageName = packageName,
            status = "removed",
            postedAt = postedAt,
        )
        synchronized(lock) {
            activeByKey.remove(key)
            if (events.size >= MAX_EVENTS) {
                events.removeFirst()
            }
            events.addLast(dto)
        }
        _stream.tryEmit(dto)
    }

    fun query(
        sinceSeq: Long = 0L,
        packageName: String? = null,
        activeOnly: Boolean = false,
        allowedPackages: Set<String> = emptySet(),
        allowNonBlockedDefault: Boolean = false,
        blockedPackages: Set<String> = emptySet(),
        limit: Int = 30,
    ): List<NotificationEventDto> = synchronized(lock) {
        events.asSequence()
            .filter { it.seq > sinceSeq }
            .filter { it.packageName !in blockedPackages }
            .filter { allowNonBlockedDefault || it.packageName in allowedPackages }
            .filter { packageName == null || it.packageName == packageName }
            .filter { !activeOnly || it.key in activeByKey }
            .take(limit.coerceAtLeast(1))
            .toList()
    }

    fun getActiveSbn(key: String): StatusBarNotification? = synchronized(lock) {
        activeByKey[key]
    }

    fun activeKeys(): Set<String> = synchronized(lock) {
        activeByKey.keys.toSet()
    }
}
