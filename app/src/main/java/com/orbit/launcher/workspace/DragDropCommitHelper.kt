package com.orbit.launcher.workspace

import android.appwidget.AppWidgetProviderInfo
import android.os.Handler
import android.view.HapticFeedbackConstants
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.ui.OrbitUi

/**
 * Snapshot of active drag state captured at finger release so settlement springs can
 * safely commit layout mutations after clearing drag chrome.
 */
internal data class DragDropSnapshot(
    val origin: DragOrigin,
    val sourcePageIdx: Int,
    val finalPageIdx: Int,
    val movedId: String,
    val batchIds: List<String>,
    val widgetId: String?,
    val newWidgetProvider: AppWidgetProviderInfo?,
    val widgetColSpan: Int,
    val widgetRowSpan: Int,
    val folderId: String?,
    val appKey: AppKey?,
    val topAction: TopDropAction?,
    val hoveringDock: Boolean,
    val allowsDock: Boolean,
    val dockDropIndex: Int
)

/**
 * Executes drop routing (Top bar actions, widgets, dock pins, home grid moves/merges)
 * and animates the drag ghost smoothly into its destination slot before committing.
 */
internal class DragDropCommitHelper(
    private val rootOverlay: DragRootFrameLayout,
    private val dragGhost: ImageView,
    private val topDropBar: TopDragDropZoneBar,
    private val autoScrollHelper: DragAutoScrollHelper,
    private val mainHandler: Handler,
    private val pageProvider: (Int) -> HomeCockpitView?,
    private val dockView: DockView?,
    private val onCommitMove: (Int, String, Int, Int) -> Unit,
    private val onCommitGroup: (Int, String, Int, String) -> Unit,
    private val onCommitDropToDock: ((DragOrigin, Int, String?, String, AppKey?, Int) -> Unit)?,
    private val onCommitDockToHome: ((String, Int, Int, String?) -> Unit)?,
    private val onCommitFolderToHome: ((String, AppKey, Int, Int, String?) -> Unit)?,
    private val onCommitDrawerToHome: ((AppKey, Int, Int, String?) -> Unit)?,
    private val isStillDragging: () -> Boolean,
    private val cancelLiftAnim: () -> Unit,
    private val clearEdgeDirection: () -> Unit,
    private val clearVisuals: (notifyDragEnd: Boolean) -> Boolean,
    private val notifyDragEnded: () -> Unit,
    private val onSettlingChanged: (Boolean) -> Unit,
    private val onFallbackScheduled: (Runnable?) -> Unit
) {
    fun resolveAndCommitDrop(
        snapshot: DragDropSnapshot,
        onDropRemove: ((DragOrigin, Int, String, List<String>, String?, String?, AppKey?) -> Unit)?,
        onDropAppInfo: ((AppKey) -> Unit)?,
        onDropUninstall: ((AppKey) -> Unit)?,
        onCommitBatchMove: ((Int, List<String>, Int, Int) -> Unit)?,
        onCommitBatchGroup: ((Int, List<String>, Int, String) -> Unit)?,
        onCommitWidgetMove: ((Int, String, Int, Int, Int) -> Unit)?,
        onCommitWidgetStack: ((Int, String, Int, String) -> Unit)?,
        onCommitNewWidgetDrop: ((AppWidgetProviderInfo, Int, Int, Int, Int, Int, String?) -> Unit)?
    ) {
        if (snapshot.topAction != null) {
            OrbitUi.haptic(rootOverlay, HapticFeedbackConstants.LONG_PRESS)
            val notifyEnd = clearVisuals(false)
            when (snapshot.topAction) {
                TopDropAction.REMOVE -> onDropRemove?.invoke(
                    snapshot.origin,
                    snapshot.sourcePageIdx,
                    snapshot.movedId,
                    snapshot.batchIds,
                    snapshot.widgetId,
                    snapshot.folderId,
                    snapshot.appKey
                )
                TopDropAction.APP_INFO -> snapshot.appKey?.let { onDropAppInfo?.invoke(it) }
                TopDropAction.UNINSTALL -> snapshot.appKey?.let { onDropUninstall?.invoke(it) }
            }
            if (notifyEnd) notifyDragEnded()
            return
        }

        if (snapshot.origin == DragOrigin.WIDGET || snapshot.origin == DragOrigin.NEW_WIDGET) {
            val activePageView = pageProvider(snapshot.finalPageIdx)
            val wTarget = activePageView?.peekExternalWidgetDropTarget()
            val destWin = wTarget?.let { activePageView.getSpanWindowTopLeft(it.row, it.col) }
            val runWidgetCommit = {
                if (wTarget != null) {
                    if (snapshot.origin == DragOrigin.WIDGET && snapshot.widgetId != null) {
                        if (wTarget.stackTargetWidgetId != null) {
                            onCommitWidgetStack?.invoke(
                                snapshot.sourcePageIdx,
                                snapshot.widgetId,
                                snapshot.finalPageIdx,
                                wTarget.stackTargetWidgetId
                            )
                        } else {
                            onCommitWidgetMove?.invoke(
                                snapshot.sourcePageIdx,
                                snapshot.widgetId,
                                snapshot.finalPageIdx,
                                wTarget.row,
                                wTarget.col
                            )
                        }
                    } else if (snapshot.origin == DragOrigin.NEW_WIDGET && snapshot.newWidgetProvider != null) {
                        onCommitNewWidgetDrop?.invoke(
                            snapshot.newWidgetProvider,
                            snapshot.finalPageIdx,
                            wTarget.row,
                            wTarget.col,
                            snapshot.widgetColSpan,
                            snapshot.widgetRowSpan,
                            wTarget.stackTargetWidgetId
                        )
                    }
                }
            }
            if (wTarget != null && destWin != null) {
                activePageView.hideDropHighlightOnly()
                animateGhostToWindowThenCommit(destWin, wTarget.stackTargetWidgetId != null, runWidgetCommit)
            } else {
                val notifyEnd = clearVisuals(false)
                runWidgetCommit()
                if (notifyEnd) notifyDragEnded()
            }
            return
        }

        if (snapshot.hoveringDock && onCommitDropToDock != null && snapshot.allowsDock) {
            val destWin = dockView?.getDockDropSlotWindowTopLeft(snapshot.dockDropIndex)
            val commitDock = {
                onCommitDropToDock.invoke(
                    snapshot.origin,
                    snapshot.sourcePageIdx,
                    snapshot.folderId,
                    snapshot.movedId,
                    snapshot.appKey,
                    snapshot.dockDropIndex
                )
            }
            if (destWin != null) {
                animateGhostToWindowThenCommit(destWin, isMerge = false, onCommit = commitDock)
            } else {
                val notifyEnd = clearVisuals(false)
                commitDock()
                if (notifyEnd) notifyDragEnded()
            }
            return
        }

        val activePageView = pageProvider(snapshot.finalPageIdx)
        val target = activePageView?.peekExternalDropTarget()
        val destWindow = target?.let { activePageView.getCellWindowTopLeft(it.slotIndex) }
        val runCommit = {
            if (target != null) {
                val mergeTargetId = if (target.isMerge) target.targetItemId else null
                when (snapshot.origin) {
                    DragOrigin.HOME_PAGE -> {
                        if (mergeTargetId != null) {
                            onCommitGroup(snapshot.sourcePageIdx, snapshot.movedId, snapshot.finalPageIdx, mergeTargetId)
                        } else {
                            onCommitMove(snapshot.sourcePageIdx, snapshot.movedId, snapshot.finalPageIdx, target.slotIndex)
                        }
                    }
                    DragOrigin.BATCH -> {
                        if (mergeTargetId != null) {
                            onCommitBatchGroup?.invoke(snapshot.sourcePageIdx, snapshot.batchIds, snapshot.finalPageIdx, mergeTargetId)
                        } else {
                            onCommitBatchMove?.invoke(snapshot.sourcePageIdx, snapshot.batchIds, snapshot.finalPageIdx, target.slotIndex)
                        }
                    }
                    DragOrigin.DOCK -> {
                        onCommitDockToHome?.invoke(snapshot.movedId, snapshot.finalPageIdx, target.slotIndex, mergeTargetId)
                    }
                    DragOrigin.FOLDER -> {
                        if (snapshot.folderId != null && snapshot.appKey != null) {
                            onCommitFolderToHome?.invoke(snapshot.folderId, snapshot.appKey, snapshot.finalPageIdx, target.slotIndex, mergeTargetId)
                        }
                    }
                    DragOrigin.DRAWER -> {
                        if (snapshot.appKey != null) {
                            onCommitDrawerToHome?.invoke(snapshot.appKey, snapshot.finalPageIdx, target.slotIndex, mergeTargetId)
                        }
                    }
                    DragOrigin.WIDGET, DragOrigin.NEW_WIDGET -> Unit
                }
            }
        }

        if (target != null && destWindow != null) {
            activePageView.hideDropHighlightOnly()
            animateGhostToWindowThenCommit(destWindow, isMerge = target.isMerge, onCommit = runCommit)
            return
        }

        val notifyEnd = clearVisuals(false)
        if (target != null) {
            OrbitUi.haptic(
                rootOverlay,
                if (target.isMerge) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
            )
            runCommit()
        }
        if (notifyEnd) notifyDragEnded()
    }

    private fun animateGhostToWindowThenCommit(
        destWindow: Pair<Float, Float>,
        isMerge: Boolean,
        onCommit: () -> Unit
    ) {
        onSettlingChanged(true)
        topDropBar.hide()
        autoScrollHelper.hideAll()
        clearEdgeDirection()
        cancelLiftAnim()

        val rootLoc = IntArray(2)
        rootOverlay.getLocationInWindow(rootLoc)
        val destRootX = destWindow.first - rootLoc[0]
        val destRootY = destWindow.second - rootLoc[1]

        OrbitUi.haptic(
            rootOverlay,
            if (isMerge) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
        )

        var committed = false
        var fallbackRef: Runnable? = null
        val finishCommit = {
            if (!committed && isStillDragging()) {
                committed = true
                fallbackRef?.let { mainHandler.removeCallbacks(it) }
                onFallbackScheduled(null)
                val notifyEnd = clearVisuals(false)
                onCommit()
                if (notifyEnd) notifyDragEnded()
            }
        }

        val targetScale = if (isMerge) 0.58f else 1.0f
        SpringPhysics.animate(dragGhost, DynamicAnimation.ROTATION, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM)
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
        fallbackRef = fallback
        onFallbackScheduled(fallback)
        mainHandler.postDelayed(fallback, 160L)
    }
}
