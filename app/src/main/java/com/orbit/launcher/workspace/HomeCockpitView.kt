package com.orbit.launcher.workspace

import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.DragCellZone
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HomeDragMath
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WidgetStackConfig
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspaceView
import com.orbit.launcher.widgets.OrbitWidgetHost
import com.orbit.launcher.widgets.WidgetStackView
import kotlin.math.abs
import kotlin.math.roundToInt

data class ExternalDropTarget(
    val slotIndex: Int,
    val isMerge: Boolean,
    val targetItemId: String?
)

/**
 * Primary Pixel Cockpit screen backed by a single unified grid canvas (`HomeCellGrid`):
 * - Fixed-cell rows stay aligned across all Home screens and NEVER shrink when widgets are added.
 * - Supports multi-cell widgets (1x1..colsxrows), multiple stacked widgets per screen,
 *   interactive live Widget Placement & Resize mode, and iOS-grade spring drag-and-drop.
 */
class HomeCockpitView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    private val isPrimaryPage: Boolean = true
) : FrameLayout(context, attrs) {

    private class HomeCellGrid(context: Context) : ViewGroup(context) {

        class CellLayoutParams(
            val row: Int,
            val col: Int,
            val rowSpan: Int = 1,
            val colSpan: Int = 1,
            val isWidget: Boolean = false
        ) : LayoutParams(MATCH_PARENT, MATCH_PARENT)

        var columns: Int = 4
        var rows: Int = 4
        var cellHeightPx: Int = 0

        init {
            clipChildren = false
            clipToPadding = false
        }

        /**
         * Matches horizontal widget edges directly with the 59dp icon edges in each column
         * and aligns both the top edge and bottom edge with the row icons so widgets sit flush.
         */
        fun widgetInsets(colW: Int, cellH: Int): Rect {
            val density = resources.displayMetrics.density
            val iconSizePx = (59 * density).roundToInt()
            val horiz = ((colW - iconSizePx) / 2).coerceIn((6 * density).roundToInt(), (18 * density).roundToInt())
            val top = (7 * density).roundToInt()
            val bottom = (cellH - top - iconSizePx).coerceAtLeast((8 * density).roundToInt())
            return Rect(horiz, top, horiz, bottom)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val cols = columns.coerceAtLeast(1)
            val rowCount = rows.coerceAtLeast(1)
            val colW = (width / cols).coerceAtLeast(1)
            val cellH = cellHeightPx.coerceAtLeast(1)
            val wInsets = widgetInsets(colW, cellH)

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val lp = child.layoutParams as? CellLayoutParams ?: continue
                val wPx = if (lp.isWidget) {
                    (lp.colSpan * colW - wInsets.left - wInsets.right).coerceAtLeast(1)
                } else {
                    (lp.colSpan * colW).coerceAtLeast(1)
                }
                val hPx = if (lp.isWidget) {
                    (lp.rowSpan * cellH - wInsets.top - wInsets.bottom).coerceAtLeast(1)
                } else {
                    (lp.rowSpan * cellH).coerceAtLeast(1)
                }
                child.measure(
                    MeasureSpec.makeMeasureSpec(wPx, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(hPx, MeasureSpec.EXACTLY)
                )
            }
            setMeasuredDimension(width, rowCount * cellH)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val cols = columns.coerceAtLeast(1)
            val width = (r - l).coerceAtLeast(cols)
            val colW = (width / cols).coerceAtLeast(1)
            val cellH = cellHeightPx.coerceAtLeast(1)
            val wInsets = widgetInsets(colW, cellH)

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val lp = child.layoutParams as? CellLayoutParams ?: continue
                val childLeft = lp.col * colW + if (lp.isWidget) wInsets.left else 0
                val childTop = lp.row * cellH + if (lp.isWidget) wInsets.top else 0
                val childW = if (lp.isWidget) {
                    (lp.colSpan * colW - wInsets.left - wInsets.right).coerceAtLeast(1)
                } else {
                    (lp.colSpan * colW).coerceAtLeast(1)
                }
                val childH = if (lp.isWidget) {
                    (lp.rowSpan * cellH - wInsets.top - wInsets.bottom).coerceAtLeast(1)
                } else {
                    (lp.rowSpan * cellH).coerceAtLeast(1)
                }
                child.layout(childLeft, childTop, childLeft + childW, childTop + childH)
            }
        }

        fun widgetRectInAncestor(
            row: Int,
            col: Int,
            rowSpan: Int,
            colSpan: Int,
            ancestor: View,
            fallbackGridWidth: Float
        ): DragSlotRect {
            val base = spanRectInAncestor(row, col, rowSpan, colSpan, ancestor, fallbackGridWidth)
            val gridW = width.takeIf { it > 0 }?.toFloat() ?: fallbackGridWidth
            val colW = (gridW / columns.coerceAtLeast(1)).roundToInt().coerceAtLeast(1)
            val cellH = cellHeightPx.coerceAtLeast(1)
            val ins = widgetInsets(colW, cellH)
            return DragSlotRect(
                base.left + ins.left,
                base.top + ins.top,
                base.right - ins.right,
                base.bottom - ins.bottom
            )
        }

        fun spanRectInAncestor(
            row: Int,
            col: Int,
            rowSpan: Int,
            colSpan: Int,
            ancestor: View,
            fallbackGridWidth: Float
        ): DragSlotRect {
            var ox = 0f
            var oy = 0f
            var cur: View? = this
            while (cur != null && cur !== ancestor) {
                ox += cur.left
                oy += cur.top
                cur = cur.parent as? View
            }
            val gridW = width.takeIf { it > 0 }?.toFloat() ?: fallbackGridWidth
            val colW = gridW / columns.coerceAtLeast(1)
            val cellH = cellHeightPx.toFloat().coerceAtLeast(1f)
            val left = ox + col * colW
            val top = oy + row * cellH
            return DragSlotRect(left, top, left + colSpan * colW, top + rowSpan * cellH)
        }

        fun cellRectInAncestor(row: Int, col: Int, ancestor: View, fallbackGridWidth: Float): DragSlotRect =
            spanRectInAncestor(row, col, 1, 1, ancestor, fallbackGridWidth)
    }

    private enum class TouchMode {
        IDLE,
        HORIZONTAL_PAGER,
        SWIPE_DOWN,
        SWIPE_UP,
        WIDGET_VERTICAL,
        DRAG_ARMED
    }

    private val contentCol = LinearLayout(context)
    private val editModeBar = LinearLayout(context)
    private val editModeLabel = TextView(context)
    private val editUndoBtn = TextView(context)
    private val editDoneBtn = TextView(context)

    private val dropHighlightView = View(context)
    val smartspaceView = SmartspaceView(context)
    private val spacer = View(context)
    private val unifiedGrid = HomeCellGrid(context)
    private val widgetViews = LinkedHashMap<String, WidgetStackView>()

    private enum class ResizeEdge { LEFT, RIGHT, TOP, BOTTOM }

    // Interactive Widget Placement & Resize overlay views
    private val placementOverlay = FrameLayout(context)
    private val placementGridCellsContainer = FrameLayout(context)
    private val placementFrame = FrameLayout(context)
    private val placementNewWidgetHint = TextView(context)
    private val handleLeft = FrameLayout(context)
    private val handleRight = FrameLayout(context)
    private val handleTop = FrameLayout(context)
    private val handleBottom = FrameLayout(context)
    private val placementBar = LinearLayout(context)
    private val placementSizeBadge = TextView(context)
    private val placementCancelBtn = TextView(context)
    private val placementConfirmBtn = TextView(context)

    private var widgetHost: OrbitWidgetHost? = null
    private var appWidgetManager: AppWidgetManager? = null
    private var palette = OrbitTheme.resolve(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastTopInset = 0
    private var lastBottomReservedPx = dp(184)

    private var interceptDownX = 0f
    private var interceptDownY = 0f
    private var interceptDownInWidget = false
    private var interceptDownOnSwipeDownTile = false
    private var swipeDownTriggered = false
    private var touchMode = TouchMode.IDLE

    private var editMode = false
    private var canUndoState = false
    private var armedDragIndex = -1
    private var armedDownX = 0f
    private var armedDownY = 0f
    private var dragSourceRenderedIdx = -1
    private var dragSourceWidget: HomeWidgetItem? = null
    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragTouchOffsetX = 0f
    private var dragTouchOffsetY = 0f

    private var currentCols = 4
    private var currentRows = 4
    private var currentCapacity = 16
    private var currentBlockedSlots: Set<Int> = emptySet()
    private var renderedItems: List<WorkspaceItem> = emptyList()
    private var renderedSlots: List<Int> = emptyList()
    private var renderedTiles: List<IconTileView> = emptyList()
    private var slotToRenderedIndex: Map<Int, Int> = emptyMap()
    private var externalHiddenItemId: String? = null

    private var extCellRects: List<DragSlotRect> = emptyList()
    private var extHoveredCell = -1
    private var extHoveredMerge = false
    private var extMergeCandidateCell = -1
    private var extMergeSourceId = ""
    private var extDropTarget: ExternalDropTarget? = null
    private var pendingDisplaceSlot = -1
    private var pendingDisplaceIsSamePage = false
    private val winLoc = IntArray(2)
    private val extMergeArmRunnable = Runnable { armExternalMergeIfValid() }
    private val extDisplaceDwellRunnable = Runnable { applyPendingDisplacePreview() }

    private var placementWidget: HomeWidgetItem? = null
    private var placementIsNew: Boolean = false
    private var placementReturnToEditMode: Boolean = false
    private var placementOtherBlocked: Set<Int> = emptySet()
    private var placementDragStartRawX = 0f
    private var placementDragStartRawY = 0f
    private var placementStartCol = 0
    private var placementStartRow = 0
    private var placementStartColSpan = 1
    private var placementStartRowSpan = 1
    private var placementDraggingBox = false

    private var lastGridSignature: String? = null
    private var renderedBadges: Map<String, Int> = emptyMap()
    private var lastRenderedPage: HomePage? = null
    private var lastRenderedLayout: OrbitLayout? = null
    private var lastRenderedCatalog: AppCatalog? = null
    private var lastRenderedPipeline: IconPipeline? = null
    private var lastRenderedPrefs: OrbitPrefs? = null

    var onSwipeUp: (() -> Unit)? = null
    var onSwipeDown: (() -> Unit)? = null
    var onDoubleTap: (() -> Unit)? = null
    var onHomeEmptyLongPress: (() -> Unit)? = null

    var onAppClick: ((AppEntry, View) -> Unit)? = null
    var onAppLongPress: ((AppEntry, WorkspaceItem, View) -> Unit)? = null
    var onAppSwipeUp: ((AppEntry, View) -> Unit)? = null
    var onAppSwipeDown: ((AppEntry, View) -> Unit)? = null
    var onFolderClick: ((WorkspaceItem.Folder, View) -> Unit)? = null
    var onFolderLongPress: ((WorkspaceItem.Folder, View) -> Unit)? = null

    var onOpenWidgetMenu: ((HomeWidgetItem) -> Unit)? = null
    var onCycleWidgetItem: ((String, Int) -> Unit)? = null
    var onCommitWidgetPlacement: ((HomeWidgetItem, Boolean) -> Unit)? = null
    var onCancelWidgetPlacement: ((HomeWidgetItem, Boolean) -> Unit)? = null
    var onWidgetPlacementChanged: ((Boolean) -> Unit)? = null

    var onBeginExternalDrag: ((WorkspaceItem, IconTileView, Float, Float, Float, Float) -> Boolean)? = null
    var isExternalDragActive: (() -> Boolean)? = null
    var onMergePreviewChanged: ((Boolean) -> Unit)? = null
    var onUndoClick: (() -> Unit)? = null
    var onEditModeChanged: ((Boolean) -> Unit)? = null
    var onRemoveItem: ((WorkspaceItem) -> Unit)? = null
    var onExitEditMode: (() -> Unit)? = null

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!editMode && !isInWidgetPlacementMode()) onDoubleTap?.invoke()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!editMode && !isInWidgetPlacementMode() && touchMode == TouchMode.IDLE && !swipeDownTriggered) {
                    onHomeEmptyLongPress?.invoke()
                }
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (editMode || isInWidgetPlacementMode() || e1 == null) return false
                val dy = e2.y - e1.y
                val dx = e2.x - e1.x
                if (dy > dp(24) && dy > abs(dx) * 0.65f) {
                    onSwipeDown?.invoke()
                    return true
                }
                if (dy < -dp(36) && abs(dy) > abs(dx) * 1.15f) {
                    onSwipeUp?.invoke()
                    return true
                }
                return false
            }
        }
    )

    init {
        clipChildren = false
        clipToPadding = false

        contentCol.apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        smartspaceView.visibility = if (isPrimaryPage) VISIBLE else GONE
        contentCol.addView(smartspaceView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })
        contentCol.addView(spacer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        contentCol.addView(unifiedGrid, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        unifiedGrid.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (isInWidgetPlacementMode() && (l != oldL || t != oldT || r != oldR || b != oldB)) {
                renderPlacementOverlayCells()
                updatePlacementBoxLayout()
            }
        }

        dropHighlightView.visibility = GONE
        addView(dropHighlightView, LayoutParams(0, 0))
        addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        buildEditModeBar()
        buildWidgetPlacementOverlay()
        applyPalette(palette)
    }

    private fun buildEditModeBar() {
        editModeBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
            elevation = dp(14).toFloat()
            visibility = GONE
        }
        editModeLabel.apply {
            text = DEFAULT_EDIT_HINT
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(14), dp(7), dp(14), dp(7))
        }
        editUndoBtn.apply {
            text = "Undo"
            textSize = 12.5f
            visibility = GONE
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener { onUndoClick?.invoke() }
        }
        editDoneBtn.apply {
            text = "Done"
            textSize = 12.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(18), dp(7), dp(18), dp(7))
            setOnClickListener {
                setEditMode(false)
                onExitEditMode?.invoke()
            }
        }
        val midSpacer = View(context)
        editModeBar.addView(editModeLabel, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        editModeBar.addView(midSpacer, LinearLayout.LayoutParams(0, 1, 1f))
        editModeBar.addView(editUndoBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        })
        editModeBar.addView(editDoneBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(
            editModeBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
                topMargin = dp(8)
            }
        )
    }

    private fun configureEdgeHandle(handle: FrameLayout, edge: ResizeEdge) {
        val desc = when (edge) {
            ResizeEdge.LEFT -> "Resize left"
            ResizeEdge.RIGHT -> "Resize right"
            ResizeEdge.TOP -> "Resize top"
            ResizeEdge.BOTTOM -> "Resize bottom"
        }
        handle.apply {
            elevation = dp(14).toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = desc
            removeAllViews()
            addView(View(context), LayoutParams(dp(14), dp(14), Gravity.CENTER))
            setOnTouchListener { _, event -> handleEdgeResizeTouch(edge, event) }
        }
    }

    private fun buildWidgetPlacementOverlay() {
        placementOverlay.apply {
            visibility = GONE
            clipChildren = false
            clipToPadding = false
            isClickable = true
            isFocusable = true
            elevation = dp(18).toFloat()
        }
        placementOverlay.addView(
            placementGridCellsContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        placementFrame.apply {
            clipChildren = false
            clipToPadding = false
            elevation = dp(10).toFloat()
        }
        placementNewWidgetHint.apply {
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            visibility = GONE
        }
        placementFrame.addView(
            placementNewWidgetHint,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        placementOverlay.addView(placementFrame, LayoutParams(0, 0))

        configureEdgeHandle(handleLeft, ResizeEdge.LEFT)
        configureEdgeHandle(handleRight, ResizeEdge.RIGHT)
        configureEdgeHandle(handleTop, ResizeEdge.TOP)
        configureEdgeHandle(handleBottom, ResizeEdge.BOTTOM)
        placementOverlay.addView(handleLeft, LayoutParams(dp(36), dp(36)))
        placementOverlay.addView(handleRight, LayoutParams(dp(36), dp(36)))
        placementOverlay.addView(handleTop, LayoutParams(dp(36), dp(36)))
        placementOverlay.addView(handleBottom, LayoutParams(dp(36), dp(36)))

        placementBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
            elevation = dp(16).toFloat()
        }
        placementSizeBadge.apply {
            textSize = 12.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(14), dp(7), dp(14), dp(7))
        }
        placementCancelBtn.apply {
            text = "Cancel"
            textSize = 12.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener { cancelWidgetPlacement() }
        }
        placementConfirmBtn.apply {
            text = "Done"
            textSize = 12.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(18), dp(7), dp(18), dp(7))
            setOnClickListener { commitWidgetPlacement() }
        }
        val barSpacer = View(context)
        placementBar.addView(placementSizeBadge, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        placementBar.addView(barSpacer, LinearLayout.LayoutParams(0, 1, 1f))
        placementBar.addView(placementCancelBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        })
        placementBar.addView(placementConfirmBtn)

        placementOverlay.addView(
            placementBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
                topMargin = dp(8)
            }
        )

        placementFrame.setOnTouchListener { _, event -> handlePlacementBoxTouch(event) }
        addView(placementOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun topHeaderReservePx(): Int =
        if (!isPrimaryPage && (editMode || isInWidgetPlacementMode())) dp(56) else 0

    private fun effectiveBottomReservePx(): Int =
        if (editMode || isInWidgetPlacementMode()) (lastBottomReservedPx - dp(66)).coerceAtLeast(dp(116))
        else lastBottomReservedPx

    fun placementVerticalBandInWindow(): Pair<Int, Int>? {
        val w = placementWidget ?: return null
        val fallbackGridW = (width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        val spanRect = unifiedGrid.spanRectInAncestor(w.row, w.col, w.rowSpan, w.colSpan, this, fallbackGridW)
        getLocationInWindow(winLoc)
        val bandH = dp(196)
        val center = (winLoc[1] + (spanRect.top + spanRect.bottom) * 0.5f).roundToInt()
        val top = (center - bandH / 2).coerceAtLeast(0)
        return top to (top + bandH)
    }

    private fun syncSmartspaceVisibility() {
        if (isPrimaryPage) {
            smartspaceView.visibility = if (editMode || isInWidgetPlacementMode()) INVISIBLE else VISIBLE
        }
    }

    private fun syncContentPaddingAndGrid(forceRelayoutGrid: Boolean = true) {
        val topPad = lastTopInset + dp(12) + topHeaderReservePx()
        contentCol.setPadding(dp(16), topPad, dp(16), effectiveBottomReservePx())
        editModeBar.layoutParams = (editModeBar.layoutParams as LayoutParams).apply {
            topMargin = lastTopInset + dp(6)
        }
        placementBar.layoutParams = (placementBar.layoutParams as LayoutParams).apply {
            topMargin = lastTopInset + dp(6)
        }
        if (forceRelayoutGrid) {
            lastGridSignature = null
            val page = lastRenderedPage
            val layout = lastRenderedLayout
            val catalog = lastRenderedCatalog
            val pipeline = lastRenderedPipeline
            val prefs = lastRenderedPrefs
            if (page != null && layout != null && catalog != null && pipeline != null && prefs != null) {
                renderPage(page, layout, catalog, pipeline, prefs, renderedBadges)
            }
        }
    }

    fun applySystemInsets(topInset: Int, bottomReservedPx: Int) {
        if (lastTopInset == topInset && lastBottomReservedPx == bottomReservedPx) return
        lastTopInset = topInset
        lastBottomReservedPx = bottomReservedPx
        syncContentPaddingAndGrid(forceRelayoutGrid = true)
    }

    fun attachWidgetHost(host: OrbitWidgetHost, manager: AppWidgetManager) {
        this.widgetHost = host
        this.appWidgetManager = manager
        widgetViews.values.forEach { it.attach(host, manager) }
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        smartspaceView.applyPalette(palette)
        widgetViews.values.forEach { it.applyPalette(palette) }
        val pillAlpha = if (palette.isNightMode) 0xCC else 0xE6
        val pillBg = (pillAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val pillStroke = (0x38 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
        val makePill: (Int, Int) -> GradientDrawable = { fill, stroke ->
            GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(fill)
                setStroke(dp(1), stroke)
            }
        }

        editModeBar.background = null
        editModeLabel.background = makePill(pillBg, pillStroke)
        editModeLabel.setTextColor(palette.onSurface)
        editUndoBtn.background = OrbitUi.rippleCard(pillBg, dp(20).toFloat(), palette)
        editUndoBtn.setTextColor(palette.onSurface)
        editDoneBtn.background = OrbitUi.rippleCard(palette.primary, dp(20).toFloat(), palette)
        editDoneBtn.setTextColor(palette.onPrimary)

        unifiedGrid.background = if (editMode) {
            GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(if (palette.isNightMode) 0x0AFFFFFF else 0x0C000000)
                setStroke(dp(1), (0x24 shl 24) or (palette.onSurface and 0x00FFFFFF))
            }
        } else {
            null
        }

        dropHighlightView.background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor((0x1E shl 24) or (palette.primary and 0x00FFFFFF))
            setStroke(dp(2), (0xAA shl 24) or (palette.primary and 0x00FFFFFF))
        }

        placementOverlay.setBackgroundColor(0x00000000)
        placementBar.background = null
        placementSizeBadge.background = makePill(pillBg, pillStroke)
        placementSizeBadge.setTextColor(palette.onSurface)
        placementCancelBtn.background = OrbitUi.rippleCard(pillBg, dp(20).toFloat(), palette)
        placementCancelBtn.setTextColor(palette.onSurface)
        placementConfirmBtn.background = OrbitUi.rippleCard(palette.primary, dp(20).toFloat(), palette)
        placementConfirmBtn.setTextColor(palette.onPrimary)
        placementFrame.background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor((0x10 shl 24) or (palette.primary and 0x00FFFFFF))
            setStroke(dp(3), palette.primary)
        }
        placementNewWidgetHint.setTextColor(palette.onSurface)
        listOf(handleLeft, handleRight, handleTop, handleBottom).forEach { h ->
            (h.getChildAt(0) as? View)?.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.primary)
                setStroke(dp(2), 0xFFFFFFFF.toInt())
            }
        }
    }

    fun setCanUndo(canUndo: Boolean) {
        canUndoState = canUndo
        editUndoBtn.visibility = if (editMode && canUndoState) VISIBLE else GONE
    }

    fun setDragStatusText(status: String?) {
        editModeLabel.text = status ?: DEFAULT_EDIT_HINT
    }

    fun submitSmartspace(cards: List<SmartspaceCard>) {
        if (isPrimaryPage) smartspaceView.submitCards(cards)
    }

    fun isEditMode(): Boolean = editMode

    fun setEditMode(enabled: Boolean) {
        if (editMode == enabled) return
        editMode = enabled
        armedDragIndex = -1
        dragSourceRenderedIdx = -1
        dragSourceWidget = null
        if (!enabled) externalHiddenItemId = null
        clearExternalDragPreview()
        editModeBar.visibility = if (enabled) VISIBLE else GONE
        editUndoBtn.visibility = if (enabled && canUndoState) VISIBLE else GONE
        editModeLabel.text = DEFAULT_EDIT_HINT
        syncSmartspaceVisibility()

        widgetViews.values.forEach { applyWidgetEditVisual(it, enabled) }
        applyPalette(palette)
        syncContentPaddingAndGrid(forceRelayoutGrid = !isPrimaryPage)

        for (i in renderedTiles.indices) {
            val tile = renderedTiles[i]
            val item = renderedItems.getOrNull(i) ?: continue
            tile.setEditMode(enabled, palette) {
                onRemoveItem?.invoke(item)
            }
            if (!enabled) {
                tile.updateBadgeCount(badgeCountFor(item, renderedBadges), palette)
            }
        }
        onEditModeChanged?.invoke(enabled)
    }

    private fun applyWidgetEditVisual(wv: WidgetStackView, enabled: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            wv.foreground = if (enabled) {
                GradientDrawable().apply {
                    cornerRadius = dp(24).toFloat()
                    setStroke(dp(2), (0x77 shl 24) or (palette.primary and 0x00FFFFFF))
                }
            } else {
                null
            }
        }
    }

    fun isInWidgetPlacementMode(): Boolean = placementWidget != null

    fun beginWidgetPlacement(
        initialWidget: HomeWidgetItem,
        isNew: Boolean,
        returnToEditMode: Boolean = false,
        startDragRawX: Float? = null,
        startDragRawY: Float? = null
    ) {
        cancelAllPendingTouches()

        val page = lastRenderedPage
        val cs = initialWidget.colSpan.coerceIn(1, currentCols)
        val rs = initialWidget.rowSpan.coerceIn(1, currentRows)
        placementOtherBlocked = page?.allBlockedWidgetSlots(currentCols, currentRows, excludeWidgetId = initialWidget.id)
            ?: emptySet()

        val (safeCol, safeRow) = if (
            HomeWidgetItem("_test", col = initialWidget.col, row = initialWidget.row, colSpan = cs, rowSpan = rs)
                .occupiedSlots(currentCols, currentRows)
                .none { it in placementOtherBlocked }
        ) {
            initialWidget.col.coerceIn(0, (currentCols - cs).coerceAtLeast(0)) to
                initialWidget.row.coerceIn(0, (currentRows - rs).coerceAtLeast(0))
        } else {
            page?.findBestWidgetPlacement(cs, rs, currentCols, currentRows, initialWidget.id) ?: (0 to 0)
        }

        placementWidget = initialWidget.copy(col = safeCol, row = safeRow, colSpan = cs, rowSpan = rs)
        placementIsNew = isNew
        placementReturnToEditMode = returnToEditMode
        if (editMode) setEditMode(false)
        if (startDragRawX != null && startDragRawY != null) {
            placementDraggingBox = true
            placementDragStartRawX = startDragRawX
            placementDragStartRawY = startDragRawY
            placementStartCol = safeCol
            placementStartRow = safeRow
            OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
        } else {
            placementDraggingBox = false
        }
        placementNewWidgetHint.visibility = if (isNew) VISIBLE else GONE
        placementNewWidgetHint.text = "Drag to place • ${cs}×${rs}"
        placementOverlay.visibility = VISIBLE
        placementOverlay.bringToFront()
        parent?.requestDisallowInterceptTouchEvent(true)
        syncSmartspaceVisibility()
        syncContentPaddingAndGrid(forceRelayoutGrid = !isPrimaryPage)
        onWidgetPlacementChanged?.invoke(true)
        renderPlacementOverlayCells()
        updatePlacementBoxLayout()
    }

    fun cancelWidgetPlacement() {
        val pending = placementWidget ?: return
        val wasNew = placementIsNew
        val returnToEdit = placementReturnToEditMode
        clearPlacementOverlayState()
        if (returnToEdit) setEditMode(true)
        syncContentPaddingAndGrid(forceRelayoutGrid = true)
        onCancelWidgetPlacement?.invoke(pending, wasNew)
    }

    private fun commitWidgetPlacement() {
        val pending = placementWidget ?: return
        val wasNew = placementIsNew
        val returnToEdit = placementReturnToEditMode
        clearPlacementOverlayState()
        if (returnToEdit) setEditMode(true)
        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
        onCommitWidgetPlacement?.invoke(pending, wasNew)
    }

    private fun clearPlacementOverlayState() {
        placementWidget = null
        placementIsNew = false
        placementReturnToEditMode = false
        placementOtherBlocked = emptySet()
        placementDraggingBox = false
        placementOverlay.visibility = GONE
        placementGridCellsContainer.removeAllViews()
        parent?.requestDisallowInterceptTouchEvent(false)
        syncSmartspaceVisibility()
        syncContentPaddingAndGrid(forceRelayoutGrid = !isPrimaryPage)
        onWidgetPlacementChanged?.invoke(false)
    }

    private fun renderPlacementOverlayCells() {
        placementGridCellsContainer.removeAllViews()
        val fallbackGridW = (width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        val cellStroke = (0x1A shl 24) or (palette.onSurface and 0x00FFFFFF)
        val blockedColor = 0x1EE57373
        for (r in 0 until currentRows) {
            for (c in 0 until currentCols) {
                val rect = unifiedGrid.cellRectInAncestor(r, c, this, fallbackGridW)
                val inset = dp(5).toFloat()
                val slotIdx = r * currentCols + c
                val cellOutline = View(context).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(16).toFloat()
                        setColor(if (slotIdx in placementOtherBlocked) blockedColor else 0x06FFFFFF)
                        setStroke(dp(1), cellStroke)
                    }
                    translationX = rect.left + inset
                    translationY = rect.top + inset
                }
                placementGridCellsContainer.addView(
                    cellOutline,
                    LayoutParams(
                        (rect.width - inset * 2).roundToInt().coerceAtLeast(1),
                        (rect.height - inset * 2).roundToInt().coerceAtLeast(1)
                    )
                )
            }
        }
    }

    private fun updatePlacementBoxLayout() {
        val w = placementWidget ?: return
        if (!placementIsNew) {
            val wv = widgetViews[w.id]
            if (wv != null && wv.parent === unifiedGrid) {
                val lp = wv.layoutParams as? HomeCellGrid.CellLayoutParams
                if (lp == null || lp.row != w.row || lp.col != w.col || lp.rowSpan != w.rowSpan || lp.colSpan != w.colSpan) {
                    val cellH = unifiedGrid.cellHeightPx.takeIf { it > 0 } ?: dp(92)
                    val colW = ((unifiedGrid.width.takeIf { it > 0 } ?: (width - dp(32))) / currentCols.coerceAtLeast(1)).coerceAtLeast(1)
                    val ins = unifiedGrid.widgetInsets(colW, cellH)
                    val snappedH = (w.rowSpan * cellH - ins.top - ins.bottom).coerceAtLeast(dp(56))
                    wv.setSnappedHeightPx(snappedH)
                    wv.layoutParams = HomeCellGrid.CellLayoutParams(
                        row = w.row,
                        col = w.col,
                        rowSpan = w.rowSpan,
                        colSpan = w.colSpan,
                        isWidget = true
                    )
                    wv.bringToFront()
                    unifiedGrid.requestLayout()
                }
            }
        } else {
            placementNewWidgetHint.text = "Drag to place • ${w.colSpan} × ${w.rowSpan}"
        }

        val fallbackGridW = (width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        val spanRect = unifiedGrid.widgetRectInAncestor(w.row, w.col, w.rowSpan, w.colSpan, this, fallbackGridW)
        val boxLeft = spanRect.left
        val boxTop = spanRect.top
        val boxW = spanRect.width.roundToInt().coerceAtLeast(dp(60))
        val boxH = spanRect.height.roundToInt().coerceAtLeast(dp(60))

        placementFrame.layoutParams = (placementFrame.layoutParams as LayoutParams).apply {
            width = boxW
            height = boxH
        }
        placementFrame.translationX = boxLeft
        placementFrame.translationY = boxTop

        val hHalf = dp(18).toFloat()
        handleLeft.translationX = boxLeft - hHalf
        handleLeft.translationY = boxTop + boxH * 0.5f - hHalf

        handleRight.translationX = boxLeft + boxW - hHalf
        handleRight.translationY = boxTop + boxH * 0.5f - hHalf

        handleTop.translationX = boxLeft + boxW * 0.5f - hHalf
        handleTop.translationY = boxTop - hHalf

        handleBottom.translationX = boxLeft + boxW * 0.5f - hHalf
        handleBottom.translationY = boxTop + boxH - hHalf

        placementSizeBadge.text = "${w.colSpan} × ${w.rowSpan}"
    }

    private fun handleEdgeResizeTouch(edge: ResizeEdge, event: MotionEvent): Boolean {
        val w = placementWidget ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                placementDragStartRawX = event.rawX
                placementDragStartRawY = event.rawY
                placementStartCol = w.col
                placementStartRow = w.row
                placementStartColSpan = w.colSpan
                placementStartRowSpan = w.rowSpan
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val colW = (unifiedGrid.width.takeIf { it > 0 } ?: (width - dp(32))).toFloat() / currentCols
                val cellH = unifiedGrid.cellHeightPx.takeIf { it > 0 }?.toFloat() ?: dp(92).toFloat()
                val dCols = ((event.rawX - placementDragStartRawX) / colW).roundToInt()
                val dRows = ((event.rawY - placementDragStartRawY) / cellH).roundToInt()

                var newCol = placementStartCol
                var newRow = placementStartRow
                var newColSpan = placementStartColSpan
                var newRowSpan = placementStartRowSpan
                when (edge) {
                    ResizeEdge.LEFT -> {
                        val dc = dCols.coerceIn(-placementStartCol, placementStartColSpan - 1)
                        newCol = placementStartCol + dc
                        newColSpan = placementStartColSpan - dc
                    }
                    ResizeEdge.RIGHT -> {
                        newColSpan = (placementStartColSpan + dCols).coerceIn(1, (currentCols - placementStartCol).coerceAtLeast(1))
                    }
                    ResizeEdge.TOP -> {
                        val dr = dRows.coerceIn(-placementStartRow, placementStartRowSpan - 1)
                        newRow = placementStartRow + dr
                        newRowSpan = placementStartRowSpan - dr
                    }
                    ResizeEdge.BOTTOM -> {
                        newRowSpan = (placementStartRowSpan + dRows).coerceIn(1, (currentRows - placementStartRow).coerceAtLeast(1))
                    }
                }
                if (newCol != w.col || newRow != w.row || newColSpan != w.colSpan || newRowSpan != w.rowSpan) {
                    val occ = HomeWidgetItem("_chk", col = newCol, row = newRow, colSpan = newColSpan, rowSpan = newRowSpan)
                        .occupiedSlots(currentCols, currentRows)
                    if (occ.none { it in placementOtherBlocked }) {
                        placementWidget = w.copy(col = newCol, row = newRow, colSpan = newColSpan, rowSpan = newRowSpan)
                        OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                        updatePlacementBoxLayout()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    private fun handlePlacementBoxTouch(event: MotionEvent): Boolean {
        val w = placementWidget ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                placementDraggingBox = true
                placementDragStartRawX = event.rawX
                placementDragStartRawY = event.rawY
                placementStartCol = w.col
                placementStartRow = w.row
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!placementDraggingBox) return true
                val colW = (unifiedGrid.width.takeIf { it > 0 } ?: (width - dp(32))).toFloat() / currentCols
                val cellH = unifiedGrid.cellHeightPx.takeIf { it > 0 }?.toFloat() ?: dp(92).toFloat()
                val dCols = ((event.rawX - placementDragStartRawX) / colW).roundToInt()
                val dRows = ((event.rawY - placementDragStartRawY) / cellH).roundToInt()
                val targetCol = (placementStartCol + dCols).coerceIn(0, (currentCols - w.colSpan).coerceAtLeast(0))
                val targetRow = (placementStartRow + dRows).coerceIn(0, (currentRows - w.rowSpan).coerceAtLeast(0))
                if (targetCol != w.col || targetRow != w.row) {
                    val occ = HomeWidgetItem("_chk", col = targetCol, row = targetRow, colSpan = w.colSpan, rowSpan = w.rowSpan)
                        .occupiedSlots(currentCols, currentRows)
                    if (occ.none { it in placementOtherBlocked }) {
                        placementWidget = w.copy(col = targetCol, row = targetRow)
                        OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                        updatePlacementBoxLayout()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                placementDraggingBox = false
                return true
            }
        }
        return true
    }

    private val tilePool = HashMap<String, IconTileView>(24)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h <= 0 || h == oldh) return
        val isPostLayoutResize = oldh > 0
        if (!isPostLayoutResize && currentRows > 0 &&
            computeSharedCellHeightPx(currentRows) == unifiedGrid.cellHeightPx
        ) {
            return
        }
        post {
            val page = lastRenderedPage
            val layout = lastRenderedLayout
            val catalog = lastRenderedCatalog
            val pipeline = lastRenderedPipeline
            val prefs = lastRenderedPrefs
            if (page != null && layout != null && catalog != null && pipeline != null && prefs != null) {
                if (isPostLayoutResize) {
                    lastGridSignature = null
                }
                renderPage(page, layout, catalog, pipeline, prefs, renderedBadges)
            }
        }
    }

    private fun computeSharedCellHeightPx(totalRows: Int): Int {
        val containerH = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val baseAvailH = (containerH - lastTopInset - effectiveBottomReservePx() - dp(16)).coerceAtLeast(dp(360))
        val smartspaceReserve = if (isPrimaryPage) {
            (smartspaceView.height.takeIf { it > 0 } ?: dp(92)) + dp(8)
        } else {
            0
        }
        val gridAvailH = (baseAvailH - smartspaceReserve - topHeaderReservePx()).coerceAtLeast(dp(260))
        // Shared baseline height keeps row metrics identical between Smartspace Screen 1 and 6-row Screen 2/3.
        val sharedCellH = (baseAvailH / 6).coerceIn(dp(80), dp(100))
        val maxFitH = (gridAvailH / totalRows.coerceAtLeast(1)).coerceAtLeast(dp(74))
        return minOf(sharedCellH, maxFitH)
    }

    fun renderPage(
        page: HomePage,
        layout: OrbitLayout,
        catalog: AppCatalog,
        iconPipeline: IconPipeline,
        prefs: OrbitPrefs,
        badges: Map<String, Int>
    ) {
        lastRenderedPage = page
        lastRenderedLayout = layout
        lastRenderedCatalog = catalog
        lastRenderedPipeline = iconPipeline
        lastRenderedPrefs = prefs
        renderedBadges = badges

        val cols = prefs.gridColumns.coerceIn(3, 6)
        val rows = page.gridRows(isPrimaryPage, prefs.gridRows)
        val cellH = computeSharedCellHeightPx(rows)
        val effectiveWidgets = page.effectiveWidgets(cols, rows)
        val blockedSlots = page.allBlockedWidgetSlots(cols, rows)

        currentCols = cols
        currentRows = rows
        currentCapacity = cols * rows
        currentBlockedSlots = blockedSlots

        unifiedGrid.columns = cols
        unifiedGrid.rows = rows
        unifiedGrid.cellHeightPx = cellH

        val resolvedSlotsMap = page.resolveSlots(currentCapacity, blockedSlots)
        val slotEntries = ArrayList<Triple<Int, WorkspaceItem, AppEntry?>>(resolvedSlotsMap.size)
        for ((slotIdx, item) in resolvedSlotsMap) {
            when (item) {
                is WorkspaceItem.App -> {
                    val entry = catalog.find(item.key) ?: continue
                    slotEntries += Triple(slotIdx, item, entry)
                }
                is WorkspaceItem.Folder -> {
                    slotEntries += Triple(slotIdx, item, null)
                }
            }
        }

        val sig = buildString {
            append(cols).append('|').append(rows).append('|').append(cellH).append('|')
            append(editMode).append('|').append(palette.paletteHash).append('|')
            append(prefs.focusMode.name).append('|').append(prefs.mindfulPackages.size).append('|')
            append(prefs.showHomeLabels).append('|').append(prefs.iconShape.name).append('|')
            append(prefs.themedIcons).append('|').append(prefs.autoMonochrome).append('|')
            append(prefs.blurEnabled).append('|')
            for (w in effectiveWidgets) {
                append("W:").append(w.id).append('@').append(w.col).append(',').append(w.row)
                    .append(',').append(w.colSpan).append('x').append(w.rowSpan)
                    .append('#').append(w.activeIndex).append(':')
                w.widgetIds.forEach { append(it).append(',') }
                append(';')
            }
            for ((slotIdx, item, _) in slotEntries) {
                append(slotIdx).append('@')
                when (item) {
                    is WorkspaceItem.App -> {
                        append(item.id).append(':').append(item.key.storageKey)
                        append(':').append(layout.popupWidgets.containsKey(item.key.storageKey))
                        append(':').append(layout.iconSwipeDownShortcuts[item.key.storageKey].orEmpty()).append(';')
                    }
                    is WorkspaceItem.Folder -> {
                        append(item.id).append(':').append(item.title).append(':').append(item.isCoverFolder).append(':')
                        item.apps.forEach { append(it.storageKey).append(',') }
                        append(';')
                    }
                }
            }
        }

        if (sig == lastGridSignature && renderedTiles.size == slotEntries.size) {
            if (!editMode) {
                for (i in renderedTiles.indices) {
                    val item = slotEntries[i].second
                    renderedTiles[i].updateBadgeCount(badgeCountFor(item, badges), palette)
                }
            }
            return
        }

        lastGridSignature = sig
        unifiedGrid.removeAllViews()

        // Bind placed widgets first onto their spanned grid cells
        val activeWidgetKeys = effectiveWidgets.mapTo(HashSet()) { it.id }
        widgetViews.keys.retainAll(activeWidgetKeys)
        val colWForWidgets = ((unifiedGrid.width.takeIf { it > 0 } ?: (width - dp(32)).coerceAtLeast(dp(220))) / cols.coerceAtLeast(1)).coerceAtLeast(1)
        val widgetIns = unifiedGrid.widgetInsets(colWForWidgets, cellH)
        for (w in effectiveWidgets) {
            val wv = widgetViews.getOrPut(w.id) {
                WidgetStackView(context).also { created ->
                    val host = widgetHost
                    val mgr = appWidgetManager
                    if (host != null && mgr != null) created.attach(host, mgr)
                    created.applyPalette(palette)
                }
            }
            val snappedH = (w.rowSpan * cellH - widgetIns.top - widgetIns.bottom).coerceAtLeast(dp(56))
            wv.setSnappedHeightPx(snappedH)
            wv.bindConfig(
                WidgetStackConfig(
                    widgetIds = w.widgetIds,
                    activeIndex = w.activeIndex,
                    heightDp = (snappedH / resources.displayMetrics.density).roundToInt(),
                    dismissedEmpty = true
                )
            )
            wv.onOpenStackMenu = { onOpenWidgetMenu?.invoke(w) }
            wv.onCycleWidget = { nextIdx -> onCycleWidgetItem?.invoke(w.id, nextIdx) }
            applyWidgetEditVisual(wv, editMode)
            unifiedGrid.addView(
                wv,
                HomeCellGrid.CellLayoutParams(
                    row = w.row,
                    col = w.col,
                    rowSpan = w.rowSpan,
                    colSpan = w.colSpan,
                    isWidget = true
                )
            )
        }

        // Bind app and folder tiles onto unblocked slots, reusing pooled IconTileViews by stable item.id
        val itemsOut = ArrayList<WorkspaceItem>(slotEntries.size)
        val slotsOut = ArrayList<Int>(slotEntries.size)
        val tilesOut = ArrayList<IconTileView>(slotEntries.size)
        val slotLookupMap = HashMap<Int, Int>(slotEntries.size)
        val activeTileIds = HashSet<String>(slotEntries.size * 2)

        for ((renderedIdx, triple) in slotEntries.withIndex()) {
            val (slotIdx, item, resolvedApp) = triple
            val row = slotIdx / cols
            val col = slotIdx % cols
            if (row !in 0 until rows || col !in 0 until cols) continue

            activeTileIds += item.id
            val tile = tilePool.getOrPut(item.id) { IconTileView(context) }
            tile.cancelPendingLongPress()
            SpringPhysics.resetTransforms(tile)
            tile.alpha = 1f
            tile.enableLongPressDrag = true
            tile.onLongPressArmed = {
                if (!editMode && !isInWidgetPlacementMode() && touchMode == TouchMode.IDLE && renderedIdx in renderedTiles.indices) {
                    armedDragIndex = renderedIdx
                    touchMode = TouchMode.DRAG_ARMED
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            when (item) {
                is WorkspaceItem.App -> {
                    val entry = resolvedApp ?: continue
                    val count = badges[entry.key.packageName] ?: 0
                    val hasPopup = layout.popupWidgets.containsKey(entry.key.storageKey)
                    val hasSwipeDown = layout.iconSwipeDownShortcuts.containsKey(entry.key.storageKey)
                    tile.bindApp(
                        entry = entry,
                        iconPipeline = iconPipeline,
                        palette = palette,
                        prefs = prefs,
                        badgeCount = count,
                        hasPopupWidget = hasPopup,
                        showLabel = prefs.showHomeLabels,
                        iconSizeDp = 59
                    )
                    tile.onClick = { onAppClick?.invoke(entry, tile) }
                    tile.onLongPress = { onAppLongPress?.invoke(entry, item, tile) }
                    tile.onSwipeUp = { onAppSwipeUp?.invoke(entry, tile) }
                    tile.onSwipeDown = if (hasSwipeDown) { { onAppSwipeDown?.invoke(entry, tile) } } else null
                }

                is WorkspaceItem.Folder -> {
                    val folderBadges = item.apps.sumOf { badges[it.packageName] ?: 0 }
                    tile.bindFolder(
                        folder = item,
                        catalog = catalog,
                        iconPipeline = iconPipeline,
                        palette = palette,
                        prefs = prefs,
                        badgeCount = folderBadges,
                        showLabel = prefs.showHomeLabels,
                        iconSizeDp = 59
                    )
                    if (item.isCoverFolder) {
                        tile.onClick = {
                            val first = item.apps.firstOrNull()?.let { catalog.find(it) }
                            if (first != null) onAppClick?.invoke(first, tile) else onFolderClick?.invoke(item, tile)
                        }
                        tile.onSwipeUp = { onFolderClick?.invoke(item, tile) }
                    } else {
                        tile.onClick = { onFolderClick?.invoke(item, tile) }
                        tile.onSwipeUp = null
                    }
                    tile.onSwipeDown = null
                    tile.onLongPress = { onFolderLongPress?.invoke(item, tile) }
                }
            }

            tile.setEditMode(editMode, palette) {
                onRemoveItem?.invoke(item)
            }
            if (!editMode) {
                tile.updateBadgeCount(badgeCountFor(item, badges), palette)
            }
            tile.alpha = expectedTileAlpha(item, resolvedApp)

            unifiedGrid.addView(tile, HomeCellGrid.CellLayoutParams(row = row, col = col))
            itemsOut += item
            slotsOut += slotIdx
            tilesOut += tile
            slotLookupMap[slotIdx] = renderedIdx
        }
        tilePool.keys.retainAll(activeTileIds)

        renderedItems = itemsOut
        renderedSlots = slotsOut
        renderedTiles = tilesOut
        slotToRenderedIndex = slotLookupMap
        unifiedGrid.requestLayout()

        if (isInWidgetPlacementMode()) {
            renderPlacementOverlayCells()
            updatePlacementBoxLayout()
        }
    }

    private fun expectedTileAlpha(item: WorkspaceItem, resolvedApp: AppEntry?): Float {
        if (externalHiddenItemId == item.id) return 0f
        val prefs = lastRenderedPrefs
        if (prefs != null && item is WorkspaceItem.App && resolvedApp != null &&
            FocusModeFilter.shouldDimApp(
                pkg = resolvedApp.key.packageName,
                isWorkProfile = resolvedApp.profile == ProfileKind.WORK,
                focusMode = prefs.focusMode,
                mindfulPackages = prefs.mindfulPackages
            )
        ) {
            return 0.52f
        }
        return 1f
    }

    private fun badgeCountFor(item: WorkspaceItem, badges: Map<String, Int>): Int = when (item) {
        is WorkspaceItem.App -> badges[item.key.packageName] ?: 0
        is WorkspaceItem.Folder -> item.apps.sumOf { badges[it.packageName] ?: 0 }
    }

    fun cancelAllPendingTouches() {
        widgetViews.values.forEach { it.cancelAllPendingTouch() }
        for (i in renderedTiles.indices) {
            renderedTiles[i].cancelPendingLongPress()
        }
        armedDragIndex = -1
        dragSourceRenderedIdx = -1
        dragSourceWidget = null
        touchMode = TouchMode.IDLE
        swipeDownTriggered = false
    }

    private fun cancelGestureDetector(ev: MotionEvent) {
        val cancel = MotionEvent.obtain(ev)
        cancel.action = MotionEvent.ACTION_CANCEL
        gestureDetector.onTouchEvent(cancel)
        cancel.recycle()
    }

    private fun isPointInAnyClaimingWidget(x: Float, y: Float): Boolean {
        for (wv in widgetViews.values) {
            if (wv.visibility != VISIBLE) continue
            val r = rectInSelf(wv)
            if (x in r.left..r.right && y in r.top..r.bottom) {
                return wv.shouldClaimVerticalSwipe()
            }
        }
        return false
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (isInWidgetPlacementMode()) {
            return super.dispatchTouchEvent(ev)
        }
        val externalActive = isExternalDragActive?.invoke() == true
        if (!editMode && !externalActive) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchMode = TouchMode.IDLE
                    swipeDownTriggered = false
                    interceptDownX = ev.x
                    interceptDownY = ev.y
                    interceptDownInWidget = isPointInAnyClaimingWidget(ev.x, ev.y)
                    interceptDownOnSwipeDownTile = findRenderedTileAt(ev.x, ev.y).let { idx ->
                        idx >= 0 && renderedTiles[idx].hasSwipeDownShortcut
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                }

                MotionEvent.ACTION_MOVE -> {
                    if (touchMode == TouchMode.IDLE && armedDragIndex < 0) {
                        val dx = ev.x - interceptDownX
                        val dy = ev.y - interceptDownY
                        if (abs(dx) > touchSlop * 0.55f || abs(dy) > touchSlop * 0.55f) {
                            when {
                                abs(dx) >= abs(dy) * 1.1f -> {
                                    touchMode = TouchMode.HORIZONTAL_PAGER
                                    cancelGestureDetector(ev)
                                    widgetViews.values.forEach { it.cancelAllPendingTouch() }
                                    for (i in renderedTiles.indices) {
                                        renderedTiles[i].cancelPendingLongPress()
                                    }
                                    parent?.requestDisallowInterceptTouchEvent(false)
                                }

                                !interceptDownInWidget && !interceptDownOnSwipeDownTile && dy > 0f && dy > abs(dx) * 0.6f -> {
                                    touchMode = TouchMode.SWIPE_DOWN
                                    swipeDownTriggered = false
                                    cancelGestureDetector(ev)
                                    widgetViews.values.forEach { it.cancelAllPendingTouch() }
                                    for (i in renderedTiles.indices) {
                                        renderedTiles[i].cancelPendingLongPress()
                                    }
                                }

                                !interceptDownInWidget && dy < 0f && abs(dy) > abs(dx) * 1.15f -> {
                                    touchMode = TouchMode.SWIPE_UP
                                    cancelGestureDetector(ev)
                                    widgetViews.values.forEach { it.cancelAllPendingTouch() }
                                }

                                interceptDownInWidget && abs(dy) > touchSlop * 0.7f -> {
                                    touchMode = TouchMode.WIDGET_VERTICAL
                                    cancelGestureDetector(ev)
                                }
                            }
                        }
                    }
                }
            }
        }
        val handled = super.dispatchTouchEvent(ev)
        if (isExternalDragActive?.invoke() != true && !isInWidgetPlacementMode() &&
            dragSourceWidget == null && dragSourceRenderedIdx < 0 &&
            (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL)
        ) {
            touchMode = TouchMode.IDLE
            swipeDownTriggered = false
            interceptDownInWidget = false
            interceptDownOnSwipeDownTile = false
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return handled
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isInWidgetPlacementMode()) {
            return false
        }
        if (editMode) {
            return handleEditModeIntercept(ev)
        }
        if (touchMode == TouchMode.SWIPE_DOWN) {
            return true
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                armedDragIndex = -1
                armedDownX = ev.x
                armedDownY = ev.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (armedDragIndex >= 0) {
                    val dx = ev.x - armedDownX
                    val dy = ev.y - armedDownY
                    if (abs(dx) > touchSlop * 0.45f || abs(dy) > touchSlop * 0.45f) {
                        val src = armedDragIndex
                        armedDragIndex = -1
                        touchMode = TouchMode.IDLE
                        val child = renderedTiles.getOrNull(src)
                        val item = renderedItems.getOrNull(src)
                        if (child != null && item != null) {
                            child.cancelPendingLongPress()
                            val rect = rectInSelf(child)
                            val offsetX = (armedDownX - rect.left).coerceIn(0f, child.width.toFloat())
                            val offsetY = (armedDownY - rect.top).coerceIn(0f, child.height.toFloat())
                            val started = onBeginExternalDrag?.invoke(
                                item,
                                child,
                                ev.rawX,
                                ev.rawY,
                                offsetX,
                                offsetY
                            ) == true
                            if (started) {
                                return true
                            }
                        }
                    }
                    return false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (armedDragIndex >= 0) {
                    armedDragIndex = -1
                    touchMode = TouchMode.IDLE
                    if (isExternalDragActive?.invoke() != true) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
        }
        return false
    }

    private fun handleEditModeIntercept(ev: MotionEvent): Boolean {
        if (isExternalDragActive?.invoke() == true) {
            return false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragSourceRenderedIdx = -1
                dragSourceWidget = null
                val hitIdx = findRenderedTileAt(ev.x, ev.y)
                if (hitIdx >= 0) {
                    val child = renderedTiles.getOrNull(hitIdx) ?: return false
                    val rect = rectInSelf(child)
                    if (child.isPointInRemoveBadge(ev.x - rect.left, ev.y - rect.top)) {
                        return false
                    }
                    dragSourceRenderedIdx = hitIdx
                    dragDownX = ev.x
                    dragDownY = ev.y
                    dragTouchOffsetX = ev.x - rect.left
                    dragTouchOffsetY = ev.y - rect.top
                    parent?.requestDisallowInterceptTouchEvent(true)
                } else {
                    val hitWidget = findWidgetAt(ev.x, ev.y)
                    if (hitWidget != null) {
                        dragSourceWidget = hitWidget
                        dragDownX = ev.x
                        dragDownY = ev.y
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragSourceRenderedIdx >= 0) {
                    val dx = ev.x - dragDownX
                    val dy = ev.y - dragDownY
                    if (abs(dx) > touchSlop * 0.45f || abs(dy) > touchSlop * 0.45f) {
                        val src = dragSourceRenderedIdx
                        dragSourceRenderedIdx = -1
                        val child = renderedTiles.getOrNull(src)
                        val item = renderedItems.getOrNull(src)
                        if (child != null && item != null) {
                            val started = onBeginExternalDrag?.invoke(
                                item,
                                child,
                                ev.rawX,
                                ev.rawY,
                                dragTouchOffsetX,
                                dragTouchOffsetY
                            ) == true
                            if (started) {
                                return true
                            }
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                val src = dragSourceRenderedIdx
                dragSourceRenderedIdx = -1
                parent?.requestDisallowInterceptTouchEvent(false)
                if (src >= 0) {
                    val dx = ev.x - dragDownX
                    val dy = ev.y - dragDownY
                    if (abs(dx) <= touchSlop * 0.45f && abs(dy) <= touchSlop * 0.45f) {
                        val item = renderedItems.getOrNull(src)
                        val tile = renderedTiles.getOrNull(src)
                        if (item is WorkspaceItem.Folder && tile != null) {
                            onFolderClick?.invoke(item, tile)
                            return true
                        }
                    }
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                dragSourceRenderedIdx = -1
                if (isExternalDragActive?.invoke() != true) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isInWidgetPlacementMode()) {
            if (placementDraggingBox) {
                handlePlacementBoxTouch(event)
            }
            return true
        }
        if (isExternalDragActive?.invoke() == true) {
            return true
        }
        val activeWidget = dragSourceWidget
        if (editMode && activeWidget != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - dragDownX
                    val dy = event.y - dragDownY
                    if (abs(dx) > touchSlop * 0.45f || abs(dy) > touchSlop * 0.45f) {
                        dragSourceWidget = null
                        beginWidgetPlacement(
                            initialWidget = activeWidget,
                            isNew = false,
                            returnToEditMode = true,
                            startDragRawX = event.rawX,
                            startDragRawY = event.rawY
                        )
                        handlePlacementBoxTouch(event)
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    dragSourceWidget = null
                    parent?.requestDisallowInterceptTouchEvent(false)
                    beginWidgetPlacement(
                        initialWidget = activeWidget,
                        isNew = false,
                        returnToEditMode = true
                    )
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragSourceWidget = null
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return true
        }
        if (touchMode == TouchMode.SWIPE_DOWN) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (!swipeDownTriggered && event.y - interceptDownY >= dp(28)) {
                        swipeDownTriggered = true
                        OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                        onSwipeDown?.invoke()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val fireNow = !swipeDownTriggered && event.y - interceptDownY >= dp(18)
                    touchMode = TouchMode.IDLE
                    swipeDownTriggered = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (fireNow) onSwipeDown?.invoke()
                }
                MotionEvent.ACTION_CANCEL -> {
                    touchMode = TouchMode.IDLE
                    swipeDownTriggered = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return true
        }
        return gestureDetector.onTouchEvent(event) || super.onTouchEvent(event)
    }

    fun setExternalDragSourceHidden(itemId: String, hidden: Boolean) {
        externalHiddenItemId = if (hidden) itemId else null
        for (i in renderedItems.indices) {
            if (renderedItems[i].id == itemId) {
                renderedTiles.getOrNull(i)?.alpha = if (hidden) 0f else 1f
            }
        }
    }

    private fun buildAllCellRects(): List<DragSlotRect> {
        val fallbackGridW = (width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        val out = ArrayList<DragSlotRect>(currentCapacity)
        for (slot in 0 until currentCapacity) {
            val row = slot / currentCols
            val col = slot % currentCols
            out += unifiedGrid.cellRectInAncestor(row, col, this, fallbackGridW)
        }
        return out
    }

    fun getCellWindowTopLeft(slotIndex: Int): Pair<Float, Float>? {
        val rect = extCellRects.getOrNull(slotIndex) ?: buildAllCellRects().getOrNull(slotIndex) ?: return null
        getLocationInWindow(winLoc)
        return (winLoc[0] + rect.left) to (winLoc[1] + rect.top)
    }

    fun peekExternalDropTarget(): ExternalDropTarget? = extDropTarget

    fun hideDropHighlightOnly() {
        dropHighlightView.visibility = GONE
    }

    fun updateExternalDrag(
        probeWindowX: Float,
        probeWindowY: Float,
        isSamePage: Boolean,
        sourceItemId: String,
        pointerSpeedDpPerSec: Float = 0f,
        isFinalDrop: Boolean = false
    ) {
        getLocationInWindow(winLoc)
        val localX = probeWindowX - winLoc[0]
        val localY = probeWindowY - winLoc[1]

        val cells = buildAllCellRects()
        extCellRects = cells
        extMergeSourceId = sourceItemId
        if (cells.isEmpty()) {
            extDropTarget = ExternalDropTarget(slotIndex = 0, isMerge = false, targetItemId = null)
            return
        }

        val nearestCell = HomeDragMath.findNearestSlot(localX, localY, cells, dp(72).toFloat(), currentBlockedSlots)
        if (nearestCell < 0) {
            mainHandler.removeCallbacks(extDisplaceDwellRunnable)
            pendingDisplaceSlot = -1
            disarmExternalMerge()
            dropHighlightView.visibility = GONE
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
        val zone = HomeDragMath.classifyCellZone(
            x = localX,
            y = localY,
            slot = cellRect,
            isOccupiedByOther = isOccupiedByOther,
            currentlyMergingSameCell = (extHoveredMerge && extHoveredCell == nearestCell)
        )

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
            extDropTarget = if (zone == DragCellZone.MERGE_CORE && isOccupiedByOther) {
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
                    OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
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
                dropHighlightView.visibility = GONE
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

        val occupiedIdBySlot = HashMap<Int, String>(renderedItems.size)
        for (i in renderedItems.indices) {
            occupiedIdBySlot[renderedSlots[i]] = renderedItems[i].id
        }
        val shiftedTargets = HomeDragMath.computeCellDropPreviewShifts(
            occupiedSlots = occupiedIdBySlot,
            movingItemId = if (pendingDisplaceIsSamePage) extMergeSourceId else null,
            targetSlot = targetSlot,
            capacity = currentCapacity,
            blockedSlots = currentBlockedSlots
        )
        OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
        animateTilesToTargetCells(shiftedTargets, extMergeSourceId, cells)
    }

    private fun itemDisplayHint(item: WorkspaceItem): String = when (item) {
        is WorkspaceItem.Folder -> item.title
        is WorkspaceItem.App -> "app"
    }

    private fun showDropHighlight(cellRect: DragSlotRect) {
        val inset = dp(4).toFloat()
        val w = (cellRect.width - inset * 2).roundToInt().coerceAtLeast(1)
        val h = (cellRect.height - inset * 2).roundToInt().coerceAtLeast(1)
        val lp = dropHighlightView.layoutParams as LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            dropHighlightView.layoutParams = lp
        }
        val targetX = cellRect.left + inset
        val targetY = cellRect.top + inset
        if (dropHighlightView.visibility != VISIBLE) {
            dropHighlightView.translationX = targetX
            dropHighlightView.translationY = targetY
            dropHighlightView.visibility = VISIBLE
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

    fun consumeExternalDropTarget(): ExternalDropTarget? {
        val target = extDropTarget
        clearExternalDragPreview()
        return target
    }

    fun clearExternalDragPreview() {
        mainHandler.removeCallbacks(extMergeArmRunnable)
        mainHandler.removeCallbacks(extDisplaceDwellRunnable)
        pendingDisplaceSlot = -1
        dropHighlightView.visibility = GONE
        onMergePreviewChanged?.invoke(false)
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
            if (item != null && item.id != externalHiddenItemId) {
                val appEntry = (item as? WorkspaceItem.App)?.let { lastRenderedCatalog?.find(it.key) }
                child.alpha = expectedTileAlpha(item, appEntry)
            }
        }
        extHoveredCell = -1
        extHoveredMerge = false
        extMergeCandidateCell = -1
        extCellRects = emptyList()
        extDropTarget = null
        if (editMode) {
            editModeLabel.text = DEFAULT_EDIT_HINT
        }
    }

    private fun armExternalMergeIfValid() {
        val candCell = extMergeCandidateCell
        val rIdx = slotToRenderedIndex[candCell] ?: return
        val targetItem = renderedItems.getOrNull(rIdx) ?: return
        val targetTile = renderedTiles.getOrNull(rIdx) ?: return
        if (targetItem.id == extMergeSourceId) return

        extHoveredMerge = true
        extHoveredCell = candCell
        dropHighlightView.visibility = GONE
        resetTilePreviewPositions()
        targetTile.setMergeHighlight(true, palette)
        onMergePreviewChanged?.invoke(true)
        OrbitUi.haptic(this, HapticFeedbackConstants.LONG_PRESS)
        editModeLabel.text = "Release to group into folder"
        extDropTarget = ExternalDropTarget(
            slotIndex = candCell,
            isMerge = true,
            targetItemId = targetItem.id
        )
    }

    private fun disarmExternalMerge() {
        val prevIdx = slotToRenderedIndex[extHoveredCell]
        if (prevIdx != null) {
            renderedTiles.getOrNull(prevIdx)?.setMergeHighlight(false, palette)
        }
        if (extHoveredMerge) {
            onMergePreviewChanged?.invoke(false)
        }
        extHoveredMerge = false
        extMergeCandidateCell = -1
        mainHandler.removeCallbacks(extMergeArmRunnable)
        if (editMode) {
            editModeLabel.text = DEFAULT_EDIT_HINT
        }
    }

    private fun resetTilePreviewPositions() {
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

    private fun rectInSelf(child: View): DragSlotRect {
        var l = 0f
        var t = 0f
        var cur: View? = child
        while (cur != null && cur !== this) {
            l += cur.left
            t += cur.top
            cur = cur.parent as? View
        }
        return DragSlotRect(l, t, l + child.width, t + child.height)
    }

    private fun findRenderedTileAt(x: Float, y: Float): Int {
        for (i in renderedTiles.indices) {
            val r = rectInSelf(renderedTiles[i])
            if (x in r.left..r.right && y in r.top..r.bottom) return i
        }
        return -1
    }

    private fun findWidgetAt(x: Float, y: Float): HomeWidgetItem? {
        val widgets = lastRenderedPage?.effectiveWidgets(currentCols, currentRows).orEmpty()
        for (w in widgets) {
            val wv = widgetViews[w.id] ?: continue
            if (wv.visibility != VISIBLE) continue
            val r = rectInSelf(wv)
            if (x in r.left..r.right && y in r.top..r.bottom) return w
        }
        return null
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(extMergeArmRunnable)
        mainHandler.removeCallbacks(extDisplaceDwellRunnable)
        super.onDetachedFromWindow()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val DEFAULT_EDIT_HINT = "Rearrange"
    }
}
