package com.orbit.launcher

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.InMemoryVaultCipher
import com.orbit.launcher.core.OnlineCachePolicy
import com.orbit.launcher.core.OnlineFeaturesEngine
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.mindful.MindfulTimerManager
import com.orbit.launcher.mindful.MindfulTimerPolicy
import com.orbit.launcher.workspace.HomeCockpitView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

private class BugFixMapBackend : OrbitStorageBackend {
    val data = LinkedHashMap<String, String>()
    override suspend fun readAll(): Map<String, String> = LinkedHashMap(data)
    override suspend fun write(entries: Map<String, String>) {
        data.putAll(entries)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WeatherWidgetMindfulBugFixesTest {

    @Test
    fun selectBestCachedLocationPrefersFreshestValidAndSupports72hFallback() {
        val now = 100L * 3_600_000L
        val tooOld = (now - 80L * 3_600_000L) to (10.0 to 10.0)
        val nanFix = (now - 1_000L) to (Double.NaN to -122.3)
        val stale24h = (now - 24L * 3_600_000L) to (47.61 to -122.33)
        val fresh2h = (now - 2L * 3_600_000L) to (37.77 to -122.42)

        assertEquals(
            37.77 to -122.42,
            OnlineCachePolicy.selectBestCachedLocation(
                candidates = listOf(tooOld, nanFix, stale24h, fresh2h),
                nowMs = now,
                maxAgeMs = OnlineCachePolicy.PASSIVE_LOCATION_MAX_AGE_MS
            )
        )
        assertNull(
            OnlineCachePolicy.selectBestCachedLocation(
                candidates = listOf(tooOld, nanFix, stale24h),
                nowMs = now,
                maxAgeMs = OnlineCachePolicy.PASSIVE_LOCATION_MAX_AGE_MS
            )
        )
        assertEquals(
            47.61 to -122.33,
            OnlineCachePolicy.selectBestCachedLocation(
                candidates = listOf(tooOld, nanFix, stale24h),
                nowMs = now,
                maxAgeMs = OnlineCachePolicy.STALE_LOCATION_FALLBACK_MAX_AGE_MS
            )
        )
        assertNull(
            OnlineCachePolicy.selectBestCachedLocation(
                candidates = listOf(tooOld, nanFix),
                nowMs = now,
                maxAgeMs = OnlineCachePolicy.STALE_LOCATION_FALLBACK_MAX_AGE_MS
            )
        )
    }

    @Test
    fun onlineFeaturesEngineResolvesFromFusedProviderWithCoarsePermissionOnly() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)

        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadowLm = Shadows.shadowOf(lm)
        shadowLm.setLastKnownLocation(LocationManager.PASSIVE_PROVIDER, null)
        shadowLm.setLastKnownLocation(LocationManager.NETWORK_PROVIDER, null)
        val fused = Location(LocationManager.FUSED_PROVIDER).apply {
            latitude = 37.7749
            longitude = -122.4194
            time = System.currentTimeMillis() - 60_000L
        }
        shadowLm.setLastKnownLocation(LocationManager.FUSED_PROVIDER, fused)

        val store = OrbitStore(
            backend = BugFixMapBackend(),
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = InMemoryVaultCipher()
        )
        val engine = OnlineFeaturesEngine(app, store)
        assertTrue(engine.hasCoarseLocationPermission())

        val coords = engine.resolveCoordinates(
            OrbitPrefs(onlineFeaturesEnabled = true, onlineWeatherEnabled = true, passiveLocationEnabled = true)
        )
        assertNotNull(coords)
        assertEquals(37.77, coords!!.first, 0.001)
        assertEquals(-122.42, coords.second, 0.001)
    }

    @Test
    fun homeCockpitViewRestoresEditModeBeforePlacementChangedCallbackOnConfirmAndCancel() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val view = HomeCockpitView(app, isPrimaryPage = true)
        val widget = HomeWidgetItem(id = "w_new", widgetIds = listOf(101), col = 0, row = 0, colSpan = 2, rowSpan = 1)

        var editModeAtCallback: Boolean? = null
        view.onWidgetPlacementChanged = { placing ->
            if (!placing) {
                editModeAtCallback = view.isEditMode()
            }
        }

        // Confirm path started while already in edit mode
        view.setEditMode(true)
        assertTrue(view.isEditMode())
        view.beginWidgetPlacement(widget, isNew = true)
        assertFalse(view.isEditMode())
        val doneBtn = findTextViewByText(view, app.getString(R.string.ws_done))
        assertNotNull("Expected Done button in WidgetPlacementOverlay", doneBtn)
        doneBtn!!.performClick()
        assertTrue(view.isEditMode())
        assertEquals(true, editModeAtCallback)

        // Cancel path started while already in edit mode
        editModeAtCallback = null
        view.beginWidgetPlacement(widget, isNew = true)
        assertFalse(view.isEditMode())
        val cancelBtn = findTextViewByText(view, app.getString(R.string.action_cancel))
        assertNotNull("Expected Cancel button in WidgetPlacementOverlay", cancelBtn)
        cancelBtn!!.performClick()
        assertTrue(view.isEditMode())
        assertEquals(true, editModeAtCallback)

        // Started outside edit mode -> remains outside edit mode
        editModeAtCallback = null
        view.setEditMode(false)
        view.beginWidgetPlacement(widget, isNew = true)
        findTextViewByText(view, app.getString(R.string.ws_done))!!.performClick()
        assertFalse(view.isEditMode())
        assertEquals(false, editModeAtCallback)
    }

    @Test
    fun mindfulOneTimePassExpiresOnReturnToHomeAndSecondLaunch() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pkg = "com.instagram.android"
        val manager = MindfulTimerManager(
            context = app,
            autoReturnHomeProvider = { false },
            mindfulPackagesProvider = { setOf(pkg) }
        )

        // Home launch "Just once" -> enter app -> return Home clears pass immediately
        manager.grantOneTimePass(pkg, alreadyInForeground = false)
        assertTrue(manager.isOneTimePassActiveFor(pkg))
        manager.setHomeVisible(false)
        assertTrue(manager.isOneTimePassActiveFor(pkg))
        manager.setHomeVisible(true)
        assertFalse(manager.isOneTimePassActiveFor(pkg))

        // Second Home launch always returns false from hasActiveGraceFor and clears any stray pass
        manager.grantOneTimePass(pkg, alreadyInForeground = false)
        assertFalse(manager.hasActiveGraceFor(pkg))
        assertFalse(manager.isOneTimePassActiveFor(pkg))

        // Overlay "Just once" while already inside app clears as soon as Home becomes visible
        manager.grantOneTimePass(pkg, alreadyInForeground = true)
        assertTrue(manager.isOneTimePassActiveFor(pkg))
        manager.setHomeVisible(true)
        assertFalse(manager.isOneTimePassActiveFor(pkg))

        // Policy honors active oneTimePassPackage and re-intercepts once cleared
        val now = System.currentTimeMillis()
        assertFalse(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = pkg,
                orbitPackage = app.packageName,
                mindfulPackages = setOf(pkg),
                activeSession = null,
                sessionLeftAtMs = 0L,
                untimedPassPackage = null,
                untimedPassLeftAtMs = 0L,
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now,
                oneTimePassPackage = pkg
            )
        )
        assertTrue(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = pkg,
                orbitPackage = app.packageName,
                mindfulPackages = setOf(pkg),
                activeSession = null,
                sessionLeftAtMs = 0L,
                untimedPassPackage = null,
                untimedPassLeftAtMs = 0L,
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now,
                oneTimePassPackage = null
            )
        )

        // Timed session and Keep using ("untimedPass") still retain 60s away grace
        manager.startSession(pkg, "Instagram", durationMinutes = 5, nowMs = now)
        assertTrue(manager.hasActiveGraceFor(pkg, nowMs = now + 5_000L))
        manager.grantUntimedPass(pkg)
        assertTrue(manager.hasActiveGraceFor(pkg, nowMs = now + 10_000L))
    }

    private fun findTextViewByText(root: View, target: String): TextView? {
        if (root.visibility != View.VISIBLE) return null
        if (root is TextView && root.text?.toString() == target) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findTextViewByText(root.getChildAt(i), target)
                if (found != null) return found
            }
        }
        return null
    }
}
