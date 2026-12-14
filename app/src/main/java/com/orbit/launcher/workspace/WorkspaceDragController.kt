package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.viewpager2.widget.ViewPager2
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WorkspaceItem
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Root container above ViewPager2 and bottom dock chrome that hosts continuous
 * cross-screen drag ghosts and steals active drag gestures safely across page flips.
 */
class DragRootFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var dragController: WorkspaceDragController? = null

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (dragController?.isDragging == true && disallowIntercept) {
            super.requestDisallowInterceptTouchEvent(false)
            return
        }
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (dragController?.onInterceptTouchEvent(ev) == true) {
            return true
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (dragController?.onTouchEvent(event) == true) {
            return true
        }
        return super.onTouchEvent(event)
    }
}

enum class DragOrigin {
    HOME_PAGE,
    DOCK,
    FOLDER,
    DRAWER
}

/**
 * Activity-scoped continuous drag-and-drop coordinator supporting single-gesture dragging
 * across Home screens, the bottom Dock, open Folders, and the App Drawer, with velocity/dwell-gated
 * slot reflow and spring-physics lift & drop-settle.
 */
class WorkspaceDragController(
    private val context: Context,
    private val rootOverlay: DragRootFrameLayout,
    private val homePager: ViewPager2,
    private val pageProvider: (Int) -> HomeCockpitView?,
    private val pageCountProvider: () -> Int,
    private val onNavigateToPage: (targetPageIdx: Int, createTrailingIfNeeded: Boolean) -> Boolean,
    private val onCommitMove: (sourcePageIdx: Int, itemId: String, targetPageIdx: Int, targetSlotIndex: Int) -> Unit,
    private val onCommitGroup: (sourcePageIdx: Int, sourceItemId: String, targetPageIdx: Int, targetItemId: String) -> Unit,
    private val dockView: DockView? = null,
    private val onCommitDropToDock: ((DragOrigin, Int, String?, String, AppKey?, Int) -> Unit)? = null,
    private val onCommitDockToHome: ((dockItemId: String, targetPageIdx: Int, targetSlotIndex: Int, mergeTargetItemId: String?) -> Unit)? = null,
    private val onCommitFolderToHome: ((folderId: String, appKey: AppKey, targetPageIdx: Int, targetSlotIndex: Int, mergeTargetItemId: String?) -> Unit)? = null,
    private val onCommitDrawerToHome: ((appKey: AppKey, targetPageIdx: Int, targetSlotIndex: Int, mergeTargetItemId: String?) -> Unit)? = null
) {
    var isDragging: Boolean = false
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val leftEdgeHint = TextView(context)
    private val rightEdgeHint = TextView(context)
    private val dragGhost = ImageView(context)

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var dragOrigin: DragOrigin = DragOrigin.HOME_PAGE
    private var sourcePageIdx: Int = -1
    private var activePageIdx: Int = -1
    private var sourceItemId: String = ""
    private var sourceFolderId: String? = null
    private var sourceAppKey: AppKey? = null
    private var allowMergeForDrag: Boolean = true
    private var hoveringDock: Boolean = false
    private var dockDropIndex: Int = 0
    private var touchOffsetX: Float = 0f
    private var touchOffsetY: Float = 0f
    private var lastRootX: Float = 0f
    private var lastRootY: Float = 0f
    private var prevMoveX: Float = 0f
    private var prevMoveY: Float = 0f
    private var prevMoveTimeMs: Long = 0L
    private var smoothedSpeedDpPerSec: Float = 0f
    private var liftOffsetY: Float = 0f
    private var liftAnim: SpringAnimation? = null
    private var isSettlingDrop: Boolean = false
    private var dropSettleFallback: Runnable? = null
    private var edgeDirection: Int = 0
    private var nextFlipAllowedAtMs: Long = 0L
    private var dragBitmap: Bitmap? = null

    private val rootWindowLoc = IntArray(2)

    private val edgeFlipRunnable = Runnable {
        performEdgePageFlip()
    }

    private val idleSettleRunnable = Runnable {
        if (isDragging && !isSettlingDrop && edgeDirection == 0) {
            smoothedSpeedDpPerSec = 0f
            dispatchHoverPreview(lastRootX, lastRootY, speedDpPerSec = 0f)
        }
    }

    init {
        rootOverlay.dragController = this

        leftEdgeHint.apply {
            text = "◀\nScreen"
            textSize = 11.5f
            gravity = Gravity.CENTER
            visibility = FrameLayout.GONE
            elevation = dp(18).toFloat()
            setPadding(dp(4), dp(14), dp(4), dp(14))
        }
        rightEdgeHint.apply {
            text = "▶\nScreen"
            textSize = 11.5f
            gravity = Gravity.CENTER
            visibility = FrameLayout.GONE
            elevation = dp(18).toFloat()
            setPadding(dp(4), dp(14), dp(4), dp(14))
        }
        rootOverlay.addView(
            leftEdgeHint,
            FrameLayout.LayoutParams(dp(42), dp(160), Gravity.START or Gravity.CENTER_VERTICAL)
        )
        rootOverlay.addView(
            rightEdgeHint,
            FrameLayout.LayoutParams(dp(42), dp(160), Gravity.END or Gravity.CENTER_VERTICAL)
        )

        dragGhost.apply {
            visibility = FrameLayout.GONE
            elevation = dp(24).toFloat()
            scaleX = 1.1f
            scaleY = 1.1f
            alpha = 0.94f
        }
        rootOverlay.addView(
            dragGhost,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        applyPalette(palette)
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val edgeBg = (0xCC shl 24) or (palette.primaryContainer and 0x00FFFFFF)
        listOf(leftEdgeHint, rightEdgeHint).forEach { hint ->
            hint.background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(edgeBg)
                setStroke(dp(1), palette.primary)
            }
            hint.setTextColor(palette.onPrimaryContainer)
        }
    }

    fun beginDrag(
        sourcePageIndex: Int,
        item: WorkspaceItem,
        tile: IconTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float
    ): Boolean {
        return startInternalDrag(
            origin = DragOrigin.HOME_PAGE,
            pageIndex = sourcePageIndex,
            folderId = null,
            appKey = (item as? WorkspaceItem.App)?.key,
            itemId = item.id,
            tile = tile,
            touchWindowX = touchWindowX,
            touchWindowY = touchWindowY,
            tileOffsetX = tileOffsetX,
            tileOffsetY = tileOffsetY,
            allowMerge = item !is WorkspaceItem.Shortcut
        )
    }

    fun beginDockDrag(
        currentPageIndex: Int,
        item: WorkspaceItem,
        tile: IconTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float
    ): Boolean {
        return startInternalDrag(
            origin = DragOrigin.DOCK,
            pageIndex = currentPageIndex,
            folderId = null,
            appKey = (item as? WorkspaceItem.App)?.key,
            itemId = item.id,
            tile = tile,
            touchWindowX = touchWindowX,
            touchWindowY = touchWindowY,
            tileOffsetX = tileOffsetX,
            tileOffsetY = tileOffsetY,
            allowMerge = item !is WorkspaceItem.Shortcut
        )
    }

    fun beginFolderDrag(
        folderId: String,
        appKey: AppKey,
        currentPageIndex: Int,
        tile: IconTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float
    ): Boolean {
        return startInternalDrag(
            origin = DragOrigin.FOLDER,
            pageIndex = currentPageIndex,
            folderId = folderId,
            appKey = appKey,
            itemId = "folder_extract_${appKey.storageKey}",
            tile = tile,
            touchWindowX = touchWindowX,
            touchWindowY = touchWindowY,
            tileOffsetX = tileOffsetX,
            tileOffsetY = tileOffsetY,
            allowMerge = true
        )
    }

    fun beginDrawerDrag(
        appKey: AppKey,
        currentPageIndex: Int,
        tile: IconTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float
    ): Boolean {
        return startInternalDrag(
            origin = DragOrigin.DRAWER,
            pageIndex = currentPageIndex,
            folderId = null,
            appKey = appKey,
            itemId = "drawer_drag_${appKey.storageKey}",
            tile = tile,
            touchWindowX = touchWindowX,
            touchWindowY = touchWindowY,
            tileOffsetX = tileOffsetX,
            tileOffsetY = tileOffsetY,
            allowMerge = true
        )
    }

    private fun startInternalDrag(
        origin: DragOrigin,
        pageIndex: Int,
        folderId: String?,
        appKey: AppKey?,
        itemId: String,
        tile: IconTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float,
        allowMerge: Boolean = true
    ): Boolean {
        if (isDragging || isSettlingDrop) return false
        val snapshot = tile.exportDragBitmap() ?: return false

        isDragging = true
        isSettlingDrop = false
        rootOverlay.requestDisallowInterceptTouchEvent(false)
        dragOrigin = origin
        sourcePageIdx = pageIndex
        activePageIdx = pageIndex
        sourceItemId = itemId
        sourceFolderId = folderId
        sourceAppKey = appKey
        allowMergeForDrag = allowMerge
        hoveringDock = false
        dockDropIndex = 0
        touchOffsetX = tileOffsetX
        touchOffsetY = tileOffsetY
        edgeDirection = 0
        nextFlipAllowedAtMs = 0L

        rootOverlay.getLocationInWindow(rootWindowLoc)
        lastRootX = touchWindowX - rootWindowLoc[0]
        lastRootY = touchWindowY - rootWindowLoc[1]
        prevMoveX = lastRootX
        prevMoveY = lastRootY
        prevMoveTimeMs = SystemClock.uptimeMillis()
        smoothedSpeedDpPerSec = 0f
        liftOffsetY = 0f

        dragBitmap?.recycle()
        dragBitmap = snapshot
        dragGhost.setImageBitmap(snapshot)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.SCALE_Y)
        dragGhost.layoutParams = (dragGhost.layoutParams as FrameLayout.LayoutParams).apply {
            width = tile.width
            height = tile.height
        }
        dragGhost.scaleX = 1f
        dragGhost.scaleY = 1f
        dragGhost.alpha = 1f
        dragGhost.translationX = lastRootX - touchOffsetX
        dragGhost.translationY = lastRootY - touchOffsetY
        dragGhost.visibility = FrameLayout.VISIBLE

        SpringPhysics.animate(
            dragGhost,
            DynamicAnimation.SCALE_X,
            1.12f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        SpringPhysics.animate(
            dragGhost,
            DynamicAnimation.SCALE_Y,
            1.12f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        liftAnim?.cancel()
        liftAnim = SpringPhysics.animateFloat(
            start = 0f,
            target = -dp(12).toFloat(),
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { offset ->
                liftOffsetY = offset
                if (isDragging && !isSettlingDrop) {
                    dragGhost.translationY = lastRootY - touchOffsetY + liftOffsetY
                }
            }
        )

        homePager.isUserInputEnabled = false
        tile.parent?.requestDisallowInterceptTouchEvent(false)
        rootOverlay.requestDisallowInterceptTouchEvent(false)

        val srcPageView = pageProvider(pageIndex)
        srcPageView?.setEditMode(true)
        if (origin == DragOrigin.HOME_PAGE) {
            srcPageView?.setExternalDragSourceHidden(itemId, true)
        } else if (origin == DragOrigin.DOCK) {
            dockView?.setDragSourceHidden(itemId, true)
        }
        OrbitUi.haptic(rootOverlay, HapticFeedbackConstants.LONG_PRESS)
        dispatchHoverPreview(lastRootX, lastRootY, speedDpPerSec = 0f)
        return true
    }

    fun setMergeVisualPreview(active: Boolean) {
        if (!isDragging || isSettlingDrop) return
        val targetScale = if (active) 0.86f else 1.12f
        SpringPhysics.animate(
            dragGhost,
            DynamicAnimation.SCALE_X,
            targetScale,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        SpringPhysics.animate(
            dragGhost,
            DynamicAnimation.SCALE_Y,
            targetScale,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
    }

    fun onPagerSettled() {
        if (isDragging && !isSettlingDrop && edgeDirection == 0) {
            dispatchHoverPreview(lastRootX, lastRootY, speedDpPerSec = 0f)
        }
    }

    fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        return isDragging
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isDragging) return false
        if (isSettlingDrop) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                handleMove(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_UP -> {
                handleDrop(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelDrag()
                return true
            }
        }
        return true
    }

    private fun handleMove(rootX: Float, rootY: Float) {
        val now = SystemClock.uptimeMillis()
        val dtMs = (now - prevMoveTimeMs).coerceAtLeast(1L)
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val distDp = hypot(rootX - prevMoveX, rootY - prevMoveY) / density
        val instSpeed = (distDp * 1000f) / dtMs.toFloat()
        smoothedSpeedDpPerSec = smoothedSpeedDpPerSec * 0.65f + instSpeed * 0.35f
        prevMoveX = rootX
        prevMoveY = rootY
        prevMoveTimeMs = now

        lastRootX = rootX
        lastRootY = rootY
        dragGhost.translationX = rootX - touchOffsetX
        dragGhost.translationY = rootY - touchOffsetY + liftOffsetY

        mainHandler.removeCallbacks(idleSettleRunnable)
        updateEdgeZone(rootX)
        if (edgeDirection == 0) {
            dispatchHoverPreview(rootX, rootY, speedDpPerSec = smoothedSpeedDpPerSec)
            if (smoothedSpeedDpPerSec > 200f) {
                mainHandler.postDelayed(idleSettleRunnable, 120L)
            }
        }
    }

    private fun dispatchHoverPreview(
        rootX: Float,
        rootY: Float,
        speedDpPerSec: Float = 0f,
        isFinalDrop: Boolean = false
    ) {
        rootOverlay.getLocationInWindow(rootWindowLoc)
        val ghostW = if (dragGhost.width > 0) dragGhost.width.toFloat() else dp(72).toFloat()
        val ghostH = if (dragGhost.height > 0) dragGhost.height.toFloat() else dp(84).toFloat()
        val probeWindowX = rootWindowLoc[0] + (rootX - touchOffsetX) + ghostW * 0.5f
        val probeWindowY = rootWindowLoc[1] + (rootY - touchOffsetY) + ghostH * 0.5f

        val dv = dockView
        if (dv != null && onCommitDropToDock != null && dv.isWindowPointInDock(probeWindowX, probeWindowY)) {
            if (!hoveringDock) {
                hoveringDock = true
                pageProvider(activePageIdx)?.clearExternalDragPreview()
                dv.setDropHighlight(true)
                OrbitUi.haptic(rootOverlay, HapticFeedbackConstants.CLOCK_TICK)
            }
            dockDropIndex = dv.findDropInsertIndex(probeWindowX)
            pageProvider(activePageIdx)?.setDragStatusText("Release to pin to Dock")
            return
        }

        if (hoveringDock) {
            hoveringDock = false
            dv?.setDropHighlight(false)
        }

        pageProvider(activePageIdx)?.updateExternalDrag(
            probeWindowX = probeWindowX,
            probeWindowY = probeWindowY,
            isSamePage = (dragOrigin == DragOrigin.HOME_PAGE && activePageIdx == sourcePageIdx),
            sourceItemId = sourceItemId,
            pointerSpeedDpPerSec = speedDpPerSec,
            isFinalDrop = isFinalDrop,
            allowMerge = allowMergeForDrag
        )
    }

    private fun updateEdgeZone(rootX: Float) {
        val w = rootOverlay.width
        if (!isDragging || w <= 0) return

        val edgePx = dp(38).toFloat()
        val currentPages = pageCountProvider()
        val canLeft = activePageIdx > 0
        val canRight = activePageIdx < currentPages - 1 || currentPages < OrbitLayout.MAX_HOME_PAGES

        val nextDir = when {
            rootX < edgePx && canLeft -> -1
            rootX > w - edgePx && canRight -> +1
            else -> 0
        }

        if (nextDir == edgeDirection) return
        mainHandler.removeCallbacks(edgeFlipRunnable)
        edgeDirection = nextDir

        leftEdgeHint.visibility = if (nextDir < 0) FrameLayout.VISIBLE else FrameLayout.GONE
        if (nextDir > 0) {
            rightEdgeHint.text = if (activePageIdx >= currentPages - 1) "+ New\nScreen" else "▶\nScreen"
            rightEdgeHint.visibility = FrameLayout.VISIBLE
        } else {
            rightEdgeHint.visibility = FrameLayout.GONE
        }

        val pageView = pageProvider(activePageIdx)
        if (nextDir != 0) {
            pageView?.setDragStatusText(
                if (nextDir < 0) "Hold for Screen $activePageIdx…"
                else "Hold for Screen ${activePageIdx + 2}…"
            )
            val now = SystemClock.uptimeMillis()
            val delay = (nextFlipAllowedAtMs - now).coerceAtLeast(420L)
            mainHandler.postDelayed(edgeFlipRunnable, delay)
        } else {
            pageView?.setDragStatusText(null)
        }
    }

    private fun performEdgePageFlip() {
        val dir = edgeDirection
        if (!isDragging || dir == 0) return

        val targetIdx = activePageIdx + dir
        if (targetIdx < 0 || targetIdx >= OrbitLayout.MAX_HOME_PAGES) return

        val oldPage = pageProvider(activePageIdx)
        oldPage?.clearExternalDragPreview()

        val createTrailing = targetIdx >= pageCountProvider()
        if (!onNavigateToPage(targetIdx, createTrailing)) return

        activePageIdx = targetIdx
        nextFlipAllowedAtMs = SystemClock.uptimeMillis() + 720L
        OrbitUi.haptic(rootOverlay, HapticFeedbackConstants.LONG_PRESS)

        // Post once so ViewPager2/RecyclerView binds the target HomeCockpitView if newly created.
        mainHandler.post {
            if (!isDragging) return@post
            val nextPage = pageProvider(activePageIdx)
            nextPage?.setEditMode(true)
            nextPage?.setExternalDragSourceHidden(
                itemId = sourceItemId,
                hidden = (activePageIdx == sourcePageIdx)
            )
            val currentPages = pageCountProvider()
            val canContinue = (dir < 0 && activePageIdx > 0) ||
                (dir > 0 && (activePageIdx < currentPages - 1 || currentPages < OrbitLayout.MAX_HOME_PAGES))
            if (edgeDirection == dir && canContinue) {
                if (dir > 0) {
                    rightEdgeHint.text = if (activePageIdx >= currentPages - 1) "+ New\nScreen" else "▶\nScreen"
                }
                nextPage?.setDragStatusText("Moved to Screen ${activePageIdx + 1} • Slide inward to place")
                mainHandler.postDelayed(edgeFlipRunnable, 720L)
            } else {
                edgeDirection = 0
                leftEdgeHint.visibility = FrameLayout.GONE
                rightEdgeHint.visibility = FrameLayout.GONE
                dispatchHoverPreview(lastRootX, lastRootY)
            }
        }
    }

    private fun handleDrop(rootX: Float, rootY: Float) {
        if (isSettlingDrop) return
        mainHandler.removeCallbacks(edgeFlipRunnable)
        mainHandler.removeCallbacks(idleSettleRunnable)
        dispatchHoverPreview(rootX, rootY, speedDpPerSec = 0f, isFinalDrop = true)

        val finalPageIdx = activePageIdx
        val srcPageIdx = sourcePageIdx
        val movedId = sourceItemId
        val origin = dragOrigin
        val folderId = sourceFolderId
        val appKey = sourceAppKey

        if (hoveringDock && onCommitDropToDock != null) {
            val dockInsert = dockDropIndex
            val destWin = dockView?.getDockDropSlotWindowTopLeft(dockInsert)
            val commitDock = {
                onCommitDropToDock.invoke(origin, srcPageIdx, folderId, movedId, appKey, dockInsert)
            }
            if (destWin != null) {
                animateGhostToWindowThenCommit(destWin, isMerge = false, onCommit = commitDock)
            } else {
                clearVisuals()
                commitDock()
            }
            return
        }

        val activePageView = pageProvider(finalPageIdx)
        val target = activePageView?.peekExternalDropTarget()
        val destWindow = if (target != null) activePageView?.getCellWindowTopLeft(target.slotIndex) else null

        val runCommit = {
            if (target != null) {
                val mergeTargetId = if (target.isMerge) target.targetItemId else null
                when (origin) {
                    DragOrigin.HOME_PAGE -> {
                        if (mergeTargetId != null) {
                            onCommitGroup(srcPageIdx, movedId, finalPageIdx, mergeTargetId)
                        } else {
                            onCommitMove(srcPageIdx, movedId, finalPageIdx, target.slotIndex)
                        }
                    }
                    DragOrigin.DOCK -> {
                        onCommitDockToHome?.invoke(movedId, finalPageIdx, target.slotIndex, mergeTargetId)
                    }
                    DragOrigin.FOLDER -> {
                        if (folderId != null && appKey != null) {
                            onCommitFolderToHome?.invoke(folderId, appKey, finalPageIdx, target.slotIndex, mergeTargetId)
                        }
                    }
                    DragOrigin.DRAWER -> {
                        if (appKey != null) {
                            onCommitDrawerToHome?.invoke(appKey, finalPageIdx, target.slotIndex, mergeTargetId)
                        }
                    }
                }
            }
        }

        if (target != null && destWindow != null) {
            activePageView?.hideDropHighlightOnly()
            animateGhostToWindowThenCommit(destWindow, isMerge = target.isMerge, onCommit = runCommit)
            return
        }

        clearVisuals()
        if (target != null) {
            OrbitUi.haptic(
                rootOverlay,
                if (target.isMerge) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
            )
            runCommit()
        }
    }

    private fun animateGhostToWindowThenCommit(
        destWindow: Pair<Float, Float>,
        isMerge: Boolean,
        onCommit: () -> Unit
    ) {
        isSettlingDrop = true
        leftEdgeHint.visibility = FrameLayout.GONE
        rightEdgeHint.visibility = FrameLayout.GONE
        edgeDirection = 0
        liftAnim?.cancel()
        liftAnim = null

        rootOverlay.getLocationInWindow(rootWindowLoc)
        val destRootX = destWindow.first - rootWindowLoc[0]
        val destRootY = destWindow.second - rootWindowLoc[1]

        OrbitUi.haptic(
            rootOverlay,
            if (isMerge) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
        )

        var committed = false
        val finishCommit = {
            if (!committed && isDragging) {
                committed = true
                dropSettleFallback?.let { mainHandler.removeCallbacks(it) }
                dropSettleFallback = null
                clearVisuals()
                onCommit()
            }
        }

        val targetScale = if (isMerge) 0.58f else 1.0f
        SpringPhysics.animate(
            dragGhost,
            DynamicAnimation.TRANSLATION_X,
            destRootX,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = { canceled -> if (!canceled) finishCommit() }
        )
        SpringPhysics.animate(
            dragGhost,
            DynamicAnimation.TRANSLATION_Y,
            destRootY,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        SpringPhysics.animate(
            dragGhost,
            DynamicAnimation.SCALE_X,
            targetScale,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        SpringPhysics.animate(
            dragGhost,
            DynamicAnimation.SCALE_Y,
            targetScale,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        val fallback = Runnable { finishCommit() }
        dropSettleFallback = fallback
        mainHandler.postDelayed(fallback, 160L)
    }

    fun cancelDrag() {
        if (!isDragging) return
        clearVisuals()
    }

    private fun clearVisuals() {
        mainHandler.removeCallbacks(edgeFlipRunnable)
        mainHandler.removeCallbacks(idleSettleRunnable)
        dropSettleFallback?.let { mainHandler.removeCallbacks(it) }
        dropSettleFallback = null
        liftAnim?.cancel()
        liftAnim = null
        liftOffsetY = 0f
        isSettlingDrop = false
        hoveringDock = false
        dockView?.setDropHighlight(false)
        dockView?.setDragSourceHidden(sourceItemId, false)
        leftEdgeHint.visibility = FrameLayout.GONE
        rightEdgeHint.visibility = FrameLayout.GONE
        edgeDirection = 0

        pageProvider(sourcePageIdx)?.apply {
            setExternalDragSourceHidden(sourceItemId, false)
            clearExternalDragPreview()
        }
        if (activePageIdx != sourcePageIdx) {
            pageProvider(activePageIdx)?.clearExternalDragPreview()
        }

        SpringPhysics.cancel(dragGhost, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.SCALE_Y)
        dragGhost.visibility = FrameLayout.GONE
        dragGhost.setImageDrawable(null)
        dragBitmap?.recycle()
        dragBitmap = null

        homePager.isUserInputEnabled = true
        isDragging = false
        dragOrigin = DragOrigin.HOME_PAGE
        sourcePageIdx = -1
        activePageIdx = -1
        sourceItemId = ""
        sourceFolderId = null
        sourceAppKey = null
        smoothedSpeedDpPerSec = 0f
    }

    fun destroy() {
        mainHandler.removeCallbacks(edgeFlipRunnable)
        mainHandler.removeCallbacks(idleSettleRunnable)
        dropSettleFallback?.let { mainHandler.removeCallbacks(it) }
        dropSettleFallback = null
        liftAnim?.cancel()
        liftAnim = null
        dragBitmap?.recycle()
        dragBitmap = null
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()
}
