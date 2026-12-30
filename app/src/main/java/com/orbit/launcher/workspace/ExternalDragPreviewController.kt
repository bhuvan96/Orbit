package com.orbit.launcher.workspace

import com.orbit.launcher.ui.dp
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.core.DragCellZone
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.HomeDragMath
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SpatialReflowEngine
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.widgets.WidgetStackView
import kotlin.math.roundToInt

data class WidgetDragDropTarget(
    val row: Int,
    val col: Int,
    val colSpan: Int,
    val rowSpan: Int,
    val stackTargetWidgetId: String? = null
)

/**
 * Encapsulates external drag hover silhouettes, strict 220ms hold-to-group folder ring
 * commitment, snappy neighbor displacement previews, live widget auto-parting, widget-stack halos,
 * and retargetable 120Hz spring motion inside the Home card's exact coordinate space.
 */
internal class ExternalDragPreviewController(
    private val hostView: View,
    val dropHighlightView: DropLandingView,
    private val unifiedGrid: HomeCellGrid,
    private val currentColsProvider: () -> Int,
    private val currentRowsProvider: () -> Int,
    private val currentCapacityProvider: () -> Int,
    private val currentBlockedSlotsProvider: () -> Set<Int>,
    private val renderedItemsProvider: () -> List<WorkspaceItem>,
    private val renderedSlotsProvider: () -> List<Int>,
    private val renderedTilesProvider: () -> List<IconTileView>,
    private val slotToRenderedIndexProvider: () -> Map<Int, Int>,
    private val widgetsProvider: () -> List<HomeWidgetItem>,
    private val largeFoldersProvider: () -> List<WorkspaceItem.Folder>,
    private val widgetViewsProvider: () -> Map<String, WidgetStackView>,
    private val itemDisplayNameProvider: (WorkspaceItem) -> String,
    private val paletteProvider: () -> OrbitPalette,
    private val isEditModeProvider: () -> Boolean,
    private val externalHiddenItemIdProvider: () -> String?,
    private val expectedTileAlpha: (WorkspaceItem) -> Float,
    private val setDragStatusText: (String?) -> Unit,
    private val onMergePreviewChanged: (Boolean) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val localPt = FloatArray(2)

    private var extCellRects: List<DragSlotRect> = emptyList()
    private var extCellRectsKey: String = ""
    private var lastPartedKey: String = ""
    private var extHoveredCell = -1
    private var extHoveredMerge = false
    private var extMergeCandidateCell = -1
    private var extMergeSourceId = ""
    private var extDropTarget: ExternalDropTarget? = null
    private var lastWidgetDropTarget: WidgetDragDropTarget? = null
    private var hoveredStackWidgetId: String? = null
    private var pendingDisplaceSlot = -1
    private var pendingDisplaceIsSamePage = false
    private var lastHighlightKey: String? = null

    private var mergeRingAnimator: ValueAnimator? = null
    private var mergeRingTile: IconTileView? = null

    private val extDisplaceDwellRunnable = Runnable { applyPendingDisplacePreview() }

    fun applyPalette(palette: OrbitPalette) {
        dropHighlightView.applyPalette(palette)
    }

    fun setDragSilhouette(bitmap: Bitmap?, isMultiCell: Boolean) {
        dropHighlightView.setSilhouette(bitmap, isMultiCell)
    }

    private fun ensureCellRects(): List<DragSlotRect> {
        val cols = currentColsProvider()
        val capacity = currentCapacityProvider()
        val key = "${hostView.width}|${hostView.height}|$cols|$capacity|${unifiedGrid.width}|${unifiedGrid.height}|${unifiedGrid.top}"
        if (extCellRects.isNotEmpty() && extCellRectsKey == key) {
            return extCellRects
        }
        val fallbackGridW = (hostView.width - hostView.dp(20)).coerceAtLeast(hostView.dp(200)).toFloat()
        val out = ArrayList<DragSlotRect>(capacity)
        for (slot in 0 until capacity) {
            val row = slot / cols
            val col = slot % cols
            out += unifiedGrid.cellRectInAncestor(row, col, hostView, fallbackGridW)
        }
        extCellRects = out
        extCellRectsKey = key
        return out
    }

    fun getCellWindowTopLeft(slotIndex: Int): Pair<Float, Float>? {
        val rect = ensureCellRects().getOrNull(slotIndex) ?: return null
        return HomeCellGrid.mapLocalPointToWindow(hostView, rect.left, rect.top)
    }

    fun getSpanWindowTopLeft(row: Int, col: Int): Pair<Float, Float>? {
        val cols = currentColsProvider().coerceAtLeast(1)
        val slot = (row * cols + col).coerceIn(0, (currentCapacityProvider() - 1).coerceAtLeast(0))
        return getCellWindowTopLeft(slot)
    }

    fun peekDropTarget(): ExternalDropTarget? = extDropTarget

    fun peekWidgetDropTarget(): WidgetDragDropTarget? = lastWidgetDropTarget

    fun hideDropHighlightOnly() {
        dropHighlightView.visibility = View.GONE
        lastHighlightKey = null
    }

    /**
     * Drives live app auto-parting preview around any multi-cell footprint (used both during
     * live widget dragging and inside WidgetPlacementOverlay box move/resize).
     */
    fun applyPartingForSpan(
        row: Int,
        col: Int,
        colSpan: Int,
        rowSpan: Int,
        excludeWidgetId: String? = null,
        excludeFolderId: String? = null
    ) {
        val partedKey = "$row|$col|$colSpan|$rowSpan|${excludeWidgetId.orEmpty()}|${excludeFolderId.orEmpty()}"
        if (partedKey == lastPartedKey) return
        val cols = currentColsProvider().coerceAtLeast(1)
        val rows = currentRowsProvider().coerceAtLeast(1)
        val cells = ensureCellRects()
        if (cells.isEmpty()) return
        lastPartedKey = partedKey

        val movingSpanSlots = HashSet<Int>(colSpan * rowSpan)
        for (r in row until (row + rowSpan).coerceAtMost(rows)) {
            for (c in col until (col + colSpan).coerceAtMost(cols)) {
                movingSpanSlots += r * cols + c
            }
        }
        val otherBlocked = HashSet<Int>()
        for (w in widgetsProvider()) {
            if (w.id == excludeWidgetId) continue
            for (r in w.row until (w.row + w.rowSpan).coerceAtMost(rows)) {
                for (c in w.col until (w.col + w.colSpan).coerceAtMost(cols)) {
                    otherBlocked += r * cols + c
                }
            }
        }
        for (f in largeFoldersProvider()) {
            if (f.id == excludeFolderId || !f.isLargeFolder || f.slot < 0) continue
            otherBlocked += SpatialReflowEngine.folderOccupiedSlots(f.slot, f.spanCols, f.spanRows, cols, rows)
        }
        val renderedItems = renderedItemsProvider()
        val renderedSlots = renderedSlotsProvider()
        val occupiedBySlot = HashMap<Int, String>(renderedItems.size)
        for (i in renderedItems.indices) {
            occupiedBySlot[renderedSlots[i]] = renderedItems[i].id
        }
        val shifted = SpatialReflowEngine.computePartingPreviewShifts(
            occupiedSlots = occupiedBySlot,
            footprintSlots = movingSpanSlots,
            otherBlockedSlots = otherBlocked,
            capacity = cols * rows
        )
        animateTilesToTargetCells(shifted, sourceItemId = "", cells = cells)
    }

    fun updateWidgetDragPreview(
        probeWindowX: Float,
        probeWindowY: Float,
        colSpan: Int,
        rowSpan: Int,
        sourceWidgetId: String?,
        allowStacking: Boolean = true,
        statusText: String? = null,
        excludeFolderId: String? = null
    ): WidgetDragDropTarget? {
        HomeCellGrid.mapWindowPointToLocal(hostView, probeWindowX, probeWindowY, localPt)
        val localX = localPt[0]
        val localY = localPt[1]

        val cols = currentColsProvider().coerceAtLeast(1)
        val rows = currentRowsProvider().coerceAtLeast(1)
        val safeColSpan = colSpan.coerceIn(1, cols)
        val safeRowSpan = rowSpan.coerceIn(1, rows)

        val cells = ensureCellRects()
        if (cells.isEmpty()) return null

        val firstCell = cells.first()
        val lastCell = cells.last()
        val gridW = (lastCell.right - firstCell.left).coerceAtLeast(1f)
        val gridH = (lastCell.bottom - firstCell.top).coerceAtLeast(1f)
        val cellW = gridW / cols
        val cellH = gridH / rows

        val relX = localX - firstCell.left
        val relY = localY - firstCell.top
        val centerColFloat = relX / cellW - safeColSpan * 0.5f
        val centerRowFloat = relY / cellH - safeRowSpan * 0.5f
        val targetCol = centerColFloat.roundToInt().coerceIn(0, (cols - safeColSpan).coerceAtLeast(0))
        val targetRow = centerRowFloat.roundToInt().coerceIn(0, (rows - safeRowSpan).coerceAtLeast(0))

        // Check overlap with existing widgets to support iOS-style drag-to-stack auto-stacking
        val palette = paletteProvider()
        val wViews = widgetViewsProvider()
        var bestStackTarget: HomeWidgetItem? = null
        if (allowStacking) {
            val dragLeft = localX - safeColSpan * cellW * 0.5f
            val dragTop = localY - safeRowSpan * cellH * 0.5f
            val dragRight = dragLeft + safeColSpan * cellW
            val dragBottom = dragTop + safeRowSpan * cellH

            var bestOverlap = 0f
            for (existing in widgetsProvider()) {
                if (existing.id == sourceWidgetId) continue
                val tlSlot = (existing.row * cols + existing.col).coerceIn(0, cells.lastIndex)
                val brRow = (existing.row + existing.rowSpan - 1).coerceIn(0, rows - 1)
                val brCol = (existing.col + existing.colSpan - 1).coerceIn(0, cols - 1)
                val brSlot = (brRow * cols + brCol).coerceIn(0, cells.lastIndex)
                val rTl = cells[tlSlot]
                val rBr = cells[brSlot]
                val overlap = SpatialReflowEngine.computeRectOverlapFraction(
                    a = DragSlotRect(dragLeft, dragTop, dragRight, dragBottom),
                    b = DragSlotRect(rTl.left, rTl.top, rBr.right, rBr.bottom)
                )
                if (SpatialReflowEngine.shouldTriggerWidgetStack(overlap) && overlap > bestOverlap) {
                    bestOverlap = overlap
                    bestStackTarget = existing
                }
            }
        }

        if (bestStackTarget != null) {
            if (hoveredStackWidgetId != bestStackTarget.id) {
                hoveredStackWidgetId?.let { prev -> wViews[prev]?.setStackDropHighlight(false, palette) }
                hoveredStackWidgetId = bestStackTarget.id
                wViews[bestStackTarget.id]?.setStackDropHighlight(true, palette)
                OrbitUi.haptic(hostView, HapticFeedbackConstants.LONG_PRESS)
            }
            hideDropHighlightOnly()
            resetTilePreviewPositions()
            setDragStatusText("Release to stack widgets")
            val target = WidgetDragDropTarget(
                row = bestStackTarget.row,
                col = bestStackTarget.col,
                colSpan = bestStackTarget.colSpan,
                rowSpan = bestStackTarget.rowSpan,
                stackTargetWidgetId = bestStackTarget.id
            )
            lastWidgetDropTarget = target
            return target
        }

        if (hoveredStackWidgetId != null) {
            wViews[hoveredStackWidgetId]?.setStackDropHighlight(false, palette)
            hoveredStackWidgetId = null
        }

        var resolvedRow = targetRow
        var resolvedCol = targetCol
        if (!allowStacking) {
            val hardBlocked = HashSet<Int>()
            for (w in widgetsProvider()) {
                for (r in w.row until (w.row + w.rowSpan).coerceAtMost(rows)) {
                    for (c in w.col until (w.col + w.colSpan).coerceAtMost(cols)) {
                        hardBlocked += r * cols + c
                    }
                }
            }
            for (f in largeFoldersProvider()) {
                if (f.id == excludeFolderId || !f.isLargeFolder || f.slot < 0) continue
                hardBlocked += SpatialReflowEngine.folderOccupiedSlots(f.slot, f.spanCols, f.spanRows, cols, rows)
            }
            val anchorSlot = SpatialReflowEngine.findBestLargeFolderAnchor(
                preferredSlot = targetRow * cols + targetCol,
                widgetBlockedSlots = hardBlocked,
                occupiedItemSlots = emptySet(),
                cols = cols,
                rows = rows,
                spanCols = safeColSpan,
                spanRows = safeRowSpan
            )
            if (anchorSlot == null) {
                hideDropHighlightOnly()
                resetTilePreviewPositions()
                setDragStatusText("No ${safeColSpan}×${safeRowSpan} space free")
                lastWidgetDropTarget = null
                extDropTarget = null
                return null
            }
            resolvedRow = anchorSlot / cols
            resolvedCol = anchorSlot % cols
            extDropTarget = ExternalDropTarget(slotIndex = anchorSlot, isMerge = false, targetItemId = null)
        }

        val tlSlot = (resolvedRow * cols + resolvedCol).coerceIn(0, cells.lastIndex)
        val brSlot = (((resolvedRow + safeRowSpan - 1) * cols) + (resolvedCol + safeColSpan - 1)).coerceIn(0, cells.lastIndex)
        val spanRect = DragSlotRect(
            left = cells[tlSlot].left,
            top = cells[tlSlot].top,
            right = cells[brSlot].right,
            bottom = cells[brSlot].bottom
        )
        if (lastWidgetDropTarget?.row != resolvedRow || lastWidgetDropTarget?.col != resolvedCol || lastWidgetDropTarget?.stackTargetWidgetId != null) {
            OrbitUi.haptic(hostView, HapticFeedbackConstants.CLOCK_TICK)
        }
        showDropHighlight(spanRect)
        applyPartingForSpan(
            row = resolvedRow,
            col = resolvedCol,
            colSpan = safeColSpan,
            rowSpan = safeRowSpan,
            excludeWidgetId = sourceWidgetId,
            excludeFolderId = excludeFolderId
        )
        setDragStatusText(statusText ?: "Release to place ${safeColSpan}×${safeRowSpan} widget")
        val target = WidgetDragDropTarget(
            row = resolvedRow,
            col = resolvedCol,
            colSpan = safeColSpan,
            rowSpan = safeRowSpan,
            stackTargetWidgetId = null
        )
        lastWidgetDropTarget = target
        return target
    }

    fun updateDrag(
        probeWindowX: Float,
        probeWindowY: Float,
        isSamePage: Boolean,
        sourceItemId: String,
        pointerSpeedDpPerSec: Float = 0f,
        isFinalDrop: Boolean = false,
        allowMerge: Boolean = true
    ) {
        HomeCellGrid.mapWindowPointToLocal(hostView, probeWindowX, probeWindowY, localPt)
        val localX = localPt[0]
        val localY = localPt[1]

        val cells = ensureCellRects()
        extMergeSourceId = sourceItemId
        if (cells.isEmpty()) {
            extDropTarget = ExternalDropTarget(slotIndex = 0, isMerge = false, targetItemId = null)
            return
        }

        val currentBlockedSlots = currentBlockedSlotsProvider()
        val currentCapacity = currentCapacityProvider()
        val slotToRenderedIndex = slotToRenderedIndexProvider()
        val renderedItems = renderedItemsProvider()

        val nearestCell = HomeDragMath.findNearestSlot(localX, localY, cells, hostView.dp(72).toFloat(), currentBlockedSlots)
        if (nearestCell < 0) {
            mainHandler.removeCallbacks(extDisplaceDwellRunnable)
            pendingDisplaceSlot = -1
            disarmExternalMerge()
            hideDropHighlightOnly()
            extHoveredCell = -1
            resetTilePreviewPositions()
            extDropTarget = if (!isSamePage) {
                val firstFree = (0 until currentCapacity).firstOrNull {
                    it !in currentBlockedSlots && !slotToRenderedIndex.containsKey(it)
                } ?: (0 until currentCapacity).lastOrNull { it !in currentBlockedSlots } ?: 0
                ExternalDropTarget(slotIndex = firstFree, isMerge = false, targetItemId = null)
            } else {
                null
            }
            setDragStatusText(null)
            return
        }

        val cellRect = cells[nearestCell]
        val occRenderedIdx = slotToRenderedIndex[nearestCell]
        val occItem = if (occRenderedIdx != null) renderedItems.getOrNull(occRenderedIdx) else null
        val isOccupiedByOther = occItem != null && occItem.id != sourceItemId
        val canMergeWithOcc = allowMerge && isOccupiedByOther && occItem !is WorkspaceItem.Shortcut
        val activelyTrackingMergeOnCell = (extHoveredMerge || extMergeCandidateCell == nearestCell) && extHoveredCell == nearestCell
        val rawZone = HomeDragMath.classifyCellZone(
            x = localX,
            y = localY,
            slot = cellRect,
            isOccupiedByOther = isOccupiedByOther,
            currentlyMergingSameCell = activelyTrackingMergeOnCell
        )
        val zone = if (rawZone == DragCellZone.MERGE_CORE && !canMergeWithOcc) {
            DragCellZone.DISPLACE_EDGE
        } else {
            rawZone
        }

        // During rapid flick-across movement, keep the instant silhouette tracking smoothly
        // without triggering neighbor thrashing or accidental folder merges.
        if (!isFinalDrop &&
            HomeDragMath.shouldDeferReflowForSpeed(pointerSpeedDpPerSec) &&
            zone != DragCellZone.EMPTY_SLOT
        ) {
            mainHandler.removeCallbacks(extDisplaceDwellRunnable)
            pendingDisplaceSlot = -1
            if (extHoveredCell != nearestCell || !extHoveredMerge) {
                disarmExternalMerge()
            }
            extHoveredCell = nearestCell
            showDropHighlight(cellRect)
            // Strict gate: never commit isMerge during a fast pass unless already armed on this cell
            extDropTarget = if (extHoveredMerge && extHoveredCell == nearestCell && canMergeWithOcc) {
                ExternalDropTarget(slotIndex = nearestCell, isMerge = true, targetItemId = occItem.id)
            } else {
                ExternalDropTarget(slotIndex = nearestCell, isMerge = false, targetItemId = null)
            }
            return
        }

        when (zone) {
            DragCellZone.EMPTY_SLOT, DragCellZone.NONE -> {
                mainHandler.removeCallbacks(extDisplaceDwellRunnable)
                pendingDisplaceSlot = -1
                if (extHoveredMerge || extMergeCandidateCell >= 0) disarmExternalMerge()

                if (nearestCell != extHoveredCell || extDropTarget?.isMerge != false) {
                    OrbitUi.haptic(hostView, HapticFeedbackConstants.CLOCK_TICK)
                }
                extHoveredCell = nearestCell
                showDropHighlight(cellRect)
                resetTilePreviewPositions()
                setDragStatusText("Release to place here")
                extDropTarget = ExternalDropTarget(
                    slotIndex = nearestCell,
                    isMerge = false,
                    targetItemId = null
                )
            }

            DragCellZone.MERGE_CORE -> {
                mainHandler.removeCallbacks(extDisplaceDwellRunnable)
                pendingDisplaceSlot = -1
                if (extHoveredMerge && extHoveredCell == nearestCell) {
                    // Already committed after the hold ring filled
                    extDropTarget = ExternalDropTarget(
                        slotIndex = nearestCell,
                        isMerge = true,
                        targetItemId = occItem!!.id
                    )
                    return
                }
                if (extHoveredCell != nearestCell && (extHoveredMerge || extMergeCandidateCell >= 0)) {
                    disarmExternalMerge()
                }
                extHoveredCell = nearestCell
                val targetItem = occItem!!

                if (isFinalDrop) {
                    if (HomeDragMath.shouldCommitMergeOnFinalDrop(
                            zone = zone,
                            alreadyArmedOnSameCell = extHoveredMerge && extHoveredCell == nearestCell,
                            canMergeWithOcc = canMergeWithOcc
                        )
                    ) {
                        cancelMergeRingAnimator()
                        extHoveredMerge = true
                        extMergeCandidateCell = nearestCell
                        hideDropHighlightOnly()
                        resetTilePreviewPositions()
                        extDropTarget = ExternalDropTarget(
                            slotIndex = nearestCell,
                            isMerge = true,
                            targetItemId = targetItem.id
                        )
                        return
                    }
                    cancelMergeRingAnimator()
                    extMergeCandidateCell = -1
                    extDropTarget = ExternalDropTarget(
                        slotIndex = nearestCell,
                        isMerge = false,
                        targetItemId = null
                    )
                    pendingDisplaceSlot = nearestCell
                    pendingDisplaceIsSamePage = isSamePage
                    applyPendingDisplacePreview()
                    return
                }

                // Pull target tile right back under the dragged icon if edge-approach started parting it
                resetTilePreviewPositions()
                // Ring is filling: keep drop target safely set to non-merge displace until ring finishes
                extDropTarget = ExternalDropTarget(
                    slotIndex = nearestCell,
                    isMerge = false,
                    targetItemId = null
                )
                hideDropHighlightOnly()
                setDragStatusText("Hold to group with ${itemDisplayHint(targetItem)}…")
                if (extMergeCandidateCell != nearestCell) {
                    startMergeHoldRing(nearestCell)
                }
            }

            DragCellZone.DISPLACE_EDGE -> {
                if (isFinalDrop && HomeDragMath.shouldCommitMergeOnFinalDrop(
                        zone = zone,
                        alreadyArmedOnSameCell = extHoveredMerge && extHoveredCell == nearestCell,
                        canMergeWithOcc = canMergeWithOcc
                    )
                ) {
                    // Preserve an already-armed merge on the same cell against slight thumb-lift roll
                    extDropTarget = ExternalDropTarget(
                        slotIndex = nearestCell,
                        isMerge = true,
                        targetItemId = occItem!!.id
                    )
                    return
                }
                if (extHoveredMerge || extMergeCandidateCell >= 0) disarmExternalMerge()

                extHoveredCell = nearestCell
                showDropHighlight(cellRect)
                setDragStatusText("Release to place here")
                extDropTarget = ExternalDropTarget(
                    slotIndex = nearestCell,
                    isMerge = false,
                    targetItemId = null
                )
                if (isFinalDrop) {
                    mainHandler.removeCallbacks(extDisplaceDwellRunnable)
                    pendingDisplaceSlot = nearestCell
                    pendingDisplaceIsSamePage = isSamePage
                    applyPendingDisplacePreview()
                } else if (pendingDisplaceSlot != nearestCell) {
                    mainHandler.removeCallbacks(extDisplaceDwellRunnable)
                    pendingDisplaceSlot = nearestCell
                    pendingDisplaceIsSamePage = isSamePage
                    mainHandler.postDelayed(extDisplaceDwellRunnable, HomeDragMath.DISPLACE_DWELL_MS)
                }
            }
        }
    }

    private fun startMergeHoldRing(cellIndex: Int) {
        cancelMergeRingAnimator()
        val rIdx = slotToRenderedIndexProvider()[cellIndex] ?: return
        val tile = renderedTilesProvider().getOrNull(rIdx) ?: return
        extMergeCandidateCell = cellIndex
        mergeRingTile = tile
        val palette = paletteProvider()
        tile.setMergeHoldProgress(0.04f, palette)

        val anim = ValueAnimator.ofFloat(0.04f, 1f).apply {
            duration = HomeDragMath.MERGE_HOLD_RING_MS
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                if (extMergeCandidateCell != cellIndex) return@addUpdateListener
                val p = va.animatedValue as Float
                tile.setMergeHoldProgress(p, paletteProvider())
            }
            addListener(object : AnimatorListenerAdapter() {
                private var wasCanceled = false
                override fun onAnimationCancel(animation: Animator) {
                    wasCanceled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (!wasCanceled && extMergeCandidateCell == cellIndex) {
                        armExternalMergeIfValid()
                    }
                }
            })
        }
        mergeRingAnimator = anim
        anim.start()
    }

    private fun cancelMergeRingAnimator() {
        mergeRingAnimator?.cancel()
        mergeRingAnimator = null
        mergeRingTile?.setMergeHoldProgress(0f, paletteProvider())
        mergeRingTile = null
    }

    private fun applyPendingDisplacePreview() {
        val targetSlot = pendingDisplaceSlot
        val cells = extCellRects
        if (targetSlot < 0 || targetSlot >= cells.size) return

        val renderedItems = renderedItemsProvider()
        val renderedSlots = renderedSlotsProvider()
        val occupiedIdBySlot = HashMap<Int, String>(renderedItems.size)
        for (i in renderedItems.indices) {
            occupiedIdBySlot[renderedSlots[i]] = renderedItems[i].id
        }
        val shiftedTargets = HomeDragMath.computeCellDropPreviewShifts(
            occupiedSlots = occupiedIdBySlot,
            movingItemId = if (pendingDisplaceIsSamePage) extMergeSourceId else null,
            targetSlot = targetSlot,
            capacity = currentCapacityProvider(),
            blockedSlots = currentBlockedSlotsProvider()
        )
        OrbitUi.haptic(hostView, HapticFeedbackConstants.CLOCK_TICK)
        animateTilesToTargetCells(shiftedTargets, extMergeSourceId, cells)
    }

    private fun itemDisplayHint(item: WorkspaceItem): String {
        val resolved = itemDisplayNameProvider(item).trim()
        if (resolved.isNotEmpty()) return resolved
        return when (item) {
            is WorkspaceItem.Folder -> item.title
            is WorkspaceItem.App -> "app"
            is WorkspaceItem.Shortcut -> item.label
        }
    }

    private fun showDropHighlight(cellRect: DragSlotRect) {
        val inset = hostView.dp(2).toFloat()
        val w = (cellRect.width - inset * 2).roundToInt().coerceAtLeast(1)
        val h = (cellRect.height - inset * 2).roundToInt().coerceAtLeast(1)
        val targetX = cellRect.left + inset
        val targetY = cellRect.top + inset
        val nextKey = "${targetX.roundToInt()}|${targetY.roundToInt()}|$w|$h"

        if (dropHighlightView.visibility == View.VISIBLE && lastHighlightKey == nextKey) {
            return
        }
        lastHighlightKey = nextKey

        val lp = dropHighlightView.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            dropHighlightView.layoutParams = lp
        }

        if (dropHighlightView.visibility != View.VISIBLE) {
            SpringPhysics.cancel(dropHighlightView, DynamicAnimation.TRANSLATION_X)
            SpringPhysics.cancel(dropHighlightView, DynamicAnimation.TRANSLATION_Y)
            dropHighlightView.translationX = targetX
            dropHighlightView.translationY = targetY
            dropHighlightView.visibility = View.VISIBLE
        } else {
            SpringPhysics.animateRetargetable(
                view = dropHighlightView,
                property = DynamicAnimation.TRANSLATION_X,
                target = targetX,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = 1650f
            )
            SpringPhysics.animateRetargetable(
                view = dropHighlightView,
                property = DynamicAnimation.TRANSLATION_Y,
                target = targetY,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = 1650f
            )
        }
    }

    fun consumeDropTarget(): ExternalDropTarget? {
        val target = extDropTarget
        clearPreview()
        return target
    }

    fun clearPreview(keepSilhouette: Boolean = false) {
        cancelMergeRingAnimator()
        mainHandler.removeCallbacks(extDisplaceDwellRunnable)
        pendingDisplaceSlot = -1
        hideDropHighlightOnly()
        if (!keepSilhouette) {
            dropHighlightView.clearSilhouette()
        }
        onMergePreviewChanged(false)
        val palette = paletteProvider()
        hoveredStackWidgetId?.let { id ->
            widgetViewsProvider()[id]?.setStackDropHighlight(false, palette)
        }
        hoveredStackWidgetId = null
        lastWidgetDropTarget = null

        val renderedTiles = renderedTilesProvider()
        val renderedItems = renderedItemsProvider()
        val hiddenId = externalHiddenItemIdProvider()
        for (i in renderedTiles.indices) {
            val child = renderedTiles[i]
            child.animate().cancel()
            child.setMergeHighlight(false, palette)
            SpringPhysics.cancel(child, DynamicAnimation.TRANSLATION_X)
            SpringPhysics.cancel(child, DynamicAnimation.TRANSLATION_Y)
            SpringPhysics.cancel(child, DynamicAnimation.SCALE_X)
            SpringPhysics.cancel(child, DynamicAnimation.SCALE_Y)
            child.translationX = 0f
            child.translationY = 0f
            child.scaleX = 1f
            child.scaleY = 1f
            val item = renderedItems.getOrNull(i)
            if (item != null && item.id != hiddenId) {
                child.alpha = expectedTileAlpha(item)
            }
        }
        extHoveredCell = -1
        extHoveredMerge = false
        extMergeCandidateCell = -1
        extCellRects = emptyList()
        extCellRectsKey = ""
        lastPartedKey = ""
        extDropTarget = null
        if (isEditModeProvider()) {
            setDragStatusText(null)
        }
    }

    private fun armExternalMergeIfValid() {
        val candCell = extMergeCandidateCell
        val rIdx = slotToRenderedIndexProvider()[candCell] ?: return
        val targetItem = renderedItemsProvider().getOrNull(rIdx) ?: return
        val targetTile = renderedTilesProvider().getOrNull(rIdx) ?: return
        if (targetItem.id == extMergeSourceId) return

        extHoveredMerge = true
        extHoveredCell = candCell
        hideDropHighlightOnly()
        resetTilePreviewPositions()
        targetTile.setMergeHighlight(true, paletteProvider())
        onMergePreviewChanged(true)
        OrbitUi.haptic(hostView, HapticFeedbackConstants.LONG_PRESS)
        setDragStatusText("Release to group with ${itemDisplayHint(targetItem)}")
        extDropTarget = ExternalDropTarget(
            slotIndex = candCell,
            isMerge = true,
            targetItemId = targetItem.id
        )
    }

    private fun disarmExternalMerge() {
        cancelMergeRingAnimator()
        val prevIdx = slotToRenderedIndexProvider()[extHoveredCell]
        if (prevIdx != null) {
            renderedTilesProvider().getOrNull(prevIdx)?.setMergeHighlight(false, paletteProvider())
        }
        if (extHoveredMerge) {
            onMergePreviewChanged(false)
        }
        extHoveredMerge = false
        extMergeCandidateCell = -1
        if (isEditModeProvider()) {
            setDragStatusText(null)
        }
    }

    fun resetPartingPreview() {
        resetTilePreviewPositions()
    }

    private fun resetTilePreviewPositions() {
        lastPartedKey = ""
        val renderedTiles = renderedTilesProvider()
        for (i in renderedTiles.indices) {
            val child = renderedTiles[i]
            if (child.translationX != 0f || child.translationY != 0f) {
                SpringPhysics.animateRetargetable(
                    view = child,
                    property = DynamicAnimation.TRANSLATION_X,
                    target = 0f,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 1100f
                )
                SpringPhysics.animateRetargetable(
                    view = child,
                    property = DynamicAnimation.TRANSLATION_Y,
                    target = 0f,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 1100f
                )
            }
        }
    }

    private fun animateTilesToTargetCells(
        targetCellByItemId: Map<String, Int>,
        sourceItemId: String,
        cells: List<DragSlotRect>
    ) {
        val renderedItems = renderedItemsProvider()
        val renderedSlots = renderedSlotsProvider()
        val renderedTiles = renderedTilesProvider()
        for (i in renderedItems.indices) {
            val item = renderedItems[i]
            if (item.id == sourceItemId) continue
            val origSlot = renderedSlots[i]
            val targetSlot = targetCellByItemId[item.id] ?: origSlot
            val origRect = cells.getOrNull(origSlot) ?: continue
            val targetRect = cells.getOrNull(targetSlot) ?: origRect
            val tx = targetRect.left - origRect.left
            val ty = targetRect.top - origRect.top
            val child = renderedTiles[i]
            if (child.translationX != tx || child.translationY != ty) {
                SpringPhysics.animateRetargetable(
                    view = child,
                    property = DynamicAnimation.TRANSLATION_X,
                    target = tx,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 1100f
                )
                SpringPhysics.animateRetargetable(
                    view = child,
                    property = DynamicAnimation.TRANSLATION_Y,
                    target = ty,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 1100f
                )
            }
        }
    }

    fun detach() {
        cancelMergeRingAnimator()
        mainHandler.removeCallbacks(extDisplaceDwellRunnable)
    }

}
