package com.orbit.launcher.workspace

import android.view.View
import com.orbit.launcher.core.BlurEngine
import com.orbit.launcher.core.HomeDragMath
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
    val tapToMoveActive: Boolean = false
)

/**
 * Pure JVM-testable rules for multi-overlay blur, accessibility suppression, and lifecycle resync.
 * Ensures dismissing an upper overlay never snaps blur off while a lower overlay stays open,
 * and keeps Tap-to-Move (which interacts directly with the visible Home grid) blur-free.
 */
object OverlayBlurPolicy {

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
        OverlaySlot.entries.any { slot -> slot != exclude && isSlotOpen(presence, slot) }

    fun anyBlurringOpen(presence: OverlayPresence, exclude: OverlaySlot? = null): Boolean =
        OverlaySlot.entries.any { slot ->
            slot != OverlaySlot.TAP_TO_MOVE && slot != exclude && isSlotOpen(presence, slot)
        }

    fun resolveBlurProgress(
        requestedProgress: Float,
        presence: OverlayPresence,
        source: OverlaySlot
    ): Float = HomeDragMath.resolveOverlayBlurProgress(
        requestedProgress = requestedProgress,
        otherNonClosingOverlayOpen = anyBlurringOpen(presence, exclude = source)
    )

    fun resolveSettledBlurProgress(presence: OverlayPresence): Float =
        if (anyBlurringOpen(presence)) 1f else 0f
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
    fun snapshotPresence(): OverlayPresence = OverlayPresence(
        drawerOpen = drawerSheet.isOpen,
        paletteOpen = paletteOverlay.isOpen,
        folderOpen = folderOverlay.isOpen,
        popupWidgetOpen = popupWidgetOverlay.isOpen,
        mindfulPauseOpen = mindfulPauseOverlay.isOpen,
        pageManagerOpen = pageManagerOverlay.isOpen,
        widgetPickerOpen = widgetPickerOverlay.isOpen,
        smartspaceNotifOpen = smartspaceNotifOverlay.isOpen,
        tapToMoveActive = tapToMoveOverlay.isActive
    )

    fun hasAnyOpen(exclude: OverlaySlot? = null): Boolean =
        OverlayBlurPolicy.anyOpen(snapshotPresence(), exclude = exclude)

    fun wireLifecycleCallbacks() {
        drawerSheet.onBlurProgress = makeBlurCallback(OverlaySlot.DRAWER)
        drawerSheet.onClosed = { syncBlurAndAccessibility() }

        paletteOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.PALETTE)
        paletteOverlay.onClosed = { syncBlurAndAccessibility() }

        folderOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.FOLDER)
        folderOverlay.onClosed = { syncBlurAndAccessibility() }

        popupWidgetOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.POPUP_WIDGET)
        popupWidgetOverlay.onClosed = { syncBlurAndAccessibility() }

        mindfulPauseOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.MINDFUL_PAUSE)
        mindfulPauseOverlay.onClosed = { syncBlurAndAccessibility() }

        pageManagerOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.PAGE_MANAGER)
        pageManagerOverlay.onDismissed = { syncBlurAndAccessibility() }

        widgetPickerOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.WIDGET_PICKER)
        widgetPickerOverlay.onClosed = { syncBlurAndAccessibility() }

        smartspaceNotifOverlay.onBlurProgress = makeBlurCallback(OverlaySlot.SMARTSPACE_NOTIF)
        smartspaceNotifOverlay.onDismissed = { syncBlurAndAccessibility() }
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
        val presence = snapshotPresence()
        val anyBlurring = OverlayBlurPolicy.anyBlurringOpen(presence)
        setWorkspaceAccessibilityHidden(anyBlurring)
        blurEngine.setProgress(OverlayBlurPolicy.resolveSettledBlurProgress(presence))
        onGestureExclusionChanged()
    }

    /**
     * Re-syncs blur & accessibility on Activity onResume() in case an overlay (e.g. App Drawer
     * when opening Settings) stayed open across a pause/resume cycle.
     */
    fun onResumeSync() {
        val presence = snapshotPresence()
        val anyBlurring = OverlayBlurPolicy.anyBlurringOpen(presence)
        setWorkspaceAccessibilityHidden(anyBlurring)
        blurEngine.resync(OverlayBlurPolicy.resolveSettledBlurProgress(presence))
    }

    /**
     * Immediately finalizes any in-flight close animations and dismisses transient overlays on
     * Activity onStop() so returning Home never replays stale animations or trapped focus.
     */
    fun onStopCleanup(onClearTapToMove: () -> Unit) {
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
        if (closed) onGestureExclusionChanged()
        return closed
    }

    fun closeAllOverlays(onClearTapToMove: () -> Unit): Boolean {
        var closed = closeOverlaysAboveDrawer(onClearTapToMove)
        if (drawerSheet.isOpen) {
            drawerSheet.close()
            closed = true
        }
        if (closed) onGestureExclusionChanged()
        return closed
    }

    private fun makeBlurCallback(source: OverlaySlot): (Float) -> Unit = { progress ->
        val presence = snapshotPresence()
        val resolved = OverlayBlurPolicy.resolveBlurProgress(progress, presence, source)
        setWorkspaceAccessibilityHidden(resolved > 0f)
        blurEngine.setProgress(resolved)
        onGestureExclusionChanged()
    }

    private fun setWorkspaceAccessibilityHidden(hidden: Boolean) {
        val importance = if (hidden) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        workspaceViews.forEach { it.importantForAccessibility = importance }
    }
}
