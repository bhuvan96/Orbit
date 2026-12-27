package com.orbit.launcher.workspace

import com.orbit.launcher.R
import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.widgets.WidgetStackView
import kotlin.math.roundToInt

internal enum class ResizeEdge { LEFT, RIGHT, TOP, BOTTOM }

/**
 * Pure JVM-testable geometry math for widget 4-edge resizing, 2D corner resizing,
 * and grid box relocation.
 */
internal object WidgetResizeMath {

    fun applyEdgeResize(
        current: HomeWidgetItem,
        startCol: Int,
        startRow: Int,
        startColSpan: Int,
        startRowSpan: Int,
        edge: ResizeEdge,
        dCols: Int,
        dRows: Int,
        cols: Int,
        rows: Int,
        otherBlockedSlots: Set<Int>
    ): HomeWidgetItem? {
        val safeCols = cols.coerceAtLeast(1)
        val safeRows = rows.coerceAtLeast(1)
        var newCol = startCol
        var newRow = startRow
        var newColSpan = startColSpan
        var newRowSpan = startRowSpan

        when (edge) {
            ResizeEdge.LEFT -> {
                val dc = dCols.coerceIn(-startCol, startColSpan - 1)
                newCol = startCol + dc
                newColSpan = startColSpan - dc
            }
            ResizeEdge.RIGHT -> {
                newColSpan = (startColSpan + dCols).coerceIn(1, (safeCols - startCol).coerceAtLeast(1))
            }
            ResizeEdge.TOP -> {
                val dr = dRows.coerceIn(-startRow, startRowSpan - 1)
                newRow = startRow + dr
                newRowSpan = startRowSpan - dr
            }
            ResizeEdge.BOTTOM -> {
                newRowSpan = (startRowSpan + dRows).coerceIn(1, (safeRows - startRow).coerceAtLeast(1))
            }
        }

        if (newCol == current.col &&
            newRow == current.row &&
            newColSpan == current.colSpan &&
            newRowSpan == current.rowSpan
        ) {
            return null
        }

        val occ = HomeWidgetItem("_chk", col = newCol, row = newRow, colSpan = newColSpan, rowSpan = newRowSpan)
            .occupiedSlots(safeCols, safeRows)
        if (occ.any { it in otherBlockedSlots }) return null
        return current.copy(col = newCol, row = newRow, colSpan = newColSpan, rowSpan = newRowSpan)
    }

    fun applyCornerResize(
        current: HomeWidgetItem,
        startCol: Int,
        startRow: Int,
        startColSpan: Int,
        startRowSpan: Int,
        dCols: Int,
        dRows: Int,
        cols: Int,
        rows: Int,
        otherBlockedSlots: Set<Int>
    ): HomeWidgetItem? {
        val safeCols = cols.coerceAtLeast(1)
        val safeRows = rows.coerceAtLeast(1)
        val newColSpan = (startColSpan + dCols).coerceIn(1, (safeCols - startCol).coerceAtLeast(1))
        val newRowSpan = (startRowSpan + dRows).coerceIn(1, (safeRows - startRow).coerceAtLeast(1))
        if (newColSpan == current.colSpan && newRowSpan == current.rowSpan) return null

        val occ = HomeWidgetItem("_chk", col = startCol, row = startRow, colSpan = newColSpan, rowSpan = newRowSpan)
            .occupiedSlots(safeCols, safeRows)
        if (occ.any { it in otherBlockedSlots }) return null
        return current.copy(colSpan = newColSpan, rowSpan = newRowSpan)
    }

    fun applyBoxMove(
        current: HomeWidgetItem,
        startCol: Int,
        startRow: Int,
        dCols: Int,
        dRows: Int,
        cols: Int,
        rows: Int,
        otherBlockedSlots: Set<Int>
    ): HomeWidgetItem? {
        val safeCols = cols.coerceAtLeast(1)
        val safeRows = rows.coerceAtLeast(1)
        val targetCol = (startCol + dCols).coerceIn(0, (safeCols - current.colSpan).coerceAtLeast(0))
        val targetRow = (startRow + dRows).coerceIn(0, (safeRows - current.rowSpan).coerceAtLeast(0))
        if (targetCol == current.col && targetRow == current.row) return null

        val occ = HomeWidgetItem("_chk", col = targetCol, row = targetRow, colSpan = current.colSpan, rowSpan = current.rowSpan)
            .occupiedSlots(safeCols, safeRows)
        if (occ.any { it in otherBlockedSlots }) return null
        return current.copy(col = targetCol, row = targetRow)
    }
}

/**
 * Interactive live Widget Placement & 4-Edge + Corner Resize Studio overlay hosted inside HomeCockpitView.
 * Features 48dp accessible pill handles, live widget preview rendering for new widgets,
 * spring-animated bounds, and real-time app auto-parting beneath the widget.
 */
internal class WidgetPlacementOverlay(
    context: Context,
    private val hostView: View,
    private val unifiedGrid: HomeCellGrid,
    private val widgetViews: Map<String, WidgetStackView>,
    private val currentColsProvider: () -> Int,
    private val currentRowsProvider: () -> Int,
    private val paletteProvider: () -> OrbitPalette,
    private val onPrepareBegin: () -> Unit,
    private val onPlacementVisibilityChanged: (active: Boolean, returnToEditMode: Boolean, forceRelayoutGrid: Boolean) -> Unit,
    private val onPartingPreview: (row: Int, col: Int, colSpan: Int, rowSpan: Int, excludeWidgetId: String?) -> Unit,
    private val onClearPartingPreview: () -> Unit,
    private val onCommit: (HomeWidgetItem, Boolean) -> Unit,
    private val onCancel: (HomeWidgetItem, Boolean) -> Unit
) : FrameLayout(context) {

    private val gridCellsContainer = FrameLayout(context)
    private val placementFrame = FrameLayout(context)
    private val newWidgetPreviewImage = ImageView(context)
    private val newWidgetHint = TextView(context)
    private val handleLeft = FrameLayout(context)
    private val handleRight = FrameLayout(context)
    private val handleTop = FrameLayout(context)
    private val handleBottom = FrameLayout(context)
    private val handleBottomRight = FrameLayout(context)
    private val placementBar = LinearLayout(context)
    private val sizeBadge = TextView(context)
    private val cancelBtn = TextView(context)
    private val confirmBtn = TextView(context)

    private var placementWidget: HomeWidgetItem? = null
    private var placementIsNew: Boolean = false
    private var placementReturnToEditMode: Boolean = false
    private var placementOtherBlocked: Set<Int> = emptySet()
    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var startCol = 0
    private var startRow = 0
    private var startColSpan = 1
    private var startRowSpan = 1
    private var hasPositionedOnce = false
    private val winLoc = IntArray(2)

    var isDraggingBox: Boolean = false
        private set

    val isActive: Boolean get() = placementWidget != null

    init {
        visibility = GONE
        clipChildren = false
        clipToPadding = false
        isClickable = true
        isFocusable = true
        elevation = dp(18).toFloat()

        addView(gridCellsContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        placementFrame.apply {
            clipChildren = false
            clipToPadding = false
            elevation = dp(10).toFloat()
        }
        newWidgetPreviewImage.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            visibility = GONE
        }
        newWidgetHint.apply {
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            visibility = GONE
        }
        placementFrame.addView(newWidgetPreviewImage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        placementFrame.addView(newWidgetHint, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(placementFrame, LayoutParams(0, 0))

        configureEdgeHandle(handleLeft, ResizeEdge.LEFT)
        configureEdgeHandle(handleRight, ResizeEdge.RIGHT)
        configureEdgeHandle(handleTop, ResizeEdge.TOP)
        configureEdgeHandle(handleBottom, ResizeEdge.BOTTOM)
        configureCornerHandle(handleBottomRight)

        val hSize = dp(48)
        addView(handleLeft, LayoutParams(hSize, hSize))
        addView(handleRight, LayoutParams(hSize, hSize))
        addView(handleTop, LayoutParams(hSize, hSize))
        addView(handleBottom, LayoutParams(hSize, hSize))
        addView(handleBottomRight, LayoutParams(hSize, hSize))

        placementBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
            elevation = dp(16).toFloat()
        }
        sizeBadge.apply {
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        cancelBtn.apply {
            text = context.getString(R.string.action_cancel)
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minimumHeight = dp(40)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { cancel() }
        }
        confirmBtn.apply {
            text = context.getString(R.string.ws_done)
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minimumHeight = dp(40)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(8), dp(18), dp(8))
            setOnClickListener { commit() }
        }
        placementBar.addView(sizeBadge, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        placementBar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        placementBar.addView(cancelBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        })
        placementBar.addView(confirmBtn)

        addView(
            placementBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
                topMargin = dp(8)
            }
        )

        placementFrame.setOnTouchListener { _, event -> handleBoxTouch(event) }
    }

    private fun configureEdgeHandle(handle: FrameLayout, edge: ResizeEdge) {
        val desc = when (edge) {
            ResizeEdge.LEFT -> "Resize left"
            ResizeEdge.RIGHT -> "Resize right"
            ResizeEdge.TOP -> "Resize top"
            ResizeEdge.BOTTOM -> "Resize bottom"
        }
        val isHorizontalPill = edge == ResizeEdge.TOP || edge == ResizeEdge.BOTTOM
        val pillW = if (isHorizontalPill) dp(24) else dp(7)
        val pillH = if (isHorizontalPill) dp(7) else dp(24)
        handle.apply {
            elevation = dp(16).toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = desc
            removeAllViews()
            addView(View(context), LayoutParams(pillW, pillH, Gravity.CENTER))
            setOnTouchListener { _, event -> handleEdgeResizeTouch(edge, event) }
        }
    }

    private fun configureCornerHandle(handle: FrameLayout) {
        handle.apply {
            elevation = dp(18).toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.ws_resize_width_and_height)
            removeAllViews()
            addView(View(context), LayoutParams(dp(16), dp(16), Gravity.CENTER))
            setOnTouchListener { _, event -> handleCornerResizeTouch(event) }
        }
    }

    fun setBarTopMargin(topMarginPx: Int) {
        placementBar.layoutParams = (placementBar.layoutParams as LayoutParams).apply {
            topMargin = topMarginPx
        }
    }

    fun applyPalette(palette: OrbitPalette) {
        val pillAlpha = if (palette.isNightMode) 0xCC else 0xE6
        val pillBg = (pillAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val pillStroke = (0x38 shl 24) or (palette.outlineVariant and 0x00FFFFFF)

        setBackgroundColor(0x00000000)
        placementBar.background = null
        sizeBadge.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(pillBg)
            setStroke(dp(1), pillStroke)
        }
        sizeBadge.setTextColor(palette.onSurface)
        cancelBtn.background = OrbitUi.rippleCard(pillBg, dp(20).toFloat(), palette)
        cancelBtn.setTextColor(palette.onSurface)
        confirmBtn.background = OrbitUi.rippleCard(palette.primary, dp(20).toFloat(), palette)
        confirmBtn.setTextColor(palette.onPrimary)
        placementFrame.background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor((0x18 shl 24) or (palette.primary and 0x00FFFFFF))
            setStroke(dp(3), palette.primary)
        }
        newWidgetHint.setTextColor(palette.onSurface)

        listOf(handleLeft, handleRight, handleTop, handleBottom).forEach { h ->
            (h.getChildAt(0) as? View)?.background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(palette.primary)
                setStroke(dp(2), 0xFFFFFFFF.toInt())
            }
        }
        (handleBottomRight.getChildAt(0) as? View)?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.primary)
            setStroke(dp(2), 0xFFFFFFFF.toInt())
        }
    }

    fun verticalBandInWindow(): Pair<Int, Int>? {
        val w = placementWidget ?: return null
        val fallbackGridW = (hostView.width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        val spanRect = unifiedGrid.spanRectInAncestor(w.row, w.col, w.rowSpan, w.colSpan, hostView, fallbackGridW)
        hostView.getLocationInWindow(winLoc)
        val bandH = dp(196)
        val center = (winLoc[1] + (spanRect.top + spanRect.bottom) * 0.5f).roundToInt()
        val top = (center - bandH / 2).coerceAtLeast(0)
        return top to (top + bandH)
    }

    fun begin(
        initialWidget: HomeWidgetItem,
        page: HomePage?,
        isNew: Boolean,
        returnToEditMode: Boolean,
        startDragRawX: Float?,
        startDragRawY: Float?,
        previewBitmap: Bitmap? = null
    ) {
        onPrepareBegin()
        hasPositionedOnce = false

        val cols = currentColsProvider()
        val rows = currentRowsProvider()
        val cs = initialWidget.colSpan.coerceIn(1, cols)
        val rs = initialWidget.rowSpan.coerceIn(1, rows)
        placementOtherBlocked = page?.allBlockedWidgetSlots(cols, rows, excludeWidgetId = initialWidget.id)
            ?: emptySet()

        val (safeCol, safeRow) = if (
            HomeWidgetItem("_test", col = initialWidget.col, row = initialWidget.row, colSpan = cs, rowSpan = rs)
                .occupiedSlots(cols, rows)
                .none { it in placementOtherBlocked }
        ) {
            initialWidget.col.coerceIn(0, (cols - cs).coerceAtLeast(0)) to
                initialWidget.row.coerceIn(0, (rows - rs).coerceAtLeast(0))
        } else {
            page?.findBestWidgetPlacement(cs, rs, cols, rows, initialWidget.id) ?: (0 to 0)
        }

        placementWidget = initialWidget.copy(col = safeCol, row = safeRow, colSpan = cs, rowSpan = rs)
        placementIsNew = isNew
        placementReturnToEditMode = returnToEditMode
        if (startDragRawX != null && startDragRawY != null) {
            isDraggingBox = true
            dragStartRawX = startDragRawX
            dragStartRawY = startDragRawY
            startCol = safeCol
            startRow = safeRow
            OrbitUi.haptic(hostView, HapticFeedbackConstants.CLOCK_TICK)
        } else {
            isDraggingBox = false
        }

        if (isNew && previewBitmap != null && !previewBitmap.isRecycled) {
            newWidgetPreviewImage.setImageBitmap(previewBitmap)
            newWidgetPreviewImage.visibility = VISIBLE
            newWidgetHint.visibility = GONE
        } else {
            newWidgetPreviewImage.setImageDrawable(null)
            newWidgetPreviewImage.visibility = GONE
            newWidgetHint.visibility = if (isNew) VISIBLE else GONE
            newWidgetHint.text = "Drag to place • ${cs}×${rs}"
        }

        visibility = VISIBLE
        bringToFront()
        hostView.parent?.requestDisallowInterceptTouchEvent(true)
        onPlacementVisibilityChanged(true, false, false)
        refreshLayout()
    }

    fun cancel() {
        val pending = placementWidget ?: return
        val wasNew = placementIsNew
        val returnToEdit = placementReturnToEditMode
        clearState(returnToEdit, forceRelayoutGrid = true)
        onCancel(pending, wasNew)
    }

    private fun commit() {
        val pending = placementWidget ?: return
        val wasNew = placementIsNew
        val returnToEdit = placementReturnToEditMode
        clearState(returnToEdit, forceRelayoutGrid = false)
        OrbitUi.haptic(hostView, HapticFeedbackConstants.KEYBOARD_TAP)
        onCommit(pending, wasNew)
    }

    private fun clearState(returnToEdit: Boolean, forceRelayoutGrid: Boolean) {
        onClearPartingPreview()
        placementWidget = null
        placementIsNew = false
        placementReturnToEditMode = false
        placementOtherBlocked = emptySet()
        isDraggingBox = false
        hasPositionedOnce = false
        newWidgetPreviewImage.setImageDrawable(null)
        newWidgetPreviewImage.visibility = GONE
        visibility = GONE
        gridCellsContainer.removeAllViews()
        hostView.parent?.requestDisallowInterceptTouchEvent(false)
        onPlacementVisibilityChanged(false, returnToEdit, forceRelayoutGrid)
    }

    fun refreshLayout() {
        if (!isActive) return
        renderCells()
        updateBoxLayout(animate = false)
    }

    private fun renderCells() {
        gridCellsContainer.removeAllViews()
        val cols = currentColsProvider()
        val rows = currentRowsProvider()
        val palette = paletteProvider()
        val fallbackGridW = (hostView.width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        val cellStroke = (0x1A shl 24) or (palette.onSurface and 0x00FFFFFF)
        val blockedColor = 0x1EE57373
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val rect = unifiedGrid.cellRectInAncestor(r, c, hostView, fallbackGridW)
                val inset = dp(5).toFloat()
                val slotIdx = r * cols + c
                val cellOutline = View(context).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(16).toFloat()
                        setColor(if (slotIdx in placementOtherBlocked) blockedColor else 0x06FFFFFF)
                        setStroke(dp(1), cellStroke)
                    }
                    translationX = rect.left + inset
                    translationY = rect.top + inset
                }
                gridCellsContainer.addView(
                    cellOutline,
                    LayoutParams(
                        (rect.width - inset * 2).roundToInt().coerceAtLeast(1),
                        (rect.height - inset * 2).roundToInt().coerceAtLeast(1)
                    )
                )
            }
        }
    }

    private fun updateBoxLayout(animate: Boolean = true) {
        val w = placementWidget ?: return
        val cols = currentColsProvider()
        if (!placementIsNew) {
            val wv = widgetViews[w.id]
            if (wv != null && wv.parent === unifiedGrid) {
                val lp = wv.layoutParams as? HomeCellGrid.CellLayoutParams
                if (lp == null || lp.row != w.row || lp.col != w.col || lp.rowSpan != w.rowSpan || lp.colSpan != w.colSpan) {
                    val cellH = unifiedGrid.cellHeightPx.takeIf { it > 0 } ?: dp(92)
                    val colW = ((unifiedGrid.width.takeIf { it > 0 } ?: (hostView.width - dp(32))) / cols.coerceAtLeast(1)).coerceAtLeast(1)
                    val ins = unifiedGrid.widgetInsets(colW, cellH)
                    val snappedH = (w.rowSpan * cellH - ins.top - ins.bottom).coerceAtLeast(dp(56))
                    val showBottomLabel = wv.isBottomLabelEnabled()
                    if (showBottomLabel) {
                        wv.setWidgetLabelConfig(true, unifiedGrid.widgetLabelBandPx(colW, cellH))
                    }
                    wv.setSnappedHeightPx(snappedH)
                    wv.layoutParams = HomeCellGrid.CellLayoutParams(
                        row = w.row,
                        col = w.col,
                        rowSpan = w.rowSpan,
                        colSpan = w.colSpan,
                        isWidget = true,
                        reserveBottomLabelBand = showBottomLabel
                    )
                    wv.bringToFront()
                    unifiedGrid.requestLayout()
                }
            }
        } else {
            newWidgetHint.text = "Drag to place • ${w.colSpan} × ${w.rowSpan}"
        }

        val fallbackGridW = (hostView.width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        val spanRect = unifiedGrid.widgetRectInAncestor(w.row, w.col, w.rowSpan, w.colSpan, hostView, fallbackGridW)
        val boxLeft = spanRect.left
        val boxTop = spanRect.top
        val boxW = spanRect.width.roundToInt().coerceAtLeast(dp(60))
        val boxH = spanRect.height.roundToInt().coerceAtLeast(dp(60))

        placementFrame.layoutParams = (placementFrame.layoutParams as LayoutParams).apply {
            width = boxW
            height = boxH
        }

        val shouldAnimate = animate && hasPositionedOnce
        hasPositionedOnce = true
        if (shouldAnimate) {
            SpringPhysics.animate(placementFrame, DynamicAnimation.TRANSLATION_X, boxLeft, stiffness = 780f)
            SpringPhysics.animate(placementFrame, DynamicAnimation.TRANSLATION_Y, boxTop, stiffness = 780f)
        } else {
            placementFrame.translationX = boxLeft
            placementFrame.translationY = boxTop
        }

        val hHalf = dp(24).toFloat()
        positionHandle(handleLeft, boxLeft - hHalf, boxTop + boxH * 0.5f - hHalf, shouldAnimate)
        positionHandle(handleRight, boxLeft + boxW - hHalf, boxTop + boxH * 0.5f - hHalf, shouldAnimate)
        positionHandle(handleTop, boxLeft + boxW * 0.5f - hHalf, boxTop - hHalf, shouldAnimate)
        positionHandle(handleBottom, boxLeft + boxW * 0.5f - hHalf, boxTop + boxH - hHalf, shouldAnimate)
        positionHandle(handleBottomRight, boxLeft + boxW - hHalf, boxTop + boxH - hHalf, shouldAnimate)

        sizeBadge.text = "${w.colSpan} × ${w.rowSpan}"
        onPartingPreview(w.row, w.col, w.colSpan, w.rowSpan, if (placementIsNew) null else w.id)
    }

    private fun positionHandle(handle: View, tx: Float, ty: Float, animate: Boolean) {
        if (animate) {
            SpringPhysics.animate(handle, DynamicAnimation.TRANSLATION_X, tx, stiffness = 780f)
            SpringPhysics.animate(handle, DynamicAnimation.TRANSLATION_Y, ty, stiffness = 780f)
        } else {
            handle.translationX = tx
            handle.translationY = ty
        }
    }

    private fun handleEdgeResizeTouch(edge: ResizeEdge, event: MotionEvent): Boolean {
        val w = placementWidget ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartRawX = event.rawX
                dragStartRawY = event.rawY
                startCol = w.col
                startRow = w.row
                startColSpan = w.colSpan
                startRowSpan = w.rowSpan
                hostView.parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val cols = currentColsProvider()
                val rows = currentRowsProvider()
                val colW = (unifiedGrid.width.takeIf { it > 0 } ?: (hostView.width - dp(32))).toFloat() / cols
                val cellH = unifiedGrid.cellHeightPx.takeIf { it > 0 }?.toFloat() ?: dp(92).toFloat()
                val dCols = ((event.rawX - dragStartRawX) / colW).roundToInt()
                val dRows = ((event.rawY - dragStartRawY) / cellH).roundToInt()

                val resized = WidgetResizeMath.applyEdgeResize(
                    current = w,
                    startCol = startCol,
                    startRow = startRow,
                    startColSpan = startColSpan,
                    startRowSpan = startRowSpan,
                    edge = edge,
                    dCols = dCols,
                    dRows = dRows,
                    cols = cols,
                    rows = rows,
                    otherBlockedSlots = placementOtherBlocked
                )
                if (resized != null) {
                    placementWidget = resized
                    OrbitUi.haptic(hostView, HapticFeedbackConstants.CLOCK_TICK)
                    updateBoxLayout(animate = true)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    private fun handleCornerResizeTouch(event: MotionEvent): Boolean {
        val w = placementWidget ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartRawX = event.rawX
                dragStartRawY = event.rawY
                startCol = w.col
                startRow = w.row
                startColSpan = w.colSpan
                startRowSpan = w.rowSpan
                hostView.parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val cols = currentColsProvider()
                val rows = currentRowsProvider()
                val colW = (unifiedGrid.width.takeIf { it > 0 } ?: (hostView.width - dp(32))).toFloat() / cols
                val cellH = unifiedGrid.cellHeightPx.takeIf { it > 0 }?.toFloat() ?: dp(92).toFloat()
                val dCols = ((event.rawX - dragStartRawX) / colW).roundToInt()
                val dRows = ((event.rawY - dragStartRawY) / cellH).roundToInt()

                val resized = WidgetResizeMath.applyCornerResize(
                    current = w,
                    startCol = startCol,
                    startRow = startRow,
                    startColSpan = startColSpan,
                    startRowSpan = startRowSpan,
                    dCols = dCols,
                    dRows = dRows,
                    cols = cols,
                    rows = rows,
                    otherBlockedSlots = placementOtherBlocked
                )
                if (resized != null) {
                    placementWidget = resized
                    OrbitUi.haptic(hostView, HapticFeedbackConstants.CLOCK_TICK)
                    updateBoxLayout(animate = true)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    fun handleBoxTouch(event: MotionEvent): Boolean {
        val w = placementWidget ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDraggingBox = true
                dragStartRawX = event.rawX
                dragStartRawY = event.rawY
                startCol = w.col
                startRow = w.row
                hostView.parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDraggingBox) return true
                val cols = currentColsProvider()
                val rows = currentRowsProvider()
                val colW = (unifiedGrid.width.takeIf { it > 0 } ?: (hostView.width - dp(32))).toFloat() / cols
                val cellH = unifiedGrid.cellHeightPx.takeIf { it > 0 }?.toFloat() ?: dp(92).toFloat()
                val dCols = ((event.rawX - dragStartRawX) / colW).roundToInt()
                val dRows = ((event.rawY - dragStartRawY) / cellH).roundToInt()

                val moved = WidgetResizeMath.applyBoxMove(
                    current = w,
                    startCol = startCol,
                    startRow = startRow,
                    dCols = dCols,
                    dRows = dRows,
                    cols = cols,
                    rows = rows,
                    otherBlockedSlots = placementOtherBlocked
                )
                if (moved != null) {
                    placementWidget = moved
                    OrbitUi.haptic(hostView, HapticFeedbackConstants.CLOCK_TICK)
                    updateBoxLayout(animate = true)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDraggingBox = false
                return true
            }
        }
        return true
    }

}
