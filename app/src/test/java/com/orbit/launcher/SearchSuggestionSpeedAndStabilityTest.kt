package com.orbit.launcher

import android.app.Application
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.OnlineFeaturesEngine
import com.orbit.launcher.core.OnlinePaletteAsyncProvider
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.search.AsyncSearchProvider
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.ImmediateDeferredPreview
import com.orbit.launcher.search.SearchResult
import com.orbit.launcher.search.WebSuggestionCarryover
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchSuggestionSpeedAndStabilityTest {

    private fun appEntry(pkg: String, label: String): AppEntry = AppEntry(
        key = AppKey(pkg, "MainActivity", 0L),
        label = label,
        normalizedLabel = label.lowercase(),
        initials = label.take(1).lowercase(),
        packageTokens = listOf(label.lowercase()),
        componentName = ComponentName(pkg, "MainActivity"),
        user = null,
        profile = ProfileKind.PERSONAL
    )

    private fun makeStore(): OrbitStore = runBlocking {
        val mem = LinkedHashMap<String, String>()
        OrbitStore(
            backend = object : OrbitStorageBackend {
                override suspend fun readAll(): Map<String, String> = mem.toMap()
                override suspend fun write(entries: Map<String, String>) { mem.putAll(entries) }
            },
            defaultLayoutProvider = { OrbitLayout() }
        ).also {
            it.loadAsync()
            it.awaitLoaded()
        }
    }

    @Test
    fun carryoverPolicyHandlesExactPrefixFallbackAndUnrelatedQueries() {
        val initial = listOf(
            SearchResult.WebSuggestion("s1", "how do we make slime"),
            SearchResult.WebSuggestion("s2", "how do we make vinegar"),
            SearchResult.WebSuggestion("s3", "how do we make helium")
        )

        // Exact cache hit returns preview verbatim
        val exact = WebSuggestionCarryover.selectImmediateSuggestions(
            coreQuery = "how do we make",
            previewSuggestions = initial.take(2),
            isExactCacheHit = true,
            willFetchOnline = false,
            previousCoreQuery = "how do we mak",
            previousSuggestions = initial
        )
        assertEquals(listOf("how do we make slime", "how do we make vinegar"), exact.map { it.query })

        // Forward typing narrows matching suggestions immediately
        val narrowed = WebSuggestionCarryover.selectImmediateSuggestions(
            coreQuery = "how do we make s",
            previewSuggestions = emptyList(),
            isExactCacheHit = false,
            willFetchOnline = true,
            previousCoreQuery = "how do we make",
            previousSuggestions = initial
        )
        assertEquals(listOf("how do we make slime"), narrowed.map { it.query })

        // No prefix match while online fetch is pending -> keeps previous suggestions (zero empty flash)
        val carried = WebSuggestionCarryover.selectImmediateSuggestions(
            coreQuery = "how do we make z",
            previewSuggestions = emptyList(),
            isExactCacheHit = false,
            willFetchOnline = true,
            previousCoreQuery = "how do we make",
            previousSuggestions = initial
        )
        assertEquals(3, carried.size)

        // When offline / willFetchOnline == false and no prefix matches -> clears cleanly
        val offlineCleared = WebSuggestionCarryover.selectImmediateSuggestions(
            coreQuery = "how do we make z",
            previewSuggestions = emptyList(),
            isExactCacheHit = false,
            willFetchOnline = false,
            previousCoreQuery = "how do we make",
            previousSuggestions = initial
        )
        assertTrue(offlineCleared.isEmpty())

        // Unrelated query clears immediately even if willFetchOnline == true
        val unrelated = WebSuggestionCarryover.selectImmediateSuggestions(
            coreQuery = "weather tomorrow",
            previewSuggestions = emptyList(),
            isExactCacheHit = false,
            willFetchOnline = true,
            previousCoreQuery = "how do we make",
            previousSuggestions = initial
        )
        assertTrue(unrelated.isEmpty())
    }

    @Test
    fun continuousTypingNeverEmitsEmptySuggestionsAndUsesStableWebSearchId() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = HashMap<String, List<SearchResult.WebSuggestion>>()
        var deferredCalls = 0
        val recordedElapsed = ArrayList<Long>()

        val onlineProvider = object : AsyncSearchProvider {
            override val isDeferredOnline: Boolean = true
            override fun peekImmediateDeferred(query: String, googleOnlyResult: Boolean): ImmediateDeferredPreview? {
                if (!googleOnlyResult && !query.startsWith("?")) return null
                val exact = cache[query.trim()]
                return if (exact != null) {
                    ImmediateDeferredPreview(results = exact, isExactCacheHit = true, willFetchOnline = false)
                } else {
                    ImmediateDeferredPreview(results = emptyList(), isExactCacheHit = false, willFetchOnline = true)
                }
            }

            override suspend fun search(query: String): List<SearchResult> = emptyList()

            override suspend fun searchDeferred(
                query: String,
                matchedAppPackages: Set<String>,
                googleOnlyResult: Boolean,
                elapsedSinceKeystrokeMs: Long
            ): List<SearchResult> {
                deferredCalls++
                recordedElapsed += elapsedSinceKeystrokeMs
                val list = listOf(
                    SearchResult.WebSuggestion("g1", "how do we make slime"),
                    SearchResult.WebSuggestion("g2", "how do we make vinegar")
                )
                cache[query.trim()] = list
                return list
            }
        }

        val engine = CommandPaletteEngine(
            scope = this,
            asyncProviders = listOf(onlineProvider),
            appsProvider = { emptyList() },
            launchCountsProvider = { emptyMap() },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            asyncDebounceMs = 0L
        )

        val emissions = ArrayList<List<SearchResult>>()
        engine.search("how do we mak") { emissions += it }
        advanceUntilIdle()
        val callsAfterFirst = deferredCalls
        assertEquals(1, callsAfterFirst)

        emissions.clear()
        engine.search("how do we make") { emissions += it }
        // Immediate emission MUST still hold the suggestions (zero empty flash) and keep stable WebSearch ID
        assertTrue(emissions.isNotEmpty())
        val firstImmediate = emissions.first()
        assertTrue(firstImmediate.any { it is SearchResult.WebSuggestion })
        assertEquals(
            CommandPaletteEngine.WEB_SEARCH_RESULT_ID,
            firstImmediate.filterIsInstance<SearchResult.WebSearch>().single().id
        )
        advanceUntilIdle()

        emissions.clear()
        engine.search("how do we make s") { emissions += it }
        val narrowedImmediate = emissions.first()
        assertEquals(
            listOf("how do we make slime"),
            narrowedImmediate.filterIsInstance<SearchResult.WebSuggestion>().map { it.query }
        )
        assertEquals(
            CommandPaletteEngine.WEB_SEARCH_RESULT_ID,
            narrowedImmediate.filterIsInstance<SearchResult.WebSearch>().single().id
        )
        advanceUntilIdle()

        // Exact cache hit (space / backspace) emits synchronously at 0ms with 0 calls to searchDeferred
        val callsBeforeHit = deferredCalls
        emissions.clear()
        engine.search("how do we mak ") { emissions += it }
        assertEquals(1, emissions.size)
        assertEquals(2, emissions.first().count { it is SearchResult.WebSuggestion })
        advanceUntilIdle()
        assertEquals(callsBeforeHit, deferredCalls)
        assertTrue(recordedElapsed.all { it >= 0L })
    }

    @Test
    fun localAppHiddenAppContactAndEmptyResponseClearCarriedSuggestions() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val signalApp = appEntry("org.thoughtcrime.securesms", "Signal")
        val calendarApp = appEntry("com.example.calendar", "Calendar")
        var returnEmpty = false
        var returnContact = false

        val contactProvider = object : AsyncSearchProvider {
            override suspend fun search(query: String): List<SearchResult> =
                if (returnContact) listOf(SearchResult.ContactResult("c_1", "Howie", "555-0100"))
                else emptyList()
        }

        val onlineProvider = object : AsyncSearchProvider {
            override val isDeferredOnline: Boolean = true
            override fun peekImmediateDeferred(query: String, googleOnlyResult: Boolean): ImmediateDeferredPreview? =
                if (googleOnlyResult) ImmediateDeferredPreview(emptyList(), false, !returnEmpty) else null

            override suspend fun search(query: String): List<SearchResult> = emptyList()
            override suspend fun searchDeferred(
                query: String,
                matchedAppPackages: Set<String>,
                googleOnlyResult: Boolean
            ): List<SearchResult> {
                if (!googleOnlyResult || returnEmpty) return emptyList()
                return listOf(SearchResult.WebSuggestion("g1", "$query recipe"))
            }
        }

        val engine = CommandPaletteEngine(
            scope = this,
            asyncProviders = listOf(contactProvider, onlineProvider),
            appsProvider = { listOf(signalApp, calendarApp) },
            launchCountsProvider = { emptyMap() },
            hiddenAppsProvider = { setOf(signalApp.key.storageKey) },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            asyncDebounceMs = 0L
        )

        var latest: List<SearchResult> = emptyList()
        engine.search("howie") { latest = it }
        advanceUntilIdle()
        assertEquals(1, latest.count { it is SearchResult.WebSuggestion })

        // Local contact match clears carried-over suggestions when contact arrives
        returnContact = true
        engine.search("howie ") { latest = it }
        advanceUntilIdle()
        assertEquals(1, latest.count { it is SearchResult.ContactResult })
        assertEquals(0, latest.count { it is SearchResult.WebSuggestion })

        // Seed again, then matching visible local app clears immediately
        returnContact = false
        engine.search("calend") { latest = it }
        advanceUntilIdle()
        assertEquals(0, latest.count { it is SearchResult.WebSuggestion }) // matches Calendar app immediately

        // Seed with Google-only, then hidden app clears immediately
        engine.search("signa") { latest = it }
        advanceUntilIdle()
        assertEquals(0, latest.count { it is SearchResult.WebSuggestion })

        // Seed with Google-only, then empty online response clears carried-over stale suggestions
        engine.search("past") { latest = it }
        advanceUntilIdle()
        assertEquals(1, latest.count { it is SearchResult.WebSuggestion })

        returnEmpty = true
        engine.search("pasta") { latest = it }
        // Even before fetch finishes, willFetchOnline=false does not leave stale unmatched suggestions
        advanceUntilIdle()
        assertEquals(0, latest.count { it is SearchResult.WebSuggestion })

        // Seed again, cancel(), verify reopen starts clean
        returnEmpty = false
        engine.search("sushi") { latest = it }
        advanceUntilIdle()
        assertEquals(1, latest.count { it is SearchResult.WebSuggestion })

        engine.cancel()
        returnEmpty = true
        engine.search("sushi bar") { latest = it }
        assertEquals(0, latest.count { it is SearchResult.WebSuggestion })
    }

    @Test
    fun onlineFeaturesEnginePeekCacheHandlesExactPrefixTtlAndDisabledPref() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = makeStore()
        store.updatePrefs { it.copy(onlineFeaturesEnabled = true, onlineAnswersEnabled = true) }

        val engine = OnlineFeaturesEngine(app, store)
        val cachedItems = listOf(
            SearchResult.WebSuggestion("s1", "how do we make slime"),
            SearchResult.WebSuggestion("s2", "how do we make vinegar"),
            SearchResult.WebSuggestion("s3", "how do we make helium")
        )
        engine.putCachedGoogleSuggestionsForTests("how do we make", cachedItems)

        // Exact cache hit
        val exact = engine.peekCachedGoogleSuggestions("how do we make")
        assertTrue(exact.isExactHit)
        assertEquals(3, exact.suggestions.size)

        // Prefix-filtered lookup
        val prefix = engine.peekCachedGoogleSuggestions("how do we make s")
        assertFalse(prefix.isExactHit)
        assertEquals(listOf("how do we make slime"), prefix.suggestions.map { it.query })

        // Expired TTL entry ignored
        engine.putCachedGoogleSuggestionsForTests(
            query = "old query",
            suggestions = listOf(SearchResult.WebSuggestion("old1", "old query result")),
            timestampMs = System.currentTimeMillis() - (6L * 60L * 1000L)
        )
        val expired = engine.peekCachedGoogleSuggestions("old query")
        assertFalse(expired.isExactHit)
        assertTrue(expired.suggestions.isEmpty())

        // OnlinePaletteAsyncProvider returns exact cache hit immediately (0ms delay)
        val provider = OnlinePaletteAsyncProvider(engine, store)
        val preview = provider.peekImmediateDeferred("? how do we make", googleOnlyResult = true)
        assertTrue(preview?.isExactCacheHit == true)
        assertEquals(3, preview?.results?.size)

        val immediateFetch = provider.searchDeferred("? how do we make", emptySet(), googleOnlyResult = true, elapsedSinceKeystrokeMs = 0L)
        assertEquals(3, immediateFetch.size)

        // Disabled onlineAnswersEnabled blocks cache peek
        store.updatePrefs { it.copy(onlineAnswersEnabled = false) }
        assertNull(provider.peekImmediateDeferred("? how do we make", googleOnlyResult = true))
        val disabled = engine.peekCachedGoogleSuggestions("how do we make")
        assertFalse(disabled.isExactHit)
        assertTrue(disabled.suggestions.isEmpty())
    }
}
