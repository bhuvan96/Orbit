package com.orbit.launcher.smartspace

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserHandle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.orbit.launcher.core.LiveProgressInfo
import com.orbit.launcher.core.LiveUpdatesParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

enum class NotificationPriority {
    COMMUNICATION,
    NORMAL,
    PROMO,
    SUGGESTED,
    LOW;

    val isLowPriority: Boolean
        get() = this == PROMO || this == SUGGESTED || this == LOW

    val badgeLabel: String?
        get() = when (this) {
            PROMO -> "Promo"
            SUGGESTED -> "Suggested"
            else -> null
        }
}

data class ActiveNotificationItem(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postTimeMs: Long,
    val contentIntent: PendingIntent?,
    val systemSummary: String? = null,
    val autoCancel: Boolean = true,
    val isClearable: Boolean = autoCancel,
    val priority: NotificationPriority = NotificationPriority.NORMAL
)

data class LiveActivityItem(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val chipText: String,
    val postTimeMs: Long,
    val contentIntent: PendingIntent?,
    val progress: LiveProgressInfo? = null
)

data class OtpAlert(
    val code: String,
    val sourceApp: String,
    val capturedAtMs: Long
)

data class NowPlayingSong(
    val title: String,
    val subtitle: String,
    val capturedAtMs: Long
)

data class NotificationSnapshot(
    val badgeCounts: Map<String, Int> = emptyMap(),
    val notifications: List<ActiveNotificationItem> = emptyList(),
    val liveActivities: List<LiveActivityItem> = emptyList(),
    val packageSystemSummaries: Map<String, String> = emptyMap(),
    val otpAlert: OtpAlert? = null,
    val nowPlaying: NowPlayingSong? = null,
    val weather: WeatherReading? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class OrbitNotificationListener : NotificationListenerService() {

    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    @Volatile
    private var pendingRebuildJob: Job? = null

    override fun onListenerConnected() {
        activeListener = WeakReference(this)
        (application as? com.orbit.launcher.OrbitApp)?.graph?.screenshotWatcher?.start()
        scheduleRebuild(rankingMap = null, delayMs = 0L)
    }

    override fun onListenerDisconnected() {
        pendingRebuildJob?.cancel()
        if (activeListener?.get() === this) {
            activeListener = null
        }
        _snapshot.value = NotificationSnapshot()
    }

    override fun onDestroy() {
        pendingRebuildJob?.cancel()
        workerScope.cancel()
        if (activeListener?.get() === this) {
            activeListener = null
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        if (sbn != null) {
            workerScope.launch { checkOtpAndAmbient(sbn) }
        }
        scheduleRebuild(rankingMap = rankingMap, delayMs = 50L)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        scheduleRebuild(rankingMap = rankingMap, delayMs = 50L)
    }

    override fun onNotificationRankingUpdate(rankingMap: RankingMap?) {
        scheduleRebuild(rankingMap = rankingMap, delayMs = 150L)
    }

    private fun scheduleRebuild(rankingMap: RankingMap?, delayMs: Long) {
        pendingRebuildJob?.cancel()
        pendingRebuildJob = workerScope.launch {
            if (delayMs > 0L) delay(delayMs)
            rebuildSnapshot(rankingMap)
        }
    }

    private fun checkOtpAndAmbient(sbn: StatusBarNotification) {
        val n = sbn.notification
        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val channel = n.channelId.orEmpty()

        // Incoming or active phone/VoIP call detection -> immediately notify Keep-Active safety hook
        if (n.category == Notification.CATEGORY_CALL && sbn.packageName != packageName) {
            onCallNotificationDetected?.invoke(sbn.packageName)
        }

        // Zero-internet on-device weather extraction (stamp with sbn.postTime so 6h TTL stays accurate)
        val nowMs = System.currentTimeMillis()
        val postedAt = sbn.postTime.takeIf { it > 0L } ?: nowMs
        val parsedWeather = WeatherNotificationParser.parse(
            packageName = sbn.packageName,
            channelId = channel,
            title = title,
            text = text,
            nowMs = postedAt
        )
        if (parsedWeather != null && (nowMs - parsedWeather.capturedAtMs) <= WeatherNotificationParser.WEATHER_TTL_MS) {
            val prev = latestWeather
            if (prev == null || parsedWeather.capturedAtMs >= prev.capturedAtMs) {
                latestWeather = parsedWeather
                persistWeatherToStore(parsedWeather)
            }
        }

        // Pixel ambient "Now Playing" from Android System Intelligence
        if (sbn.packageName == PIXEL_ASI_PACKAGE && (title.isNotEmpty() || text.isNotEmpty())) {
            val chanLower = channel.lowercase()
            if (chanLower.contains("music") || chanLower.contains("ambient") || title.contains("•") || text.contains("by ")) {
                ambientSong = NowPlayingSong(
                    title = title.ifEmpty { text },
                    subtitle = if (title.isNotEmpty()) text else "",
                    capturedAtMs = System.currentTimeMillis()
                )
            }
        }
    }

    private fun persistWeatherToStore(reading: WeatherReading) {
        val store = (application as? com.orbit.launcher.OrbitApp)?.graph?.store ?: return
        val cur = store.prefs.value
        if (cur.cachedWeatherTemp == reading.temperature &&
            cur.cachedWeatherCondition == reading.condition &&
            cur.cachedWeatherPackage == reading.sourcePackage &&
            (reading.capturedAtMs - cur.cachedWeatherTimestampMs) < 10 * 60_000L
        ) {
            return
        }
        store.updatePrefs {
            it.copy(
                cachedWeatherTemp = reading.temperature,
                cachedWeatherCondition = reading.condition,
                cachedWeatherPackage = reading.sourcePackage,
                cachedWeatherTimestampMs = reading.capturedAtMs
            )
        }
    }

    private fun rebuildSnapshot(rankingMap: RankingMap? = null) {
        activeListener = WeakReference(this)
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        val map = rankingMap ?: runCatching { currentRanking }.getOrNull()
        val reusableRanking = Ranking()
        val counts = HashMap<String, Int>()
        val pkgSummaries = HashMap<String, String>()
        val items = ArrayList<ActiveNotificationItem>(active.size)
        val liveItems = ArrayList<LiveActivityItem>(4)

        val now = System.currentTimeMillis()
        recentlyDismissedKeys.entries.removeIf { (_, dismissedAt) ->
            now - dismissedAt > RECENT_DISMISS_TTL_MS
        }

        for (sbn in active) {
            if (sbn.packageName == packageName) continue
            if (recentlyDismissedKeys.containsKey(sbn.key)) continue
            val n = sbn.notification
            val hasRanking = map != null && map.getRanking(sbn.key, reusableRanking)
            val osSummary = if (hasRanking) {
                extractSummarization(reusableRanking)
            } else {
                null
            }
            if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
                if (!osSummary.isNullOrBlank()) {
                    pkgSummaries.putIfAbsent(sbn.packageName, osSummary)
                }
                continue
            }

            val extras = n.extras
            val title = extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
            val channelId = (if (hasRanking) reusableRanking.channel?.id else null) ?: n.channelId.orEmpty()
            val template = extras?.getString(Notification.EXTRA_TEMPLATE).orEmpty()
            val shortCritical = extractShortCriticalText(n)

            val postedAt = sbn.postTime.takeIf { it > 0L } ?: now
            val parsedWeather = WeatherNotificationParser.parse(
                packageName = sbn.packageName,
                channelId = channelId,
                title = title,
                text = text,
                nowMs = postedAt
            )
            if (parsedWeather != null && (now - parsedWeather.capturedAtMs) <= WeatherNotificationParser.WEATHER_TTL_MS) {
                val prev = latestWeather
                if (prev == null || parsedWeather.capturedAtMs >= prev.capturedAtMs) {
                    latestWeather = parsedWeather
                    persistWeatherToStore(parsedWeather)
                }
            }

            if (sbn.isOngoing) {
                if ((title.isNotEmpty() || text.isNotEmpty()) &&
                    isLiveActivityNotification(
                        packageName = sbn.packageName,
                        category = n.category.orEmpty(),
                        channelId = channelId,
                        template = template,
                        title = title,
                        text = text,
                        flags = n.flags,
                        shortCriticalText = shortCritical
                    )
                ) {
                    val chip = shortCritical ?: when {
                        n.category == Notification.CATEGORY_CALL -> "CALL"
                        n.category == Notification.CATEGORY_STOPWATCH -> "TIMER"
                        n.category == Notification.CATEGORY_ALARM || sbn.packageName in clockPackages -> "TIMER"
                        else -> "LIVE"
                    }
                    liveItems += LiveActivityItem(
                        key = sbn.key,
                        packageName = sbn.packageName,
                        appLabel = resolveAppLabel(sbn.packageName, sbn.user),
                        title = title.ifBlank { text },
                        text = if (title.isNotBlank()) text else "",
                        chipText = chip,
                        postTimeMs = sbn.postTime,
                        contentIntent = n.contentIntent,
                        progress = LiveUpdatesParser.extract(n)
                    )
                }
                continue
            }

            counts[sbn.packageName] = (counts[sbn.packageName] ?: 0) + 1
            if (title.isEmpty() && text.isEmpty() && osSummary.isNullOrEmpty()) continue

            val importance = if (hasRanking) reusableRanking.importance else NotificationManager.IMPORTANCE_DEFAULT
            val isMessagingStyle = template.contains("MessagingStyle", ignoreCase = true)
            val priority = classifyPriority(
                category = n.category.orEmpty(),
                channelId = channelId,
                groupKey = sbn.groupKey.orEmpty(),
                overrideGroupKey = sbn.overrideGroupKey.orEmpty(),
                importance = importance,
                isMessagingStyle = isMessagingStyle
            )

            items += ActiveNotificationItem(
                key = sbn.key,
                packageName = sbn.packageName,
                appLabel = resolveAppLabel(sbn.packageName, sbn.user),
                title = title,
                text = text,
                postTimeMs = sbn.postTime,
                contentIntent = n.contentIntent,
                systemSummary = osSummary,
                autoCancel = ((n.flags and Notification.FLAG_AUTO_CANCEL) != 0) && sbn.isClearable,
                isClearable = sbn.isClearable,
                priority = priority
            )
        }

        items.sortByDescending { it.postTimeMs }
        liveItems.sortByDescending { it.postTimeMs }
        val validOtp = latestOtp?.takeIf { now - it.capturedAtMs <= OTP_TTL_MS }
        if (validOtp == null) latestOtp = null

        val validWeather = latestWeather?.takeIf { now - it.capturedAtMs <= WeatherNotificationParser.WEATHER_TTL_MS }

        _snapshot.value = NotificationSnapshot(
            badgeCounts = counts,
            notifications = items,
            liveActivities = liveItems,
            packageSystemSummaries = pkgSummaries,
            otpAlert = validOtp,
            nowPlaying = ambientSong,
            weather = validWeather
        )
    }

    private fun resolveAppLabel(pkg: String, user: UserHandle): String {
        val cacheKey = "${user.hashCode()}|$pkg"
        labelCache[cacheKey]?.let { return it }

        val pm = packageManager
        val la = getSystemService(LauncherApps::class.java)
        val resolved = runCatching {
            la?.getApplicationInfo(pkg, 0, user)?.let {
                pm.getApplicationLabel(it).toString().trim()
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: runCatching {
                la?.getActivityList(pkg, user)?.firstOrNull()?.label?.toString()?.trim()
            }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: runCatching {
                val info = pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                pm.getApplicationLabel(info).toString().trim()
            }.getOrNull()?.takeIf { it.isNotEmpty() }

        if (resolved != null) {
            labelCache[cacheKey] = resolved
            return resolved
        }
        return prettifyPackageName(pkg)
    }

    companion object {
        const val OTP_TTL_MS = 3 * 60 * 1000L
        private const val RECENT_DISMISS_TTL_MS = 1500L
        private const val PIXEL_ASI_PACKAGE = "com.google.android.as"

        private val dismissScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        private val _snapshot = MutableStateFlow(NotificationSnapshot())
        val snapshot: StateFlow<NotificationSnapshot> = _snapshot.asStateFlow()

        @Volatile
        private var latestOtp: OtpAlert? = null

        @Volatile
        private var ambientSong: NowPlayingSong? = null

        @Volatile
        private var latestWeather: WeatherReading? = null

        @Volatile
        var onCallNotificationDetected: ((String) -> Unit)? = null

        private val labelCache = ConcurrentHashMap<String, String>()
        private val recentlyDismissedKeys = ConcurrentHashMap<String, Long>()

        @Volatile
        private var activeListener: WeakReference<OrbitNotificationListener>? = null

        internal fun removeAllFromSnapshot(current: NotificationSnapshot, keys: Set<String>): NotificationSnapshot {
            if (keys.isEmpty()) return current
            val removed = ArrayList<ActiveNotificationItem>()
            val remaining = ArrayList<ActiveNotificationItem>(current.notifications.size)
            for (item in current.notifications) {
                if (item.key in keys) removed += item else remaining += item
            }
            if (removed.isEmpty()) return current

            val updatedCounts = HashMap(current.badgeCounts)
            for (item in removed) {
                val prevCount = updatedCounts[item.packageName] ?: 0
                if (prevCount <= 1) {
                    updatedCounts.remove(item.packageName)
                } else {
                    updatedCounts[item.packageName] = prevCount - 1
                }
            }

            val remainingPackages = remaining.mapTo(HashSet()) { it.packageName }
            val updatedSummaries = current.packageSystemSummaries.filterKeys { it in remainingPackages }

            return current.copy(
                badgeCounts = updatedCounts,
                notifications = remaining,
                packageSystemSummaries = updatedSummaries
            )
        }

        internal fun removeFromSnapshot(current: NotificationSnapshot, key: String): NotificationSnapshot =
            removeAllFromSnapshot(current, setOf(key))

        internal fun collectDismissKeysForPackage(
            current: NotificationSnapshot,
            packageName: String,
            fallbackKey: String? = null
        ): Set<String> {
            val out = LinkedHashSet<String>()
            if (packageName.isNotBlank()) {
                for (item in current.notifications) {
                    if (item.packageName == packageName &&
                        (item.autoCancel || item.isClearable) &&
                        item.key.isNotBlank()
                    ) {
                        out += item.key
                    }
                }
            }
            if (!fallbackKey.isNullOrBlank()) {
                val matched = current.notifications.firstOrNull { it.key == fallbackKey }
                if (matched == null || matched.autoCancel || matched.isClearable) {
                    out += fallbackKey
                }
            }
            return out
        }

        fun dismissPackageNotifications(packageName: String, fallbackKey: String? = null) {
            val keys = collectDismissKeysForPackage(_snapshot.value, packageName, fallbackKey)
            if (keys.isNotEmpty()) {
                dismissNotifications(keys)
            }
        }

        fun dismissNotifications(keys: Collection<String>) {
            val keySet = keys.asSequence().filter { it.isNotBlank() }.toSet()
            if (keySet.isEmpty()) return
            val now = System.currentTimeMillis()
            for (k in keySet) {
                recentlyDismissedKeys[k] = now
            }
            _snapshot.value = removeAllFromSnapshot(_snapshot.value, keySet)
            dismissScope.launch {
                runCatching { activeListener?.get()?.cancelNotifications(keySet.toTypedArray()) }
            }
        }

        fun dismissNotification(key: String) {
            dismissNotifications(listOf(key))
        }

        internal fun prettifyPackageName(pkg: String): String {
            val segment = pkg.substringAfterLast('.').trim()
            if (segment.isEmpty()) return pkg
            return segment.split('_', '-')
                .filter { it.isNotBlank() }
                .joinToString(" ") { part ->
                    part.replaceFirstChar { ch ->
                        if (ch.isLowerCase()) ch.titlecase() else ch.toString()
                    }
                }
                .ifBlank { pkg }
        }

        private const val OTP_TTL_MS_UNUSED = 0L
        const val FLAG_PROMOTED_ONGOING = 0x00010000

        private val getShortCriticalTextMethod: Method? by lazy {
            if (Build.VERSION.SDK_INT < 36) return@lazy null
            runCatching {
                Notification::class.java.getMethod("getShortCriticalText")
            }.getOrNull()
        }

        internal fun extractShortCriticalText(notification: Notification): String? {
            val method = getShortCriticalTextMethod ?: return null
            return runCatching {
                (method.invoke(notification) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            }.getOrNull()
        }

        private val sportsPackages = setOf(
            "com.cricbuzz.android",
            "com.july.cricinfo",
            "com.espn.score_center",
            "in.startv.hotstar",
            "com.jio.media.ondemand",
            "com.willow.tv"
        )
        private val clockPackages = setOf(
            "com.google.android.deskclock",
            "com.android.deskclock",
            "com.sec.android.app.clockpackage",
            "com.oneplus.deskclock"
        )
        private val systemNoisePackages = setOf(
            "android",
            "com.android.systemui",
            "com.android.vending",
            "com.google.android.gms"
        )
        private val scorePattern = Regex("""\b\d{1,3}/\d{1,2}\b|\b\d{1,3}-\d{1,2}\b""")

        internal fun isLiveActivityNotification(
            packageName: String,
            category: String,
            channelId: String,
            template: String,
            title: String,
            text: String,
            flags: Int,
            shortCriticalText: String?
        ): Boolean {
            if (title.isBlank() && text.isBlank() && shortCriticalText.isNullOrBlank()) return false
            if (template.contains("MediaStyle", ignoreCase = true)) return false
            if (packageName in systemNoisePackages) return false

            val chanLower = channelId.lowercase()
            if (chanLower.contains("vpn") ||
                chanLower.contains("charging") ||
                chanLower.contains("battery") ||
                chanLower.contains("usb") ||
                chanLower == "ime" ||
                chanLower.startsWith("ime_") ||
                chanLower.endsWith("_ime") ||
                chanLower.contains("input_method") ||
                chanLower.contains("keyboard") ||
                chanLower.contains("foreground_service") ||
                chanLower.contains("download")
            ) {
                return false
            }

            if ((flags and FLAG_PROMOTED_ONGOING) != 0 ||
                !shortCriticalText.isNullOrBlank() ||
                template.contains("ProgressStyle", ignoreCase = true)
            ) {
                return true
            }
            if (packageName in sportsPackages) {
                return true
            }

            val combined = "$title $text".lowercase()
            if (packageName == "com.google.android.googlequicksearchbox") {
                if (chanLower.contains("sport") ||
                    chanLower.contains("score") ||
                    chanLower.contains("live") ||
                    chanLower.contains("match") ||
                    chanLower.contains("cricket") ||
                    chanLower.contains("game")
                ) {
                    return true
                }
                if (scorePattern.containsMatchIn(combined) ||
                    combined.contains(" vs ") ||
                    combined.contains("overs") ||
                    combined.contains("innings") ||
                    combined.contains("wickets") ||
                    combined.contains("target")
                ) {
                    return true
                }
            }

            if (packageName in clockPackages &&
                (chanLower.contains("timer") || chanLower.contains("stopwatch") || combined.contains("timer") || combined.contains("stopwatch") || combined.contains(":"))
            ) {
                return true
            }

            val catLower = category.lowercase()
            return catLower == Notification.CATEGORY_PROGRESS ||
                catLower == Notification.CATEGORY_TRANSPORT ||
                catLower == Notification.CATEGORY_NAVIGATION ||
                catLower == Notification.CATEGORY_STOPWATCH ||
                catLower == Notification.CATEGORY_CALL ||
                catLower == Notification.CATEGORY_ALARM
        }

        private val getSummarizationMethod: Method? by lazy {
            if (Build.VERSION.SDK_INT < 36) return@lazy null
            runCatching {
                Ranking::class.java.getMethod("getSummarization")
            }.getOrNull()
        }

        internal fun extractSummarization(ranking: Ranking): String? {
            val method = getSummarizationMethod ?: return null
            return runCatching {
                (method.invoke(ranking) as? CharSequence)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            }.getOrNull()
        }

        internal fun classifyPriority(
            category: String,
            channelId: String,
            groupKey: String,
            overrideGroupKey: String,
            importance: Int,
            isMessagingStyle: Boolean
        ): NotificationPriority {
            val cat = category.lowercase()
            val chan = channelId.lowercase()
            val combinedGroup = "${groupKey.lowercase()}|${overrideGroupKey.lowercase()}"

            if (chan == "android.app.promotions" ||
                combinedGroup.contains("promotions") ||
                cat == Notification.CATEGORY_PROMO
            ) {
                return NotificationPriority.PROMO
            }
            if (chan == "android.app.recs" ||
                chan == "android.app.news" ||
                combinedGroup.contains("recssection") ||
                combinedGroup.contains("newssection") ||
                cat == Notification.CATEGORY_RECOMMENDATION
            ) {
                return NotificationPriority.SUGGESTED
            }
            if (isMessagingStyle ||
                cat == Notification.CATEGORY_EMAIL ||
                cat == Notification.CATEGORY_CALL ||
                cat == Notification.CATEGORY_EVENT ||
                cat == Notification.CATEGORY_REMINDER ||
                cat == Notification.CATEGORY_ALARM ||
                (cat == Notification.CATEGORY_MESSAGE && importance >= NotificationManager.IMPORTANCE_DEFAULT)
            ) {
                return NotificationPriority.COMMUNICATION
            }
            if (chan == "android.app.social" ||
                combinedGroup.contains("socialsection") ||
                importance <= NotificationManager.IMPORTANCE_LOW
            ) {
                return NotificationPriority.LOW
            }
            return NotificationPriority.NORMAL
        }

        fun dismissOtp() {
            latestOtp = null
            _snapshot.value = _snapshot.value.copy(otpAlert = null)
        }

        fun isEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val target = ComponentName(context, OrbitNotificationListener::class.java).flattenToString()
            return flat.split(':').any { it.equals(target, ignoreCase = true) }
        }
    }
}
