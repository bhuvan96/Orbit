package com.orbit.launcher.smartspace

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Bundle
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
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

enum class NotificationPriority {
    COMMUNICATION,
    NORMAL,
    NEWS,
    SUGGESTED,
    PROMO,
    LOW;

    val isLowPriority: Boolean
        get() = this == NEWS || this == SUGGESTED || this == PROMO || this == LOW

    /**
     * Strict curation order: Important (COMMUNICATION, NORMAL) -> News -> Suggested -> Promotions -> Other (LOW).
     */
    val curationRank: Int
        get() = when (this) {
            COMMUNICATION -> 0
            NORMAL -> 1
            NEWS -> 2
            SUGGESTED -> 3
            PROMO -> 4
            LOW -> 5
        }

    val badgeLabel: String?
        get() = when (this) {
            NEWS -> "News"
            SUGGESTED -> "Suggested"
            PROMO -> "Promo"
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
    val priority: NotificationPriority = NotificationPriority.NORMAL,
    val canReply: Boolean = false,
    val replyHint: String? = null,
    val otpCode: String? = null,
    val expandedText: String? = null,
    val isGroupSummary: Boolean = false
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
    val progress: LiveProgressInfo? = null,
    val isCallOrMeeting: Boolean = false,
    val kind: LiveActivityKind = LiveActivityKind.GENERIC,
    val copyableCode: CopyableLiveCode? = null,
    val isOngoing: Boolean = true,
    val isClearable: Boolean = false,
    val expiresAtMs: Long = 0L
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

data class NavigationDestinationMemory(
    val text: String,
    val capturedAtMs: Long
)

data class NotificationSnapshot(
    val badgeCounts: Map<String, Int> = emptyMap(),
    val notifications: List<ActiveNotificationItem> = emptyList(),
    val liveActivities: List<LiveActivityItem> = emptyList(),
    val packageSystemSummaries: Map<String, String> = emptyMap(),
    val otpAlert: OtpAlert? = null,
    val nowPlaying: NowPlayingSong? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class OrbitNotificationListener : NotificationListenerService() {

    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    @Volatile
    private var pendingRebuildJob: Job? = null

    override fun onListenerConnected() {
        activeListener = WeakReference(this)
        if (uiActive) {
            snapshotDirtyWhileBackground = false
            scheduleRebuild(rankingMap = null, delayMs = 0L)
        } else {
            snapshotDirtyWhileBackground = true
        }
    }

    override fun onListenerDisconnected() {
        pendingRebuildJob?.cancel()
        if (activeListener?.get() === this) {
            activeListener = null
        }
        replyActionCache.clear()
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
            if (sbn.packageName == packageName) return
            val n = sbn.notification
            if (sbn.isOngoing &&
                n.extras?.getString(Notification.EXTRA_TEMPLATE)?.contains("MediaStyle", ignoreCase = true) == true
            ) {
                return
            }
            if (sbn.packageName in NAV_PACKAGES) {
                workerScope.launch { captureNavigationDestination(sbn) }
            }
            if (n.category == Notification.CATEGORY_CALL || sbn.packageName == PIXEL_ASI_PACKAGE) {
                workerScope.launch { checkOtpAndAmbient(sbn) }
            }
        }
        if (!uiActive) {
            snapshotDirtyWhileBackground = true
            return
        }
        scheduleRebuild(rankingMap = rankingMap, delayMs = 50L)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        if (!uiActive) {
            snapshotDirtyWhileBackground = true
            return
        }
        scheduleRebuild(rankingMap = rankingMap, delayMs = 50L)
    }

    override fun onNotificationRankingUpdate(rankingMap: RankingMap?) {
        if (!uiActive) {
            snapshotDirtyWhileBackground = true
            return
        }
        scheduleRebuild(rankingMap = rankingMap, delayMs = 150L)
    }

    internal fun requestForegroundSync() {
        scheduleRebuild(rankingMap = null, delayMs = 0L)
    }

    internal fun cancelPendingRebuild() {
        pendingRebuildJob?.cancel()
        pendingRebuildJob = null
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

        // Ambient "Now Playing" from Android System Intelligence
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

    private fun rebuildSnapshot(rankingMap: RankingMap? = null) {
        activeListener = WeakReference(this)
        val active = com.orbit.launcher.core.OrbitLog.runLogged("NotifListener", "activeNotifications") {
            activeNotifications
        }.getOrNull() ?: return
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
        val activeReplyKeys = HashSet<String>(active.size)

        // Pre-scan which (user, package, groupKey) groups have non-summary child notifications.
        // If an app posts ONLY a standalone FLAG_GROUP_SUMMARY (no child items), we keep it
        // instead of silently dropping the user's message.
        val groupsWithChildren = HashSet<String>(active.size)
        for (sbn in active) {
            if (sbn.packageName == packageName) continue
            if (recentlyDismissedKeys.containsKey(sbn.key)) continue
            if (sbn.isOngoing) continue
            val n = sbn.notification
            if ((n.flags and Notification.FLAG_GROUP_SUMMARY) == 0) {
                groupsWithChildren += NotificationSummaryBuilder.groupBucketId(sbn)
            }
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
            val isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
            if (isGroupSummary) {
                if (!osSummary.isNullOrBlank()) {
                    pkgSummaries.putIfAbsent(sbn.packageName, osSummary)
                }
                if (NotificationSummaryBuilder.groupBucketId(sbn) in groupsWithChildren) {
                    continue
                }
            }

            val extras = n.extras
            val extracted = extractNotificationContent(extras, n.actions)
            val title = extracted.title
            val text = extracted.text
            val channelId = (if (hasRanking) reusableRanking.channel?.id else null) ?: n.channelId.orEmpty()
            val template = extras?.getString(Notification.EXTRA_TEMPLATE).orEmpty()
            val shortCritical = extractShortCriticalText(n)

            if (sbn.isOngoing) {
                val isCallOrMeeting = isActiveMeetingOrCallNotification(
                    packageName = sbn.packageName,
                    category = n.category.orEmpty(),
                    channelId = channelId,
                    template = template,
                    title = title,
                    text = text
                )
                val canCheckOngoingDomain = !isCallOrMeeting &&
                    !template.contains("MediaStyle", ignoreCase = true) &&
                    sbn.packageName !in NotificationClassifier.systemNoisePackages &&
                    !NotificationClassifier.isOngoingNoiseChannel(channelId) &&
                    (title.isNotEmpty() || text.isNotEmpty())
                val preDetectedOngoingDomain = if (canCheckOngoingDomain) {
                    LiveActivityClassifier.detectDomainKind(
                        packageName = sbn.packageName,
                        channelId = channelId,
                        title = title,
                        text = text
                    )
                } else {
                    null
                }
                if ((title.isNotEmpty() || text.isNotEmpty()) &&
                    (isCallOrMeeting || preDetectedOngoingDomain != null || isLiveActivityNotification(
                        packageName = sbn.packageName,
                        category = n.category.orEmpty(),
                        channelId = channelId,
                        template = template,
                        title = title,
                        text = text,
                        flags = n.flags,
                        shortCriticalText = shortCritical,
                        skipDomainCheck = canCheckOngoingDomain,
                        skipCallCheck = true
                    ))
                ) {
                    val isTimer = n.category == Notification.CATEGORY_STOPWATCH ||
                        n.category == Notification.CATEGORY_ALARM ||
                        sbn.packageName in NotificationClassifier.clockPackages
                    val isSports = sbn.packageName in NotificationClassifier.sportsPackages
                    val classified = LiveActivityClassifier.classify(
                        packageName = sbn.packageName,
                        channelId = channelId,
                        title = title,
                        text = text,
                        isCallOrMeeting = isCallOrMeeting,
                        isTimer = isTimer,
                        isSports = isSports,
                        shortCriticalText = shortCritical,
                        nativeProgress = LiveUpdatesParser.extract(n),
                        preDetectedKind = preDetectedOngoingDomain
                    )
                    liveItems += LiveActivityItem(
                        key = sbn.key,
                        packageName = sbn.packageName,
                        appLabel = resolveAppLabel(sbn.packageName, sbn.user),
                        title = title.ifBlank { text },
                        text = if (title.isNotBlank()) text else "",
                        chipText = classified.chipText,
                        postTimeMs = sbn.postTime,
                        contentIntent = n.contentIntent,
                        progress = classified.inferredProgress,
                        isCallOrMeeting = isCallOrMeeting,
                        kind = classified.kind,
                        copyableCode = classified.copyableCode,
                        isOngoing = true,
                        isClearable = false,
                        expiresAtMs = 0L
                    )
                }
                continue
            }

            counts[sbn.packageName] = (counts[sbn.packageName] ?: 0) + 1
            if (title.isEmpty() && text.isEmpty() && osSummary.isNullOrEmpty()) continue

            val importance = if (hasRanking) reusableRanking.importance else NotificationManager.IMPORTANCE_DEFAULT
            val isMessagingStyle = template.contains("MessagingStyle", ignoreCase = true) ||
                extras?.containsKey(Notification.EXTRA_MESSAGES) == true
            val replyHolder = extractReplyAction(n)

            // Elevate fresh non-ongoing ride, delivery, flight, and package status alerts into Live Activities,
            // strictly excluding chat/email/social/messaging/low-importance notifications so Quick Reply & grouping stay intact.
            val nonOngoingDomain = if ((title.isNotEmpty() || text.isNotEmpty()) &&
                isEligibleForNonOngoingLiveActivity(
                    packageName = sbn.packageName,
                    category = n.category.orEmpty(),
                    template = template,
                    importance = importance,
                    isMessagingStyle = isMessagingStyle,
                    hasReplyAction = replyHolder != null
                )
            ) {
                LiveActivityClassifier.detectDomainKind(
                    packageName = sbn.packageName,
                    channelId = channelId,
                    title = title,
                    text = text
                )
            } else {
                null
            }
            if (nonOngoingDomain != null) {
                val maxAgeMs = when (nonOngoingDomain) {
                    LiveActivityKind.RIDE, LiveActivityKind.DELIVERY -> 3L * 60L * 60L * 1000L
                    else -> 6L * 60L * 60L * 1000L
                }
                val expiresAtMs = sbn.postTime + maxAgeMs
                if (now <= expiresAtMs) {
                    val classified = LiveActivityClassifier.classify(
                        packageName = sbn.packageName,
                        channelId = channelId,
                        title = title,
                        text = text,
                        isCallOrMeeting = false,
                        isTimer = false,
                        isSports = false,
                        shortCriticalText = shortCritical,
                        nativeProgress = LiveUpdatesParser.extract(n),
                        preDetectedKind = nonOngoingDomain
                    )
                    liveItems += LiveActivityItem(
                        key = sbn.key,
                        packageName = sbn.packageName,
                        appLabel = resolveAppLabel(sbn.packageName, sbn.user),
                        title = title.ifBlank { text },
                        text = if (title.isNotBlank()) text else "",
                        chipText = classified.chipText,
                        postTimeMs = sbn.postTime,
                        contentIntent = n.contentIntent,
                        progress = classified.inferredProgress,
                        isCallOrMeeting = false,
                        kind = classified.kind,
                        copyableCode = classified.copyableCode,
                        isOngoing = false,
                        isClearable = sbn.isClearable,
                        expiresAtMs = expiresAtMs
                    )
                    continue
                }
            }

            val priority = classifyPriority(
                category = n.category.orEmpty(),
                channelId = channelId,
                groupKey = sbn.groupKey.orEmpty(),
                overrideGroupKey = sbn.overrideGroupKey.orEmpty(),
                importance = importance,
                isMessagingStyle = isMessagingStyle,
                packageName = sbn.packageName
            )

            if (replyHolder != null) {
                replyActionCache[sbn.key] = replyHolder
                activeReplyKeys += sbn.key
            }

            val isOtpEligiblePriority =
                priority == NotificationPriority.COMMUNICATION || priority == NotificationPriority.NORMAL
            val otpCode = if (isOtpEligiblePriority) {
                val otpCandidates = if (!osSummary.isNullOrBlank()) {
                    extracted.otpCandidates + osSummary
                } else {
                    extracted.otpCandidates
                }
                OtpAndMeetingParser.extractOtpFromCandidates(
                    candidates = otpCandidates,
                    isolatedLines = extracted.isolatedOtpLines,
                    actionTitles = extracted.actionTitles
                )
            } else {
                null
            }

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
                priority = priority,
                canReply = replyHolder != null,
                replyHint = replyHolder?.label,
                otpCode = otpCode,
                expandedText = extracted.expandedText,
                isGroupSummary = isGroupSummary
            )
        }

        replyActionCache.keys.removeIf { it !in activeReplyKeys }

        items.sortByDescending { it.postTimeMs }
        val sortedLiveItems = sortLiveActivities(liveItems)

        _snapshot.value = NotificationSnapshot(
            badgeCounts = counts,
            notifications = items,
            liveActivities = sortedLiveItems,
            packageSystemSummaries = pkgSummaries,
            otpAlert = null,
            nowPlaying = ambientSong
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
        private const val RECENT_DISMISS_TTL_MS = 2500L
        private const val PIXEL_ASI_PACKAGE = "com.google.android.as"
        internal const val NAV_CAPTURE_THROTTLE_MS = NotificationSummaryBuilder.NAV_CAPTURE_THROTTLE_MS
        internal const val REBIND_DEBOUNCE_MS: Long = NotificationSummaryBuilder.REBIND_DEBOUNCE_MS
        const val FLAG_PROMOTED_ONGOING = NotificationClassifier.FLAG_PROMOTED_ONGOING

        private val NAV_PACKAGES = setOf(
            "com.google.android.apps.maps",
            "com.waze"
        )

        private val dismissScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        private val _snapshot = MutableStateFlow(NotificationSnapshot())
        val snapshot: StateFlow<NotificationSnapshot> = _snapshot.asStateFlow()

        private val _navMemory = MutableStateFlow<NavigationDestinationMemory?>(null)
        val navMemory: StateFlow<NavigationDestinationMemory?> = _navMemory.asStateFlow()

        @Volatile
        private var lastNavCaptureAtMs: Long = 0L

        @Volatile
        private var lastNavTitle: String = ""

        @Volatile
        private var ambientSong: NowPlayingSong? = null

        @Volatile
        var onCallNotificationDetected: ((String) -> Unit)? = null

        private data class ReplyActionHolder(
            val actionIntent: PendingIntent,
            val remoteInput: RemoteInput,
            val resultKey: String,
            val label: String
        )

        private val labelCache = ConcurrentHashMap<String, String>()
        private val recentlyDismissedKeys = ConcurrentHashMap<String, Long>()
        private val replyActionCache = ConcurrentHashMap<String, ReplyActionHolder>()

        @Volatile
        private var activeListener: WeakReference<OrbitNotificationListener>? = null

        @Volatile
        private var lastRebindAttemptMs: Long = 0L

        @Volatile
        private var uiActive: Boolean = false

        @Volatile
        private var snapshotDirtyWhileBackground: Boolean = false

        private fun captureNavigationDestination(sbn: StatusBarNotification) {
            val n = sbn.notification ?: return
            val extras = n.extras ?: return
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
            val combined = listOf(title, text, subText)
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(" ")
                .trim()
            if (combined.isEmpty()) return
            val lower = combined.lowercase()
            val isNav = n.category == Notification.CATEGORY_NAVIGATION ||
                sbn.isOngoing ||
                lower.contains("min") ||
                lower.contains("arrived") ||
                lower.contains("toward") ||
                lower.contains("destination")
            if (isNav) {
                val nowMs = System.currentTimeMillis()
                if (lastNavCaptureAtMs > 0L && (nowMs - lastNavCaptureAtMs) < NAV_CAPTURE_THROTTLE_MS) {
                    return
                }
                if (!shouldRecordNavMemoryUpdate(lastNavTitle, title, lastNavCaptureAtMs, nowMs)) {
                    return
                }
                lastNavTitle = title
                lastNavCaptureAtMs = nowMs
                _navMemory.value = NavigationDestinationMemory(
                    text = combined.take(160),
                    capturedAtMs = nowMs
                )
            }
        }

        private fun extractReplyAction(notification: Notification): ReplyActionHolder? {
            val actions = notification.actions ?: return null
            for (action in actions) {
                val pending = action?.actionIntent ?: continue
                val inputs = action.remoteInputs ?: continue
                val remoteInput = inputs.firstOrNull {
                    !it.resultKey.isNullOrBlank() && it.allowFreeFormInput
                } ?: inputs.firstOrNull { !it.resultKey.isNullOrBlank() } ?: continue
                val hint = remoteInput.label?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: action.title?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "Reply"
                return ReplyActionHolder(
                    actionIntent = pending,
                    remoteInput = remoteInput,
                    resultKey = remoteInput.resultKey,
                    label = hint
                )
            }
            return null
        }

        fun isConnected(): Boolean = activeListener?.get() != null

        internal fun shouldRecordNavMemoryUpdate(
            prevTitle: String?,
            newTitle: String,
            prevCapturedAtMs: Long,
            nowMs: Long
        ): Boolean = NotificationSummaryBuilder.shouldRecordNavMemoryUpdate(prevTitle, newTitle, prevCapturedAtMs, nowMs)

        internal fun shouldRequestRebind(
            isNotificationAccessEnabled: Boolean,
            isListenerConnected: Boolean,
            lastAttemptMs: Long,
            nowMs: Long
        ): Boolean = NotificationSummaryBuilder.shouldRequestRebind(
            isNotificationAccessEnabled,
            isListenerConnected,
            lastAttemptMs,
            nowMs
        )

        /**
         * OEM-resilient NotificationListenerService recovery (Samsung One UI, Xiaomi HyperOS,
         * Oppo ColorOS, Vivo FuntouchOS). Only requests rebind when Notification Access is
         * granted, the listener is actually disconnected, and at most once per 60 seconds.
         */
        fun requestRebindIfDisconnected(
            context: Context,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            if (isConnected()) return false
            val enabled = isEnabled(context)
            if (!shouldRequestRebind(enabled, isListenerConnected = false, lastRebindAttemptMs, nowMs)) {
                return false
            }
            lastRebindAttemptMs = nowMs
            val component = ComponentName(context.applicationContext, OrbitNotificationListener::class.java)
            return runCatching {
                NotificationListenerService.requestRebind(component)
                true
            }.getOrDefault(false)
        }

        fun setUiActive(active: Boolean) {
            val prev = uiActive
            uiActive = active
            val listener = activeListener?.get()
            if (active) {
                if (!prev || snapshotDirtyWhileBackground) {
                    snapshotDirtyWhileBackground = false
                    listener?.requestForegroundSync()
                }
            } else {
                listener?.cancelPendingRebuild()
            }
        }

        internal fun removeAllFromSnapshot(current: NotificationSnapshot, keys: Set<String>): NotificationSnapshot =
            NotificationSummaryBuilder.removeAllFromSnapshot(current, keys)

        internal fun removeFromSnapshot(current: NotificationSnapshot, key: String): NotificationSnapshot =
            NotificationSummaryBuilder.removeAllFromSnapshot(current, setOf(key))

        internal fun collectDismissKeysForPackage(
            current: NotificationSnapshot,
            packageName: String,
            fallbackKey: String? = null
        ): Set<String> = NotificationSummaryBuilder.collectDismissKeysForPackage(current, packageName, fallbackKey)

        fun dismissPackageNotifications(packageName: String, fallbackKey: String? = null) {
            val keys = collectDismissKeysForPackage(_snapshot.value, packageName, fallbackKey)
            val now = System.currentTimeMillis()
            for (k in keys) {
                recentlyDismissedKeys[k] = now
            }
            if (keys.isNotEmpty()) {
                _snapshot.value = removeAllFromSnapshot(_snapshot.value, keys)
            }
            dismissScope.launch {
                val listener = activeListener?.get() ?: return@launch
                val allDrawerKeys = LinkedHashSet<String>(keys)
                if (packageName.isNotBlank()) {
                    runCatching { listener.activeNotifications }.getOrNull()
                        ?.forEach { sbn ->
                            if (sbn.packageName == packageName && sbn.isClearable && !sbn.isOngoing) {
                                allDrawerKeys += sbn.key
                                recentlyDismissedKeys[sbn.key] = now
                            }
                        }
                }
                if (allDrawerKeys.isNotEmpty()) {
                    runCatching { listener.cancelNotifications(allDrawerKeys.toTypedArray()) }
                }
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
                val listener = activeListener?.get() ?: return@launch
                if (keySet.size == 1) {
                    runCatching { listener.cancelNotification(keySet.first()) }
                } else {
                    runCatching { listener.cancelNotifications(keySet.toTypedArray()) }
                }
            }
        }

        fun dismissNotification(key: String) {
            replyActionCache.remove(key)
            dismissNotifications(listOf(key))
        }

        /**
         * Sends an inline reply to a notification carrying an Android [RemoteInput] action
         * without leaving Orbit Home.
         */
        fun sendInlineReply(context: Context, key: String, replyText: String): Boolean {
            val clean = replyText.trim()
            if (clean.isEmpty()) return false
            val holder = replyActionCache[key] ?: return false
            return runCatching {
                val fillIn = Intent()
                val bundle = Bundle().apply {
                    putCharSequence(holder.resultKey, clean)
                }
                RemoteInput.addResultsToIntent(arrayOf(holder.remoteInput), fillIn, bundle)
                val balOpts = com.orbit.launcher.core.PlatformCapabilities.createBalSenderOptionsBundle()
                holder.actionIntent.send(context, 0, fillIn, null, null, null, balOpts)
                true
            }.getOrDefault(false)
        }

        /**
         * Delegates snoozing directly to Android's native [NotificationListenerService.snoozeNotification]
         * (zero Orbit background timers or wakeups). Returns false if the listener is unavailable or
         * the OS rejected the snooze request.
         */
        fun snoozeNotification(key: String, durationMs: Long): Boolean {
            if (key.isBlank() || durationMs <= 0L) return false
            val listener = activeListener?.get() ?: return false
            val clampedMs = durationMs.coerceIn(60_000L, 24L * 60L * 60L * 1000L)
            val ok = runCatching {
                listener.snoozeNotification(key, clampedMs)
                true
            }.getOrDefault(false)
            if (!ok) return false
            val now = System.currentTimeMillis()
            recentlyDismissedKeys[key] = now
            replyActionCache.remove(key)
            _snapshot.value = removeFromSnapshot(_snapshot.value, key)
            return true
        }

        fun computeTonightSnoozeMs(
            nowMs: Long,
            timeZone: TimeZone = TimeZone.getDefault()
        ): Long = NotificationSummaryBuilder.computeTonightSnoozeMs(nowMs, timeZone)

        internal fun prettifyPackageName(pkg: String): String =
            NotificationSummaryBuilder.prettifyPackageName(pkg)

        internal fun extractShortCriticalText(notification: Notification): String? =
            NotificationSummaryBuilder.extractShortCriticalText(notification)

        internal fun extractSummarization(ranking: Ranking): String? =
            NotificationSummaryBuilder.extractSummarization(ranking)

        internal fun extractTitleAndText(extras: Bundle?): Pair<String, String> {
            val content = extractNotificationContent(extras, null)
            return content.title to content.text
        }

        internal fun extractNotificationContent(
            extras: Bundle?,
            actions: Array<Notification.Action>? = null
        ): NotificationSummaryBuilder.ExtractedNotificationContent =
            NotificationSummaryBuilder.extractNotificationContent(extras, actions)

        internal fun isConferencingPackage(packageName: String): Boolean =
            NotificationClassifier.isConferencingPackage(packageName)

        internal fun isActiveMeetingOrCallNotification(
            packageName: String,
            category: String,
            channelId: String,
            template: String,
            title: String,
            text: String
        ): Boolean = NotificationClassifier.isActiveMeetingOrCallNotification(
            packageName, category, channelId, template, title, text
        )

        internal fun isLiveActivityNotification(
            packageName: String,
            category: String,
            channelId: String,
            template: String,
            title: String,
            text: String,
            flags: Int,
            shortCriticalText: String?,
            skipDomainCheck: Boolean = false,
            skipCallCheck: Boolean = false
        ): Boolean = NotificationClassifier.isLiveActivityNotification(
            packageName, category, channelId, template, title, text, flags, shortCriticalText, skipDomainCheck, skipCallCheck
        )

        internal fun isEligibleForNonOngoingLiveActivity(
            packageName: String,
            category: String,
            template: String,
            importance: Int,
            isMessagingStyle: Boolean,
            hasReplyAction: Boolean
        ): Boolean = NotificationClassifier.isEligibleForNonOngoingLiveActivity(
            packageName, category, template, importance, isMessagingStyle, hasReplyAction
        )

        internal fun sortLiveActivities(items: List<LiveActivityItem>): List<LiveActivityItem> =
            NotificationClassifier.sortLiveActivities(items)

        internal fun classifyPriority(
            category: String,
            channelId: String,
            groupKey: String,
            overrideGroupKey: String,
            importance: Int,
            isMessagingStyle: Boolean,
            packageName: String = ""
        ): NotificationPriority = NotificationClassifier.classifyPriority(
            category, channelId, groupKey, overrideGroupKey, importance, isMessagingStyle, packageName
        )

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
