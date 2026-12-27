package com.orbit.launcher

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.RecentForegroundPackage
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.search.GoogleSearchHelper
import com.orbit.launcher.search.InstalledAssistantApp
import com.orbit.launcher.search.UniversalRoutePlanner
import com.orbit.launcher.workspace.DockResolver
import com.orbit.launcher.workspace.RecentLaunchMerger
import com.orbit.launcher.workspace.ResolvedDockSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowApplication
import org.robolectric.shadows.ShadowSettings
import java.time.Duration

class GeminiRecentAttributionTest {

    private fun app(
        pkg: String,
        className: String = "$pkg.MainActivity",
        label: String,
        profile: ProfileKind = ProfileKind.PERSONAL,
        userSerial: Long = 0L
    ): AppEntry = AppEntry(
        key = AppKey(pkg, className, userSerial),
        label = label,
        normalizedLabel = label.lowercase(),
        initials = label.take(1).lowercase(),
        packageTokens = pkg.split('.'),
        componentName = ComponentName(pkg, className),
        profile = profile
    )

    @Test
    fun recentForegroundTracker_attributesHostedGeminiToStandaloneBardAndBlocksStaleUsageFallback() {
        val tracker = UsageAccessSource.RecentForegroundTracker(
            ownPackage = "com.orbit.launcher",
            mapGeminiToStandalonePackage = true
        )

        val bardEvent = tracker.onActivityResumed(
            packageName = GoogleSearchHelper.GEMINI_APP_PACKAGE,
            className = "com.google.android.apps.bard.shellapp.BardEntryPointActivity",
            timestampMs = 10_000L
        )
        val robinEvent = tracker.onActivityResumed(
            packageName = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
            className = "com.google.android.apps.search.assistant.surfaces.voice.robin.main.MainActivity",
            timestampMs = 10_180L
        )

        assertEquals(GoogleSearchHelper.GEMINI_APP_PACKAGE, bardEvent?.packageName)
        assertEquals(GoogleSearchHelper.GEMINI_APP_PACKAGE, robinEvent?.packageName)

        // Coarse UsageStats fallback reports Gemini's timestamp under googlequicksearchbox.
        tracker.applyUsageStatsFallback(
            packageName = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
            lastTimeUsed = 10_200L,
            totalTimeInForeground = 5_000L
        )

        val entries = tracker.buildSortedEntries(limit = 10)
        assertEquals(1, entries.size)
        assertEquals(GoogleSearchHelper.GEMINI_APP_PACKAGE, entries.first().packageName)
        assertEquals(10_180L, entries.first().lastForegroundMs)
    }

    @Test
    fun recentForegroundTracker_attributesDirectRobinResumeWithoutBardTrampoline() {
        val tracker = UsageAccessSource.RecentForegroundTracker(
            ownPackage = "com.orbit.launcher",
            mapGeminiToStandalonePackage = true
        )

        val ev = tracker.onActivityResumed(
            packageName = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
            className = "com.google.android.apps.search.assistant.surfaces.voice.robin.main.MainActivity",
            timestampMs = 20_000L
        )
        assertEquals(GoogleSearchHelper.GEMINI_APP_PACKAGE, ev?.packageName)
        val entries = tracker.buildSortedEntries(limit = 10)
        assertEquals(listOf(GoogleSearchHelper.GEMINI_APP_PACKAGE), entries.map { it.packageName })
    }

    @Test
    fun recentForegroundTracker_handlesHandoffWindowAndResetsOnOrbitHome() {
        val tracker = UsageAccessSource.RecentForegroundTracker(
            ownPackage = "com.orbit.launcher",
            mapGeminiToStandalonePackage = true
        )

        tracker.onActivityResumed(
            packageName = GoogleSearchHelper.GEMINI_APP_PACKAGE,
            className = "com.google.android.apps.bard.shellapp.BardEntryPointActivity",
            timestampMs = 1_000L
        )
        // Renamed future Gemini activity inside handoff window attributes to Gemini.
        val handedOff = tracker.onActivityResumed(
            packageName = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
            className = "com.google.android.apps.future.NextUiActivity",
            timestampMs = 1_000L + 1_200L
        )
        assertEquals(GoogleSearchHelper.GEMINI_APP_PACKAGE, handedOff?.packageName)

        // Returning to Orbit resets hosted-Gemini session.
        assertNull(tracker.onActivityResumed("com.orbit.launcher", "com.orbit.launcher.LauncherActivity", 5_000L))

        val searchEv = tracker.onActivityResumed(
            packageName = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
            className = "com.google.android.googlequicksearchbox.SearchActivity",
            timestampMs = 6_000L
        )
        assertEquals(GoogleSearchHelper.GOOGLE_APP_PACKAGE, searchEv?.packageName)

        val entries = tracker.buildSortedEntries(limit = 10)
        assertEquals(
            listOf(GoogleSearchHelper.GOOGLE_APP_PACKAGE, GoogleSearchHelper.GEMINI_APP_PACKAGE),
            entries.map { it.packageName }
        )
    }

    @Test
    fun recentForegroundTracker_keepsExplicitSearchVoiceAndLensUnderGoogleApp() {
        val classes = listOf(
            "com.google.android.googlequicksearchbox.SearchActivity",
            "com.google.android.googlequicksearchbox.GoogleAppActivity",
            "com.google.android.googlequicksearchbox.VoiceSearchActivity",
            "com.google.android.apps.search.lens.LensActivity"
        )
        classes.forEachIndexed { idx, cls ->
            val tracker = UsageAccessSource.RecentForegroundTracker(
                ownPackage = "com.orbit.launcher",
                mapGeminiToStandalonePackage = true
            )
            // Even right after Bard, explicit search/voice/lens stays Google App.
            tracker.onActivityResumed(
                GoogleSearchHelper.GEMINI_APP_PACKAGE,
                "com.google.android.apps.bard.shellapp.BardEntryPointActivity",
                1_000L + idx * 10L
            )
            val ev = tracker.onActivityResumed(
                GoogleSearchHelper.GOOGLE_APP_PACKAGE,
                cls,
                1_200L + idx * 10L
            )
            assertEquals("Expected $cls to map to Google App", GoogleSearchHelper.GOOGLE_APP_PACKAGE, ev?.packageName)
        }
    }

    @Test
    fun recentLaunchMergerAndDockResolver_showGeminiInsteadOfGoogleInRecentDockSlot() {
        val phone = app("com.android.dialer", label = "Phone")
        val messages = app("com.google.android.apps.messaging", label = "Messages")
        val chrome = app("com.android.chrome", label = "Chrome")
        val google = app(
            pkg = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
            className = "com.google.android.googlequicksearchbox.SearchActivity",
            label = "Google"
        )
        val gemini = app(
            pkg = GoogleSearchHelper.GEMINI_APP_PACKAGE,
            className = "com.google.android.apps.bard.shellapp.BardEntryPointActivity",
            label = "Gemini"
        )
        val catalog = listOf(phone, messages, chrome, google, gemini)

        val mapped = RecentLaunchMerger.mapForegroundEntriesToStorageKeys(
            entries = listOf(
                RecentForegroundPackage(
                    packageName = GoogleSearchHelper.GEMINI_APP_PACKAGE,
                    lastForegroundMs = 9_500L,
                    lastClassName = "com.google.android.apps.search.assistant.surfaces.voice.robin.main.MainActivity"
                ),
                RecentForegroundPackage(
                    packageName = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
                    lastForegroundMs = 4_000L,
                    lastClassName = "com.google.android.googlequicksearchbox.SearchActivity"
                )
            ),
            catalogApps = catalog,
            launcherRecentsOrder = emptyList()
        )

        val mergedRecents = RecentLaunchMerger.merge(
            launcherRecents = listOf(google.key.storageKey),
            routineStats = emptyMap(),
            usageEntries = mapped
        )

        val slots = DockResolver.resolve(
            dockItems = listOf(
                WorkspaceItem.App("d1", phone.key),
                WorkspaceItem.App("d2", messages.key),
                WorkspaceItem.App("d3", chrome.key)
            ),
            catalogApps = catalog,
            recentLaunches = mergedRecents,
            launchCounts = emptyMap(),
            hiddenApps = emptySet(),
            showRecentDockApp = true,
            maxSlots = 4
        )
        val recentSlot = slots.filterIsInstance<ResolvedDockSlot.RecentSuggestion>().single()
        assertEquals(gemini.key, recentSlot.entry.key)
    }

    @Test
    fun recentLaunchMerger_fallsBackToHostedGeminiEntryWhenStandaloneBardAbsent() {
        val googleSearch = app(
            pkg = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
            className = "com.google.android.googlequicksearchbox.SearchActivity",
            label = "Google"
        )
        val googleGemini = app(
            pkg = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
            className = "com.google.android.apps.search.assistant.surfaces.voice.robin.main.MainActivity",
            label = "Gemini"
        )

        val geminiMapped = RecentLaunchMerger.mapForegroundEntriesToStorageKeys(
            entries = listOf(
                RecentForegroundPackage(
                    packageName = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
                    lastForegroundMs = 8_000L,
                    lastClassName = "com.google.android.apps.search.assistant.surfaces.voice.robin.main.MainActivity"
                )
            ),
            catalogApps = listOf(googleSearch, googleGemini),
            launcherRecentsOrder = emptyList()
        )
        assertEquals(listOf(googleGemini.key.storageKey to 8_000L), geminiMapped)

        val searchMapped = RecentLaunchMerger.mapForegroundEntriesToStorageKeys(
            entries = listOf(
                RecentForegroundPackage(
                    packageName = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
                    lastForegroundMs = 9_000L,
                    lastClassName = "com.google.android.googlequicksearchbox.SearchActivity"
                )
            ),
            catalogApps = listOf(googleSearch, googleGemini),
            launcherRecentsOrder = emptyList()
        )
        assertEquals(listOf(googleSearch.key.storageKey to 9_000L), searchMapped)
    }

    @Test
    fun resolveCatalogEntryForAssistant_neverMapsGeminiToGoogleSearch() {
        val googleSearch = app(
            pkg = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
            className = "com.google.android.googlequicksearchbox.SearchActivity",
            label = "Google"
        )
        val googleGemini = app(
            pkg = GoogleSearchHelper.GOOGLE_APP_PACKAGE,
            className = "com.google.android.apps.search.assistant.surfaces.voice.robin.main.MainActivity",
            label = "Gemini"
        )
        val bardWork = app(
            pkg = GoogleSearchHelper.GEMINI_APP_PACKAGE,
            className = "com.google.android.apps.bard.shellapp.BardEntryPointActivity",
            label = "Gemini",
            profile = ProfileKind.WORK,
            userSerial = 10L
        )
        val bardPersonal = app(
            pkg = GoogleSearchHelper.GEMINI_APP_PACKAGE,
            className = "com.google.android.apps.bard.shellapp.BardEntryPointActivity",
            label = "Gemini",
            profile = ProfileKind.PERSONAL,
            userSerial = 0L
        )
        val claude = app("com.anthropic.claude", label = "Claude")

        val geminiAssistant = InstalledAssistantApp(
            id = GoogleSearchHelper.GEMINI_APP_PACKAGE,
            label = "Gemini",
            packageName = GoogleSearchHelper.GEMINI_APP_PACKAGE,
            activityName = null,
            isGemini = true
        )
        val claudeAssistant = InstalledAssistantApp(
            id = "com.anthropic.claude",
            label = "Claude",
            packageName = "com.anthropic.claude",
            activityName = null,
            isGemini = false
        )

        assertEquals(
            bardPersonal.key,
            UniversalRoutePlanner.resolveCatalogEntryForAssistant(
                listOf(googleSearch, googleGemini, bardWork, bardPersonal),
                geminiAssistant
            )?.key
        )
        assertEquals(
            googleGemini.key,
            UniversalRoutePlanner.resolveCatalogEntryForAssistant(
                listOf(googleSearch, googleGemini),
                geminiAssistant
            )?.key
        )
        assertNull(
            UniversalRoutePlanner.resolveCatalogEntryForAssistant(
                listOf(googleSearch),
                geminiAssistant
            )
        )
        assertEquals(
            claude.key,
            UniversalRoutePlanner.resolveCatalogEntryForAssistant(
                listOf(googleSearch, claude),
                claudeAssistant
            )?.key
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class EdgeFlickUnlockRobolectricTest {

    @Test
    fun edgeFlickController_registersExportedReceiverAndRestoresHandleAfterLockUnlock() {
        val app = RuntimeEnvironment.getApplication() as OrbitApp
        val graph = app.graph
        kotlinx.coroutines.runBlocking { graph.store.awaitLoaded() }
        val controller = graph.edgeFlickController
        val powerManager = app.getSystemService(PowerManager::class.java)!!
        val keyguardManager = app.getSystemService(KeyguardManager::class.java)!!
        val shadowPm = shadowOf(powerManager)
        val shadowKm = shadowOf(keyguardManager)
        val origPrefs = graph.store.prefs.value

        try {
            ShadowSettings.setCanDrawOverlays(true)
            shadowPm.setIsInteractive(true)
            shadowKm.setKeyguardLocked(false)
            graph.store.updatePrefs { it.copy(edgeFlickEnabled = true) }

            controller.setOrbitHomeVisible(false)
            controller.syncState(previewPulse = false)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue("Expected stateReceiver to be registered", controller.isReceiverRegisteredForTest)
            assertEquals(View.VISIBLE, controller.handleViewForTest?.visibility)

            // Verify receiver is registered for all 4 system actions as exported (needed for ACTION_USER_PRESENT).
            val registered = ShadowApplication.getInstance().registeredReceivers
            val edgeWrapper = registered.firstOrNull { wrapper ->
                wrapper.intentFilter.hasAction(Intent.ACTION_USER_PRESENT) &&
                    wrapper.intentFilter.hasAction(Intent.ACTION_SCREEN_OFF) &&
                    wrapper.intentFilter.hasAction(Intent.ACTION_SCREEN_ON) &&
                    wrapper.intentFilter.hasAction(Intent.ACTION_CONFIGURATION_CHANGED)
            }
            assertNotNull("Expected EdgeFlickController BroadcastReceiver with all 4 actions", edgeWrapper)
            assertTrue(
                "EdgeFlickController receiver must be registered as RECEIVER_EXPORTED",
                (edgeWrapper!!.flags and android.content.Context.RECEIVER_EXPORTED) != 0
            )

            // 1. Lock screen while inside another app -> handle hides.
            shadowPm.setIsInteractive(false)
            shadowKm.setKeyguardLocked(true)
            edgeWrapper.broadcastReceiver.onReceive(app, Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.GONE, controller.handleViewForTest?.visibility)

            // 2. Unlock screen -> ACTION_USER_PRESENT restores handle.
            shadowPm.setIsInteractive(true)
            shadowKm.setKeyguardLocked(false)
            edgeWrapper.broadcastReceiver.onReceive(app, Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.VISIBLE, controller.handleViewForTest?.visibility)

            // 3. Race condition: ACTION_USER_PRESENT fires while isKeyguardLocked still reports true.
            shadowPm.setIsInteractive(false)
            shadowKm.setKeyguardLocked(true)
            edgeWrapper.broadcastReceiver.onReceive(app, Intent(Intent.ACTION_SCREEN_OFF))
            assertEquals(View.GONE, controller.handleViewForTest?.visibility)

            shadowPm.setIsInteractive(true)
            // Keyguard still reports locked when ACTION_USER_PRESENT arrives.
            edgeWrapper.broadcastReceiver.onReceive(app, Intent(Intent.ACTION_USER_PRESENT))
            assertEquals(View.GONE, controller.handleViewForTest?.visibility)
            // Keyguard finishes dismissing before bounded retry fires.
            shadowKm.setKeyguardLocked(false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            assertEquals(View.VISIBLE, controller.handleViewForTest?.visibility)

            // 4. Screen off -> ACTION_SCREEN_ON with no keyguard restores handle.
            shadowPm.setIsInteractive(false)
            shadowKm.setKeyguardLocked(false)
            edgeWrapper.broadcastReceiver.onReceive(app, Intent(Intent.ACTION_SCREEN_OFF))
            assertEquals(View.GONE, controller.handleViewForTest?.visibility)

            shadowPm.setIsInteractive(true)
            shadowKm.setKeyguardLocked(false)
            edgeWrapper.broadcastReceiver.onReceive(app, Intent(Intent.ACTION_SCREEN_ON))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.VISIBLE, controller.handleViewForTest?.visibility)

            // 5. Screen off -> ACTION_SCREEN_ON while still locked keeps handle hidden until unlock.
            shadowPm.setIsInteractive(false)
            shadowKm.setKeyguardLocked(true)
            edgeWrapper.broadcastReceiver.onReceive(app, Intent(Intent.ACTION_SCREEN_OFF))
            assertEquals(View.GONE, controller.handleViewForTest?.visibility)

            shadowPm.setIsInteractive(true)
            shadowKm.setKeyguardLocked(true)
            edgeWrapper.broadcastReceiver.onReceive(app, Intent(Intent.ACTION_SCREEN_ON))
            assertEquals(View.GONE, controller.handleViewForTest?.visibility)

            shadowKm.setKeyguardLocked(false)
            edgeWrapper.broadcastReceiver.onReceive(app, Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.VISIBLE, controller.handleViewForTest?.visibility)
        } finally {
            graph.store.updatePrefs { origPrefs.copy(edgeFlickEnabled = false) }
            controller.syncState(previewPulse = false)
            shadowOf(Looper.getMainLooper()).idle()
            ShadowSettings.setCanDrawOverlays(false)
        }
    }
}
