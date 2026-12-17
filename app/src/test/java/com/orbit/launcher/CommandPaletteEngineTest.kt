package com.orbit.launcher

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.search.AppSearchRanker
import com.orbit.launcher.search.AsyncSearchProvider
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.ContactMatcher
import com.orbit.launcher.search.NotificationGrouper
import com.orbit.launcher.search.RawContact
import com.orbit.launcher.search.SearchResult
import com.orbit.launcher.search.SystemCommands
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.OrbitNotificationListener
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommandPaletteEngineTest {

    private fun app(pkg: String, cls: String, label: String): AppEntry {
        val norm = label.lowercase()
        val initials = norm.split(' ').filter { it.isNotEmpty() }.map { it.first() }.joinToString("")
        return AppEntry(
            key = AppKey(pkg, cls, 0L),
            label = label,
            normalizedLabel = norm,
            initials = initials,
            packageTokens = pkg.split('.'),
            componentName = ComponentName(pkg, cls),
            user = null,
            profile = ProfileKind.PERSONAL
        )
    }

    @Test
    fun rankingHierarchyHiddenExclusionAndAliases() {
        val cal = app("com.google.android.calendar", "Launch", "Google Calendar")
        val calc = app("com.google.android.calculator", "Calc", "Calculator")
        val cam = app("com.google.android.camera", "Cam", "Camera")
        val hidden = app("com.secret.vault", "Main", "Camera Vault")

        val acronym = AppSearchRanker.rank(listOf(calc, cal, cam), "gc", emptyMap())
        assertEquals("Google Calendar", acronym.first().entry.label)

        val freqBoosted = AppSearchRanker.rank(
            apps = listOf(calc, cam),
            query = "ca",
            launchCounts = mapOf(cam.key.storageKey to 35)
        )
        assertEquals("Camera", freqBoosted.first().entry.label)

        val withHidden = AppSearchRanker.rank(
            apps = listOf(cam, hidden),
            query = "cam",
            launchCounts = emptyMap(),
            hiddenApps = setOf(hidden.key.storageKey)
        )
        assertEquals(1, withHidden.size)
        assertEquals("Camera", withHidden.first().entry.label)

        val byAlias = AppSearchRanker.rank(
            apps = listOf(calc, cam),
            query = "snap",
            launchCounts = emptyMap(),
            aliases = mapOf(cam.key.storageKey to "snap")
        )
        assertEquals("Camera", byAlias.first().entry.label)

        val byFuzzy = AppSearchRanker.rank(listOf(calc), "cltr", emptyMap())
        assertEquals("Calculator", byFuzzy.first().entry.label)
    }

    @Test
    fun quickCaptureSystemCommandsAndSavedNotes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val notes = listOf(
            QuickNote("n1", "Buy coffee beans", isTask = true, done = false, createdAtMs = 1L),
            QuickNote("n2", "Dentist at 4pm", isTask = false, done = false, createdAtMs = 2L)
        )
        val hiddenApp = app("com.hidden.app", "Main", "Hidden")
        val visibleApp = app("com.visible.app", "Main", "Visible")

        val engine = CommandPaletteEngine(
            scope = scope,
            asyncProviders = emptyList(),
            appsProvider = { listOf(hiddenApp, visibleApp) },
            launchCountsProvider = { emptyMap() },
            hiddenAppsProvider = { setOf(hiddenApp.key.storageKey) },
            notesProvider = { notes },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher
        )

        var out: List<SearchResult> = emptyList()
        engine.search("") { out = it }
        assertEquals(1, out.size)
        assertEquals("Visible", (out.first() as SearchResult.AppResult).entry.label)

        engine.search("t Call Alex") { out = it }
        assertTrue(out.any { it is SearchResult.QuickCaptureAction && it.isTask && it.text == "Call Alex" })

        engine.search("n   ") { out = it }
        assertTrue(out.none { it is SearchResult.QuickCaptureAction })

        engine.search("coffee") { out = it }
        assertTrue(out.any { it is SearchResult.NoteResult && it.note.id == "n1" })

        engine.search("wifi") { out = it }
        assertTrue(out.any { it is SearchResult.SystemCommand && it.commandId == "wifi" })
    }

    @Test
    fun emptySearchReturnsFourRecencyOrderedAppsWithBackfill() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val a1 = app("com.a1", "Main", "Alpha")
        val a2 = app("com.a2", "Main", "Beta")
        val a3 = app("com.a3", "Main", "Gamma")
        val a4 = app("com.a4", "Main", "Delta")
        val a5 = app("com.a5", "Main", "Epsilon")
        val hidden = app("com.hidden", "Main", "Secret")

        val engine = CommandPaletteEngine(
            scope = scope,
            asyncProviders = emptyList(),
            appsProvider = { listOf(a1, a2, a3, a4, a5, hidden) },
            launchCountsProvider = {
                mapOf(
                    a5.key.storageKey to 25,
                    a2.key.storageKey to 10
                )
            },
            recentLaunchesProvider = {
                listOf(a4.key.storageKey, hidden.key.storageKey, a1.key.storageKey)
            },
            hiddenAppsProvider = { setOf(hidden.key.storageKey) },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher
        )

        var out: List<SearchResult> = emptyList()
        engine.search("") { out = it }
        val labels = out.filterIsInstance<SearchResult.AppResult>().map { it.entry.label }
        // First 2 are visible recents (Delta, Alpha), skipping hidden; remaining 2 backfilled by count (Epsilon, Beta)
        assertEquals(listOf("Delta", "Alpha", "Epsilon", "Beta"), labels)
    }

    @Test
    fun weakFuzzyMatchesSuppressedWhenFourStrongMatchesExistAndNotificationCarriesPackage() {
        val strong1 = app("com.d1", "Main", "DoorDash")
        val strong2 = app("com.d2", "Main", "Doodle")
        val strong3 = app("com.d3", "Main", "Doors")
        val strong4 = app("com.d4", "Main", "Doom")
        val weakFuzzy = app("com.w1", "Main", "Discord Orbit")

        val suppressed = AppSearchRanker.rank(
            apps = listOf(strong1, strong2, strong3, strong4, weakFuzzy),
            query = "doo",
            launchCounts = emptyMap()
        )
        assertEquals(4, suppressed.size)
        assertTrue(suppressed.none { it.entry.label == "Discord Orbit" })

        val keptWhenSparse = AppSearchRanker.rank(
            apps = listOf(strong1, weakFuzzy),
            query = "doo",
            launchCounts = emptyMap()
        )
        assertEquals(listOf("DoorDash", "Discord Orbit"), keptWhenSparse.map { it.entry.label })

        val notif = SearchResult.NotificationResult(
            id = "n1",
            packageName = "com.dd.doordash",
            title = "Unwrap deal number six",
            subtitle = "DoorDash",
            contentIntent = null
        )
        assertEquals("com.dd.doordash", notif.packageName)
    }

    @Test
    fun googleWebSearchFallbackAndPrefixPriority() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val googleApp = app("com.google", "Main", "Google")

        val engine = CommandPaletteEngine(
            scope = scope,
            asyncProviders = emptyList(),
            appsProvider = { listOf(googleApp) },
            launchCountsProvider = { emptyMap() },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher
        )

        var out: List<SearchResult> = emptyList()

        // Normal query includes WebSearch fallback
        engine.search("weather in boston") { out = it }
        val fallback = out.filterIsInstance<SearchResult.WebSearch>().single()
        assertEquals("weather in boston", fallback.query)
        assertEquals(7, fallback.sectionRank)

        // Explicit `g ` prefix promotes WebSearch to top rank (0)
        engine.search("g google") { out = it }
        val top = out.first() as SearchResult.WebSearch
        assertEquals("google", top.query)
        assertEquals(0, top.sectionRank)
        assertEquals(1, out.filterIsInstance<SearchResult.WebSearch>().size)

        // Empty query and quick capture do not emit WebSearch
        engine.search("") { out = it }
        assertTrue(out.none { it is SearchResult.WebSearch })

        engine.search("n buy milk") { out = it }
        assertTrue(out.none { it is SearchResult.WebSearch })
    }

    @Test
    fun immediateSyncDeliveryCancellationAndFaultIsolation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val cal = app("com.google.android.calendar", "Launch", "Calendar")

        val slowProvider = object : AsyncSearchProvider {
            override suspend fun search(query: String): List<SearchResult> {
                delay(if (query == "ca") 500 else 50)
                return listOf(SearchResult.ContactResult("c_$query", "Contact $query", "555-0100"))
            }
        }
        val crashingProvider = object : AsyncSearchProvider {
            override suspend fun search(query: String): List<SearchResult> {
                throw IllegalStateException("Simulated provider failure")
            }
        }

        val engine = CommandPaletteEngine(
            scope = scope,
            asyncProviders = listOf(crashingProvider, slowProvider),
            appsProvider = { listOf(cal) },
            launchCountsProvider = { emptyMap() },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher
        )

        val emissions = mutableListOf<List<SearchResult>>()
        engine.search("ca") { emissions += it }
        assertEquals(1, emissions.size)
        assertTrue(emissions[0].any { it is SearchResult.AppResult && it.entry.label == "Calendar" })

        // Supersede before "ca" finishes
        engine.search("cal") { emissions += it }
        scope.advanceUntilIdle()

        val last = emissions.last()
        assertTrue(last.any { it is SearchResult.ContactResult && it.displayName == "Contact cal" })
        assertTrue(last.none { it is SearchResult.ContactResult && it.displayName == "Contact ca" })

        // cancel() prevents pending async emissions from landing
        val beforeCancelSize = emissions.size
        engine.search("cal") { emissions += it }
        engine.cancel()
        scope.advanceUntilIdle()
        assertEquals(beforeCancelSize + 1, emissions.size)
    }

    @Test
    fun notificationGrouperGroupsPerAppKeepsSingleItemsAndCaps() {
        fun notif(key: String, pkg: String, appLabel: String, title: String, text: String, timeMs: Long) =
            ActiveNotificationItem(
                key = key,
                packageName = pkg,
                appLabel = appLabel,
                title = title,
                text = text,
                postTimeMs = timeMs,
                contentIntent = null
            )

        assertTrue(
            NotificationGrouper.group(
                listOf(notif("k1", "com.dd.doordash", "DoorDash", "Deal", "Body", 10L)),
                query = "d"
            ).isEmpty()
        )

        val notifications = listOf(
            notif("d1", "com.dd.doordash", "DoorDash", "Unwrap deal number six", "Tap for offer", 300L),
            notif("s1", "com.slack", "Slack", "Doodle thread", "Alex replied", 250L),
            notif("u1", "com.uber", "Uber", "Ride receipt", "Thanks for riding", 240L),
            notif("d2", "com.dd.doordash", "DoorDash", "Credits, ready to roll", "Save $5", 200L),
            notif("d3", "com.dd.doordash", "DoorDash", "Complete your order", "Chaska Restaurant", 100L)
        )

        val grouped = NotificationGrouper.group(notifications, "doo")
        assertEquals(2, grouped.size)

        val firstGroup = grouped[0] as SearchResult.NotificationGroup
        assertEquals("com.dd.doordash", firstGroup.packageName)
        assertEquals("DoorDash", firstGroup.appLabel)
        assertEquals(
            listOf("Unwrap deal number six", "Credits, ready to roll", "Complete your order"),
            firstGroup.entries.map { it.title }
        )

        val secondSingle = grouped[1] as SearchResult.NotificationResult
        assertEquals("com.slack", secondSingle.packageName)
        assertEquals("Doodle thread", secondSingle.title)

        val manyNotifications = listOf(
            notif("a1", "com.a", "AppA", "Match 1", "", 900L),
            notif("a2", "com.a", "AppA", "Match 2", "", 890L),
            notif("a3", "com.a", "AppA", "Match 3", "", 880L),
            notif("a4", "com.a", "AppA", "Match 4", "", 870L),
            notif("a5", "com.a", "AppA", "Match 5", "", 860L),
            notif("a6", "com.a", "AppA", "Match 6", "", 850L),
            notif("a7", "com.a", "AppA", "Match 7", "", 840L),
            notif("b1", "com.b", "AppB", "Match B", "", 700L),
            notif("c1", "com.c", "AppC", "Match C", "", 600L),
            notif("d1", "com.d", "AppD", "Match D", "", 500L)
        )
        val capped = NotificationGrouper.group(manyNotifications, "match")
        assertEquals(3, capped.size)
        val appAGroup = capped[0] as SearchResult.NotificationGroup
        assertEquals(6, appAGroup.entries.size)
        assertEquals(listOf("Match 1", "Match 2", "Match 3", "Match 4", "Match 5", "Match 6"), appAGroup.entries.map { it.title })
    }

    @Test
    fun notificationGrouperUsesAndroidSystemSummariesWithFallback() {
        fun notif(
            key: String,
            pkg: String,
            appLabel: String,
            title: String,
            text: String,
            timeMs: Long,
            systemSummary: String? = null
        ) = ActiveNotificationItem(
            key = key,
            packageName = pkg,
            appLabel = appLabel,
            title = title,
            text = text,
            postTimeMs = timeMs,
            contentIntent = null,
            systemSummary = systemSummary
        )

        // 1) Single notification with OS summary: matches word inside systemSummary
        val singleItem = notif(
            key = "gm_1",
            pkg = "com.google.android.apps.messaging",
            appLabel = "Messages",
            title = "Alex",
            text = "Message 1\nMessage 2\nMessage 3",
            timeMs = 500L,
            systemSummary = "Alex wants to grab sushi at 7pm"
        )
        val singleRes = NotificationGrouper.group(listOf(singleItem), "sushi")
            .single() as SearchResult.NotificationResult
        assertEquals("Alex wants to grab sushi at 7pm", singleRes.systemSummary)
        assertTrue(singleRes.subtitle.contains("Alex wants to grab sushi at 7pm"))

        // 2) Multi-notification group with child OS summaries
        val childSummarized = listOf(
            notif("m1", "com.slack", "Slack", "#eng", "Long discussion...", 400L, "Deploy moved to Friday"),
            notif("m2", "com.slack", "Slack", "#design", "Icons ready", 300L, "Updated icons ready for review")
        )
        val childGroupRes = NotificationGrouper.group(childSummarized, "slack")
            .single() as SearchResult.NotificationGroup
        assertEquals(
            "Deploy moved to Friday · Updated icons ready for review",
            childGroupRes.systemSummary
        )
        assertEquals("Deploy moved to Friday", childGroupRes.entries[0].systemSummary)

        // 3) Multi-notification group with FLAG_GROUP_SUMMARY package-level summary
        val whatsAppNotifications = listOf(
            notif("w1", "com.whatsapp", "WhatsApp", "Sam", "Are we still on for lunch?", 300L),
            notif("w2", "com.whatsapp", "WhatsApp", "Maya", "Sent the lunch menu", 200L),
            notif("w3", "com.whatsapp", "WhatsApp", "Team", "Standup starts now", 100L)
        )
        val pkgSummaries = mapOf("com.whatsapp" to "3 unread chats about lunch and standup")

        val fullAppSearch = NotificationGrouper.group(whatsAppNotifications, "whats", pkgSummaries)
            .single() as SearchResult.NotificationGroup
        assertEquals("3 unread chats about lunch and standup", fullAppSearch.systemSummary)

        // Narrow query matching only 2 of 3 notifications for that app should NOT show app-wide summary
        val narrowSubsetSearch = NotificationGrouper.group(whatsAppNotifications, "lunch", pkgSummaries)
            .single() as SearchResult.NotificationGroup
        assertEquals(2, narrowSubsetSearch.entries.size)
        assertEquals(null, narrowSubsetSearch.systemSummary)

        // 4) No OS summary falls back cleanly to null
        val fallbackRes = NotificationGrouper.group(whatsAppNotifications.take(2), "whats")
            .single() as SearchResult.NotificationGroup
        assertEquals(null, fallbackRes.systemSummary)
    }

    @Test
    fun systemCommandsIgnoreMidWordMatchesLikeWeInPower() {
        assertTrue(SystemCommands.match("we").isEmpty())
        assertTrue(SystemCommands.match("pow").any { it.commandId == "battery" })
        assertTrue(SystemCommands.match("bat").any { it.commandId == "battery" })
        assertTrue(SystemCommands.match("usage").any { it.commandId == "battery" })
        assertTrue(SystemCommands.match("wifi").any { it.commandId == "wifi" })
        assertTrue(SystemCommands.match("vpn").any { it.commandId == "dns" })
        assertTrue(SystemCommands.match("speaker").any { it.commandId == "audio_output" })
        assertTrue(SystemCommands.match("audio").any { it.commandId == "audio_output" })
        assertTrue(SystemCommands.match("output").any { it.commandId == "audio_output" })
    }

    @Test
    fun contactMatcherDeduplicatesRequiresWordStartAndCapsShortQueries() {
        val raw = listOf(
            RawContact("1", "Shweta", "+1 555 010 1000"),
            RawContact("2", "Newell", "+1 555 010 2000"),
            RawContact("3", "Sweety", "+1 555 010 3000"),
            RawContact("4", "Alex Wei", "+1 (800) 555-0199"),
            RawContact("5", "Alex Wei Copy", "800-555-0199"),
            RawContact("6", "Wendy Home", "+1 555 010 4000", starred = true),
            RawContact("7", "Wendy Work", "+1 555 010 5000", starred = false),
            RawContact("8", "Wendy Work", "+1 555 010 6000", starred = false)
        )

        // Short 2-char "we": ignores mid-word matches, caps to 1 top contact (starred prefix wins)
        val twoChar = ContactMatcher.filterAndDedupe(raw, "we")
        assertEquals(1, twoChar.size)
        assertEquals("Wendy Home", twoChar.first().displayName)

        // 3-char "wen": allows up to 2 distinct contacts, deduping duplicate display name "Wendy Work"
        val threeChar = ContactMatcher.filterAndDedupe(raw, "wen")
        assertEquals(listOf("Wendy Home", "Wendy Work"), threeChar.map { it.displayName })

        // Same phone number across distinct contact IDs deduplicates cleanly
        val wei = ContactMatcher.filterAndDedupe(raw, "alex wei")
        assertEquals(1, wei.size)
        assertEquals("Alex Wei", wei.first().displayName)

        // Numeric query matches digits and honors 2-contact cap for 3+ chars
        val numeric = ContactMatcher.filterAndDedupe(raw, "555")
        assertEquals(2, numeric.size)
    }

    @Test
    fun prettifyPackageNameFormatsWorkProfileFallback() {
        assertEquals("Outlook", OrbitNotificationListener.prettifyPackageName("com.microsoft.office.outlook"))
        assertEquals("My App", OrbitNotificationListener.prettifyPackageName("com.example.my_app"))
    }

    @Test
    fun notificationAutoCancelPropagatesAndRemoveFromSnapshotUpdatesCounts() {
        val dd1 = ActiveNotificationItem(
            key = "k_dd1",
            packageName = "com.dd.doordash",
            appLabel = "DoorDash",
            title = "Unwrap deal number six",
            text = "Save $5",
            postTimeMs = 300L,
            contentIntent = null,
            autoCancel = true
        )
        val dd2 = ActiveNotificationItem(
            key = "k_dd2",
            packageName = "com.dd.doordash",
            appLabel = "DoorDash",
            title = "Credits ready",
            text = "$12",
            postTimeMs = 200L,
            contentIntent = null,
            autoCancel = false
        )
        val slackSingle = ActiveNotificationItem(
            key = "k_slack",
            packageName = "com.slack",
            appLabel = "Slack",
            title = "Doodle thread",
            text = "Reply",
            postTimeMs = 100L,
            contentIntent = null,
            autoCancel = true
        )

        assertTrue(NotificationGrouper.group(listOf(dd1, dd2, slackSingle), "d").isEmpty())
        val results = NotificationGrouper.group(listOf(dd1, dd2, slackSingle), "do")
        assertEquals(2, results.size)

        val ddGroup = results[0] as SearchResult.NotificationGroup
        assertEquals(listOf(true, false), ddGroup.entries.map { it.autoCancel })

        val single = results[1] as SearchResult.NotificationResult
        assertEquals("k_slack", single.notificationKey)
        assertEquals(true, single.autoCancel)

        val snap = NotificationSnapshot(
            badgeCounts = mapOf("com.dd.doordash" to 2, "com.slack" to 1),
            notifications = listOf(dd1, dd2, slackSingle)
        )

        val afterDd1 = OrbitNotificationListener.removeFromSnapshot(snap, "k_dd1")
        assertEquals(listOf("k_dd2", "k_slack"), afterDd1.notifications.map { it.key })
        assertEquals(mapOf("com.dd.doordash" to 1, "com.slack" to 1), afterDd1.badgeCounts)

        val afterSlack = OrbitNotificationListener.removeFromSnapshot(afterDd1, "k_slack")
        assertEquals(listOf("k_dd2"), afterSlack.notifications.map { it.key })
        assertEquals(mapOf("com.dd.doordash" to 1), afterSlack.badgeCounts)
    }

    @Test
    fun removeAllFromSnapshotDismissesWholeGroupAndClearsStalePackageSummary() {
        fun notif(key: String, pkg: String, title: String) = ActiveNotificationItem(
            key = key,
            packageName = pkg,
            appLabel = pkg,
            title = title,
            text = "Body",
            postTimeMs = 100L,
            contentIntent = null,
            autoCancel = true
        )

        val dd1 = notif("k_dd1", "com.dd.doordash", "Deal 1")
        val dd2 = notif("k_dd2", "com.dd.doordash", "Deal 2")
        val dd3 = notif("k_dd3", "com.dd.doordash", "Deal 3")
        val wa1 = notif("k_wa1", "com.whatsapp", "Chat 1")
        val snap = NotificationSnapshot(
            badgeCounts = mapOf("com.dd.doordash" to 3, "com.whatsapp" to 1),
            notifications = listOf(dd1, dd2, dd3, wa1),
            packageSystemSummaries = mapOf(
                "com.dd.doordash" to "DoorDash summary",
                "com.whatsapp" to "WhatsApp summary"
            )
        )

        val afterGroupDismiss = OrbitNotificationListener.removeAllFromSnapshot(
            snap,
            setOf("k_dd1", "k_dd2", "k_dd3")
        )
        assertEquals(listOf("k_wa1"), afterGroupDismiss.notifications.map { it.key })
        assertEquals(mapOf("com.whatsapp" to 1), afterGroupDismiss.badgeCounts)
        assertEquals(mapOf("com.whatsapp" to "WhatsApp summary"), afterGroupDismiss.packageSystemSummaries)
    }

    @Test
    fun collectDismissKeysForPackageClearsAllClearableForAppWithoutTouchingOthers() {
        val ibkrNew = ActiveNotificationItem(
            key = "ibkr_new",
            packageName = "com.ibkr.mobile",
            appLabel = "IBKR",
            title = "Bought 10 QQQ",
            text = "Filled @ 520.00",
            postTimeMs = 500L,
            contentIntent = null,
            autoCancel = true,
            isClearable = true
        )
        val ibkrOld = ActiveNotificationItem(
            key = "ibkr_old",
            packageName = "com.ibkr.mobile",
            appLabel = "IBKR",
            title = "Bought 5 VOO",
            text = "Filled @ 540.00",
            postTimeMs = 200L,
            contentIntent = null,
            autoCancel = false,
            isClearable = true
        )
        val ibkrOngoing = ActiveNotificationItem(
            key = "ibkr_pin",
            packageName = "com.ibkr.mobile",
            appLabel = "IBKR",
            title = "Market data connected",
            text = "Live",
            postTimeMs = 100L,
            contentIntent = null,
            autoCancel = false,
            isClearable = false
        )
        val slack = ActiveNotificationItem(
            key = "slack_1",
            packageName = "com.slack",
            appLabel = "Slack",
            title = "Maya",
            text = "Review ready",
            postTimeMs = 300L,
            contentIntent = null,
            autoCancel = true,
            isClearable = true
        )
        val snap = NotificationSnapshot(
            badgeCounts = mapOf("com.ibkr.mobile" to 3, "com.slack" to 1),
            notifications = listOf(ibkrNew, slack, ibkrOld, ibkrOngoing),
            packageSystemSummaries = mapOf("com.ibkr.mobile" to "2 trades filled")
        )

        val keys = OrbitNotificationListener.collectDismissKeysForPackage(
            current = snap,
            packageName = "com.ibkr.mobile",
            fallbackKey = "ibkr_new"
        )
        assertEquals(setOf("ibkr_new", "ibkr_old"), keys)

        val remaining = OrbitNotificationListener.removeAllFromSnapshot(snap, keys)
        assertEquals(listOf("slack_1", "ibkr_pin"), remaining.notifications.map { it.key })
        assertEquals(mapOf("com.ibkr.mobile" to 1, "com.slack" to 1), remaining.badgeCounts)
    }

    @Test
    fun notificationPriorityClassifierUsesAndroidBundlesBeforeAppCategory() {
        // OS Promotions bundle overrides app self-declared category=msg (like DoorDash promos)
        assertEquals(
            NotificationPriority.PROMO,
            OrbitNotificationListener.classifyPriority(
                category = Notification.CATEGORY_MESSAGE,
                channelId = "default_channel_id",
                groupKey = "0|com.dd.doordash|g:Aggregate_PromotionsSection",
                overrideGroupKey = "",
                importance = NotificationManager.IMPORTANCE_HIGH,
                isMessagingStyle = false
            )
        )
        assertEquals(
            NotificationPriority.NEWS,
            OrbitNotificationListener.classifyPriority(
                category = "",
                channelId = "android.app.news",
                groupKey = "0|com.google.android.googlequicksearchbox|g:Aggregate_NewsSection",
                overrideGroupKey = "",
                importance = NotificationManager.IMPORTANCE_LOW,
                isMessagingStyle = false
            )
        )
        assertEquals(
            NotificationPriority.SUGGESTED,
            OrbitNotificationListener.classifyPriority(
                category = "",
                channelId = "android.app.recs",
                groupKey = "0|com.google.android.googlequicksearchbox|g:Aggregate_RecsSection",
                overrideGroupKey = "",
                importance = NotificationManager.IMPORTANCE_LOW,
                isMessagingStyle = false
            )
        )
        assertEquals(
            NotificationPriority.COMMUNICATION,
            OrbitNotificationListener.classifyPriority(
                category = "",
                channelId = "webex_general",
                groupKey = "10|com.cisco.wx2|g:Aggregate_AlertingSection",
                overrideGroupKey = "",
                importance = NotificationManager.IMPORTANCE_DEFAULT,
                isMessagingStyle = false,
                packageName = "com.cisco.wx2.android"
            )
        )
        assertEquals(
            NotificationPriority.COMMUNICATION,
            OrbitNotificationListener.classifyPriority(
                category = Notification.CATEGORY_MESSAGE,
                channelId = "dyn_messages_group",
                groupKey = "10|com.cisco.wx2|g:Aggregate_AlertingSection",
                overrideGroupKey = "",
                importance = NotificationManager.IMPORTANCE_DEFAULT,
                isMessagingStyle = true
            )
        )
        assertEquals(
            NotificationPriority.COMMUNICATION,
            OrbitNotificationListener.classifyPriority(
                category = Notification.CATEGORY_EMAIL,
                channelId = "v2.MAIL",
                groupKey = "notifGroup:mail",
                overrideGroupKey = "",
                importance = NotificationManager.IMPORTANCE_DEFAULT,
                isMessagingStyle = false
            )
        )
        assertEquals(
            NotificationPriority.LOW,
            OrbitNotificationListener.classifyPriority(
                category = "",
                channelId = "misc",
                groupKey = "",
                overrideGroupKey = "",
                importance = NotificationManager.IMPORTANCE_LOW,
                isMessagingStyle = false
            )
        )
        assertEquals(
            NotificationPriority.NORMAL,
            OrbitNotificationListener.classifyPriority(
                category = "",
                channelId = "updates",
                groupKey = "",
                overrideGroupKey = "",
                importance = NotificationManager.IMPORTANCE_DEFAULT,
                isMessagingStyle = false
            )
        )
    }

    @Test
    fun commandPalettePrioritizesMatchedAppsAndImportantAlertsWithTwoCardBudget() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)

        val webex = app("com.cisco.wx2.android.msintune", "Main", "Webex")
        val webull = app("org.dayup.stocks", "Main", "Webull")
        val wear = app("com.wear", "Main", "Wear Installer 2")
        val weather = app("com.weather", "Main", "Weather")
        val doordash = app("com.dd.doordash", "Main", "DoorDash")

        fun notif(
            key: String,
            pkg: String,
            appLabel: String,
            title: String,
            text: String,
            timeMs: Long,
            priority: NotificationPriority
        ) = ActiveNotificationItem(
            key = key,
            packageName = pkg,
            appLabel = appLabel,
            title = title,
            text = text,
            postTimeMs = timeMs,
            contentIntent = null,
            priority = priority
        )

        val notifications = listOf(
            // Newest timestamps belong to Promo / Suggested / mid-word items
            notif("costco_1", "com.costco.app.android", "Costco", "Weekly hot deals", "Save today", 900L, NotificationPriority.PROMO),
            notif("google_1", "com.google.android.googlequicksearchbox", "Google", "Micron stock buybacks", "Weekly market recap", 850L, NotificationPriority.SUGGESTED),
            notif("midword_1", "com.other", "Other", "Quick check", "Meet between 3 and 4, sweet deals", 800L, NotificationPriority.NORMAL),
            // Slightly older important mail & matched app communication alerts
            notif("outlook_1", "com.microsoft.office.outlook", "Outlook", "Weekly sync notes", "From Erin", 500L, NotificationPriority.COMMUNICATION),
            notif("webex_1", "com.cisco.wx2.android.msintune", "Webex", "Standup Channel", "Morning ping", 400L, NotificationPriority.COMMUNICATION),
            notif("dd_1", "com.dd.doordash", "DoorDash", "Unwrap deal number six", "$5 off", 700L, NotificationPriority.PROMO)
        )

        val notifProvider = object : AsyncSearchProvider {
            override suspend fun search(query: String): List<SearchResult> =
                search(query, emptySet())

            override suspend fun search(query: String, matchedAppPackages: Set<String>): List<SearchResult> =
                NotificationGrouper.group(
                    notifications = notifications,
                    query = query,
                    matchedAppPackages = matchedAppPackages
                )
        }
        val extraContactProvider = object : AsyncSearchProvider {
            override suspend fun search(query: String): List<SearchResult> =
                if (query.equals("we", ignoreCase = true)) {
                    listOf(SearchResult.ContactResult("c_wendy", "Wendy", "555-0101"))
                } else emptyList()
        }

        val engine = CommandPaletteEngine(
            scope = scope,
            asyncProviders = listOf(notifProvider, extraContactProvider),
            appsProvider = { listOf(webex, webull, wear, weather, doordash) },
            launchCountsProvider = { emptyMap() },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher
        )

        var out: List<SearchResult> = emptyList()

        // 1) "we": 4 Apps + max 2 budgeted content cards [Webex (matched app), Outlook (communication)] + WebSearch
        engine.search("we") { out = it }
        scope.advanceUntilIdle()
        val appLabels = out.filterIsInstance<SearchResult.AppResult>().map { it.entry.label }
        assertEquals(listOf("Wear Installer 2", "Weather", "Webex", "Webull"), appLabels)
        val contentWe = out.filterNot { it is SearchResult.AppResult || it is SearchResult.WebSearch }
        assertEquals(2, contentWe.size)
        assertEquals("com.cisco.wx2.android.msintune", (contentWe[0] as SearchResult.NotificationResult).packageName)
        assertEquals("com.microsoft.office.outlook", (contentWe[1] as SearchResult.NotificationResult).packageName)
        assertEquals(1, out.filterIsInstance<SearchResult.WebSearch>().size)

        // 2) Explicit-app exception: "doo" surfaces DoorDash even though it is PROMO
        engine.search("doo") { out = it }
        scope.advanceUntilIdle()
        val ddNotif = out.filterIsInstance<SearchResult.NotificationResult>().single()
        assertEquals("com.dd.doordash", ddNotif.packageName)
        assertTrue(ddNotif.isMatchedApp)
        assertFalse(ddNotif.isLowPriority)
        assertEquals("Promo", ddNotif.priorityTag)

        // 3) Suggested fallback: "micron" shows Google's SUGGESTED alert when no higher-priority results match
        engine.search("micron") { out = it }
        scope.advanceUntilIdle()
        val micronNotif = out.filterIsInstance<SearchResult.NotificationResult>().single()
        assertEquals("com.google.android.googlequicksearchbox", micronNotif.packageName)
        assertTrue(micronNotif.isLowPriority)
        assertEquals("Suggested", micronNotif.priorityTag)
    }
}
