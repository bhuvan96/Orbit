package com.orbit.launcher.workspace

import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.core.DragCellZone
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.HomeDragMath
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WorkspaceItem
import kotlin.math.roundToInt

/**
 * Encapsulates external drag hover highlights, folder-merge arming dwell timer,
 * delayed neighbor displacement previews, and spring-back cleanup for HomeCockpitView.
 */
internal class ExternalDragPreviewController(
    private val hostView: View,
    val dropHighlightView: View,
    private val unifiedGrid: HomeCellGrid,
    private val currentColsProvider: () -> Int,
    private val currentCapacityProvider: () -> Int,
    private val currentBlockedSlotsProvider: () -> Set<Int>,
    private val renderedItemsProvider: () -> List<WorkspaceItem>,
    private val renderedSlotsProvider: () -> List<Int>,
    private val renderedTilesProvider: () -> List<IconTileView>,
    private val slotToRenderedIndexProvider: () -> Map<Int, Int>,
    private val paletteProvider: () -> OrbitPalette,
    private val isEditModeProvider: () -> Boolean,
    private val externalHiddenItemIdProvider: () -> String?,
    private val expectedTileAlpha: (WorkspaceItem) -> Float,
    private val setDragStatusText: (String?) -> Unit,
    private val onMergePreviewChanged: (Boolean) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val winLoc = IntArray(2)

    private var extCellRects: List<DragSlotRect> = emptyList()
    private var extHoveredCell = -1
    private var extHoveredMerge = false
    private var extMergeCandidateCell = -1
    private var extMergeSourceId = ""
    private var extDropTarget: ExternalDropTarget? = null
    private var pendingDisplaceSlot = -1
    private var pendingDisplaceIsSamePage = false

    private val extMergeArmRunnable = Runnable { armExternalMergeIfValid() }
    private val extDisplaceDwellRunnable = Runnable { applyPendingDisplacePreview() }

    fun applyPalette(palette: OrbitPalette) {
        dropHighlightView.background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor((0x1E shl 24) or (palette.primary and 0x00FFFFFF))
            setStroke(dp(2), (0xAA shl 24) or (palette.primary and 0x00FFFFFF))
        }
    }

    private fun buildAllCellRects(): List<DragSlotRect> {
        val fallbackGridW = (hostView.width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        val cols = currentColsProvider()
        val capacity = currentCapacityProvider()
        val out = ArrayList<DragSlotRect>(capacity)
        for (slot in 0 until capacity) {
            val row = slot / cols
            val col = slot % cols
            out += unifiedGrid.cellRectInAncestor(row, col, hostView, fallbackGridW)
        }
        return out
    }

    fun getCellWindowTopLeft(slotIndex: Int): Pair<Float, Float>? {
        val rect = extCellRects.getOrNull(slotIndex) ?: buildAllCellRects().getOrNull(slotIndex) ?: return null
        hostView.getLocationInWindow(winLoc)
        return (winLoc[0] + rect.left) to (winLoc[1] + rect.top)
    }

    fun peekDropTarget(): ExternalDropTarget? = extDropTarget

    fun hideDropHighlightOnly() {
        dropHighlightView.visibility = View.GONE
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
        hostView.getLocationInWindow(winLoc)
        val localX = probeWindowX - winLoc[0]
        val localY = probeWindowY - winLoc[1]

        val cells = buildAllCellRects()
        extCellRects = cells
        extMergeSourceId = sourceItemId
        if (cells.isEmpty()) {
            extDropTarget = ExternalDropTarget(slotIndex = 0, isMerge = false, targetItemId = null)
            return
        }

        val currentBlockedSlots = currentBlockedSlotsProvider()
        val currentCapacity = currentCapacityProvider()
        val slotToRenderedIndex = slotToRenderedIndexProvider()
        val renderedItems = renderedItemsProvider()

        val nearestCell = HomeDragMath.findNearestSlot(localX, localY, cells, dp(72).toFloat(), currentBlockedSlots)
        if (nearestCell < 0) {
            mainHandler.removeCallbacks(extDisplaceDwellRunnable)
            pendingDisplaceSlot = -1
            disarmExternalMerge()
            dropHighlightView.visibility = View.GONE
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
        val rawZone = HomeDragMath.classifyCellZone(
            x = localX,
            y = localY,
            slot = cellRect,
            isOccupiedByOther = isOccupiedByOther,
            currentlyMergingSameCell = (extHoveredMerge && extHoveredCell == nearestCell)
        )
        val zone = if (rawZone == DragCellZone.MERGE_CORE && !canMergeWithOcc) {
            DragCellZone.DISPLACE_EDGE
        } else {
            rawZone
        }

        if (!isFinalDrop &&
            HomeDragMath.shouldDeferReflowForSpeed(pointerSpeedDpPerSec) &&
            zone != DragCellZone.EMPTY_SLOT
        ) {
            mainHandler.removeCallbacks(extMergeArmRunnable)
            mainHandler.removeCallbacks(extDisplaceDwellRunnable)
            extMergeCandidateCell = -1
            pendingDisplaceSlot = -1
            if (extHoveredMerge && extHoveredCell != nearestCell) {
                disarmExternalMerge()
            }
            extHoveredCell = nearestCell
            showDropHighlight(cellRect)
            extDropTarget = if (zone == DragCellZone.MERGE_CORE && canMergeWithOcc) {
                ExternalDropTarget(slotIndex = nearestCell, isMerge = true, targetItemId = occItem!!.id)
            } else {
                ExternalDropTarget(slotIndex = nearestCell, isMerge = false, targetItemId = null)
            }
            return
        }

        when (zone) {
            DragCellZone.EMPTY_SLOT, DragCellZone.NONE -> {
                mainHandler.removeCallbacks(extMergeArmRunnable)
                mainHandler.removeCallbacks(extDisplaceDwellRunnable)
                extMergeCandidateCell = -1
                pendingDisplaceSlot = -1
                if (extHoveredMerge) disarmExternalMerge()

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
                if (extHoveredMerge && extHoveredCell == nearestCell && !isFinalDrop) {
                    return
                }
                if (extHoveredMerge && extHoveredCell != nearestCell) {
                    disarmExternalMerge()
                }
                extHoveredCell = nearestCell
                dropHighlightView.visibility = View.GONE
                val targetItem = occItem!!
                setDragStatusText("Hold to group with ${itemDisplayHint(targetItem)}")
                extDropTarget = ExternalDropTarget(
                    slotIndex = nearestCell,
                    isMerge = true,
                    targetItemId = targetItem.id
                )
                if (isFinalDrop) {
                    mainHandler.removeCallbacks(extMergeArmRunnable)
                    extMergeCandidateCell = nearestCell
                    armExternalMergeIfValid()
                } else if (extMergeCandidateCell != nearestCell) {
                    mainHandler.removeCallbacks(extMergeArmRunnable)
                    extMergeCandidateCell = nearestCell
                    mainHandler.postDelayed(extMergeArmRunnable, 80L)
                }
            }

            DragCellZone.DISPLACE_EDGE -> {
                mainHandler.removeCallbacks(extMergeArmRunnable)
                extMergeCandidateCell = -1
                if (extHoveredMerge) disarmExternalMerge()

                extHoveredCell = nearestCell
                showDropHighlight(cellRect)
                setDragStatusText("Release to shift & place here")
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
                    mainHandler.postDelayed(extDisplaceDwellRunnable, 220L)
                }
            }
        }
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

    private fun itemDisplayHint(item: WorkspaceItem): String = when (item) {
        is WorkspaceItem.Folder -> item.title
        is WorkspaceItem.App -> "app"
        is WorkspaceItem.Shortcut -> item.label
    }

    private fun showDropHighlight(cellRect: DragSlotRect) {
        val inset = dp(4).toFloat()
        val w = (cellRect.width - inset * 2).roundToInt().coerceAtLeast(1)
        val h = (cellRect.height - inset * 2).roundToInt().coerceAtLeast(1)
        val lp = dropHighlightView.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            dropHighlightView.layoutParams = lp
        }
        val targetX = cellRect.left + inset
        val targetY = cellRect.top + inset
        if (dropHighlightView.visibility != View.VISIBLE) {
            dropHighlightView.translationX = targetX
            dropHighlightView.translationY = targetY
            dropHighlightView.visibility = View.VISIBLE
        } else {
            SpringPhysics.animate(
                dropHighlightView,
                DynamicAnimation.TRANSLATION_X,
                targetX,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = 750f
            )
            SpringPhysics.animate(
                dropHighlightView,
                DynamicAnimation.TRANSLATION_Y,
                targetY,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = 750f
            )
        }
    }

    fun consumeDropTarget(): ExternalDropTarget? {
        val target = extDropTarget
        clearPreview()
        return target
    }

    fun clearPreview() {
        mainHandler.removeCallbacks(extMergeArmRunnable)
        mainHandler.removeCallbacks(extDisplaceDwellRunnable)
        pendingDisplaceSlot = -1
        dropHighlightView.visibility = View.GONE
        onMergePreviewChanged(false)
        val renderedTiles = renderedTilesProvider()
        val renderedItems = renderedItemsProvider()
        val palette = paletteProvider()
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
        dropHighlightView.visibility = View.GONE
        resetTilePreviewPositions()
        targetTile.setMergeHighlight(true, paletteProvider())
        onMergePreviewChanged(true)
        OrbitUi.haptic(hostView, HapticFeedbackConstants.LONG_PRESS)
        setDragStatusText("Release to group into folder")
        extDropTarget = ExternalDropTarget(
            slotIndex = candCell,
            isMerge = true,
            targetItemId = targetItem.id
        )
    }

    private fun disarmExternalMerge() {
        val prevIdx = slotToRenderedIndexProvider()[extHoveredCell]
        if (prevIdx != null) {
            renderedTilesProvider().getOrNull(prevIdx)?.setMergeHighlight(false, paletteProvider())
        }
        if (extHoveredMerge) {
            onMergePreviewChanged(false)
        }
        extHoveredMerge = false
        extMergeCandidateCell = -1
        mainHandler.removeCallbacks(extMergeArmRunnable)
        if (isEditModeProvider()) {
            setDragStatusText(null)
        }
    }

    private fun resetTilePreviewPositions() {
        val renderedTiles = renderedTilesProvider()
        for (i in renderedTiles.indices) {
            val child = renderedTiles[i]
            if (child.translationX != 0f || child.translationY != 0f) {
                SpringPhysics.animate(
                    child,
                    DynamicAnimation.TRANSLATION_X,
                    0f,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 700f
                )
                SpringPhysics.animate(
                    child,
                    DynamicAnimation.TRANSLATION_Y,
                    0f,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 700f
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
                SpringPhysics.animate(
                    child,
                    DynamicAnimation.TRANSLATION_X,
                    tx,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 700f
                )
                SpringPhysics.animate(
                    child,
                    DynamicAnimation.TRANSLATION_Y,
                    ty,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 700f
                )
            }
        }
    }

    fun detach() {
        mainHandler.removeCallbacks(extMergeArmRunnable)
        mainHandler.removeCallbacks(extDisplaceDwellRunnable)
    }

    private fun dp(v: Int): Int = (v * hostView.resources.displayMetrics.density).roundToInt()
}
