package com.orbit.launcher.core

import com.orbit.launcher.edge.EdgeSide
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Domain-scoped read-only views over flat [OrbitPrefs] so consumers can observe only
 * the slice they depend on while preserving 100% `.orbit.json` v1 JSON compatibility.
 */
data class AppearancePrefs(
    val themedIcons: Boolean,
    val autoMonochrome: Boolean,
    val iconShape: IconShape,
    val showHomeLabels: Boolean,
    val accentPaletteMode: AccentPaletteMode,
    val wallpaperLabelContrast: WallpaperLabelContrast,
    val blurStyle: BlurStyle,
    val blurEnabled: Boolean,
    val hapticsEnabled: Boolean,
    val hapticIntensity: HapticIntensity,
    val wallpaperParallaxEnabled: Boolean
)

data class LayoutPrefs(
    val gridColumns: Int,
    val gridRows: Int,
    val showFeedPage: Boolean,
    val showSecondaryPage: Boolean,
    val showDockSearchPill: Boolean,
    val showRecentDockApp: Boolean,
    val smartAudioDockEnabled: Boolean,
    val quickPopupShortcutsCollapsed: Boolean
)

data class SmartspacePrefs(
    val showCalendar: Boolean,
    val showMedia: Boolean,
    val showNotifications: Boolean,
    val showBluetooth: Boolean,
    val showAlarm: Boolean,
    val showBattery: Boolean,
    val position: SmartspacePosition,
    val parkedCarEnabled: Boolean,
    val parkedCarDeviceName: String,
    val departureCardEnabled: Boolean,
    val instantPlaceCardsEnabled: Boolean,
    val pickupRadarEnabled: Boolean,
    val screenshotRadarEnabled: Boolean,
    val ghostActionsEnabled: Boolean,
    val smartCheckInEnabled: Boolean,
    val clipboardIntentChipEnabled: Boolean
)

data class GesturePrefs(
    val swipeDownAction: SwipeDownAction,
    val doubleTapLock: Boolean,
    val swipeUp: HomeGestureAction?,
    val swipeDown: HomeGestureAction?,
    val doubleTap: HomeGestureAction?,
    val twoFingerDown: HomeGestureAction?,
    val twoFingerUp: HomeGestureAction?,
    val pinchIn: HomeGestureAction?,
    val appTargets: Map<String, String>
)

data class FocusPrefs(
    val focusMode: FocusMode,
    val hiddenApps: Set<String>,
    val mindfulPackages: Set<String>,
    val mindfulAutoReturnHome: Boolean,
    val digestOnlyPackages: Set<String>,
    val catchUpCapsuleEnabled: Boolean,
    val catchUpVipPackages: Set<String>,
    val contextAudioModeEnabled: Boolean,
    val contextMeetingModeEnabled: Boolean,
    val contextWindDownEnabled: Boolean,
    val windDownStartHour: Int,
    val windDownEndHour: Int,
    val compulsiveCheckGuardEnabled: Boolean,
    val compulsiveCheckThreshold: Int,
    val autoMindfulDailyLimitMinutes: Int
)

data class EdgePrefs(
    val enabled: Boolean,
    val side: EdgeSide,
    val verticalPercent: Int,
    val heightDp: Int,
    val opacityPercent: Int,
    val hideInLandscape: Boolean,
    val pinnedApps: List<String>,
    val cmdTabEnabled: Boolean,
    val splitNudgeEnabled: Boolean
)

data class SearchPrefs(
    val dockSearchAction: DockSearchAction,
    val dockSearchProvider: DockSearchProvider,
    val preferredWeatherPackage: String,
    val preferredAssistantPackage: String,
    val appAliases: Map<String, String>,
    val onlineFeaturesEnabled: Boolean,
    val onlineWeatherEnabled: Boolean,
    val onlineAnswersEnabled: Boolean,
    val passiveLocationEnabled: Boolean,
    val manualWeatherCity: String,
    val manualWeatherLat: Double?,
    val manualWeatherLon: Double?,
    val weatherUseFahrenheit: Boolean
)

val OrbitPrefs.appearanceView: AppearancePrefs
    get() = AppearancePrefs(
        themedIcons = themedIcons,
        autoMonochrome = autoMonochrome,
        iconShape = iconShape,
        showHomeLabels = showHomeLabels,
        accentPaletteMode = accentPaletteMode,
        wallpaperLabelContrast = wallpaperLabelContrast,
        blurStyle = blurStyle,
        blurEnabled = blurEnabled,
        hapticsEnabled = hapticsEnabled,
        hapticIntensity = hapticIntensity,
        wallpaperParallaxEnabled = wallpaperParallaxEnabled
    )

val OrbitPrefs.layoutView: LayoutPrefs
    get() = LayoutPrefs(
        gridColumns = gridColumns,
        gridRows = gridRows,
        showFeedPage = showFeedPage,
        showSecondaryPage = showSecondaryPage,
        showDockSearchPill = showDockSearchPill,
        showRecentDockApp = showRecentDockApp,
        smartAudioDockEnabled = smartAudioDockEnabled,
        quickPopupShortcutsCollapsed = quickPopupShortcutsCollapsed
    )

val OrbitPrefs.smartspaceView: SmartspacePrefs
    get() = SmartspacePrefs(
        showCalendar = smartspaceShowCalendar,
        showMedia = smartspaceShowMedia,
        showNotifications = smartspaceShowNotifications,
        showBluetooth = smartspaceShowBluetooth,
        showAlarm = smartspaceShowAlarm,
        showBattery = smartspaceShowBattery,
        position = smartspacePosition,
        parkedCarEnabled = parkedCarEnabled,
        parkedCarDeviceName = parkedCarDeviceName,
        departureCardEnabled = departureCardEnabled,
        instantPlaceCardsEnabled = instantPlaceCardsEnabled,
        pickupRadarEnabled = pickupRadarEnabled,
        screenshotRadarEnabled = screenshotRadarEnabled,
        ghostActionsEnabled = ghostActionsEnabled,
        smartCheckInEnabled = smartCheckInEnabled,
        clipboardIntentChipEnabled = clipboardIntentChipEnabled
    )

val OrbitPrefs.gestureView: GesturePrefs
    get() = GesturePrefs(
        swipeDownAction = swipeDownAction,
        doubleTapLock = doubleTapLock,
        swipeUp = gestureSwipeUp,
        swipeDown = gestureSwipeDown,
        doubleTap = gestureDoubleTap,
        twoFingerDown = gestureTwoFingerDown,
        twoFingerUp = gestureTwoFingerUp,
        pinchIn = gesturePinchIn,
        appTargets = gestureAppTargets
    )

val OrbitPrefs.focusView: FocusPrefs
    get() = FocusPrefs(
        focusMode = focusMode,
        hiddenApps = hiddenApps,
        mindfulPackages = mindfulPackages,
        mindfulAutoReturnHome = mindfulAutoReturnHome,
        digestOnlyPackages = digestOnlyPackages,
        catchUpCapsuleEnabled = catchUpCapsuleEnabled,
        catchUpVipPackages = catchUpVipPackages,
        contextAudioModeEnabled = contextAudioModeEnabled,
        contextMeetingModeEnabled = contextMeetingModeEnabled,
        contextWindDownEnabled = contextWindDownEnabled,
        windDownStartHour = windDownStartHour,
        windDownEndHour = windDownEndHour,
        compulsiveCheckGuardEnabled = compulsiveCheckGuardEnabled,
        compulsiveCheckThreshold = compulsiveCheckThreshold,
        autoMindfulDailyLimitMinutes = autoMindfulDailyLimitMinutes
    )

val OrbitPrefs.edgeView: EdgePrefs
    get() = EdgePrefs(
        enabled = edgeFlickEnabled,
        side = edgeFlickSide,
        verticalPercent = edgeFlickVerticalPercent,
        heightDp = edgeFlickHeightDp,
        opacityPercent = edgeFlickOpacityPercent,
        hideInLandscape = edgeFlickHideInLandscape,
        pinnedApps = edgeFlickPinnedApps,
        cmdTabEnabled = edgeFlickCmdTabEnabled,
        splitNudgeEnabled = edgeFlickSplitNudgeEnabled
    )

val OrbitPrefs.searchView: SearchPrefs
    get() = SearchPrefs(
        dockSearchAction = dockSearchAction,
        dockSearchProvider = dockSearchProvider,
        preferredWeatherPackage = preferredWeatherPackage,
        preferredAssistantPackage = preferredAssistantPackage,
        appAliases = appAliases,
        onlineFeaturesEnabled = onlineFeaturesEnabled,
        onlineWeatherEnabled = onlineWeatherEnabled,
        onlineAnswersEnabled = onlineAnswersEnabled,
        passiveLocationEnabled = passiveLocationEnabled,
        manualWeatherCity = manualWeatherCity,
        manualWeatherLat = manualWeatherLat,
        manualWeatherLon = manualWeatherLon,
        weatherUseFahrenheit = weatherUseFahrenheit
    )

data class HomePrefsRenderSlice(
    val appearance: AppearancePrefs,
    val layout: LayoutPrefs,
    val focus: FocusPrefs,
    val dockSearchAction: DockSearchAction,
    val dockSearchProvider: DockSearchProvider,
    val usageAccessEnabled: Boolean,
    val smartspacePosition: SmartspacePosition
)

val OrbitPrefs.homeRenderSlice: HomePrefsRenderSlice
    get() = HomePrefsRenderSlice(
        appearance = appearanceView,
        layout = layoutView,
        focus = focusView,
        dockSearchAction = dockSearchAction,
        dockSearchProvider = dockSearchProvider,
        usageAccessEnabled = usageAccessEnabled,
        smartspacePosition = smartspacePosition
    )

/** Maps a [StateFlow] into a distinct [Flow] slice so collectors skip unrelated updates. */
inline fun <T, R> StateFlow<T>.mapDistinct(crossinline transform: (T) -> R): Flow<R> =
    map { transform(it) }.distinctUntilChanged()
