package com.orbit.launcher.core

/**
 * Pure multi-page overflow rebalancing, cross-screen moves, Dock transfers, and folder extraction
 * algorithms for [OrbitLayout].
 */
internal object OrbitLayoutEngine {

    fun rebalanceOverflow(
        layout: OrbitLayout,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): OrbitLayout {
        val pagesList = layout.effectivePages().toMutableList()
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
                    if (pagesList.size < OrbitLayout.MAX_HOME_PAGES) {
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
        return if (changed) layout.withPages(pagesList) else layout
    }

    fun moveItemBetweenPages(
        layout: OrbitLayout,
        fromPageIndex: Int,
        itemId: String,
        toPageIndex: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val pagesList = layout.effectivePages().toMutableList()
        if (fromPageIndex !in pagesList.indices || fromPageIndex == toPageIndex) {
            return layout to fromPageIndex.coerceIn(0, pagesList.lastIndex)
        }
        val sourcePage = pagesList[fromPageIndex]
        val item = sourcePage.items.firstOrNull { it.id == itemId }
            ?: return layout to fromPageIndex

        val targetIdx = toPageIndex
        if (targetIdx < 0) return layout to fromPageIndex
        while (targetIdx >= pagesList.size) {
            if (pagesList.size >= OrbitLayout.MAX_HOME_PAGES) {
                return layout to fromPageIndex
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

        val rebalanced = layout.withPages(pagesList).rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedPageIdx = rebalanced.effectivePages().indexOfFirst { page ->
            page.items.any { it.id == itemId }
        }.takeIf { it >= 0 } ?: targetIdx.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedPageIdx
    }

    fun moveItemBetweenPagesAt(
        layout: OrbitLayout,
        fromPageIndex: Int,
        itemId: String,
        toPageIndex: Int,
        targetSlotIndex: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val pagesList = layout.effectivePages().toMutableList()
        if (fromPageIndex !in pagesList.indices || toPageIndex < 0) {
            return layout to fromPageIndex.coerceIn(0, pagesList.lastIndex)
        }
        val sourcePage = pagesList[fromPageIndex]
        val srcIdx = sourcePage.items.indexOfFirst { it.id == itemId }
        if (srcIdx < 0) return layout to fromPageIndex

        if (fromPageIndex == toPageIndex) {
            val dstIdx = targetSlotIndex.coerceIn(0, (sourcePage.items.size - 1).coerceAtLeast(0))
            pagesList[fromPageIndex] = sourcePage.moveItem(srcIdx, dstIdx)
            val rebalancedSame = layout.withPages(pagesList).rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
            val resolvedSame = rebalancedSame.effectivePages().indexOfFirst { page ->
                page.items.any { it.id == itemId }
            }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalancedSame.effectivePages().lastIndex)
            return rebalancedSame to resolvedSame
        }

        while (toPageIndex >= pagesList.size) {
            if (pagesList.size >= OrbitLayout.MAX_HOME_PAGES) {
                return layout to fromPageIndex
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

        val rebalanced = layout.withPages(pagesList).rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedIdx = rebalanced.effectivePages().indexOfFirst { page ->
            page.items.any { it.id == itemId }
        }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedIdx
    }

    fun moveItemToPageSlot(
        layout: OrbitLayout,
        fromPageIndex: Int,
        itemId: String,
        toPageIndex: Int,
        targetSlot: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val pagesList = layout.effectivePages().toMutableList()
        if (fromPageIndex !in pagesList.indices || toPageIndex < 0) {
            return layout to fromPageIndex.coerceIn(0, pagesList.lastIndex)
        }
        val sourcePage = pagesList[fromPageIndex]
        val moved = sourcePage.items.firstOrNull { it.id == itemId }
            ?: return layout to fromPageIndex

        if (fromPageIndex == toPageIndex) {
            val cols = gridColumns.coerceIn(3, 6)
            val rows = sourcePage.gridRows(fromPageIndex == 0, gridRows)
            val blocked = sourcePage.allBlockedWidgetSlots(cols, rows)
            pagesList[fromPageIndex] = sourcePage.placeItemAtSlot(itemId, targetSlot, cols * rows, blocked)
            val rebalancedSame = layout.withPages(pagesList).rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
            val resolvedSame = rebalancedSame.effectivePages().indexOfFirst { page ->
                page.items.any { it.id == itemId }
            }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalancedSame.effectivePages().lastIndex)
            return rebalancedSame to resolvedSame
        }

        while (toPageIndex >= pagesList.size) {
            if (pagesList.size >= OrbitLayout.MAX_HOME_PAGES) {
                return layout to fromPageIndex
            }
            pagesList += HomePage(id = newPageIdProvider())
        }

        pagesList[fromPageIndex] = sourcePage.copy(items = sourcePage.items.filterNot { it.id == itemId })
        val destPage = pagesList[toPageIndex]
        val dCols = gridColumns.coerceIn(3, 6)
        val dRows = destPage.gridRows(toPageIndex == 0, gridRows)
        val dBlocked = destPage.allBlockedWidgetSlots(dCols, dRows)
        pagesList[toPageIndex] = destPage.insertItemAtSlot(moved, targetSlot, dCols * dRows, dBlocked)

        val rebalanced = layout.withPages(pagesList).rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedIdx = rebalanced.effectivePages().indexOfFirst { page ->
            page.items.any { it.id == itemId }
        }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedIdx
    }

    fun groupItemAcrossPages(
        layout: OrbitLayout,
        fromPageIndex: Int,
        draggedItemId: String,
        toPageIndex: Int,
        targetItemId: String,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): Pair<OrbitLayout, Int> {
        val pagesList = layout.effectivePages().toMutableList()
        if (fromPageIndex !in pagesList.indices || toPageIndex !in pagesList.indices) {
            return layout to fromPageIndex.coerceIn(0, pagesList.lastIndex)
        }
        if (fromPageIndex == toPageIndex) {
            val updated = pagesList[fromPageIndex].groupItemsById(draggedItemId, targetItemId, newFolderId, defaultTitle)
            pagesList[fromPageIndex] = updated
            return layout.withPages(pagesList) to toPageIndex
        }
        val srcPage = pagesList[fromPageIndex]
        val dstPage = pagesList[toPageIndex]
        val dragged = srcPage.items.firstOrNull { it.id == draggedItemId }
            ?: return layout to fromPageIndex
        val dstIdx = dstPage.items.indexOfFirst { it.id == targetItemId }
        if (dstIdx < 0) return layout to fromPageIndex
        val target = dstPage.items[dstIdx]

        val merged: WorkspaceItem.Folder = when {
            target is WorkspaceItem.App && dragged is WorkspaceItem.App -> {
                if (target.key == dragged.key) return layout to fromPageIndex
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
            else -> return layout to fromPageIndex
        }

        pagesList[fromPageIndex] = srcPage.copy(items = srcPage.items.filterNot { it.id == draggedItemId })
        val nextDst = dstPage.items.toMutableList()
        nextDst[dstIdx] = merged
        pagesList[toPageIndex] = dstPage.copy(items = nextDst)
        return layout.withPages(pagesList) to toPageIndex
    }

    fun moveHomeItemToDock(
        layout: OrbitLayout,
        fromPageIndex: Int,
        itemId: String,
        dockInsertIndex: Int,
        maxDockSlots: Int = 4
    ): OrbitLayout {
        val pagesList = layout.effectivePages().toMutableList()
        if (fromPageIndex !in pagesList.indices) return layout
        val srcPage = pagesList[fromPageIndex]
        val moved = srcPage.items.firstOrNull { it.id == itemId } ?: return layout

        val nextDock = layout.dock.filterNot { it.id == itemId }.toMutableList()
        val nextSrcItems = srcPage.items.filterNot { it.id == itemId }.toMutableList()
        if (nextDock.size >= maxDockSlots && maxDockSlots > 0) {
            val evicted = nextDock.removeAt(nextDock.lastIndex).withSlot(moved.slot)
            nextSrcItems.add(evicted)
        }
        val insertAt = dockInsertIndex.coerceIn(0, nextDock.size)
        nextDock.add(insertAt, moved.withSlot(-1))
        pagesList[fromPageIndex] = srcPage.copy(items = nextSrcItems)
        return layout.withPages(pagesList).copy(dock = nextDock)
    }

    fun moveDockItemToHomeSlot(
        layout: OrbitLayout,
        dockItemId: String,
        toPageIndex: Int,
        targetSlot: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val moved = layout.dock.firstOrNull { it.id == dockItemId } ?: return layout to toPageIndex.coerceAtLeast(0)
        val pagesList = layout.effectivePages().toMutableList()
        if (toPageIndex < 0) return layout to 0
        while (toPageIndex >= pagesList.size) {
            if (pagesList.size >= OrbitLayout.MAX_HOME_PAGES) return layout to pagesList.lastIndex
            pagesList += HomePage(id = newPageIdProvider())
        }
        val destPage = pagesList[toPageIndex]
        val dCols = gridColumns.coerceIn(3, 6)
        val dRows = destPage.gridRows(toPageIndex == 0, gridRows)
        val dBlocked = destPage.allBlockedWidgetSlots(dCols, dRows)
        pagesList[toPageIndex] = destPage.insertItemAtSlot(moved, targetSlot, dCols * dRows, dBlocked)

        val rebalanced = layout.withPages(pagesList)
            .copy(dock = layout.dock.filterNot { it.id == dockItemId })
            .rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedIdx = rebalanced.effectivePages().indexOfFirst { p ->
            p.items.any { it.id == moved.id }
        }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedIdx
    }

    fun moveFolderAppToHomeSlot(
        layout: OrbitLayout,
        folderId: String,
        appKey: AppKey,
        toPageIndex: Int,
        targetSlot: Int,
        newItemId: String,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val pagesList = layout.effectivePages().toMutableList()
        if (toPageIndex < 0) return layout to 0
        while (toPageIndex >= pagesList.size) {
            if (pagesList.size >= OrbitLayout.MAX_HOME_PAGES) return layout to pagesList.lastIndex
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
        val updatedDock = layout.dock.mapNotNull { item ->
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
        if (!found) return layout to toPageIndex.coerceIn(0, pagesList.lastIndex)

        val newAppItem = WorkspaceItem.App(id = newItemId, key = appKey)
        val destPage = pagesList[toPageIndex]
        val dCols = gridColumns.coerceIn(3, 6)
        val dRows = destPage.gridRows(toPageIndex == 0, gridRows)
        val dBlocked = destPage.allBlockedWidgetSlots(dCols, dRows)
        pagesList[toPageIndex] = destPage.insertItemAtSlot(newAppItem, targetSlot, dCols * dRows, dBlocked)

        val rebalanced = layout.withPages(pagesList)
            .copy(dock = updatedDock)
            .rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedIdx = rebalanced.effectivePages().indexOfFirst { p ->
            p.items.any { it.id == newItemId }
        }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedIdx
    }

    fun moveFolderAppToDock(
        layout: OrbitLayout,
        folderId: String,
        appKey: AppKey,
        dockInsertIndex: Int,
        newItemId: String,
        maxDockSlots: Int = 4
    ): OrbitLayout {
        val pagesList = layout.effectivePages().toMutableList()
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
        val strippedDock = layout.dock.mapNotNull { item ->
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
        if (!found) return layout

        if (strippedDock.size >= maxDockSlots && maxDockSlots > 0) {
            val evicted = strippedDock.removeAt(strippedDock.lastIndex).withSlot(-1)
            val fallbackPage = pagesList[fallbackPageIdx]
            pagesList[fallbackPageIdx] = fallbackPage.copy(items = fallbackPage.items + evicted)
        }
        val insertAt = dockInsertIndex.coerceIn(0, strippedDock.size)
        strippedDock.add(insertAt, WorkspaceItem.App(id = newItemId, key = appKey))
        return layout.withPages(pagesList).copy(dock = strippedDock)
    }

    fun toggleFolderCoverMode(layout: OrbitLayout, folderId: String): OrbitLayout {
        val updatedPages = layout.effectivePages().map { page ->
            page.copy(items = page.items.map { item ->
                if (item is WorkspaceItem.Folder && item.id == folderId) {
                    item.copy(isCoverFolder = !item.isCoverFolder)
                } else item
            })
        }
        val updatedDock = layout.dock.map { item ->
            if (item is WorkspaceItem.Folder && item.id == folderId) {
                item.copy(isCoverFolder = !item.isCoverFolder)
            } else item
        }
        return layout.withPages(updatedPages).copy(dock = updatedDock)
    }

    fun insertNewAppAtHomeSlot(
        layout: OrbitLayout,
        appKey: AppKey,
        toPageIndex: Int,
        targetSlot: Int,
        newItemId: String,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val pagesList = layout.effectivePages().toMutableList()
        if (toPageIndex < 0) return layout to 0
        while (toPageIndex >= pagesList.size) {
            if (pagesList.size >= OrbitLayout.MAX_HOME_PAGES) return layout to pagesList.lastIndex
            pagesList += HomePage(id = newPageIdProvider())
        }
        val destPage = pagesList[toPageIndex]
        val existing = destPage.items.firstOrNull { it is WorkspaceItem.App && it.key == appKey }
        val itemToPlace = existing ?: WorkspaceItem.App(id = newItemId, key = appKey)
        val dCols = gridColumns.coerceIn(3, 6)
        val dRows = destPage.gridRows(toPageIndex == 0, gridRows)
        val dBlocked = destPage.allBlockedWidgetSlots(dCols, dRows)
        pagesList[toPageIndex] = destPage.insertItemAtSlot(itemToPlace, targetSlot, dCols * dRows, dBlocked)

        val rebalanced = layout.withPages(pagesList)
            .rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedIdx = rebalanced.effectivePages().indexOfFirst { p ->
            p.items.any { it.id == itemToPlace.id }
        }.takeIf { it >= 0 } ?: toPageIndex.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedIdx
    }

    fun groupNewAppWithHomeItem(
        layout: OrbitLayout,
        appKey: AppKey,
        toPageIndex: Int,
        targetItemId: String,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): Pair<OrbitLayout, Int> {
        val pagesList = layout.effectivePages().toMutableList()
        if (toPageIndex !in pagesList.indices) {
            return layout to toPageIndex.coerceIn(0, pagesList.lastIndex)
        }
        val dstPage = pagesList[toPageIndex]
        val dstIdx = dstPage.items.indexOfFirst { it.id == targetItemId }
        if (dstIdx < 0) return layout to toPageIndex
        val target = dstPage.items[dstIdx]
        val merged: WorkspaceItem.Folder = when (target) {
            is WorkspaceItem.App -> {
                if (target.key == appKey) return layout to toPageIndex
                WorkspaceItem.Folder(
                    id = newFolderId,
                    title = defaultTitle,
                    apps = listOf(target.key, appKey),
                    slot = target.slot
                )
            }
            is WorkspaceItem.Folder -> {
                target.copy(apps = (target.apps + appKey).distinct())
            }
            is WorkspaceItem.Shortcut -> return layout to toPageIndex
        }
        val nextItems = dstPage.items.toMutableList()
        nextItems[dstIdx] = merged
        pagesList[toPageIndex] = dstPage.copy(items = nextItems)
        return layout.withPages(pagesList) to toPageIndex
    }

    fun insertNewAppToDock(
        layout: OrbitLayout,
        appKey: AppKey,
        dockInsertIndex: Int,
        newItemId: String,
        maxDockSlots: Int = 4
    ): OrbitLayout {
        val nextDock = layout.dock
            .filterNot { it is WorkspaceItem.App && it.key == appKey }
            .toMutableList()
        val pagesList = layout.effectivePages().toMutableList()
        if (nextDock.size >= maxDockSlots && maxDockSlots > 0) {
            val evicted = nextDock.removeAt(nextDock.lastIndex).withSlot(-1)
            val home0 = pagesList[0]
            pagesList[0] = home0.copy(items = home0.items + evicted)
        }
        val insertAt = dockInsertIndex.coerceIn(0, nextDock.size)
        nextDock.add(insertAt, WorkspaceItem.App(id = newItemId, key = appKey))
        return layout.withPages(pagesList).copy(dock = nextDock)
    }

    fun pinShortcutToHome(
        layout: OrbitLayout,
        shortcut: WorkspaceItem.Shortcut,
        pageIndex: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> {
        val pagesList = layout.effectivePages().toMutableList()
        val targetIdx = pageIndex.coerceIn(0, pagesList.lastIndex)
        // Avoid pinning duplicate shortcut on the same page
        val existingOnPage = pagesList[targetIdx].items.any {
            it is WorkspaceItem.Shortcut &&
                it.packageName == shortcut.packageName &&
                it.shortcutId == shortcut.shortcutId &&
                it.userSerial == shortcut.userSerial
        }
        if (existingOnPage) return layout to targetIdx
        pagesList[targetIdx] = pagesList[targetIdx].copy(
            items = pagesList[targetIdx].items + shortcut.withSlot(-1)
        )
        val rebalanced = layout.withPages(pagesList)
            .rebalanceOverflow(gridColumns, gridRows, newPageIdProvider)
        val resolvedIdx = rebalanced.effectivePages().indexOfFirst { p ->
            p.items.any { it.id == shortcut.id }
        }.takeIf { it >= 0 } ?: targetIdx.coerceIn(0, rebalanced.effectivePages().lastIndex)
        return rebalanced to resolvedIdx
    }

    fun pinShortcutToDock(
        layout: OrbitLayout,
        shortcut: WorkspaceItem.Shortcut,
        maxDockSlots: Int = 4
    ): OrbitLayout {
        val nextDock = layout.dock.filterNot {
            it is WorkspaceItem.Shortcut &&
                it.packageName == shortcut.packageName &&
                it.shortcutId == shortcut.shortcutId &&
                it.userSerial == shortcut.userSerial
        }.toMutableList()
        val pagesList = layout.effectivePages().toMutableList()
        while (nextDock.size >= maxDockSlots && maxDockSlots > 0) {
            val evicted = nextDock.removeAt(nextDock.lastIndex).withSlot(-1)
            val home0 = pagesList[0]
            pagesList[0] = home0.copy(items = home0.items + evicted)
        }
        nextDock.add(shortcut.withSlot(-1))
        return layout.withPages(pagesList).copy(dock = nextDock)
    }
}
