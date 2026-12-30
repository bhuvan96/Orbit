package com.orbit.launcher.workspace

import android.view.View
import com.orbit.launcher.core.BlurEngine
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.search.CommandPaletteOverlay
import com.orbit.launcher.smartspace.SmartspaceNotificationExpansionOverlay
import com.orbit.launcher.widgets.PopupWidgetOverlay
import com.orbit.launcher.widgets.WidgetPickerOverlay

enum class OverlaySlot {
    DRAWER,
    PALETTE,
    FOLDER,
    POPUP_WIDGET,
    MINDFUL_PAUSE,
    PAGE_MANAGER,
    WIDGET_PICKER,
    SMARTSPACE_NOTIF,
    TAP_TO_MOVE
}

data class OverlayPresence(
    val drawerOpen: Boolean = false,
    val paletteOpen: Boolean = false,
    val folderOpen: Boolean = false,
    val popupWidgetOpen: Boolean = false,
    val mindfulPauseOpen: Boolean = false,
    val pageManagerOpen: Boolean = false,
    val widgetPickerOpen: Boolean = false,
    val smartspaceNotifOpen: Boolean = false,
    val tapToMoveActive: Boolean = false,
    val anchoredPopupOpen: Boolean = false
)

/**
 * Pure JVM-testable rules for multi-overlay blur envelopes, per-slot target blur intensity,
 * accessibility suppression, and lifecycle resync.
 *
 * Ensures:
 * - Dismissing multiple overlays simultaneously yields a smooth monotonic max envelope (no strobing).
 * - Dismissing an upper overlay never snaps blur off while a lower overlay stays open or is still animating.
 * - Anchored Smartspace notification expansion settles at 0.65f instead of snapping up to 1f.
 * - Tap-to-Move and Anchored Quick Popup stay blur-free while still counting as open overlays.
 */
object OverlayBlurPolicy {

    const val SMARTSPACE_NOTIF_BLUR: Float = 0.65f

    fun targetBlurFor(slot: OverlaySlot): Float = when (slot) {
        OverlaySlot.TAP_TO_MOVE -> 0f
        OverlaySlot.SMARTSPACE_NOTIF -> SMARTSPACE_NOTIF_BLUR
        else -> 1f
    }

    fun isSlotOpen(presence: OverlayPresence, slot: OverlaySlot): Boolean = when (slot) {
        OverlaySlot.DRAWER -> presence.drawerOpen
        OverlaySlot.PALETTE -> presence.paletteOpen
        OverlaySlot.FOLDER -> presence.folderOpen
        OverlaySlot.POPUP_WIDGET -> presence.popupWidgetOpen
        OverlaySlot.MINDFUL_PAUSE -> presence.mindfulPauseOpen
        OverlaySlot.PAGE_MANAGER -> presence.pageManagerOpen
        OverlaySlot.WIDGET_PICKER -> presence.widgetPickerOpen
        OverlaySlot.SMARTSPACE_NOTIF -> presence.smartspaceNotifOpen
        OverlaySlot.TAP_TO_MOVE -> presence.tapToMoveActive
    }

    fun anyOpen(presence: OverlayPresence, exclude: OverlaySlot? = null): Boolean =
        presence.anchoredPopupOpen ||
            OverlaySlot.entries.any { slot -> slot != exclude && isSlotOpen(presence, slot) }

    fun anyBlurringOpen(presence: OverlayPresence, exclude: OverlaySlot? = null): Boolean =
        OverlaySlot.entries.any { slot ->
            targetBlurFor(slot) > 0f && slot != exclude && isSlotOpen(presence, slot)
        }

    fun resolveSettledBlurProgress(presence: OverlayPresence, exclude: OverlaySlot? = null): Float {
        var maxBlur = 0f
        for (slot in OverlaySlot.entries) {
            if (slot == exclude) continue
            if (isSlotOpen(presence, slot)) {
                val target = targetBlurFor(slot)
                if (target > maxBlur) maxBlur = target
            }
        }
        return maxBlur
    }

    fun resolveBlurProgress(
        requestedProgress: Float,
        presence: OverlayPresence,
        source: OverlaySlot
    ): Float {
        val clamped = requestedProgress.coerceIn(0f, 1f)
        val otherSettled = resolveSettledBlurProgress(presence, exclude = source)
        return maxOf(clamped, otherSettled)
    }

    /**
     * Computes the aggregate monotonic blur envelope across all live slot progress values and any
     * open non-source overlays so stacked dismissals never fight or strobe.
     */
    fun computeEnvelopeBlur(
        slotProgress: FloatArray,
        presence: OverlayPresence,
        activeSource: OverlaySlot? = null
    ): Float {
        var maxBlur = 0f
        for (slot in OverlaySlot.entries) {
            if (targetBlurFor(slot) <= 0f) continue
            val idx = slot.ordinal
            val live = if (idx < slotProgress.size) slotProgress[idx].coerceIn(0f, 1f) else 0f
            if (live > maxBlur) maxBlur = live
            if (slot != activeSource && isSlotOpen(presence, slot)) {
                val target = targetBlurFor(slot)
                if (target > maxBlur) maxBlur = target
            }
        }
        return maxBlur
    }
}

/**
 * Centralized lifecycle, blur, theme, insets, accessibility, and teardown coordinator for every
 * launcher overlay so all overlays share identical behavior with zero drift.
 */
class OverlayCoordinator(
    private val drawerSheet: AppDrawerSheet,
    private val paletteOverlay: CommandPaletteOverlay,
    private val folderOverlay: FolderOverlay,
    private val popupWidgetOverlay: PopupWidgetOverlay,
    private val mindfulPauseOverlay: MindfulPauseOverlay,
    private val pageManagerOverlay: PageManagerOverlay,
    private val widgetPickerOverlay: WidgetPickerOverlay,
    private val smartspaceNotifOverlay: SmartspaceNotificationExpansionOverlay,
    private val anchoredQuickPopup: AnchoredQuickPopup,
    private val tapToMoveOverlay: TapToMoveOverlay,
    private val blurEngine: BlurEngine,
    private val workspaceViews: List<View>,
    private val onGestureExclusionChanged: () -> Unit
) {
    private val slotBlurProgress = FloatArray(OverlaySlot.entries.size)
    private var suppressingTeardown = false
    private var lastReportedAnyOpen: Boolean? = null

    fun snapshotPresence(): OverlayPresence = OverlayPresence(
        drawerOpen = drawerSheet.isOpen,
        paletteOpen = paletteOverlay.isOpen,
        folderOpen = folderOverlay.isOpen,
        popupWidgetOpen = popupWidgetOverlay.isOpen,
        mindfulPauseOpen = mindfulPauseOverlay.isOpen,
        pageManagerOpen = pageManagerOverlay.isOpen,
        widgetPickerOpen = widgetPickerOverlay.isOpen,
        smartspaceNotifOpen = smartspaceNotifOverlay.isOpen,
        tapToMoveActive = tapToMoveOverlay.isActive,
        anchoredPopupOpen = anchoredQuickPopup.isOpen
    )

    fun hasAnyOpen(exclude: OverlaySlot? = null): Boolean =
        OverlayBlurPolicy.anyOpen(snapshotPresence(), exclude = exclude)

    fun wireLifecycleCallbacks() {
        drawerSheet.onBlurProgress = makeBlurCallback(OverlaySlot.DRAWER)
        drawerSheet.onClosed = { onOverlayClosed(OverlaySlot.DRAWER) }

        paletteOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.PALETTE)
        paletteOverlay.onClosed = { onOverlayClosed(OverlaySlot.PALETTE) }

        folderOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.FOLDER)
        folderOverlay.onClosed = { onOverlayClosed(OverlaySlot.FOLDER) }

        popupWidgetOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.POPUP_WIDGET)
        popupWidgetOverlay.onClosed = { onOverlayClosed(OverlaySlot.POPUP_WIDGET) }

        mindfulPauseOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.MINDFUL_PAUSE)
        mindfulPauseOverlay.onClosed = { onOverlayClosed(OverlaySlot.MINDFUL_PAUSE) }

        pageManagerOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.PAGE_MANAGER)
        pageManagerOverlay.onDismissed = { onOverlayClosed(OverlaySlot.PAGE_MANAGER) }

        widgetPickerOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.WIDGET_PICKER)
        widgetPickerOverlay.onClosed = { onOverlayClosed(OverlaySlot.WIDGET_PICKER) }

        smartspaceNotifOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.SMARTSPACE_NOTIF)
        smartspaceNotifOverlay.onDismissed = { onOverlayClosed(OverlaySlot.SMARTSPACE_NOTIF) }

        anchoredQuickPopup.onOpened = {
            if (!suppressingTeardown) notifyGestureExclusionIfChanged(snapshotPresence())
        }
        anchoredQuickPopup.onDismissed = {
            if (!suppressingTeardown) notifyGestureExclusionIfChanged(snapshotPresence())
        }
    }

    fun applyInsets(topInset: Int, bottomInset: Int) {
        drawerSheet.applySystemInsets(topInset, bottomInset)
        tapToMoveOverlay.applyInsets(topInset, bottomInset)
        pageManagerOverlay.applyInsets(topInset, bottomInset)
        widgetPickerOverlay.applyInsets(topInset, bottomInset)
    }

    fun applyThemeAndPalette(palette: OrbitPalette, prefs: OrbitPrefs) {
        val effectivePrefs = if (prefs.blurEnabled == blurEngine.isEffectiveBlurActive) {
            prefs
        } else {
            prefs.copy(blurEnabled = blurEngine.isEffectiveBlurActive)
        }
        drawerSheet.applyTheme(palette, effectivePrefs)
        paletteOverlay.applyTheme(palette, effectivePrefs)
        folderOverlay.applyPalette(palette, effectivePrefs.blurEnabled)
        popupWidgetOverlay.applyPalette(palette, effectivePrefs.blurEnabled)
        mindfulPauseOverlay.applyPalette(palette, effectivePrefs.blurEnabled)
        anchoredQuickPopup.applyPalette(palette)
        smartspaceNotifOverlay.applyPalette(palette, effectivePrefs.blurEnabled)
        tapToMoveOverlay.applyPalette(palette)
        pageManagerOverlay.applyPalette(palette, effectivePrefs.blurEnabled)
        widgetPickerOverlay.applyPalette(palette, effectivePrefs.blurEnabled)
    }

    fun syncBlurAndAccessibility() {
        if (suppressingTeardown) return
        val presence = snapshotPresence()
        val envelope = OverlayBlurPolicy.computeEnvelopeBlur(slotBlurProgress, presence)
        setWorkspaceAccessibilityHidden(envelope > 0f)
        blurEngine.setProgress(envelope)
        notifyGestureExclusionIfChanged(presence)
    }

    /**
     * Re-syncs blur & accessibility on Activity onResume() in case an overlay (e.g. App Drawer
     * when opening Settings) stayed open across a pause/resume cycle.
     */
    fun onResumeSync() {
        val presence = snapshotPresence()
        for (slot in OverlaySlot.entries) {
            slotBlurProgress[slot.ordinal] = if (OverlayBlurPolicy.isSlotOpen(presence, slot)) {
                OverlayBlurPolicy.targetBlurFor(slot)
            } else {
                0f
            }
        }
        val settled = OverlayBlurPolicy.resolveSettledBlurProgress(presence)
        setWorkspaceAccessibilityHidden(settled > 0f)
        blurEngine.resync(settled)
        notifyGestureExclusionIfChanged(presence)
    }

    /**
     * Immediately finalizes any in-flight close animations and dismisses transient overlays on
     * Activity onStop() without pulsing BlurEngine right before Activity teardown clears it.
     */
    fun onStopCleanup(onClearTapToMove: () -> Unit) {
        suppressingTeardown = true
        try {
            slotBlurProgress.fill(0f)
            anchoredQuickPopup.dismissImmediate()
            smartspaceNotifOverlay.dismissImmediate()
            widgetPickerOverlay.dismissImmediate()
            pageManagerOverlay.dismissImmediate()
            paletteOverlay.finishCloseImmediate()
            folderOverlay.finishCloseImmediate()
            popupWidgetOverlay.finishCloseImmediate()
            mindfulPauseOverlay.finishCloseImmediate()
            drawerSheet.finishCloseImmediate()
            if (tapToMoveOverlay.isActive) {
                tapToMoveOverlay.dismiss()
                onClearTapToMove()
            }
            val presence = snapshotPresence()
            setWorkspaceAccessibilityHidden(OverlayBlurPolicy.anyBlurringOpen(presence))
            lastReportedAnyOpen = OverlayBlurPolicy.anyOpen(presence)
        } finally {
            suppressingTeardown = false
        }
    }

    /**
     * Dismisses only the single top-most overlay above App Drawer, matching BackTargetResolver
     * so predictive back preview and commit always operate on the exact same overlay.
     */
    fun closeTopMostOverlayAboveDrawer(onClearTapToMove: () -> Unit): Boolean {
        val closed = when {
            anchoredQuickPopup.isOpen -> {
                anchoredQuickPopup.dismissImmediate()
                true
            }
            tapToMoveOverlay.isActive -> {
                tapToMoveOverlay.dismiss()
                onClearTapToMove()
                true
            }
            smartspaceNotifOverlay.isOpen -> {
                smartspaceNotifOverlay.dismiss()
                true
            }
            widgetPickerOverlay.isOpen -> {
                widgetPickerOverlay.dismiss()
                true
            }
            pageManagerOverlay.isOpen -> {
                pageManagerOverlay.dismiss()
                true
            }
            mindfulPauseOverlay.isOpen -> {
                mindfulPauseOverlay.close()
                true
            }
            paletteOverlay.isOpen -> {
                paletteOverlay.close()
                true
            }
            popupWidgetOverlay.isOpen -> {
                popupWidgetOverlay.close()
                true
            }
            folderOverlay.isOpen -> {
                folderOverlay.close()
                true
            }
            else -> false
        }
        if (closed) notifyGestureExclusionIfChanged(snapshotPresence())
        return closed
    }

    fun closeOverlaysAboveDrawer(onClearTapToMove: () -> Unit): Boolean {
        var closed = false
        if (anchoredQuickPopup.isOpen) {
            anchoredQuickPopup.dismissImmediate()
            closed = true
        }
        if (smartspaceNotifOverlay.isOpen) {
            smartspaceNotifOverlay.dismiss()
            closed = true
        }
        if (tapToMoveOverlay.isActive) {
            tapToMoveOverlay.dismiss()
            onClearTapToMove()
            closed = true
        }
        if (pageManagerOverlay.isOpen) {
            pageManagerOverlay.dismiss()
            closed = true
        }
        if (widgetPickerOverlay.isOpen) {
            widgetPickerOverlay.dismiss()
            closed = true
        }
        if (mindfulPauseOverlay.isOpen) {
            mindfulPauseOverlay.close()
            closed = true
        }
        if (paletteOverlay.isOpen) {
            paletteOverlay.close()
            closed = true
        }
        if (popupWidgetOverlay.isOpen) {
            popupWidgetOverlay.close()
            closed = true
        }
        if (folderOverlay.isOpen) {
            folderOverlay.close()
            closed = true
        }
        if (closed) notifyGestureExclusionIfChanged(snapshotPresence())
        return closed
    }

    fun closeAllOverlays(onClearTapToMove: () -> Unit): Boolean {
        var closed = closeOverlaysAboveDrawer(onClearTapToMove)
        if (drawerSheet.isOpen) {
            drawerSheet.close()
            closed = true
        }
        if (closed) notifyGestureExclusionIfChanged(snapshotPresence())
        return closed
    }

    private fun onOverlayClosed(slot: OverlaySlot) {
        slotBlurProgress[slot.ordinal] = 0f
        if (suppressingTeardown) return
        syncBlurAndAccessibility()
    }

    private fun makeBlurCallback(source: OverlaySlot): (Float) -> Unit = { progress ->
        val clamped = progress.coerceIn(0f, 1f)
        slotBlurProgress[source.ordinal] = clamped
        if (!suppressingTeardown) {
            val presence = snapshotPresence()
            val envelope = OverlayBlurPolicy.computeEnvelopeBlur(slotBlurProgress, presence, activeSource = source)
            setWorkspaceAccessibilityHidden(envelope > 0f)
            blurEngine.setProgress(envelope)
            notifyGestureExclusionIfChanged(presence)
        }
    }

    private fun notifyGestureExclusionIfChanged(presence: OverlayPresence) {
        val anyOpen = OverlayBlurPolicy.anyOpen(presence)
        if (lastReportedAnyOpen != anyOpen) {
            lastReportedAnyOpen = anyOpen
            onGestureExclusionChanged()
        }
    }

    private fun setWorkspaceAccessibilityHidden(hidden: Boolean) {
        val importance = if (hidden) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        workspaceViews.forEach {
            if (it.importantForAccessibility != importance) {
                it.importantForAccessibility = importance
            }
        }
    }
}
