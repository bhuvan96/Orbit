package com.orbit.launcher

import android.content.ComponentName
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitBackupPayload
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.search.AsyncSearchProvider
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.SearchResult
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.CalendarSource
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.NowPlayingSong
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.OtpAlert
import com.orbit.launcher.smartspace.SmartspaceBoundaryScheduler
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceReliabilityTest {

    private class FakeOrbitBackend(
        initial: Map<String, String> = emptyMap(),
        private val readGate: CompletableDeferred<Unit>? = null,
        private val writeDelayMs: (Int) -> Long = { 0L }
    ) : OrbitStorageBackend {
        val data = LinkedHashMap<String, String>(initial)
        val writeLog = ArrayList<Map<String, String>>()
        var readCalls = 0
        private var writeCount = 0

        override suspend fun readAll(): Map<String, String> {
            readCalls++
            readGate?.await()
            return LinkedHashMap(data)
        }

        override suspend fun write(entries: Map<String, String>) {
            val idx = writeCount++
            val d = writeDelayMs(idx)
            if (d > 0L) delay(d)
            data.putAll(entries)
            writeLog += LinkedHashMap(entries)
        }
    }

    private fun sampleApp(pkg: String, label: String): AppEntry {
        val norm = label.lowercase()
        val initials = norm.split(' ').filter { it.isNotEmpty() }.map { it.first() }.joinToString("")
        return AppEntry(
            key = AppKey(pkg, "Main", 0L),
            label = label,
            normalizedLabel = norm,
            initials = initials,
            packageTokens = pkg.split('.'),
            componentName = ComponentName(pkg, "Main"),
            user = null,
            profile = ProfileKind.PERSONAL
        )
    }

    @Test
    fun orbitStoreQueuesPreHydrationMutationsBehindInitialLoadAndSyncsHaptics() = runTest {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val existingNotes = listOf(
            QuickNote("existing_1", "Persisted note", isTask = false, done = false, createdAtMs = 100L)
        )
        val existingPrefs = OrbitPrefs(gridColumns = 5, hapticsEnabled = false)
        val readGate = CompletableDeferred<Unit>()
        val backend = FakeOrbitBackend(
            initial = mapOf(
                OrbitStore.KEY_PREFS to json.encodeToString(existingPrefs),
                OrbitStore.KEY_NOTES to json.encodeToString(existingNotes)
            ),
            readGate = readGate
        )

        val dispatcher = StandardTestDispatcher(testScheduler)
        val storeScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
        try {
            val store = OrbitStore(
                backend = backend,
                defaultLayoutProvider = { OrbitLayout() },
                scope = storeScope
            )
            store.loadAsync()

            // Mutate BEFORE disk hydration completes — must wait for persisted data instead of clobbering it
            store.addQuickNote("Created during cold start", isTask = true)
            advanceUntilIdle()
            assertEquals("readAll should have been invoked", 1, backend.readCalls)
            assertTrue(backend.writeLog.isEmpty())

            // Unblock disk hydration
            readGate.complete(Unit)
            advanceUntilIdle()

            // Both persisted and pre-hydration note survive, prefs loaded, haptics flag synced
            val notes = store.notes.value
            assertEquals(2, notes.size)
            assertTrue(notes.any { it.text == "Persisted note" })
            assertTrue(notes.any { it.text == "Created during cold start" && it.isTask })
            assertEquals(5, store.prefs.value.gridColumns)
            assertFalse(OrbitUi.hapticsEnabled)

            // Updating haptics preference immediately updates OrbitUi.hapticsEnabled
            store.updatePrefs { it.copy(hapticsEnabled = true) }
            advanceUntilIdle()
            assertTrue(OrbitUi.hapticsEnabled)
        } finally {
            storeScope.cancel()
        }
    }

    @Test
    fun orbitStoreSerializesRapidMutationsInStrictFifoOrder() = runTest {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val backend = FakeOrbitBackend(
            // Deliberately make earlier writes slower than later writes to prove FIFO serialization
            writeDelayMs = { idx -> if (idx == 0) 200L else 5L }
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storeScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
        try {
            val store = OrbitStore(
                backend = backend,
                defaultLayoutProvider = { OrbitLayout() },
                scope = storeScope
            )
            store.loadAsync()
            advanceUntilIdle()

            store.updatePrefs { it.copy(gridColumns = 4) }
            store.updatePrefs { it.copy(gridColumns = 5) }
            store.updatePrefs { it.copy(gridColumns = 6) }
            advanceUntilIdle()

            val persistedPrefs = json.decodeFromString<OrbitPrefs>(backend.data.getValue(OrbitStore.KEY_PREFS))
            assertEquals(6, persistedPrefs.gridColumns)
            assertEquals(6, store.prefs.value.gridColumns)
        } finally {
            storeScope.cancel()
        }
    }

    @Test
    fun backupManagerEnforcesSizeVersionAndPageBounds() {
        val oversized = " ".repeat(OrbitBackupManager.MAX_BACKUP_BYTES + 1)
        assertNull(OrbitBackupManager.decodeBackup(oversized))

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val futureVersion = json.encodeToString(
            OrbitBackupPayload(
                version = 99,
                exportedAtMs = 1L,
                prefs = OrbitPrefs(),
                layout = OrbitLayout()
            )
        )
        assertNull(OrbitBackupManager.decodeBackup(futureVersion))

        val manyPages = (1..30).map { idx -> HomePage(id = "p_$idx") }
        val rawValid = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(gridColumns = 12, gridRows = 99),
            layout = OrbitLayout(pages = manyPages),
            notes = emptyList(),
            nowMs = 1_700_000_000_000L
        )
        val decoded = OrbitBackupManager.decodeBackup(rawValid)
        assertNotNull(decoded)
        assertEquals(6, decoded!!.prefs.gridColumns)
        assertEquals(5, decoded.prefs.gridRows)
        assertEquals(OrbitLayout.MAX_HOME_PAGES, decoded.layout.effectivePages().size)
    }

    @Test
    fun smartspaceBoundarySchedulerCoversLeadTimeSongAndMidnight() {
        val utc = TimeZone.getTimeZone("UTC")
        // 2024-06-15 10:00:00 UTC
        val now = 1_718_445_600_000L
        val prefs = OrbitPrefs()

        // 1. Meeting 45 minutes out -> CalendarSource wakes at T - 15m (30 minutes from now)
        val eventStart = now + 45 * 60_000L
        val eventEnd = now + 75 * 60_000L
        val event = CalendarEventItem(1L, "Design Review", eventStart, eventEnd, null, null)
        assertEquals(
            eventStart - SmartspacePrioritizer.MEETING_NOW_LEAD_MS,
            CalendarSource.computeNextBoundaryMs(listOf(event), now)
        )

        // 2. Upcoming meeting within 1 hour triggers 1-minute live countdown tick while visible
        val withUpcoming = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = listOf(event),
            timeZone = utc
        )
        assertEquals(now + 60_000L, withUpcoming)

        // 3. Pixel Now Playing captured 2m ago (with far event 3h out) -> wakes up at 10m TTL expiry
        val farEvent = CalendarEventItem(2L, "Later", now + 3 * 3600_000L, now + 4 * 3600_000L, null, null)
        val songCaptured = now - 2 * 60_000L
        val withSong = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(nowPlaying = NowPlayingSong("Intro", "The xx", songCaptured)),
            calendarEvents = listOf(farEvent),
            timeZone = utc
        )
        assertEquals(songCaptured + SmartspacePrioritizer.AMBIENT_SONG_TTL_MS + 1L, withSong)

        // 4. No active events/songs/timers -> schedules exact next midnight rollover
        val midnight = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            timeZone = utc
        )
        assertEquals(SmartspaceBoundaryScheduler.nextMidnightMs(now, utc), midnight)
        assertEquals(14L * 60L * 60L * 1000L, midnight - now)
    }

    @Test
    fun commandPaletteRunsAsyncProvidersInParallelAndMatchesNotificationsSynchronously() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val slack = sampleApp("com.slack", "Slack")
        val notifSnap = NotificationSnapshot(
            notifications = listOf(
                ActiveNotificationItem(
                    key = "k_slack",
                    packageName = "com.slack",
                    appLabel = "Slack",
                    title = "Deploy ready",
                    text = "Build green",
                    postTimeMs = 500L,
                    contentIntent = null
                )
            )
        )

        val slowA = object : AsyncSearchProvider {
            override suspend fun search(query: String): List<SearchResult> {
                delay(200L)
                return listOf(SearchResult.ContactResult("c_a", "Alice", "555-0101"))
            }
        }
        val slowB = object : AsyncSearchProvider {
            override suspend fun search(query: String): List<SearchResult> {
                delay(200L)
                return listOf(SearchResult.ContactResult("c_b", "Bob", "555-0102"))
            }
        }

        val engine = CommandPaletteEngine(
            scope = scope,
            asyncProviders = listOf(slowA, slowB),
            appsProvider = { listOf(slack) },
            launchCountsProvider = { emptyMap() },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            notificationSnapshotProvider = { notifSnap },
            asyncDebounceMs = 50L
        )

        val emissions = mutableListOf<List<SearchResult>>()
        engine.search("sl") { emissions += it }

        // 0ms synchronous delivery already includes both AppResult and NotificationResult
        assertEquals(1, emissions.size)
        assertTrue(emissions[0].any { it is SearchResult.AppResult && it.entry.label == "Slack" })
        assertTrue(emissions[0].any { it is SearchResult.NotificationResult && it.packageName == "com.slack" })

        // Parallel async providers (50ms debounce + max(200ms, 200ms) = 250ms, NOT 450ms sequential)
        scope.advanceTimeBy(251L)
        assertEquals(2, emissions.size)
        assertTrue(scope.currentTime < 400L)
    }
}
