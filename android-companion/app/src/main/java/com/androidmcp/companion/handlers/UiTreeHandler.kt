package com.androidmcp.companion.handlers

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.androidmcp.companion.accessibility.CachedLiveNode
import com.androidmcp.companion.accessibility.CachedSnapshot
import com.androidmcp.companion.accessibility.McpAccessibilityService
import com.androidmcp.companion.accessibility.UiSnapshotStore
import com.androidmcp.companion.models.AvailableActionsResponse
import com.androidmcp.companion.models.BoundsRectDto
import com.androidmcp.companion.models.ElementDetailsResponse
import com.androidmcp.companion.models.FindElementsRequest
import com.androidmcp.companion.models.FindElementsResponse
import com.androidmcp.companion.models.FocusedElementResponse
import com.androidmcp.companion.models.UiActionInfoDto
import com.androidmcp.companion.models.UiDiffChangeDto
import com.androidmcp.companion.models.UiDiffRequest
import com.androidmcp.companion.models.UiDiffResponse
import com.androidmcp.companion.models.UiNodeDto
import com.androidmcp.companion.models.UiTreeSnapshotDto
import com.androidmcp.companion.models.WindowInfoResponse
import com.androidmcp.companion.models.WindowMetadataDto
import com.androidmcp.companion.policy.CompanionPolicyStore
import java.time.Instant

/**
 * Implements Set 2 (UI understanding — no screenshots) using AccessibilityNodeInfo.
 */
class UiTreeHandler(
    private val policy: CompanionPolicyStore,
) {
    private val layoutWrapperClasses = setOf(
        "android.widget.FrameLayout",
        "android.widget.LinearLayout",
        "android.widget.RelativeLayout",
        "androidx.constraintlayout.widget.ConstraintLayout",
        "android.view.ViewGroup",
    )

    private fun requireService(): McpAccessibilityService =
        McpAccessibilityService.instance.get()
            ?: throw IllegalStateException(
                "Accessibility service is not enabled. Enable 'Android MCP Accessibility Bridge' on the phone."
            )

    fun captureUiTree(
        raw: Boolean = false,
        maxDepth: Int = 15,
        includeInvisible: Boolean = false,
        windowId: Int? = null,
    ): UiTreeSnapshotDto {
        val service = requireService()
        val targetWindow = if (windowId != null) {
            service.windows.firstOrNull { it.id == windowId }
        } else {
            service.windows.firstOrNull { it.isActive && it.isFocused }
                ?: service.windows.firstOrNull { it.isActive }
                ?: service.windows.firstOrNull()
        }
        val rootNode = if (windowId != null) {
            targetWindow?.root
        } else {
            service.rootInActiveWindow ?: targetWindow?.root
        }
        val fg = service.currentForeground()
        val pkgName = rootNode?.packageName?.toString() ?: fg.packageName
        val snapshotId = UiSnapshotStore.nextSnapshotId()

        if (pkgName != null && policy.isPackageBlocked(pkgName)) {
            val blockedDto = UiTreeSnapshotDto(
                snapshotId = snapshotId,
                packageName = pkgName,
                activityName = fg.activityName,
                windowId = targetWindow?.id,
                windowTitle = targetWindow?.title?.toString() ?: fg.windowTitle,
                blockedByPolicy = true,
                nodeCount = 0,
                capturedAt = Instant.now().toString(),
                root = null,
            )
            UiSnapshotStore.put(CachedSnapshot(blockedDto, emptyMap()))
            return blockedDto
        }

        if (rootNode == null) {
            val emptyDto = UiTreeSnapshotDto(
                snapshotId = snapshotId,
                packageName = pkgName,
                activityName = fg.activityName,
                windowId = targetWindow?.id,
                windowTitle = targetWindow?.title?.toString() ?: fg.windowTitle,
                blockedByPolicy = false,
                nodeCount = 0,
                capturedAt = Instant.now().toString(),
                root = null,
            )
            UiSnapshotStore.put(CachedSnapshot(emptyDto, emptyMap()))
            return emptyDto
        }

        val liveMap = LinkedHashMap<String, CachedLiveNode>()
        var elementCounter = 0

        data class BuiltTree(
            val dto: UiNodeDto,
            val nodeInfo: AccessibilityNodeInfo,
            val actionInfos: List<UiActionInfoDto>,
            val children: List<BuiltTree>,
        )

        fun buildNode(
            node: AccessibilityNodeInfo,
            path: String,
            semanticDepth: Int,
            rawDepth: Int,
            isRoot: Boolean,
        ): List<BuiltTree> {
            if (!includeInvisible && !node.isVisibleToUser) return emptyList()
            if (semanticDepth > maxDepth || rawDepth > 60) return emptyList()

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val bounds = BoundsRectDto(rect.left, rect.top, rect.right, rect.bottom)

            val isPass = node.isPassword
            val rawText = node.text?.toString()
            val safeText = if (isPass && !rawText.isNullOrEmpty()) "[REDACTED_PASSWORD]" else rawText
            val contentDesc = node.contentDescription?.toString()
            val hintText = node.hintText?.toString()
            val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                node.stateDescription?.toString()
            } else {
                null
            }
            val className = node.className?.toString()

            val hasLabel = !safeText.isNullOrBlank() ||
                !contentDesc.isNullOrBlank() ||
                !stateDesc.isNullOrBlank()
            val interactive = node.isClickable ||
                node.isLongClickable ||
                node.isEditable ||
                node.isScrollable ||
                node.isCheckable ||
                node.isFocusable
            val meaningful = raw || isRoot || interactive || hasLabel || (className !in layoutWrapperClasses)

            val nextSemanticDepth = if (meaningful) semanticDepth + 1 else semanticDepth
            val keptChildren = mutableListOf<BuiltTree>()
            if (nextSemanticDepth <= maxDepth) {
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    keptChildren.addAll(
                        buildNode(child, "$path.$i", nextSemanticDepth, rawDepth + 1, isRoot = false)
                    )
                }
            }

            if (!meaningful) {
                return keptChildren
            }

            val actionInfos = extractActions(node)
            val dto = UiNodeDto(
                elementId = "",
                className = className,
                packageName = node.packageName?.toString(),
                resourceId = node.viewIdResourceName,
                text = safeText,
                contentDescription = contentDesc,
                hintText = if (isPass) null else hintText,
                stateDescription = stateDesc,
                bounds = bounds,
                clickable = node.isClickable,
                longClickable = node.isLongClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                checkable = node.isCheckable,
                checked = node.isChecked,
                focusable = node.isFocusable,
                focused = node.isFocused,
                selected = node.isSelected,
                enabled = node.isEnabled,
                visible = node.isVisibleToUser,
                isPassword = isPass,
                actions = actionInfos.map { it.name },
                structuralPath = path,
                children = emptyList(),
            )
            return listOf(BuiltTree(dto, node, actionInfos, keptChildren))
        }

        val builtRoots = buildNode(rootNode, "0", 0, 0, isRoot = true)
        val builtRoot = builtRoots.firstOrNull()

        fun assignIds(tree: BuiltTree, parentId: String?): UiNodeDto {
            elementCounter += 1
            val id = "el_$elementCounter"
            val childDtos = tree.children.map { assignIds(it, id) }
            val assignedDto = tree.dto.copy(elementId = id, children = childDtos)
            liveMap[id] = CachedLiveNode(
                dto = assignedDto.copy(children = emptyList()),
                nodeInfo = tree.nodeInfo,
                actionInfos = tree.actionInfos,
                parentId = parentId,
                childIds = childDtos.map { it.elementId },
            )
            return assignedDto
        }

        val rootDto = builtRoot?.let { assignIds(it, null) }
        val snapDto = UiTreeSnapshotDto(
            snapshotId = snapshotId,
            packageName = pkgName,
            activityName = fg.activityName,
            windowId = targetWindow?.id,
            windowTitle = targetWindow?.title?.toString() ?: fg.windowTitle,
            blockedByPolicy = false,
            nodeCount = elementCounter,
            capturedAt = Instant.now().toString(),
            root = rootDto,
        )
        UiSnapshotStore.put(CachedSnapshot(snapDto, liveMap))
        return snapDto
    }

    fun findElements(req: FindElementsRequest): FindElementsResponse {
        val cached = if (req.snapshotId != null) {
            UiSnapshotStore.get(req.snapshotId)
                ?: throw IllegalArgumentException("Snapshot '${req.snapshotId}' not found or expired.")
        } else {
            val snap = captureUiTree()
            UiSnapshotStore.get(snap.snapshotId)!!
        }

        fun matches(actual: String?, expected: String?): Boolean {
            if (expected == null) return true
            if (actual == null) return false
            return if (req.exact) actual == expected else actual.contains(expected, ignoreCase = true)
        }

        val matched = cached.nodesById.values.asSequence()
            .map { it.dto }
            .filter { n ->
                matches(n.text, req.text) &&
                    matches(n.contentDescription, req.contentDescription) &&
                    matches(n.resourceId, req.resourceId) &&
                    matches(n.className, req.className) &&
                    (req.clickable == null || n.clickable == req.clickable) &&
                    (req.editable == null || n.editable == req.editable) &&
                    (req.scrollable == null || n.scrollable == req.scrollable) &&
                    (req.enabled == null || n.enabled == req.enabled) &&
                    (req.checked == null || n.checked == req.checked)
            }
            .take(req.limit.coerceAtLeast(1))
            .toList()

        return FindElementsResponse(
            snapshotId = cached.snapshot.snapshotId,
            elements = matched,
        )
    }

    fun getElementDetails(elementId: String, snapshotId: String?): ElementDetailsResponse {
        val cached = UiSnapshotStore.get(snapshotId)
            ?: throw IllegalArgumentException("Snapshot not found. Call get_ui_tree first.")
        val target = cached.nodesById[elementId]
            ?: throw IllegalArgumentException("Element '$elementId' not found in snapshot '${cached.snapshot.snapshotId}'.")

        val parentDto = target.parentId?.let { cached.nodesById[it]?.dto }
        val childDtos = target.childIds.mapNotNull { cached.nodesById[it]?.dto }

        return ElementDetailsResponse(
            snapshotId = cached.snapshot.snapshotId,
            element = target.dto,
            parent = parentDto,
            children = childDtos,
            availableActions = target.actionInfos,
        )
    }

    fun getAvailableActions(elementId: String, snapshotId: String?): AvailableActionsResponse {
        val cached = UiSnapshotStore.get(snapshotId)
            ?: throw IllegalArgumentException("Snapshot not found. Call get_ui_tree first.")
        val target = cached.nodesById[elementId]
            ?: throw IllegalArgumentException("Element '$elementId' not found in snapshot '${cached.snapshot.snapshotId}'.")
        return AvailableActionsResponse(
            snapshotId = cached.snapshot.snapshotId,
            elementId = elementId,
            actions = target.actionInfos,
        )
    }

    fun getFocusedElement(): FocusedElementResponse {
        val service = requireService()
        val snap = captureUiTree()
        val cached = UiSnapshotStore.get(snap.snapshotId)!!

        val inputFocus = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val a11yFocus = service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)

        val focusType = when {
            inputFocus != null -> "input"
            a11yFocus != null -> "accessibility"
            else -> "none"
        }
        val focusNode = inputFocus ?: a11yFocus

        val matched = if (focusNode != null) {
            val rect = Rect()
            focusNode.getBoundsInScreen(rect)
            val focusBounds = BoundsRectDto(rect.left, rect.top, rect.right, rect.bottom)
            cached.nodesById.values.firstOrNull {
                it.nodeInfo == focusNode || (
                    it.dto.bounds == focusBounds &&
                        it.dto.className == focusNode.className?.toString()
                    )
            }?.dto ?: cached.nodesById.values.firstOrNull { it.dto.focused }?.dto
        } else {
            cached.nodesById.values.firstOrNull { it.dto.focused }?.dto
        }

        return FocusedElementResponse(
            snapshotId = snap.snapshotId,
            focusedElement = matched,
            focusType = if (matched != null && focusType == "none") "input" else focusType,
        )
    }

    fun getWindowInfo(includeAll: Boolean): WindowInfoResponse {
        val service = requireService()
        val windows = service.windows.map { win ->
            val rect = Rect()
            win.getBoundsInScreen(rect)
            WindowMetadataDto(
                windowId = win.id,
                title = win.title?.toString(),
                packageName = win.root?.packageName?.toString(),
                windowType = windowTypeName(win.type),
                layer = win.layer,
                active = win.isActive,
                focused = win.isFocused,
                bounds = BoundsRectDto(rect.left, rect.top, rect.right, rect.bottom),
            )
        }
        val active = windows.firstOrNull { it.active } ?: windows.firstOrNull()
        return WindowInfoResponse(
            activeWindow = active,
            windows = if (includeAll) windows else listOfNotNull(active),
        )
    }

    fun getUiDiff(req: UiDiffRequest): UiDiffResponse {
        val toCached = if (req.toSnapshotId != null) {
            UiSnapshotStore.get(req.toSnapshotId)
                ?: throw IllegalArgumentException("Target snapshot '${req.toSnapshotId}' not found.")
        } else {
            val fresh = captureUiTree()
            UiSnapshotStore.get(fresh.snapshotId)!!
        }

        val fromCached = if (req.fromSnapshotId != null) {
            UiSnapshotStore.get(req.fromSnapshotId)
                ?: throw IllegalArgumentException("Source snapshot '${req.fromSnapshotId}' not found.")
        } else {
            UiSnapshotStore.getPrevious(toCached.snapshot.snapshotId) ?: toCached
        }

        fun keyOf(n: UiNodeDto): String =
            "${n.packageName ?: ""}|${n.structuralPath}|${n.resourceId ?: ""}|${n.className ?: ""}"

        val fromByKey = fromCached.nodesById.values.associate { keyOf(it.dto) to it.dto }
        val toByKey = toCached.nodesById.values.associate { keyOf(it.dto) to it.dto }

        val added = toByKey.filterKeys { it !in fromByKey }.values.toList()
        val removed = fromByKey.filterKeys { it !in toByKey }.values.toList()
        val modified = mutableListOf<UiDiffChangeDto>()

        for ((key, after) in toByKey) {
            val before = fromByKey[key] ?: continue
            val bMap = LinkedHashMap<String, String>()
            val aMap = LinkedHashMap<String, String>()
            if (before.text != after.text) {
                bMap["text"] = before.text.orEmpty()
                aMap["text"] = after.text.orEmpty()
            }
            if (before.contentDescription != after.contentDescription) {
                bMap["content_description"] = before.contentDescription.orEmpty()
                aMap["content_description"] = after.contentDescription.orEmpty()
            }
            if (before.checked != after.checked) {
                bMap["checked"] = before.checked.toString()
                aMap["checked"] = after.checked.toString()
            }
            if (before.enabled != after.enabled) {
                bMap["enabled"] = before.enabled.toString()
                aMap["enabled"] = after.enabled.toString()
            }
            if (before.focused != after.focused) {
                bMap["focused"] = before.focused.toString()
                aMap["focused"] = after.focused.toString()
            }
            if (bMap.isNotEmpty()) {
                modified.add(
                    UiDiffChangeDto(
                        key = key,
                        elementId = after.elementId,
                        className = after.className,
                        resourceId = after.resourceId,
                        before = bMap,
                        after = aMap,
                    )
                )
            }
        }

        val windowChanged = fromCached.snapshot.packageName != toCached.snapshot.packageName
        val summary = buildString {
            append(
                if (windowChanged) {
                    "package changed ${fromCached.snapshot.packageName} -> ${toCached.snapshot.packageName}; "
                } else {
                    "package unchanged; "
                }
            )
            append("+${added.size} added, -${removed.size} removed, ~${modified.size} modified")
        }

        return UiDiffResponse(
            fromSnapshotId = fromCached.snapshot.snapshotId,
            toSnapshotId = toCached.snapshot.snapshotId,
            windowChanged = windowChanged,
            fromPackage = fromCached.snapshot.packageName,
            toPackage = toCached.snapshot.packageName,
            added = added,
            removed = removed,
            modified = modified,
            summary = summary,
        )
    }

    private fun extractActions(node: AccessibilityNodeInfo): List<UiActionInfoDto> =
        node.actionList.map { action ->
            val (name, args) = when (action.id) {
                AccessibilityNodeInfo.ACTION_CLICK -> "click" to emptyList()
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> "long_click" to emptyList()
                AccessibilityNodeInfo.ACTION_FOCUS -> "focus" to emptyList()
                AccessibilityNodeInfo.ACTION_CLEAR_FOCUS -> "clear_focus" to emptyList()
                AccessibilityNodeInfo.ACTION_SELECT -> "select" to emptyList()
                AccessibilityNodeInfo.ACTION_CLEAR_SELECTION -> "clear_selection" to emptyList()
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> "scroll_forward" to emptyList()
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> "scroll_backward" to emptyList()
                AccessibilityNodeInfo.ACTION_COPY -> "copy" to emptyList()
                AccessibilityNodeInfo.ACTION_PASTE -> "paste" to emptyList()
                AccessibilityNodeInfo.ACTION_CUT -> "cut" to emptyList()
                AccessibilityNodeInfo.ACTION_EXPAND -> "expand" to emptyList()
                AccessibilityNodeInfo.ACTION_COLLAPSE -> "collapse" to emptyList()
                AccessibilityNodeInfo.ACTION_DISMISS -> "dismiss" to emptyList()
                AccessibilityNodeInfo.ACTION_SET_TEXT ->
                    "set_text" to listOf("ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE")
                AccessibilityNodeInfo.ACTION_SET_SELECTION ->
                    "set_selection" to listOf("SELECTION_START", "SELECTION_END")
                else -> "action_${action.id}" to emptyList()
            }
            UiActionInfoDto(
                id = action.id,
                name = name,
                label = action.label?.toString(),
                arguments = args,
            )
        }

    private fun windowTypeName(type: Int): String = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "application"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "input_method"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "accessibility_overlay"
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "split_screen_divider"
        else -> "other"
    }
}
