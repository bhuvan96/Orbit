package com.orbit.launcher

import com.orbit.launcher.core.CustomAppBang
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.search.AppBangRegistry
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.SearchResult
import com.orbit.launcher.search.SlashCommandRegistry
import com.orbit.launcher.smartspace.CalendarEventItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommandPaletteQuickActionsTest {

    @Test
    fun settingResultAppearsOnThreeCharQueriesAndQuickToggleMutatesPrefs() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        var currentPrefs = OrbitPrefs(blurEnabled = false)

        val engine = CommandPaletteEngine(
            scope = scope,
            asyncProviders = emptyList(),
            appsProvider = { emptyList() },
            launchCountsProvider = { emptyMap() },
            prefsProvider = { currentPrefs },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher
        )

        var shortResults: List<SearchResult> = emptyList()
        engine.search("bl") { shortResults = it }
        assertTrue(shortResults.none { it is SearchResult.SettingResult })

        var results: List<SearchResult> = emptyList()
        engine.search("blur") { results = it }
        val settingHits = results.filterIsInstance<SearchResult.SettingResult>()
        assertTrue("Expected SettingResult for 'blur'", settingHits.isNotEmpty())
        val toggleHit = settingHits.firstOrNull { it.item.quickToggle != null }
        assertNotNull(toggleHit)
        assertEquals(false, toggleHit!!.toggleChecked)
        val updated = toggleHit.item.quickToggle!!.write(currentPrefs, true)
        assertTrue(updated.blurEnabled)
    }

    @Test
    fun calendarEventsMatchTitleAndLocationAndPrivateNotesStayExcluded() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val events = listOf(
            CalendarEventItem(1L, "Design Review", 2000L, 5000L, "Room B", null),
            CalendarEventItem(2L, "Lunch", 1000L, 3000L, "Blue Bottle", null)
        )
        val notes = listOf(
            QuickNote("pub", "Blue sky checklist", isTask = false, done = false, createdAtMs = 1L, isPrivate = false),
            QuickNote("priv", "Blue secret vault note", isTask = false, done = false, createdAtMs = 2L, isPrivate = true)
        )

        val engine = CommandPaletteEngine(
            scope = scope,
            asyncProviders = emptyList(),
            appsProvider = { emptyList() },
            launchCountsProvider = { emptyMap() },
            notesProvider = { notes },
            calendarEventsProvider = { events },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher
        )

        var titleHits: List<SearchResult> = emptyList()
        engine.search("design") { titleHits = it }
        assertTrue(titleHits.filterIsInstance<SearchResult.CalendarEventResult>().any { it.event.eventId == 1L })

        var locHits: List<SearchResult> = emptyList()
        engine.search("blue") { locHits = it }
        assertTrue(locHits.filterIsInstance<SearchResult.CalendarEventResult>().any { it.event.eventId == 2L })
        assertTrue(locHits.filterIsInstance<SearchResult.NoteResult>().none { it.note.isPrivate })
    }

    @Test
    fun customBangsOverrideBuiltInsSupportPlaceholdersRejectUnsafeSchemesAndSanitizeInBackup() {
        val customBangs = listOf(
            CustomAppBang(
                id = "c1",
                prefix = "yt",
                label = "Invidious",
                urlTemplate = "https://inv.example/search?q={q}"
            ),
            CustomAppBang(
                id = "c2",
                prefix = "doc",
                label = "Docs",
                urlTemplate = "https://docs.example/?s=%s"
            ),
            CustomAppBang(
                id = "c3",
                prefix = "bad",
                label = "Unsafe",
                urlTemplate = "javascript:alert(1)"
            )
        )

        val overridden = AppBangRegistry.match("yt lo-fi", customBangs)
        assertNotNull(overridden)
        assertEquals("Invidious", overridden!!.appTitle)
        assertTrue(overridden.targetUri.startsWith("https://inv.example/search?q="))

        val percentMatch = AppBangRegistry.match("!doc kotlin", customBangs)
        assertNotNull(percentMatch)
        assertEquals("https://docs.example/?s=kotlin", percentMatch!!.targetUri)

        assertNull(AppBangRegistry.match("bad test", customBangs))
        assertFalse(AppBangRegistry.isSafeBangUrlTemplate("javascript:alert(1)"))
        assertFalse(AppBangRegistry.isSafeBangUrlTemplate("content://com.secret/file"))
        assertTrue(AppBangRegistry.isSafeBangUrlTemplate("https://github.com/search?q={q}"))

        val encoded = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(customAppBangs = customBangs),
            layout = OrbitLayout(),
            notes = emptyList()
        )
        val decoded = OrbitBackupManager.decodeBackup(encoded)
        assertNotNull(decoded)
        assertEquals(2, decoded!!.prefs.customAppBangs.size)
        assertTrue(decoded.prefs.customAppBangs.none { it.prefix == "bad" })
    }

    @Test
    fun slashBangsCommandIsRegisteredAndMatches() {
        val hits = SlashCommandRegistry.match("/bangs", pageCount = 1, limit = 6)
            .filterIsInstance<SearchResult.SystemCommand>()
        assertTrue(hits.any { it.commandId == SlashCommandRegistry.CMD_MANAGE_BANGS })
    }
}
