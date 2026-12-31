package com.orbit.launcher.mindful

import android.content.Context
import android.content.pm.ApplicationInfo
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.core.AutoMindfulScope
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

sealed class MindfulPauseReason {
    data class Manual(val strictMode: Boolean = false) : MindfulPauseReason()
    data class DailyLimit(val spentMinutes: Int, val limitMinutes: Int) : MindfulPauseReason()
}

data class AutoMindfulDecision(
    val spentMinutes: Int,
    val limitMinutes: Int,
    val reason: String
)

/**
 * Usage-Access-only Smart Auto-Mindful engine.
 *
 * Evaluates real Android Usage Access daily foreground time for non-exempt apps within the
 * configured [AutoMindfulScope] (default: Social, Video & Games). Never guesses foreground
 * durations from Accessibility window events.
 */
class CompulsiveCheckDetector {

    private data class ActiveAutoMindful(
        val spentMinutes: Int,
        val limitMinutes: Int,
        val expiresAtMs: Long
    )

    private var trackedDayKey: Int = -1
    private val autoMindful = HashMap<String, ActiveAutoMindful>()
    private val snoozedUntil = HashMap<String, Long>()
    private val categoryCache = ConcurrentHashMap<String, Int>()

    /**
     * Returns true when [packageName] should never be auto-flagged (system utilities, OEM apps,
     * Google Search/Assistant hosts, navigation/maps, hidden apps, user-exempt apps, permanent
     * Mindful apps, or Orbit itself).
     */
    fun isExempt(
        packageName: String,
        orbitPackage: String,
        hiddenApps: Set<String>,
        permanentMindfulPackages: Set<String>,
        dynamicExemptPackages: Set<String> = emptySet(),
        userExemptPackages: Set<String> = emptySet()
    ): Boolean {
        val clean = packageName.trim()
        if (clean.isEmpty()) return true
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        return clean == orbitPackage ||
            clean in hiddenPkgs ||
            clean in EXEMPT_PACKAGES ||
            clean in dynamicExemptPackages ||
            clean in userExemptPackages ||
            clean in permanentMindfulPackages
    }

    fun resolveAppCategory(context: Context, packageName: String): Int {
        val clean = packageName.trim()
        if (clean.isEmpty()) return ApplicationInfo.CATEGORY_UNDEFINED
        categoryCache[clean]?.let { return it }
        val category = runCatching {
            context.packageManager.getApplicationInfo(clean, 0).category
        }.getOrDefault(ApplicationInfo.CATEGORY_UNDEFINED)
        categoryCache[clean] = category
        return category
    }

    fun invalidateCategoryCache() {
        categoryCache.clear()
    }

    @Synchronized
    fun isSnoozed(packageName: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        rollDayIfNeededLocked(nowMs)
        pruneExpiredLocked(nowMs)
        val exp = snoozedUntil[packageName] ?: return false
        return nowMs < exp
    }

    /**
     * Evaluates whether [packageName] should show an automatic Daily Limit Mindful Pause right
     * now based strictly on real Usage Access foreground time ([todayUsageMs]).
     *
     * Returns an [AutoMindfulDecision] when over limit, or `null` if the app should open normally.
     */
    @Synchronized
    fun evaluateDecision(
        packageName: String,
        todayUsageMs: Long?,
        dailyLimitMinutes: Int = DEFAULT_DAILY_LIMIT_MINUTES,
        enabled: Boolean,
        orbitPackage: String,
        hiddenApps: Set<String>,
        permanentMindfulPackages: Set<String>,
        dynamicExemptPackages: Set<String> = emptySet(),
        userExemptPackages: Set<String> = emptySet(),
        scope: AutoMindfulScope = AutoMindfulScope.DISTRACTION_APPS,
        appCategory: Int = ApplicationInfo.CATEGORY_UNDEFINED,
        nowMs: Long = System.currentTimeMillis()
    ): AutoMindfulDecision? {
        if (!enabled || todayUsageMs == null || todayUsageMs <= 0L) return null
        val clean = packageName.trim()
        if (isExempt(
                packageName = clean,
                orbitPackage = orbitPackage,
                hiddenApps = hiddenApps,
                permanentMindfulPackages = permanentMindfulPackages,
                dynamicExemptPackages = dynamicExemptPackages,
                userExemptPackages = userExemptPackages
            )
        ) {
            return null
        }
        if (!isEligibleForScope(clean, appCategory, scope)) return null

        rollDayIfNeededLocked(nowMs)
        pruneExpiredLocked(nowMs)

        val snoozeExp = snoozedUntil[clean] ?: 0L
        if (nowMs < snoozeExp) return null

        val safeLimitMin = dailyLimitMinutes.coerceIn(MIN_DAILY_LIMIT_MINUTES, MAX_DAILY_LIMIT_MINUTES)
        val limitMs = safeLimitMin * 60_000L

        if (todayUsageMs >= limitMs) {
            val spentMin = (todayUsageMs / 60_000L).toInt().coerceAtLeast(safeLimitMin)
            autoMindful[clean] = ActiveAutoMindful(
                spentMinutes = spentMin,
                limitMinutes = safeLimitMin,
                expiresAtMs = nowMs + AUTO_MINDFUL_DURATION_MS
            )
            return AutoMindfulDecision(
                spentMinutes = spentMin,
                limitMinutes = safeLimitMin,
                reason = formatOverLimitReason(spentMin, safeLimitMin)
            )
        }

        autoMindful.remove(clean)
        return null
    }

    /**
     * Convenience wrapper returning the user-facing reason string from [evaluateDecision].
     */
    @Synchronized
    fun evaluateForLaunch(
        packageName: String,
        todayUsageMs: Long?,
        dailyLimitMinutes: Int = DEFAULT_DAILY_LIMIT_MINUTES,
        enabled: Boolean,
        orbitPackage: String,
        hiddenApps: Set<String>,
        permanentMindfulPackages: Set<String>,
        dynamicExemptPackages: Set<String> = emptySet(),
        userExemptPackages: Set<String> = emptySet(),
        scope: AutoMindfulScope = AutoMindfulScope.DISTRACTION_APPS,
        appCategory: Int = ApplicationInfo.CATEGORY_UNDEFINED,
        nowMs: Long = System.currentTimeMillis()
    ): String? = evaluateDecision(
        packageName = packageName,
        todayUsageMs = todayUsageMs,
        dailyLimitMinutes = dailyLimitMinutes,
        enabled = enabled,
        orbitPackage = orbitPackage,
        hiddenApps = hiddenApps,
        permanentMindfulPackages = permanentMindfulPackages,
        dynamicExemptPackages = dynamicExemptPackages,
        userExemptPackages = userExemptPackages,
        scope = scope,
        appCategory = appCategory,
        nowMs = nowMs
    )?.reason

    @Synchronized
    fun activeReason(packageName: String, nowMs: Long = System.currentTimeMillis()): String? {
        rollDayIfNeededLocked(nowMs)
        pruneExpiredLocked(nowMs)
        val entry = autoMindful[packageName] ?: return null
        return formatOverLimitReason(entry.spentMinutes, entry.limitMinutes)
    }

    @Synchronized
    fun activePackages(nowMs: Long = System.currentTimeMillis()): Set<String> {
        rollDayIfNeededLocked(nowMs)
        pruneExpiredLocked(nowMs)
        return autoMindful.keys.toSet()
    }

    @Synchronized
    fun ignoreForToday(packageName: String, nowMs: Long = System.currentTimeMillis()) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        rollDayIfNeededLocked(nowMs)
        snoozedUntil[clean] = nextLocalMidnightMs(nowMs)
        autoMindful.remove(clean)
    }

    @Synchronized
    fun snoozeForOneHour(packageName: String, nowMs: Long = System.currentTimeMillis()) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        rollDayIfNeededLocked(nowMs)
        snoozedUntil[clean] = nowMs + SNOOZE_DURATION_MS
        autoMindful.remove(clean)
    }

    @Synchronized
    fun clearForPackage(packageName: String) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        snoozedUntil.remove(clean)
        autoMindful.remove(clean)
    }

    @Synchronized
    fun clear() {
        trackedDayKey = -1
        autoMindful.clear()
        snoozedUntil.clear()
    }

    private fun rollDayIfNeededLocked(nowMs: Long) {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val dayKey = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        if (trackedDayKey != -1 && trackedDayKey != dayKey) {
            autoMindful.clear()
            snoozedUntil.clear()
        }
        trackedDayKey = dayKey
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val autoIt = autoMindful.entries.iterator()
        while (autoIt.hasNext()) {
            if (nowMs >= autoIt.next().value.expiresAtMs) autoIt.remove()
        }
        val snoozeIt = snoozedUntil.entries.iterator()
        while (snoozeIt.hasNext()) {
            if (nowMs >= snoozeIt.next().value) snoozeIt.remove()
        }
    }

    companion object {
        const val DEFAULT_DAILY_LIMIT_MINUTES = 30
        const val MIN_DAILY_LIMIT_MINUTES = 15
        const val MAX_DAILY_LIMIT_MINUTES = 60
        const val AUTO_MINDFUL_DURATION_MS = 60L * 60_000L
        const val SNOOZE_DURATION_MS = 60L * 60_000L

        fun isDistractionApp(packageName: String, appCategory: Int): Boolean =
            appCategory == ApplicationInfo.CATEGORY_SOCIAL ||
                appCategory == ApplicationInfo.CATEGORY_VIDEO ||
                appCategory == ApplicationInfo.CATEGORY_GAME ||
                (appCategory == ApplicationInfo.CATEGORY_UNDEFINED && packageName in KNOWN_DISTRACTION_PACKAGES)

        fun isEligibleForScope(
            packageName: String,
            appCategory: Int,
            scope: AutoMindfulScope
        ): Boolean = when (scope) {
            AutoMindfulScope.ALL_NON_UTILITY -> true
            AutoMindfulScope.DISTRACTION_APPS -> isDistractionApp(packageName, appCategory)
        }

        fun nextLocalMidnightMs(nowMs: Long): Long =
            Calendar.getInstance().apply {
                timeInMillis = nowMs
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis

        fun formatMinutes(minutes: Int): String {
            val safe = minutes.coerceAtLeast(1)
            val h = safe / 60
            val m = safe % 60
            return when {
                h > 0 && m > 0 -> "${h}h ${m}m"
                h > 0 -> "${h}h"
                else -> "${m}m"
            }
        }

        fun formatOverLimitReason(spentMinutes: Int, limitMinutes: Int): String =
            "Spent ${formatMinutes(spentMinutes)} today — over your ${formatMinutes(limitMinutes)} daily limit"

        internal val KNOWN_DISTRACTION_PACKAGES = setOf(
            "com.instagram.android",
            "com.instagram.barcelona",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.reddit.frontpage",
            "com.twitter.android",
            "com.facebook.katana",
            "com.snapchat.android",
            "com.google.android.youtube",
            "tv.twitch.android.app",
            "com.netflix.mediaclient",
            "com.pinterest",
            "xyz.blueskyweb.app",
            "com.discord",
            "com.tumblr",
            "com.ninegag.android.app",
            "com.amazon.avod.thirdpartyclient",
            "com.disney.disneyplus",
            "com.wbd.stream",
            "com.hulu.plus",
            "com.crunchyroll.crunchyroid"
        )

        internal val EXEMPT_PACKAGES = setOf(
            "com.android.settings",
            "com.android.dialer",
            "com.google.android.dialer",
            "com.android.contacts",
            "com.google.android.contacts",
            "com.google.android.GoogleCamera",
            "com.android.camera",
            "com.android.camera2",
            "com.android.deskclock",
            "com.google.android.deskclock",
            "com.android.calculator",
            "com.android.calculator2",
            "com.google.android.calculator",
            "com.android.emergency",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.vending",
            // Core Google & system hosts (Search / Assistant / Circle to Search / SystemUI / Wellbeing)
            "com.google.android.googlequicksearchbox",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.android.systemui",
            "com.google.android.documentsui",
            "com.android.documentsui",
            "com.google.android.apps.safetyhub",
            "com.google.android.apps.wellbeing",
            "com.google.android.apps.walletnfcrel",
            "com.android.nfc",
            // Navigation & Maps (long road-trip sessions should never be paused)
            "com.google.android.apps.maps",
            "com.waze",
            "com.here.app.maps",
            "com.ubercab.driver",
            // Samsung One UI core utilities
            "com.samsung.android.dialer",
            "com.samsung.android.incallui",
            "com.samsung.android.app.contacts",
            "com.sec.android.app.camera",
            "com.sec.android.app.clockpackage",
            "com.sec.android.app.popupcalculator",
            "com.samsung.android.honeyboard",
            "com.samsung.android.app.cocktailbarservice",
            // Xiaomi HyperOS / MIUI core utilities
            "com.miui.calculator",
            "com.miui.securitycenter",
            "com.miui.packageinstaller",
            "com.xiaomi.midrop",
            // OnePlus / Oppo / ColorOS / Realme core utilities
            "com.oneplus.camera",
            "com.oplus.camera",
            "com.oneplus.deskclock",
            "com.coloros.alarmclock",
            "com.oneplus.calculator",
            "com.coloros.calculator",
            "com.oplus.securitypermission",
            // Vivo / iQOO core utilities
            "com.vivo.camera",
            "com.android.BBKClock",
            "com.vivo.calculator",
            // Motorola & Nothing core utilities
            "com.motorola.camera3",
            "com.motorola.camera2",
            "com.nothing.camera"
        ) + OrbitAccessibilityService.SYSTEM_LAUNCHER_RECENTS_PACKAGES
    }
}
