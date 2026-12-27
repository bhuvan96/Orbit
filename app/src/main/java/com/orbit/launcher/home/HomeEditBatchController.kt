package com.orbit.launcher.home

import android.content.Context
import android.widget.Toast
import androidx.viewpager2.widget.ViewPager2
import com.orbit.launcher.AppGraph
import com.orbit.launcher.EditModeBottomBar
import com.orbit.launcher.EditModeUndoStack
import com.orbit.launcher.PendingTapToMove
import com.orbit.launcher.R
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.widgets.LauncherWidgetCoordinator
import com.orbit.launcher.workspace.AnchoredQuickPopup
import com.orbit.launcher.workspace.DockView
import com.orbit.launcher.workspace.DragOrigin
import com.orbit.launcher.workspace.DragRootFrameLayout
import com.orbit.launcher.workspace.HomeCockpitView
import com.orbit.launcher.workspace.PageManagerOverlay
import com.orbit.launcher.workspace.TapToMoveOverlay
import com.orbit.launcher.workspace.WorkspaceDragController
import java.util.UUID

/**
 * Owns home Edit Mode state, undo/redo history, batch selection actions, tap-to-move,
 * safe page deletion, and [WorkspaceDragController] wiring.
 */
internal class HomeEditBatchController(
    private val context: Context,
    private val graph: AppGraph,
    private val rootFrame: DragRootFrameLayout,
    private val pager: ViewPager2,
    private val dockView: DockView,
    private val editBottomBar: EditModeBottomBar,
    private val anchoredQuickPopup: AnchoredQuickPopup,
    private val pageManagerOverlay: PageManagerOverlay,
    private val tapToMoveOverlay: TapToMoveOverlay,
    private val widgetCoordinator: LauncherWidgetCoordinator,
    private val smartStackController: SmartStackController,
    private val homePageViews: () -> Map<String, HomeCockpitView>,
    private val feedPageEnabled: () -> Boolean,
    private val currentPagerPageIds: () -> List<String>,
    private val currentHomePageIndex: () -> Int,
    private val currentHomePageCount: () -> Int,
    private val setupPager: (showFeed: Boolean, pages: List<HomePage>, jumpToHome: Boolean) -> Unit,
    private val applyEditCarouselMode: (enabled: Boolean) -> Unit,
    private val snapPagerToCurrentItem: () -> Unit,
    private val syncEditCardMetadata: () -> Unit,
    private val isTrailingAddCardActive: () -> Boolean,
    private val markPageManagerDirty: (Boolean) -> Unit,
    private val onActiveDragAllowsDockChanged: (Boolean) -> Unit,
    private val onChromeChanged: () -> Unit,
    private val onGestureExclusionChanged: () -> Unit
) {
    val editModeUndoStack = EditModeUndoStack()
    private var pendingTapToMove: PendingTapToMove? = null
    private val transientDragPageIds = HashSet<String>()
    private val transientTapToMovePageIds = HashSet<String>()
    var dragController: WorkspaceDragController? = null

    fun hasActiveEditMode(): Boolean = homePageViews().values.any { it.isEditMode() }

    fun isPlacingWidget(): Boolean = homePageViews().values.any { it.isInWidgetPlacementMode() }

    fun isTapToMoveActive(): Boolean = tapToMoveOverlay.isActive

    fun isDragging(): Boolean = dragController?.isDragging == true

    fun canUndo(): Boolean = editModeUndoStack.canUndo

    fun canRedo(): Boolean = editModeUndoStack.canRedo

    fun clearUndoHistory() {
        editModeUndoStack.clear()
        refreshUndoButtons()
    }

    fun updateLayoutWithEditUndo(transform: (OrbitLayout) -> OrbitLayout) {
        val prev = graph.store.layout.value
        graph.store.updateLayout(transform = transform)
        val next = graph.store.layout.value
        if (hasActiveEditMode() && next != prev) {
            editModeUndoStack.push(prev)
            refreshUndoButtons()
        }
    }

    fun undoLastEdit() {
        val current = graph.store.layout.value
        val prev = editModeUndoStack.undo(current) ?: return
        graph.store.updateLayout(pruneEmpty = !hasActiveEditMode()) { prev }
        refreshUndoButtons()
    }

    fun redoLastEdit() {
        val current = graph.store.layout.value
        val next = editModeUndoStack.redo(current) ?: return
        graph.store.updateLayout(pruneEmpty = !hasActiveEditMode()) { next }
        refreshUndoButtons()
    }

    fun refreshUndoButtons() {
        val canUndo = editModeUndoStack.canUndo
        val canRedo = editModeUndoStack.canRedo
        homePageViews().values.forEach { it.setUndoRedoState(canUndo, canRedo) }
    }

    fun toggleCurrentHomeEditMode() {
        if (hasActiveEditMode()) {
            exitAllEditModes()
        } else {
            val pageId = currentPagerPageIds().getOrNull(currentHomePageIndex())
                ?: currentPagerPageIds().firstOrNull()
                ?: return
            setHomeEditMode(pageId, true)
        }
    }

    fun appendNewHomePageFromEditMode() {
        val current = graph.store.layout.value
        if (current.effectivePages().size >= OrbitLayout.MAX_HOME_PAGES) return
        val newPageId = "page_${UUID.randomUUID()}"
        graph.store.protectEmptyPage(newPageId, "edit_mode")
        updateLayoutWithEditUndo { cur ->
            cur.withPages(cur.effectivePages() + HomePage(id = newPageId))
        }
        val nextPages = graph.store.layout.value.effectivePages()
        setupPager(feedPageEnabled(), nextPages, false)
        val newIdx = nextPages.indexOfFirst { it.id == newPageId }.takeIf { it >= 0 } ?: nextPages.lastIndex
        homePageViews()[newPageId]?.setEditMode(true)
        val targetSlot = (if (feedPageEnabled()) 1 else 0) + newIdx
        pager.post {
            pager.setCurrentItem(targetSlot, true)
            syncEditCardMetadata()
        }
    }

    fun setHomeEditMode(pageId: String, enabled: Boolean) {
        if (enabled) {
            homePageViews().values.forEach { it.setEditMode(true) }
            applyEditCarouselMode(true)
            setupPager(feedPageEnabled(), graph.store.layout.value.effectivePages(), false)
            refreshUndoButtons()
            syncEditCardMetadata()
        } else {
            exitAllEditModes()
        }
        onChromeChanged()
        pager.isUserInputEnabled = !isDragging()
        onGestureExclusionChanged()
    }

    fun exitAllEditModes(): Boolean {
        var exited = false
        homePageViews().values.forEach { page ->
            if (page.isInWidgetPlacementMode()) {
                page.cancelWidgetPlacement()
                exited = true
            }
        }
        if (dragController?.isDragging == true) {
            dragController?.cancelDrag()
            exited = true
        }
        homePageViews().values.forEach { page ->
            if (page.isEditMode()) {
                page.setEditMode(false)
                exited = true
            }
        }
        if (!exited &&
            !isTrailingAddCardActive() &&
            transientDragPageIds.isEmpty() &&
            transientTapToMovePageIds.isEmpty() &&
            !editModeUndoStack.canUndo &&
            !editModeUndoStack.canRedo
        ) {
            return false
        }
        transientDragPageIds.clear()
        transientTapToMovePageIds.clear()
        graph.store.releaseProtectedEmptyPages(owner = "drag")
        graph.store.releaseProtectedEmptyPages(owner = "tap_to_move")
        graph.store.releaseProtectedEmptyPages(owner = "edit_mode")
        applyEditCarouselMode(false)
        setupPager(feedPageEnabled(), graph.store.layout.value.effectivePages(), false)
        snapPagerToCurrentItem()
        pager.post { snapPagerToCurrentItem() }
        editModeUndoStack.clear()
        refreshUndoButtons()
        syncEditCardMetadata()
        onChromeChanged()
        pager.isUserInputEnabled = true
        onGestureExclusionChanged()
        return exited
    }

    fun openPageManager() {
        anchoredQuickPopup.dismissImmediate()
        markPageManagerDirty(false)
        pageManagerOverlay.show(graph.store.layout.value, currentHomePageIndex())
        onGestureExclusionChanged()
    }

    fun deleteHomePageSafely(pageIdx: Int) {
        val pages = graph.store.layout.value.effectivePages()
        if (pages.size <= 1 || pageIdx !in pages.indices) return
        if (pageIdx == graph.store.layout.value.primaryPageIndex()) {
            Toast.makeText(
                context,
                R.string.ws_set_another_screen_as_main_before_deleting_t,
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val deletedPage = pages[pageIdx]
        val prefs = graph.store.prefs.value
        val widgetIdsToDelete = deletedPage.effectiveWidgets(
            prefs.gridColumns.coerceIn(3, 6),
            deletedPage.gridRows(false, prefs.gridRows)
        ).flatMap { it.widgetIds }
        if (widgetIdsToDelete.isEmpty()) {
            updateLayoutWithEditUndo { cur ->
                val remaining = cur.effectivePages().filterIndexed { i, _ -> i != pageIdx }
                cur.withPages(remaining)
            }
        } else {
            // Destroyed AppWidgetIds cannot be resurrected via Undo; commit permanently and clear history.
            widgetIdsToDelete.forEach { wid -> runCatching { graph.widgetHost.deleteAppWidgetId(wid) } }
            graph.store.updateLayout { cur ->
                val remaining = cur.effectivePages().filterIndexed { i, _ -> i != pageIdx }
                cur.withPages(remaining)
            }
            editModeUndoStack.clear()
            refreshUndoButtons()
        }
    }

    fun clearAllBatchSelections() {
        homePageViews().values.forEach { it.clearBatchSelection() }
        editBottomBar.setBatchSelectionCount(0)
    }

    private fun currentSelectedBatchPair(): Pair<Int, List<String>>? {
        val pages = graph.store.layout.value.effectivePages()
        val curIdx = currentHomePageIndex()
        val curPage = pages.getOrNull(curIdx)
        val curView = curPage?.id?.let { homePageViews()[it] }
        val curSel = curView?.getSelectedBatchIds().orEmpty()
        if (curSel.isNotEmpty()) return curIdx to curSel.toList()
        pages.forEachIndexed { idx, p ->
            val sel = homePageViews()[p.id]?.getSelectedBatchIds().orEmpty()
            if (sel.isNotEmpty()) return idx to sel.toList()
        }
        return null
    }

    fun commitBatchGroupSelected() {
        val (pageIdx, ids) = currentSelectedBatchPair() ?: return
        if (ids.size < 2) return
        updateLayoutWithEditUndo { cur ->
            cur.batchGroupItemsIntoFolder(
                pageIndex = pageIdx,
                itemIds = ids,
                newFolderId = "folder_${UUID.randomUUID()}"
            )
        }
        clearAllBatchSelections()
    }

    fun commitBatchRemoveSelected() {
        val (pageIdx, ids) = currentSelectedBatchPair() ?: return
        updateLayoutWithEditUndo { cur -> cur.batchRemoveItems(pageIdx, ids.toSet()) }
        clearAllBatchSelections()
    }

    fun startBatchTapToMove() {
        val (pageIdx, ids) = currentSelectedBatchPair() ?: return
        startTapToMove(
            PendingTapToMove.BatchItems(
                label = "${ids.size} items",
                itemIds = ids,
                sourcePageIndex = pageIdx
            )
        )
    }

    fun startTapToMove(request: PendingTapToMove) {
        anchoredQuickPopup.dismissImmediate()
        pendingTapToMove = request
        val activeIdx = currentHomePageIndex()
        val pages = graph.store.layout.value.effectivePages()
        val pageView = pages.getOrNull(activeIdx)?.id?.let { homePageViews()[it] } ?: return
        val (openSlots, allSlots) = pageView.getTapToMoveCellRects()
        val allowDock = request is PendingTapToMove.SingleItem && request.allowDock
        tapToMoveOverlay.show(
            label = request.label,
            currentPageIndex = activeIdx,
            totalPages = pages.size,
            allowDock = allowDock,
            openSlots = openSlots,
            allCellSlots = allSlots
        )
        onChromeChanged()
        onGestureExclusionChanged()
    }

    fun switchTapToMovePage(targetIdx: Int, createNew: Boolean) {
        if (createNew) {
            val newPageId = "page_${UUID.randomUUID()}"
            transientTapToMovePageIds += newPageId
            graph.store.protectEmptyPage(newPageId, "tap_to_move")
            updateLayoutWithEditUndo { it.addHomePage(newPageId) }
            setupPager(
                graph.store.prefs.value.showFeedPage,
                graph.store.layout.value.effectivePages(),
                false
            )
        }
        val pages = graph.store.layout.value.effectivePages()
        val safeIdx = targetIdx.coerceIn(0, pages.lastIndex.coerceAtLeast(0))
        val homeStart = if (feedPageEnabled()) 1 else 0
        pager.setCurrentItem(homeStart + safeIdx, false)
        pager.post {
            val view = pages.getOrNull(safeIdx)?.id?.let { homePageViews()[it] } ?: return@post
            val (openSlots, allSlots) = view.getTapToMoveCellRects()
            tapToMoveOverlay.updateGridSlots(safeIdx, pages.size, openSlots, allSlots)
        }
    }

    fun releaseTransientTapToMovePages() {
        if (transientTapToMovePageIds.isNotEmpty()) {
            val toRelease = transientTapToMovePageIds.toSet()
            transientTapToMovePageIds.clear()
            graph.store.releaseProtectedEmptyPages(toRelease, owner = "tap_to_move")
        }
    }

    fun commitTapToMoveToSlot(targetPageIdx: Int, targetSlot: Int) {
        val req = pendingTapToMove ?: return
        pendingTapToMove = null
        val prefs = graph.store.prefs.value
        when (req) {
            is PendingTapToMove.SingleItem -> {
                updateLayoutWithEditUndo { cur ->
                    if (req.fromDock) {
                        cur.moveDockItemToHomeSlot(
                            dockItemId = req.itemId,
                            toPageIndex = targetPageIdx,
                            targetSlot = targetSlot,
                            gridColumns = prefs.gridColumns,
                            gridRows = prefs.gridRows,
                            newPageIdProvider = { "page_${UUID.randomUUID()}" }
                        ).first
                    } else {
                        cur.moveItemToPageSlot(
                            fromPageIndex = req.sourcePageIndex,
                            itemId = req.itemId,
                            toPageIndex = targetPageIdx,
                            targetSlot = targetSlot,
                            gridColumns = prefs.gridColumns,
                            gridRows = prefs.gridRows,
                            newPageIdProvider = { "page_${UUID.randomUUID()}" }
                        ).first
                    }
                }
            }
            is PendingTapToMove.BatchItems -> {
                updateLayoutWithEditUndo { cur ->
                    cur.batchMoveItemsToPage(
                        sourcePageIndex = req.sourcePageIndex,
                        itemIds = req.itemIds,
                        targetPageIndex = targetPageIdx,
                        startSlot = targetSlot,
                        gridColumns = prefs.gridColumns,
                        gridRows = prefs.gridRows,
                        newPageIdProvider = { "page_${UUID.randomUUID()}" }
                    ).first
                }
                clearAllBatchSelections()
            }
        }
        releaseTransientTapToMovePages()
        onChromeChanged()
        onGestureExclusionChanged()
    }

    fun commitTapToMoveToDock() {
        val req = pendingTapToMove as? PendingTapToMove.SingleItem ?: return
        pendingTapToMove = null
        if (!req.fromDock) {
            val prefs = graph.store.prefs.value
            val dockCap = prefs.gridColumns.coerceIn(4, 5)
            val maxPinned = (dockCap - if (prefs.showRecentDockApp) 1 else 0).coerceAtLeast(3)
            updateLayoutWithEditUndo { cur ->
                cur.moveHomeItemToDock(req.sourcePageIndex, req.itemId, cur.dock.size, maxPinned)
            }
        }
        releaseTransientTapToMovePages()
        onChromeChanged()
        onGestureExclusionChanged()
    }

    fun clearTapToMoveState() {
        pendingTapToMove = null
        releaseTransientTapToMovePages()
        onChromeChanged()
    }

    fun createDragController(): WorkspaceDragController = WorkspaceDragController(
        context = context,
        rootOverlay = rootFrame,
        homePager = pager,
        pageProvider = { idx ->
            graph.store.layout.value.effectivePages().getOrNull(idx)?.id?.let { homePageViews()[it] }
        },
        pageCountProvider = { graph.store.layout.value.effectivePages().size },
        onNavigateToPage = { targetIdx, createTrailing ->
            if (targetIdx < 0 || targetIdx >= OrbitLayout.MAX_HOME_PAGES) {
                false
            } else {
                if (createTrailing) {
                    val newPageId = "page_${UUID.randomUUID()}"
                    transientDragPageIds += newPageId
                    graph.store.protectEmptyPage(newPageId, "drag")
                    graph.store.updateLayout { it.addHomePage(newPageId) }
                    setupPager(
                        graph.store.prefs.value.showFeedPage,
                        graph.store.layout.value.effectivePages(),
                        false
                    )
                }
                val homeStart = if (feedPageEnabled()) 1 else 0
                val count = graph.store.layout.value.effectivePages().size
                if (targetIdx < count) {
                    pager.setCurrentItem(homeStart + targetIdx, true)
                    true
                } else {
                    false
                }
            }
        },
        onCommitMove = { srcPageIdx, itemId, dstPageIdx, dstSlotIdx ->
            val prefs = graph.store.prefs.value
            updateLayoutWithEditUndo { cur ->
                cur.moveItemToPageSlot(
                    fromPageIndex = srcPageIdx,
                    itemId = itemId,
                    toPageIndex = dstPageIdx,
                    targetSlot = dstSlotIdx,
                    gridColumns = prefs.gridColumns,
                    gridRows = prefs.gridRows,
                    newPageIdProvider = { "page_${UUID.randomUUID()}" }
                ).first
            }
            val resolvedPage = graph.store.layout.value.effectivePages().indexOfFirst { p ->
                p.items.any { it.id == itemId }
            }
            if (resolvedPage >= 0 && resolvedPage != currentHomePageIndex()) {
                postScrollToHomePage(resolvedPage)
            }
        },
        onCommitGroup = { srcPageIdx, srcItemId, dstPageIdx, dstItemId ->
            updateLayoutWithEditUndo { cur ->
                cur.groupItemAcrossPages(
                    fromPageIndex = srcPageIdx,
                    draggedItemId = srcItemId,
                    toPageIndex = dstPageIdx,
                    targetItemId = dstItemId,
                    newFolderId = "folder_${UUID.randomUUID()}"
                ).first
            }
        },
        dockView = dockView,
        onCommitDropToDock = { origin, srcPageIdx, folderId, itemId, appKey, dockInsertIdx ->
            val dockCap = graph.store.prefs.value.gridColumns.coerceIn(4, 5)
            val maxPinned = (dockCap - if (graph.store.prefs.value.showRecentDockApp) 1 else 0).coerceAtLeast(3)
            updateLayoutWithEditUndo { cur ->
                when (origin) {
                    DragOrigin.HOME_PAGE -> cur.moveHomeItemToDock(srcPageIdx, itemId, dockInsertIdx, maxPinned)
                    DragOrigin.DOCK -> {
                        val fromIdx = cur.dock.indexOfFirst { it.id == itemId }
                        if (fromIdx >= 0) cur.moveDockItem(fromIdx, dockInsertIdx.coerceIn(0, cur.dock.lastIndex)) else cur
                    }
                    DragOrigin.FOLDER -> {
                        if (folderId != null && appKey != null) {
                            cur.moveFolderAppToDock(
                                folderId = folderId,
                                appKey = appKey,
                                dockInsertIndex = dockInsertIdx,
                                newItemId = "dock_${UUID.randomUUID()}",
                                maxDockSlots = maxPinned
                            )
                        } else cur
                    }
                    DragOrigin.DRAWER -> {
                        if (appKey != null) {
                            cur.insertNewAppToDock(
                                appKey = appKey,
                                dockInsertIndex = dockInsertIdx,
                                newItemId = "dock_${UUID.randomUUID()}",
                                maxDockSlots = maxPinned
                            )
                        } else cur
                    }
                    DragOrigin.BATCH, DragOrigin.WIDGET, DragOrigin.NEW_WIDGET -> cur
                }
            }
        },
        onCommitDockToHome = { dockItemId, dstPageIdx, dstSlotIdx, mergeTargetId ->
            val prefs = graph.store.prefs.value
            var resolvedPage = dstPageIdx
            updateLayoutWithEditUndo { cur ->
                val (movedLayout, actualDest) = cur.moveDockItemToHomeSlot(
                    dockItemId = dockItemId,
                    toPageIndex = dstPageIdx,
                    targetSlot = dstSlotIdx,
                    gridColumns = prefs.gridColumns,
                    gridRows = prefs.gridRows,
                    newPageIdProvider = { "page_${UUID.randomUUID()}" }
                )
                resolvedPage = actualDest
                if (mergeTargetId != null) {
                    movedLayout.groupItemAcrossPages(
                        fromPageIndex = actualDest,
                        draggedItemId = dockItemId,
                        toPageIndex = actualDest,
                        targetItemId = mergeTargetId,
                        newFolderId = "folder_${UUID.randomUUID()}"
                    ).first
                } else movedLayout
            }
            if (resolvedPage != dstPageIdx) postScrollToHomePage(resolvedPage)
        },
        onCommitFolderToHome = { folderId, appKey, dstPageIdx, dstSlotIdx, mergeTargetId ->
            val prefs = graph.store.prefs.value
            val newItemId = "home_${UUID.randomUUID()}"
            var resolvedPage = dstPageIdx
            updateLayoutWithEditUndo { cur ->
                val (movedLayout, actualDest) = cur.moveFolderAppToHomeSlot(
                    folderId = folderId,
                    appKey = appKey,
                    toPageIndex = dstPageIdx,
                    targetSlot = dstSlotIdx,
                    newItemId = newItemId,
                    gridColumns = prefs.gridColumns,
                    gridRows = prefs.gridRows,
                    newPageIdProvider = { "page_${UUID.randomUUID()}" }
                )
                resolvedPage = actualDest
                if (mergeTargetId != null) {
                    movedLayout.groupItemAcrossPages(
                        fromPageIndex = actualDest,
                        draggedItemId = newItemId,
                        toPageIndex = actualDest,
                        targetItemId = mergeTargetId,
                        newFolderId = "folder_${UUID.randomUUID()}"
                    ).first
                } else movedLayout
            }
            if (resolvedPage != dstPageIdx) postScrollToHomePage(resolvedPage)
        },
        onCommitDrawerToHome = { appKey, dstPageIdx, dstSlotIdx, mergeTargetId ->
            val prefs = graph.store.prefs.value
            var resolvedPage = dstPageIdx
            updateLayoutWithEditUndo { cur ->
                val (nextLayout, actualDest) = if (mergeTargetId != null) {
                    cur.groupNewAppWithHomeItem(
                        appKey = appKey,
                        toPageIndex = dstPageIdx,
                        targetItemId = mergeTargetId,
                        newFolderId = "folder_${UUID.randomUUID()}"
                    )
                } else {
                    cur.insertNewAppAtHomeSlot(
                        appKey = appKey,
                        toPageIndex = dstPageIdx,
                        targetSlot = dstSlotIdx,
                        newItemId = "home_${UUID.randomUUID()}",
                        gridColumns = prefs.gridColumns,
                        gridRows = prefs.gridRows,
                        newPageIdProvider = { "page_${UUID.randomUUID()}" }
                    )
                }
                resolvedPage = actualDest
                nextLayout
            }
            if (resolvedPage != dstPageIdx) postScrollToHomePage(resolvedPage)
        }
    ).apply {
        onDragStateChanged = { dragging, allowsDock ->
            onActiveDragAllowsDockChanged(dragging && allowsDock)
            if (dragging) {
                anchoredQuickPopup.dismissImmediate()
            } else if (transientDragPageIds.isNotEmpty()) {
                val toRelease = transientDragPageIds.toSet()
                transientDragPageIds.clear()
                graph.store.releaseProtectedEmptyPages(toRelease, owner = "drag")
            }
            onChromeChanged()
            onGestureExclusionChanged()
        }
        onDropRemove = { origin, srcPageIdx, itemId, batchIds, widgetId, folderId, appKey ->
            handleDropRemove(origin, srcPageIdx, itemId, batchIds, widgetId, folderId, appKey)
        }
        onDropAppInfo = { appKey -> graph.catalog.find(appKey)?.let { graph.appLauncher.openAppInfo(it) } }
        onDropUninstall = { appKey -> graph.catalog.find(appKey)?.let { graph.appLauncher.uninstall(it) } }
        onCommitBatchMove = { srcPageIdx, itemIds, dstPageIdx, dstSlotIdx ->
            val prefs = graph.store.prefs.value
            val idSet = itemIds.toSet()
            updateLayoutWithEditUndo { cur ->
                cur.batchMoveItemsToPage(
                    sourcePageIndex = srcPageIdx,
                    itemIds = itemIds,
                    targetPageIndex = dstPageIdx,
                    startSlot = dstSlotIdx,
                    gridColumns = prefs.gridColumns,
                    gridRows = prefs.gridRows,
                    newPageIdProvider = { "page_${UUID.randomUUID()}" }
                ).first
            }
            clearAllBatchSelections()
            val resolvedPage = graph.store.layout.value.effectivePages().indexOfFirst { p ->
                p.items.any { it.id in idSet }
            }
            if (resolvedPage >= 0 && resolvedPage != currentHomePageIndex()) {
                postScrollToHomePage(resolvedPage)
            }
        }
        onCommitBatchGroup = { srcPageIdx, itemIds, dstPageIdx, targetItemId ->
            handleCommitBatchGroup(srcPageIdx, itemIds, dstPageIdx, targetItemId)
        }
        onCommitWidgetMove = { srcPageIdx, widgetId, dstPageIdx, dstRow, dstCol ->
            val prefs = graph.store.prefs.value
            updateLayoutWithEditUndo { cur ->
                cur.moveWidgetBetweenPages(
                    fromPageIndex = srcPageIdx,
                    widgetItemId = widgetId,
                    toPageIndex = dstPageIdx,
                    targetCol = dstCol,
                    targetRow = dstRow,
                    gridColumns = prefs.gridColumns,
                    gridRows = prefs.gridRows,
                    newPageIdProvider = { "page_${UUID.randomUUID()}" }
                ).first
            }
            val resolvedPage = graph.store.layout.value.effectivePages().indexOfFirst { p ->
                p.widgets.any { it.id == widgetId }
            }
            if (resolvedPage >= 0 && resolvedPage != currentHomePageIndex()) {
                postScrollToHomePage(resolvedPage)
            }
        }
        onCommitWidgetStack = { srcPageIdx, srcWidgetId, dstPageIdx, dstWidgetId ->
            val prefs = graph.store.prefs.value
            updateLayoutWithEditUndo { cur ->
                cur.stackWidgets(
                    sourcePageIndex = srcPageIdx,
                    sourceWidgetItemId = srcWidgetId,
                    targetPageIndex = dstPageIdx,
                    targetWidgetItemId = dstWidgetId,
                    gridColumns = prefs.gridColumns,
                    gridRows = prefs.gridRows
                )
            }
            smartStackController.recordManualOverride(dstWidgetId)
            Toast.makeText(
                context,
                "Stacked widgets • swipe up or down to flip",
                Toast.LENGTH_SHORT
            ).show()
        }
        onCommitNewWidgetDrop = { info, targetPageIdx, targetRow, targetCol, colSpan, rowSpan, stackTargetId ->
            widgetCoordinator.bindNewWidgetAtPosition(
                info = info,
                targetPageIndex = targetPageIdx,
                targetRow = targetRow,
                targetCol = targetCol,
                colSpan = colSpan,
                rowSpan = rowSpan,
                stackTargetWidgetId = stackTargetId
            )
        }
    }.also { dragController = it }

    private fun postScrollToHomePage(resolvedPage: Int) {
        pager.post {
            val homeStart = if (feedPageEnabled()) 1 else 0
            val safe = resolvedPage.coerceIn(0, (currentHomePageCount() - 1).coerceAtLeast(0))
            pager.setCurrentItem(homeStart + safe, true)
        }
    }

    private fun handleDropRemove(
        origin: DragOrigin,
        srcPageIdx: Int,
        itemId: String,
        batchIds: List<String>,
        widgetId: String?,
        folderId: String?,
        appKey: com.orbit.launcher.core.AppKey?
    ) {
        when (origin) {
            DragOrigin.HOME_PAGE -> {
                updateLayoutWithEditUndo { cur ->
                    cur.withUpdatedPage(srcPageIdx) { p ->
                        p.copy(items = p.items.filterNot { it.id == itemId })
                    }
                }
            }
            DragOrigin.DOCK -> {
                updateLayoutWithEditUndo { cur ->
                    cur.copy(dock = cur.dock.filterNot { it.id == itemId })
                }
            }
            DragOrigin.FOLDER -> {
                if (folderId != null && appKey != null) {
                    updateLayoutWithEditUndo { cur ->
                        val updatedPages = cur.effectivePages().map { p ->
                            p.removeAppFromFolder(folderId, appKey, moveToHome = false)
                        }
                        val updatedDock = cur.dock.mapNotNull { item ->
                            if (item is WorkspaceItem.Folder && item.id == folderId) {
                                val remaining = item.apps.filterNot { it == appKey }
                                when {
                                    remaining.size >= 2 -> item.copy(apps = remaining)
                                    remaining.size == 1 -> WorkspaceItem.App("${item.id}_app", remaining.first())
                                    else -> null
                                }
                            } else item
                        }
                        cur.withPages(updatedPages).copy(dock = updatedDock)
                    }
                }
            }
            DragOrigin.BATCH -> {
                if (batchIds.isNotEmpty()) {
                    updateLayoutWithEditUndo { cur ->
                        cur.batchRemoveItems(srcPageIdx, batchIds.toSet())
                    }
                    clearAllBatchSelections()
                }
            }
            DragOrigin.WIDGET -> {
                if (widgetId != null) {
                    val page = graph.store.layout.value.effectivePages().getOrNull(srcPageIdx)
                    val prefs = graph.store.prefs.value
                    val rows = page?.gridRows(
                        srcPageIdx == graph.store.layout.value.primaryPageIndex(),
                        prefs.gridRows
                    ) ?: prefs.gridRows
                    val widgetItem = page?.effectiveWidgets(prefs.gridColumns.coerceIn(3, 6), rows)
                        ?.firstOrNull { it.id == widgetId }
                    if (widgetItem != null) {
                        widgetCoordinator.removeWidgetItem(srcPageIdx, widgetItem)
                    }
                }
            }
            DragOrigin.DRAWER, DragOrigin.NEW_WIDGET -> Unit
        }
    }

    private fun handleCommitBatchGroup(
        srcPageIdx: Int,
        itemIds: List<String>,
        dstPageIdx: Int,
        targetItemId: String
    ) {
        updateLayoutWithEditUndo { cur ->
            val pages = cur.effectivePages()
            val srcPage = pages.getOrNull(srcPageIdx) ?: return@updateLayoutWithEditUndo cur
            val dstPage = pages.getOrNull(dstPageIdx) ?: return@updateLayoutWithEditUndo cur
            val movedKeys = itemIds.mapNotNull { id -> srcPage.items.firstOrNull { it.id == id } }
                .flatMap {
                    when (it) {
                        is WorkspaceItem.App -> listOf(it.key)
                        is WorkspaceItem.Folder -> it.apps
                        is WorkspaceItem.Shortcut -> emptyList()
                    }
                }.distinct()
            if (movedKeys.isEmpty()) return@updateLayoutWithEditUndo cur
            val dstIdx = dstPage.items.indexOfFirst { it.id == targetItemId }
            if (dstIdx < 0) return@updateLayoutWithEditUndo cur
            val target = dstPage.items[dstIdx]
            val mergedFolder: WorkspaceItem.Folder = when (target) {
                is WorkspaceItem.App -> WorkspaceItem.Folder(
                    id = "folder_${UUID.randomUUID()}",
                    title = context.getString(R.string.ws_folder),
                    apps = (listOf(target.key) + movedKeys).distinct(),
                    slot = target.slot
                )
                is WorkspaceItem.Folder -> target.copy(apps = (target.apps + movedKeys).distinct())
                is WorkspaceItem.Shortcut -> return@updateLayoutWithEditUndo cur
            }
            val idSet = itemIds.toSet()
            val updatedPages = pages.mapIndexed { idx, p ->
                when (idx) {
                    srcPageIdx -> {
                        val stripped = p.items.filterNot { it.id in idSet && it !is WorkspaceItem.Shortcut }
                        if (srcPageIdx == dstPageIdx) {
                            stripped.map { if (it.id == targetItemId) mergedFolder else it }
                                .let { p.copy(items = it) }
                        } else {
                            p.copy(items = stripped)
                        }
                    }
                    dstPageIdx -> p.copy(items = p.items.map { if (it.id == targetItemId) mergedFolder else it })
                    else -> p
                }
            }
            cur.withPages(updatedPages)
        }
        clearAllBatchSelections()
    }
}
