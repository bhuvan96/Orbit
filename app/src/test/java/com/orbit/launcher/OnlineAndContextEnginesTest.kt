package com.orbit.launcher

import android.app.usage.UsageEvents
import com.orbit.launcher.core.AppDailyUsage
import com.orbit.launcher.core.CachedFxRates
import com.orbit.launcher.core.CachedWeatherSnapshot
import com.orbit.launcher.core.ContextModeEngine
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.GoogleSuggestParser
import com.orbit.launcher.core.OnlineCachePolicy
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.TextSnippet
import com.orbit.launcher.core.UsageAccessSource
import android.content.ComponentName
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.search.AppBangRegistry
import com.orbit.launcher.search.AsyncSearchProvider
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.ExpressionEngine
import com.orbit.launcher.search.ExpressionMatch
import com.orbit.launcher.search.InlineCompletionResolver
import com.orbit.launcher.search.SearchResult
import com.orbit.launcher.search.SuggestionTextFormatter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import com.orbit.launcher.smartspace.WeatherHeaderFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Calendar
import java.util.TimeZone

class OnlineAndContextEnginesTest {

    // ---- 1. App Bangs & Local Snippets ----

    @Test
    fun appBangsMatchZeroNetworkDeepLinks() {
        val yt = AppBangRegistry.match("yt lo-fi beats")
        assertNotNull(yt)
        assertEquals("yt", yt!!.bangId)
        assertTrue(yt.targetUri.contains("youtube.com/results"))
        assertTrue(yt.targetUri.contains("lo-fi"))

        val maps = AppBangRegistry.match("maps coffee near me")
        assertNotNull(maps)
        assertEquals("maps", maps!!.bangId)
        assertTrue(maps.targetUri.startsWith("geo:0,0?q="))

        val waPhone = AppBangRegistry.match("wa +1 415 555 0199")
        assertNotNull(waPhone)
        assertEquals("https://wa.me/14155550199", waPhone!!.targetUri)

        val waText = AppBangRegistry.match("wa running 5 min late")
        assertNotNull(waText)
        assertTrue(waText!!.targetUri.startsWith("https://api.whatsapp.com/send?text="))

        assertNull(AppBangRegistry.match("yt "))
        assertNull(AppBangRegistry.match("unknown bang query"))

        // Ambiguous English words require explicit `!` prefix so installed apps aren't hijacked
        assertNull(AppBangRegistry.match("ai chat"))
        assertNull(AppBangRegistry.match("map my run"))
        assertEquals("gpt", AppBangRegistry.match("!ai summarize this")?.bangId)
        assertEquals("maps", AppBangRegistry.match("!map coffee")?.bangId)

        // Spotify path segment encodes spaces as %20 instead of +
        val sp = AppBangRegistry.match("sp lo fi beats")
        assertNotNull(sp)
        assertEquals("https://open.spotify.com/search/lo%20fi%20beats", sp!!.targetUri)
    }

    @Test
    fun snippetMatchingRanksExactThenPrefix() {
        val snippets = listOf(
            TextSnippet("1", "email", "Work Email", "alex@company.com"),
            TextSnippet("2", "emailpersonal", "Personal Email", "alex@home.org"),
            TextSnippet("3", "zoom", "Zoom Room", "https://zoom.us/j/12345")
        )
        val exact = AppBangRegistry.matchSnippets(";email", snippets)
        assertEquals(2, exact.size)
        assertEquals("1", exact.first().id)

        val all = AppBangRegistry.matchSnippets(";", snippets)
        assertEquals(3, all.size)
    }

    // ---- 2. Extended Units, Relative Time & Live FX ----

    @Test
    fun extendedUnitsSpeedAreaCookingAndDurationConvertAccurately() {
        val speed = ExpressionEngine.evaluate("60 mph to km/h") as? ExpressionMatch.Answer
        assertNotNull(speed)
        assertTrue(speed!!.value.startsWith("96.56"))

        val area = ExpressionEngine.evaluate("1 acres to sqft") as? ExpressionMatch.Answer
        assertNotNull(area)
        assertTrue(area!!.value.startsWith("43,560") || area.value.startsWith("43560"))

        val cooking = ExpressionEngine.evaluate("2 cups to tbsp") as? ExpressionMatch.Answer
        assertNotNull(cooking)
        assertTrue(cooking!!.value.startsWith("32"))

        val duration = ExpressionEngine.evaluate("2.5 hr to min") as? ExpressionMatch.Answer
        assertNotNull(duration)
        assertTrue(duration!!.value.startsWith("150"))

        val ft2 = ExpressionEngine.evaluate("100 ft2 to m2") as? ExpressionMatch.Answer
        assertNotNull(ft2)
        assertTrue(ft2!!.value.startsWith("9.29"))

        val floz = ExpressionEngine.evaluate("8 fl oz to ml") as? ExpressionMatch.Answer
        assertNotNull(floz)
        assertTrue(floz!!.value.startsWith("236.5"))
    }

    @Test
    fun relativeTimePhrasesEvaluateDeterministically() {
        val zone = ZoneId.of("UTC")
        // Monday May 11, 2026 10:00 UTC
        val now = Instant.parse("2026-05-11T10:00:00Z")

        val forward = ExpressionEngine.evaluate("2h 30m from now", now = now, localZone = zone)
            as? ExpressionMatch.Answer
        assertNotNull(forward)
        assertTrue(forward!!.value.contains("12:30"))

        val past = ExpressionEngine.evaluate("45m ago", now = now, localZone = zone)
            as? ExpressionMatch.Answer
        assertNotNull(past)
        assertTrue(past!!.value.contains("9:15"))

        val nextFri = ExpressionEngine.evaluate("next friday", now = now, localZone = zone)
            as? ExpressionMatch.Answer
        assertNotNull(nextFri)
        assertTrue(nextFri!!.value.contains("Fri"))
        assertTrue(nextFri.detail.contains("4 days"))

        // Huge relative durations must never throw DateTimeException / ArithmeticException
        assertNull(ExpressionEngine.evaluate("999999999999h from now", now = now, localZone = zone))
        assertNull(ExpressionEngine.evaluate("9999999999999m ago", now = now, localZone = zone))
    }

    @Test
    fun cachedCurrencyConversionWorksOfflineOnceCached() {
        assertTrue(ExpressionEngine.isCurrencyQuery("100 usd to inr"))
        assertTrue(ExpressionEngine.isCurrencyQuery("$50 to eur"))
        assertFalse(ExpressionEngine.isCurrencyQuery("100 km to mi"))

        val fx = CachedFxRates(
            base = "USD",
            rates = mapOf("USD" to 1.0, "INR" to 83.5, "EUR" to 0.92),
            fetchedAtMs = 1_000_000L
        )
        val inr = ExpressionEngine.evaluate("100 usd to inr", fxRates = fx) as? ExpressionMatch.Answer
        assertNotNull(inr)
        assertEquals("8,350.00 INR", inr!!.value)

        val eur = ExpressionEngine.evaluate("$50 to eur", fxRates = fx) as? ExpressionMatch.Answer
        assertNotNull(eur)
        assertEquals("46.00 EUR", eur!!.value)

        // When no cache exists, currency evaluation cleanly returns null without throwing
        assertNull(ExpressionEngine.evaluate("100 usd to inr", fxRates = null))
    }

    // ---- 3. Event-Driven Context Modes ----

    @Test
    fun contextModesDefaultOffAndRespectIndividualToggles() {
        val tz = TimeZone.getTimeZone("UTC")
        val nightCal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.MAY, 11, 23, 15, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val activeMeeting = listOf(
            CalendarEventItem(
                eventId = 1L,
                title = "Design Sync",
                startMs = nightCal.timeInMillis - 5 * 60_000L,
                endMs = nightCal.timeInMillis + 25 * 60_000L,
                location = "",
                meetingLink = null
            )
        )

        // All toggles OFF by default -> zero automatic overrides
        val defaults = OrbitPrefs()
        val inactive = ContextModeEngine.evaluate(
            prefs = defaults,
            nowMs = nightCal.timeInMillis,
            audioConnected = true,
            calendarEvents = activeMeeting,
            timeZone = tz
        )
        assertFalse(inactive.audioCommuteActive)
        assertFalse(inactive.meetingWorkActive)
        assertFalse(inactive.windDownActive)
        assertEquals(FocusMode.ALL, inactive.effectiveFocusMode)
        assertFalse(inactive.effectiveAutoMonochrome)

        // Enable all 3 individual opt-in toggles
        val enabled = defaults.copy(
            contextAudioModeEnabled = true,
            contextMeetingModeEnabled = true,
            contextWindDownEnabled = true,
            windDownStartHour = 22,
            windDownEndHour = 6
        )
        val active = ContextModeEngine.evaluate(
            prefs = enabled,
            nowMs = nightCal.timeInMillis,
            audioConnected = true,
            calendarEvents = activeMeeting,
            timeZone = tz
        )
        assertTrue(active.audioCommuteActive)
        assertTrue(active.meetingWorkActive)
        assertTrue(active.windDownActive)
        assertEquals(FocusMode.WORK, active.effectiveFocusMode)
        assertTrue(active.effectiveAutoMonochrome)
        assertTrue(active.strictMindfulPause)

        // Manual FocusMode takes precedence over Meeting auto-Work
        val manualPersonal = ContextModeEngine.evaluate(
            prefs = enabled.copy(focusMode = FocusMode.PERSONAL),
            nowMs = nightCal.timeInMillis,
            audioConnected = false,
            calendarEvents = activeMeeting,
            timeZone = tz
        )
        assertEquals(FocusMode.PERSONAL, manualPersonal.effectiveFocusMode)

        // All-day calendar event (24h) must NOT trigger Meeting Mode
        val allDayEvent = listOf(
            CalendarEventItem(
                eventId = 2L,
                title = "Bank Holiday",
                startMs = nightCal.timeInMillis - 12 * 3_600_000L,
                endMs = nightCal.timeInMillis + 12 * 3_600_000L,
                location = "",
                meetingLink = null
            )
        )
        val allDayEval = ContextModeEngine.evaluate(
            prefs = enabled.copy(contextWindDownEnabled = false),
            nowMs = nightCal.timeInMillis,
            audioConnected = false,
            calendarEvents = allDayEvent,
            timeZone = tz
        )
        assertFalse(allDayEval.meetingWorkActive)
        assertEquals(FocusMode.ALL, allDayEval.effectiveFocusMode)
    }

    @Test
    fun windDownWindowHandlesOvernightWrapAndBoundaryMath() {
        assertTrue(ContextModeEngine.isHourInWindow(22, 22, 6))
        assertTrue(ContextModeEngine.isHourInWindow(2, 22, 6))
        assertFalse(ContextModeEngine.isHourInWindow(6, 22, 6))
        assertFalse(ContextModeEngine.isHourInWindow(14, 22, 6))

        val tz = TimeZone.getTimeZone("UTC")
        val at2100 = Calendar.getInstance(tz).apply {
            set(2026, Calendar.MAY, 11, 21, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val next = ContextModeEngine.nextWindDownBoundaryMs(
            prefs = OrbitPrefs(contextWindDownEnabled = true, windDownStartHour = 22, windDownEndHour = 6),
            nowMs = at2100,
            timeZone = tz
        )
        assertNotNull(next)
        assertEquals(at2100 + 60 * 60_000L, next!!)
    }

    // ---- 4. Smartspace Quiet Digest, Pinned Note & Weather Card ----

    @Test
    fun smartspaceFiltersQuietDigestAndRendersPinnedNoteAndOptInWeather() {
        val now = 1_700_000_000_000L
        val prefs = OrbitPrefs(
            digestOnlyPackages = setOf("com.promo.shop"),
            onlineFeaturesEnabled = true,
            onlineWeatherEnabled = true,
            weatherUseFahrenheit = false
        )
        val notifs = listOf(
            ActiveNotificationItem(
                key = "k_promo",
                packageName = "com.promo.shop",
                appLabel = "PromoShop",
                title = "50% Off Flash Sale",
                text = "Tap now!",
                postTimeMs = now - 1000L,
                priority = NotificationPriority.COMMUNICATION,
                contentIntent = null
            ),
            ActiveNotificationItem(
                key = "k_msg",
                packageName = "com.chat.app",
                appLabel = "Chat",
                title = "Alex",
                text = "Are we still on for lunch?",
                postTimeMs = now - 500L,
                priority = NotificationPriority.COMMUNICATION,
                contentIntent = null,
                canReply = true
            )
        )
        val notes = listOf(
            QuickNote(id = "n_priv", text = "Secret PIN", isTask = false, createdAtMs = now, pinned = true, isPrivate = true),
            QuickNote(id = "n_pin", text = "Pick up groceries", isTask = true, createdAtMs = now, pinned = true, isPrivate = false)
        )
        val weather = CachedWeatherSnapshot(
            locationLabel = "Seattle",
            temperatureC = 18.0,
            apparentTempC = 17.0,
            weatherCode = 2,
            precipitationProbPct = 35,
            usAqi = 28,
            isDay = true,
            lat = 47.61,
            lon = -122.33,
            fetchedAtMs = now - 60_000L
        )

        val cards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(notifications = notifs),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            quickNotes = notes,
            weatherSnapshot = weather
        )

        // Promo package excluded from Smartspace
        assertTrue(cards.none { it is SmartspaceCard.LiveNotificationCard && it.packageName == "com.promo.shop" })
        // Chat notification retained with canReply = true
        val chatCard = cards.filterIsInstance<SmartspaceCard.LiveNotificationCard>().firstOrNull()
        assertNotNull(chatCard)
        assertTrue(chatCard!!.canReply)

        // Pinned note card shows ONLY the non-private pinned note
        val pinnedCard = cards.filterIsInstance<SmartspaceCard.PinnedNoteCard>().firstOrNull()
        assertNotNull(pinnedCard)
        assertEquals("n_pin", pinnedCard!!.noteId)
        assertEquals("Pick up groceries", pinnedCard.text)

        // Weather card shown because onlineFeaturesEnabled && onlineWeatherEnabled
        val weatherCard = cards.filterIsInstance<SmartspaceCard.WeatherCard>().firstOrNull()
        assertNotNull(weatherCard)
        assertTrue(weatherCard!!.temperatureLabel.contains("18°C"))

        // Turning master online toggle OFF hides WeatherCard immediately
        val offlineCards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs.copy(onlineFeaturesEnabled = false),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            quickNotes = emptyList(),
            weatherSnapshot = weather
        )
        assertTrue(offlineCards.none { it is SmartspaceCard.WeatherCard })

        // Stale weather (>6h old) is suppressed, and photo-only pinned note still renders
        val staleWeather = weather.copy(fetchedAtMs = now - (7L * 3_600_000L))
        val photoOnlyNote = QuickNote(
            id = "n_photo",
            text = "",
            isTask = false,
            createdAtMs = now,
            pinned = true,
            isPrivate = false,
            attachmentPaths = listOf("receipt.jpg")
        )
        val staleAndPhotoCards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            quickNotes = listOf(photoOnlyNote),
            weatherSnapshot = staleWeather
        )
        assertTrue(staleAndPhotoCards.none { it is SmartspaceCard.WeatherCard })
        val photoCard = staleAndPhotoCards.filterIsInstance<SmartspaceCard.PinnedNoteCard>().firstOrNull()
        assertNotNull(photoCard)
        assertEquals("Pinned photo note", photoCard!!.text)
    }

    // ---- 5. Tonight Snooze Math ----

    @Test
    fun tonightSnoozeTargets8PmOrNextMorning9Am() {
        val tz = TimeZone.getTimeZone("UTC")
        val afternoon = Calendar.getInstance(tz).apply {
            set(2026, Calendar.MAY, 11, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        // 14:00 -> 20:00 = 6 hours
        assertEquals(6L * 60L * 60L * 1000L, OrbitNotificationListener.computeTonightSnoozeMs(afternoon, tz))

        val lateNight = Calendar.getInstance(tz).apply {
            set(2026, Calendar.MAY, 11, 22, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        // 22:00 -> 09:00 next day = 11 hours
        assertEquals(11L * 60L * 60L * 1000L, OrbitNotificationListener.computeTonightSnoozeMs(lateNight, tz))
    }

    // ---- 6. Online Cache Policy & Privacy Gate ----

    @Test
    fun onlineCachePolicyEnforcesTtlBackoffRoundingAndOptInGate() {
        assertEquals(47.61, OnlineCachePolicy.roundCoarseCoordinate(47.60921), 0.0001)
        assertEquals(-122.33, OnlineCachePolicy.roundCoarseCoordinate(-122.33284), 0.0001)

        val now = 10_000_000L
        val freshWeather = CachedWeatherSnapshot(
            locationLabel = "Seattle",
            temperatureC = 18.0,
            apparentTempC = 17.0,
            weatherCode = 0,
            precipitationProbPct = 0,
            usAqi = null,
            isDay = true,
            lat = 47.61,
            lon = -122.33,
            fetchedAtMs = now - 10 * 60_000L
        )
        val staleWeather = freshWeather.copy(fetchedAtMs = now - 46 * 60_000L)
        assertFalse(OnlineCachePolicy.isWeatherStale(freshWeather, now))
        assertTrue(OnlineCachePolicy.isWeatherStale(staleWeather, now))

        val freshFx = CachedFxRates(base = "USD", rates = mapOf("EUR" to 0.9), fetchedAtMs = now - 2 * 3_600_000L)
        val staleFx = freshFx.copy(fetchedAtMs = now - 7 * 3_600_000L)
        assertFalse(OnlineCachePolicy.isFxStale(freshFx, now))
        assertTrue(OnlineCachePolicy.isFxStale(staleFx, now))

        assertTrue(OnlineCachePolicy.isInBackoff(now - 2 * 60_000L, now))
        assertFalse(OnlineCachePolicy.isInBackoff(now - 11 * 60_000L, now))

        // Master switch defaults OFF -> network strictly denied
        assertFalse(OnlineCachePolicy.canPerformNetworkCall(OrbitPrefs(), networkAvailable = true, featureToggleEnabled = true))
        assertTrue(OnlineCachePolicy.canPerformNetworkCall(OrbitPrefs(onlineFeaturesEnabled = true), networkAvailable = true, featureToggleEnabled = true))
        assertFalse(OnlineCachePolicy.canPerformNetworkCall(OrbitPrefs(onlineFeaturesEnabled = true), networkAvailable = false, featureToggleEnabled = true))

        // Next-6h precipitation reads from current local hour, NOT 00:00..05:00
        val times = (0..23).map { h -> String.format("2026-05-11T%02d:00", h) }
        val precip = (0..23).map { h ->
            when (h) {
                2 -> 95 // early morning rain already passed
                16 -> 72 // rain 2 hours from 14:15
                else -> 10
            }
        }
        assertEquals(72, OnlineCachePolicy.computeNext6HourMaxPrecip("2026-05-11T14:15", times, precip))
    }

    // ---- 7. Backup Round-Trip & Usage Formatting ----

    @Test
    fun backupRoundTripPreservesSnippetsDigestAndSinglePinnedInvariant() {
        val now = 1_700_000_000_000L
        val prefs = OrbitPrefs(
            digestOnlyPackages = setOf("com.promo.app", "  "),
            hiddenApps = setOf("com.secret/Main@0"),
            manualWeatherLat = 120.0, // invalid out-of-range coordinate
            manualWeatherLon = -220.0,
            contextWindDownEnabled = true,
            windDownStartHour = 23,
            windDownEndHour = 7
        )
        val notes = listOf(
            QuickNote(id = "p1", text = "Secret", isTask = false, createdAtMs = now, pinned = true, isPrivate = true),
            QuickNote(id = "n1", text = "First pin", isTask = true, createdAtMs = now, pinned = true, isPrivate = false),
            QuickNote(id = "n2", text = "Second pin", isTask = false, createdAtMs = now, pinned = true, isPrivate = false)
        )
        val snippets = listOf(
            TextSnippet("s1", ";Zoom", "My Zoom", "https://zoom.us/j/1"),
            TextSnippet("s1", ";Addr", "Duplicate ID", "123 Main St")
        )

        // Default plaintext backup MUST exclude private vault notes and hiddenApps
        val defaultEncoded = OrbitBackupManager.encodeBackup(prefs, OrbitLayout(), notes, snippets)
        val defaultDecoded = OrbitBackupManager.decodeBackup(defaultEncoded)
        assertNotNull(defaultDecoded)
        assertTrue(defaultDecoded!!.prefs.hiddenApps.isEmpty())
        assertTrue(defaultDecoded.notes.none { it.isPrivate })
        assertNull(defaultDecoded.prefs.manualWeatherLat)
        assertNull(defaultDecoded.prefs.manualWeatherLon)
        assertEquals(2, defaultDecoded.snippets.size)
        assertTrue(defaultDecoded.snippets[0].id != defaultDecoded.snippets[1].id)

        // Explicit opt-in includePrivateVault still enforces private note can never be pinned
        val encoded = OrbitBackupManager.encodeBackup(
            prefs,
            OrbitLayout(),
            notes,
            snippets,
            includePrivateVault = true
        )
        val decoded = OrbitBackupManager.decodeBackup(encoded)
        assertNotNull(decoded)
        assertEquals(setOf("com.promo.app"), decoded!!.prefs.digestOnlyPackages)
        assertEquals(setOf("com.secret/Main@0"), decoded.prefs.hiddenApps)
        assertEquals("zoom", decoded.snippets.first().trigger)

        // Private note must never be pinned, and at most one non-private note stays pinned
        assertFalse(decoded.notes.first { it.id == "p1" }.pinned)
        assertEquals(1, decoded.notes.count { it.pinned })
        assertTrue(decoded.notes.first { it.id == "n1" }.pinned)
        assertFalse(decoded.notes.first { it.id == "n2" }.pinned)
    }

    @Test
    fun usageAccessFormatterAndMultiActivityAccumulatorWorkAccurately() {
        assertEquals(
            "Used 42m today • 9 opens",
            UsageAccessSource.formatDailyUsage(AppDailyUsage("com.app", 42 * 60_000L, 9))
        )
        assertEquals(
            "Used 1h 15m today • 1 open",
            UsageAccessSource.formatDailyUsage(AppDailyUsage("com.app", 75 * 60_000L, 1))
        )
        assertEquals(
            "Used 0m today",
            UsageAccessSource.formatDailyUsage(AppDailyUsage("com.app", 0L, 0))
        )

        // Multi-activity navigation: ActA resumes -> ActB resumes -> ActA pauses -> ActB pauses 5m later
        val acc = UsageAccessSource.DailyUsageAccumulator()
        val t0 = 1_000_000L
        acc.onEvent(UsageEvents.Event.ACTIVITY_RESUMED, "com.app.FeedActivity", t0)
        acc.onEvent(UsageEvents.Event.ACTIVITY_RESUMED, "com.app.DetailActivity", t0 + 10_000L)
        acc.onEvent(UsageEvents.Event.ACTIVITY_PAUSED, "com.app.FeedActivity", t0 + 10_500L)
        acc.onEvent(UsageEvents.Event.ACTIVITY_PAUSED, "com.app.DetailActivity", t0 + 310_000L)
        val usage = acc.finish("com.app", nowMs = t0 + 400_000L)
        assertEquals(310_000L, usage.totalForegroundMs)
        assertEquals(1, usage.openCount)
    }

    // ---- 8. Google Search Suggestions & ? <Prompt> ----

    @Test
    fun googleSuggestParserExtractsQueriesEntitiesNavigationAndCalc() {
        val sampleJson = """
            [
              "best pizza",
              ["best pizza", "best pizza near me", "https://www.seriouseats.com/", "best pizza dough", "= 42", "best pizza nyc"],
              ["", "", "Serious Eats", "", "", ""],
              [],
              {
                "google:suggesttype": ["QUERY", "QUERY", "NAVIGATION", "ENTITY", "CALCULATOR", "QUERY"],
                "google:suggestdetail": [{}, {}, {}, {"t": "Neapolitan Pizza", "a": "Italian dish"}, {}, {}]
              }
            ]
        """.trimIndent()

        val results = GoogleSuggestParser.parse(sampleJson, originalQuery = "best pizza", limit = 5)
        // Verbatim "best pizza" is deduplicated; remaining 5 items are preserved cleanly
        assertEquals(5, results.size)
        assertEquals("best pizza near me", results[0].query)
        assertNull(results[0].url)
        assertEquals("Serious Eats", results[1].query)
        assertEquals("https://www.seriouseats.com/", results[1].url)
        assertEquals("seriouseats.com", results[1].subtitle)
        assertEquals("Neapolitan Pizza", results[2].query)
        assertEquals("Italian dish", results[2].subtitle)
        assertEquals("42", results[3].query)
        assertTrue(results[3].isDirectAnswer)
        assertEquals("best pizza nyc", results[4].query)

        // Malformed payload never throws
        assertTrue(GoogleSuggestParser.parse("not-json", "test").isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun commandPaletteRoutesQuestionPrefixAndGoogleOnlySuggestions() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var lastGoogleOnlyFlag: Boolean? = null
        val contactProvider = object : AsyncSearchProvider {
            override suspend fun search(query: String): List<SearchResult> {
                return if (query.equals("john", ignoreCase = true)) {
                    listOf(SearchResult.ContactResult("c_john", "John Doe", "555-0100"))
                } else {
                    emptyList()
                }
            }
        }
        val deferredOnline = object : AsyncSearchProvider {
            override val isDeferredOnline: Boolean = true
            override suspend fun search(query: String): List<SearchResult> = emptyList()
            override suspend fun searchDeferred(
                query: String,
                matchedAppPackages: Set<String>,
                googleOnlyResult: Boolean
            ): List<SearchResult> {
                lastGoogleOnlyFlag = googleOnlyResult
                val trimmed = query.trim()
                return when {
                    trimmed.startsWith("?") -> listOf(
                        SearchResult.WebSuggestion("gsug_1", "tesla stock"),
                        SearchResult.WebSuggestion("gsug_2", "tesla news")
                    )
                    googleOnlyResult && trimmed.length >= 4 -> (1..6).map { i ->
                        SearchResult.WebSuggestion("gsug_$i", "$trimmed suggestion $i")
                    }
                    else -> emptyList()
                }
            }
        }

        val engine = CommandPaletteEngine(
            scope = this,
            asyncProviders = listOf(contactProvider, deferredOnline),
            appsProvider = { emptyList() },
            launchCountsProvider = { emptyMap() },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            asyncDebounceMs = 0L
        )

        // 1. `? tesla` strips `?`, prioritizes Google Search, and attaches Google suggestions
        var latest: List<SearchResult> = emptyList()
        engine.search("? tesla") { latest = it }
        assertEquals(1, latest.size)
        val primaryQ = latest.first() as SearchResult.WebSearch
        assertEquals("tesla", primaryQ.query)
        assertTrue(primaryQ.prioritized)
        advanceUntilIdle()
        assertEquals(3, latest.size)
        assertEquals(2, latest.count { it is SearchResult.WebSuggestion })

        // 2. Plain 4+ char query with NO local/contact hits -> googleOnlyResult = true, up to 5 suggestions
        lastGoogleOnlyFlag = null
        engine.search("sourdough") { latest = it }
        advanceUntilIdle()
        assertEquals(true, lastGoogleOnlyFlag)
        assertEquals(1, latest.count { it is SearchResult.WebSearch })
        assertEquals(CommandPaletteEngine.MAX_WEB_SUGGESTIONS, latest.count { it is SearchResult.WebSuggestion })

        // 3. Plain 4+ char query where a local Contact matches -> googleOnlyResult = false, NO Google suggestions
        lastGoogleOnlyFlag = null
        engine.search("john") { latest = it }
        advanceUntilIdle()
        assertEquals(false, lastGoogleOnlyFlag)
        assertEquals(1, latest.count { it is SearchResult.ContactResult })
        assertEquals(0, latest.count { it is SearchResult.WebSuggestion })
    }

    @Test
    fun inlineCompletionResolverMatchesAppPrefixGoogleSuggestionsAndCarryOver() {
        val doorDash = AppEntry(
            key = AppKey("com.dd.doordash", "MainActivity", 0L),
            label = "DoorDash",
            normalizedLabel = "doordash",
            initials = "dd",
            packageTokens = listOf("dd", "doordash"),
            componentName = ComponentName("com.dd.doordash", "MainActivity"),
            user = null,
            profile = ProfileKind.PERSONAL
        )
        val appResults = listOf(SearchResult.AppResult("app_dd", doorDash, score = 100))

        // Typing "doo" with DoorDash as first app -> greyed-out suffix "rDash"
        assertEquals("rDash", InlineCompletionResolver.resolveSuffix("doo", appResults))
        // Exact full match -> no suffix needed
        assertNull(InlineCompletionResolver.resolveSuffix("doordash", appResults))
        // Non-prefix initials match ("dd") -> no misleading ghost letters
        assertNull(InlineCompletionResolver.resolveSuffix("dd", appResults))

        // Google suggestions (both plain and `? ` prefix)
        val suggestions = listOf(
            SearchResult.WebSearch("web_best", "best piz"),
            SearchResult.WebSuggestion("gsug_1", "best pizza near me")
        )
        assertEquals("za near me", InlineCompletionResolver.resolveSuffix("best piz", suggestions))
        assertEquals("za near me", InlineCompletionResolver.resolveSuffix("? best piz", suggestions))

        // Seamless carry-over while async refreshes after typing next letter
        assertEquals(
            "a near me",
            InlineCompletionResolver.resolveSuffix(
                rawInput = "best pizz",
                results = listOf(SearchResult.WebSearch("web_best2", "best pizz")),
                previousFullCompletion = "best pizza near me"
            )
        )
        // Divergent keystroke clears carry-over immediately
        assertNull(
            InlineCompletionResolver.resolveSuffix(
                rawInput = "best pix",
                results = listOf(SearchResult.WebSearch("web_best3", "best pix")),
                previousFullCompletion = "best pizza near me"
            )
        )

        // Snippet prefix completion
        val snippets = listOf(SearchResult.SnippetResult("snip_1", TextSnippet("1", "zoom", "Zoom", "https://zoom.us")))
        assertEquals("om", InlineCompletionResolver.resolveSuffix(";zo", snippets))

        // Suggestion fill preserves explicit ? and g prefixes
        assertEquals("? best pizza near me", InlineCompletionResolver.formatFilledSuggestion("? best piz", "best pizza near me"))
        assertEquals("g best pizza near me", InlineCompletionResolver.formatFilledSuggestion("g best piz", "best pizza near me"))
        assertEquals("best pizza near me", InlineCompletionResolver.formatFilledSuggestion("best piz", "best pizza near me"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun hiddenPrivateVaultAppsNeverTriggerAutoGoogleSuggestAndGPrefixMatchesQuestionPrefix() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val signalApp = AppEntry(
            key = AppKey("org.thoughtcrime.securesms", "RoutingActivity", 0L),
            label = "Signal",
            normalizedLabel = "signal",
            initials = "s",
            packageTokens = listOf("thoughtcrime", "securesms"),
            componentName = ComponentName("org.thoughtcrime.securesms", "RoutingActivity"),
            user = null,
            profile = ProfileKind.PERSONAL
        )
        val doorDashApp = AppEntry(
            key = AppKey("com.dd.doordash", "MainActivity", 0L),
            label = "DoorDash",
            normalizedLabel = "doordash",
            initials = "dd",
            packageTokens = listOf("dd", "doordash"),
            componentName = ComponentName("com.dd.doordash", "MainActivity"),
            user = null,
            profile = ProfileKind.PERSONAL
        )
        var lastGoogleOnlyFlag: Boolean? = null
        val deferredOnline = object : AsyncSearchProvider {
            override val isDeferredOnline: Boolean = true
            override suspend fun search(query: String): List<SearchResult> = emptyList()
            override suspend fun searchDeferred(
                query: String,
                matchedAppPackages: Set<String>,
                googleOnlyResult: Boolean
            ): List<SearchResult> {
                lastGoogleOnlyFlag = googleOnlyResult
                val trimmed = query.trim()
                return when {
                    trimmed.startsWith("g ", ignoreCase = true) -> listOf(
                        SearchResult.WebSuggestion("gsug_g1", "doordash promo")
                    )
                    googleOnlyResult && trimmed.length >= 4 -> listOf(
                        SearchResult.WebSuggestion("gsug_auto", "$trimmed leaked")
                    )
                    else -> emptyList()
                }
            }
        }

        val engine = CommandPaletteEngine(
            scope = this,
            asyncProviders = listOf(deferredOnline),
            appsProvider = { listOf(signalApp, doorDashApp) },
            launchCountsProvider = { emptyMap() },
            hiddenAppsProvider = { setOf(signalApp.key.storageKey) },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            asyncDebounceMs = 0L
        )

        // 1. Typing hidden app name ("signal") must NOT trigger auto Google Suggest
        var latest: List<SearchResult> = emptyList()
        engine.search("signal") { latest = it }
        advanceUntilIdle()
        assertEquals(false, lastGoogleOnlyFlag)
        assertEquals(0, latest.count { it is SearchResult.AppResult })
        assertEquals(0, latest.count { it is SearchResult.WebSuggestion })

        // 2. Explicit `g doordash` skips local DoorDash app and runs strictly as prioritized Google Search + suggestions
        engine.search("g doordash") { latest = it }
        assertEquals(1, latest.size)
        val primaryG = latest.first() as SearchResult.WebSearch
        assertEquals("doordash", primaryG.query)
        assertTrue(primaryG.prioritized)
        advanceUntilIdle()
        assertEquals(0, latest.count { it is SearchResult.AppResult })
        assertEquals(1, latest.count { it is SearchResult.WebSuggestion })
    }

    @Test
    fun suggestFailureBackoffTriggersAfterConsecutiveFailuresAndExpires() {
        val t0 = 1_000_000L
        assertFalse(OnlineCachePolicy.isSuggestInBackoff(0, 0L, t0))
        // Single transient failure does not trip the circuit breaker
        assertFalse(OnlineCachePolicy.isSuggestInBackoff(1, t0, t0 + 5_000L))
        // Two consecutive failures trip backoff for 45 seconds
        assertTrue(OnlineCachePolicy.isSuggestInBackoff(2, t0, t0 + 10_000L))
        assertTrue(OnlineCachePolicy.isSuggestInBackoff(3, t0, t0 + OnlineCachePolicy.SUGGEST_FAILURE_BACKOFF_MS - 1L))
        // Expires cleanly once 45 seconds have elapsed
        assertFalse(OnlineCachePolicy.isSuggestInBackoff(2, t0, t0 + OnlineCachePolicy.SUGGEST_FAILURE_BACKOFF_MS))
    }

    @Test
    fun weatherHeaderFormatterOmitsCityNearbyAndAqiAndKeepsRainChance() {
        assertEquals(
            "72°F • Clear",
            WeatherHeaderFormatter.format("72°F", "Clear", "Nearby")
        )
        assertEquals(
            "68°F • Light Rain • Rain 40%",
            WeatherHeaderFormatter.format("68°F", "Light Rain", "Nearby • Rain 40% • AQI 28")
        )
        assertEquals(
            "74°F • Partly Cloudy • Rain 20%",
            WeatherHeaderFormatter.format("74°F", "Partly Cloudy", "Austin • Rain 20%")
        )
        assertEquals(
            "61°F • Cloudy",
            WeatherHeaderFormatter.format("61°F", "Cloudy", "Seattle • AQI 42")
        )
    }

    @Test
    fun suggestionTextFormatterHighlightsTypedPrefixCleanly() {
        val full = "what is the delivery protection act california"
        assertEquals(
            "what is the delivery protection act".length,
            SuggestionTextFormatter.prefixMatchLength("what is the delivery protection act", full)
        )
        assertEquals(
            "what is the delivery protection act".length,
            SuggestionTextFormatter.prefixMatchLength("? what is the delivery protection act", full)
        )
        assertEquals(
            "what is the delivery protection act".length,
            SuggestionTextFormatter.prefixMatchLength("g what is the delivery protection act", full)
        )
        // Rephrased suggestion ("what does...") does not mis-highlight
        assertEquals(
            0,
            SuggestionTextFormatter.prefixMatchLength(
                "what is the delivery protection act",
                "what does the delivery protection act cover"
            )
        )
        // Exact match returns 0 so entire text renders uniformly
        assertEquals(0, SuggestionTextFormatter.prefixMatchLength(full, full))
    }
}
