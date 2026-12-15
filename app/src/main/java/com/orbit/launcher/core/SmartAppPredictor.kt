package com.orbit.launcher.core

import com.orbit.launcher.apps.AppEntry
import kotlinx.serialization.Serializable
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.min

enum class TimeBucket(val label: String) {
    MORNING("Morning"),
    MIDDAY("Workday"),
    EVENING("Evening"),
    NIGHT("Night")
}

@Serializable
data class AppRoutineHistogram(
    val morning: Int = 0,
    val midday: Int = 0,
    val evening: Int = 0,
    val night: Int = 0,
    val weekday: Int = 0,
    val weekend: Int = 0,
    val audio: Int = 0,
    val lastLaunchMs: Long = 0L
) {
    val totalTimeLaunches: Int get() = morning + midday + evening + night

    fun countFor(bucket: TimeBucket): Int = when (bucket) {
        TimeBucket.MORNING -> morning
        TimeBucket.MIDDAY -> midday
        TimeBucket.EVENING -> evening
        TimeBucket.NIGHT -> night
    }

    fun decayed(): AppRoutineHistogram = copy(
        morning = halvePreservePositive(morning),
        midday = halvePreservePositive(midday),
        evening = halvePreservePositive(evening),
        night = halvePreservePositive(night),
        weekday = halvePreservePositive(weekday),
        weekend = halvePreservePositive(weekend),
        audio = halvePreservePositive(audio)
    )

    private fun halvePreservePositive(v: Int): Int = if (v <= 0) 0 else (v / 2).coerceAtLeast(1)
}

data class PredictionContext(
    val timeBucket: TimeBucket,
    val isWeekend: Boolean,
    val audioConnected: Boolean,
    val nowMs: Long
)

data class SmartPredictionResult(
    val apps: List<AppEntry>,
    val contextLabel: String,
    val isContextual: Boolean
)

/**
 * Zero-battery, 100% on-device routine app prediction engine.
 * Learns passively on each app launch (4 time-of-day windows, weekday/weekend, and
 * connected audio state) with bounded exponential decay so storage stays tiny (<4KB)
 * and predictions adapt seamlessly as user habits evolve.
 */
object SmartAppPredictor {

    const val MAX_TRACKED_APPS = 60
    const val MAX_BUCKET_COUNT = 120
    private const val RECENT_WINDOW_MS = 24L * 60L * 60L * 1000L

    fun resolveContext(
        nowMs: Long,
        audioConnected: Boolean,
        timeZone: TimeZone = TimeZone.getDefault()
    ): PredictionContext {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val bucket = when (hour) {
            in 5..10 -> TimeBucket.MORNING
            in 11..16 -> TimeBucket.MIDDAY
            in 17..21 -> TimeBucket.EVENING
            else -> TimeBucket.NIGHT
        }
        val isWeekend = dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
        return PredictionContext(
            timeBucket = bucket,
            isWeekend = isWeekend,
            audioConnected = audioConnected,
            nowMs = nowMs
        )
    }

    fun recordLaunch(
        stats: Map<String, AppRoutineHistogram>,
        storageKey: String,
        context: PredictionContext
    ): Map<String, AppRoutineHistogram> {
        val cur = stats[storageKey] ?: AppRoutineHistogram()
        val incremented = cur.copy(
            morning = cur.morning + if (context.timeBucket == TimeBucket.MORNING) 1 else 0,
            midday = cur.midday + if (context.timeBucket == TimeBucket.MIDDAY) 1 else 0,
            evening = cur.evening + if (context.timeBucket == TimeBucket.EVENING) 1 else 0,
            night = cur.night + if (context.timeBucket == TimeBucket.NIGHT) 1 else 0,
            weekday = cur.weekday + if (!context.isWeekend) 1 else 0,
            weekend = cur.weekend + if (context.isWeekend) 1 else 0,
            audio = cur.audio + if (context.audioConnected) 1 else 0,
            lastLaunchMs = context.nowMs
        )

        val needsDecay = incremented.morning >= MAX_BUCKET_COUNT ||
            incremented.midday >= MAX_BUCKET_COUNT ||
            incremented.evening >= MAX_BUCKET_COUNT ||
            incremented.night >= MAX_BUCKET_COUNT ||
            incremented.weekday >= MAX_BUCKET_COUNT ||
            incremented.weekend >= MAX_BUCKET_COUNT ||
            incremented.audio >= MAX_BUCKET_COUNT

        val working = HashMap<String, AppRoutineHistogram>(stats.size + 1)
        for ((k, v) in stats) {
            working[k] = if (needsDecay) v.decayed() else v
        }
        working[storageKey] = if (needsDecay) incremented.decayed() else incremented

        if (working.size <= MAX_TRACKED_APPS) return working

        // Retain the top MAX_TRACKED_APPS by combined total + recency
        val trimmedEntries = working.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, AppRoutineHistogram>> { it.value.totalTimeLaunches }
                    .thenByDescending { it.value.lastLaunchMs }
            )
            .take(MAX_TRACKED_APPS)
        val result = LinkedHashMap<String, AppRoutineHistogram>(trimmedEntries.size)
        for ((k, v) in trimmedEntries) {
            result[k] = v
        }
        return result
    }

    fun predict(
        candidates: List<AppEntry>,
        launchCounts: Map<String, Int>,
        recentLaunches: List<String>,
        routineStats: Map<String, AppRoutineHistogram>,
        context: PredictionContext,
        limit: Int = 4,
        audioAppPackages: Set<String> = emptySet()
    ): SmartPredictionResult {
        if (candidates.isEmpty() || limit <= 0) {
            return SmartPredictionResult(emptyList(), "Frequent", isContextual = false)
        }

        val recentRankMap = HashMap<String, Int>(recentLaunches.size.coerceAtMost(12))
        recentLaunches.take(12).forEachIndexed { idx, key ->
            recentRankMap.putIfAbsent(key, idx)
        }

        var strongAudioSignal = false
        var strongTimeSignal = false

        val scored = ArrayList<Pair<AppEntry, Float>>(candidates.size)
        for (app in candidates) {
            val key = app.key.storageKey
            val globalCount = launchCounts[key] ?: 0
            val hist = routineStats[key]
            val recentRank = recentRankMap[key]
            val isAudioCandidate = app.isAudioApp || app.key.packageName in audioAppPackages

            // Skip completely unused apps unless audio is connected and this is an audio app
            if (globalCount <= 0 && hist == null && recentRank == null && !(context.audioConnected && isAudioCandidate)) {
                continue
            }

            var score = min(globalCount, 50) * 1.4f

            if (recentRank != null) {
                score += (10f - recentRank * 0.8f).coerceAtLeast(1.5f)
            }

            if (hist != null) {
                val timeCount = hist.countFor(context.timeBucket)
                if (timeCount > 0) {
                    score += min(timeCount, 40) * 6.5f
                    val ratio = timeCount.toFloat() / hist.totalTimeLaunches.coerceAtLeast(1)
                    if (timeCount >= 2 && ratio >= 0.35f) {
                        score += 14f * ratio
                        strongTimeSignal = true
                    }
                }
                val dayCount = if (context.isWeekend) hist.weekend else hist.weekday
                if (dayCount > 0) {
                    score += min(dayCount, 40) * 2.2f
                }
                if (context.nowMs > 0L && hist.lastLaunchMs > 0L) {
                    val ageMs = (context.nowMs - hist.lastLaunchMs).coerceAtLeast(0L)
                    if (ageMs < RECENT_WINDOW_MS) {
                        val freshness = 1f - (ageMs.toFloat() / RECENT_WINDOW_MS.toFloat())
                        score += freshness * 5f
                    }
                }
                if (context.audioConnected && hist.audio > 0) {
                    score += min(hist.audio, 30) * 10.5f + 24f
                    strongAudioSignal = true
                }
            }

            if (context.audioConnected && isAudioCandidate) {
                score += 36f
                strongAudioSignal = true
            }

            if (score > 0f) {
                scored += app to score
            }
        }

        scored.sortWith(
            compareByDescending<Pair<AppEntry, Float>> { it.second }
                .thenBy { it.first.normalizedLabel }
        )

        val picked = scored.take(limit).map { it.first }
        val (label, contextual) = when {
            picked.isEmpty() -> "Frequent" to false
            context.audioConnected && strongAudioSignal -> "Audio" to true
            strongTimeSignal && context.isWeekend && context.timeBucket == TimeBucket.MIDDAY -> "Weekend" to true
            strongTimeSignal -> context.timeBucket.label to true
            else -> "Frequent" to false
        }
        return SmartPredictionResult(
            apps = picked,
            contextLabel = label,
            isContextual = contextual
        )
    }
}
