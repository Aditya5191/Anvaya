package com.androidmcp.companion.accessibility

import com.androidmcp.companion.models.ActionResultDto
import com.androidmcp.companion.models.UiEventDto
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicLong

data class RecordedActionEntry(
    val actionId: String,
    val action: String,
    val dispatched: Boolean,
    val message: String,
    val prePackage: String?,
    val preSeq: Long,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Thread-safe ring buffer of UI accessibility events and action correlation records.
 */
object UiEventStore {
    private const val MAX_EVENTS = 500
    private const val MAX_ACTIONS = 100

    private val seq = AtomicLong(0L)
    private val lock = Any()
    private val events = ArrayDeque<UiEventDto>(MAX_EVENTS)
    private val actions = LinkedHashMap<String, RecordedActionEntry>(MAX_ACTIONS)
    private val _stream = MutableSharedFlow<UiEventDto>(extraBufferCapacity = 128)
    val stream: SharedFlow<UiEventDto> = _stream.asSharedFlow()

    fun currentSeq(): Long = seq.get()

    fun append(
        eventType: String,
        rawType: Int,
        packageName: String?,
        className: String?,
        text: String?,
        contentDescription: String?,
        timestamp: String,
    ): UiEventDto {
        val dto = UiEventDto(
            seq = seq.incrementAndGet(),
            eventType = eventType,
            rawType = rawType,
            packageName = packageName,
            className = className,
            text = text,
            contentDescription = contentDescription,
            timestamp = timestamp,
        )
        synchronized(lock) {
            if (events.size >= MAX_EVENTS) {
                events.removeFirst()
            }
            events.addLast(dto)
        }
        _stream.tryEmit(dto)
        return dto
    }

    fun query(
        sinceSeq: Long = 0L,
        eventTypes: Set<String>? = null,
        packageName: String? = null,
        limit: Int = 50,
    ): List<UiEventDto> = synchronized(lock) {
        events.asSequence()
            .filter { it.seq > sinceSeq }
            .filter { eventTypes == null || it.eventType in eventTypes }
            .filter { packageName == null || it.packageName == packageName }
            .take(limit.coerceAtLeast(1))
            .toList()
    }

    fun recordAction(entry: RecordedActionEntry) {
        synchronized(lock) {
            if (actions.size >= MAX_ACTIONS) {
                val oldest = actions.keys.firstOrNull()
                if (oldest != null) actions.remove(oldest)
            }
            actions[entry.actionId] = entry
        }
    }

    fun getActionResult(actionId: String?, postPackage: String?): ActionResultDto? {
        val entry = synchronized(lock) {
            if (actionId != null) actions[actionId] else actions.values.lastOrNull()
        } ?: return null

        val observed = query(sinceSeq = entry.preSeq, limit = 50)
        val postSeq = observed.lastOrNull()?.seq ?: entry.preSeq
        return ActionResultDto(
            ok = entry.dispatched,
            actionId = entry.actionId,
            action = entry.action,
            dispatched = entry.dispatched,
            message = entry.message,
            prePackage = entry.prePackage,
            postPackage = postPackage ?: observed.lastOrNull { it.packageName != null }?.packageName ?: entry.prePackage,
            preSeq = entry.preSeq,
            postSeq = postSeq,
            uiChanged = observed.isNotEmpty() || (postPackage != null && postPackage != entry.prePackage),
            observedEvents = observed,
        )
    }
}
