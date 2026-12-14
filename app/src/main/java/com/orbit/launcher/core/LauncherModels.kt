package com.orbit.launcher.core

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
    val widgetStack: WidgetStackConfig = WidgetStackConfig()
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

    fun removeAppFromFolder(
        folderId: String,
        key: AppKey,
        moveToHome: Boolean = false,
        newItemId: String = ""
    ): HomePage {
        val next = ArrayList<WorkspaceItem>(items.size + 2)
        val existingStandaloneKeys = items.filterIsInstance<WorkspaceItem.App>().mapTo(HashSet()) { it.key }
        var removedApp = false
        for (item in items) {
            if (item is WorkspaceItem.Folder && item.id == folderId) {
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
            next += WorkspaceItem.App(id = id, key = key)
        }
        return if (removedApp) copy(items = next) else this
    }

    /**
     * Dissolves a folder in-place at its current grid position into individual standalone app tiles.
     */
    fun ungroupFolder(folderId: String): HomePage {
        val folderIdx = items.indexOfFirst { it is WorkspaceItem.Folder && it.id == folderId }
        if (folderIdx < 0) return this
        val folder = items[folderIdx] as WorkspaceItem.Folder
        val existingApps = items.filterIsInstance<WorkspaceItem.App>().mapTo(HashSet()) { it.key }
        val usedIds = items.mapTo(HashSet()) { it.id }
        val unwrapped = ArrayList<WorkspaceItem>(folder.apps.size)
        folder.apps.forEachIndexed { idx, appKey ->
            if (appKey !in existingApps) {
                val baseId = "home_${appKey.packageName}"
                val itemId = if (baseId !in usedIds) baseId else "${folder.id}_unwrapped_$idx"
                usedIds += itemId
                existingApps += appKey
                val assignedSlot = if (unwrapped.isEmpty()) folder.slot else -1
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
     * Maps page items onto concrete cell slots `0 until capacity`.
     * Items with explicit unused slots keep their positions; legacy/unassigned items (`slot < 0`)
     * fill remaining free cells sequentially.
     */
    fun resolveSlots(capacity: Int): Map<Int, WorkspaceItem> {
        if (capacity <= 0 || items.isEmpty()) return emptyMap()
        val assigned = LinkedHashMap<Int, WorkspaceItem>()
        val deferred = ArrayList<WorkspaceItem>()

        for (item in items) {
            val s = item.slot
            if (s in 0 until capacity && !assigned.containsKey(s)) {
                assigned[s] = item
            } else {
                deferred += item
            }
        }
        var cursor = 0
        for (item in deferred) {
            while (cursor < capacity && assigned.containsKey(cursor)) {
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
     * shifts neighboring items cleanly along the nearest free gap.
     */
    fun placeItemAtSlot(itemId: String, targetSlot: Int, capacity: Int): HomePage {
        if (capacity <= 0) return this
        val currentSlots = resolveSlots(capacity).toMutableMap()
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

        val dst = targetSlot.coerceIn(0, capacity - 1)
        insertIntoSlotMap(currentSlots, overflow, movingItem, dst, oldSlot, capacity)
        val merged = currentSlots.entries
            .sortedBy { it.key }
            .map { (slotIdx, it) -> it.withSlot(slotIdx) } + overflow
        return copy(items = merged)
    }

    /**
     * Inserts a new item arriving from another screen directly at [targetSlot].
     */
    fun insertItemAtSlot(item: WorkspaceItem, targetSlot: Int, capacity: Int): HomePage {
        if (capacity <= 0) return copy(items = items + item.withSlot(-1))
        val currentSlots = resolveSlots(capacity).toMutableMap()
        val fittedIds = currentSlots.values.mapTo(HashSet()) { it.id }
        val overflow = items.filterNot { it.id in fittedIds }.map { it.withSlot(-1) }.toMutableList()

        val existingEntry = currentSlots.entries.firstOrNull { it.value.id == item.id }
        val oldSlot = existingEntry?.key ?: -1
        if (existingEntry != null) {
            currentSlots.remove(existingEntry.key)
        } else {
            overflow.removeAll { it.id == item.id }
        }

        val dst = targetSlot.coerceIn(0, capacity - 1)
        insertIntoSlotMap(currentSlots, overflow, item, dst, oldSlot, capacity)
        val merged = currentSlots.entries
            .sortedBy { it.key }
            .map { (slotIdx, it) -> it.withSlot(slotIdx) } + overflow
        return copy(items = merged)
    }

    private fun insertIntoSlotMap(
        slots: MutableMap<Int, WorkspaceItem>,
        overflow: MutableList<WorkspaceItem>,
        item: WorkspaceItem,
        dst: Int,
        oldSlot: Int,
        capacity: Int
    ) {
        if (!slots.containsKey(dst)) {
            slots[dst] = item.withSlot(dst)
            return
        }

        // If moving forward on the same page cleanly across a dense run, pull intermediate items backward into the freed gap.
        val backwardGap = (dst - 1 downTo 0).firstOrNull { !slots.containsKey(it) }
        val forwardGap = (dst + 1 until capacity).firstOrNull { !slots.containsKey(it) }

        val shiftBackward = when {
            oldSlot in 0 until dst && backwardGap != null -> true
            oldSlot > dst && forwardGap != null -> false
            forwardGap != null -> false
            backwardGap != null -> true
            else -> null
        }

        when (shiftBackward) {
            true -> {
                val gap = backwardGap!!
                for (s in gap until dst) {
                    val shifted = slots.remove(s + 1)
                    if (shifted != null) slots[s] = shifted.withSlot(s)
                }
                slots[dst] = item.withSlot(dst)
            }
            false -> {
                val gap = forwardGap!!
                for (s in gap downTo dst + 1) {
                    val shifted = slots.remove(s - 1)
                    if (shifted != null) slots[s] = shifted.withSlot(s)
                }
                slots[dst] = item.withSlot(dst)
            }
            null -> {
                // Screen is completely full: shift tail right by 1 and push last item into overflow.
                val bumped = slots.remove(capacity - 1)
                if (bumped != null) {
                    overflow.add(0, bumped.withSlot(-1))
                }
                for (s in (capacity - 1) downTo (dst + 1)) {
                    val shifted = slots.remove(s - 1)
                    if (shifted != null) slots[s] = shifted.withSlot(s)
                }
                slots[dst] = item.withSlot(dst)
            }
        }
    }

    fun itemCapacity(isPrimaryPage: Boolean, gridColumns: Int, gridRows: Int): Int {
        val cols = gridColumns.coerceIn(3, 6)
        val baseRows = gridRows.coerceIn(2, 5)
        val hasWidget = widgetStack.widgetIds.isNotEmpty()
        val rows = when {
            isPrimaryPage && hasWidget -> (baseRows - 1).coerceAtLeast(2)
            isPrimaryPage -> baseRows
            hasWidget -> baseRows.coerceAtLeast(3)
            else -> (baseRows + 1).coerceAtMost(5)
        }
        return cols * rows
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
        val next = current.toMutableList().apply { removeAt(index) }
        return withPages(next) to removed.widgetStack.widgetIds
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
            val cap = page.itemCapacity(idx == 0, gridColumns, gridRows)
            if (page.items.size > cap) {
                if (idx + 1 >= pagesList.size) {
                    if (pagesList.size < MAX_HOME_PAGES) {
                        pagesList += HomePage(id = newPageIdProvider())
                        changed = true
                    } else {
                        break
                    }
                }
                val keptMap = page.resolveSlots(cap)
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
            val cap = sourcePage.itemCapacity(fromPageIndex == 0, gridColumns, gridRows)
            pagesList[fromPageIndex] = sourcePage.placeItemAtSlot(itemId, targetSlot, cap)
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
        val destCap = destPage.itemCapacity(toPageIndex == 0, gridColumns, gridRows)
        pagesList[toPageIndex] = destPage.insertItemAtSlot(moved, targetSlot, destCap)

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
        val cap = destPage.itemCapacity(toPageIndex == 0, gridColumns, gridRows)
        pagesList[toPageIndex] = destPage.insertItemAtSlot(moved, targetSlot, cap)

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
        val cap = destPage.itemCapacity(toPageIndex == 0, gridColumns, gridRows)
        pagesList[toPageIndex] = destPage.insertItemAtSlot(newAppItem, targetSlot, cap)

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
data class OrbitPrefs(
    val gridColumns: Int = 4,
    val gridRows: Int = 4,
    val themedIcons: Boolean = false,
    val autoMonochrome: Boolean = false,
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
