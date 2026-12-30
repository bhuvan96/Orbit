package com.orbit.launcher.core

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import java.util.Calendar

data class AppDailyUsage(
    val packageName: String,
    val totalForegroundMs: Long,
    val openCount: Int
)

data class RecentForegroundPackage(
    val packageName: String,
    val lastForegroundMs: Long,
    val lastClassName: String? = null
)

data class ForegroundResumeEvent(
    val packageName: String,
    val timestampMs: Long,
    val className: String? = null
)

/**
 * Strictly on-demand, zero-polling Usage Access reader (`PACKAGE_USAGE_STATS`).
 *
 * Power posture:
 * - Never runs in the background, never schedules alarms or workers.
 * - [getTodayUsageForPackage] is queried ONLY at the exact moment the user taps an app under
 *   Mindful Pause / Smart Auto-Mindful, backed by an in-memory 45s snapshot cache so repeat taps are instant.
 * - [getRecentForegroundEntries] is queried ONLY on Home resume with a 500ms burst throttle.
 */
object UsageAccessSource {

    internal const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
    internal const val GEMINI_APP_PACKAGE = "com.google.android.apps.bard"
    internal const val GEMINI_HANDOFF_WINDOW_MS = 2_500L

    internal const val TODAY_USAGE_CACHE_TTL_MS = 45_000L
    private const val MAX_CACHED_TODAY_PACKAGES = 256
    private const val RECENT_CACHE_TTL_MS = 3_000L
    private const val RECENT_EVENTS_LOOKBACK_MS = 2L * 60L * 60L * 1000L
    private const val RECENT_LOOKBACK_MS = 24L * 60L * 60L * 1000L
    private const val RECENT_FALLBACK_THRESHOLD = 6

    private val todayCacheLock = Any()
    private val recentCacheLock = Any()
    private var cachedTodayDayStartMs: Long = -1L
    private var cachedTodayFetchedAtMs: Long = 0L
    private var cachedTodayUsageByPkg: Map<String, AppDailyUsage> = emptyMap()

    @Volatile
    private var cachedRecentAtMs: Long = 0L

    @Volatile
    private var cachedRecentEntries: List<RecentForegroundPackage> = emptyList()

    @Volatile
    private var cachedHasStandaloneGemini: Boolean? = null

    fun invalidatePackageCache() {
        cachedHasStandaloneGemini = null
    }

    fun clearCache() {
        synchronized(todayCacheLock) {
            cachedTodayDayStartMs = -1L
            cachedTodayFetchedAtMs = 0L
            cachedTodayUsageByPkg = emptyMap()
        }
        synchronized(recentCacheLock) {
            cachedRecentAtMs = 0L
            cachedRecentEntries = emptyList()
        }
        cachedHasStandaloneGemini = null
    }

    fun hasPermission(context: Context): Boolean {
        return runCatching {
            val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
            val mode = appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    fun openSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    internal class DailyUsageAccumulator {
        private val activeActivities = HashSet<String>(4)
        private var sessionStartMs: Long? = null
        private var totalMs: Long = 0L
        private var opens: Int = 0

        fun onEvent(eventType: Int, className: String?, timeStamp: Long) {
            val activityKey = className.orEmpty()
            when (eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    if (activeActivities.isEmpty()) {
                        sessionStartMs = timeStamp
                        opens++
                    }
                    activeActivities.add(activityKey)
                }
                UsageEvents.Event.ACTIVITY_PAUSED,
                UsageEvents.Event.ACTIVITY_STOPPED -> {
                    if (activeActivities.remove(activityKey) && activeActivities.isEmpty()) {
                        val started = sessionStartMs
                        if (started != null && timeStamp >= started) {
                            totalMs += (timeStamp - started)
                        }
                        sessionStartMs = null
                    }
                }
            }
        }

        fun finish(packageName: String, nowMs: Long): AppDailyUsage {
            val started = sessionStartMs
            var finalMs = totalMs
            if (started != null && activeActivities.isNotEmpty() && nowMs > started) {
                finalMs += (nowMs - started)
            }
            return AppDailyUsage(
                packageName = packageName,
                totalForegroundMs = finalMs.coerceAtLeast(0L),
                openCount = opens.coerceAtLeast(0)
            )
        }
    }

    /**
     * Returns today's cached [AppDailyUsage] for [packageName] when a snapshot from the same local
     * calendar day is fresh (within [TODAY_USAGE_CACHE_TTL_MS]), or `null` if expired/uninitialized.
     */
    fun getCachedTodayUsageForPackage(
        packageName: String,
        nowMs: Long = System.currentTimeMillis()
    ): AppDailyUsage? {
        val clean = packageName.trim()
        if (clean.isEmpty()) return null
        val dayStart = startOfLocalDayMs(nowMs)
        synchronized(todayCacheLock) {
            val ageMs = nowMs - cachedTodayFetchedAtMs
            if (cachedTodayFetchedAtMs <= 0L ||
                ageMs !in 0L until TODAY_USAGE_CACHE_TTL_MS ||
                cachedTodayDayStartMs != dayStart
            ) {
                return null
            }
            return cachedTodayUsageByPkg[clean] ?: AppDailyUsage(clean, 0L, 0)
        }
    }

    internal fun putTodayUsageSnapshotForTest(
        snapshot: Map<String, AppDailyUsage>,
        nowMs: Long
    ) {
        val dayStart = startOfLocalDayMs(nowMs)
        synchronized(todayCacheLock) {
            cachedTodayDayStartMs = dayStart
            cachedTodayFetchedAtMs = nowMs
            cachedTodayUsageByPkg = snapshot.toMap()
        }
    }

    /**
     * Queries today's local-midnight-to-now foreground time and launch count for [packageName].
     * Uses an in-memory [TODAY_USAGE_CACHE_TTL_MS] multi-package snapshot so repeated launches are 0ms.
     * Returns null when permission is missing or UsageStatsManager is unavailable.
     */
    fun getTodayUsageForPackage(
        context: Context,
        packageName: String,
        nowMs: Long = System.currentTimeMillis(),
        force: Boolean = false
    ): AppDailyUsage? {
        if (!hasPermission(context)) return null
        val clean = packageName.trim()
        if (clean.isEmpty()) return null
        if (!force) {
            getCachedTodayUsageForPackage(clean, nowMs)?.let { return it }
        }
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
        val startOfDay = startOfLocalDayMs(nowMs)
        return runCatching {
            val byPkg = HashMap<String, DailyUsageAccumulator>(32)
            val events = usm.queryEvents(startOfDay, nowMs)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val eventType = event.eventType
                if (eventType != UsageEvents.Event.ACTIVITY_RESUMED &&
                    eventType != UsageEvents.Event.ACTIVITY_PAUSED &&
                    eventType != UsageEvents.Event.ACTIVITY_STOPPED
                ) continue
                val pkg = event.packageName
                if (pkg.isNullOrBlank()) continue
                byPkg.getOrPut(pkg) { DailyUsageAccumulator() }
                    .onEvent(eventType, event.className, event.timeStamp)
            }

            val resultMap = HashMap<String, AppDailyUsage>(byPkg.size.coerceAtLeast(16))
            for ((pkg, acc) in byPkg) {
                resultMap[pkg] = acc.finish(pkg, nowMs)
            }

            // Fallback to aggregated interval stats if event stream was trimmed by OEM.
            if ((resultMap[clean]?.totalForegroundMs ?: 0L) == 0L) {
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startOfDay, nowMs)
                if (stats != null) {
                    for (agg in stats) {
                        val aggPkg = agg.packageName
                        if (aggPkg.isNullOrBlank() || agg.totalTimeInForeground <= 0L) continue
                        val existing = resultMap[aggPkg]
                        if (existing == null || existing.totalForegroundMs == 0L) {
                            resultMap[aggPkg] = AppDailyUsage(
                                packageName = aggPkg,
                                totalForegroundMs = agg.totalTimeInForeground.coerceAtLeast(0L),
                                openCount = existing?.openCount ?: 0
                            )
                        }
                    }
                }
            }

            val boundedSnapshot = if (resultMap.size <= MAX_CACHED_TODAY_PACKAGES) {
                resultMap.toMap()
            } else {
                val trimmed = LinkedHashMap<String, AppDailyUsage>(MAX_CACHED_TODAY_PACKAGES)
                resultMap[clean]?.let { trimmed[clean] = it }
                resultMap.values
                    .asSequence()
                    .filter { it.packageName != clean }
                    .sortedByDescending { it.totalForegroundMs }
                    .take(MAX_CACHED_TODAY_PACKAGES - trimmed.size)
                    .forEach { trimmed[it.packageName] = it }
                trimmed
            }

            synchronized(todayCacheLock) {
                cachedTodayDayStartMs = startOfDay
                cachedTodayFetchedAtMs = nowMs
                cachedTodayUsageByPkg = boundedSnapshot
            }

            resultMap[clean] ?: AppDailyUsage(
                packageName = clean,
                totalForegroundMs = 0L,
                openCount = 0
            )
        }.getOrNull()
    }

    internal fun isHostedGeminiActivity(className: String?): Boolean {
        val norm = className?.trim()?.lowercase().orEmpty()
        if (norm.isEmpty()) return false
        return norm.contains(".robin.") ||
            norm.contains(".robinactivity") ||
            norm.contains("robinmainactivity") ||
            norm.contains(".bard.") ||
            norm.contains("bardactivity") ||
            norm.contains("bardentrypoint") ||
            norm.contains(".gemini.") ||
            norm.contains("geminiactivity") ||
            norm.contains(".search.assistant.surfaces.") ||
            norm.contains(".staticplugins.opa.") ||
            norm.contains(".opaactivity") ||
            norm.contains(".assistantactivity")
    }

    internal fun isExplicitGoogleSearchActivity(className: String?): Boolean {
        val norm = className?.trim()?.lowercase().orEmpty()
        if (norm.isEmpty()) return false
        return norm.contains(".searchactivity") ||
            norm.contains(".googleappactivity") ||
            norm.contains(".searchnowactivity") ||
            norm.contains(".voicesearchactivity") ||
            norm.contains(".googleapp.") ||
            norm.contains(".searchnow.") ||
            norm.contains(".lens.") ||
            norm.contains(".omnient.") ||
            norm.contains(".weather.")
    }

    /**
     * Tracks recently resumed packages while attributing Gemini UI activities hosted inside
     * `com.google.android.googlequicksearchbox` back to standalone Gemini (`com.google.android.apps.bard`)
     * when standalone Gemini is installed, without altering raw package usage stats.
     */
    internal class RecentForegroundTracker(
        private val ownPackage: String,
        private val mapGeminiToStandalonePackage: Boolean
    ) {
        private val latestByPkg = HashMap<String, RecentForegroundPackage>(24)
        private var inGeminiHostedSession: Boolean = false
        private var lastBardResumedMs: Long = 0L
        private var maxAttributedGeminiGoogleTs: Long = 0L

        val uniquePackageCount: Int
            get() = latestByPkg.size

        fun onActivityResumed(
            packageName: String?,
            className: String?,
            timestampMs: Long
        ): ForegroundResumeEvent? {
            val pkg = packageName?.trim().orEmpty()
            if (pkg.isEmpty() || timestampMs <= 0L) return null
            if (pkg == ownPackage) {
                inGeminiHostedSession = false
                return null
            }
            if (pkg == GEMINI_APP_PACKAGE) {
                inGeminiHostedSession = true
                lastBardResumedMs = timestampMs
                recordPackage(GEMINI_APP_PACKAGE, timestampMs, className, updateOnTie = false)
                return ForegroundResumeEvent(GEMINI_APP_PACKAGE, timestampMs, className)
            }
            if (pkg == GOOGLE_APP_PACKAGE) {
                val explicitSearch = isExplicitGoogleSearchActivity(className)
                val explicitGemini = isHostedGeminiActivity(className)
                val fromTrampoline = !explicitSearch &&
                    (inGeminiHostedSession ||
                        (lastBardResumedMs > 0L && (timestampMs - lastBardResumedMs) in 0L..GEMINI_HANDOFF_WINDOW_MS))
                return if (explicitGemini || fromTrampoline) {
                    inGeminiHostedSession = true
                    if (mapGeminiToStandalonePackage) {
                        maxAttributedGeminiGoogleTs = maxOf(maxAttributedGeminiGoogleTs, timestampMs)
                        recordPackage(GEMINI_APP_PACKAGE, timestampMs, className, updateOnTie = true)
                        ForegroundResumeEvent(GEMINI_APP_PACKAGE, timestampMs, className)
                    } else {
                        recordPackage(GOOGLE_APP_PACKAGE, timestampMs, className, updateOnTie = false)
                        ForegroundResumeEvent(GOOGLE_APP_PACKAGE, timestampMs, className)
                    }
                } else {
                    inGeminiHostedSession = false
                    recordPackage(GOOGLE_APP_PACKAGE, timestampMs, className, updateOnTie = false)
                    ForegroundResumeEvent(GOOGLE_APP_PACKAGE, timestampMs, className)
                }
            }
            inGeminiHostedSession = false
            recordPackage(pkg, timestampMs, className, updateOnTie = false)
            return ForegroundResumeEvent(pkg, timestampMs, className)
        }

        fun applyUsageStatsFallback(
            packageName: String?,
            lastTimeUsed: Long,
            totalTimeInForeground: Long
        ) {
            val pkg = packageName?.trim().orEmpty()
            if (pkg.isEmpty() || pkg == ownPackage || lastTimeUsed <= 0L || totalTimeInForeground <= 0L) {
                return
            }
            if (pkg == GOOGLE_APP_PACKAGE &&
                mapGeminiToStandalonePackage &&
                maxAttributedGeminiGoogleTs > 0L &&
                lastTimeUsed <= maxAttributedGeminiGoogleTs + GEMINI_HANDOFF_WINDOW_MS
            ) {
                return
            }
            val prev = latestByPkg[pkg]
            if (prev == null || lastTimeUsed > prev.lastForegroundMs) {
                latestByPkg[pkg] = RecentForegroundPackage(
                    packageName = pkg,
                    lastForegroundMs = lastTimeUsed,
                    lastClassName = prev?.lastClassName
                )
            }
        }

        fun buildSortedEntries(limit: Int): List<RecentForegroundPackage> =
            latestByPkg.values
                .asSequence()
                .sortedByDescending { it.lastForegroundMs }
                .take(limit)
                .toList()

        private fun recordPackage(
            pkg: String,
            timestampMs: Long,
            className: String?,
            updateOnTie: Boolean
        ) {
            val prev = latestByPkg[pkg]
            if (prev == null || timestampMs > prev.lastForegroundMs || (updateOnTie && timestampMs >= prev.lastForegroundMs)) {
                latestByPkg[pkg] = RecentForegroundPackage(
                    packageName = pkg,
                    lastForegroundMs = timestampMs,
                    lastClassName = className
                )
            }
        }
    }

    private fun hasStandaloneGeminiPackage(context: Context): Boolean {
        cachedHasStandaloneGemini?.let { return it }
        val installed = runCatching {
            context.packageManager.getLaunchIntentForPackage(GEMINI_APP_PACKAGE) != null
        }.getOrDefault(false)
        cachedHasStandaloneGemini = installed
        return installed
    }

    /**
     * Returns recently foregrounded packages with timestamps across the device (most recent first),
     * excluding [ownPackage]. Prefers exact [UsageEvents.Event.ACTIVITY_RESUMED] timestamps for
     * instant accuracy after switching apps, with [UsageStatsManager.queryUsageStats] fallback.
     */
    fun getRecentForegroundEntries(
        context: Context,
        ownPackage: String = context.packageName,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 24,
        force: Boolean = false
    ): List<RecentForegroundPackage> {
        if (!hasPermission(context)) return emptyList()
        if (!force) {
            synchronized(recentCacheLock) {
                val cacheAgeMs = nowMs - cachedRecentAtMs
                if (cachedRecentEntries.isNotEmpty() && cacheAgeMs in 0L until RECENT_CACHE_TTL_MS) {
                    return cachedRecentEntries.take(limit)
                }
            }
        }
        return synchronized(recentCacheLock) {
            if (!force) {
                val cacheAgeMs = nowMs - cachedRecentAtMs
                if (cachedRecentEntries.isNotEmpty() && cacheAgeMs in 0L until RECENT_CACHE_TTL_MS) {
                    return@synchronized cachedRecentEntries.take(limit)
                }
            }
            val usm = context.getSystemService(UsageStatsManager::class.java) ?: return@synchronized emptyList()
            val mapGemini = hasStandaloneGeminiPackage(context)
            val result = runCatching {
                val tracker = RecentForegroundTracker(
                    ownPackage = ownPackage,
                    mapGeminiToStandalonePackage = mapGemini
                )
                val events = usm.queryEvents((nowMs - RECENT_EVENTS_LOOKBACK_MS).coerceAtLeast(0L), nowMs)
                val event = UsageEvents.Event()
                while (events.hasNextEvent()) {
                    events.getNextEvent(event)
                    if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                        tracker.onActivityResumed(event.packageName, event.className, event.timeStamp)
                    }
                }
                if (tracker.uniquePackageCount < minOf(limit, RECENT_FALLBACK_THRESHOLD)) {
                    val stats = usm.queryUsageStats(
                        UsageStatsManager.INTERVAL_DAILY,
                        (nowMs - RECENT_LOOKBACK_MS).coerceAtLeast(0L),
                        nowMs
                    ).orEmpty()
                    for (stat in stats) {
                        tracker.applyUsageStatsFallback(
                            packageName = stat.packageName,
                            lastTimeUsed = stat.lastTimeUsed,
                            totalTimeInForeground = stat.totalTimeInForeground
                        )
                    }
                }
                tracker.buildSortedEntries(limit.coerceAtLeast(24))
            }.getOrDefault(emptyList())
            cachedRecentAtMs = nowMs
            cachedRecentEntries = result
            result.take(limit)
        }
    }

    /**
     * Returns recently foregrounded packages across the entire device (most recent first),
     * excluding [ownPackage].
     */
    fun getRecentForegroundPackages(
        context: Context,
        ownPackage: String = context.packageName,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 8,
        force: Boolean = false
    ): List<String> = getRecentForegroundEntries(
        context = context,
        ownPackage = ownPackage,
        nowMs = nowMs,
        limit = limit,
        force = force
    ).map { it.packageName }

    /**
     * Strictly on-demand chronological stream of [UsageEvents.Event.ACTIVITY_RESUMED]
     * transitions within [lookbackMs], excluding [ownPackage].
     */
    fun getRecentResumeTimeline(
        context: Context,
        ownPackage: String = context.packageName,
        lookbackMs: Long = 60L * 60L * 1000L,
        nowMs: Long = System.currentTimeMillis()
    ): List<ForegroundResumeEvent> {
        if (!hasPermission(context)) return emptyList()
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val mapGemini = hasStandaloneGeminiPackage(context)
        return runCatching {
            val tracker = RecentForegroundTracker(
                ownPackage = ownPackage,
                mapGeminiToStandalonePackage = mapGemini
            )
            val out = ArrayList<ForegroundResumeEvent>(32)
            val startMs = (nowMs - lookbackMs).coerceAtLeast(0L)
            val events = usm.queryEvents(startMs, nowMs)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                    tracker.onActivityResumed(event.packageName, event.className, event.timeStamp)
                        ?.let { out += it }
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun formatDailyUsage(usage: AppDailyUsage): String {
        val totalMinutes = (usage.totalForegroundMs / 60_000L).toInt()
        val timeText = when {
            totalMinutes >= 60 -> "${totalMinutes / 60}h ${totalMinutes % 60}m"
            totalMinutes > 0 -> "${totalMinutes}m"
            usage.totalForegroundMs >= 15_000L -> "<1m"
            else -> "0m"
        }
        return if (usage.openCount > 0) {
            val noun = if (usage.openCount == 1) "open" else "opens"
            "Used $timeText today • ${usage.openCount} $noun"
        } else {
            "Used $timeText today"
        }
    }

    internal fun startOfLocalDayMs(nowMs: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }
}
