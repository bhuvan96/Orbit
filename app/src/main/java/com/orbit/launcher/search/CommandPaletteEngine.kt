package com.orbit.launcher.search

import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.CachedFxRates
import com.orbit.launcher.core.CustomAppBang
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.TextSnippet
import com.orbit.launcher.settings.SettingsSearchEngine
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.NotificationSnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

object AppSearchRanker {

    fun rank(
        apps: List<AppEntry>,
        query: String,
        launchCounts: Map<String, Int>,
        hiddenApps: Set<String> = emptySet(),
        aliases: Map<String, String> = emptyMap(),
        limit: Int = 4
    ): List<SearchResult.AppResult> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()

        val strong = ArrayList<SearchResult.AppResult>(limit + 4)
        val fuzzy = ArrayList<SearchResult.AppResult>(4)
        for (app in apps) {
            if (app.key.storageKey in hiddenApps) continue
            val alias = aliases[app.key.storageKey]?.lowercase().orEmpty()
            val matchScore = scoreApp(app, alias, q)
            if (matchScore <= 0) continue
            val boost = min(launchCounts[app.key.storageKey] ?: 0, 40)
            val result = SearchResult.AppResult(
                id = "app_${app.key.storageKey}",
                entry = app,
                score = matchScore + boost
            )
            if (matchScore >= 38) strong += result else fuzzy += result
        }

        val comparator = compareByDescending<SearchResult.AppResult> { it.score }
            .thenBy { it.entry.normalizedLabel }
        strong.sortWith(comparator)
        if (strong.size >= limit) return strong.subList(0, limit)

        fuzzy.sortWith(comparator)
        val combined = ArrayList<SearchResult.AppResult>(limit)
        combined += strong
        for (f in fuzzy) {
            if (combined.size >= limit) break
            combined += f
        }
        return combined
    }

    private fun scoreApp(app: AppEntry, alias: String, q: String): Int {
        val label = app.normalizedLabel
        if (label == q || alias == q) return 140
        if (label.startsWith(q)) return 100
        if (alias.isNotEmpty() && alias.startsWith(q)) return 95
        if (app.initials.startsWith(q)) return 85

        // Word-start match
        val wordIdx = label.indexOf(" $q")
        if (wordIdx >= 0) return 75

        val subIdx = label.indexOf(q)
        if (subIdx >= 0) return 55 - min(subIdx, 15)

        if (alias.isNotEmpty() && alias.contains(q)) return 50
        if (app.packageTokens.any { it.startsWith(q) }) return 38

        if (q.length >= 2 && isSubsequence(q, label)) return 22
        return 0
    }

    private fun isSubsequence(needle: String, haystack: String): Boolean {
        var i = 0
        for (ch in haystack) {
            if (ch == needle[i]) {
                i++
                if (i == needle.length) return true
            }
        }
        return false
    }
}

/**
 * Pure Kotlin carryover policy keeping live Google Search suggestions stable across keystrokes
 * (zero per-character empty flash) while narrowing from cache immediately when possible.
 */
object WebSuggestionCarryover {
    fun extractCoreWebQuery(trimmedQuery: String): String {
        val t = trimmedQuery.trim()
        return when {
            t.startsWith("?") -> t.substring(1).trim()
            t.startsWith("g ", ignoreCase = true) -> t.substring(2).trim()
            else -> t
        }
    }

    fun isRelatedPrefixTransition(previousCore: String, nextCore: String): Boolean {
        val prevLower = previousCore.trim().lowercase()
        val nextLower = nextCore.trim().lowercase()
        if (prevLower.length < 2 || nextLower.length < 2) return false
        return nextLower.startsWith(prevLower) || prevLower.startsWith(nextLower)
    }

    fun selectImmediateSuggestions(
        coreQuery: String,
        previewSuggestions: List<SearchResult.WebSuggestion>,
        isExactCacheHit: Boolean,
        willFetchOnline: Boolean,
        previousCoreQuery: String,
        previousSuggestions: List<SearchResult.WebSuggestion>,
        limit: Int = CommandPaletteEngine.MAX_WEB_SUGGESTIONS
    ): List<SearchResult.WebSuggestion> {
        if (limit <= 0) return emptyList()
        if (isExactCacheHit) return previewSuggestions.take(limit)

        val coreTrimmed = coreQuery.trim()
        if (coreTrimmed.length >= 2) {
            val filtered = ArrayList<SearchResult.WebSuggestion>(limit)
            val seen = HashSet<String>(limit * 2)
            for (s in previewSuggestions + previousSuggestions) {
                if (s.isDirectAnswer || !s.url.isNullOrBlank()) continue
                if (s.query.length > coreTrimmed.length && s.query.startsWith(coreTrimmed, ignoreCase = true)) {
                    val key = s.query.lowercase()
                    if (seen.add(key)) {
                        filtered += s
                        if (filtered.size >= limit) break
                    }
                }
            }
            if (filtered.isNotEmpty()) return filtered
        }

        if (willFetchOnline &&
            previousSuggestions.isNotEmpty() &&
            isRelatedPrefixTransition(previousCoreQuery, coreQuery)
        ) {
            return previousSuggestions.take(limit)
        }
        return emptyList()
    }
}

/**
 * Two-tier Raycast-style search orchestrator:
 * 1) Synchronous 0ms tier (ExpressionEngine, QuickCapture, SystemCommands, AppSearchRanker, Notifications, Notes)
 * 2) Debounced parallel cancellable background IO tier (Shortcuts, Contacts) with generation guard.
 */
class CommandPaletteEngine(
    private val scope: CoroutineScope,
    private val asyncProviders: List<AsyncSearchProvider>,
    private val appsProvider: () -> List<AppEntry>,
    private val launchCountsProvider: () -> Map<String, Int>,
    private val recentLaunchesProvider: () -> List<String> = { emptyList() },
    private val hiddenAppsProvider: () -> Set<String> = { emptySet() },
    private val aliasesProvider: () -> Map<String, String> = { emptyMap() },
    private val notesProvider: () -> List<QuickNote> = { emptyList() },
    private val snippetsProvider: () -> List<TextSnippet> = { emptyList() },
    private val fxRatesProvider: () -> CachedFxRates? = { null },
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val notificationSnapshotProvider: (() -> NotificationSnapshot)? = null,
    private val asyncDebounceMs: Long = 35L,
    private val homePageCountProvider: () -> Int = { 1 },
    private val prefsProvider: (() -> OrbitPrefs)? = null,
    private val calendarEventsProvider: () -> List<CalendarEventItem> = { emptyList() },
    private val customBangsProvider: () -> List<CustomAppBang> = { emptyList() }
) {
    private var asyncJob: Job? = null
    private var generation = 0
    private var lastOnlineCoreQuery: String = ""
    private var lastOnlineSuggestions: List<SearchResult.WebSuggestion> = emptyList()

    fun search(query: String, onResults: (List<SearchResult>) -> Unit) {
        val searchStartNs = System.nanoTime()
        asyncJob?.cancel()
        generation++
        val activeGen = generation

        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            lastOnlineCoreQuery = ""
            lastOnlineSuggestions = emptyList()
            onResults(defaultEmptySuggestions())
            return
        }

        // Explicit `/` slash command mode: instant, zero-noise command list
        if (SlashCommandRegistry.isSlashQuery(trimmed)) {
            lastOnlineCoreQuery = ""
            lastOnlineSuggestions = emptyList()
            onResults(SlashCommandRegistry.match(trimmed, pageCount = homePageCountProvider(), limit = 6))
            return
        }

        // Explicit `;` snippet mode: instant local text snippet picker
        if (trimmed.startsWith(";")) {
            lastOnlineCoreQuery = ""
            lastOnlineSuggestions = emptyList()
            val matched = AppBangRegistry.matchSnippets(trimmed, snippetsProvider(), limit = 6)
            if (matched.isNotEmpty()) {
                onResults(matched.map { SearchResult.SnippetResult("snip_${it.id}", it) })
            } else {
                onResults(
                    listOf(
                        SearchResult.SystemCommand(
                            id = "slash_${SlashCommandRegistry.CMD_MANAGE_SNIPPETS}",
                            title = "Create Text Snippet",
                            subtitle = "Save reusable ;trigger snippets (e.g. ;addr, ;email, ;zoom)",
                            commandId = SlashCommandRegistry.CMD_MANAGE_SNIPPETS,
                            isSlashCommand = true
                        )
                    )
                )
            }
            return
        }

        val immediate = collectImmediate(trimmed)
        val matchedAppPackages = immediate
            .filterIsInstance<SearchResult.AppResult>()
            .mapTo(HashSet()) { it.entry.key.packageName }

        val hiddenPkgs = hiddenPackages()
        val isExplicitWebOnly = trimmed.startsWith("?") || trimmed.startsWith("g ", ignoreCase = true)
        val localProviders = if (isExplicitWebOnly) {
            emptyList()
        } else {
            asyncProviders.filter { !it.isDeferredOnline }
        }
        val onlineProviders = asyncProviders.filter { it.isDeferredOnline }
        val matchesHidden = !isExplicitWebOnly && matchesHiddenApp(trimmed)
        val immediateGoogleOnly = !matchesHidden &&
            immediate.isNotEmpty() &&
            immediate.all { it is SearchResult.WebSearch }
        val coreWebQuery = WebSuggestionCarryover.extractCoreWebQuery(trimmed)

        var allExactCacheHits = false
        var carriedWebSuggestions: List<SearchResult.WebSuggestion> = emptyList()
        if (onlineProviders.isNotEmpty() && trimmed.length >= 2 && (isExplicitWebOnly || immediateGoogleOnly)) {
            val previews = onlineProviders.map { it.peekImmediateDeferred(trimmed, immediateGoogleOnly) }
            val previewSuggestions = previews
                .filterNotNull()
                .flatMap { it.results }
                .filterIsInstance<SearchResult.WebSuggestion>()
            allExactCacheHits = previews.isNotEmpty() && previews.all { it?.isExactCacheHit == true }
            val anyWillFetchOnline = previews.any { it == null || it.willFetchOnline }
            carriedWebSuggestions = WebSuggestionCarryover.selectImmediateSuggestions(
                coreQuery = coreWebQuery,
                previewSuggestions = previewSuggestions,
                isExactCacheHit = allExactCacheHits,
                willFetchOnline = anyWillFetchOnline,
                previousCoreQuery = lastOnlineCoreQuery,
                previousSuggestions = lastOnlineSuggestions,
                limit = MAX_WEB_SUGGESTIONS
            )
            if (allExactCacheHits) {
                lastOnlineCoreQuery = coreWebQuery
                lastOnlineSuggestions = carriedWebSuggestions
            }
            val initialCombined = if (carriedWebSuggestions.isEmpty()) {
                immediate
            } else {
                immediate + carriedWebSuggestions
            }
            onResults(sortAndBudget(initialCombined))
            if (allExactCacheHits && localProviders.isEmpty()) return
        } else {
            if (!immediateGoogleOnly && !isExplicitWebOnly) {
                lastOnlineCoreQuery = ""
                lastOnlineSuggestions = emptyList()
            }
            onResults(sortAndBudget(immediate))
        }

        if (asyncProviders.isEmpty() || trimmed.length < 2) return
        if (localProviders.isEmpty() && onlineProviders.isEmpty()) return

        asyncJob = scope.launch(backgroundDispatcher) {
            if (asyncDebounceMs > 0L) {
                delay(asyncDebounceMs)
            }
            ensureActive()

            val localAsyncItems = if (localProviders.isEmpty()) {
                emptyList()
            } else {
                coroutineScope {
                    localProviders.map { provider ->
                        async {
                            runCatching { provider.search(trimmed, matchedAppPackages) }.getOrDefault(emptyList())
                        }
                    }.awaitAll().flatten().filter { result ->
                        if (hiddenPkgs.isEmpty()) true
                        else when (result) {
                            is SearchResult.ShortcutResult -> result.shortcut.`package` !in hiddenPkgs
                            else -> true
                        }
                    }
                }
            }
            ensureActive()

            val localCombined = if (localAsyncItems.isEmpty()) immediate else immediate + localAsyncItems
            val googleOnly = !matchesHidden &&
                localCombined.isNotEmpty() &&
                localCombined.all { it is SearchResult.WebSearch }
            if (localAsyncItems.isNotEmpty()) {
                val sortedLocal = sortAndBudget(localCombined)
                withContext(mainDispatcher) {
                    if (generation == activeGen) {
                        if (!googleOnly && !isExplicitWebOnly) {
                            lastOnlineCoreQuery = ""
                            lastOnlineSuggestions = emptyList()
                        }
                        onResults(sortedLocal)
                    }
                }
            }

            if (onlineProviders.isEmpty()) return@launch
            if (allExactCacheHits && googleOnly && localAsyncItems.isEmpty()) return@launch

            val elapsedMs = ((System.nanoTime() - searchStartNs) / 1_000_000L).coerceAtLeast(0L)
            val onlineItems = coroutineScope {
                onlineProviders.map { provider ->
                    async {
                        runCatching {
                            provider.searchDeferred(trimmed, matchedAppPackages, googleOnly, elapsedMs)
                        }.getOrDefault(emptyList())
                    }
                }.awaitAll().flatten()
            }
            ensureActive()
            val payload = if (onlineItems.isEmpty()) localCombined else localCombined + onlineItems
            val sortedFinal = sortAndBudget(payload)
            withContext(mainDispatcher) {
                if (generation == activeGen) {
                    val freshWebSuggestions = onlineItems
                        .filterIsInstance<SearchResult.WebSuggestion>()
                        .take(MAX_WEB_SUGGESTIONS)
                    if (freshWebSuggestions.isNotEmpty()) {
                        lastOnlineCoreQuery = coreWebQuery
                        lastOnlineSuggestions = freshWebSuggestions
                    } else if (carriedWebSuggestions.isNotEmpty() || (!googleOnly && !isExplicitWebOnly)) {
                        lastOnlineCoreQuery = ""
                        lastOnlineSuggestions = emptyList()
                    }

                    val shouldEmit = if (onlineItems.isNotEmpty()) {
                        !(localAsyncItems.isEmpty() && onlineItems == carriedWebSuggestions)
                    } else {
                        localAsyncItems.isEmpty() && carriedWebSuggestions.isNotEmpty()
                    }
                    if (shouldEmit) {
                        onResults(sortedFinal)
                    }
                }
            }
        }
    }

    private fun matchesHiddenApp(query: String): Boolean {
        val hidden = hiddenAppsProvider()
        if (hidden.isEmpty()) return false
        val q = query.trim().lowercase()
        if (q.isEmpty()) return false
        val aliases = aliasesProvider()
        return appsProvider().any { app ->
            if (app.key.storageKey !in hidden) return@any false
            val label = app.normalizedLabel
            val alias = aliases[app.key.storageKey]?.lowercase().orEmpty()
            label.startsWith(q) ||
                label.contains(q) ||
                (alias.isNotEmpty() && (alias.startsWith(q) || alias.contains(q))) ||
                app.packageTokens.any { it.startsWith(q) }
        }
    }

    private fun hiddenPackages(): Set<String> {
        val raw = hiddenAppsProvider()
        if (raw.isEmpty()) return emptySet()
        return raw.mapNotNullTo(HashSet(raw.size)) { key ->
            key.substringBefore('/').trim().takeIf { it.isNotEmpty() }
        }
    }

    fun cancel() {
        asyncJob?.cancel()
        asyncJob = null
        generation++
        lastOnlineCoreQuery = ""
        lastOnlineSuggestions = emptyList()
    }

    private fun defaultEmptySuggestions(): List<SearchResult> {
        val counts = launchCountsProvider()
        val recents = recentLaunchesProvider()
        val hidden = hiddenAppsProvider()
        val visible = appsProvider().filter { it.key.storageKey !in hidden }
        if (visible.isEmpty()) return emptyList()

        val byKey = visible.associateBy { it.key.storageKey }
        val picked = ArrayList<AppEntry>(4)
        val seen = HashSet<String>(4)

        for (key in recents) {
            val app = byKey[key] ?: continue
            if (seen.add(key)) {
                picked += app
                if (picked.size == 4) break
            }
        }

        if (picked.size < 4) {
            visible.asSequence()
                .filter { it.key.storageKey !in seen }
                .sortedWith(compareByDescending<AppEntry> { counts[it.key.storageKey] ?: 0 }.thenBy { it.normalizedLabel })
                .take(4 - picked.size)
                .forEach { picked += it }
        }

        return picked.map {
            SearchResult.AppResult("app_${it.key.storageKey}", it, counts[it.key.storageKey] ?: 0)
        }
    }

    private fun collectImmediate(query: String): List<SearchResult> {
        val out = ArrayList<SearchResult>(12)

        // Quick-capture (`n ...` or `t ...`)
        val trimmedStart = query.trimStart()
        // Explicit `? <prompt>` or `g <prompt>` mode: direct Google Search + live Google suggestions
        if (trimmedStart.startsWith("?") || trimmedStart.startsWith("g ", ignoreCase = true)) {
            val prefixLen = if (trimmedStart.startsWith("?")) 1 else 2
            val body = trimmedStart.substring(prefixLen).trim()
            if (body.isNotEmpty()) {
                out += SearchResult.WebSearch(
                    id = WEB_SEARCH_RESULT_ID,
                    query = body,
                    prioritized = true
                )
            }
            return out
        }

        val isNote = trimmedStart.startsWith("n ", ignoreCase = true)
        val isTask = trimmedStart.startsWith("t ", ignoreCase = true)
        if (isNote || isTask) {
            val body = trimmedStart.substring(2).trim()
            if (body.isNotEmpty()) {
                out += SearchResult.QuickCaptureAction(
                    id = if (isTask) "capture_task" else "capture_note",
                    text = body,
                    isTask = isTask
                )
            }
        }

        // Zero-network App Bangs (`yt `, `maps `, `gpt `, `amz `, `wa `, `wiki `, `sp `, `r `, plus custom bangs)
        val bang = AppBangRegistry.match(query, customBangsProvider())
        if (bang != null) {
            out += SearchResult.AppBangAction(
                id = "bang_${bang.bangId}_${bang.query}",
                bangId = bang.bangId,
                appTitle = bang.appTitle,
                query = bang.query,
                targetUri = bang.targetUri,
                preferredPackage = bang.preferredPackage
            )
        }

        // Math, units, timezones, relative dates, cached FX, timers, alarms
        when (val expr = ExpressionEngine.evaluate(query, fxRates = fxRatesProvider())) {
            is ExpressionMatch.Answer -> {
                out += SearchResult.Calculation("calc_$query", query, expr.value, expr.detail)
            }
            is ExpressionMatch.TimerIntent -> {
                out += SearchResult.TimerAction(
                    id = "timer_${expr.seconds}",
                    title = expr.label,
                    subtitle = "Tap to start system timer",
                    isTimer = true,
                    durationSeconds = expr.seconds
                )
            }
            is ExpressionMatch.AlarmIntent -> {
                out += SearchResult.TimerAction(
                    id = "alarm_${expr.hour24}_${expr.minute}",
                    title = expr.label,
                    subtitle = "Tap to schedule system alarm",
                    isTimer = false,
                    hour24 = expr.hour24,
                    minute = expr.minute
                )
            }
            null -> Unit
        }

        // System commands
        out += SystemCommands.match(query)

        // Apps
        val appResults = AppSearchRanker.rank(
            apps = appsProvider(),
            query = query,
            launchCounts = launchCountsProvider(),
            hiddenApps = hiddenAppsProvider(),
            aliases = aliasesProvider()
        )
        out += appResults

        // In-memory active notifications (0ms sync tier; hidden vault apps excluded)
        if (notificationSnapshotProvider != null && query.length >= 2) {
            val snap = notificationSnapshotProvider.invoke()
            if (snap.notifications.isNotEmpty()) {
                val hiddenPkgs = hiddenPackages()
                val visibleNotifs = if (hiddenPkgs.isEmpty()) {
                    snap.notifications
                } else {
                    snap.notifications.filter { it.packageName !in hiddenPkgs }
                }
                if (visibleNotifs.isNotEmpty()) {
                    val matchedPkgs = appResults.mapTo(HashSet(appResults.size)) { it.entry.key.packageName }
                    out += NotificationGrouper.group(
                        notifications = visibleNotifs,
                        query = query,
                        packageSummaries = snap.packageSystemSummaries,
                        matchedAppPackages = matchedPkgs
                    )
                }
            }
        }

        val qLower = query.lowercase()

        // Inline searchable Settings & quick toggles (3+ chars keeps short app/notif queries clean)
        val prefs = prefsProvider?.invoke()
        if (prefs != null && qLower.length >= 3) {
            SettingsSearchEngine.search(query, maxResults = 2)
                .mapTo(out) { item ->
                    SearchResult.SettingResult(
                        id = "setting_${item.id}",
                        item = item,
                        toggleChecked = item.quickToggle?.read?.invoke(prefs)
                    )
                }
        }

        // In-memory upcoming calendar events (zero extra queries or permissions)
        if (qLower.length >= 2) {
            calendarEventsProvider()
                .asSequence()
                .filter { ev ->
                    ev.title.lowercase().contains(qLower) ||
                        ev.location?.lowercase()?.contains(qLower) == true
                }
                .sortedBy { it.startMs }
                .take(2)
                .mapTo(out) { ev ->
                    SearchResult.CalendarEventResult("cal_${ev.eventId}_${ev.startMs}", ev)
                }
        }

        // Saved public quick notes (private vault notes are excluded from normal search)
        if (qLower.length >= 2) {
            notesProvider()
                .asSequence()
                .filter { !it.isPrivate && it.text.lowercase().contains(qLower) }
                .take(4)
                .mapTo(out) { SearchResult.NoteResult("note_${it.id}", it) }
        }

        // Google Search fallback for non-capture queries
        if (!isNote && !isTask) {
            out += SearchResult.WebSearch(
                id = WEB_SEARCH_RESULT_ID,
                query = query,
                prioritized = false
            )
        }

        return out
    }

    private fun sortAndBudget(items: List<SearchResult>): List<SearchResult> {
        val dedupedById = LinkedHashMap<String, SearchResult>(items.size)
        for (item in items) {
            dedupedById[item.id] = item
        }
        val instant = ArrayList<SearchResult>()
        val apps = ArrayList<SearchResult.AppResult>()
        val content = ArrayList<SearchResult>()
        val fallbackWeb = ArrayList<SearchResult.WebSearch>()
        val webSuggestions = ArrayList<SearchResult.WebSuggestion>()

        for (item in dedupedById.values) {
            when {
                item.sectionRank == 0 -> instant += item
                item is SearchResult.AppResult -> apps += item
                item is SearchResult.WebSearch -> fallbackWeb += item
                item is SearchResult.WebSuggestion -> webSuggestions += item
                else -> content += item
            }
        }

        val contentBudget = if (content.isNotEmpty() && content.all { it is SearchResult.ShortcutResult }) {
            MAX_SHORTCUT_ONLY_RESULTS
        } else {
            MAX_CONTENT_RESULTS
        }
        val prioritizedContent = content.sortedWith(
            compareBy<SearchResult> { contentBucket(it) }
                .thenBy { contentIsLowPriority(it) }
                .thenByDescending { contentPostTimeMs(it) }
        ).take(contentBudget)

        return instant + apps + prioritizedContent + fallbackWeb + webSuggestions.take(MAX_WEB_SUGGESTIONS)
    }

    private fun contentBucket(item: SearchResult): Int = when (item) {
        is SearchResult.NotificationResult -> when {
            item.isMatchedApp -> 0
            !item.isLowPriority -> 2
            else -> 7
        }
        is SearchResult.NotificationGroup -> when {
            item.isMatchedApp -> 0
            !item.isLowPriority -> 2
            else -> 7
        }
        is SearchResult.SystemCommand -> 1
        is SearchResult.CalendarEventResult -> 3
        is SearchResult.SettingResult -> 4
        is SearchResult.ShortcutResult -> 4
        is SearchResult.ContactResult -> 5
        is SearchResult.NoteResult -> 6
        else -> 8
    }

    private fun contentIsLowPriority(item: SearchResult): Boolean = when (item) {
        is SearchResult.NotificationResult -> item.isLowPriority
        is SearchResult.NotificationGroup -> item.isLowPriority
        else -> false
    }

    private fun contentPostTimeMs(item: SearchResult): Long = when (item) {
        is SearchResult.NotificationResult -> item.latestPostTimeMs
        is SearchResult.NotificationGroup -> item.latestPostTimeMs
        else -> 0L
    }

    companion object {
        const val WEB_SEARCH_RESULT_ID = "web_search_primary"
        const val MAX_CONTENT_RESULTS = 2
        const val MAX_SHORTCUT_ONLY_RESULTS = 3
        const val MAX_WEB_SUGGESTIONS = 5
    }
}
