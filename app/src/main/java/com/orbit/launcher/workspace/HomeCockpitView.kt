package com.orbit.launcher.workspace

import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.EditGestureIntent
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HomeDragMath
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.SmartspacePosition
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WidgetStackConfig
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.smartspace.SmartCheckInPrompt
import com.orbit.launcher.smartspace.SmartCheckInStripView
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspaceView
import com.orbit.launcher.widgets.OrbitWidgetHost
import com.orbit.launcher.widgets.WidgetStackSwipeMath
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
    private var isPrimaryPage: Boolean = true
) : FrameLayout(context, attrs) {

    private enum class TouchMode {
        IDLE,
        HORIZONTAL_PAGER,
        SMARTSPACE_HORIZONTAL,
        SWIPE_DOWN,
        SWIPE_UP,
        WIDGET_VERTICAL,
        DRAG_ARMED
    }

    private val cardFrame = FrameLayout(context)
    private val contentCol = LinearLayout(context)
    private val editModeBar = LinearLayout(context)
    private val editModeLabel = TextView(context)
    private val editUndoBtn = TextView(context)
    private val editRedoBtn = TextView(context)
    private val editDoneBtn = TextView(context)

    private val cardMainPill = TextView(context)
    private val cardPageBadge = TextView(context)
    private val cardDeleteBtn = ImageView(context)
    private var activeStatusText: String? = null

    private val dropHighlightView = DropLandingView(context)
    val smartspaceView = SmartspaceView(context)
    val smartCheckInStrip = SmartCheckInStripView(context)
    private var checkInUsesOverlay = false
    private val spacer = View(context)
    private val unifiedGrid = HomeCellGrid(context)
    private val widgetViews = LinkedHashMap<String, WidgetStackView>()
    private val boundWidgetsById = HashMap<String, HomeWidgetItem>()
    private val largeFolderViews = LinkedHashMap<String, LargeFolderTileView>()

    private var widgetHost: OrbitWidgetHost? = null
    private var appWidgetManager: AppWidgetManager? = null
    private var palette = OrbitTheme.resolve(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastTopInset = 0
    private var lastBottomInset = 0
    private var lastBottomReservedPx = dp(184)
    private var lastEditBottomReservedPx = 0

    private var interceptDownX = 0f
    private var interceptDownY = 0f
    private var interceptDownInWidget = false
    private var interceptDownInSmartspace = false
    private var interceptDownInCheckIn = false
    private var swipeDownTriggered = false
    private var touchMode = TouchMode.IDLE

    private var editMode = false
    private var smartspacePosition: SmartspacePosition = SmartspacePosition.TOP
    private var editCardFocused = true
    private var editPageIndex = 0
    private var editTotalPages = 1
    private var canUndoState = false
    private var canRedoState = false
    private var armedDragIndex = -1
    private var armedDownX = 0f
    private var armedDownY = 0f
    private var dragSourceRenderedIdx = -1
    private var dragSourceWidget: HomeWidgetItem? = null
    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragDownRawX = 0f
    private var dragDownRawY = 0f
    private var dragDownTimeMs = 0L
    private var dragTouchOffsetX = 0f
    private var dragTouchOffsetY = 0f
    private var peekingTapCandidate = false

    private val editHoldLiftRunnable = Runnable {
        triggerEditModeShortHoldLift()
    }

    private var currentCols = 4
    private var currentRows = 4
    private var currentCapacity = 16
    private var currentBlockedSlots: Set<Int> = emptySet()
    private var renderedItems: List<WorkspaceItem> = emptyList()
    private var renderedSlots: List<Int> = emptyList()
    private var renderedTiles: List<IconTileView> = emptyList()
    private var slotToRenderedIndex: Map<Int, Int> = emptyMap()
    private val externalHiddenItemIds = LinkedHashSet<String>()
    private val selectedBatchIds = LinkedHashSet<String>()

    private var lastGridSignature: String? = null
    private var renderedBadges: Map<String, Int> = emptyMap()
    private var lastRenderedPage: HomePage? = null
    private var lastRenderedLayout: OrbitLayout? = null
    private var lastRenderedCatalog: AppCatalog? = null
    private var lastRenderedPipeline: IconPipeline? = null
    private var lastRenderedPrefs: OrbitPrefs? = null

    private val tilePool = HashMap<String, IconTileView>(24)
    private val smartRotateAnimatedIds = HashSet<String>()

    fun markSmartRotateAnimation(widgetItemId: String) {
        smartRotateAnimatedIds += widgetItemId
    }

    fun isWidgetStackInteracting(widgetItemId: String): Boolean =
        widgetViews[widgetItemId]?.isUserInteracting == true

    var onSwipeUp: (() -> Unit)? = null
    var onSwipeDown: (() -> Unit)? = null
    var onDoubleTap: (() -> Unit)? = null
    var onTwoFingerSwipeDown: (() -> Unit)? = null
    var onTwoFingerSwipeUp: (() -> Unit)? = null
    var onPinchIn: (() -> Unit)? = null
    var onHomeEmptyLongPress: (() -> Unit)? = null

    var onAppClick: ((AppEntry, View) -> Unit)? = null
    var onAppLongPress: ((AppEntry, WorkspaceItem, View) -> Unit)? = null
    var onAppSwipeUp: ((AppEntry, View) -> Unit)? = null
    var onFolderClick: ((WorkspaceItem.Folder, View) -> Unit)? = null
    var onFolderLongPress: ((WorkspaceItem.Folder, View) -> Unit)? = null
    var onShortcutClick: ((WorkspaceItem.Shortcut, View) -> Unit)? = null
    var onShortcutLongPress: ((WorkspaceItem.Shortcut, View) -> Unit)? = null

    var onOpenWidgetMenu: ((HomeWidgetItem) -> Unit)? = null
    var onCycleWidgetItem: ((String, Int) -> Unit)? = null
    var onCommitWidgetPlacement: ((HomeWidgetItem, Boolean) -> Unit)? = null
    var onCancelWidgetPlacement: ((HomeWidgetItem, Boolean) -> Unit)? = null
    var onWidgetPlacementChanged: ((Boolean) -> Unit)? = null

    var onBeginExternalDrag: ((WorkspaceItem, IconTileView, Float, Float, Float, Float) -> Boolean)? = null
    var onBeginLargeFolderDrag: ((WorkspaceItem.Folder, LargeFolderTileView, Float, Float, Float, Float) -> Boolean)? = null
    var onBeginBatchDrag: ((List<String>, IconTileView, Float, Float, Float, Float) -> Boolean)? = null
    var onBeginWidgetDrag: ((HomeWidgetItem, WidgetStackView, Float, Float, Float, Float) -> Boolean)? = null
    var onItemLongPressArmed: ((WorkspaceItem, AppEntry?, View) -> Unit)? = null
    var onItemLongPressRelease: (() -> Unit)? = null
    var onWidgetLongPressArmed: ((HomeWidgetItem, WidgetStackView) -> Unit)? = null
    var onWidgetLongPressRelease: (() -> Unit)? = null
    var onBatchSelectionChanged: ((Set<String>) -> Unit)? = null

    var isExternalDragActive: (() -> Boolean)? = null
    var onMergePreviewChanged: ((Boolean) -> Unit)? = null
    var onUndoClick: (() -> Unit)? = null
    var onRedoClick: (() -> Unit)? = null
    var onManagePagesClick: (() -> Unit)? = null
    var onEditModeChanged: ((Boolean) -> Unit)? = null
    var onRemoveItem: ((WorkspaceItem) -> Unit)? = null
    var onExitEditMode: (() -> Unit)? = null
    var onSetMainPageClick: (() -> Unit)? = null
    var onDeletePageClick: (() -> Unit)? = null
    var onTapInactiveEditCard: (() -> Unit)? = null
    var smartFolderResolver: ((SmartFolderMode) -> SmartFolderResolution)? = null

    private val placementOverlay = WidgetPlacementOverlay(
        context = context,
        hostView = this,
        unifiedGrid = unifiedGrid,
        widgetViews = widgetViews,
        currentColsProvider = { currentCols },
        currentRowsProvider = { currentRows },
        paletteProvider = { palette },
        onPrepareBegin = { cancelAllPendingTouches() },
        onPlacementVisibilityChanged = { active, returnToEditMode, forceRelayoutGrid ->
            if (active) {
                if (editMode) setEditMode(false)
                animateContentScale(1f)
                syncSmartspaceVisibility()
                syncContentPaddingAndGrid(forceRelayoutGrid = !isPrimaryPage)
                onWidgetPlacementChanged?.invoke(true)
            } else {
                syncSmartspaceVisibility()
                syncContentPaddingAndGrid(forceRelayoutGrid = !isPrimaryPage)
                onWidgetPlacementChanged?.invoke(false)
                if (returnToEditMode) setEditMode(true)
                if (forceRelayoutGrid) syncContentPaddingAndGrid(forceRelayoutGrid = true)
            }
        },
        onPartingPreview = { row, col, colSpan, rowSpan, excludeWid ->
            externalDragController.applyPartingForSpan(row, col, colSpan, rowSpan, excludeWid)
        },
        onClearPartingPreview = {
            externalDragController.resetPartingPreview()
        },
        onCommit = { pending, wasNew -> onCommitWidgetPlacement?.invoke(pending, wasNew) },
        onCancel = { pending, wasNew -> onCancelWidgetPlacement?.invoke(pending, wasNew) }
    )

    private val externalDragController = ExternalDragPreviewController(
        hostView = cardFrame,
        dropHighlightView = dropHighlightView,
        unifiedGrid = unifiedGrid,
        currentColsProvider = { currentCols },
        currentRowsProvider = { currentRows },
        currentCapacityProvider = { currentCapacity },
        currentBlockedSlotsProvider = { currentBlockedSlots },
        renderedItemsProvider = { renderedItems },
        renderedSlotsProvider = { renderedSlots },
        renderedTilesProvider = { renderedTiles },
        slotToRenderedIndexProvider = { slotToRenderedIndex },
        widgetsProvider = { lastRenderedPage?.effectiveWidgets(currentCols, currentRows).orEmpty() },
        largeFoldersProvider = {
            lastRenderedPage?.items
                ?.filterIsInstance<WorkspaceItem.Folder>()
                ?.filter { it.isLargeFolder }
                .orEmpty()
        },
        widgetViewsProvider = { widgetViews },
        itemDisplayNameProvider = { item ->
            when (item) {
                is WorkspaceItem.App -> lastRenderedCatalog?.find(item.key)?.label ?: "app"
                is WorkspaceItem.Folder -> item.title
                is WorkspaceItem.Shortcut -> item.label
            }
        },
        paletteProvider = { palette },
        isEditModeProvider = { editMode },
        externalHiddenItemIdProvider = { externalHiddenItemIds.firstOrNull() },
        expectedTileAlpha = { item ->
            val appEntry = (item as? WorkspaceItem.App)?.let { lastRenderedCatalog?.find(it.key) }
            expectedTileAlpha(item, appEntry)
        },
        setDragStatusText = { status -> setDragStatusText(status) },
        onMergePreviewChanged = { active -> onMergePreviewChanged?.invoke(active) }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!editMode && !isInWidgetPlacementMode() && !interceptDownInCheckIn) onDoubleTap?.invoke()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!editMode && !isInWidgetPlacementMode() && !interceptDownInCheckIn && touchMode == TouchMode.IDLE && !swipeDownTriggered) {
                    onHomeEmptyLongPress?.invoke()
                }
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (editMode || isInWidgetPlacementMode() || interceptDownInWidget || interceptDownInCheckIn || e1 == null) return false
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

    private var multiTouchActive = false
    private var multiTouchFired = false
    private var twoFingerStartX = 0f
    private var twoFingerStartY = 0f
    private var pinchScaleCumulative = 1f

    private val scaleGestureDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                pinchScaleCumulative = 1f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (editMode || isInWidgetPlacementMode() || multiTouchFired) return false
                pinchScaleCumulative *= detector.scaleFactor
                if (pinchScaleCumulative < 0.80f) {
                    multiTouchFired = true
                    OrbitUi.haptic(this@HomeCockpitView, HapticFeedbackConstants.LONG_PRESS)
                    onPinchIn?.invoke()
                    return true
                }
                return true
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
        contentCol.addView(smartCheckInStrip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        })
        contentCol.addView(spacer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        contentCol.addView(unifiedGrid, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        smartspaceView.addOnLayoutChangeListener { _, _, t, _, b, _, oldT, _, oldB ->
            if (t != oldT || b != oldB) {
                syncSmartCheckInPlacement()
            }
        }
        smartCheckInStrip.onVisibilityStateChanged = {
            syncSmartCheckInPlacement()
        }
        unifiedGrid.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (isInWidgetPlacementMode() && (l != oldL || t != oldT || r != oldR || b != oldB)) {
                placementOverlay.refreshLayout()
            }
            if (t != oldT || b != oldB) {
                syncSmartCheckInPlacement()
            }
        }

        cardFrame.apply {
            clipChildren = false
            clipToPadding = false
        }
        dropHighlightView.visibility = GONE
        cardFrame.addView(dropHighlightView, LayoutParams(0, 0))
        cardFrame.addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(cardFrame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        buildEditModeBar()
        addView(placementOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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
        cardMainPill.apply {
            textSize = 12f
            maxLines = 1
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), 0, dp(12), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (!isPrimaryPage) {
                    OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                    onSetMainPageClick?.invoke()
                }
            }
        }
        editModeLabel.apply {
            text = DEFAULT_EDIT_HINT
            textSize = 12f
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
            ellipsize = TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), 0, dp(12), 0)
            visibility = GONE
        }
        cardPageBadge.apply {
            textSize = 11.5f
            maxLines = 1
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0)
        }
        editUndoBtn.apply {
            text = "Undo"
            textSize = 11.5f
            gravity = Gravity.CENTER
            visibility = GONE
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { onUndoClick?.invoke() }
        }
        editRedoBtn.apply {
            text = "Redo"
            textSize = 11.5f
            gravity = Gravity.CENTER
            visibility = GONE
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { onRedoClick?.invoke() }
        }
        cardDeleteBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_delete))
            contentDescription = "Delete screen"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7), dp(7), dp(7), dp(7))
            isClickable = true
            isFocusable = true
            visibility = GONE
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                onDeletePageClick?.invoke()
            }
        }
        editDoneBtn.apply {
            text = "Done"
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener {
                setEditMode(false)
                onExitEditMode?.invoke()
            }
        }

        val pillH = dp(32)
        editModeBar.addView(cardMainPill, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, pillH))
        editModeBar.addView(editModeLabel, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, pillH))
        editModeBar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        editModeBar.addView(cardPageBadge, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(28)))
        editModeBar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        editModeBar.addView(editUndoBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, pillH).apply {
            marginEnd = dp(6)
        })
        editModeBar.addView(editRedoBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, pillH).apply {
            marginEnd = dp(6)
        })
        editModeBar.addView(cardDeleteBtn, LinearLayout.LayoutParams(pillH, pillH).apply {
            marginEnd = dp(6)
        })
        editModeBar.addView(editDoneBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, pillH))
        addView(
            editModeBar,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(36), Gravity.TOP).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
                topMargin = dp(8)
            }
        )
    }

    fun setEditCardMeta(pageIndex: Int, totalPages: Int, focused: Boolean) {
        val changed = editPageIndex != pageIndex || editTotalPages != totalPages || editCardFocused != focused
        editPageIndex = pageIndex.coerceAtLeast(0)
        editTotalPages = totalPages.coerceAtLeast(1)
        editCardFocused = focused
        if (changed) {
            refreshCardHeaderChrome()
        }
    }

    private fun refreshCardHeaderChrome() {
        val showBar = editMode && editCardFocused
        editModeBar.visibility = if (showBar) VISIBLE else GONE
        cardMainPill.text = if (isPrimaryPage) "★ Main" else "☆ Set Main"
        cardPageBadge.text = "${editPageIndex + 1} / $editTotalPages"
        val hasStatus = !activeStatusText.isNullOrBlank()
        cardMainPill.visibility = if (hasStatus) GONE else VISIBLE
        editModeLabel.visibility = if (hasStatus) VISIBLE else GONE
        if (hasStatus) {
            editModeLabel.text = activeStatusText
        }
        val showUndo = editMode && canUndoState && !hasStatus
        val showRedo = editMode && canRedoState && !hasStatus
        editUndoBtn.visibility = if (showUndo) VISIBLE else GONE
        editRedoBtn.visibility = if (showRedo) VISIBLE else GONE
        cardPageBadge.visibility = if (!hasStatus && !(showUndo && showRedo)) VISIBLE else GONE
        cardDeleteBtn.visibility = if (!hasStatus && !isPrimaryPage && editTotalPages > 1) VISIBLE else GONE
        applyCardFrameVisual()
    }

    fun setPrimaryPage(primary: Boolean) {
        if (isPrimaryPage == primary) return
        isPrimaryPage = primary
        syncSmartspaceVisibility()
        refreshCardHeaderChrome()
        syncContentPaddingAndGrid(forceRelayoutGrid = true)
    }

    private fun animateContentScale(target: Float) {
        SpringPhysics.animate(contentCol, DynamicAnimation.SCALE_X, target, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(contentCol, DynamicAnimation.SCALE_Y, target, stiffness = SpringForce.STIFFNESS_MEDIUM)
    }

    private fun topHeaderReservePx(): Int =
        if (!isPrimaryPage && isInWidgetPlacementMode()) dp(56) else 0

    private fun editCardTopMarginPx(): Int = lastTopInset + dp(52)

    private fun editCardBottomMarginPx(): Int = when {
        lastEditBottomReservedPx > 0 -> lastEditBottomReservedPx
        lastBottomInset > 0 -> lastBottomInset + dp(152)
        else -> (lastBottomReservedPx - dp(36)).coerceAtLeast(dp(152))
    }

    private fun effectiveBottomReservePx(): Int =
        if (isInWidgetPlacementMode()) (lastBottomReservedPx - dp(66)).coerceAtLeast(dp(116))
        else lastBottomReservedPx

    fun placementVerticalBandInWindow(): Pair<Int, Int>? = placementOverlay.verticalBandInWindow()

    private fun syncSmartspaceVisibility() {
        if (isPrimaryPage) {
            if (isInWidgetPlacementMode()) {
                smartspaceView.visibility = INVISIBLE
            } else {
                smartspaceView.visibility = VISIBLE
                smartspaceView.alpha = if (editMode) 0.45f else 1f
            }
        } else {
            smartspaceView.visibility = GONE
        }
        syncSmartCheckInPlacement()
    }

    /**
     * Places [smartCheckInStrip] inline inside [contentCol] whenever >= 48dp of free spacer height
     * exists, and falls back to an edge-anchored overlay pinned to [smartspaceView] on dense 5-6 row
     * or compact grids so [unifiedGrid] never shifts or shrinks.
     */
    fun isSmartCheckInUsingOverlay(): Boolean = checkInUsesOverlay

    private fun computeFreeSpacerHeightPx(): Int {
        val containerH = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val baseAvailH = (containerH - lastTopInset - effectiveBottomReservePx() - dp(16)).coerceAtLeast(0)
        val smartspaceH = if (isPrimaryPage) {
            (smartspaceView.height.takeIf { it > 0 } ?: dp(92)) + dp(8)
        } else {
            0
        }
        val rows = currentRows.coerceAtLeast(1)
        val expectedGridH = computeSharedCellHeightPx(rows) * rows
        val gridH = maxOf(unifiedGrid.height, expectedGridH)
        return (baseAvailH - smartspaceH - topHeaderReservePx() - gridH).coerceAtLeast(0)
    }

    internal fun syncSmartCheckInPlacement() {
        val shouldShow = isPrimaryPage &&
            !editMode &&
            !isInWidgetPlacementMode() &&
            smartCheckInStrip.hasActiveContent()
        if (!shouldShow) {
            smartCheckInStrip.visibility = GONE
            return
        }

        val freeSpacerPx = computeFreeSpacerHeightPx()
        val useOverlay = freeSpacerPx < dp(48)
        checkInUsesOverlay = useOverlay

        if (useOverlay) {
            if (smartCheckInStrip.parent !== cardFrame) {
                (smartCheckInStrip.parent as? android.view.ViewGroup)?.removeView(smartCheckInStrip)
                cardFrame.addView(smartCheckInStrip)
            }
            val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
                if (smartspacePosition == SmartspacePosition.BOTTOM) {
                    gravity = Gravity.BOTTOM
                    val ssH = smartspaceView.height.takeIf { it > 0 } ?: dp(92)
                    bottomMargin = effectiveBottomReservePx() + ssH + dp(12)
                } else {
                    gravity = Gravity.TOP
                    val ssH = smartspaceView.height.takeIf { it > 0 } ?: dp(92)
                    topMargin = lastTopInset + dp(12) + topHeaderReservePx() + ssH + dp(6)
                }
            }
            smartCheckInStrip.layoutParams = lp
            smartCheckInStrip.elevation = dp(6).toFloat()
        } else {
            smartCheckInStrip.elevation = 0f
            if (smartCheckInStrip.parent !== contentCol) {
                (smartCheckInStrip.parent as? android.view.ViewGroup)?.removeView(smartCheckInStrip)
                attachSmartCheckInInline()
            } else {
                val targetIndex = targetInlineCheckInIndex()
                val curIndex = contentCol.indexOfChild(smartCheckInStrip)
                if (curIndex != targetIndex && targetIndex in 0..contentCol.childCount) {
                    contentCol.removeView(smartCheckInStrip)
                    attachSmartCheckInInline()
                }
            }
        }
        smartCheckInStrip.visibility = VISIBLE
    }

    private fun targetInlineCheckInIndex(): Int {
        val ssIdx = contentCol.indexOfChild(smartspaceView)
        return if (smartspacePosition == SmartspacePosition.BOTTOM) {
            if (ssIdx >= 0) ssIdx else contentCol.childCount
        } else {
            if (ssIdx >= 0) ssIdx + 1 else 0
        }
    }

    private fun attachSmartCheckInInline() {
        val lp = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            if (smartspacePosition == SmartspacePosition.BOTTOM) {
                topMargin = dp(4)
                bottomMargin = 0
            } else {
                topMargin = 0
                bottomMargin = dp(6)
            }
        }
        val insertAt = targetInlineCheckInIndex().coerceIn(0, contentCol.childCount)
        contentCol.addView(smartCheckInStrip, insertAt, lp)
    }

    private fun syncContentPaddingAndGrid(forceRelayoutGrid: Boolean = true) {
        val cardLp = cardFrame.layoutParams as LayoutParams
        if (editMode && !isInWidgetPlacementMode()) {
            cardLp.topMargin = editCardTopMarginPx()
            cardLp.bottomMargin = editCardBottomMarginPx()
            cardLp.marginStart = dp(4)
            cardLp.marginEnd = dp(4)
            contentCol.setPadding(dp(8), dp(10), dp(8), dp(10))
        } else {
            cardLp.topMargin = 0
            cardLp.bottomMargin = 0
            cardLp.marginStart = 0
            cardLp.marginEnd = 0
            val topPad = lastTopInset + dp(12) + topHeaderReservePx()
            contentCol.setPadding(dp(16), topPad, dp(16), effectiveBottomReservePx())
        }
        cardFrame.layoutParams = cardLp

        editModeBar.layoutParams = (editModeBar.layoutParams as LayoutParams).apply {
            topMargin = lastTopInset + dp(8)
        }
        placementOverlay.setBarTopMargin(lastTopInset + dp(6))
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

    fun applySystemInsets(
        topInset: Int,
        bottomReservedPx: Int,
        bottomInsetPx: Int = 0,
        editBottomReservedPx: Int = 0
    ) {
        if (lastTopInset == topInset &&
            lastBottomReservedPx == bottomReservedPx &&
            lastBottomInset == bottomInsetPx &&
            lastEditBottomReservedPx == editBottomReservedPx
        ) {
            return
        }
        lastTopInset = topInset
        lastBottomInset = bottomInsetPx
        lastBottomReservedPx = bottomReservedPx
        lastEditBottomReservedPx = editBottomReservedPx
        syncContentPaddingAndGrid(forceRelayoutGrid = true)
    }

    fun attachWidgetHost(host: OrbitWidgetHost, manager: AppWidgetManager) {
        this.widgetHost = host
        this.appWidgetManager = manager
        widgetViews.values.forEach { it.attach(host, manager) }
    }

    private fun applyCardFrameVisual() {
        val pillAlpha = if (palette.isNightMode) 0xCC else 0xE6
        val pillBg = (pillAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val pillStroke = (0x38 shl 24) or (palette.outlineVariant and 0x00FFFFFF)

        cardMainPill.background = if (isPrimaryPage) {
            GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(palette.primaryContainer)
            }
        } else {
            OrbitUi.rippleCard(
                fillColor = pillBg,
                radiusPx = dp(16).toFloat(),
                palette = palette,
                strokeColor = pillStroke,
                strokePx = dp(1)
            )
        }
        cardMainPill.setTextColor(if (isPrimaryPage) palette.onPrimaryContainer else palette.onSurface)

        cardPageBadge.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(pillBg)
            setStroke(dp(1), pillStroke)
        }
        cardPageBadge.setTextColor(palette.onSurfaceVariant)

        val deleteBg = (0xCC shl 24) or (palette.errorContainer and 0x00FFFFFF)
        cardDeleteBtn.background = OrbitUi.rippleCard(
            fillColor = deleteBg,
            radiusPx = dp(16).toFloat(),
            palette = palette,
            strokeColor = (0x40 shl 24) or (palette.onErrorContainer and 0x00FFFFFF),
            strokePx = dp(1)
        )
        cardDeleteBtn.setColorFilter(palette.onErrorContainer)

        if (editMode && !isInWidgetPlacementMode()) {
            val cardAlpha = if (palette.isNightMode) 0x30 else 0x3C
            val strokeColor = if (editCardFocused) {
                (0x99 shl 24) or (palette.primary and 0x00FFFFFF)
            } else {
                (0x44 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
            }
            cardFrame.background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor((cardAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
                setStroke(if (editCardFocused) dp(2) else dp(1), strokeColor)
            }
            cardFrame.elevation = dp(if (editCardFocused) 6 else 2).toFloat()
        } else {
            cardFrame.background = null
            cardFrame.elevation = 0f
        }
        unifiedGrid.background = null
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        smartspaceView.applyPalette(palette)
        smartCheckInStrip.applyPalette(palette)
        widgetViews.values.forEach { it.applyPalette(palette) }
        largeFolderViews.values.forEach { it.applyPalette(palette) }
        val pillAlpha = if (palette.isNightMode) 0xCC else 0xE6
        val pillBg = (pillAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val pillStroke = (0x38 shl 24) or (palette.outlineVariant and 0x00FFFFFF)

        editModeBar.background = null
        editModeLabel.background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(pillBg)
            setStroke(dp(1), pillStroke)
        }
        editModeLabel.setTextColor(palette.onSurface)
        editUndoBtn.background = OrbitUi.rippleCard(pillBg, dp(16).toFloat(), palette, pillStroke, dp(1))
        editUndoBtn.setTextColor(palette.onSurface)
        editRedoBtn.background = OrbitUi.rippleCard(pillBg, dp(16).toFloat(), palette, pillStroke, dp(1))
        editRedoBtn.setTextColor(palette.onSurface)
        editDoneBtn.background = OrbitUi.rippleCard(palette.primary, dp(16).toFloat(), palette)
        editDoneBtn.setTextColor(palette.onPrimary)

        applyCardFrameVisual()
        externalDragController.applyPalette(palette)
        placementOverlay.applyPalette(palette)
    }

    fun setCanUndo(canUndo: Boolean) {
        setUndoRedoState(canUndo, canRedoState)
    }

    fun setUndoRedoState(canUndo: Boolean, canRedo: Boolean) {
        canUndoState = canUndo
        canRedoState = canRedo
        refreshCardHeaderChrome()
    }

    fun clearBatchSelection() {
        if (selectedBatchIds.isEmpty()) return
        selectedBatchIds.clear()
        renderedTiles.forEach { it.setBatchSelected(false, palette) }
        activeStatusText = null
        refreshCardHeaderChrome()
        onBatchSelectionChanged?.invoke(emptySet())
    }

    fun getSelectedBatchIds(): Set<String> = selectedBatchIds.toSet()

    fun setDragStatusText(status: String?) {
        activeStatusText = status?.takeIf { it.isNotBlank() } ?: if (selectedBatchIds.isNotEmpty()) {
            "${selectedBatchIds.size} selected"
        } else {
            null
        }
        refreshCardHeaderChrome()
    }

    fun submitSmartspace(cards: List<SmartspaceCard>) {
        if (isPrimaryPage) smartspaceView.submitCards(cards)
    }

    fun submitSmartCheckIn(prompt: SmartCheckInPrompt?) {
        if (!isPrimaryPage) return
        smartCheckInStrip.submitPrompt(prompt)
        syncSmartCheckInPlacement()
    }

    fun setSmartspacePosition(position: SmartspacePosition) {
        if (smartspacePosition == position) return
        smartspacePosition = position
        reorderSmartspaceSlot()
    }

    private fun reorderSmartspaceSlot() {
        (smartCheckInStrip.parent as? android.view.ViewGroup)?.removeView(smartCheckInStrip)
        contentCol.removeAllViews()
        if (smartspacePosition == SmartspacePosition.BOTTOM) {
            contentCol.addView(spacer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            contentCol.addView(unifiedGrid, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            contentCol.addView(
                smartspaceView,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                    bottomMargin = 0
                }
            )
        } else {
            contentCol.addView(
                smartspaceView,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = 0
                    bottomMargin = dp(8)
                }
            )
            contentCol.addView(spacer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            contentCol.addView(unifiedGrid, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        syncSmartCheckInPlacement()
    }

    fun isEditMode(): Boolean = editMode

    fun setEditMode(enabled: Boolean) {
        if (editMode == enabled) return
        editMode = enabled
        mainHandler.removeCallbacks(editHoldLiftRunnable)
        armedDragIndex = -1
        dragSourceRenderedIdx = -1
        dragSourceWidget = null
        peekingTapCandidate = false
        if (!enabled) {
            externalHiddenItemIds.clear()
            if (selectedBatchIds.isNotEmpty()) {
                selectedBatchIds.clear()
                onBatchSelectionChanged?.invoke(emptySet())
            }
        }
        clearExternalDragPreview()
        activeStatusText = null
        syncSmartspaceVisibility()
        animateContentScale(1f)
        refreshCardHeaderChrome()

        widgetViews.values.forEach { applyWidgetEditVisual(it, enabled) }
        largeFolderViews.values.forEach {
            it.setEditMode(enabled)
            if (!enabled) it.updateBadges(renderedBadges, palette)
        }
        applyPalette(palette)
        syncContentPaddingAndGrid(forceRelayoutGrid = true)

        for (i in renderedTiles.indices) {
            val tile = renderedTiles[i]
            val item = renderedItems.getOrNull(i) ?: continue
            tile.setEditMode(enabled, palette) {
                onRemoveItem?.invoke(item)
            }
            tile.setBatchSelected(enabled && item.id in selectedBatchIds, palette)
            if (!enabled) {
                tile.updateBadgeCount(badgeCountFor(item, renderedBadges), palette)
            }
        }
        onEditModeChanged?.invoke(enabled)
    }

    private fun applyWidgetEditVisual(wv: WidgetStackView, enabled: Boolean) {
        wv.setEditBorderVisible(enabled, palette)
    }

    fun isInWidgetPlacementMode(): Boolean = placementOverlay.isActive

    fun beginWidgetPlacement(
        initialWidget: HomeWidgetItem,
        isNew: Boolean,
        returnToEditMode: Boolean = false,
        startDragRawX: Float? = null,
        startDragRawY: Float? = null,
        previewBitmap: Bitmap? = null
    ) {
        placementOverlay.begin(
            initialWidget = initialWidget,
            page = lastRenderedPage,
            isNew = isNew,
            returnToEditMode = returnToEditMode,
            startDragRawX = startDragRawX,
            startDragRawY = startDragRawY,
            previewBitmap = previewBitmap
        )
    }

    fun cancelWidgetPlacement() {
        placementOverlay.cancel()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val widthChanged = w != oldw && oldw > 0 && widgetViews.isNotEmpty()
        val heightChanged = h != oldh
        if (!widthChanged && !heightChanged) return
        val isPostLayoutResize = (oldh > 0 && heightChanged) || widthChanged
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
        if (editMode && !isInWidgetPlacementMode()) {
            val cardAvailH = (containerH - editCardTopMarginPx() - editCardBottomMarginPx() - dp(24))
                .coerceAtLeast(dp(260))
            val smartspaceReserve = if (isPrimaryPage) {
                (smartspaceView.height.takeIf { it > 0 } ?: dp(84)) + dp(8)
            } else {
                0
            }
            val gridAvailH = (cardAvailH - smartspaceReserve).coerceAtLeast(dp(200))
            val maxFitH = (gridAvailH / totalRows.coerceAtLeast(1)).coerceIn(dp(64), dp(92))
            return maxFitH
        }
        val baseAvailH = (containerH - lastTopInset - effectiveBottomReservePx() - dp(16)).coerceAtLeast(dp(360))
        val smartspaceReserve = if (isPrimaryPage) {
            (smartspaceView.height.takeIf { it > 0 } ?: dp(92)) + dp(8)
        } else {
            0
        }
        val gridAvailH = (baseAvailH - smartspaceReserve - topHeaderReservePx()).coerceAtLeast(dp(260))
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
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val viewWidthDp = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) / density
        val viewHeightDp = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) / density
        val metrics = com.orbit.launcher.core.PhoneMetricsEngine.compute(
            widthDp = viewWidthDp,
            heightDp = viewHeightDp,
            gridColumns = cols,
            gridRows = rows,
            navBarInsetDp = lastBottomInset / density,
            topCutoutDp = lastTopInset / density,
            showDockSearchPill = prefs.showDockSearchPill
        )
        val cellH = computeSharedCellHeightPx(rows)
        val cellHDp = (cellH / density).toInt()
        val labelReserveDp = if (prefs.showHomeLabels) 34 else 14
        val adaptiveCapDp = metrics.iconSizeDp.roundToInt()
        val tileIconSizeDp = if (editMode && !isInWidgetPlacementMode()) {
            (cellHDp - labelReserveDp).coerceIn(36, minOf(54, adaptiveCapDp))
        } else if (prefs.showHomeLabels && cellHDp < 92) {
            (cellHDp - labelReserveDp).coerceIn(44, adaptiveCapDp)
        } else {
            adaptiveCapDp
        }
        val effectiveWidgets = page.effectiveWidgets(cols, rows)
        val widgetBlocked = page.allBlockedWidgetSlots(cols, rows)

        currentCols = cols
        currentRows = rows
        currentCapacity = cols * rows

        unifiedGrid.columns = cols
        unifiedGrid.rows = rows
        unifiedGrid.cellHeightPx = cellH
        unifiedGrid.iconSizePx = dp(tileIconSizeDp)
        unifiedGrid.widgetTopInsetPx = dp(metrics.widgetTopInsetDp.roundToInt())
        unifiedGrid.widgetMinHorizInsetPx = dp(metrics.widgetMinHorizInsetDp.roundToInt())

        val resolvedSlotsMap = page.resolveSlots(currentCapacity, widgetBlocked, cols)
        val largeFolderBlocked = HashSet<Int>()
        val slotEntries = ArrayList<Triple<Int, WorkspaceItem, AppEntry?>>(resolvedSlotsMap.size)
        for ((slotIdx, item) in resolvedSlotsMap) {
            when (item) {
                is WorkspaceItem.App -> {
                    val entry = catalog.find(item.key) ?: continue
                    slotEntries += Triple(slotIdx, item, entry)
                }
                is WorkspaceItem.Folder -> {
                    if (item.isLargeFolder) {
                        val r = slotIdx / cols
                        val c = slotIdx % cols
                        if (r + 1 < rows && c + 1 < cols) {
                            largeFolderBlocked += item.occupiedSlots(cols, rows)
                        }
                    }
                    slotEntries += Triple(slotIdx, item, null)
                }
                is WorkspaceItem.Shortcut -> {
                    val parent = catalog.snapshot.value.apps.firstOrNull {
                        it.key.packageName == item.packageName && it.key.userSerial == item.userSerial
                    } ?: catalog.snapshot.value.apps.firstOrNull { it.key.packageName == item.packageName }
                    slotEntries += Triple(slotIdx, item, parent)
                }
            }
        }
        currentBlockedSlots = widgetBlocked + largeFolderBlocked

        val smartResByFolderId = HashMap<String, SmartFolderResolution>()
        for ((_, item, _) in slotEntries) {
            if (item is WorkspaceItem.Folder && item.smartMode != null) {
                smartFolderResolver?.invoke(item.smartMode)?.let { res ->
                    smartResByFolderId[item.id] = res
                }
            }
        }

        val sig = buildString {
            append(cols).append('|').append(rows).append('|').append(cellH).append('|').append(tileIconSizeDp).append('|')
            append(editMode).append('|').append(isPrimaryPage).append('|').append(palette.paletteHash).append('|')
            append(palette.isDarkWallpaperText).append('|')
            append(prefs.focusMode.name).append('|').append(prefs.mindfulPackages.size).append('|')
            append(prefs.showHomeLabels).append('|').append(prefs.iconShape.name).append('|')
            append(prefs.themedIcons).append('|').append(prefs.autoMonochrome).append('|')
            append(prefs.blurEnabled).append('|').append(prefs.blurStyle.name).append('|')
            for (w in effectiveWidgets) {
                append("W:").append(w.id).append('@').append(w.col).append(',').append(w.row)
                    .append(',').append(w.colSpan).append('x').append(w.rowSpan)
                    .append(':').append(w.smartRotateEnabled).append(':')
                w.widgetIds.forEach { append(it).append(',') }
                append(';')
            }
            for ((slotIdx, item, _) in slotEntries) {
                append(slotIdx).append('@')
                when (item) {
                    is WorkspaceItem.App -> {
                        append(item.id).append(':').append(item.key.storageKey)
                        append(':').append(layout.popupWidgets.containsKey(item.key.storageKey)).append(';')
                    }
                    is WorkspaceItem.Folder -> {
                        append(item.id).append(':').append(item.title).append(':')
                            .append(item.isCoverFolder).append(':')
                            .append(item.spanCols).append('x').append(item.spanRows).append(':')
                            .append(item.smartMode?.name.orEmpty()).append(':')
                        val smartRes = smartResByFolderId[item.id]
                        if (smartRes != null) {
                            smartRes.apps.forEach { append(it.key.storageKey).append(',') }
                            append('|').append(smartRes.emptyLabel)
                        } else {
                            item.apps.forEach { append(it.storageKey).append(',') }
                        }
                        append(';')
                    }
                    is WorkspaceItem.Shortcut -> {
                        append("S:").append(item.id).append(':').append(item.packageName)
                            .append('/').append(item.shortcutId).append('@').append(item.userSerial)
                            .append(':').append(item.label).append(';')
                    }
                }
            }
        }

        if (sig == lastGridSignature) {
            for (w in effectiveWidgets) {
                boundWidgetsById[w.id] = w
                widgetViews[w.id]?.syncActiveIndexFromStore(
                    activeIndex = w.activeIndex,
                    animate = smartRotateAnimatedIds.remove(w.id)
                )
            }
            if (!editMode) {
                for (i in renderedTiles.indices) {
                    val item = renderedItems.getOrNull(i) ?: continue
                    renderedTiles[i].updateBadgeCount(badgeCountFor(item, badges, smartResByFolderId), palette)
                }
                largeFolderViews.values.forEach { it.updateBadges(badges, palette) }
            }
            return
        }

        lastGridSignature = sig
        unifiedGrid.removeAllViews()

        val activeWidgetKeys = effectiveWidgets.mapTo(HashSet()) { it.id }
        widgetViews.keys.retainAll(activeWidgetKeys)
        boundWidgetsById.keys.retainAll(activeWidgetKeys)
        val gridWidthForWidgets = unifiedGrid.width.takeIf { it > 0 }
            ?: width.takeIf { it > 0 }?.minus(dp(32))
            ?: (resources.displayMetrics.widthPixels - dp(32))
        val colWForWidgets = (gridWidthForWidgets.coerceAtLeast(dp(220)) / cols.coerceAtLeast(1)).coerceAtLeast(1)
        val widgetIns = unifiedGrid.widgetInsets(colWForWidgets, cellH)
        val showWidgetLabels = prefs.showHomeLabels
        val widgetLabelBand = if (showWidgetLabels) unifiedGrid.widgetLabelBandPx(colWForWidgets, cellH) else 0
        for (w in effectiveWidgets) {
            boundWidgetsById[w.id] = w
            val wv = widgetViews.getOrPut(w.id) {
                WidgetStackView(context).also { created ->
                    val host = widgetHost
                    val mgr = appWidgetManager
                    if (host != null && mgr != null) created.attach(host, mgr)
                    created.applyPalette(palette)
                }
            }
            val snappedH = (w.rowSpan * cellH - widgetIns.top - widgetIns.bottom).coerceAtLeast(dp(56))
            wv.setWidgetLabelConfig(showLabel = showWidgetLabels, labelBandPx = widgetLabelBand)
            wv.setSnappedHeightPx(snappedH)
            wv.bindConfig(
                WidgetStackConfig(
                    widgetIds = w.widgetIds,
                    activeIndex = w.activeIndex,
                    heightDp = (snappedH / resources.displayMetrics.density).roundToInt(),
                    dismissedEmpty = true,
                    smartRotateEnabled = w.smartRotateEnabled
                ),
                animateChange = smartRotateAnimatedIds.remove(w.id)
            )
            val wid = w.id
            wv.onOpenStackMenu = { onOpenWidgetMenu?.invoke(boundWidgetsById[wid] ?: w) }
            wv.onCycleWidget = { nextIdx -> onCycleWidgetItem?.invoke(wid, nextIdx) }
            wv.onWidgetLongPressArmed = { _, _ ->
                if (!isInWidgetPlacementMode()) {
                    onWidgetLongPressArmed?.invoke(boundWidgetsById[wid] ?: w, wv)
                }
            }
            wv.onWidgetLongPressRelease = {
                onWidgetLongPressRelease?.invoke()
            }
            wv.onWidgetDragAway = { rawX, rawY ->
                val loc = IntArray(2)
                wv.getLocationInWindow(loc)
                val offX = (rawX - loc[0]).coerceIn(0f, wv.width.toFloat())
                val offY = (rawY - loc[1]).coerceIn(0f, wv.height.toFloat())
                onBeginWidgetDrag?.invoke(boundWidgetsById[wid] ?: w, wv, rawX, rawY, offX, offY) == true
            }
            applyWidgetEditVisual(wv, editMode)
            unifiedGrid.addView(
                wv,
                HomeCellGrid.CellLayoutParams(
                    row = w.row,
                    col = w.col,
                    rowSpan = w.rowSpan,
                    colSpan = w.colSpan,
                    isWidget = true,
                    reserveBottomLabelBand = showWidgetLabels
                )
            )
        }

        val itemsOut = ArrayList<WorkspaceItem>(slotEntries.size)
        val slotsOut = ArrayList<Int>(slotEntries.size)
        val tilesOut = ArrayList<IconTileView>(slotEntries.size)
        val slotLookupMap = HashMap<Int, Int>(slotEntries.size)
        val activeTileIds = HashSet<String>(slotEntries.size * 2)
        val activeLargeFolderIds = HashSet<String>()

        for (triple in slotEntries) {
            val (slotIdx, item, resolvedApp) = triple
            val row = slotIdx / cols
            val col = slotIdx % cols
            if (row !in 0 until rows || col !in 0 until cols) continue

            // ColorOS-style 2x2 Direct-Launch Large Folder rendering
            if (item is WorkspaceItem.Folder && item.isLargeFolder && row + 1 < rows && col + 1 < cols) {
                activeLargeFolderIds += item.id
                val lfView = largeFolderViews.getOrPut(item.id) { LargeFolderTileView(context) }
                val smartRes = smartResByFolderId[item.id]
                lfView.bind(
                    folder = item,
                    catalog = catalog,
                    pipeline = iconPipeline,
                    palette = palette,
                    showLabel = prefs.showHomeLabels,
                    overrideEntries = smartRes?.apps,
                    smartEmptyText = smartRes?.emptyLabel,
                    badges = badges,
                    focusMode = prefs.focusMode,
                    mindfulPackages = prefs.mindfulPackages
                )
                lfView.setEditMode(editMode)
                lfView.alpha = if (item.id in externalHiddenItemIds) 0f else 1f
                lfView.onDirectAppClick = { entry, anchor -> onAppClick?.invoke(entry, anchor) }
                lfView.onOpenFolderClick = { anchor -> onFolderClick?.invoke(item, anchor) }
                lfView.onFolderLongPressArmed = { _, _ ->
                    onItemLongPressArmed?.invoke(item, null, lfView)
                }
                lfView.onFolderLongPressRelease = {
                    onItemLongPressRelease?.invoke()
                }
                lfView.onFolderDragAway = { rawX, rawY, offX, offY ->
                    onBeginLargeFolderDrag?.invoke(item, lfView, rawX, rawY, offX, offY) == true
                }
                lfView.onRemoveClick = { onRemoveItem?.invoke(item) }
                unifiedGrid.addView(
                    lfView,
                    HomeCellGrid.CellLayoutParams(
                        row = row,
                        col = col,
                        rowSpan = 2,
                        colSpan = 2,
                        isWidget = true
                    )
                )
                continue
            }

            val renderedIdx = tilesOut.size
            activeTileIds += item.id
            val tile = tilePool.getOrPut(item.id) { IconTileView(context) }
            tile.cancelPendingLongPress()
            SpringPhysics.resetTransforms(tile)
            tile.alpha = 1f
            tile.enableLongPressDrag = true
            tile.useAnchoredPopupOnArm = (onItemLongPressArmed != null)
            tile.onLongPressArmed = {
                if (!editMode && !isInWidgetPlacementMode() && touchMode == TouchMode.IDLE && renderedIdx in renderedTiles.indices) {
                    armedDragIndex = renderedIdx
                    touchMode = TouchMode.DRAG_ARMED
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onItemLongPressArmed?.invoke(item, resolvedApp, tile)
                }
            }
            tile.onLongPressRelease = {
                onItemLongPressRelease?.invoke()
            }
            when (item) {
                is WorkspaceItem.App -> {
                    val entry = resolvedApp ?: continue
                    val count = badges[entry.key.packageName] ?: 0
                    val hasPopup = layout.popupWidgets.containsKey(entry.key.storageKey)
                    tile.bindApp(
                        entry = entry,
                        iconPipeline = iconPipeline,
                        palette = palette,
                        prefs = prefs,
                        badgeCount = count,
                        hasPopupWidget = hasPopup,
                        showLabel = prefs.showHomeLabels,
                        iconSizeDp = tileIconSizeDp
                    )
                    tile.onClick = { onAppClick?.invoke(entry, tile) }
                    tile.onLongPress = { onAppLongPress?.invoke(entry, item, tile) }
                    tile.onSwipeUp = { onAppSwipeUp?.invoke(entry, tile) }
                }

                is WorkspaceItem.Folder -> {
                    val smartRes = smartResByFolderId[item.id]
                    val folderBadges = badgeCountFor(item, badges, smartResByFolderId)
                    tile.bindFolder(
                        folder = item,
                        catalog = catalog,
                        iconPipeline = iconPipeline,
                        palette = palette,
                        prefs = prefs,
                        badgeCount = folderBadges,
                        showLabel = prefs.showHomeLabels,
                        iconSizeDp = tileIconSizeDp,
                        overrideEntries = smartRes?.apps,
                        smartEmptyLabel = smartRes?.emptyLabel
                    )
                    if (item.isCoverFolder) {
                        tile.onClick = {
                            val first = smartRes?.apps?.firstOrNull()
                                ?: item.apps.firstOrNull()?.let { catalog.find(it) }
                            if (first != null) onAppClick?.invoke(first, tile) else onFolderClick?.invoke(item, tile)
                        }
                        tile.onSwipeUp = { onFolderClick?.invoke(item, tile) }
                    } else {
                        tile.onClick = { onFolderClick?.invoke(item, tile) }
                        tile.onSwipeUp = null
                    }
                    tile.onLongPress = { onFolderLongPress?.invoke(item, tile) }
                }

                is WorkspaceItem.Shortcut -> {
                    val count = badges[item.packageName] ?: 0
                    tile.bindShortcut(
                        shortcut = item,
                        parentEntry = resolvedApp,
                        iconPipeline = iconPipeline,
                        palette = palette,
                        prefs = prefs,
                        badgeCount = count,
                        showLabel = prefs.showHomeLabels,
                        iconSizeDp = tileIconSizeDp
                    )
                    tile.onClick = { onShortcutClick?.invoke(item, tile) }
                    tile.onLongPress = { onShortcutLongPress?.invoke(item, tile) }
                    tile.onSwipeUp = null
                }
            }

            tile.setEditMode(editMode, palette) {
                onRemoveItem?.invoke(item)
            }
            tile.setBatchSelected(editMode && item.id in selectedBatchIds, palette)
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
        largeFolderViews.keys.retainAll(activeLargeFolderIds)

        renderedItems = itemsOut
        renderedSlots = slotsOut
        renderedTiles = tilesOut
        slotToRenderedIndex = slotLookupMap
        unifiedGrid.requestLayout()

        if (isInWidgetPlacementMode()) {
            placementOverlay.refreshLayout()
        }
        syncSmartCheckInPlacement()
    }

    private fun expectedTileAlpha(item: WorkspaceItem, resolvedApp: AppEntry?): Float {
        if (item.id in externalHiddenItemIds) return 0f
        val prefs = lastRenderedPrefs
        if (prefs != null) {
            when (item) {
                is WorkspaceItem.App -> if (resolvedApp != null &&
                    FocusModeFilter.shouldDimApp(
                        pkg = resolvedApp.key.packageName,
                        isWorkProfile = resolvedApp.profile == ProfileKind.WORK,
                        focusMode = prefs.focusMode,
                        mindfulPackages = prefs.mindfulPackages
                    )
                ) {
                    return 0.52f
                }
                is WorkspaceItem.Shortcut -> if (
                    FocusModeFilter.shouldDimApp(
                        pkg = item.packageName,
                        isWorkProfile = resolvedApp?.profile == ProfileKind.WORK,
                        focusMode = prefs.focusMode,
                        mindfulPackages = prefs.mindfulPackages
                    )
                ) {
                    return 0.52f
                }
                is WorkspaceItem.Folder -> Unit
            }
        }
        return 1f
    }

    private fun badgeCountFor(
        item: WorkspaceItem,
        badges: Map<String, Int>,
        smartResByFolderId: Map<String, SmartFolderResolution> = emptyMap()
    ): Int = when (item) {
        is WorkspaceItem.App -> badges[item.key.packageName] ?: 0
        is WorkspaceItem.Folder -> {
            val smart = smartResByFolderId[item.id]
            smart?.badgeCount ?: item.apps.sumOf { badges[it.packageName] ?: 0 }
        }
        is WorkspaceItem.Shortcut -> badges[item.packageName] ?: 0
    }

    fun cancelAllPendingTouches() {
        mainHandler.removeCallbacks(editHoldLiftRunnable)
        widgetViews.values.forEach { it.cancelAllPendingTouch() }
        largeFolderViews.values.forEach { it.cancelPendingLongPress() }
        for (i in renderedTiles.indices) {
            renderedTiles[i].cancelPendingLongPress()
        }
        armedDragIndex = -1
        dragSourceRenderedIdx = -1
        dragSourceWidget = null
        peekingTapCandidate = false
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

    private fun isPointInSwipeableSmartspace(x: Float, y: Float): Boolean {
        if (!isPrimaryPage || !smartspaceView.canSwipeCards()) return false
        val r = rectInSelf(smartspaceView)
        if (x !in r.left..r.right || y !in r.top..r.bottom) return false
        return smartspaceView.isPointInSwipeArea(x - r.left, y - r.top)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (isInWidgetPlacementMode()) {
            return super.dispatchTouchEvent(ev)
        }
        val externalActive = isExternalDragActive?.invoke() == true
        if (!editMode && !externalActive) {
            if (ev.pointerCount >= 2 || multiTouchActive) {
                scaleGestureDetector.onTouchEvent(ev)
                when (ev.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        if (ev.pointerCount == 2 && !multiTouchActive) {
                            multiTouchActive = true
                            multiTouchFired = false
                            twoFingerStartX = (ev.getX(0) + ev.getX(1)) * 0.5f
                            twoFingerStartY = (ev.getY(0) + ev.getY(1)) * 0.5f
                            pinchScaleCumulative = 1f
                            cancelGestureDetector(ev)
                            widgetViews.values.forEach { it.cancelAllPendingTouch() }
                            for (i in renderedTiles.indices) {
                                renderedTiles[i].cancelPendingLongPress()
                            }
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (multiTouchActive && !multiTouchFired && ev.pointerCount == 2) {
                            val cx = (ev.getX(0) + ev.getX(1)) * 0.5f
                            val cy = (ev.getY(0) + ev.getY(1)) * 0.5f
                            val dx = cx - twoFingerStartX
                            val dy = cy - twoFingerStartY
                            val threshold = dp(44).toFloat()
                            if (abs(dy) >= threshold && abs(dy) > abs(dx) * 1.35f) {
                                multiTouchFired = true
                                OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                                if (dy > 0f) {
                                    onTwoFingerSwipeDown?.invoke()
                                } else {
                                    onTwoFingerSwipeUp?.invoke()
                                }
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        multiTouchActive = false
                        multiTouchFired = false
                        pinchScaleCumulative = 1f
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                if (multiTouchActive) {
                    return true
                }
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchMode = TouchMode.IDLE
                    swipeDownTriggered = false
                    multiTouchActive = false
                    multiTouchFired = false
                    interceptDownX = ev.x
                    interceptDownY = ev.y
                    interceptDownInWidget = isPointInAnyClaimingWidget(ev.x, ev.y)
                    interceptDownInSmartspace = isPointInSwipeableSmartspace(ev.x, ev.y)
                    interceptDownInCheckIn = isPointInSmartCheckIn(ev.x, ev.y)
                    parent?.requestDisallowInterceptTouchEvent(true)
                }

                MotionEvent.ACTION_MOVE -> {
                    if (touchMode == TouchMode.IDLE && armedDragIndex < 0 && !interceptDownInCheckIn) {
                        val dx = ev.x - interceptDownX
                        val dy = ev.y - interceptDownY
                        if (abs(dx) > touchSlop * 0.45f || abs(dy) > touchSlop * 0.45f) {
                            when {
                                // Smartspace horizontal card carousel claims horizontal swipes over ViewPager2
                                interceptDownInSmartspace && abs(dx) > touchSlop * 0.45f && abs(dx) > abs(dy) * 1.05f -> {
                                    touchMode = TouchMode.SMARTSPACE_HORIZONTAL
                                    cancelGestureDetector(ev)
                                    parent?.requestDisallowInterceptTouchEvent(true)
                                }

                                // Stacked/scrollable widgets claim vertical swipes cleanly without hijacking taps or horizontal swipes
                                interceptDownInWidget && WidgetStackSwipeMath.shouldInterceptVertical(dx, dy, touchSlop.toFloat()) -> {
                                    touchMode = TouchMode.WIDGET_VERTICAL
                                    cancelGestureDetector(ev)
                                    parent?.requestDisallowInterceptTouchEvent(true)
                                }

                                // Inside a stacked widget, require unmistakable horizontal intent before handing off to ViewPager2
                                interceptDownInWidget && widgetViews.values.none { it.isSwipeInFlight() } &&
                                    abs(dx) > touchSlop * 1.15f && abs(dx) >= abs(dy) * 1.5f -> {
                                    touchMode = TouchMode.HORIZONTAL_PAGER
                                    cancelGestureDetector(ev)
                                    widgetViews.values.forEach { it.cancelAllPendingTouch() }
                                    for (i in renderedTiles.indices) {
                                        renderedTiles[i].cancelPendingLongPress()
                                    }
                                    parent?.requestDisallowInterceptTouchEvent(false)
                                }

                                !interceptDownInWidget && !interceptDownInSmartspace &&
                                    abs(dx) > touchSlop * 0.55f && abs(dx) >= abs(dy) * 1.1f -> {
                                    touchMode = TouchMode.HORIZONTAL_PAGER
                                    cancelGestureDetector(ev)
                                    widgetViews.values.forEach { it.cancelAllPendingTouch() }
                                    for (i in renderedTiles.indices) {
                                        renderedTiles[i].cancelPendingLongPress()
                                    }
                                    parent?.requestDisallowInterceptTouchEvent(false)
                                }

                                !interceptDownInWidget &&
                                    dy > touchSlop * 0.55f && dy > abs(dx) * 0.6f -> {
                                    touchMode = TouchMode.SWIPE_DOWN
                                    swipeDownTriggered = false
                                    cancelGestureDetector(ev)
                                    widgetViews.values.forEach { it.cancelAllPendingTouch() }
                                    for (i in renderedTiles.indices) {
                                        renderedTiles[i].cancelPendingLongPress()
                                    }
                                }

                                !interceptDownInWidget && dy < -touchSlop * 0.55f && abs(dy) > abs(dx) * 1.15f -> {
                                    touchMode = TouchMode.SWIPE_UP
                                    cancelGestureDetector(ev)
                                    widgetViews.values.forEach { it.cancelAllPendingTouch() }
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
            multiTouchActive = false
            multiTouchFired = false
            interceptDownInWidget = false
            interceptDownInSmartspace = false
            interceptDownInCheckIn = false
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return handled
    }

    private fun isPointInSmartCheckIn(x: Float, y: Float): Boolean {
        if (!isPrimaryPage || smartCheckInStrip.visibility != VISIBLE) return false
        val r = rectInSelf(smartCheckInStrip)
        return x >= r.left && x <= r.right && y >= r.top && y <= r.bottom
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isInWidgetPlacementMode()) {
            return false
        }
        if (editMode) {
            return handleEditModeIntercept(ev)
        }
        if (interceptDownInCheckIn || isPointInSmartCheckIn(ev.x, ev.y)) {
            return false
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

    private fun triggerEditModeShortHoldLift() {
        if (!editMode || !editCardFocused || isExternalDragActive?.invoke() == true) return
        val srcIdx = dragSourceRenderedIdx
        if (srcIdx >= 0) {
            dragSourceRenderedIdx = -1
            val child = renderedTiles.getOrNull(srcIdx) ?: return
            val item = renderedItems.getOrNull(srcIdx) ?: return
            parent?.requestDisallowInterceptTouchEvent(true)
            OrbitUi.haptic(child, HapticFeedbackConstants.LONG_PRESS)
            if (selectedBatchIds.size > 1 && item.id in selectedBatchIds) {
                onBeginBatchDrag?.invoke(
                    selectedBatchIds.toList(),
                    child,
                    dragDownRawX,
                    dragDownRawY,
                    dragTouchOffsetX,
                    dragTouchOffsetY
                )
            } else {
                onBeginExternalDrag?.invoke(
                    item,
                    child,
                    dragDownRawX,
                    dragDownRawY,
                    dragTouchOffsetX,
                    dragTouchOffsetY
                )
            }
            return
        }
        val widget = dragSourceWidget
        if (widget != null) {
            dragSourceWidget = null
            val wv = widgetViews[widget.id] ?: return
            parent?.requestDisallowInterceptTouchEvent(true)
            OrbitUi.haptic(wv, HapticFeedbackConstants.LONG_PRESS)
            val loc = IntArray(2)
            wv.getLocationInWindow(loc)
            val offX = (dragDownRawX - loc[0]).coerceIn(0f, wv.width.toFloat())
            val offY = (dragDownRawY - loc[1]).coerceIn(0f, wv.height.toFloat())
            onBeginWidgetDrag?.invoke(widget, wv, dragDownRawX, dragDownRawY, offX, offY)
        }
    }

    private fun handleEditModeMove(ev: MotionEvent) {
        if (!editCardFocused) {
            if (abs(ev.x - dragDownX) > touchSlop || abs(ev.y - dragDownY) > touchSlop) {
                peekingTapCandidate = false
            }
            return
        }
        if (dragSourceRenderedIdx >= 0 || dragSourceWidget != null) {
            val dx = ev.x - dragDownX
            val dy = ev.y - dragDownY
            val elapsed = SystemClock.uptimeMillis() - dragDownTimeMs
            val intent = HomeDragMath.classifyEditSwipeVsHold(
                dxPx = dx,
                dyPx = dy,
                elapsedMs = elapsed,
                touchSlopPx = touchSlop.toFloat()
            )
            if (intent == EditGestureIntent.PAGING_SWIPE ||
                abs(dx) > touchSlop * 0.65f ||
                abs(dy) > touchSlop * 0.65f
            ) {
                // User is swiping immediately -> cancel pending short-hold lift so ViewPager2 glides cleanly
                mainHandler.removeCallbacks(editHoldLiftRunnable)
                dragSourceRenderedIdx = -1
                dragSourceWidget = null
            }
        }
    }

    private fun handleEditModeUp(ev: MotionEvent): Boolean {
        if (!editCardFocused) {
            val wasTap = peekingTapCandidate
            peekingTapCandidate = false
            if (wasTap) {
                onTapInactiveEditCard?.invoke()
                return true
            }
            return false
        }
        mainHandler.removeCallbacks(editHoldLiftRunnable)
        val src = dragSourceRenderedIdx
        val widget = dragSourceWidget
        dragSourceRenderedIdx = -1
        dragSourceWidget = null
        parent?.requestDisallowInterceptTouchEvent(false)
        val dx = ev.x - dragDownX
        val dy = ev.y - dragDownY
        if (abs(dx) <= touchSlop * 0.75f && abs(dy) <= touchSlop * 0.75f) {
            if (src >= 0) {
                val item = renderedItems.getOrNull(src)
                val tile = renderedTiles.getOrNull(src)
                if (item != null && tile != null) {
                    if (item.id in selectedBatchIds) {
                        selectedBatchIds.remove(item.id)
                        tile.setBatchSelected(false, palette)
                    } else {
                        selectedBatchIds.add(item.id)
                        tile.setBatchSelected(true, palette)
                    }
                    OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                    setDragStatusText(null)
                    onBatchSelectionChanged?.invoke(selectedBatchIds.toSet())
                    return true
                }
            } else if (widget != null) {
                beginWidgetPlacement(
                    initialWidget = widget,
                    isNew = false,
                    returnToEditMode = true
                )
                return true
            }
        }
        return false
    }

    private fun handleEditModeCancel() {
        peekingTapCandidate = false
        mainHandler.removeCallbacks(editHoldLiftRunnable)
        dragSourceRenderedIdx = -1
        dragSourceWidget = null
        if (isExternalDragActive?.invoke() != true) {
            parent?.requestDisallowInterceptTouchEvent(false)
        }
    }

    private fun handleEditModeIntercept(ev: MotionEvent): Boolean {
        if (isExternalDragActive?.invoke() == true) {
            mainHandler.removeCallbacks(editHoldLiftRunnable)
            return false
        }
        // Tapping a peeking neighbor card smoothly centers it without starting a drag
        if (!editCardFocused) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    peekingTapCandidate = true
                    dragDownX = ev.x
                    dragDownY = ev.y
                }
                MotionEvent.ACTION_MOVE -> handleEditModeMove(ev)
                MotionEvent.ACTION_UP -> return handleEditModeUp(ev)
                MotionEvent.ACTION_CANCEL -> handleEditModeCancel()
            }
            return false
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mainHandler.removeCallbacks(editHoldLiftRunnable)
                dragSourceRenderedIdx = -1
                dragSourceWidget = null
                dragDownX = ev.x
                dragDownY = ev.y
                dragDownRawX = ev.rawX
                dragDownRawY = ev.rawY
                dragDownTimeMs = SystemClock.uptimeMillis()

                // Never block ViewPager2 on ACTION_DOWN: immediate horizontal swipes always turn pages!
                val hitIdx = findRenderedTileAt(ev.x, ev.y)
                if (hitIdx >= 0) {
                    val child = renderedTiles.getOrNull(hitIdx) ?: return false
                    val rect = rectInSelf(child)
                    if (child.isPointInRemoveBadge(ev.x - rect.left, ev.y - rect.top)) {
                        return false
                    }
                    dragSourceRenderedIdx = hitIdx
                    dragTouchOffsetX = ev.x - rect.left
                    dragTouchOffsetY = ev.y - rect.top
                    mainHandler.postDelayed(editHoldLiftRunnable, HomeDragMath.EDIT_HOLD_LIFT_MS)
                } else {
                    val hitWidget = findWidgetAt(ev.x, ev.y)
                    if (hitWidget != null) {
                        dragSourceWidget = hitWidget
                        mainHandler.postDelayed(editHoldLiftRunnable, HomeDragMath.EDIT_HOLD_LIFT_MS)
                    }
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> handleEditModeMove(ev)
            MotionEvent.ACTION_UP -> return handleEditModeUp(ev)
            MotionEvent.ACTION_CANCEL -> handleEditModeCancel()
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isInWidgetPlacementMode()) {
            if (placementOverlay.isDraggingBox) {
                placementOverlay.handleBoxTouch(event)
            }
            return true
        }
        if (isExternalDragActive?.invoke() == true) {
            return true
        }
        if (editMode) {
            // If no child consumed ACTION_DOWN (e.g. single-widget area or peeking card),
            // claim the stream so ACTION_MOVE/UP/CANCEL always arrive to cancel editHoldLiftRunnable
            // or center the peeking card. ViewPager2 still intercepts horizontal swipes above us.
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    return !editCardFocused || dragSourceRenderedIdx >= 0 || dragSourceWidget != null
                }
                MotionEvent.ACTION_MOVE -> {
                    handleEditModeMove(event)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    handleEditModeUp(event)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handleEditModeCancel()
                    return true
                }
            }
            return super.onTouchEvent(event)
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
        if (hidden) {
            externalHiddenItemIds.add(itemId)
        } else {
            externalHiddenItemIds.remove(itemId)
        }
        largeFolderViews[itemId]?.alpha = if (hidden) 0f else 1f
        for (i in renderedItems.indices) {
            val item = renderedItems[i]
            if (item.id == itemId) {
                val appEntry = when (item) {
                    is WorkspaceItem.App -> lastRenderedCatalog?.find(item.key)
                    is WorkspaceItem.Shortcut -> lastRenderedCatalog?.snapshot?.value?.apps?.firstOrNull {
                        it.key.packageName == item.packageName && it.key.userSerial == item.userSerial
                    }
                    is WorkspaceItem.Folder -> null
                }
                renderedTiles.getOrNull(i)?.alpha = expectedTileAlpha(item, appEntry)
            }
        }
    }

    fun setWidgetDragSourceHidden(widgetId: String, hidden: Boolean) {
        widgetViews[widgetId]?.alpha = if (hidden) 0f else 1f
    }

    fun getCellWindowTopLeft(slotIndex: Int): Pair<Float, Float>? =
        externalDragController.getCellWindowTopLeft(slotIndex)

    fun getSpanWindowTopLeft(row: Int, col: Int): Pair<Float, Float>? =
        externalDragController.getSpanWindowTopLeft(row, col)

    fun peekExternalDropTarget(): ExternalDropTarget? =
        externalDragController.peekDropTarget()

    fun peekExternalWidgetDropTarget(): WidgetDragDropTarget? =
        externalDragController.peekWidgetDropTarget()

    fun hideDropHighlightOnly() {
        externalDragController.hideDropHighlightOnly()
    }

    fun updateExternalWidgetDrag(
        probeWindowX: Float,
        probeWindowY: Float,
        colSpan: Int,
        rowSpan: Int,
        sourceWidgetId: String?,
        allowStacking: Boolean = true,
        statusText: String? = null,
        excludeFolderId: String? = null
    ): WidgetDragDropTarget? = externalDragController.updateWidgetDragPreview(
        probeWindowX = probeWindowX,
        probeWindowY = probeWindowY,
        colSpan = colSpan,
        rowSpan = rowSpan,
        sourceWidgetId = sourceWidgetId,
        allowStacking = allowStacking,
        statusText = statusText,
        excludeFolderId = excludeFolderId
    )

    fun getTapToMoveCellRects(): Pair<List<Pair<Int, DragSlotRect>>, List<Pair<Int, DragSlotRect>>> {
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val fallbackGridW = (width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        val openList = ArrayList<Pair<Int, DragSlotRect>>()
        val allList = ArrayList<Pair<Int, DragSlotRect>>()
        for (slot in 0 until currentCapacity) {
            if (slot in currentBlockedSlots) continue
            val row = slot / currentCols
            val col = slot % currentCols
            val localRect = unifiedGrid.cellRectInAncestor(row, col, this, fallbackGridW)
            val winRect = DragSlotRect(
                left = loc[0] + localRect.left,
                top = loc[1] + localRect.top,
                right = loc[0] + localRect.right,
                bottom = loc[1] + localRect.bottom
            )
            allList += slot to winRect
            if (!slotToRenderedIndex.containsKey(slot)) {
                openList += slot to winRect
            }
        }
        return openList to allList
    }

    fun setExternalDragSilhouette(bitmap: Bitmap?, isMultiCell: Boolean) {
        externalDragController.setDragSilhouette(bitmap, isMultiCell)
    }

    fun updateExternalDrag(
        probeWindowX: Float,
        probeWindowY: Float,
        isSamePage: Boolean,
        sourceItemId: String,
        pointerSpeedDpPerSec: Float = 0f,
        isFinalDrop: Boolean = false,
        allowMerge: Boolean = true
    ) {
        externalDragController.updateDrag(
            probeWindowX = probeWindowX,
            probeWindowY = probeWindowY,
            isSamePage = isSamePage,
            sourceItemId = sourceItemId,
            pointerSpeedDpPerSec = pointerSpeedDpPerSec,
            isFinalDrop = isFinalDrop,
            allowMerge = allowMerge
        )
    }

    fun consumeExternalDropTarget(): ExternalDropTarget? =
        externalDragController.consumeDropTarget()

    fun hideExternalDragPreview() {
        externalDragController.clearPreview(keepSilhouette = true)
    }

    fun clearExternalDragPreview() {
        externalDragController.clearPreview(keepSilhouette = false)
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
        mainHandler.removeCallbacks(editHoldLiftRunnable)
        externalDragController.detach()
        super.onDetachedFromWindow()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val DEFAULT_EDIT_HINT = "Rearrange"
    }
}
