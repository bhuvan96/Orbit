package com.orbit.launcher.core

/**
 * Pure gesture resolution and migration helpers bridging legacy [SwipeDownAction] / [OrbitPrefs.doubleTapLock]
 * preferences into the unified 6-gesture [HomeGestureAction] model.
 */
object HomeGestureResolver {

    val accessibilityActions: Set<HomeGestureAction> = setOf(
        HomeGestureAction.QUICK_SETTINGS,
        HomeGestureAction.LOCK_SCREEN,
        HomeGestureAction.RECENT_APPS,
        HomeGestureAction.TAKE_SCREENSHOT
    )

    fun defaultAction(slot: HomeGestureSlot): HomeGestureAction = when (slot) {
        HomeGestureSlot.SWIPE_UP -> HomeGestureAction.APP_DRAWER
        HomeGestureSlot.SWIPE_DOWN -> HomeGestureAction.COMMAND_PALETTE
        HomeGestureSlot.DOUBLE_TAP -> if (OrbitCapabilities.canUseAccessibility) {
            HomeGestureAction.LOCK_SCREEN
        } else {
            HomeGestureAction.NONE
        }
        HomeGestureSlot.TWO_FINGER_DOWN -> if (OrbitCapabilities.canUseAccessibility) {
            HomeGestureAction.QUICK_SETTINGS
        } else {
            HomeGestureAction.AUDIO_OUTPUT
        }
        HomeGestureSlot.TWO_FINGER_UP -> HomeGestureAction.CYCLE_FOCUS_MODE
        HomeGestureSlot.PINCH_IN -> HomeGestureAction.EDIT_MODE
    }

    fun resolve(prefs: OrbitPrefs, slot: HomeGestureSlot): HomeGestureAction {
        val raw = when (slot) {
            HomeGestureSlot.SWIPE_UP -> prefs.gestureSwipeUp ?: HomeGestureAction.APP_DRAWER
            HomeGestureSlot.SWIPE_DOWN -> prefs.gestureSwipeDown ?: when (prefs.swipeDownAction) {
                SwipeDownAction.COMMAND_PALETTE -> HomeGestureAction.COMMAND_PALETTE
                SwipeDownAction.NOTIFICATION_SHADE -> HomeGestureAction.NOTIFICATION_SHADE
            }
            HomeGestureSlot.DOUBLE_TAP -> prefs.gestureDoubleTap ?: if (prefs.doubleTapLock) {
                HomeGestureAction.LOCK_SCREEN
            } else {
                HomeGestureAction.NONE
            }
            HomeGestureSlot.TWO_FINGER_DOWN -> prefs.gestureTwoFingerDown ?: HomeGestureAction.QUICK_SETTINGS
            HomeGestureSlot.TWO_FINGER_UP -> prefs.gestureTwoFingerUp ?: HomeGestureAction.CYCLE_FOCUS_MODE
            HomeGestureSlot.PINCH_IN -> prefs.gesturePinchIn ?: HomeGestureAction.EDIT_MODE
        }
        return if (!OrbitCapabilities.canUseAccessibility && raw in accessibilityActions) {
            defaultAction(slot)
        } else {
            raw
        }
    }

    fun appTargetKey(prefs: OrbitPrefs, slot: HomeGestureSlot): AppKey? =
        prefs.gestureAppTargets[slot.prefKey]?.let { AppKey.parse(it) }

    fun withGesture(
        prefs: OrbitPrefs,
        slot: HomeGestureSlot,
        action: HomeGestureAction,
        appTarget: AppKey? = null
    ): OrbitPrefs {
        val nextTargets = if (action == HomeGestureAction.OPEN_APP && appTarget != null) {
            prefs.gestureAppTargets + (slot.prefKey to appTarget.storageKey)
        } else {
            prefs.gestureAppTargets - slot.prefKey
        }
        return when (slot) {
            HomeGestureSlot.SWIPE_UP -> prefs.copy(
                gestureSwipeUp = action,
                gestureAppTargets = nextTargets
            )
            HomeGestureSlot.SWIPE_DOWN -> prefs.copy(
                gestureSwipeDown = action,
                swipeDownAction = when (action) {
                    HomeGestureAction.NOTIFICATION_SHADE -> SwipeDownAction.NOTIFICATION_SHADE
                    else -> SwipeDownAction.COMMAND_PALETTE
                },
                gestureAppTargets = nextTargets
            )
            HomeGestureSlot.DOUBLE_TAP -> prefs.copy(
                gestureDoubleTap = action,
                doubleTapLock = (action == HomeGestureAction.LOCK_SCREEN),
                gestureAppTargets = nextTargets
            )
            HomeGestureSlot.TWO_FINGER_DOWN -> prefs.copy(
                gestureTwoFingerDown = action,
                gestureAppTargets = nextTargets
            )
            HomeGestureSlot.TWO_FINGER_UP -> prefs.copy(
                gestureTwoFingerUp = action,
                gestureAppTargets = nextTargets
            )
            HomeGestureSlot.PINCH_IN -> prefs.copy(
                gesturePinchIn = action,
                gestureAppTargets = nextTargets
            )
        }
    }

    fun resetToDefaults(prefs: OrbitPrefs): OrbitPrefs = prefs.copy(
        swipeDownAction = SwipeDownAction.COMMAND_PALETTE,
        doubleTapLock = OrbitCapabilities.canUseAccessibility,
        gestureSwipeUp = null,
        gestureSwipeDown = null,
        gestureDoubleTap = null,
        gestureTwoFingerDown = null,
        gestureTwoFingerUp = null,
        gesturePinchIn = null,
        gestureAppTargets = emptyMap()
    )

    fun nextFocusMode(current: FocusMode): FocusMode = when (current) {
        FocusMode.ALL -> FocusMode.WORK
        FocusMode.WORK -> FocusMode.PERSONAL
        FocusMode.PERSONAL -> FocusMode.EVENING
        FocusMode.EVENING -> FocusMode.ALL
    }

    fun actionSummary(
        prefs: OrbitPrefs,
        slot: HomeGestureSlot,
        appLabelLookup: (AppKey) -> String?
    ): String {
        val action = resolve(prefs, slot)
        if (action == HomeGestureAction.OPEN_APP) {
            val target = appTargetKey(prefs, slot)?.let(appLabelLookup)
            return if (!target.isNullOrBlank()) "Open $target" else "Launch App"
        }
        return action.displayName
    }
}
