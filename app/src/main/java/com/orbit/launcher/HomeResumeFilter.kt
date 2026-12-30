package com.orbit.launcher

import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.core.AppRoutineHistogram
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.homeRenderSlice

/**
 * Classifies how much home-screen UI work a [RenderPayloadSnapshot] requires when
 * `repeatOnLifecycle(STARTED)` restarts on return-to-Home or emits an incremental update.
 *
 * - [SKIP]: Nothing changed since the last applied frame (common on return from another app).
 * - [DOCK_AND_DRAWER_ONLY]: Only usage history (`counts` / `recentLaunches` / `routineStats`)
 *   changed; Home page grids and pager structure are untouched.
 * - [FULL]: Layout, preferences, app catalog, notification badges, or palette changed.
 */
internal enum class HomeRenderAction {
    SKIP,
    DOCK_AND_DRAWER_ONLY,
    FULL
}

internal data class HomeRenderKey(
    val prefs: OrbitPrefs,
    val layout: OrbitLayout,
    val catalog: CatalogSnapshot,
    val badges: Map<String, Int>,
    val counts: Map<String, Int>,
    val recentLaunches: List<String>,
    val routineStats: Map<String, AppRoutineHistogram>,
    val palette: OrbitPalette
)

/**
 * Pure stateful filter that avoids redundant home/dock/palette re-renders across `onStart()`
 * restarts (e.g. returning from YouTube/Webex PiP) without caching any extra bitmaps or
 * holding any background resources.
 */
internal class HomeResumeFilter {

    private var lastAppliedKey: HomeRenderKey? = null
    private var lastDockAudioInitialized: Boolean = false
    private var lastDockBluetoothConnected: Boolean = false
    private var lastDockActiveMediaPackage: String? = null

    fun classifyRender(next: HomeRenderKey, hasHomePages: Boolean): HomeRenderAction {
        val prev = lastAppliedKey
        if (!hasHomePages || prev == null) return HomeRenderAction.FULL
        if (prev == next) return HomeRenderAction.SKIP
        val workspaceUnchanged = prev.prefs.homeRenderSlice == next.prefs.homeRenderSlice &&
            prev.layout == next.layout &&
            prev.catalog == next.catalog &&
            prev.badges == next.badges &&
            prev.palette == next.palette
        if (!workspaceUnchanged) return HomeRenderAction.FULL
        val dockAndDrawerUnchanged = prev.counts == next.counts &&
            prev.recentLaunches == next.recentLaunches &&
            prev.routineStats == next.routineStats &&
            prev.prefs.appAliases == next.prefs.appAliases
        return if (dockAndDrawerUnchanged) {
            HomeRenderAction.SKIP
        } else {
            HomeRenderAction.DOCK_AND_DRAWER_ONLY
        }
    }

    fun recordRendered(key: HomeRenderKey) {
        lastAppliedKey = key
    }

    fun shouldRefreshDockForAudioOrMedia(
        bluetoothAudioConnected: Boolean,
        activeMediaPackage: String?
    ): Boolean {
        if (!lastDockAudioInitialized) return true
        return lastDockBluetoothConnected != bluetoothAudioConnected ||
            lastDockActiveMediaPackage != activeMediaPackage
    }

    fun recordDockRendered(
        bluetoothAudioConnected: Boolean,
        activeMediaPackage: String?
    ) {
        lastDockAudioInitialized = true
        lastDockBluetoothConnected = bluetoothAudioConnected
        lastDockActiveMediaPackage = activeMediaPackage
    }

    fun invalidate() {
        lastAppliedKey = null
        lastDockAudioInitialized = false
        lastDockBluetoothConnected = false
        lastDockActiveMediaPackage = null
    }
}
