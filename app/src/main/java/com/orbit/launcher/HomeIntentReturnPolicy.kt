package com.orbit.launcher

/**
 * Navigation decision when [LauncherActivity.onNewIntent] receives [android.content.Intent.ACTION_MAIN].
 */
internal enum class HomeIntentNavigationAction {
    STAY_ON_CURRENT_PAGE,
    RETURN_TO_PRIMARY_PAGE
}

/**
 * Pure state machine distinguishing:
 * - returning to Orbit from another app launched on a secondary home page (stay on that page),
 * - dismissing an overlay or edit mode via Home (stay on the underlying page), and
 * - pressing/swiping Home while already settled on a secondary home page (return to primary page).
 *
 * Designed to work reliably across both 3-button navigation and Android 13–15 gesture navigation,
 * where Quickstep/RecentsAnimation may deliver `onStart -> onResume` before the committing Home
 * `ACTION_MAIN` intent arrives (without `FLAG_ACTIVITY_BROUGHT_TO_FRONT`).
 */
internal class HomeIntentReturnPolicy(
    private val returnFocusSettleWindowMs: Long = DEFAULT_RETURN_FOCUS_SETTLE_WINDOW_MS
) {
    private var isStarted: Boolean = false
    private var hasResumedSinceStop: Boolean = false
    private var stoppedSinceLastReturn: Boolean = false
    private var awaitingPostStopHomeIntent: Boolean = false
    private var hasGainedFocusSinceStop: Boolean = false
    private var returnFocusUptimeMs: Long = UNSET_UPTIME_MS

    fun onStart() {
        isStarted = true
    }

    fun onResume() {
        hasResumedSinceStop = true
        if (stoppedSinceLastReturn) {
            stoppedSinceLastReturn = false
            awaitingPostStopHomeIntent = true
        }
    }

    fun onWindowFocusChanged(hasFocus: Boolean, nowUptimeMs: Long) {
        if (hasFocus && !hasGainedFocusSinceStop) {
            hasGainedFocusSinceStop = true
            returnFocusUptimeMs = nowUptimeMs
        }
    }

    fun onStop() {
        isStarted = false
        hasResumedSinceStop = false
        stoppedSinceLastReturn = true
        awaitingPostStopHomeIntent = false
        hasGainedFocusSinceStop = false
        returnFocusUptimeMs = UNSET_UPTIME_MS
    }

    fun onUserWorkspaceInteraction() {
        awaitingPostStopHomeIntent = false
    }

    fun onMainIntent(
        broughtToFront: Boolean,
        dismissedOverlayOrEdit: Boolean,
        nowUptimeMs: Long
    ): HomeIntentNavigationAction {
        if (broughtToFront || !isStarted || !hasResumedSinceStop || stoppedSinceLastReturn) {
            stoppedSinceLastReturn = false
            awaitingPostStopHomeIntent = false
            return HomeIntentNavigationAction.STAY_ON_CURRENT_PAGE
        }
        if (awaitingPostStopHomeIntent) {
            awaitingPostStopHomeIntent = false
            val stillSettlingReturn = !hasGainedFocusSinceStop ||
                (returnFocusUptimeMs != UNSET_UPTIME_MS &&
                    (nowUptimeMs - returnFocusUptimeMs) <= returnFocusSettleWindowMs)
            if (stillSettlingReturn) {
                return HomeIntentNavigationAction.STAY_ON_CURRENT_PAGE
            }
        }
        if (dismissedOverlayOrEdit) {
            return HomeIntentNavigationAction.STAY_ON_CURRENT_PAGE
        }
        return HomeIntentNavigationAction.RETURN_TO_PRIMARY_PAGE
    }

    companion object {
        const val DEFAULT_RETURN_FOCUS_SETTLE_WINDOW_MS: Long = 650L
        private const val UNSET_UPTIME_MS: Long = -1L
    }
}
