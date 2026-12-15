package com.orbit.launcher

import android.content.ComponentName
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.AppRoutineHistogram
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.PredictionContext
import com.orbit.launcher.core.SmartAppPredictor
import com.orbit.launcher.core.TimeBucket
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.search.SearchIntentChainPlanner
import com.orbit.launcher.search.SearchLaunchStep
import com.orbit.launcher.workspace.DockResolver
import com.orbit.launcher.workspace.DrawerBackAction
import com.orbit.launcher.workspace.DrawerChromeRules
import com.orbit.launcher.workspace.ResolvedDockSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
class Phase7ThumbDrawerAndEfficiencyTest {

    private class InMemoryBackend(initial: Map<String, String> = emptyMap()) : OrbitStorageBackend {
        val data = LinkedHashMap(initial)
        override suspend fun readAll(): Map<String, String> = data.toMap()
        override suspend fun write(entries: Map<String, String>) {
            data.putAll(entries)
        }
    }

    private fun app(
        pkg: String,
        label: String,
        profile: ProfileKind = ProfileKind.PERSONAL,
        isAudioApp: Boolean = false
    ): AppEntry {
        val cls = "MainActivity"
        val norm = label.lowercase()
        val initials = norm.split(' ').filter { it.isNotEmpty() }.map { it.first() }.joinToString("")
        return AppEntry(
            key = AppKey(pkg, cls, 0L),
            label = label,
            normalizedLabel = norm,
            initials = initials,
            packageTokens = pkg.split('.'),
            componentName = ComponentName(pkg, cls),
            profile = profile,
            isAudioApp = isAudioApp
        )
    }

    private fun timeAt(
        year: Int,
        monthZeroBased: Int,
        dayOfMonth: Int,
        hourOfDay: Int,
        tz: TimeZone = TimeZone.getTimeZone("UTC")
    ): Long = Calendar.getInstance(tz).apply {
        set(year, monthZeroBased, dayOfMonth, hourOfDay, 15, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun lensIntentChainFollowsVerifiedPriorityAndWebFallback() {
        assertEquals(
            SearchLaunchStep.STANDALONE_LENS_APP,
            SearchIntentChainPlanner.selectFirstAvailable(SearchIntentChainPlanner.LENS_CHAIN) { true }
        )
        assertEquals(
            SearchLaunchStep.GOOGLE_EXPORTED_LENS_ACTIVITY,
            SearchIntentChainPlanner.selectFirstAvailable(SearchIntentChainPlanner.LENS_CHAIN) {
                it != SearchLaunchStep.STANDALONE_LENS_APP
            }
        )
        assertEquals(
            SearchLaunchStep.GOOGLE_LENS_URI,
            SearchIntentChainPlanner.selectFirstAvailable(SearchIntentChainPlanner.LENS_CHAIN) {
                it == SearchLaunchStep.GOOGLE_LENS_URI || it == SearchLaunchStep.WEB_LENS_FALLBACK
            }
        )
        assertEquals(
            SearchLaunchStep.WEB_LENS_FALLBACK,
            SearchIntentChainPlanner.selectFirstAvailable(SearchIntentChainPlanner.LENS_CHAIN) {
                it == SearchLaunchStep.WEB_LENS_FALLBACK || it == SearchLaunchStep.CAMERA_FALLBACK
            }
        )
        assertNull(
            SearchIntentChainPlanner.selectFirstAvailable(SearchIntentChainPlanner.LENS_CHAIN) { false }
        )
    }

    @Test
    fun voiceIntentChainFallsBackThroughSpeechRecognizerAndPalette() {
        assertEquals(
            SearchLaunchStep.GOOGLE_VOICE_ACTIVITY,
            SearchIntentChainPlanner.selectFirstAvailable(SearchIntentChainPlanner.VOICE_CHAIN) { true }
        )
        assertEquals(
            SearchLaunchStep.GOOGLE_VOICE_WEB_SEARCH,
            SearchIntentChainPlanner.selectFirstAvailable(SearchIntentChainPlanner.VOICE_CHAIN) {
                it != SearchLaunchStep.GOOGLE_VOICE_ACTIVITY
            }
        )
        assertEquals(
            SearchLaunchStep.SPEECH_RECOGNIZER_TO_PALETTE,
            SearchIntentChainPlanner.selectFirstAvailable(SearchIntentChainPlanner.VOICE_CHAIN) {
                it == SearchLaunchStep.SPEECH_RECOGNIZER_TO_PALETTE ||
                    it == SearchLaunchStep.ORBIT_PALETTE_FALLBACK
            }
        )
        assertEquals(
            SearchLaunchStep.ORBIT_PALETTE_FALLBACK,
            SearchIntentChainPlanner.selectFirstAvailable(SearchIntentChainPlanner.VOICE_CHAIN) {
                it == SearchLaunchStep.ORBIT_PALETTE_FALLBACK
            }
        )
    }

    @Test
    fun smartPredictorResolvesTimeBucketsAndWeekendCorrectly() {
        val utc = TimeZone.getTimeZone("UTC")
        // 2026-06-15 is Monday; 2026-06-20 is Saturday
        val monMorning = SmartAppPredictor.resolveContext(timeAt(2026, Calendar.JUNE, 15, 7, utc), false, utc)
        assertEquals(TimeBucket.MORNING, monMorning.timeBucket)
        assertFalse(monMorning.isWeekend)

        val monMidday = SmartAppPredictor.resolveContext(timeAt(2026, Calendar.JUNE, 15, 13, utc), false, utc)
        assertEquals(TimeBucket.MIDDAY, monMidday.timeBucket)

        val monEvening = SmartAppPredictor.resolveContext(timeAt(2026, Calendar.JUNE, 15, 19, utc), true, utc)
        assertEquals(TimeBucket.EVENING, monEvening.timeBucket)
        assertTrue(monEvening.audioConnected)

        val satNight = SmartAppPredictor.resolveContext(timeAt(2026, Calendar.JUNE, 20, 23, utc), false, utc)
        assertEquals(TimeBucket.NIGHT, satNight.timeBucket)
        assertTrue(satNight.isWeekend)

        val sunEarly = SmartAppPredictor.resolveContext(timeAt(2026, Calendar.JUNE, 21, 2, utc), false, utc)
        assertEquals(TimeBucket.NIGHT, sunEarly.timeBucket)
        assertTrue(sunEarly.isWeekend)
    }

    @Test
    fun smartPredictorRanksByRoutineContextAndAudioBoost() {
        val calendar = app("com.orbit.calendar", "Calendar")
        val slack = app("com.orbit.slack", "Slack")
        val netflix = app("com.orbit.netflix", "Netflix")
        val spotify = app("com.orbit.spotify", "Spotify", isAudioApp = true)
        val candidates = listOf(calendar, slack, netflix, spotify)

        val stats = mapOf(
            calendar.key.storageKey to AppRoutineHistogram(
                morning = 18,
                weekday = 18,
                lastLaunchMs = 10_000L
            ),
            slack.key.storageKey to AppRoutineHistogram(
                midday = 20,
                weekday = 20,
                lastLaunchMs = 10_000L
            ),
            netflix.key.storageKey to AppRoutineHistogram(
                evening = 16,
                weekend = 12,
                lastLaunchMs = 10_000L
            ),
            spotify.key.storageKey to AppRoutineHistogram(
                morning = 3,
                midday = 3,
                evening = 3,
                audio = 14,
                lastLaunchMs = 10_000L
            )
        )

        val morningPred = SmartAppPredictor.predict(
            candidates = candidates,
            launchCounts = emptyMap(),
            recentLaunches = emptyList(),
            routineStats = stats,
            context = PredictionContext(TimeBucket.MORNING, isWeekend = false, audioConnected = false, nowMs = 20_000L),
            limit = 4,
            audioAppPackages = setOf(spotify.key.packageName)
        )
        assertEquals(calendar.key, morningPred.apps.first().key)
        assertEquals("Morning", morningPred.contextLabel)
        assertTrue(morningPred.isContextual)

        val eveningPred = SmartAppPredictor.predict(
            candidates = candidates,
            launchCounts = emptyMap(),
            recentLaunches = emptyList(),
            routineStats = stats,
            context = PredictionContext(TimeBucket.EVENING, isWeekend = true, audioConnected = false, nowMs = 20_000L),
            limit = 4,
            audioAppPackages = setOf(spotify.key.packageName)
        )
        assertEquals(netflix.key, eveningPred.apps.first().key)
        assertEquals("Evening", eveningPred.contextLabel)

        val audioPred = SmartAppPredictor.predict(
            candidates = candidates,
            launchCounts = emptyMap(),
            recentLaunches = emptyList(),
            routineStats = stats,
            context = PredictionContext(TimeBucket.MIDDAY, isWeekend = false, audioConnected = true, nowMs = 20_000L),
            limit = 4,
            audioAppPackages = setOf(spotify.key.packageName)
        )
        assertEquals(spotify.key, audioPred.apps.first().key)
        assertEquals("Audio", audioPred.contextLabel)
    }

    @Test
    fun smartPredictorCapsTrackedAppsAndDecaysSaturatedBuckets() {
        val utc = TimeZone.getTimeZone("UTC")
        val morningMs = timeAt(2026, Calendar.JUNE, 15, 8, utc)

        var stats = emptyMap<String, AppRoutineHistogram>()
        repeat(75) { i ->
            val ctx = SmartAppPredictor.resolveContext(morningMs + i * 1000L, audioConnected = false, timeZone = utc)
            stats = SmartAppPredictor.recordLaunch(
                stats = stats,
                storageKey = "com.app.$i/Main@0",
                context = ctx
            )
        }
        assertTrue(stats.size <= SmartAppPredictor.MAX_TRACKED_APPS)

        var hotStats = mapOf(
            "com.hot/Main@0" to AppRoutineHistogram(
                morning = SmartAppPredictor.MAX_BUCKET_COUNT - 1,
                weekday = SmartAppPredictor.MAX_BUCKET_COUNT - 1,
                lastLaunchMs = morningMs
            )
        )
        val ctx = SmartAppPredictor.resolveContext(morningMs + 5_000L, audioConnected = false, timeZone = utc)
        hotStats = SmartAppPredictor.recordLaunch(
            stats = hotStats,
            storageKey = "com.hot/Main@0",
            context = ctx
        )
        val decayed = hotStats["com.hot/Main@0"]!!
        assertEquals(SmartAppPredictor.MAX_BUCKET_COUNT / 2, decayed.morning)
        assertEquals(SmartAppPredictor.MAX_BUCKET_COUNT / 2, decayed.weekday)
    }

    @Test
    fun dockResolverUsesRoutineStatsForDynamicSuggestionSlot() {
        val utc = TimeZone.getTimeZone("UTC")
        val pinned = app("com.orbit.phone", "Phone")
        val morningApp = app("com.orbit.news", "News")
        val eveningApp = app("com.orbit.tv", "TV")

        val stats = mapOf(
            morningApp.key.storageKey to AppRoutineHistogram(morning = 15, weekday = 15),
            eveningApp.key.storageKey to AppRoutineHistogram(evening = 15, weekday = 15)
        )

        val resolved = DockResolver.resolve(
            dockItems = listOf(WorkspaceItem.App("d1", pinned.key)),
            catalogApps = listOf(pinned, morningApp, eveningApp),
            recentLaunches = listOf(eveningApp.key.storageKey),
            launchCounts = mapOf(eveningApp.key.storageKey to 3, morningApp.key.storageKey to 2),
            routineStats = stats,
            hiddenApps = emptySet(),
            showRecentDockApp = true,
            maxSlots = 5,
            nowMs = timeAt(2026, Calendar.JUNE, 15, 8, utc)
        )
        val dynamicSlot = resolved.filterIsInstance<ResolvedDockSlot.RecentSuggestion>().single()
        assertEquals(morningApp.key, dynamicSlot.entry.key)
    }

    @Test
    fun drawerChromeRulesToggleBrowseVsInlineSearchAndTwoStepBack() {
        val browse = DrawerChromeRules.compute(
            query = "",
            hasFrequentApps = true,
            hasProfileTabs = true,
            selectedProfile = ProfileKind.PERSONAL,
            isPrivateSpaceLocked = false
        )
        assertFalse(browse.isSearching)
        assertTrue(browse.showBrowseGrid)
        assertTrue(browse.showScrubber)
        assertFalse(browse.showSearchResults)
        assertTrue(browse.showFrequentStrip)
        assertTrue(browse.showProfileChips)
        assertFalse(browse.showClearButton)
        assertTrue(browse.showSlashButton)

        val searching = DrawerChromeRules.compute(
            query = "2+2",
            hasFrequentApps = true,
            hasProfileTabs = true,
            selectedProfile = ProfileKind.PERSONAL,
            isPrivateSpaceLocked = false
        )
        assertTrue(searching.isSearching)
        assertFalse(searching.showBrowseGrid)
        assertFalse(searching.showScrubber)
        assertTrue(searching.showSearchResults)
        assertFalse(searching.showFrequentStrip)
        assertFalse(searching.showProfileChips)
        assertTrue(searching.showClearButton)
        assertFalse(searching.showSlashButton)

        val lockedPrivate = DrawerChromeRules.compute(
            query = "",
            hasFrequentApps = true,
            hasProfileTabs = true,
            selectedProfile = ProfileKind.PRIVATE,
            isPrivateSpaceLocked = true
        )
        assertTrue(lockedPrivate.showPrivateLockCard)
        assertFalse(lockedPrivate.showFrequentStrip)
        assertFalse(lockedPrivate.showScrubber)

        assertEquals(DrawerBackAction.CLEAR_SEARCH, DrawerChromeRules.resolveBackAction("cal", false))
        assertEquals(DrawerBackAction.CLEAR_SEARCH, DrawerChromeRules.resolveBackAction("", true))
        assertEquals(DrawerBackAction.CLOSE_DRAWER, DrawerChromeRules.resolveBackAction("", false))

        assertEquals("★ Frequent", DrawerChromeRules.formatSmartStripTitle(null))
        assertEquals("★ Frequent", DrawerChromeRules.formatSmartStripTitle("Frequent"))
        assertEquals("★ Smart · Morning", DrawerChromeRules.formatSmartStripTitle("Morning"))
    }

    @Test
    fun orbitStorePersistsAndHydratesRoutineStats() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = InMemoryBackend()
        val scope1 = CoroutineScope(SupervisorJob() + dispatcher)
        val store1 = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { com.orbit.launcher.core.OrbitLayout() },
            scope = scope1
        )
        store1.loadAsync()
        advanceUntilIdle()

        val key = AppKey("com.orbit.music", "Main", 0L)
        val eveningMs = timeAt(2026, Calendar.JUNE, 15, 19, TimeZone.getDefault())
        store1.recordLaunch(key, audioConnected = true, nowMs = eveningMs)
        advanceUntilIdle()

        val saved = store1.routineStats.value[key.storageKey]!!
        assertEquals(1, saved.evening)
        assertEquals(1, saved.audio)
        assertTrue(backend.data.containsKey("orbit_routine_stats_v1"))
        scope1.cancel()

        val scope2 = CoroutineScope(SupervisorJob() + dispatcher)
        val store2 = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { com.orbit.launcher.core.OrbitLayout() },
            scope = scope2
        )
        store2.loadAsync()
        advanceUntilIdle()

        val restored = store2.routineStats.value[key.storageKey]!!
        assertEquals(saved, restored)
        scope2.cancel()
    }
}
