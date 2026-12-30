package com.orbit.launcher.core

import kotlin.math.roundToInt

/**
 * Pure slot-packing, folder-grouping, and widget-occupancy algorithms for a single [HomePage].
 */
internal object HomePageEngine {

    fun moveItem(page: HomePage, fromIndex: Int, toIndex: Int): HomePage {
        val items = page.items
        if (fromIndex == toIndex || fromIndex !in items.indices || toIndex !in items.indices) return page
        val next = items.toMutableList()
        val moved = next.removeAt(fromIndex)
        next.add(toIndex, moved)
        return page.copy(items = next)
    }

    fun groupItems(
        page: HomePage,
        sourceIndex: Int,
        targetIndex: Int,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): HomePage {
        val items = page.items
        if (sourceIndex == targetIndex || sourceIndex !in items.indices || targetIndex !in items.indices) return page
        val src = items[sourceIndex]
        val dst = items[targetIndex]
        val merged: WorkspaceItem.Folder = when {
            dst is WorkspaceItem.App && src is WorkspaceItem.App -> {
                if (dst.key == src.key) return page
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
            else -> return page
        }
        val next = items.toMutableList()
        next[targetIndex] = merged
        next.removeAt(sourceIndex)
        return page.copy(items = next)
    }

    fun addApps(page: HomePage, keys: List<AppKey>, idProvider: (AppKey) -> String): HomePage {
        if (keys.isEmpty()) return page
        val existing = page.items.filterIsInstance<WorkspaceItem.App>().mapTo(HashSet()) { it.key }
        val next = page.items.toMutableList()
        var added = false
        for (key in keys.distinct()) {
            if (key !in existing) {
                next += WorkspaceItem.App(id = idProvider(key), key = key)
                existing += key
                added = true
            }
        }
        return if (added) page.copy(items = next) else page
    }

    fun addAppsToFolder(page: HomePage, folderId: String, keys: List<AppKey>): HomePage {
        if (keys.isEmpty()) return page
        val items = page.items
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
                is WorkspaceItem.Shortcut -> {
                    updated += item
                }
            }
        }
        return if (changed) page.copy(items = updated) else page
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
        page: HomePage,
        folderId: String,
        key: AppKey,
        moveToHome: Boolean = false,
        newItemId: String = "",
        capacity: Int = 0,
        blockedSlots: Set<Int> = emptySet(),
        cols: Int = 4
    ): HomePage {
        val items = page.items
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
                val occupied = HomePage(id, next).resolveSlots(capacity, blockedSlots, cols).keys
                nearestFreeUnblockedSlot(folderSlot.coerceAtLeast(0), occupied, capacity, blockedSlots) ?: -1
            } else -1
            next += WorkspaceItem.App(id = id, key = key, slot = assignedSlot)
        }
        return if (removedApp) page.copy(items = next) else page
    }

    fun ungroupFolder(
        page: HomePage,
        folderId: String,
        capacity: Int = 0,
        blockedSlots: Set<Int> = emptySet(),
        cols: Int = 4
    ): HomePage {
        val items = page.items
        val folderIdx = items.indexOfFirst { it is WorkspaceItem.Folder && it.id == folderId }
        if (folderIdx < 0) return page
        val folder = items[folderIdx] as WorkspaceItem.Folder
        val existingApps = items.filterIsInstance<WorkspaceItem.App>().mapTo(HashSet()) { it.key }
        val usedIds = items.mapTo(HashSet()) { it.id }

        val occupied = if (capacity > 0) {
            val withoutFolder = page.copy(items = items.filterNot { it.id == folderId })
            withoutFolder.resolveSlots(capacity, blockedSlots, cols).keys.toMutableSet()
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
        return page.copy(items = next)
    }

    fun resolveSlots(
        page: HomePage,
        capacity: Int,
        blockedSlots: Set<Int> = emptySet(),
        cols: Int = 4
    ): Map<Int, WorkspaceItem> {
        val items = page.items
        if (capacity <= 0 || items.isEmpty()) return emptyMap()
        val safeCols = cols.coerceAtLeast(1)
        val rows = (capacity / safeCols).coerceAtLeast(1)
        val assigned = LinkedHashMap<Int, WorkspaceItem>()
        val reservedCells = HashSet<Int>(blockedSlots)
        val deferred = ArrayList<WorkspaceItem>()

        // Pass 1: place multi-cell large folders first so their 2x2 footprints reserve space cleanly.
        for (item in items) {
            if (item is WorkspaceItem.Folder && item.isLargeFolder) {
                val anchor = if (item.slot in 0 until capacity) {
                    SpatialReflowEngine.clampFolderAnchorSlot(item.slot, item.spanCols, item.spanRows, safeCols, rows)
                } else {
                    -1
                }
                val footprint = if (anchor >= 0) {
                    SpatialReflowEngine.folderOccupiedSlots(anchor, item.spanCols, item.spanRows, safeCols, rows)
                } else emptySet()
                if (anchor >= 0 && footprint.isNotEmpty() && footprint.none { it in reservedCells }) {
                    assigned[anchor] = item.withSlot(anchor)
                    reservedCells.addAll(footprint)
                } else {
                    deferred += item
                }
            }
        }

        // Pass 2: place 1x1 items at their explicit slots if unblocked and free.
        for (item in items) {
            if (item is WorkspaceItem.Folder && item.isLargeFolder) continue
            val s = item.slot
            if (s in 0 until capacity && s !in reservedCells && !assigned.containsKey(s)) {
                assigned[s] = item
                reservedCells += s
            } else {
                deferred += item
            }
        }

        // Pass 3: place deferred items (large folders first, then 1x1).
        var cursor = 0
        for (item in deferred) {
            if (item is WorkspaceItem.Folder && item.isLargeFolder) {
                val bestAnchor = SpatialReflowEngine.findBestLargeFolderAnchor(
                    preferredSlot = item.slot.coerceAtLeast(0),
                    widgetBlockedSlots = reservedCells,
                    occupiedItemSlots = emptySet(),
                    cols = safeCols,
                    rows = rows,
                    spanCols = item.spanCols,
                    spanRows = item.spanRows
                )
                if (bestAnchor != null) {
                    val footprint = SpatialReflowEngine.folderOccupiedSlots(
                        bestAnchor, item.spanCols, item.spanRows, safeCols, rows
                    )
                    assigned[bestAnchor] = item.withSlot(bestAnchor)
                    reservedCells.addAll(footprint)
                    continue
                }
                // Fallback if no 2x2 fits: gracefully render at 1x1 slot rather than dropping the folder.
            }
            while (cursor < capacity && cursor in reservedCells) {
                cursor++
            }
            if (cursor >= capacity) break
            assigned[cursor] = item.withSlot(cursor)
            reservedCells += cursor
            cursor++
        }
        return assigned.entries
            .sortedBy { it.key }
            .associate { it.key to it.value }
    }

    /**
     * Returns all grid slots occupied by 2x2 large folders on this page (optionally excluding [excludeFolderId]).
     */
    fun allLargeFolderBlockedSlots(
        page: HomePage,
        cols: Int,
        rows: Int,
        excludeFolderId: String? = null
    ): Set<Int> {
        val out = HashSet<Int>()
        for (item in page.items) {
            if (item is WorkspaceItem.Folder && item.isLargeFolder && item.id != excludeFolderId) {
                if (item.slot in 0 until (cols * rows)) {
                    out += item.occupiedSlots(cols, rows)
                }
            }
        }
        return out
    }

    fun placeItemAtSlot(
        page: HomePage,
        itemId: String,
        targetSlot: Int,
        capacity: Int,
        blockedSlots: Set<Int> = emptySet(),
        cols: Int = 4
    ): HomePage {
        if (capacity <= 0) return page
        val safeCols = cols.coerceAtLeast(1)
        val rows = (capacity / safeCols).coerceAtLeast(1)
        val currentSlots = resolveSlots(page, capacity, blockedSlots, safeCols).toMutableMap()
        val fittedIds = currentSlots.values.mapTo(HashSet()) { it.id }
        val overflow = page.items.filterNot { it.id in fittedIds }.map { it.withSlot(-1) }.toMutableList()

        val oldEntry = currentSlots.entries.firstOrNull { it.value.id == itemId }
        val movingItem: WorkspaceItem
        val oldSlot: Int
        if (oldEntry != null) {
            oldSlot = oldEntry.key
            movingItem = oldEntry.value
            currentSlots.remove(oldSlot)
        } else {
            val ovIdx = overflow.indexOfFirst { it.id == itemId }
            if (ovIdx < 0) return page
            oldSlot = -1
            movingItem = overflow.removeAt(ovIdx)
        }

        val otherLargeBlocked = collectLargeFolderSlots(currentSlots, safeCols, rows)
        val hardBlocked = blockedSlots + otherLargeBlocked

        if (movingItem is WorkspaceItem.Folder && movingItem.isLargeFolder) {
            val anchor = SpatialReflowEngine.findBestLargeFolderAnchor(
                preferredSlot = targetSlot.coerceIn(0, capacity - 1),
                widgetBlockedSlots = hardBlocked,
                occupiedItemSlots = emptySet(),
                cols = safeCols,
                rows = rows,
                spanCols = movingItem.spanCols,
                spanRows = movingItem.spanRows
            ) ?: return page
            val nextSlots = placeLargeFolderWithParting(
                currentSlots = currentSlots,
                overflow = overflow,
                folder = movingItem,
                anchor = anchor,
                hardBlocked = hardBlocked,
                cols = safeCols,
                rows = rows,
                capacity = capacity
            )
            val merged = nextSlots.entries
                .sortedBy { it.key }
                .map { (slotIdx, it) -> it.withSlot(slotIdx) } + overflow
            return page.copy(items = merged)
        }

        val dst = nearestUnblockedSlot(targetSlot.coerceIn(0, capacity - 1), capacity, hardBlocked)
            ?: return page
        insertIntoSlotMap(currentSlots, overflow, movingItem, dst, oldSlot, capacity, hardBlocked)
        val merged = currentSlots.entries
            .sortedBy { it.key }
            .map { (slotIdx, it) -> it.withSlot(slotIdx) } + overflow
        return page.copy(items = merged)
    }

    fun insertItemAtSlot(
        page: HomePage,
        item: WorkspaceItem,
        targetSlot: Int,
        capacity: Int,
        blockedSlots: Set<Int> = emptySet(),
        cols: Int = 4
    ): HomePage {
        if (capacity <= 0) return page.copy(items = page.items + item.withSlot(-1))
        val safeCols = cols.coerceAtLeast(1)
        val rows = (capacity / safeCols).coerceAtLeast(1)
        val currentSlots = resolveSlots(page, capacity, blockedSlots, safeCols).toMutableMap()
        val fittedIds = currentSlots.values.mapTo(HashSet()) { it.id }
        val overflow = page.items.filterNot { it.id in fittedIds }.map { it.withSlot(-1) }.toMutableList()

        val existingEntry = currentSlots.entries.firstOrNull { it.value.id == item.id }
        val oldSlot = existingEntry?.key ?: -1
        if (existingEntry != null) {
            currentSlots.remove(existingEntry.key)
        } else {
            overflow.removeAll { it.id == item.id }
        }

        val otherLargeBlocked = collectLargeFolderSlots(currentSlots, safeCols, rows)
        val hardBlocked = blockedSlots + otherLargeBlocked

        if (item is WorkspaceItem.Folder && item.isLargeFolder) {
            val anchor = SpatialReflowEngine.findBestLargeFolderAnchor(
                preferredSlot = targetSlot.coerceIn(0, capacity - 1),
                widgetBlockedSlots = hardBlocked,
                occupiedItemSlots = emptySet(),
                cols = safeCols,
                rows = rows,
                spanCols = item.spanCols,
                spanRows = item.spanRows
            ) ?: return page.copy(items = page.items + item.withSlot(-1))
            val nextSlots = placeLargeFolderWithParting(
                currentSlots = currentSlots,
                overflow = overflow,
                folder = item,
                anchor = anchor,
                hardBlocked = hardBlocked,
                cols = safeCols,
                rows = rows,
                capacity = capacity
            )
            val merged = nextSlots.entries
                .sortedBy { it.key }
                .map { (slotIdx, it) -> it.withSlot(slotIdx) } + overflow
            return page.copy(items = merged)
        }

        val dst = nearestUnblockedSlot(targetSlot.coerceIn(0, capacity - 1), capacity, hardBlocked)
            ?: return page.copy(items = page.items + item.withSlot(-1))
        insertIntoSlotMap(currentSlots, overflow, item, dst, oldSlot, capacity, hardBlocked)
        val merged = currentSlots.entries
            .sortedBy { it.key }
            .map { (slotIdx, it) -> it.withSlot(slotIdx) } + overflow
        return page.copy(items = merged)
    }

    private fun collectLargeFolderSlots(
        slots: Map<Int, WorkspaceItem>,
        cols: Int,
        rows: Int
    ): Set<Int> {
        val out = HashSet<Int>()
        for ((slotIdx, item) in slots) {
            if (item is WorkspaceItem.Folder && item.isLargeFolder) {
                out += SpatialReflowEngine.folderOccupiedSlots(slotIdx, item.spanCols, item.spanRows, cols, rows)
            }
        }
        return out
    }

    private fun placeLargeFolderWithParting(
        currentSlots: Map<Int, WorkspaceItem>,
        overflow: MutableList<WorkspaceItem>,
        folder: WorkspaceItem.Folder,
        anchor: Int,
        hardBlocked: Set<Int>,
        cols: Int,
        rows: Int,
        capacity: Int
    ): MutableMap<Int, WorkspaceItem> {
        val footprint = SpatialReflowEngine.folderOccupiedSlots(
            anchorSlot = anchor,
            spanCols = folder.spanCols,
            spanRows = folder.spanRows,
            cols = cols,
            rows = rows
        )
        val nextSlots = LinkedHashMap<Int, WorkspaceItem>(currentSlots.size + 1)
        val oneByOneBySlot = LinkedHashMap<Int, WorkspaceItem>()
        for ((slotIdx, existing) in currentSlots) {
            if (existing is WorkspaceItem.Folder && existing.isLargeFolder) {
                nextSlots[slotIdx] = existing.withSlot(slotIdx)
            } else {
                oneByOneBySlot[slotIdx] = existing
            }
        }
        nextSlots[anchor] = folder.withSlot(anchor)

        val shiftedById = SpatialReflowEngine.computePartingPreviewShifts(
            occupiedSlots = oneByOneBySlot.mapValues { it.value.id },
            footprintSlots = footprint,
            otherBlockedSlots = hardBlocked,
            capacity = capacity
        )
        val bumped = ArrayList<WorkspaceItem>()
        for ((origSlot, existing) in oneByOneBySlot) {
            val resolvedSlot = shiftedById[existing.id] ?: origSlot
            if (resolvedSlot in 0 until capacity && !nextSlots.containsKey(resolvedSlot)) {
                nextSlots[resolvedSlot] = existing.withSlot(resolvedSlot)
            } else {
                bumped += existing.withSlot(-1)
            }
        }
        if (bumped.isNotEmpty()) {
            overflow.addAll(0, bumped)
        }
        return nextSlots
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

    fun effectiveWidgets(page: HomePage, cols: Int, rows: Int): List<HomeWidgetItem> {
        if (page.widgets.isNotEmpty()) {
            var needsClamp = false
            for (w in page.widgets) {
                val cs = w.colSpan.coerceIn(1, cols)
                val rs = w.rowSpan.coerceIn(1, rows)
                val c = w.col.coerceIn(0, (cols - cs).coerceAtLeast(0))
                val r = w.row.coerceIn(0, (rows - rs).coerceAtLeast(0))
                if (c != w.col || r != w.row || cs != w.colSpan || rs != w.rowSpan) {
                    needsClamp = true
                    break
                }
            }
            if (!needsClamp) return page.widgets
            return page.widgets.map { w ->
                val cs = w.colSpan.coerceIn(1, cols)
                val rs = w.rowSpan.coerceIn(1, rows)
                val c = w.col.coerceIn(0, (cols - cs).coerceAtLeast(0))
                val r = w.row.coerceIn(0, (rows - rs).coerceAtLeast(0))
                if (c == w.col && r == w.row && cs == w.colSpan && rs == w.rowSpan) w
                else w.copy(col = c, row = r, colSpan = cs, rowSpan = rs)
            }
        }
        val widgetStack = page.widgetStack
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
                id = "legacy_widget_${page.id}",
                widgetIds = widgetStack.widgetIds,
                activeIndex = widgetStack.activeIndex.coerceIn(0, widgetStack.widgetIds.lastIndex),
                col = 0,
                row = legacyRow,
                colSpan = cols,
                rowSpan = spanH,
                smartRotateEnabled = widgetStack.smartRotateEnabled
            )
        )
    }

    fun allBlockedWidgetSlots(
        page: HomePage,
        cols: Int,
        rows: Int,
        excludeWidgetId: String? = null
    ): Set<Int> {
        val list = effectiveWidgets(page, cols, rows)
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
        page: HomePage,
        colSpan: Int,
        rowSpan: Int,
        cols: Int,
        rows: Int,
        excludeWidgetId: String? = null
    ): Pair<Int, Int> {
        val cs = colSpan.coerceIn(1, cols)
        val rs = rowSpan.coerceIn(1, rows)
        val otherWidgets = allBlockedWidgetSlots(page, cols, rows, excludeWidgetId)
        val appOccupied = resolveSlots(page, cols * rows, otherWidgets, cols).keys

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

    fun placeOrUpdateWidget(page: HomePage, widget: HomeWidgetItem, cols: Int, rows: Int): HomePage {
        val cs = widget.colSpan.coerceIn(1, cols)
        val rs = widget.rowSpan.coerceIn(1, rows)
        val c = widget.col.coerceIn(0, (cols - cs).coerceAtLeast(0))
        val r = widget.row.coerceIn(0, (rows - rs).coerceAtLeast(0))
        val clamped = widget.copy(col = c, row = r, colSpan = cs, rowSpan = rs)

        val current = effectiveWidgets(page, cols, rows).toMutableList()
        val idx = current.indexOfFirst { it.id == clamped.id }
        if (idx >= 0) current[idx] = clamped else current += clamped

        val nextBlocked = HashSet<Int>()
        current.forEach { nextBlocked += it.occupiedSlots(cols, rows) }

        val cap = cols * rows
        val resolved = resolveSlots(page, cap, nextBlocked, cols)
        val keptIds = resolved.values.mapTo(HashSet()) { it.id }
        val overflow = page.items.filterNot { it.id in keptIds }.map { it.withSlot(-1) }
        val updatedItems = resolved.entries
            .sortedBy { it.key }
            .map { (s, item) -> item.withSlot(s) } + overflow

        return page.copy(
            items = updatedItems,
            widgets = current,
            widgetStack = page.widgetStack.copy(widgetIds = emptyList(), activeIndex = 0, dismissedEmpty = true)
        )
    }

    fun addWidgetToExistingItem(
        page: HomePage,
        widgetItemId: String,
        newAppWidgetId: Int,
        cols: Int,
        rows: Int
    ): HomePage {
        val current = effectiveWidgets(page, cols, rows).map { w ->
            if (w.id == widgetItemId) {
                val nextIds = w.widgetIds + newAppWidgetId
                w.copy(widgetIds = nextIds, activeIndex = nextIds.lastIndex)
            } else w
        }
        return page.copy(
            widgets = current,
            widgetStack = page.widgetStack.copy(widgetIds = emptyList(), activeIndex = 0, dismissedEmpty = true)
        )
    }

    fun cycleWidgetInItem(
        page: HomePage,
        widgetItemId: String,
        nextIndex: Int,
        cols: Int,
        rows: Int
    ): HomePage {
        val current = effectiveWidgets(page, cols, rows).map { w ->
            if (w.id == widgetItemId && w.widgetIds.isNotEmpty()) {
                w.copy(activeIndex = nextIndex.coerceIn(0, w.widgetIds.lastIndex))
            } else w
        }
        return page.copy(
            widgets = current,
            widgetStack = page.widgetStack.copy(widgetIds = emptyList(), activeIndex = 0, dismissedEmpty = true)
        )
    }

    fun setWidgetSmartRotate(
        page: HomePage,
        widgetItemId: String,
        enabled: Boolean,
        cols: Int,
        rows: Int
    ): HomePage {
        val current = effectiveWidgets(page, cols, rows).map { w ->
            if (w.id == widgetItemId) {
                w.copy(smartRotateEnabled = enabled)
            } else w
        }
        return page.copy(
            widgets = current,
            widgetStack = page.widgetStack.copy(widgetIds = emptyList(), activeIndex = 0, dismissedEmpty = true)
        )
    }

    fun applyRestoredWidgetToItem(
        page: HomePage,
        widgetItemId: String,
        newAppWidgetId: Int,
        restoredProviderComponent: String,
        cols: Int,
        rows: Int
    ): HomePage {
        val targetNorm = normalizeProviderComponent(restoredProviderComponent)
        val current = effectiveWidgets(page, cols, rows).map { w ->
            if (w.id != widgetItemId) return@map w
            val nextIds = if (newAppWidgetId > 0 && newAppWidgetId !in w.widgetIds) {
                w.widgetIds + newAppWidgetId
            } else {
                w.widgetIds
            }
            var removedOne = false
            val nextPending = w.pendingRestoreProviders.filter { entry ->
                if (!removedOne && (entry.providerComponent == restoredProviderComponent ||
                        (targetNorm != null && normalizeProviderComponent(entry.providerComponent) == targetNorm))
                ) {
                    removedOne = true
                    false
                } else {
                    true
                }
            }
            val safeActive = if (nextIds.isNotEmpty()) {
                w.activeIndex.coerceIn(0, nextIds.lastIndex)
            } else {
                0
            }
            w.copy(
                widgetIds = nextIds,
                activeIndex = safeActive,
                pendingRestoreProviders = nextPending
            )
        }
        return page.copy(
            widgets = current,
            widgetStack = page.widgetStack.copy(widgetIds = emptyList(), activeIndex = 0, dismissedEmpty = true)
        )
    }

    private fun normalizeProviderComponent(raw: String): String? {
        val trimmed = raw.trim()
        val slash = trimmed.indexOf('/')
        if (slash <= 0 || slash >= trimmed.lastIndex) return null
        val pkg = trimmed.substring(0, slash)
        val cls = trimmed.substring(slash + 1)
        val fqCls = if (cls.startsWith('.')) pkg + cls else cls
        return "$pkg/$fqCls"
    }

    fun removeWidgetFromItem(
        page: HomePage,
        widgetItemId: String,
        removeIndex: Int,
        cols: Int,
        rows: Int
    ): Pair<HomePage, Int?> {
        val current = effectiveWidgets(page, cols, rows).toMutableList()
        val idx = current.indexOfFirst { it.id == widgetItemId }
        if (idx < 0) return page to null
        val target = current[idx]
        if (target.widgetIds.isEmpty()) {
            current.removeAt(idx)
            return page.copy(widgets = current) to null
        }
        val safeIdx = removeIndex.coerceIn(0, target.widgetIds.lastIndex)
        val removedId = target.widgetIds[safeIdx]
        val remaining = target.widgetIds.toMutableList().apply { removeAt(safeIdx) }
        if (remaining.isEmpty()) {
            if (target.pendingRestoreProviders.isNotEmpty()) {
                current[idx] = target.copy(widgetIds = emptyList(), activeIndex = 0)
            } else {
                current.removeAt(idx)
            }
        } else {
            current[idx] = target.copy(
                widgetIds = remaining,
                activeIndex = safeIdx.coerceAtMost(remaining.lastIndex)
            )
        }
        return page.copy(
            widgets = current,
            widgetStack = page.widgetStack.copy(widgetIds = emptyList(), activeIndex = 0, dismissedEmpty = true)
        ) to removedId
    }

    fun itemCapacity(page: HomePage, isPrimaryPage: Boolean, gridColumns: Int, gridRows: Int): Int {
        val cols = gridColumns.coerceIn(3, 6)
        val rows = gridRows(isPrimaryPage, gridRows)
        val total = cols * rows
        val blocked = allBlockedWidgetSlots(page, cols, rows).size
        return (total - blocked).coerceAtLeast(1)
    }
}
