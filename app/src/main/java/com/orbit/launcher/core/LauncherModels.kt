package com.orbit.launcher.core

import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Unique identifier for an app launch target across personal, work, and private profiles.
 */
@Serializable
data class AppKey(
    val packageName: String,
    val className: String,
    val userSerial: Long = 0L
) {
    val storageKey: String get() = "$packageName/$className@$userSerial"

    companion object {
        fun parse(raw: String): AppKey? {
            val at = raw.lastIndexOf('@')
            val userSerial = if (at > 0) raw.substring(at + 1).toLongOrNull() ?: 0L else 0L
            val comp = if (at > 0) raw.substring(0, at) else raw
            val slash = comp.indexOf('/')
            if (slash <= 0 || slash >= comp.length - 1) return null
            return AppKey(comp.substring(0, slash), comp.substring(slash + 1), userSerial)
        }
    }
}

@Serializable
sealed interface WorkspaceItem {
    val id: String
    val slot: Int

    fun withSlot(newSlot: Int): WorkspaceItem

    @Serializable
    @SerialName("app")
    data class App(
        override val id: String,
        val key: AppKey,
        override val slot: Int = -1
    ) : WorkspaceItem {
        override fun withSlot(newSlot: Int): WorkspaceItem = copy(slot = newSlot)
    }

    @Serializable
    @SerialName("folder")
    data class Folder(
        override val id: String,
        val title: String,
        val apps: List<AppKey>,
        override val slot: Int = -1,
        val isCoverFolder: Boolean = false
    ) : WorkspaceItem {
        override fun withSlot(newSlot: Int): WorkspaceItem = copy(slot = newSlot)
    }
}

@Serializable
enum class WidgetPlacement {
    TOP,
    AFTER_ROW_1,
    AFTER_ROW_2,
    BOTTOM
}

@Serializable
data class HomeWidgetItem(
    val id: String,
    val widgetIds: List<Int> = emptyList(),
    val activeIndex: Int = 0,
    val col: Int = 0,
    val row: Int = 0,
    val colSpan: Int = 4,
    val rowSpan: Int = 2
) {
    fun occupiedSlots(cols: Int, rows: Int): Set<Int> {
        if (cols <= 0 || rows <= 0 || colSpan <= 0 || rowSpan <= 0) return emptySet()
        val out = HashSet<Int>(colSpan * rowSpan)
        val startC = col.coerceIn(0, cols)
        val endC = (col + colSpan).coerceIn(startC, cols)
        val startR = row.coerceIn(0, rows)
        val endR = (row + rowSpan).coerceIn(startR, rows)
        for (r in startR until endR) {
            for (c in startC until endC) {
                out += r * cols + c
            }
        }
        return out
    }
}

@Serializable
data class WidgetStackConfig(
    val widgetIds: List<Int> = emptyList(),
    val activeIndex: Int = 0,
    val heightDp: Int = 188,
    val dismissedEmpty: Boolean = false,
    val placement: WidgetPlacement = WidgetPlacement.TOP
)

@Serializable
data class PopupWidgetBinding(
    val appStorageKey: String,
    val appWidgetId: Int,
    val providerComponent: String,
    val heightDp: Int = 220
)

@Serializable
data class QuickNote(
    val id: String,
    val text: String,
    val isTask: Boolean,
    val done: Boolean = false,
    val createdAtMs: Long
)

@Serializable
data class HomePage(
    val id: String,
    val items: List<WorkspaceItem> = emptyList(),
    val widgetStack: WidgetStackConfig = WidgetStackConfig(),
    val widgets: List<HomeWidgetItem> = emptyList()
) {
    fun moveItem(fromIndex: Int, toIndex: Int): HomePage {
        if (fromIndex == toIndex || fromIndex !in items.indices || toIndex !in items.indices) return this
        val next = items.toMutableList()
        val moved = next.removeAt(fromIndex)
        next.add(toIndex, moved)
        return copy(items = next)
    }

    fun groupItems(
        sourceIndex: Int,
        targetIndex: Int,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): HomePage {
        if (sourceIndex == targetIndex || sourceIndex !in items.indices || targetIndex !in items.indices) return this
        val src = items[sourceIndex]
        val dst = items[targetIndex]
        val merged: WorkspaceItem.Folder = when {
            dst is WorkspaceItem.App && src is WorkspaceItem.App -> {
                if (dst.key == src.key) return this
                WorkspaceItem.Folder(
                    id = newFolderId,
                    title = defaultTitle,
                    apps = listOf(dst.key, src.key),
                    slot = dst.slot
                )
            }
            dst is WorkspaceItem.Folder && src is WorkspaceItem.App -> {
                dst.copy(apps = (dst.apps + src.key).distinct())
            }
            dst is WorkspaceItem.App && src is WorkspaceItem.Folder -> {
                src.copy(apps = (src.apps + dst.key).distinct(), slot = dst.slot)
            }
            dst is WorkspaceItem.Folder && src is WorkspaceItem.Folder -> {
                dst.copy(apps = (dst.apps + src.apps).distinct())
            }
            else -> return this
        }
        val next = items.toMutableList()
        next[targetIndex] = merged
        next.removeAt(sourceIndex)
        return copy(items = next)
    }

    fun addApps(keys: List<AppKey>, idProvider: (AppKey) -> String): HomePage {
        if (keys.isEmpty()) return this
        val existing = items.filterIsInstance<WorkspaceItem.App>().mapTo(HashSet()) { it.key }
        val next = items.toMutableList()
        var added = false
        for (key in keys.distinct()) {
            if (key !in existing) {
                next += WorkspaceItem.App(id = idProvider(key), key = key)
                existing += key
                added = true
            }
        }
        return if (added) copy(items = next) else this
    }

    fun moveItemById(fromId: String, toId: String): HomePage {
        val fromIdx = items.indexOfFirst { it.id == fromId }
        val toIdx = items.indexOfFirst { it.id == toId }
        return moveItem(fromIdx, toIdx)
    }

    fun groupItemsById(
        sourceId: String,
        targetId: String,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): HomePage {
        val srcIdx = items.indexOfFirst { it.id == sourceId }
        val dstIdx = items.indexOfFirst { it.id == targetId }
        return groupItems(srcIdx, dstIdx, newFolderId, defaultTitle)
    }

    fun addAppsToFolder(folderId: String, keys: List<AppKey>): HomePage {
        if (keys.isEmpty()) return this
        val keySet = keys.toSet()
        var changed = false
        val updated = ArrayList<WorkspaceItem>(items.size)
        for (item in items) {
            when (item) {
                is WorkspaceItem.Folder -> {
                    if (item.id == folderId) {
                        val merged = (item.apps + keys).distinct()
                        if (merged != item.apps) changed = true
                        updated += item.copy(apps = merged)
                    } else {
                        updated += item
                    }
                }
                is WorkspaceItem.App -> {
                    // If pinning/moving an existing Home app into a folder, avoid duplicating it on Home
                    if (item.key in keySet && items.any { it is WorkspaceItem.Folder && it.id == folderId }) {
                        changed = true
                    } else {
                        updated += item
                    }
                }
            }
        }
        return if (changed) copy(items = updated) else this
    }

    private fun nearestFreeUnblockedSlot(
        preferred: Int,
        occupied: Set<Int>,
        capacity: Int,
        blockedSlots: Set<Int>
    ): Int? {
        if (capacity <= 0) return null
        val start = preferred.coerceIn(0, capacity - 1)
        if (start !in blockedSlots && start !in occupied) return start
        for (offset in 1 until capacity) {
            val f = start + offset
            if (f < capacity && f !in blockedSlots && f !in occupied) return f
            val b = start - offset
            if (b >= 0 && b !in blockedSlots && b !in occupied) return b
        }
        return null
    }

    fun removeAppFromFolder(
        folderId: String,
        key: AppKey,
        moveToHome: Boolean = false,
        newItemId: String = "",
        capacity: Int = 0,
        blockedSlots: Set<Int> = emptySet()
    ): HomePage {
        val next = ArrayList<WorkspaceItem>(items.size + 2)
        val existingStandaloneKeys = items.filterIsInstance<WorkspaceItem.App>().mapTo(HashSet()) { it.key }
        var removedApp = false
        var folderSlot = -1
        for (item in items) {
            if (item is WorkspaceItem.Folder && item.id == folderId) {
                folderSlot = item.slot
                val remaining = item.apps.filterNot { it == key }
                if (remaining.size != item.apps.size) removedApp = true
                when {
                    remaining.size >= 2 -> next += item.copy(apps = remaining)
                    remaining.size == 1 -> {
                        // Never leave a 1-app folder behind: dissolve the sole survivor in-place.
                        val sole = remaining.first()
                        if (sole !in existingStandaloneKeys) {
                            val soleId = if (!moveToHome && newItemId.isNotBlank()) {
                                newItemId
                            } else {
                                "home_${sole.packageName}"
                            }
                            val resolvedId = if (next.none { it.id == soleId } && items.none { it.id == soleId }) {
                                soleId
                            } else {
                                "${item.id}_app"
                            }
                            next += WorkspaceItem.App(id = resolvedId, key = sole, slot = item.slot)
                            existingStandaloneKeys += sole
                        }
                    }
                }
            } else {
                next += item
            }
        }
        if (removedApp && moveToHome && next.none { it is WorkspaceItem.App && it.key == key }) {
            val id = newItemId.ifBlank { "home_${key.packageName}" }
            val assignedSlot = if (capacity > 0) {
                val occupied = HomePage(id, next).resolveSlots(capacity, blockedSlots).keys
                nearestFreeUnblockedSlot(folderSlot.coerceAtLeast(0), occupied, capacity, blockedSlots) ?: -1
            } else -1
            next += WorkspaceItem.App(id = id, key = key, slot = assignedSlot)
        }
        return if (removedApp) copy(items = next) else this
    }

    /**
     * Dissolves a folder in-place at its current grid position into individual standalone app tiles,
     * placing subsequent unwrapped apps in the nearest free unblocked slots adjacent to the folder.
     */
    fun ungroupFolder(
        folderId: String,
        capacity: Int = 0,
        blockedSlots: Set<Int> = emptySet()
    ): HomePage {
        val folderIdx = items.indexOfFirst { it is WorkspaceItem.Folder && it.id == folderId }
        if (folderIdx < 0) return this
        val folder = items[folderIdx] as WorkspaceItem.Folder
        val existingApps = items.filterIsInstance<WorkspaceItem.App>().mapTo(HashSet()) { it.key }
        val usedIds = items.mapTo(HashSet()) { it.id }

        val occupied = if (capacity > 0) {
            val withoutFolder = copy(items = items.filterNot { it.id == folderId })
            withoutFolder.resolveSlots(capacity, blockedSlots).keys.toMutableSet()
        } else {
            mutableSetOf()
        }

        val unwrapped = ArrayList<WorkspaceItem>(folder.apps.size)
        val anchor = folder.slot.coerceAtLeast(0)
        folder.apps.forEachIndexed { idx, appKey ->
            if (appKey !in existingApps) {
                val baseId = "home_${appKey.packageName}"
                val itemId = if (baseId !in usedIds) baseId else "${folder.id}_unwrapped_$idx"
                usedIds += itemId
                existingApps += appKey
                val assignedSlot = if (capacity > 0) {
                    val slot = if (unwrapped.isEmpty() && folder.slot in 0 until capacity &&
                        folder.slot !in blockedSlots && folder.slot !in occupied
                    ) {
                        folder.slot
                    } else {
                        nearestFreeUnblockedSlot(anchor, occupied, capacity, blockedSlots) ?: -1
                    }
                    if (slot >= 0) occupied += slot
                    slot
                } else {
                    if (unwrapped.isEmpty()) folder.slot else -1
                }
                unwrapped += WorkspaceItem.App(id = itemId, key = appKey, slot = assignedSlot)
            }
        }
        val next = ArrayList<WorkspaceItem>(items.size + unwrapped.size)
        items.forEachIndexed { idx, item ->
            if (idx == folderIdx) {
                next.addAll(unwrapped)
            } else {
                next += item
            }
        }
        return copy(items = next)
    }

    /**
     * Maps page items onto concrete cell slots `0 until capacity`, skipping any [blockedSlots]
     * occupied by widgets. Items with valid non-blocked slots stay 100% locked in place.
     */
    fun resolveSlots(capacity: Int, blockedSlots: Set<Int> = emptySet()): Map<Int, WorkspaceItem> {
        if (capacity <= 0 || items.isEmpty()) return emptyMap()
        val assigned = LinkedHashMap<Int, WorkspaceItem>()
        val deferred = ArrayList<WorkspaceItem>()

        for (item in items) {
            val s = item.slot
            if (s in 0 until capacity && s !in blockedSlots && !assigned.containsKey(s)) {
                assigned[s] = item
            } else {
                deferred += item
            }
        }
        var cursor = 0
        for (item in deferred) {
            while (cursor < capacity && (cursor in blockedSlots || assigned.containsKey(cursor))) {
                cursor++
            }
            if (cursor >= capacity) break
            assigned[cursor] = item.withSlot(cursor)
            cursor++
        }
        return assigned.entries
            .sortedBy { it.key }
            .associate { it.key to it.value }
    }

    /**
     * Places an item already on this page directly into [targetSlot].
     * Dropping on an empty cell leaves all other items untouched; dropping on an occupied cell
     * shifts neighboring items cleanly along the nearest free unblocked gap.
     */
    fun placeItemAtSlot(
        itemId: String,
        targetSlot: Int,
        capacity: Int,
        blockedSlots: Set<Int> = emptySet()
    ): HomePage {
        if (capacity <= 0) return this
        val currentSlots = resolveSlots(capacity, blockedSlots).toMutableMap()
        val fittedIds = currentSlots.values.mapTo(HashSet()) { it.id }
        val overflow = items.filterNot { it.id in fittedIds }.map { it.withSlot(-1) }.toMutableList()

        val oldEntry = currentSlots.entries.firstOrNull { it.value.id == itemId }
        val movingItem: WorkspaceItem
        val oldSlot: Int
        if (oldEntry != null) {
            oldSlot = oldEntry.key
            movingItem = oldEntry.value
            currentSlots.remove(oldSlot)
        } else {
            val ovIdx = overflow.indexOfFirst { it.id == itemId }
            if (ovIdx < 0) return this
            oldSlot = -1
            movingItem = overflow.removeAt(ovIdx)
        }

        val dst = nearestUnblockedSlot(targetSlot.coerceIn(0, capacity - 1), capacity, blockedSlots)
            ?: return this
        insertIntoSlotMap(currentSlots, overflow, movingItem, dst, oldSlot, capacity, blockedSlots)
        val merged = currentSlots.entries
            .sortedBy { it.key }
            .map { (slotIdx, it) -> it.withSlot(slotIdx) } + overflow
        return copy(items = merged)
    }

    /**
     * Inserts a new item arriving from another screen directly at [targetSlot].
     */
    fun insertItemAtSlot(
        item: WorkspaceItem,
        targetSlot: Int,
        capacity: Int,
        blockedSlots: Set<Int> = emptySet()
    ): HomePage {
        if (capacity <= 0) return copy(items = items + item.withSlot(-1))
        val currentSlots = resolveSlots(capacity, blockedSlots).toMutableMap()
        val fittedIds = currentSlots.values.mapTo(HashSet()) { it.id }
        val overflow = items.filterNot { it.id in fittedIds }.map { it.withSlot(-1) }.toMutableList()

        val existingEntry = currentSlots.entries.firstOrNull { it.value.id == item.id }
        val oldSlot = existingEntry?.key ?: -1
        if (existingEntry != null) {
            currentSlots.remove(existingEntry.key)
        } else {
            overflow.removeAll { it.id == item.id }
        }

        val dst = nearestUnblockedSlot(targetSlot.coerceIn(0, capacity - 1), capacity, blockedSlots)
            ?: return copy(items = items + item.withSlot(-1))
        insertIntoSlotMap(currentSlots, overflow, item, dst, oldSlot, capacity, blockedSlots)
        val merged = currentSlots.entries
            .sortedBy { it.key }
            .map { (slotIdx, it) -> it.withSlot(slotIdx) } + overflow
        return copy(items = merged)
    }

    private fun nearestUnblockedSlot(preferred: Int, capacity: Int, blockedSlots: Set<Int>): Int? {
        if (preferred !in blockedSlots) return preferred
        for (offset in 1 until capacity) {
            val f = preferred + offset
            if (f < capacity && f !in blockedSlots) return f
            val b = preferred - offset
            if (b >= 0 && b !in blockedSlots) return b
        }
        return null
    }

    private fun insertIntoSlotMap(
        slots: MutableMap<Int, WorkspaceItem>,
        overflow: MutableList<WorkspaceItem>,
        item: WorkspaceItem,
        dst: Int,
        oldSlot: Int,
        capacity: Int,
        blockedSlots: Set<Int>
    ) {
        if (!slots.containsKey(dst)) {
            slots[dst] = item.withSlot(dst)
            return
        }

        val freeBackward = (dst - 1 downTo 0).filter { it !in blockedSlots }
        val freeForward = (dst + 1 until capacity).filter { it !in blockedSlots }
        val backwardGapIdx = freeBackward.indexOfFirst { !slots.containsKey(it) }
        val forwardGapIdx = freeForward.indexOfFirst { !slots.containsKey(it) }

        val shiftBackward = when {
            oldSlot in 0 until dst && backwardGapIdx >= 0 -> true
            oldSlot > dst && forwardGapIdx >= 0 -> false
            forwardGapIdx >= 0 -> false
            backwardGapIdx >= 0 -> true
            else -> null
        }

        when (shiftBackward) {
            true -> {
                val chain = freeBackward.subList(0, backwardGapIdx + 1).reversed() + dst
                for (i in 0 until chain.lastIndex) {
                    val toSlot = chain[i]
                    val fromSlot = chain[i + 1]
                    val shifted = slots.remove(fromSlot)
                    if (shifted != null) slots[toSlot] = shifted.withSlot(toSlot)
                }
                slots[dst] = item.withSlot(dst)
            }
            false -> {
                val chain = freeForward.subList(0, forwardGapIdx + 1).reversed() + dst
                for (i in 0 until chain.lastIndex) {
                    val toSlot = chain[i]
                    val fromSlot = chain[i + 1]
                    val shifted = slots.remove(fromSlot)
                    if (shifted != null) slots[toSlot] = shifted.withSlot(toSlot)
                }
                slots[dst] = item.withSlot(dst)
            }
            null -> {
                val unblockedAll = (0 until capacity).filter { it !in blockedSlots }
                val tailSlot = unblockedAll.lastOrNull()
                if (tailSlot != null) {
                    val bumped = slots.remove(tailSlot)
                    if (bumped != null) overflow.add(0, bumped.withSlot(-1))
                }
                val afterDst = freeForward.reversed() + dst
                for (i in 0 until afterDst.lastIndex) {
                    val toSlot = afterDst[i]
                    val fromSlot = afterDst[i + 1]
                    val shifted = slots.remove(fromSlot)
                    if (shifted != null) slots[toSlot] = shifted.withSlot(toSlot)
                }
                slots[dst] = item.withSlot(dst)
            }
        }
    }

    fun gridRows(isPrimaryPage: Boolean, gridRows: Int): Int {
        val baseRows = gridRows.coerceIn(2, 5)
        return if (isPrimaryPage) {
            baseRows.coerceIn(3, 5)
        } else {
            (baseRows + 2).coerceIn(5, 6)
        }
    }

    fun effectiveWidgets(cols: Int, rows: Int): List<HomeWidgetItem> {
        if (widgets.isNotEmpty()) {
            return widgets.map { w ->
                val cs = w.colSpan.coerceIn(1, cols)
                val rs = w.rowSpan.coerceIn(1, rows)
                val c = w.col.coerceIn(0, (cols - cs).coerceAtLeast(0))
                val r = w.row.coerceIn(0, (rows - rs).coerceAtLeast(0))
                w.copy(col = c, row = r, colSpan = cs, rowSpan = rs)
            }
        }
        if (widgetStack.widgetIds.isEmpty()) return emptyList()
        val spanH = ((widgetStack.heightDp + 30) / 95f).roundToInt().coerceIn(1, (rows - 1).coerceAtLeast(1))
        val legacyRow = when (widgetStack.placement) {
            WidgetPlacement.TOP -> 0
            WidgetPlacement.AFTER_ROW_1 -> 1.coerceAtMost((rows - spanH).coerceAtLeast(0))
            WidgetPlacement.AFTER_ROW_2 -> 2.coerceAtMost((rows - spanH).coerceAtLeast(0))
            WidgetPlacement.BOTTOM -> (rows - spanH).coerceAtLeast(0)
        }
        return listOf(
            HomeWidgetItem(
                id = "legacy_widget_${id}",
                widgetIds = widgetStack.widgetIds,
                activeIndex = widgetStack.activeIndex.coerceIn(0, widgetStack.widgetIds.lastIndex),
                col = 0,
                row = legacyRow,
                colSpan = cols,
                rowSpan = spanH
            )
        )
    }

    fun allBlockedWidgetSlots(cols: Int, rows: Int, excludeWidgetId: String? = null): Set<Int> {
        val list = effectiveWidgets(cols, rows)
        if (list.isEmpty()) return emptySet()
        val out = HashSet<Int>(list.size * 6)
        for (w in list) {
            if (w.id != excludeWidgetId) {
                out += w.occupiedSlots(cols, rows)
            }
        }
        return out
    }

    fun findBestWidgetPlacement(
        colSpan: Int,
        rowSpan: Int,
        cols: Int,
        rows: Int,
        excludeWidgetId: String? = null
    ): Pair<Int, Int> {
        val cs = colSpan.coerceIn(1, cols)
        val rs = rowSpan.coerceIn(1, rows)
        val otherWidgets = allBlockedWidgetSlots(cols, rows, excludeWidgetId)
        val appOccupied = resolveSlots(cols * rows, otherWidgets).keys

        var bestCol = 0
        var bestRow = 0
        var bestScore = Int.MAX_VALUE
        for (r in 0..(rows - rs).coerceAtLeast(0)) {
            for (c in 0..(cols - cs).coerceAtLeast(0)) {
                val cand = HomeWidgetItem("_cand", col = c, row = r, colSpan = cs, rowSpan = rs)
                    .occupiedSlots(cols, rows)
                if (cand.any { it in otherWidgets }) continue
                val appCollisions = cand.count { it in appOccupied }
                val score = appCollisions * 100 + r * 4 + c
                if (score < bestScore) {
                    bestScore = score
                    bestCol = c
                    bestRow = r
                }
            }
        }
        return bestCol to bestRow
    }

    fun placeOrUpdateWidget(widget: HomeWidgetItem, cols: Int, rows: Int): HomePage {
        val cs = widget.colSpan.coerceIn(1, cols)
        val rs = widget.rowSpan.coerceIn(1, rows)
        val c = widget.col.coerceIn(0, (cols - cs).coerceAtLeast(0))
        val r = widget.row.coerceIn(0, (rows - rs).coerceAtLeast(0))
        val clamped = widget.copy(col = c, row = r, colSpan = cs, rowSpan = rs)

        val current = effectiveWidgets(cols, rows).toMutableList()
        val idx = current.indexOfFirst { it.id == clamped.id }
        if (idx >= 0) current[idx] = clamped else current += clamped

        val nextBlocked = HashSet<Int>()
        current.forEach { nextBlocked += it.occupiedSlots(cols, rows) }

        val cap = cols * rows
        val resolved = resolveSlots(cap, nextBlocked)
        val keptIds = resolved.values.mapTo(HashSet()) { it.id }
        val overflow = items.filterNot { it.id in keptIds }.map { it.withSlot(-1) }
        val updatedItems = resolved.entries
            .sortedBy { it.key }
            .map { (s, item) -> item.withSlot(s) } + overflow

        return copy(
            items = updatedItems,
            widgets = current,
            widgetStack = widgetStack.copy(widgetIds = emptyList(), activeIndex = 0, dismissedEmpty = true)
        )
    }

    fun addWidgetToExistingItem(
        widgetItemId: String,
        newAppWidgetId: Int,
        cols: Int,
        rows: Int
    ): HomePage {
        val current = effectiveWidgets(cols, rows).map { w ->
            if (w.id == widgetItemId) {
                val nextIds = w.widgetIds + newAppWidgetId
                w.copy(widgetIds = nextIds, activeIndex = nextIds.lastIndex)
            } else w
        }
        return copy(
            widgets = current,
            widgetStack = widgetStack.copy(widgetIds = emptyList(), activeIndex = 0, dismissedEmpty = true)
        )
    }

    fun cycleWidgetInItem(widgetItemId: String, nextIndex: Int, cols: Int, rows: Int): HomePage {
        val current = effectiveWidgets(cols, rows).map { w ->
            if (w.id == widgetItemId && w.widgetIds.isNotEmpty()) {
                w.copy(activeIndex = nextIndex.coerceIn(0, w.widgetIds.lastIndex))
            } else w
        }
        return copy(
            widgets = current,
            widgetStack = widgetStack.copy(widgetIds = emptyList(), activeIndex = 0, dismissedEmpty = true)
        )
    }

    fun removeWidgetFromItem(
        widgetItemId: String,
        removeIndex: Int,
        cols: Int,
        rows: Int
    ): Pair<HomePage, Int?> {
        val current = effectiveWidgets(cols, rows).toMutableList()
        val idx = current.indexOfFirst { it.id == widgetItemId }
        if (idx < 0) return this to null
        val target = current[idx]
        if (target.widgetIds.isEmpty()) {
            current.removeAt(idx)
            return copy(widgets = current) to null
        }
        val safeIdx = removeIndex.coerceIn(0, target.widgetIds.lastIndex)
        val removedId = target.widgetIds[safeIdx]
        val remaining = target.widgetIds.toMutableList().apply { removeAt(safeIdx) }
        if (remaining.isEmpty()) {
            current.removeAt(idx)
        } else {
            current[idx] = target.copy(
                widgetIds = remaining,
                activeIndex = safeIdx.coerceAtMost(remaining.lastIndex)
            )
        }
        return copy(
            widgets = current,
            widgetStack = widgetStack.copy(widgetIds = emptyList(), activeIndex = 0, dismissedEmpty = true)
        ) to removedId
    }

    fun itemCapacity(isPrimaryPage: Boolean, gridColumns: Int, gridRows: Int): Int {
        val cols = gridColumns.coerceIn(3, 6)
        val rows = gridRows(isPrimaryPage, gridRows)
        val total = cols * rows
        val blocked = allBlockedWidgetSlots(cols, rows).size
        return (total - blocked).coerceAtLeast(1)
    }
}

@Serializable
data class OrbitLayout(
    val dock: List<WorkspaceItem> = emptyList(),
    val homeItems: List<WorkspaceItem> = emptyList(),
    val secondaryItems: List<WorkspaceItem> = emptyList(),
    val widgetStack: WidgetStackConfig = WidgetStackConfig(),
    val pages: List<HomePage> = emptyList(),
    val popupWidgets: Map<String, PopupWidgetBinding> = emptyMap(),
    val iconSwipeDownShortcuts: Map<String, String> = emptyMap(),
    val feedWidgetId: Int = 0
) {
    fun effectivePages(): List<HomePage> =
        if (pages.isNotEmpty()) pages else listOf(HomePage("page_0", homeItems, widgetStack))

    fun withPages(newPages: List<HomePage>): OrbitLayout {
        val safe = if (newPages.isEmpty()) listOf(HomePage("page_0")) else newPages.take(MAX_HOME_PAGES)
        return copy(
            pages = safe,
            homeItems = safe.first().items,
            widgetStack = safe.first().widgetStack
        )
    }

    fun withUpdatedPage(index: Int, transform: (HomePage) -> HomePage): OrbitLayout {
        val current = effectivePages().toMutableList()
        if (index !in current.indices) return this
        current[index] = transform(current[index])
        return withPages(current)
    }

    fun addHomePage(newId: String): OrbitLayout {
        val current = effectivePages()
        if (current.size >= MAX_HOME_PAGES) return this
        return withPages(current + HomePage(id = newId))
    }

    fun removeHomePage(index: Int): Pair<OrbitLayout, List<Int>> {
        val current = effectivePages()
        if (index <= 0 || index !in current.indices) return this to emptyList()
        val removed = current[index]
        val removedWidgets = removed.widgetStack.widgetIds + removed.widgets.flatMap { it.widgetIds }
        val next = current.toMutableList().apply { removeAt(index) }
        return withPages(next) to removedWidgets.distinct()
    }

    fun moveDockItem(fromIndex: Int, toIndex: Int): OrbitLayout {
        if (fromIndex == toIndex || fromIndex !in dock.indices || toIndex !in dock.indices) return this
        val next = dock.toMutableList()
        val moved = next.removeAt(fromIndex)
        next.add(toIndex, moved)
        return copy(dock = next)
    }

    /**
     * Automatically pushes overflowing items from earlier screens onto subsequent screens,
     * creating new screens (up to MAX_HOME_PAGES) as needed so newly added widgets or apps
     * never silently crop off-screen.
     */
    fun rebalanceOverflow(
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): OrbitLayout {
        val pagesList = effectivePages().toMutableList()
        var changed = false
        var idx = 0
        while (idx < pagesList.size) {
            val page = pagesList[idx]
            val cols = gridColumns.coerceIn(3, 6)
            val rows = page.gridRows(idx == 0, gridRows)
            val totalCells = cols * rows
            val blocked = page.allBlockedWidgetSlots(cols, rows)
            val usableCap = (totalCells - blocked.size).coerceAtLeast(0)
            if (page.items.size > usableCap) {
                if (idx + 1 >= pagesList.size) {
                    if (pagesList.size < MAX_HOME_PAGES) {
                        pagesList += HomePage(id = newPageIdProvider())
                        changed = true
                    } else {
                        break
                    }
                }
                val keptMap = page.resolveSlots(totalCells, blocked)
                val keptIds = keptMap.values.mapTo(HashSet()) { it.id }
                val kept = keptMap.entries.sortedBy { it.key }.map { (s, it) -> it.withSlot(s) }
                val overflow = page.items.filterNot { it.id in keptIds }.map { it.withSlot(-1) }
                pagesList[idx] = page.copy(items = kept)
                val nextPage = pagesList[idx + 1]
                val overflowIds = overflow.mapTo(HashSet()) { it.id }
                val mergedNext = overflow + nextPage.items.filterNot { it.id in overflowIds }
                pagesList[idx + 1] = nextPage.copy(items = mergedNext)
                changed = true
            }
            idx++
        }
        return if (changed) withPages(pagesList) else this
    }

    /**
     * Moves a single workspace item by ID across adjacent Home screens, creating a trailing
     * screen if moving past the current last screen (up to MAX_HOME_PAGES), and rebalances overflow.
     */
    fun moveItemBetweenPages(
        fromPageIndex: Int,
        itemId: String,
        toPageIndex: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val pagesList = effectivePages().toMutableList()
        if (fromPageIndex !in pagesList.indices || fromPageIndex == toPageIndex) {
            return this to fromPageIndex.coerceIn(0, pagesList.lastIndex)
        }
        val sourcePage = pagesList[fromPageIndex]
        val item = sourcePage.items.firstOrNull { it.id == itemId }
            ?: return this to fromPageIndex

        var targetIdx = toPageIndex
        if (targetIdx < 0) return this to fromPageIndex
        while (targetIdx >= pagesList.size) {
            if (pagesList.size >= MAX_HOME_PAGES) {
                return this to fromPageIndex
            }
            pagesList += HomePage(id = newPageIdProvider())
        }

        pagesList[fromPageIndex] = sourcePage.copy(items = sourcePage.items.filterNot { it.id == itemId })
        val destPage = pagesList[targetIdx]
        val updatedDestItems = if (destPage.items.any { it.id == itemId }) {
            destPage.items
        } else {
            destPage.items + item
        }
        pagesList[targetIdx] = destPage.copy(items = updatedDestItems)

        val rebalanced = withPages(pagesList).rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedPageIdx = rebalanced.effectivePages().indexOfFirst { page ->
            page.items.any { it.id == itemId }
        }.takeIf { it >= 0 } ?: targetIdx.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedPageIdx
    }

    /**
     * Moves [itemId] from [fromPageIndex] directly to [targetSlotIndex] on [toPageIndex],
     * creating trailing pages up to [MAX_HOME_PAGES] if needed, and rebalances overflow.
     */
    fun moveItemBetweenPagesAt(
        fromPageIndex: Int,
        itemId: String,
        toPageIndex: Int,
        targetSlotIndex: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val pagesList = effectivePages().toMutableList()
        if (fromPageIndex !in pagesList.indices || toPageIndex < 0) {
            return this to fromPageIndex.coerceIn(0, pagesList.lastIndex)
        }
        val sourcePage = pagesList[fromPageIndex]
        val srcIdx = sourcePage.items.indexOfFirst { it.id == itemId }
        if (srcIdx < 0) return this to fromPageIndex

        if (fromPageIndex == toPageIndex) {
            val dstIdx = targetSlotIndex.coerceIn(0, (sourcePage.items.size - 1).coerceAtLeast(0))
            pagesList[fromPageIndex] = sourcePage.moveItem(srcIdx, dstIdx)
            val rebalancedSame = withPages(pagesList).rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
            val resolvedSame = rebalancedSame.effectivePages().indexOfFirst { page ->
                page.items.any { it.id == itemId }
            }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalancedSame.effectivePages().lastIndex)
            return rebalancedSame to resolvedSame
        }

        while (toPageIndex >= pagesList.size) {
            if (pagesList.size >= MAX_HOME_PAGES) {
                return this to fromPageIndex
            }
            pagesList += HomePage(id = newPageIdProvider())
        }

        val moved = sourcePage.items[srcIdx]
        pagesList[fromPageIndex] = sourcePage.copy(items = sourcePage.items.filterNot { it.id == itemId })

        val destPage = pagesList[toPageIndex]
        val destFiltered = destPage.items.filterNot { it.id == itemId }.toMutableList()
        val insertIdx = targetSlotIndex.coerceIn(0, destFiltered.size)
        destFiltered.add(insertIdx, moved)
        pagesList[toPageIndex] = destPage.copy(items = destFiltered)

        val rebalanced = withPages(pagesList).rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedIdx = rebalanced.effectivePages().indexOfFirst { page ->
            page.items.any { it.id == itemId }
        }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedIdx
    }

    /**
     * Places [itemId] directly into free or occupied grid cell [targetSlot] on [toPageIndex],
     * preserving empty gaps on sparse screens like Screen 3 without forcing items to col 0.
     */
    fun moveItemToPageSlot(
        fromPageIndex: Int,
        itemId: String,
        toPageIndex: Int,
        targetSlot: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val pagesList = effectivePages().toMutableList()
        if (fromPageIndex !in pagesList.indices || toPageIndex < 0) {
            return this to fromPageIndex.coerceIn(0, pagesList.lastIndex)
        }
        val sourcePage = pagesList[fromPageIndex]
        val moved = sourcePage.items.firstOrNull { it.id == itemId }
            ?: return this to fromPageIndex

        if (fromPageIndex == toPageIndex) {
            val cols = gridColumns.coerceIn(3, 6)
            val rows = sourcePage.gridRows(fromPageIndex == 0, gridRows)
            val blocked = sourcePage.allBlockedWidgetSlots(cols, rows)
            pagesList[fromPageIndex] = sourcePage.placeItemAtSlot(itemId, targetSlot, cols * rows, blocked)
            val rebalancedSame = withPages(pagesList).rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
            val resolvedSame = rebalancedSame.effectivePages().indexOfFirst { page ->
                page.items.any { it.id == itemId }
            }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalancedSame.effectivePages().lastIndex)
            return rebalancedSame to resolvedSame
        }

        while (toPageIndex >= pagesList.size) {
            if (pagesList.size >= MAX_HOME_PAGES) {
                return this to fromPageIndex
            }
            pagesList += HomePage(id = newPageIdProvider())
        }

        pagesList[fromPageIndex] = sourcePage.copy(items = sourcePage.items.filterNot { it.id == itemId })
        val destPage = pagesList[toPageIndex]
        val dCols = gridColumns.coerceIn(3, 6)
        val dRows = destPage.gridRows(toPageIndex == 0, gridRows)
        val dBlocked = destPage.allBlockedWidgetSlots(dCols, dRows)
        pagesList[toPageIndex] = destPage.insertItemAtSlot(moved, targetSlot, dCols * dRows, dBlocked)

        val rebalanced = withPages(pagesList).rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedIdx = rebalanced.effectivePages().indexOfFirst { page ->
            page.items.any { it.id == itemId }
        }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedIdx
    }

    /**
     * Merges a dragged item from [fromPageIndex] onto [targetItemId] on [toPageIndex],
     * creating or extending a folder on [toPageIndex] without leaving duplicates behind.
     */
    fun groupItemAcrossPages(
        fromPageIndex: Int,
        draggedItemId: String,
        toPageIndex: Int,
        targetItemId: String,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): Pair<OrbitLayout, Int> {
        val pagesList = effectivePages().toMutableList()
        if (fromPageIndex !in pagesList.indices || toPageIndex !in pagesList.indices) {
            return this to fromPageIndex.coerceIn(0, pagesList.lastIndex)
        }
        if (fromPageIndex == toPageIndex) {
            val updated = pagesList[fromPageIndex].groupItemsById(draggedItemId, targetItemId, newFolderId, defaultTitle)
            pagesList[fromPageIndex] = updated
            return withPages(pagesList) to toPageIndex
        }
        val srcPage = pagesList[fromPageIndex]
        val dstPage = pagesList[toPageIndex]
        val dragged = srcPage.items.firstOrNull { it.id == draggedItemId }
            ?: return this to fromPageIndex
        val dstIdx = dstPage.items.indexOfFirst { it.id == targetItemId }
        if (dstIdx < 0) return this to fromPageIndex
        val target = dstPage.items[dstIdx]

        val merged: WorkspaceItem.Folder = when {
            target is WorkspaceItem.App && dragged is WorkspaceItem.App -> {
                if (target.key == dragged.key) return this to fromPageIndex
                WorkspaceItem.Folder(
                    id = newFolderId,
                    title = defaultTitle,
                    apps = listOf(target.key, dragged.key),
                    slot = target.slot
                )
            }
            target is WorkspaceItem.Folder && dragged is WorkspaceItem.App -> {
                target.copy(apps = (target.apps + dragged.key).distinct())
            }
            target is WorkspaceItem.App && dragged is WorkspaceItem.Folder -> {
                dragged.copy(apps = (dragged.apps + target.key).distinct(), slot = target.slot)
            }
            target is WorkspaceItem.Folder && dragged is WorkspaceItem.Folder -> {
                target.copy(apps = (target.apps + dragged.apps).distinct())
            }
            else -> return this to fromPageIndex
        }

        pagesList[fromPageIndex] = srcPage.copy(items = srcPage.items.filterNot { it.id == draggedItemId })
        val nextDst = dstPage.items.toMutableList()
        nextDst[dstIdx] = merged
        pagesList[toPageIndex] = dstPage.copy(items = nextDst)
        return withPages(pagesList) to toPageIndex
    }

    /**
     * Moves a Home item (or swaps if the Dock is already at [maxDockSlots]) into the bottom Dock.
     */
    fun moveHomeItemToDock(
        fromPageIndex: Int,
        itemId: String,
        dockInsertIndex: Int,
        maxDockSlots: Int = 4
    ): OrbitLayout {
        val pagesList = effectivePages().toMutableList()
        if (fromPageIndex !in pagesList.indices) return this
        val srcPage = pagesList[fromPageIndex]
        val moved = srcPage.items.firstOrNull { it.id == itemId } ?: return this

        val nextDock = dock.filterNot { it.id == itemId }.toMutableList()
        var nextSrcItems = srcPage.items.filterNot { it.id == itemId }.toMutableList()
        if (nextDock.size >= maxDockSlots && maxDockSlots > 0) {
            val evicted = nextDock.removeAt(nextDock.lastIndex).withSlot(moved.slot)
            nextSrcItems.add(evicted)
        }
        val insertAt = dockInsertIndex.coerceIn(0, nextDock.size)
        nextDock.add(insertAt, moved.withSlot(-1))
        pagesList[fromPageIndex] = srcPage.copy(items = nextSrcItems)
        return withPages(pagesList).copy(dock = nextDock)
    }

    /**
     * Moves an item out of the bottom Dock onto [targetSlot] of [toPageIndex].
     */
    fun moveDockItemToHomeSlot(
        dockItemId: String,
        toPageIndex: Int,
        targetSlot: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val moved = dock.firstOrNull { it.id == dockItemId } ?: return this to toPageIndex.coerceAtLeast(0)
        val pagesList = effectivePages().toMutableList()
        if (toPageIndex < 0) return this to 0
        while (toPageIndex >= pagesList.size) {
            if (pagesList.size >= MAX_HOME_PAGES) return this to pagesList.lastIndex
            pagesList += HomePage(id = newPageIdProvider())
        }
        val destPage = pagesList[toPageIndex]
        val dCols = gridColumns.coerceIn(3, 6)
        val dRows = destPage.gridRows(toPageIndex == 0, gridRows)
        val dBlocked = destPage.allBlockedWidgetSlots(dCols, dRows)
        pagesList[toPageIndex] = destPage.insertItemAtSlot(moved, targetSlot, dCols * dRows, dBlocked)

        val rebalanced = withPages(pagesList)
            .copy(dock = dock.filterNot { it.id == dockItemId })
            .rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedIdx = rebalanced.effectivePages().indexOfFirst { p ->
            p.items.any { it.id == moved.id }
        }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedIdx
    }

    /**
     * Pulls [appKey] out of [folderId] (auto-dissolving single-item folders) directly onto [targetSlot].
     */
    fun moveFolderAppToHomeSlot(
        folderId: String,
        appKey: AppKey,
        toPageIndex: Int,
        targetSlot: Int,
        newItemId: String,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val pagesList = effectivePages().toMutableList()
        if (toPageIndex < 0) return this to 0
        while (toPageIndex >= pagesList.size) {
            if (pagesList.size >= MAX_HOME_PAGES) return this to pagesList.lastIndex
            pagesList += HomePage(id = newPageIdProvider())
        }
        var found = false
        for (i in pagesList.indices) {
            val page = pagesList[i]
            if (page.items.any { it is WorkspaceItem.Folder && it.id == folderId && appKey in it.apps }) {
                pagesList[i] = page.removeAppFromFolder(folderId, appKey, moveToHome = false)
                found = true
            }
        }
        val updatedDock = dock.mapNotNull { item ->
            if (item is WorkspaceItem.Folder && item.id == folderId && appKey in item.apps) {
                found = true
                val remaining = item.apps.filterNot { it == appKey }
                when {
                    remaining.size >= 2 -> item.copy(apps = remaining)
                    remaining.size == 1 -> WorkspaceItem.App("${item.id}_app", remaining.first())
                    else -> null
                }
            } else item
        }
        if (!found) return this to toPageIndex.coerceIn(0, pagesList.lastIndex)

        val newAppItem = WorkspaceItem.App(id = newItemId, key = appKey)
        val destPage = pagesList[toPageIndex]
        val dCols = gridColumns.coerceIn(3, 6)
        val dRows = destPage.gridRows(toPageIndex == 0, gridRows)
        val dBlocked = destPage.allBlockedWidgetSlots(dCols, dRows)
        pagesList[toPageIndex] = destPage.insertItemAtSlot(newAppItem, targetSlot, dCols * dRows, dBlocked)

        val rebalanced = withPages(pagesList)
            .copy(dock = updatedDock)
            .rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedIdx = rebalanced.effectivePages().indexOfFirst { p ->
            p.items.any { it.id == newItemId }
        }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedIdx
    }

    /**
     * Pulls [appKey] out of [folderId] directly into the bottom Dock.
     */
    fun moveFolderAppToDock(
        folderId: String,
        appKey: AppKey,
        dockInsertIndex: Int,
        newItemId: String,
        maxDockSlots: Int = 4
    ): OrbitLayout {
        val pagesList = effectivePages().toMutableList()
        var found = false
        var fallbackPageIdx = 0
        for (i in pagesList.indices) {
            val page = pagesList[i]
            if (page.items.any { it is WorkspaceItem.Folder && it.id == folderId && appKey in it.apps }) {
                pagesList[i] = page.removeAppFromFolder(folderId, appKey, moveToHome = false)
                found = true
                fallbackPageIdx = i
            }
        }
        val strippedDock = dock.mapNotNull { item ->
            if (item is WorkspaceItem.Folder && item.id == folderId && appKey in item.apps) {
                found = true
                val remaining = item.apps.filterNot { it == appKey }
                when {
                    remaining.size >= 2 -> item.copy(apps = remaining)
                    remaining.size == 1 -> WorkspaceItem.App("${item.id}_app", remaining.first())
                    else -> null
                }
            } else item
        }.toMutableList()
        if (!found) return this

        if (strippedDock.size >= maxDockSlots && maxDockSlots > 0) {
            val evicted = strippedDock.removeAt(strippedDock.lastIndex).withSlot(-1)
            val fallbackPage = pagesList[fallbackPageIdx]
            pagesList[fallbackPageIdx] = fallbackPage.copy(items = fallbackPage.items + evicted)
        }
        val insertAt = dockInsertIndex.coerceIn(0, strippedDock.size)
        strippedDock.add(insertAt, WorkspaceItem.App(id = newItemId, key = appKey))
        return withPages(pagesList).copy(dock = strippedDock)
    }

    fun toggleFolderCoverMode(folderId: String): OrbitLayout {
        val updatedPages = effectivePages().map { page ->
            page.copy(items = page.items.map { item ->
                if (item is WorkspaceItem.Folder && item.id == folderId) {
                    item.copy(isCoverFolder = !item.isCoverFolder)
                } else item
            })
        }
        val updatedDock = dock.map { item ->
            if (item is WorkspaceItem.Folder && item.id == folderId) {
                item.copy(isCoverFolder = !item.isCoverFolder)
            } else item
        }
        return withPages(updatedPages).copy(dock = updatedDock)
    }

    companion object {
        const val MAX_HOME_PAGES = 8
    }
}

@Serializable
enum class SwipeDownAction {
    COMMAND_PALETTE,
    NOTIFICATION_SHADE
}

@Serializable
enum class FocusMode {
    ALL,
    WORK,
    PERSONAL,
    EVENING
}

@Serializable
enum class IconShape(val displayName: String) {
    SQUIRCLE("Squircle"),
    CIRCLE("Circle"),
    COOKIE_4("4-Sided Cookie"),
    COOKIE_7("7-Sided Cookie"),
    ARCH("Arch"),
    CLOVER("Clover")
}

@Serializable
enum class DockSearchAction(val displayName: String) {
    LENS("Google Lens"),
    VOICE("Voice Search"),
    SONG_SEARCH("Song Search"),
    TRANSLATE("Translate"),
    FLASHLIGHT("Flashlight"),
    QUICK_NOTE("Quick Note")
}

@Serializable
data class OrbitPrefs(
    val gridColumns: Int = 4,
    val gridRows: Int = 4,
    val themedIcons: Boolean = false,
    val autoMonochrome: Boolean = false,
    val iconShape: IconShape = IconShape.SQUIRCLE,
    val showHomeLabels: Boolean = true,
    val dockSearchAction: DockSearchAction = DockSearchAction.LENS,
    val wallpaperParallaxEnabled: Boolean = true,
    val blurEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val swipeDownAction: SwipeDownAction = SwipeDownAction.COMMAND_PALETTE,
    val doubleTapLock: Boolean = true,
    val showFeedPage: Boolean = true,
    val showSecondaryPage: Boolean = false,
    val showDockSearchPill: Boolean = true,
    val showRecentDockApp: Boolean = true,
    val smartAudioDockEnabled: Boolean = true,
    val screenshotActionsEnabled: Boolean = true,
    val smartspaceShowCalendar: Boolean = true,
    val smartspaceShowMedia: Boolean = true,
    val smartspaceShowNotifications: Boolean = true,
    val smartspaceShowBluetooth: Boolean = true,
    val focusMode: FocusMode = FocusMode.ALL,
    val hiddenApps: Set<String> = emptySet(),
    val appAliases: Map<String, String> = emptyMap(),
    val mindfulPackages: Set<String> = emptySet()
)
