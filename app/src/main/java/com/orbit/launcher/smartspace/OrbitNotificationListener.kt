package com.orbit.launcher.smartspace

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.Calendar
import java.util.TimeZone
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
        (application as? com.orbit.launcher.OrbitApp)?.graph?.screenshotWatcher?.start()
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
            if (sbn.packageName in NAV_PACKAGES) {
                captureNavigationDestination(sbn)
            }
            if (sbn.notification.category == Notification.CATEGORY_CALL || sbn.packageName == PIXEL_ASI_PACKAGE) {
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
                groupsWithChildren += groupBucketId(sbn)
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
                if (groupBucketId(sbn) in groupsWithChildren) {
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
                    sbn.packageName !in systemNoisePackages &&
                    !isOngoingNoiseChannel(channelId) &&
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
                        skipDomainCheck = canCheckOngoingDomain
                    ))
                ) {
                    val isTimer = n.category == Notification.CATEGORY_STOPWATCH ||
                        n.category == Notification.CATEGORY_ALARM ||
                        sbn.packageName in clockPackages
                    val isSports = sbn.packageName in sportsPackages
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
        internal const val NAV_CAPTURE_THROTTLE_MS = 20_000L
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

        internal fun shouldRecordNavMemoryUpdate(
            prevTitle: String?,
            newTitle: String,
            prevCapturedAtMs: Long,
            nowMs: Long
        ): Boolean {
            if (prevCapturedAtMs <= 0L) return true
            if ((nowMs - prevCapturedAtMs) >= NAV_CAPTURE_THROTTLE_MS) return true
            val prevClean = prevTitle?.trim().orEmpty()
            val newClean = newTitle.trim()
            return newClean.isNotEmpty() && !newClean.equals(prevClean, ignoreCase = true)
        }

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

        @Volatile
        private var activeListener: WeakReference<OrbitNotificationListener>? = null

        @Volatile
        private var lastRebindAttemptMs: Long = 0L

        internal const val REBIND_DEBOUNCE_MS: Long = 60_000L

        @Volatile
        private var uiActive: Boolean = false

        @Volatile
        private var snapshotDirtyWhileBackground: Boolean = false

        fun isConnected(): Boolean = activeListener?.get() != null

        internal fun shouldRequestRebind(
            isNotificationAccessEnabled: Boolean,
            isListenerConnected: Boolean,
            lastAttemptMs: Long,
            nowMs: Long
        ): Boolean {
            if (!isNotificationAccessEnabled || isListenerConnected) return false
            if (lastAttemptMs > 0L && (nowMs - lastAttemptMs) < REBIND_DEBOUNCE_MS) return false
            return true
        }

        /**
         * OEM-resilient NotificationListenerService recovery (Samsung One UI, Xiaomi HyperOS,
         * Oppo ColorOS, Vivo FuntouchOS). Only requests rebind when Notification Access is
         * granted, the listener is actually disconnected, and at most once per 60 seconds.
         */
        fun requestRebindIfDisconnected(
            context: Context,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            val enabled = isEnabled(context)
            val connected = isConnected()
            if (!shouldRequestRebind(enabled, connected, lastRebindAttemptMs, nowMs)) {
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

        internal fun removeAllFromSnapshot(current: NotificationSnapshot, keys: Set<String>): NotificationSnapshot {
            if (keys.isEmpty()) return current
            val removed = ArrayList<ActiveNotificationItem>()
            val remaining = ArrayList<ActiveNotificationItem>(current.notifications.size)
            for (item in current.notifications) {
                if (item.key in keys) removed += item else remaining += item
            }
            val removedLive = ArrayList<LiveActivityItem>()
            val remainingLive = ArrayList<LiveActivityItem>(current.liveActivities.size)
            for (live in current.liveActivities) {
                if (live.key in keys) removedLive += live else remainingLive += live
            }
            if (removed.isEmpty() && removedLive.isEmpty()) return current

            val updatedCounts = HashMap(current.badgeCounts)
            for (item in removed) {
                val prevCount = updatedCounts[item.packageName] ?: 0
                if (prevCount <= 1) {
                    updatedCounts.remove(item.packageName)
                } else {
                    updatedCounts[item.packageName] = prevCount - 1
                }
            }
            for (live in removedLive) {
                if (!live.isOngoing) {
                    val prevCount = updatedCounts[live.packageName] ?: 0
                    if (prevCount <= 1) {
                        updatedCounts.remove(live.packageName)
                    } else {
                        updatedCounts[live.packageName] = prevCount - 1
                    }
                }
            }

            val remainingPackages = remaining.mapTo(HashSet()) { it.packageName }
            val updatedSummaries = current.packageSystemSummaries.filterKeys { it in remainingPackages }

            return current.copy(
                badgeCounts = updatedCounts,
                notifications = remaining,
                liveActivities = remainingLive,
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

        /**
         * Computes the duration until 8:00 PM tonight (or 9:00 AM tomorrow if already past 7:30 PM).
         */
        fun computeTonightSnoozeMs(
            nowMs: Long,
            timeZone: TimeZone = TimeZone.getDefault()
        ): Long {
            val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
            val evening = Calendar.getInstance(timeZone).apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 20)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val minGapMs = 30L * 60L * 1000L
            val targetMs = if (evening.timeInMillis - nowMs >= minGapMs) {
                evening.timeInMillis
            } else {
                cal.apply {
                    add(Calendar.DAY_OF_YEAR, 1)
                    set(Calendar.HOUR_OF_DAY, 9)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }
            return (targetMs - nowMs).coerceIn(15L * 60L * 1000L, 16L * 60L * 60L * 1000L)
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
        private val conferencingPackages = setOf(
            "com.cisco.wx2.android",
            "com.cisco.wx2",
            "com.cisco.webex.meetings",
            "com.cisco.webex.teams",
            "us.zoom.videomeetings",
            "com.microsoft.teams",
            "com.google.android.apps.tachyon",
            "com.google.android.apps.meetings",
            "com.slack",
            "com.discord",
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.thoughtcrime.securesms",
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "com.ringcentral.android",
            "com.gotomeeting",
            "com.skype.raider"
        )
        private val systemNoisePackages = setOf(
            "android",
            "com.android.systemui",
            "com.android.vending",
            "com.google.android.gms"
        )
        private val scorePattern = Regex("""\b\d{1,3}/\d{1,2}\b|\b\d{1,3}-\d{1,2}\b""")

        private fun isOngoingNoiseChannel(channelId: String): Boolean {
            val chanLower = channelId.lowercase()
            return chanLower.contains("vpn") ||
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
        }

        internal fun isConferencingPackage(packageName: String): Boolean {
            val lower = packageName.lowercase()
            return lower in conferencingPackages ||
                lower.startsWith("com.cisco.wx2") ||
                lower.startsWith("com.cisco.webex")
        }

        internal fun isActiveMeetingOrCallNotification(
            packageName: String,
            category: String,
            channelId: String,
            template: String,
            title: String,
            text: String
        ): Boolean {
            if (title.isBlank() && text.isBlank()) return false
            if (packageName in systemNoisePackages) return false
            if (template.contains("MediaStyle", ignoreCase = true)) return false

            val catLower = category.lowercase()
            if (catLower == Notification.CATEGORY_CALL || template.contains("CallStyle", ignoreCase = true)) {
                return true
            }

            val chanLower = channelId.lowercase()
            val combined = "$title $text".lowercase()
            val hasExplicitReturnPhrase = combined.contains("return to call") ||
                combined.contains("return to meeting") ||
                combined.contains("tap to return") ||
                combined.contains("ongoing call") ||
                combined.contains("call in progress") ||
                combined.contains("in a meeting") ||
                combined.contains("active meeting") ||
                combined.contains("meeting in progress")
            if (hasExplicitReturnPhrase) {
                return true
            }

            if (isConferencingPackage(packageName)) {
                val hasActiveMeetingText = combined.contains("meeting") ||
                    combined.contains("in a call") ||
                    combined.contains("active call") ||
                    combined.contains("video call") ||
                    combined.contains("audio call") ||
                    combined.contains("huddle") ||
                    combined.contains("voice connected") ||
                    combined.contains("sharing screen") ||
                    combined.contains("screen share") ||
                    combined.contains("on hold") ||
                    combined.contains("call muted") ||
                    combined.contains("speaking")
                if (hasActiveMeetingText) {
                    return true
                }
                val isNonCallNoiseChannel = chanLower.contains("vpn") ||
                    chanLower.contains("charging") ||
                    chanLower.contains("battery") ||
                    chanLower.contains("usb") ||
                    chanLower.contains("download") ||
                    chanLower.contains("sync") ||
                    chanLower.contains("backup") ||
                    chanLower.contains("push") ||
                    chanLower.contains("keepalive")
                if (!isNonCallNoiseChannel && (
                        chanLower.contains("call") ||
                            chanLower.contains("meeting") ||
                            chanLower.contains("conference") ||
                            chanLower.contains("huddle") ||
                            chanLower.contains("voice") ||
                            chanLower.contains("screenshare") ||
                            chanLower.contains("screen_share")
                        )
                ) {
                    return true
                }
            }
            return false
        }

        internal fun isLiveActivityNotification(
            packageName: String,
            category: String,
            channelId: String,
            template: String,
            title: String,
            text: String,
            flags: Int,
            shortCriticalText: String?,
            skipDomainCheck: Boolean = false
        ): Boolean {
            if (title.isBlank() && text.isBlank() && shortCriticalText.isNullOrBlank()) return false
            if (template.contains("MediaStyle", ignoreCase = true)) return false
            if (packageName in systemNoisePackages) return false

            // Check active calls/meetings BEFORE the generic foreground_service filter
            // because apps like Webex/Zoom/Teams often post active meetings on foreground-service channels.
            if (isActiveMeetingOrCallNotification(
                    packageName = packageName,
                    category = category,
                    channelId = channelId,
                    template = template,
                    title = title,
                    text = text
                )
            ) {
                return true
            }

            if (isOngoingNoiseChannel(channelId)) {
                return false
            }
            val chanLower = channelId.lowercase()

            if ((flags and FLAG_PROMOTED_ONGOING) != 0 ||
                !shortCriticalText.isNullOrBlank() ||
                template.contains("ProgressStyle", ignoreCase = true)
            ) {
                return true
            }
            if (packageName in sportsPackages) {
                return true
            }

            if (!skipDomainCheck && LiveActivityClassifier.detectDomainKind(packageName, channelId, title, text) != null) {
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

        private fun groupBucketId(sbn: StatusBarNotification): String {
            val g = sbn.groupKey.orEmpty()
            return "${sbn.user.hashCode()}|${sbn.packageName}|$g"
        }

        internal data class ExtractedNotificationContent(
            val title: String,
            val text: String,
            val expandedText: String? = null,
            val otpCandidates: List<String> = emptyList(),
            val isolatedOtpLines: List<String> = emptyList(),
            val actionTitles: List<String> = emptyList()
        )

        internal fun extractTitleAndText(extras: Bundle?): Pair<String, String> {
            val content = extractNotificationContent(extras, null)
            return content.title to content.text
        }

        @Suppress("DEPRECATION")
        internal fun extractNotificationContent(
            extras: Bundle?,
            actions: Array<Notification.Action>? = null
        ): ExtractedNotificationContent {
            val actionTitles = actions
                ?.mapNotNull { it?.title?.toString()?.trim()?.takeIf { t -> t.isNotEmpty() } }
                .orEmpty()
            if (extras == null) {
                return ExtractedNotificationContent("", "", null, emptyList(), emptyList(), actionTitles)
            }
            val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
            val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
            val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
            val summaryText = extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.trim().orEmpty()

            var messagingSender = ""
            var messagingText = ""
            val recentMessages = ArrayList<String>(2)
            val rawMessages = runCatching {
                extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            }.getOrNull()
            if (!rawMessages.isNullOrEmpty()) {
                for (i in rawMessages.lastIndex downTo 0) {
                    val msgBundle = rawMessages[i] as? Bundle ?: continue
                    val body = msgBundle.getCharSequence("text")?.toString()?.trim().orEmpty()
                    if (body.isNotEmpty()) {
                        if (messagingText.isEmpty()) {
                            messagingText = body
                            val personName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                runCatching {
                                    (msgBundle.getParcelable("sender_person") as? Person)?.name?.toString()?.trim()
                                }.getOrNull().orEmpty()
                            } else {
                                ""
                            }
                            messagingSender = personName.ifEmpty {
                                msgBundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
                            }
                        }
                        if (recentMessages.size < 2) {
                            recentMessages += body
                        } else {
                            break
                        }
                    }
                }
            }

            val inboxLines = ArrayList<String>(4)
            val lines = runCatching {
                extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            }.getOrNull()
            if (!lines.isNullOrEmpty()) {
                for (i in lines.lastIndex downTo 0) {
                    val line = lines[i]?.toString()?.trim().orEmpty()
                    if (line.isNotEmpty()) {
                        inboxLines += line
                        if (inboxLines.size >= 4) break
                    }
                }
            }
            val inboxLine = inboxLines.firstOrNull().orEmpty()

            val title = convTitle.ifEmpty {
                rawTitle.ifEmpty {
                    messagingSender.ifEmpty { subText }
                }
            }

            val formattedMessaging = when {
                messagingText.isEmpty() -> ""
                messagingSender.isNotEmpty() && !messagingSender.equals(title, ignoreCase = true) ->
                    "$messagingSender: $messagingText"
                else -> messagingText
            }

            val text = rawText.ifEmpty {
                bigText.ifEmpty {
                    formattedMessaging.ifEmpty {
                        inboxLine.ifEmpty {
                            if (subText.isNotEmpty() && subText != title) subText else ""
                        }
                    }
                }
            }

            val expandedText = when {
                bigText.isNotEmpty() && bigText != text -> bigText
                inboxLines.size > 1 -> inboxLines.asReversed().joinToString("\n")
                formattedMessaging.isNotEmpty() && formattedMessaging != text -> formattedMessaging
                else -> null
            }

            val otpCandidates = ArrayList<String>(6)
            if (bigText.isNotEmpty()) otpCandidates += bigText
            if (rawText.isNotEmpty()) otpCandidates += rawText
            if (convTitle.isNotEmpty()) otpCandidates += convTitle
            if (rawTitle.isNotEmpty()) otpCandidates += rawTitle
            if (subText.isNotEmpty()) otpCandidates += subText
            if (summaryText.isNotEmpty()) otpCandidates += summaryText

            val isolatedOtpLines = ArrayList<String>(recentMessages.size + inboxLines.size)
            for (msg in recentMessages) isolatedOtpLines += msg
            for (line in inboxLines) isolatedOtpLines += line

            return ExtractedNotificationContent(
                title = title,
                text = text,
                expandedText = expandedText,
                otpCandidates = otpCandidates,
                isolatedOtpLines = isolatedOtpLines,
                actionTitles = actionTitles
            )
        }

        private val communicationPackagePrefixes = listOf(
            "com.cisco.wx2",
            "com.microsoft.teams",
            "com.slack",
            "com.whatsapp",
            "org.telegram",
            "org.thoughtcrime.securesms",
            "com.discord",
            "com.google.android.apps.messaging",
            "com.google.android.apps.dynamite",
            "com.google.android.gm",
            "com.microsoft.office.outlook",
            "us.zoom.videomeetings",
            "com.snapchat.android",
            "com.facebook.orca"
        )

        private fun isKnownCommunicationPackage(pkg: String): Boolean {
            if (pkg.isBlank()) return false
            val lower = pkg.lowercase()
            return communicationPackagePrefixes.any { lower == it || lower.startsWith("$it.") }
        }

        internal fun isEligibleForNonOngoingLiveActivity(
            packageName: String,
            category: String,
            template: String,
            importance: Int,
            isMessagingStyle: Boolean,
            hasReplyAction: Boolean
        ): Boolean {
            if (isMessagingStyle || hasReplyAction) return false
            if (template.contains("MediaStyle", ignoreCase = true)) return false
            if (importance <= NotificationManager.IMPORTANCE_MIN) return false
            val catLower = category.lowercase()
            if (catLower == Notification.CATEGORY_MESSAGE ||
                catLower == Notification.CATEGORY_EMAIL ||
                catLower == Notification.CATEGORY_SOCIAL
            ) {
                return false
            }
            if (isKnownCommunicationPackage(packageName)) return false
            return true
        }

        internal fun sortLiveActivities(items: List<LiveActivityItem>): List<LiveActivityItem> =
            items.sortedWith(
                compareByDescending<LiveActivityItem> { it.isCallOrMeeting }
                    .thenByDescending { it.postTimeMs }
            )

        internal fun classifyPriority(
            category: String,
            channelId: String,
            groupKey: String,
            overrideGroupKey: String,
            importance: Int,
            isMessagingStyle: Boolean,
            packageName: String = ""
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
            if (chan == "android.app.news" ||
                combinedGroup.contains("newssection") ||
                chan == "news" ||
                chan.startsWith("news_") ||
                chan.endsWith("_news") ||
                chan.contains("breaking_news")
            ) {
                return NotificationPriority.NEWS
            }
            if (chan == "android.app.recs" ||
                combinedGroup.contains("recssection") ||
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
                (cat == Notification.CATEGORY_MESSAGE && importance >= NotificationManager.IMPORTANCE_DEFAULT) ||
                (isKnownCommunicationPackage(packageName) && importance >= NotificationManager.IMPORTANCE_DEFAULT)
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
