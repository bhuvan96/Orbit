package com.orbit.launcher.core

import com.orbit.launcher.BuildConfig

/**
 * Single source of truth for distribution capabilities (`full` vs. `play` edition).
 *
 * Play Edition strips Accessibility Service, broad Screenshot media storage permissions,
 * and Keep-Active special-use Foreground Service from the merged manifest while keeping
 * Edge Flick overlays, foreground Fine Location (Place Cards), Direct Dial, Usage Access,
 * and Notification Listener.
 */
object OrbitCapabilities {

    @Volatile
    private var testSideloadOverride: Boolean? = null

    /** True when sideload-only Power Tools (Accessibility, Screenshot Watcher/Radar, Keep-Active) are enabled. */
    val isSideloadEdition: Boolean
        get() = testSideloadOverride ?: BuildConfig.ENABLE_SIDELOAD_FEATURES

    /** True when built cleanly for Google Play distribution (`-PorbitEdition=play`). */
    val isPlayEdition: Boolean
        get() = !isSideloadEdition

    /** Active edition identifier (`"full"` or `"play"`). */
    val edition: String
        get() = if (isPlayEdition) "play" else "full"

    /** OrbitAccessibilityService (Lock Screen, Split-Screen Nudge, Global Screenshot, Save Place capture). */
    val canUseAccessibility: Boolean
        get() = isSideloadEdition

    /** Background screenshot MediaStore observation & silent delete (`READ_MEDIA_IMAGES` / `MANAGE_MEDIA`). */
    val canUseScreenshotStorage: Boolean
        get() = isSideloadEdition

    /** Pocket-Safe Keep-Active foreground service (`FOREGROUND_SERVICE_SPECIAL_USE`). */
    val canUseKeepActive: Boolean
        get() = isSideloadEdition

    /** System-wide Edge Flick drawer, Floating Pins & Multi-Paste Queue (`SYSTEM_ALERT_WINDOW`). */
    val canUseEdgeFlick: Boolean
        get() = true

    /** Foreground-only precise location for Place Cards & Parked Car (zero background location). */
    val canUseFineLocation: Boolean
        get() = true

    /** Opt-in direct dialing (`CALL_PHONE` with `ACTION_DIAL` fallback). */
    val canUseDirectCall: Boolean
        get() = true

    internal fun overrideForTests(sideloadEnabled: Boolean?) {
        testSideloadOverride = sideloadEnabled
    }

    internal fun resetForTests() {
        testSideloadOverride = null
    }
}
