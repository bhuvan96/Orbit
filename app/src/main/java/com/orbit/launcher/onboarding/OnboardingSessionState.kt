package com.orbit.launcher.onboarding

import android.os.SystemClock
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.settings.StarterPresetId

/**
 * Process-scoped session state keeping onboarding progress intact across Default Home
 * role transitions, configuration changes, and system Home bounces.
 */
internal object OnboardingSessionState {

    const val DEFAULT_HOME_RETURN_WINDOW_MS = 120_000L
    const val POST_GRANT_HOME_BOUNCE_WINDOW_MS = 2_500L

    var inProgress: Boolean = false
    var stepIndex: Int = 0
    var selectedPreset: StarterPresetId = StarterPresetId.CLEAN_ORBIT
    var selectedProvider: DockSearchProvider = DockSearchProvider.ORBIT_PALETTE
    var selectedAction: DockSearchAction = DockSearchAction.LENS
    var useRestoredBackup: Boolean = false
    var restoredBackupSummary: String? = null
    var launchedFromSettings: Boolean = false
    var hasAutoLaunchedThisProcess: Boolean = false

    private var awaitingDefaultHomeReturn: Boolean = false
    private var defaultHomeWindowExpiresAtMs: Long = 0L

    fun beginFresh(
        defaultProvider: DockSearchProvider,
        defaultAction: DockSearchAction,
        fromSettings: Boolean
    ) {
        inProgress = true
        stepIndex = 0
        selectedPreset = StarterPresetId.CLEAN_ORBIT
        selectedProvider = defaultProvider
        selectedAction = defaultAction
        useRestoredBackup = false
        restoredBackupSummary = null
        launchedFromSettings = fromSettings
        awaitingDefaultHomeReturn = false
        defaultHomeWindowExpiresAtMs = 0L
    }

    fun markAwaitingDefaultHomeReturn(nowMs: Long = SystemClock.elapsedRealtime()) {
        inProgress = true
        awaitingDefaultHomeReturn = true
        defaultHomeWindowExpiresAtMs = nowMs + DEFAULT_HOME_RETURN_WINDOW_MS
    }

    fun narrowDefaultHomeReturnWindow(
        windowMs: Long = POST_GRANT_HOME_BOUNCE_WINDOW_MS,
        nowMs: Long = SystemClock.elapsedRealtime()
    ) {
        if (!awaitingDefaultHomeReturn) return
        val capped = nowMs + windowMs.coerceAtLeast(0L)
        defaultHomeWindowExpiresAtMs = minOf(defaultHomeWindowExpiresAtMs, capped)
    }

    fun clearAwaitingDefaultHomeReturn() {
        awaitingDefaultHomeReturn = false
        defaultHomeWindowExpiresAtMs = 0L
    }

    fun consumeDefaultHomeReturnPending(nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (!inProgress || !awaitingDefaultHomeReturn) return false
        val withinWindow = nowMs <= defaultHomeWindowExpiresAtMs
        awaitingDefaultHomeReturn = false
        defaultHomeWindowExpiresAtMs = 0L
        return withinWindow
    }

    fun reset() {
        inProgress = false
        stepIndex = 0
        selectedPreset = StarterPresetId.CLEAN_ORBIT
        selectedProvider = DockSearchProvider.ORBIT_PALETTE
        selectedAction = DockSearchAction.LENS
        useRestoredBackup = false
        restoredBackupSummary = null
        launchedFromSettings = false
        awaitingDefaultHomeReturn = false
        defaultHomeWindowExpiresAtMs = 0L
    }

    fun resetAllForTests() {
        reset()
        hasAutoLaunchedThisProcess = false
    }
}
