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

/**
 * Strictly on-demand, zero-polling Usage Access reader (`PACKAGE_USAGE_STATS`).
 *
 * Power posture:
 * - Never runs in the background, never schedules alarms or workers.
 * - [getTodayUsageForPackage] is queried ONLY at the exact moment the user taps a Mindful Pause app.
 * - [getRecentForegroundPackages] is queried ONLY on Home resume with a 15-second in-memory throttle.
 */
object UsageAccessSource {

    private const val RECENT_CACHE_TTL_MS = 15_000L
    private const val RECENT_LOOKBACK_MS = 24L * 60L * 60L * 1000L

    @Volatile
    private var cachedRecentAtMs: Long = 0L

    @Volatile
    private var cachedRecentPackages: List<String> = emptyList()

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
     * Returns recently foregrounded packages across the entire device (most recent first),
     * excluding [ownPackage]. Throttled in-memory for 15s to guarantee negligible CPU cost.
     */
    fun getRecentForegroundPackages(
        context: Context,
        ownPackage: String = context.packageName,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 8,
        force: Boolean = false
    ): List<String> {
        if (!hasPermission(context)) return emptyList()
        if (!force && cachedRecentPackages.isNotEmpty() && (nowMs - cachedRecentAtMs) < RECENT_CACHE_TTL_MS) {
            return cachedRecentPackages.take(limit)
        }
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val result = runCatching {
            val stats = usm.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                nowMs - RECENT_LOOKBACK_MS,
                nowMs
            ).orEmpty()
            stats
                .asSequence()
                .filter { it.packageName != ownPackage && it.lastTimeUsed > 0L && it.totalTimeInForeground > 0L }
                .sortedByDescending { it.lastTimeUsed }
                .map { it.packageName }
                .distinct()
                .take(limit.coerceAtLeast(8))
                .toList()
        }.getOrDefault(emptyList())
        cachedRecentAtMs = nowMs
        cachedRecentPackages = result
        return result.take(limit)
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
