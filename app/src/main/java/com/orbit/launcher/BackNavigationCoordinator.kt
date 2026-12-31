package com.orbit.launcher

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.viewpager2.widget.ViewPager2
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.search.CommandPaletteOverlay
import com.orbit.launcher.smartspace.SmartspaceNotificationExpansionOverlay
import com.orbit.launcher.widgets.PopupWidgetOverlay
import com.orbit.launcher.widgets.WidgetPickerOverlay
import com.orbit.launcher.workspace.AnchoredQuickPopup
import com.orbit.launcher.workspace.AppDrawerSheet
import com.orbit.launcher.workspace.FolderOverlay
import com.orbit.launcher.workspace.HomeCockpitView
import com.orbit.launcher.workspace.MindfulPauseOverlay
import com.orbit.launcher.workspace.PageManagerOverlay
import com.orbit.launcher.workspace.TapToMoveOverlay
import kotlin.math.roundToInt

internal enum class PredictiveBackTarget {
    NONE,
    ANCHORED_POPUP,
    TAP_TO_MOVE,
    SMARTSPACE_NOTIF,
    WIDGET_PICKER,
    PAGE_MANAGER,
    MINDFUL,
    PALETTE,
    POPUP_WIDGET,
    FOLDER,
    DRAWER_SEARCH,
    DRAWER,
    PAGER_RETURN
}

internal data class BackNavigationState(
    val mindfulOpen: Boolean,
    val paletteOpen: Boolean,
    val popupWidgetOpen: Boolean,
    val folderOpen: Boolean,
    val drawerOpen: Boolean,
    val feedPageEnabled: Boolean,
    val currentPagerItem: Int,
    val primaryPageIndex: Int = 0,
    val widgetPickerOpen: Boolean = false,
    val pageManagerOpen: Boolean = false,
    val drawerSearchActive: Boolean = false,
    val editModeActive: Boolean = false,
    val smartspaceNotifOpen: Boolean = false,
    val anchoredPopupOpen: Boolean = false,
    val tapToMoveActive: Boolean = false
)

/**
 * Pure JVM-testable priority resolver for predictive back navigation targets.
 */
internal object BackTargetResolver {
    fun resolve(state: BackNavigationState): PredictiveBackTarget = when {
        state.anchoredPopupOpen -> PredictiveBackTarget.ANCHORED_POPUP
        state.tapToMoveActive -> PredictiveBackTarget.TAP_TO_MOVE
        state.smartspaceNotifOpen -> PredictiveBackTarget.SMARTSPACE_NOTIF
        state.widgetPickerOpen -> PredictiveBackTarget.WIDGET_PICKER
        state.pageManagerOpen -> PredictiveBackTarget.PAGE_MANAGER
        state.mindfulOpen -> PredictiveBackTarget.MINDFUL
        state.paletteOpen -> PredictiveBackTarget.PALETTE
        state.popupWidgetOpen -> PredictiveBackTarget.POPUP_WIDGET
        state.folderOpen -> PredictiveBackTarget.FOLDER
        state.drawerOpen && state.drawerSearchActive -> PredictiveBackTarget.DRAWER_SEARCH
        state.drawerOpen -> PredictiveBackTarget.DRAWER
        state.editModeActive -> PredictiveBackTarget.NONE
        else -> {
            val homeIndex = (if (state.feedPageEnabled) 1 else 0) + state.primaryPageIndex.coerceAtLeast(0)
            if (state.currentPagerItem != homeIndex) PredictiveBackTarget.PAGER_RETURN else PredictiveBackTarget.NONE
        }
    }
}

/**
 * Coordinates Android 14+ predictive back gesture callbacks and dismiss precedence across
 * overlays, widget placement mode, edit mode, and secondary pager screens.
 */
internal class BackNavigationCoordinator(
    private val pager: ViewPager2,
    private val mindfulPauseOverlay: MindfulPauseOverlay,
    private val paletteOverlay: CommandPaletteOverlay,
    private val popupWidgetOverlay: PopupWidgetOverlay,
    private val folderOverlay: FolderOverlay,
    private val drawerSheet: AppDrawerSheet,
    private val widgetPickerOverlay: WidgetPickerOverlay? = null,
    private val pageManagerOverlay: PageManagerOverlay? = null,
    private val smartspaceNotifOverlay: SmartspaceNotificationExpansionOverlay? = null,
    private val anchoredQuickPopup: AnchoredQuickPopup? = null,
    private val tapToMoveOverlay: TapToMoveOverlay? = null,
    private val feedPageEnabledProvider: () -> Boolean,
    private val primaryPageIndexProvider: () -> Int = { 0 },
    private val isFeedEditModeProvider: () -> Boolean = { false },
    private val homePagesProvider: () -> Collection<HomeCockpitView>,
    private val closeTopMostOverlayAboveDrawer: () -> Boolean = { false },
    private val closeAllOverlays: () -> Boolean,
    private val exitAllEditModes: () -> Boolean
) {

    private fun homePagerIndex(): Int =
        (if (feedPageEnabledProvider()) 1 else 0) + primaryPageIndexProvider().coerceAtLeast(0)

    fun createCallback(): OnBackPressedCallback = object : OnBackPressedCallback(true) {
        private var activeTarget: PredictiveBackTarget = PredictiveBackTarget.NONE

        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            activeTarget = resolveCurrentTarget()
            when (activeTarget) {
                PredictiveBackTarget.SMARTSPACE_NOTIF -> smartspaceNotifOverlay?.onPredictiveBackStart()
                PredictiveBackTarget.WIDGET_PICKER -> widgetPickerOverlay?.onPredictiveBackStart()
                PredictiveBackTarget.PAGE_MANAGER -> pageManagerOverlay?.onPredictiveBackStart()
                PredictiveBackTarget.MINDFUL -> mindfulPauseOverlay.onPredictiveBackStart()
                PredictiveBackTarget.PALETTE -> paletteOverlay.onPredictiveBackStart()
                PredictiveBackTarget.POPUP_WIDGET -> popupWidgetOverlay.onPredictiveBackStart()
                PredictiveBackTarget.FOLDER -> folderOverlay.onPredictiveBackStart()
                PredictiveBackTarget.DRAWER -> drawerSheet.onPredictiveBackStart()
                PredictiveBackTarget.ANCHORED_POPUP,
                PredictiveBackTarget.TAP_TO_MOVE,
                PredictiveBackTarget.DRAWER_SEARCH,
                PredictiveBackTarget.NONE -> Unit
                PredictiveBackTarget.PAGER_RETURN -> {
                    PlatformCapabilities.requestHighRefreshRate(pager)
                    SpringPhysics.cancel(pager, DynamicAnimation.TRANSLATION_X)
                }
            }
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            val p = backEvent.progress.coerceIn(0f, 1f)
            val fromLeft = backEvent.swipeEdge == BackEventCompat.EDGE_LEFT
            when (activeTarget) {
                PredictiveBackTarget.SMARTSPACE_NOTIF -> smartspaceNotifOverlay?.onPredictiveBackProgress(p, fromLeft)
                PredictiveBackTarget.WIDGET_PICKER -> widgetPickerOverlay?.onPredictiveBackProgress(p, fromLeft)
                PredictiveBackTarget.PAGE_MANAGER -> pageManagerOverlay?.onPredictiveBackProgress(p, fromLeft)
                PredictiveBackTarget.MINDFUL -> mindfulPauseOverlay.onPredictiveBackProgress(p, fromLeft)
                PredictiveBackTarget.PALETTE -> paletteOverlay.onPredictiveBackProgress(p, fromLeft)
                PredictiveBackTarget.POPUP_WIDGET -> popupWidgetOverlay.onPredictiveBackProgress(p, fromLeft)
                PredictiveBackTarget.FOLDER -> folderOverlay.onPredictiveBackProgress(p, fromLeft)
                PredictiveBackTarget.DRAWER -> drawerSheet.onPredictiveBackProgress(p, fromLeft)
                PredictiveBackTarget.ANCHORED_POPUP,
                PredictiveBackTarget.TAP_TO_MOVE,
                PredictiveBackTarget.DRAWER_SEARCH,
                PredictiveBackTarget.NONE -> Unit
                PredictiveBackTarget.PAGER_RETURN -> {
                    val homeIndex = homePagerIndex()
                    val towardHome = if (pager.currentItem < homeIndex) -1f else 1f
                    val shiftPx = (28 * pager.resources.displayMetrics.density).roundToInt()
                    pager.translationX = towardHome * shiftPx * p
                }
            }
        }

        override fun handleOnBackCancelled() {
            when (activeTarget) {
                PredictiveBackTarget.SMARTSPACE_NOTIF -> smartspaceNotifOverlay?.onPredictiveBackCancel()
                PredictiveBackTarget.WIDGET_PICKER -> widgetPickerOverlay?.onPredictiveBackCancel()
                PredictiveBackTarget.PAGE_MANAGER -> pageManagerOverlay?.onPredictiveBackCancel()
                PredictiveBackTarget.MINDFUL -> mindfulPauseOverlay.onPredictiveBackCancel()
                PredictiveBackTarget.PALETTE -> paletteOverlay.onPredictiveBackCancel()
                PredictiveBackTarget.POPUP_WIDGET -> popupWidgetOverlay.onPredictiveBackCancel()
                PredictiveBackTarget.FOLDER -> folderOverlay.onPredictiveBackCancel()
                PredictiveBackTarget.DRAWER -> drawerSheet.onPredictiveBackCancel()
                PredictiveBackTarget.ANCHORED_POPUP,
                PredictiveBackTarget.TAP_TO_MOVE,
                PredictiveBackTarget.DRAWER_SEARCH,
                PredictiveBackTarget.NONE -> Unit
                PredictiveBackTarget.PAGER_RETURN -> {
                    SpringPhysics.animate(
                        pager,
                        DynamicAnimation.TRANSLATION_X,
                        0f,
                        stiffness = SpringForce.STIFFNESS_MEDIUM,
                        onEnd = { PlatformCapabilities.clearRefreshRateHint(pager) }
                    )
                }
            }
            activeTarget = PredictiveBackTarget.NONE
        }

        override fun handleOnBackPressed() {
            if (activeTarget == PredictiveBackTarget.PAGER_RETURN && pager.translationX != 0f) {
                SpringPhysics.cancel(pager, DynamicAnimation.TRANSLATION_X)
                pager.translationX = 0f
                PlatformCapabilities.clearRefreshRateHint(pager)
            }
            activeTarget = PredictiveBackTarget.NONE
            if (closeTopMostOverlayAboveDrawer()) return
            if (drawerSheet.isOpen && drawerSheet.handleBackPress()) return
            if (drawerSheet.isOpen) {
                drawerSheet.close()
                return
            }
            if (closeAllOverlays()) return
            val canceledPlacement = homePagesProvider().any { page ->
                if (page.isInWidgetPlacementMode()) {
                    page.cancelWidgetPlacement()
                    true
                } else false
            }
            if (canceledPlacement) return
            if (exitAllEditModes()) return
            val homeIndex = homePagerIndex()
            if (pager.currentItem != homeIndex) {
                pager.setCurrentItem(homeIndex, true)
            }
        }
    }

    private fun resolveCurrentTarget(): PredictiveBackTarget = BackTargetResolver.resolve(
        BackNavigationState(
            mindfulOpen = mindfulPauseOverlay.isOpen,
            paletteOpen = paletteOverlay.isOpen,
            popupWidgetOpen = popupWidgetOverlay.isOpen,
            folderOpen = folderOverlay.isOpen,
            drawerOpen = drawerSheet.isOpen,
            feedPageEnabled = feedPageEnabledProvider(),
            currentPagerItem = pager.currentItem,
            primaryPageIndex = primaryPageIndexProvider(),
            widgetPickerOpen = widgetPickerOverlay?.isOpen == true,
            pageManagerOpen = pageManagerOverlay?.isOpen == true,
            drawerSearchActive = drawerSheet.isOpen && drawerSheet.hasActiveSearch(),
            editModeActive = homePagesProvider().any { it.isEditMode() || it.isInWidgetPlacementMode() } || isFeedEditModeProvider(),
            smartspaceNotifOpen = smartspaceNotifOverlay?.isOpen == true,
            anchoredPopupOpen = anchoredQuickPopup?.isOpen == true,
            tapToMoveActive = tapToMoveOverlay?.isActive == true
        )
    )
}
