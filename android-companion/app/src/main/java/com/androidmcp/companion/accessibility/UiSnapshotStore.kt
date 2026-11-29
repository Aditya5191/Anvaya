package com.androidmcp.companion.accessibility

import android.view.accessibility.AccessibilityNodeInfo
import com.androidmcp.companion.models.BoundsRectDto
import com.androidmcp.companion.models.UiActionInfoDto
import com.androidmcp.companion.models.UiNodeDto
import com.androidmcp.companion.models.UiTreeSnapshotDto
import java.util.concurrent.atomic.AtomicInteger

data class CachedLiveNode(
    val dto: UiNodeDto,
    val nodeInfo: AccessibilityNodeInfo,
    val actionInfos: List<UiActionInfoDto>,
    val parentId: String?,
    val childIds: List<String>,
)

data class CachedSnapshot(
    val snapshot: UiTreeSnapshotDto,
    val nodesById: Map<String, CachedLiveNode>,
)

/**
 * Bounded LRU cache of captured UI snapshots + AccessibilityNodeInfo handles for Sets 2 & 3.
 */
object UiSnapshotStore {
    private const val MAX_SNAPSHOTS = 15
    private val seq = AtomicInteger(0)
    private val lock = Any()
    private val snapshots = object : LinkedHashMap<String, CachedSnapshot>(MAX_SNAPSHOTS + 1, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSnapshot>?): Boolean =
            size > MAX_SNAPSHOTS
    }

    fun nextSnapshotId(): String = "snap_${seq.incrementAndGet()}"

    fun put(cached: CachedSnapshot) {
        synchronized(lock) {
            snapshots[cached.snapshot.snapshotId] = cached
        }
    }

    fun get(snapshotId: String?): CachedSnapshot? = synchronized(lock) {
        if (snapshotId != null) snapshots[snapshotId] else snapshots.values.lastOrNull()
    }

    fun getPrevious(beforeSnapshotId: String): CachedSnapshot? = synchronized(lock) {
        val list = snapshots.values.toList()
        val idx = list.indexOfFirst { it.snapshot.snapshotId == beforeSnapshotId }
        if (idx > 0) list[idx - 1] else list.getOrNull(idx)
    }

    fun verifyNodeStillFresh(cached: CachedLiveNode): Boolean {
        val node = cached.nodeInfo
        val refreshed = runCatching { node.refresh() }.getOrDefault(false)
        if (!refreshed || !node.isVisibleToUser) return false
        val expectedClass = cached.dto.className
        val actualClass = node.className?.toString()
        if (expectedClass != null && actualClass != expectedClass) return false
        val expectedRid = cached.dto.resourceId
        val actualRid = node.viewIdResourceName
        if (expectedRid != null && actualRid != expectedRid) return false

        val rect = android.graphics.Rect()
        node.getBoundsInScreen(rect)
        val expectedBounds: BoundsRectDto = cached.dto.bounds ?: return true
        val expectedW = expectedBounds.right - expectedBounds.left
        val expectedH = expectedBounds.bottom - expectedBounds.top
        val actualW = rect.right - rect.left
        val actualH = rect.bottom - rect.top
        // Allow pure slide-animation translations as long as size and identity match
        return kotlin.math.abs(actualW - expectedW) <= 4 &&
            kotlin.math.abs(actualH - expectedH) <= 4
    }
}
