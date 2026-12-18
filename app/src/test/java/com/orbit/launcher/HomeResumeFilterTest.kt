package com.orbit.launcher

import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.core.AppRoutineHistogram
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeResumeFilterTest {

    private fun samplePalette(primary: Int = 0xFF1A73E8.toInt()): OrbitPalette = OrbitPalette(
        primary = primary,
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryContainer = 0xFFD2E3FC.toInt(),
        onPrimaryContainer = 0xFF041E49.toInt(),
        surface = 0xFF121212.toInt(),
        surfaceContainerHigh = 0xFF1E1E1E.toInt(),
        surfaceContainerHighest = 0xFF2A2A2A.toInt(),
        onSurface = 0xFFFFFFFF.toInt(),
        onSurfaceVariant = 0xFFBBBBBB.toInt(),
        outlineVariant = 0xFF444444.toInt(),
        isDarkWallpaperText = false,
        isNightMode = true
    )

    private fun sampleKey(
        prefs: OrbitPrefs = OrbitPrefs(),
        layout: OrbitLayout = OrbitLayout(),
        catalog: CatalogSnapshot = CatalogSnapshot(apps = emptyList(), hasWorkProfile = false),
        badges: Map<String, Int> = emptyMap(),
        counts: Map<String, Int> = emptyMap(),
        recentLaunches: List<String> = emptyList(),
        routineStats: Map<String, AppRoutineHistogram> = emptyMap(),
        palette: OrbitPalette = samplePalette()
    ): HomeRenderKey = HomeRenderKey(
        prefs = prefs,
        layout = layout,
        catalog = catalog,
        badges = badges,
        counts = counts,
        recentLaunches = recentLaunches,
        routineStats = routineStats,
        palette = palette
    )

    @Test
    fun identicalPayloadAndPalette_skipsRedundantRenderOnResume() {
        val filter = HomeResumeFilter()
        val key = sampleKey()

        assertEquals(HomeRenderAction.FULL, filter.classifyRender(key, hasHomePages = true))
        filter.recordRendered(key)

        assertEquals(HomeRenderAction.SKIP, filter.classifyRender(key.copy(), hasHomePages = true))
        assertEquals(HomeRenderAction.FULL, filter.classifyRender(key.copy(), hasHomePages = false))
    }

    @Test
    fun usageOnlyChange_classifiesAsDockAndDrawerOnly() {
        val filter = HomeResumeFilter()
        val initial = sampleKey()
        filter.recordRendered(initial)

        val afterAppLaunch = initial.copy(
            counts = mapOf("com.google.android.youtube" to 5),
            recentLaunches = listOf("com.google.android.youtube")
        )
        assertEquals(
            HomeRenderAction.DOCK_AND_DRAWER_ONLY,
            filter.classifyRender(afterAppLaunch, hasHomePages = true)
        )
    }

    @Test
    fun badgeOrPaletteChange_requiresFullRender() {
        val filter = HomeResumeFilter()
        val initial = sampleKey()
        filter.recordRendered(initial)

        assertEquals(
            HomeRenderAction.FULL,
            filter.classifyRender(initial.copy(badges = mapOf("com.slack" to 2)), hasHomePages = true)
        )
        assertEquals(
            HomeRenderAction.FULL,
            filter.classifyRender(
                initial.copy(palette = samplePalette(primary = 0xFF00AA55.toInt())),
                hasHomePages = true
            )
        )
    }

    @Test
    fun dockAudioMediaGuard_deduplicatesUnchangedEmissions() {
        val filter = HomeResumeFilter()

        assertTrue(filter.shouldRefreshDockForAudioOrMedia(false, null))
        filter.recordDockRendered(bluetoothAudioConnected = false, activeMediaPackage = null)

        assertFalse(filter.shouldRefreshDockForAudioOrMedia(false, null))
        assertTrue(filter.shouldRefreshDockForAudioOrMedia(false, "com.google.android.youtube"))
        assertTrue(filter.shouldRefreshDockForAudioOrMedia(true, null))

        filter.recordDockRendered(bluetoothAudioConnected = true, activeMediaPackage = "com.google.android.youtube")
        assertFalse(filter.shouldRefreshDockForAudioOrMedia(true, "com.google.android.youtube"))

        filter.invalidate()
        assertTrue(filter.shouldRefreshDockForAudioOrMedia(true, "com.google.android.youtube"))
    }
}
