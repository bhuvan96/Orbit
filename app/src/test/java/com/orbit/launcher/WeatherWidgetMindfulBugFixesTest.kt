package com.orbit.launcher

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.InMemoryVaultCipher
import com.orbit.launcher.core.OnlineCachePolicy
import com.orbit.launcher.core.OnlineFeaturesEngine
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.WeatherRefreshStatus
import com.orbit.launcher.mindful.MindfulPauseReason
import com.orbit.launcher.mindful.MindfulTimerManager
import com.orbit.launcher.mindful.MindfulTimerPolicy
import com.orbit.launcher.settings.SettingsPage
import com.orbit.launcher.workspace.HomeCockpitView
import com.orbit.launcher.workspace.MindfulPauseOverlay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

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
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now,
                oneTimePassPackage = null
            )
        )

        // Timed session stays active past 60s until its full expiry timestamp (no 60s away-reset)
        manager.startSession(pkg, "Instagram", durationMinutes = 5, nowMs = now)
        assertTrue(manager.hasActiveGraceFor(pkg, nowMs = now + 5_000L))
        assertTrue(manager.hasActiveGraceFor(pkg, nowMs = now + 120_000L))
        assertFalse(manager.hasActiveGraceFor(pkg, nowMs = now + 5 * 60_000L))

        // Time's Up "Keep using" now acts as a single-visit pass (active in app, clears on return to Home)
        manager.grantOneTimePass(pkg, alreadyInForeground = true)
        assertTrue(manager.hasActivePassForForeground(pkg, nowMs = now))
        manager.setHomeVisible(true)
        assertFalse(manager.hasActivePassForForeground(pkg, nowMs = now))
    }

    @Test
    fun mindfulPauseOverlay_rendersDailyLimitAndManualModesAndDispatchesCallbacks() {
        val app = ApplicationProvider.getApplicationContext<OrbitApp>()
        val overlay = MindfulPauseOverlay(app)
        val entry = AppEntry(
            key = AppKey("com.instagram.android", "com.instagram.android.Main", 0L),
            label = "Instagram",
            normalizedLabel = "instagram",
            initials = "IG",
            packageTokens = listOf("instagram"),
            componentName = ComponentName("com.instagram.android", "com.instagram.android.Main"),
            profile = ProfileKind.PERSONAL
        )

        val ignored = ArrayList<String>()
        val exempted = ArrayList<String>()
        overlay.onIgnoreToday = { e, _ -> ignored += e.key.packageName }
        overlay.onNeverAutoPause = { e, _ -> exempted += e.key.packageName }

        val durationField = runCatching {
            android.animation.ValueAnimator::class.java.getDeclaredField("sDurationScale").apply {
                isAccessible = true
            }
        }.getOrNull()
        val prevScale = durationField?.getFloat(null)
        durationField?.setFloat(null, 0f)
        try {
            // 1. DailyLimit mode shows badge, reason, usage summary, Ignore today, and Never auto-pause
            overlay.open(
                entry = entry,
                anchor = null,
                iconPipeline = app.graph.iconPipeline,
                dailyUsageSummary = "Used 35m today • 8 opens",
                strictMode = false,
                reason = MindfulPauseReason.DailyLimit(spentMinutes = 35, limitMinutes = 30)
            )
            assertEquals("DAILY LIMIT REACHED", overlay.badgeView.text.toString())
            assertEquals("Spent 35m today — over your 30m daily limit", overlay.subtitleView.text.toString())
            assertEquals(View.VISIBLE, overlay.usageBadgeView.visibility)
            assertEquals("Used 35m today • 8 opens", overlay.usageBadgeView.text.toString())
            assertEquals(View.VISIBLE, overlay.openOnceBtn.visibility)
            assertEquals("Ignore today", overlay.openOnceBtn.text.toString())
            assertEquals(View.VISIBLE, overlay.neverAutoPauseBtn.visibility)
            assertEquals("Never auto-pause Instagram", overlay.neverAutoPauseBtn.text.toString())

            overlay.setActionsReady(true)
            overlay.openOnceBtn.performClick()
            assertEquals(listOf("com.instagram.android"), ignored)

            overlay.open(
                entry = entry,
                anchor = null,
                iconPipeline = app.graph.iconPipeline,
                dailyUsageSummary = "Used 35m today • 8 opens",
                strictMode = false,
                reason = MindfulPauseReason.DailyLimit(spentMinutes = 35, limitMinutes = 30)
            )
            overlay.setActionsReady(true)
            overlay.neverAutoPauseBtn.performClick()
            assertEquals(listOf("com.instagram.android"), exempted)

            // 2. Manual mode shows MINDFUL PAUSE, Just once, and hides Never auto-pause
            overlay.open(
                entry = entry,
                anchor = null,
                iconPipeline = app.graph.iconPipeline,
                dailyUsageSummary = null,
                strictMode = false,
                reason = MindfulPauseReason.Manual(strictMode = false)
            )
            assertEquals("MINDFUL PAUSE", overlay.badgeView.text.toString())
            assertEquals(View.VISIBLE, overlay.openOnceBtn.visibility)
            assertEquals(app.getString(R.string.ws_just_once), overlay.openOnceBtn.text.toString())
            assertEquals(View.GONE, overlay.neverAutoPauseBtn.visibility)
        } finally {
            if (prevScale != null) {
                durationField?.setFloat(null, prevScale)
            }
        }
    }

    @Test
    fun selectBestCachedLocationAcceptsSmallFutureClockSkewAndInitialBackoffIs60s() {
        val now = 100L * 3_600_000L
        val slightlyFuture = (now + 3_000L) to (37.77 to -122.42)
        val farFuture = (now + 10L * 60_000L) to (40.0 to -74.0)
        val outOfRangeLat = (now - 1_000L) to (95.0 to -122.0)
        val outOfRangeLon = (now - 1_000L) to (37.0 to -185.0)

        assertEquals(
            37.77 to -122.42,
            OnlineCachePolicy.selectBestCachedLocation(
                candidates = listOf(farFuture, outOfRangeLat, outOfRangeLon, slightlyFuture),
                nowMs = now,
                maxAgeMs = OnlineCachePolicy.PASSIVE_LOCATION_MAX_AGE_MS
            )
        )
        assertNull(
            OnlineCachePolicy.selectBestCachedLocation(
                candidates = listOf(farFuture, outOfRangeLat, outOfRangeLon),
                nowMs = now,
                maxAgeMs = OnlineCachePolicy.PASSIVE_LOCATION_MAX_AGE_MS
            )
        )

        assertFalse(OnlineCachePolicy.isWeatherInBackoff(0L, hasCachedWeather = false, nowMs = now))
        assertTrue(OnlineCachePolicy.isWeatherInBackoff(now - 30_000L, hasCachedWeather = false, nowMs = now))
        assertFalse(OnlineCachePolicy.isWeatherInBackoff(now - 61_000L, hasCachedWeather = false, nowMs = now))
        assertTrue(OnlineCachePolicy.isWeatherInBackoff(now - 61_000L, hasCachedWeather = true, nowMs = now))
        assertFalse(OnlineCachePolicy.isWeatherInBackoff(now - 10L * 60_000L - 1L, hasCachedWeather = true, nowMs = now))
    }

    @Test
    fun onlineFeaturesEngineReportsMissingPermissionAndLocationServicesDisabledStatuses() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION
        )

        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = cm.activeNetwork
        assertNotNull("Expected Robolectric activeNetwork", activeNetwork)
        val caps = ShadowNetworkCapabilities.newInstance()
        Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        Shadows.shadowOf(cm).setNetworkCapabilities(activeNetwork, caps)

        val store = OrbitStore(
            backend = BugFixMapBackend(),
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = InMemoryVaultCipher()
        )
        store.awaitLoaded()
        store.updatePrefs {
            it.copy(
                onlineFeaturesEnabled = true,
                onlineWeatherEnabled = true,
                passiveLocationEnabled = true,
                manualWeatherCity = "",
                manualWeatherLat = null,
                manualWeatherLon = null
            )
        }
        val engine = OnlineFeaturesEngine(app, store)

        assertFalse(engine.refreshWeatherIfNeeded(force = true))
        assertEquals(WeatherRefreshStatus.MISSING_PERMISSION, engine.weatherStatus.value)

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadowLm = Shadows.shadowOf(lm)
        shadowLm.setLastKnownLocation(LocationManager.FUSED_PROVIDER, null)
        shadowLm.setLastKnownLocation(LocationManager.NETWORK_PROVIDER, null)
        shadowLm.setLastKnownLocation(LocationManager.PASSIVE_PROVIDER, null)
        shadowLm.setLastKnownLocation(LocationManager.GPS_PROVIDER, null)
        shadowLm.setLocationEnabled(false)

        assertFalse(engine.refreshWeatherIfNeeded(force = true))
        assertEquals(WeatherRefreshStatus.LOCATION_SERVICES_DISABLED, engine.weatherStatus.value)
    }

    @Test
    fun settingsPermissionsPageShowsHonestPassiveLocationSwitchAndLocationPermissionRow() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<OrbitApp>()
        Shadows.shadowOf(app).denyPermissions(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        val store = app.graph.store
        store.awaitLoaded()
        store.updatePrefs {
            it.copy(
                onlineFeaturesEnabled = true,
                onlineWeatherEnabled = true,
                passiveLocationEnabled = true,
                manualWeatherCity = "",
                manualWeatherLat = null,
                manualWeatherLon = null
            )
        }

        val intent = Intent(app, SettingsActivity::class.java).apply {
            putExtra(SettingsActivity.EXTRA_INITIAL_PAGE, SettingsPage.PERMISSIONS.routeKey)
        }
        val activity = Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().get()
        val passiveTitle = app.getString(R.string.settings_passive_coarse_location)

        val switchWithoutPerm = findSwitchForTitle(activity.contentCol, passiveTitle)
        assertNotNull("Expected Passive Coarse Location switch", switchWithoutPerm)
        assertFalse(switchWithoutPerm!!.isChecked)

        val locRowWithoutPerm = activity.contentCol.findViewWithTag<View>("perm_location_access")
        assertNotNull("Expected perm_location_access row", locRowWithoutPerm)
        assertNotNull(findTextViewByText(locRowWithoutPerm!!, "Allow"))

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        Shadows.shadowOf(lm).setLocationEnabled(true)
        activity.rebuildUi()

        val switchWithPerm = findSwitchForTitle(activity.contentCol, passiveTitle)
        assertNotNull(switchWithPerm)
        assertTrue(switchWithPerm!!.isChecked)

        val locRowWithPerm = activity.contentCol.findViewWithTag<View>("perm_location_access")
        assertNotNull(locRowWithPerm)
        assertTrue(
            findTextViewByText(locRowWithPerm!!, "Refresh") != null ||
                findTextViewByText(locRowWithPerm, "Granted") != null
        )
    }

    private fun findSwitchForTitle(root: View, title: String): MaterialSwitch? {
        if (root is ViewGroup) {
            val hasTitle = findTextViewByText(root, title) != null
            if (hasTitle) {
                for (i in 0 until root.childCount) {
                    val child = root.getChildAt(i)
                    if (child is MaterialSwitch) return child
                }
            }
            for (i in 0 until root.childCount) {
                val found = findSwitchForTitle(root.getChildAt(i), title)
                if (found != null) return found
            }
        }
        return null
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
