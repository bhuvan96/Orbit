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
    val lastForegroundMs: Long
)

data class ForegroundResumeEvent(
    val packageName: String,
    val timestampMs: Long
)

/**
 * Strictly on-demand, zero-polling Usage Access reader (`PACKAGE_USAGE_STATS`).
 *
 * Power posture:
 * - Never runs in the background, never schedules alarms or workers.
 * - [getTodayUsageForPackage] is queried ONLY at the exact moment the user taps a Mindful Pause app.
 * - [getRecentForegroundEntries] is queried ONLY on Home resume with a 500ms burst throttle.
 */
object UsageAccessSource {

    private const val RECENT_CACHE_TTL_MS = 3_000L
    private const val RECENT_EVENTS_LOOKBACK_MS = 2L * 60L * 60L * 1000L
    private const val RECENT_LOOKBACK_MS = 24L * 60L * 60L * 1000L
    private const val RECENT_FALLBACK_THRESHOLD = 6

    @Volatile
    private var cachedRecentAtMs: Long = 0L

    @Volatile
    private var cachedRecentEntries: List<RecentForegroundPackage> = emptyList()

    fun clearCache() {
        cachedRecentAtMs = 0L
        cachedRecentEntries = emptyList()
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
     * Queries today's local-midnight-to-now foreground time and launch count for [packageName].
     * Returns null when permission is missing or UsageStatsManager is unavailable.
     */
    fun getTodayUsageForPackage(
        context: Context,
        packageName: String,
        nowMs: Long = System.currentTimeMillis()
    ): AppDailyUsage? {
        if (!hasPermission(context)) return null
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
        val startOfDay = startOfLocalDayMs(nowMs)
        return runCatching {
            val accumulator = DailyUsageAccumulator()
            val events = usm.queryEvents(startOfDay, nowMs)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.packageName != packageName) continue
                accumulator.onEvent(event.eventType, event.className, event.timeStamp)
            }
            val computed = accumulator.finish(packageName, nowMs)
            var totalMs = computed.totalForegroundMs

            // Fallback to aggregated interval stats if event stream was trimmed by OEM.
            if (totalMs == 0L) {
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startOfDay, nowMs)
                val aggregated = stats?.firstOrNull { it.packageName == packageName }
                if (aggregated != null) {
                    totalMs = aggregated.totalTimeInForeground
                }
            }

            AppDailyUsage(
                packageName = packageName,
                totalForegroundMs = totalMs.coerceAtLeast(0L),
                openCount = computed.openCount
            )
        }.getOrNull()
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
        val cacheAgeMs = nowMs - cachedRecentAtMs
        if (!force && cachedRecentEntries.isNotEmpty() && cacheAgeMs in 0L until RECENT_CACHE_TTL_MS) {
            return cachedRecentEntries.take(limit)
        }
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val result = runCatching {
            val latestByPkg = HashMap<String, Long>(24)
            val events = usm.queryEvents((nowMs - RECENT_EVENTS_LOOKBACK_MS).coerceAtLeast(0L), nowMs)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                    val pkg = event.packageName
                    if (!pkg.isNullOrBlank() && pkg != ownPackage && event.timeStamp > 0L) {
                        val prev = latestByPkg[pkg] ?: 0L
                        if (event.timeStamp > prev) {
                            latestByPkg[pkg] = event.timeStamp
                        }
                    }
                }
            }
            if (latestByPkg.size < minOf(limit, RECENT_FALLBACK_THRESHOLD)) {
                val stats = usm.queryUsageStats(
                    UsageStatsManager.INTERVAL_DAILY,
                    (nowMs - RECENT_LOOKBACK_MS).coerceAtLeast(0L),
                    nowMs
                ).orEmpty()
                for (stat in stats) {
                    val pkg = stat.packageName
                    if (pkg.isNullOrBlank() || pkg == ownPackage) continue
                    if (stat.lastTimeUsed <= 0L || stat.totalTimeInForeground <= 0L) continue
                    val prev = latestByPkg[pkg] ?: 0L
                    if (stat.lastTimeUsed > prev) {
                        latestByPkg[pkg] = stat.lastTimeUsed
                    }
                }
            }
            latestByPkg.entries
                .asSequence()
                .sortedByDescending { it.value }
                .take(limit.coerceAtLeast(24))
                .map { RecentForegroundPackage(packageName = it.key, lastForegroundMs = it.value) }
                .toList()
        }.getOrDefault(emptyList())
        cachedRecentAtMs = nowMs
        cachedRecentEntries = result
        return result.take(limit)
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
        return runCatching {
            val out = ArrayList<ForegroundResumeEvent>(32)
            val startMs = (nowMs - lookbackMs).coerceAtLeast(0L)
            val events = usm.queryEvents(startMs, nowMs)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                    val pkg = event.packageName
                    if (!pkg.isNullOrBlank() && pkg != ownPackage && event.timeStamp > 0L) {
                        out += ForegroundResumeEvent(packageName = pkg, timestampMs = event.timeStamp)
                    }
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
