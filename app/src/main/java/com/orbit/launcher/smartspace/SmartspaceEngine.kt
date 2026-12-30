package com.orbit.launcher.smartspace

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.orbit.launcher.core.ActiveContextModes
import com.orbit.launcher.core.ContextModeEngine
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.core.RecentForegroundPackage
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.keepactive.KeepActiveRegistry
import com.orbit.launcher.keepactive.KeepActiveSession
import com.orbit.launcher.mindful.MindfulTimerManager
import com.orbit.launcher.mindful.MindfulTimerSession
import com.orbit.launcher.screenshot.FreshScreenshotItem
import com.orbit.launcher.screenshot.ScreenshotRadarSource
import com.orbit.launcher.search.ClipboardItem
import com.orbit.launcher.search.ClipboardVault
import com.orbit.launcher.core.FocusPrefs
import com.orbit.launcher.core.SmartspacePrefs
import com.orbit.launcher.core.focusView
import com.orbit.launcher.core.mapDistinct
import com.orbit.launcher.core.smartspaceView
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.TimeZone

/**
 * Pure calculator for the next exact Smartspace state-transition timestamp:
 * - Active Mindful Pause & Keep-Active minute countdown boundaries
 * - Pixel Now Playing ambient song TTL (10 minutes)
 * - Upcoming calendar event lead/start/end & minute urgency boundaries
 * - Next Alarm 12h window boundary
 * - Local midnight rollover for the date header
 */
object SmartspaceBoundaryScheduler {

    fun nextWakeupMs(
        nowMs: Long,
        prefs: OrbitPrefs,
        notifSnapshot: NotificationSnapshot,
        calendarEvents: List<CalendarEventItem>,
        mindfulSession: MindfulTimerSession? = null,
        keepActiveSession: KeepActiveSession? = null,
        nextAlarm: NextAlarmInfo? = null,
        focusTimerSession: FocusTimerSession? = null,
        parkedCar: ParkedCarSession? = null,
        lastUnpluggedAtMs: Long = 0L,
        latestClipboardItem: ClipboardItem? = null,
        placeCards: List<InstantPlaceCard> = emptyList(),
        freshScreenshot: FreshScreenshotItem? = null,
        navMemory: NavigationDestinationMemory? = null,
        timeZone: TimeZone = TimeZone.getDefault(),
        usePrecomputedPickup: Boolean = false,
        precomputedPickup: PickupCodeItem? = null
    ): Long {
        var earliest = nextMidnightMs(nowMs, timeZone)

        // Align minute countdown wakeups to exact minute-flip boundaries (zero drift)
        fun considerCountdown(targetMs: Long) {
            if (targetMs <= nowMs) return
            val remMs = targetMs - nowMs
            val nextFlip = nowMs + ((remMs - 1L) % 60_000L) + 1L
            if (nextFlip > nowMs && nextFlip < earliest) earliest = nextFlip
        }

        if (mindfulSession != null && mindfulSession.expiresAtMs > nowMs) {
            considerCountdown(mindfulSession.expiresAtMs)
            val exp = mindfulSession.expiresAtMs + 1L
            if (exp < earliest) earliest = exp
        }
        if (keepActiveSession != null && keepActiveSession.expiresAtMs > nowMs) {
            considerCountdown(keepActiveSession.expiresAtMs)
            val exp = keepActiveSession.expiresAtMs + 1L
            if (exp < earliest) earliest = exp
        }
        if (focusTimerSession != null && !focusTimerSession.isPaused && focusTimerSession.durationMs > 0L) {
            if (focusTimerSession.endsAtMs > nowMs) {
                val exp = focusTimerSession.endsAtMs + 1L
                if (exp < earliest) earliest = exp
            } else {
                val staleAt = focusTimerSession.endsAtMs + SmartspacePrioritizer.COMPLETED_FOCUS_TIMER_MAX_AGE_MS + 1L
                if (staleAt > nowMs && staleAt < earliest) earliest = staleAt
            }
        }
        if (prefs.smartspaceShowNotifications) {
            val hiddenPackages = SmartspacePrioritizer.extractHiddenPackages(prefs.hiddenApps)
            val digestSet = prefs.digestOnlyPackages
            for (live in notifSnapshot.liveActivities) {
                if (live.packageName in hiddenPackages || live.packageName in digestSet) continue
                if (live.expiresAtMs > nowMs) {
                    val liveExp = live.expiresAtMs + 1L
                    if (liveExp < earliest) earliest = liveExp
                }
            }
            for (item in notifSnapshot.notifications) {
                if (item.packageName in hiddenPackages || item.packageName in digestSet) continue
                if (SmartspacePrioritizer.isFreshOtpCandidate(item, nowMs)) {
                    val otpExp = item.postTimeMs + SmartspacePrioritizer.OTP_URGENT_WINDOW_MS + 1L
                    if (otpExp > nowMs && otpExp < earliest) earliest = otpExp
                }
            }
        }
        if (prefs.smartspaceShowCalendar) {
            for (ev in calendarEvents) {
                if (nowMs in (ev.startMs - SmartspacePrioritizer.MEETING_NOW_LEAD_MS) until ev.startMs) {
                    considerCountdown(ev.startMs)
                } else if (nowMs in ev.startMs until ev.endMs) {
                    considerCountdown(ev.endMs)
                } else if ((ev.startMs - nowMs) in 1L..(60L * 60L * 1000L)) {
                    considerCountdown(ev.startMs)
                }
            }
        }

        val song = notifSnapshot.nowPlaying
        if (song != null) {
            val songExpiry = song.capturedAtMs + SmartspacePrioritizer.AMBIENT_SONG_TTL_MS + 1L
            if (songExpiry > nowMs && songExpiry < earliest) {
                earliest = songExpiry
            }
        }

        if (prefs.smartspaceShowCalendar && calendarEvents.isNotEmpty()) {
            val calBoundary = CalendarSource.computeNextBoundaryMs(calendarEvents, nowMs)
            if (calBoundary != null && calBoundary > nowMs && calBoundary < earliest) {
                earliest = calBoundary
            }
        }

        if (prefs.smartspaceShowAlarm && nextAlarm != null) {
            val enterWindow = nextAlarm.triggerTimeMs - SmartspacePrioritizer.NEXT_ALARM_WINDOW_MS + 1L
            if (enterWindow > nowMs && enterWindow < earliest) earliest = enterWindow
            val alarmEnd = nextAlarm.triggerTimeMs + 1L
            if (alarmEnd > nowMs && alarmEnd < earliest) earliest = alarmEnd
        }

        val windDownAt = ContextModeEngine.nextWindDownBoundaryMs(prefs, nowMs, timeZone)
        if (windDownAt != null && windDownAt > nowMs && windDownAt < earliest) {
            earliest = windDownAt
        }

        if (prefs.parkedCarEnabled && parkedCar != null) {
            val ageMs = (nowMs - parkedCar.parkedAtMs).coerceAtLeast(0L)
            if (ageMs < 60L * 60_000L) {
                val nextElapsedFlip = nowMs + (60_000L - (ageMs % 60_000L)) + 1L
                if (nextElapsedFlip > nowMs && nextElapsedFlip < earliest) {
                    earliest = nextElapsedFlip
                }
            }
            if (parkedCar.meterEndsAtMs > nowMs) {
                considerCountdown(parkedCar.meterEndsAtMs)
                val meterExp = parkedCar.meterEndsAtMs + 1L
                if (meterExp < earliest) earliest = meterExp
            }
        }

        if (prefs.departureCardEnabled) {
            if (lastUnpluggedAtMs > 0L) {
                val unplugExp = lastUnpluggedAtMs + DepartureCardEngine.UNPLUG_CARD_TTL_MS + 1L
                if (unplugExp > nowMs && unplugExp < earliest) earliest = unplugExp
            }
            for (ev in calendarEvents) {
                if (!DepartureCardEngine.isPhysicalLocation(ev.location)) continue
                val leadEnter = ev.startMs - DepartureCardEngine.EVENT_DEPARTURE_LEAD_MS + 1L
                if (leadEnter > nowMs && leadEnter < earliest) earliest = leadEnter
                val evStart = ev.startMs + 1L
                if (evStart > nowMs && evStart < earliest) earliest = evStart
            }
        }

        if (prefs.clipboardIntentChipEnabled && latestClipboardItem != null) {
            val clipExp = latestClipboardItem.timestampMs + SmartspacePrioritizer.CLIPBOARD_ACTION_TTL_MS + 1L
            if (clipExp > nowMs && clipExp < earliest) earliest = clipExp
        }

        if (prefs.pickupRadarEnabled && prefs.smartspaceShowNotifications) {
            val pickup = if (usePrecomputedPickup) {
                precomputedPickup
            } else {
                val hiddenPackages = SmartspacePrioritizer.extractHiddenPackages(prefs.hiddenApps)
                PickupCodeRadarEngine.extract(
                    notifications = notifSnapshot.notifications,
                    hiddenPackages = hiddenPackages + prefs.digestOnlyPackages,
                    nowMs = nowMs
                )
            }
            pickup?.let {
                val pickupExp = it.postTimeMs + PickupCodeRadarEngine.TTL_MS + 1L
                if (pickupExp > nowMs && pickupExp < earliest) earliest = pickupExp
            }
        }

        if (prefs.screenshotRadarEnabled && freshScreenshot != null) {
            val shotExp = freshScreenshot.capturedAtMs + (ScreenshotRadarSource.MAX_AGE_SEC * 1000L) + 1L
            if (shotExp > nowMs && shotExp < earliest) earliest = shotExp
        }

        if (prefs.instantPlaceCardsEnabled && placeCards.isNotEmpty()) {
            if (navMemory != null) {
                val navExp = navMemory.capturedAtMs + InstantPlaceCardEngine.NAV_MEMORY_TTL_MS + 1L
                if (navExp > nowMs && navExp < earliest) earliest = navExp
            }
            for (ev in calendarEvents) {
                val enter = ev.startMs - InstantPlaceCardEngine.CALENDAR_LEAD_MS + 1L
                if (enter > nowMs && enter < earliest) earliest = enter
                val end = ev.endMs + 1L
                if (end > nowMs && end < earliest) earliest = end
            }
        }

        if (prefs.ghostActionsEnabled) {
            for (ev in calendarEvents) {
                if (!GhostActionEngine.isTravelEvent(ev)) continue
                val enter = ev.startMs - GhostActionEngine.TRAVEL_LEAD_MS + 1L
                if (enter > nowMs && enter < earliest) earliest = enter
                val end = ev.endMs + 1L
                if (end > nowMs && end < earliest) earliest = end
            }
        }

        return earliest
    }

    fun nextMidnightMs(nowMs: Long, timeZone: TimeZone = TimeZone.getDefault()): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }
}

/**
 * Orchestrates all Smartspace 2.0 sources under strict onStart/onStop gating.
 * Uses a single exact boundary wakeup while active; zero wake locks and zero polling when inactive.
 */
class SmartspaceEngine(
    private val store: OrbitStore,
    val calendarSource: CalendarSource,
    val mediaSource: MediaSource,
    val bluetoothSource: BluetoothBatterySource,
    val audioOutputSource: AudioOutputSource,
    val localSignalsSource: LocalSystemSignalsSource? = null,
    val mindfulTimer: MindfulTimerManager? = null,
    private val context: Context? = null,
    private val clipboardVault: ClipboardVault? = null,
    private val screenshotRadarSource: ScreenshotRadarSource? = null,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private fun effectivePrefs(raw: OrbitPrefs): OrbitPrefs = raw

    private data class ContextModesPrefsSlice(
        val focus: FocusPrefs,
        val autoMonochrome: Boolean,
        val smartAudioDockEnabled: Boolean
    )

    private data class SmartspaceCardsPrefsSlice(
        val smartspace: SmartspacePrefs,
        val focus: FocusPrefs,
        val autoMonochrome: Boolean,
        val smartAudioDockEnabled: Boolean,
        val onlineFeaturesEnabled: Boolean,
        val onlineWeatherEnabled: Boolean,
        val weatherUseFahrenheit: Boolean
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clockTick = MutableStateFlow(System.currentTimeMillis())
    @Volatile
    private var lastDateDayKey: Long = localDayKey(System.currentTimeMillis())
    private val _dateTick = MutableStateFlow(lastDateDayKey)
    val dateTick: StateFlow<Long> = _dateTick.asStateFlow()

    private fun localDayKey(nowMs: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMs
        return cal.get(Calendar.YEAR) * 1000L + cal.get(Calendar.DAY_OF_YEAR)
    }

    private fun updateDateTickIfNeeded(nowMs: Long, force: Boolean = false) {
        val key = localDayKey(nowMs)
        if (force || key != lastDateDayKey) {
            lastDateDayKey = key
            _dateTick.value = if (force) nowMs else key
        }
    }

    @Volatile
    private var active = false
    @Volatile
    private var checkInResumed = false
    private var receiverRegistered = false

    private val boundaryRunnable = Runnable {
        if (active) {
            val nowMs = System.currentTimeMillis()
            clockTick.value = nowMs
            updateDateTickIfNeeded(nowMs)
        }
    }

    private val checkInBoundaryRunnable = Runnable {
        if (active && checkInResumed) {
            val nowMs = System.currentTimeMillis()
            clockTick.value = nowMs
            updateDateTickIfNeeded(nowMs)
        }
    }

    private val timeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (!active) return
            val nowMs = System.currentTimeMillis()
            clockTick.value = nowMs
            updateDateTickIfNeeded(nowMs, force = true)
            if (store.prefs.value.smartspaceShowCalendar) {
                calendarSource.refresh()
            }
            localSignalsSource?.refreshAlarm()
        }
    }

    private val mindfulFlow: StateFlow<MindfulTimerSession?> =
        mindfulTimer?.activeSession ?: MutableStateFlow(null)

    private val alarmFlow: StateFlow<NextAlarmInfo?> =
        localSignalsSource?.nextAlarm ?: MutableStateFlow(null)

    private val batteryFlow: StateFlow<BatteryStatusInfo?> =
        localSignalsSource?.battery ?: MutableStateFlow(null)

    private val lastUnpluggedFlow: StateFlow<Long> =
        localSignalsSource?.lastUnpluggedAtMs ?: MutableStateFlow(0L)

    private val latestClipFlow: StateFlow<ClipboardItem?> =
        clipboardVault?.latestItem ?: MutableStateFlow(null)

    private val freshScreenshotFlow: StateFlow<FreshScreenshotItem?> =
        screenshotRadarSource?.latestScreenshot ?: MutableStateFlow(null)

    private val passiveLocation = MutableStateFlow<PassiveLocationFix?>(null)
    private val nearbyBrandHit = MutableStateFlow<NearbyBrandHit?>(null)
    @Volatile
    private var lastBrandCheckFix: PassiveLocationFix? = null
    private var passiveLocationJob: Job? = null
    @Volatile
    private var lastMediaPresent: Boolean? = null
    private val dismissedDepartureId = MutableStateFlow<String?>(null)
    private val dismissedClipboardText = MutableStateFlow<String?>(null)
    private val dismissedPlaceIds = MutableStateFlow<Set<String>>(emptySet())
    private val dismissedPickupKeys = MutableStateFlow<Set<String>>(emptySet())
    private val dismissedGhostIds = MutableStateFlow<Set<String>>(emptySet())
    private val recentAppForegroundMs = MutableStateFlow<Map<String, Long>>(emptyMap())
    private var recentUsageJob: Job? = null

    private data class ContextualSignalsState(
        val placeCards: List<InstantPlaceCard>,
        val passiveLocation: PassiveLocationFix?,
        val dismissedPlaceIds: Set<String>,
        val dismissedPickupKeys: Set<String>,
        val freshScreenshot: FreshScreenshotItem?,
        val dismissedGhostIds: Set<String>,
        val navMemory: NavigationDestinationMemory?,
        val nearbyBrandHit: NearbyBrandHit?
    )

    private val contextualSignalsFlow = combine(
        combine(store.placeCards, passiveLocation, dismissedPlaceIds, ::Triple),
        combine(dismissedPickupKeys, freshScreenshotFlow, dismissedGhostIds, ::Triple),
        combine(OrbitNotificationListener.navMemory, nearbyBrandHit, ::Pair)
    ) { (places, loc, dPlaces), (dPickups, shot, dGhosts), (nav, brandHit) ->
        ContextualSignalsState(
            placeCards = places,
            passiveLocation = loc,
            dismissedPlaceIds = dPlaces,
            dismissedPickupKeys = dPickups,
            freshScreenshot = shot,
            dismissedGhostIds = dGhosts,
            navMemory = nav,
            nearbyBrandHit = brandHit
        )
    }

    fun dismissDepartureCard(triggerId: String) {
        dismissedDepartureId.value = triggerId
    }

    fun dismissClipboardAction(clipText: String) {
        dismissedClipboardText.value = clipText
    }

    fun dismissPlaceCard(cardId: String) {
        dismissedPlaceIds.value = dismissedPlaceIds.value + cardId
    }

    fun dismissPickupCode(key: String) {
        dismissedPickupKeys.value = dismissedPickupKeys.value + key
    }

    fun dismissGhostAction(id: String) {
        dismissedGhostIds.value = dismissedGhostIds.value + id
    }

    fun updateRecentAppForeground(entries: List<RecentForegroundPackage>) {
        if (entries.isEmpty()) return
        val map = HashMap<String, Long>(entries.size)
        for (entry in entries) {
            if (entry.packageName.isNotBlank() && entry.lastForegroundMs > 0L) {
                map[entry.packageName] = entry.lastForegroundMs
            }
        }
        recentAppForegroundMs.value = map
    }

    private fun refreshRecentAppForegroundIfPermitted() {
        val ctx = context ?: return
        if (!effectivePrefs(store.prefs.value).smartCheckInEnabled) return
        if (!UsageAccessSource.hasPermission(ctx)) {
            if (recentAppForegroundMs.value.isNotEmpty()) {
                recentAppForegroundMs.value = emptyMap()
            }
            return
        }
        recentUsageJob?.cancel()
        recentUsageJob = scope.launch(Dispatchers.IO) {
            val entries = UsageAccessSource.getRecentForegroundEntries(ctx, limit = 24)
            val map = HashMap<String, Long>(entries.size)
            for (entry in entries) {
                if (entry.packageName.isNotBlank() && entry.lastForegroundMs > 0L) {
                    map[entry.packageName] = entry.lastForegroundMs
                }
            }
            recentAppForegroundMs.value = map
        }
    }

    fun refreshPassiveLocation() {
        val ctx = context ?: return
        val prefs = store.prefs.value
        val placeList = store.placeCards.value
        if (!prefs.instantPlaceCardsEnabled || placeList.isEmpty()) {
            passiveLocationJob?.cancel()
            if (passiveLocation.value != null) passiveLocation.value = null
            if (nearbyBrandHit.value != null) nearbyBrandHit.value = null
            return
        }
        passiveLocationJob?.cancel()
        passiveLocationJob = scope.launch(Dispatchers.IO) {
            val fix = InstantPlaceCardEngine.readPassiveLocation(ctx)
            passiveLocation.value = fix

            if (fix != null &&
                prefs.onlineFeaturesEnabled &&
                placeList.any { it.enabled && it.matchAnyBranchOnline }
            ) {
                val nowMs = System.currentTimeMillis()
                val offlineMatch = InstantPlaceCardEngine.evaluate(
                    cards = placeList,
                    location = fix,
                    calendarEvents = calendarSource.events.value,
                    nowMs = nowMs,
                    dismissedCardIds = dismissedPlaceIds.value,
                    navMemory = OrbitNotificationListener.navMemory.value,
                    nearbyBrandHit = null
                )
                if (offlineMatch == null &&
                    InstantPlaceCardEngine.shouldRunOnlineBrandCheck(lastBrandCheckFix, fix, nowMs)
                ) {
                    val checkTimeMs = System.currentTimeMillis()
                    val hit = InstantPlaceCardEngine.queryAnyBranchNearby(
                        context = ctx,
                        cards = store.placeCards.value,
                        location = fix,
                        nowMs = checkTimeMs
                    )
                    lastBrandCheckFix = PassiveLocationFix(fix.latitude, fix.longitude, checkTimeMs)
                    nearbyBrandHit.value = hit
                }
            }
        }
    }

    private val contextModesPrefsSlice = store.prefs.mapDistinct { p ->
        ContextModesPrefsSlice(
            focus = p.focusView,
            autoMonochrome = p.autoMonochrome,
            smartAudioDockEnabled = p.smartAudioDockEnabled
        )
    }

    private val smartspaceCardsPrefsSlice = store.prefs.mapDistinct { p ->
        SmartspaceCardsPrefsSlice(
            smartspace = p.smartspaceView,
            focus = p.focusView,
            autoMonochrome = p.autoMonochrome,
            smartAudioDockEnabled = p.smartAudioDockEnabled,
            onlineFeaturesEnabled = p.onlineFeaturesEnabled,
            onlineWeatherEnabled = p.onlineWeatherEnabled,
            weatherUseFahrenheit = p.weatherUseFahrenheit
        )
    }

    private val smartCheckInPrefsSlice = store.prefs.mapDistinct { p ->
        p.smartspaceView to p.focusView
    }

    val contextModes: StateFlow<ActiveContextModes> = combine(
        contextModesPrefsSlice,
        calendarSource.events,
        audioOutputSource.snapshot,
        bluetoothSource.devices,
        clockTick
    ) { _, events, audioOut, btDevices, _ ->
        val audioConnected = audioOut.activeKind != AudioRouteKind.PHONE || btDevices.isNotEmpty()
        ContextModeEngine.evaluate(
            prefs = store.prefs.value,
            nowMs = System.currentTimeMillis(),
            audioConnected = audioConnected,
            calendarEvents = events
        )
    }.flowOn(computeDispatcher).stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 1000L),
        initialValue = ActiveContextModes()
    )

    val cards: StateFlow<List<SmartspaceCard>> = combine(
        combine(
            smartspaceCardsPrefsSlice,
            OrbitNotificationListener.snapshot,
            calendarSource.events,
            ::Triple
        ),
        combine(
            mediaSource.media,
            bluetoothSource.devices,
            audioOutputSource.snapshot,
            ::Triple
        ),
        combine(
            mindfulFlow,
            KeepActiveRegistry.session,
            alarmFlow,
            ::Triple
        ),
        combine(
            batteryFlow,
            store.notes,
            combine(store.weatherCache, store.focusTimer, store.parkedCar, ::Triple),
            ::Triple
        ),
        combine(
            clockTick,
            combine(lastUnpluggedFlow, dismissedDepartureId, ::Pair),
            combine(latestClipFlow, dismissedClipboardText, store.fxCache, ::Triple),
            combine(contextualSignalsFlow, contextModes, ::Pair)
        ) { tick, dep, clip, tailPair ->
            arrayOf(tick, dep, clip, tailPair)
        }
    ) { (_, notifs, events), (media, bt, audioOut), (mindful, keepActive, alarm), (batt, notes, extraTriple), tailArr ->
        val (weather, focusTimer, parkedCar) = extraTriple
        @Suppress("UNCHECKED_CAST")
        val departurePair = tailArr[1] as Pair<Long, String?>
        @Suppress("UNCHECKED_CAST")
        val clipTriple = tailArr[2] as Triple<ClipboardItem?, String?, com.orbit.launcher.core.CachedFxRates?>
        @Suppress("UNCHECKED_CAST")
        val tailPair = tailArr[3] as Pair<ContextualSignalsState, ActiveContextModes>
        val (lastUnpluggedAtMs, dismissedDepId) = departurePair
        val (latestClip, dismissedClipText, fxRates) = clipTriple
        val (ctxSignals, ctxModes) = tailPair
        val nowMs = System.currentTimeMillis()
        val hasMedia = media != null
        if (hasMedia != lastMediaPresent) {
            lastMediaPresent = hasMedia
            mainHandler.post {
                if (active) {
                    audioOutputSource.setMediaDiscoveryActive(hasMedia)
                }
            }
        }
        val gatedPrefs = effectivePrefs(store.prefs.value)
        val builtCards = SmartspacePrioritizer.buildCards(
            nowMs = nowMs,
            prefs = gatedPrefs,
            notifSnapshot = notifs,
            calendarEvents = events,
            media = media,
            btDevices = bt,
            audioOutput = audioOut,
            mindfulSession = mindful,
            keepActiveSession = keepActive,
            nextAlarm = alarm,
            batteryStatus = batt,
            quickNotes = notes,
            weatherSnapshot = weather,
            focusTimerSession = focusTimer,
            parkedCar = parkedCar,
            effectiveFocusMode = ctxModes.effectiveFocusMode,
            lastUnpluggedAtMs = lastUnpluggedAtMs,
            dismissedDepartureId = dismissedDepId,
            latestClipboardItem = latestClip,
            dismissedClipboardText = dismissedClipText,
            fxRates = fxRates,
            placeCards = ctxSignals.placeCards,
            passiveLocation = ctxSignals.passiveLocation,
            dismissedPlaceCardIds = ctxSignals.dismissedPlaceIds,
            dismissedPickupKeys = ctxSignals.dismissedPickupKeys,
            freshScreenshot = ctxSignals.freshScreenshot,
            dismissedGhostIds = ctxSignals.dismissedGhostIds,
            navMemory = ctxSignals.navMemory,
            nearbyBrandHit = ctxSignals.nearbyBrandHit
        )
        val extractedPickup = builtCards.firstOrNull { it is SmartspaceCard.PickupCodeCard }
            ?.let { (it as SmartspaceCard.PickupCodeCard).item }
        scheduleNextBoundary(
            nowMs = nowMs,
            prefs = gatedPrefs,
            notifs = notifs,
            events = events,
            mindful = mindful,
            keepActive = keepActive,
            alarm = alarm,
            focusTimer = focusTimer,
            parkedCar = parkedCar,
            lastUnpluggedAtMs = lastUnpluggedAtMs,
            latestClipboardItem = latestClip,
            placeCards = ctxSignals.placeCards,
            freshScreenshot = ctxSignals.freshScreenshot,
            navMemory = ctxSignals.navMemory,
            usePrecomputedPickup = true,
            precomputedPickup = extractedPickup
        )
        builtCards
    }.flowOn(computeDispatcher).stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 1000L),
        initialValue = emptyList()
    )

    val smartCheckIn: StateFlow<SmartCheckInPrompt?> = combine(
        combine(smartCheckInPrefsSlice, OrbitNotificationListener.snapshot, store.parkedCar, ::Triple),
        combine(store.notes, calendarSource.events, contextModes, ::Triple),
        combine(store.smartCheckInState, recentAppForegroundMs, clockTick, ::Triple)
    ) { (_, notifs, parkedCar), (notes, events, ctxModes), (snoozeState, recentFg, _) ->
        val gatedPrefs = effectivePrefs(store.prefs.value)
        val nowMs = System.currentTimeMillis()
        val livePkgs = notifs.liveActivities.mapTo(HashSet()) { it.packageName }
        scheduleNextCheckInBoundary(
            nowMs = nowMs,
            prefs = gatedPrefs,
            parkedCar = parkedCar,
            notifs = notifs,
            liveActivityPackages = livePkgs,
            notes = notes,
            snoozeState = snoozeState
        )
        SmartCheckInEngine.evaluate(
            prefs = gatedPrefs,
            nowMs = nowMs,
            parkedCar = parkedCar,
            notifications = notifs.notifications,
            liveActivityPackages = livePkgs,
            notes = notes,
            calendarEvents = events,
            effectiveFocusMode = ctxModes.effectiveFocusMode,
            isWindDownActive = ctxModes.windDownActive,
            snoozeState = snoozeState,
            recentAppForegroundMs = recentFg
        )
    }.flowOn(computeDispatcher).stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 1000L),
        initialValue = null
    )

    private fun activateSignalSourcesForEffectivePrefs(prefs: OrbitPrefs) {
        if (prefs.smartspaceShowCalendar ||
            prefs.departureCardEnabled ||
            (prefs.instantPlaceCardsEnabled && store.placeCards.value.isNotEmpty()) ||
            prefs.ghostActionsEnabled ||
            (prefs.smartCheckInEnabled && prefs.focusMode == FocusMode.WORK)
        ) {
            calendarSource.onActive()
        }
        if (prefs.smartspaceShowMedia || prefs.ghostActionsEnabled) mediaSource.onActive()
        if (prefs.smartspaceShowBluetooth || prefs.departureCardEnabled) bluetoothSource.onActive()
        if (prefs.smartspaceShowAlarm || prefs.smartspaceShowBattery || prefs.departureCardEnabled) {
            localSignalsSource?.onActive()
        }
        audioOutputSource.onActive(fullDiscovery = mediaSource.media.value != null)
        refreshPassiveLocation()
        refreshRecentAppForegroundIfPermitted()
    }

    fun onActive() {
        active = true
        checkInResumed = true
        val prefs = effectivePrefs(store.prefs.value)
        activateSignalSourcesForEffectivePrefs(prefs)
        screenshotRadarSource?.refreshIfFresh(prefs.screenshotRadarEnabled)
        registerTimeReceiver()
        val nowMs = System.currentTimeMillis()
        clockTick.value = nowMs
        updateDateTickIfNeeded(nowMs)
    }

    fun pauseCheckInWakeup() {
        checkInResumed = false
        mainHandler.removeCallbacks(checkInBoundaryRunnable)
    }

    fun resumeCheckInWakeup() {
        checkInResumed = true
        if (active) {
            refreshRecentAppForegroundIfPermitted()
            val nowMs = System.currentTimeMillis()
            clockTick.value = nowMs
            updateDateTickIfNeeded(nowMs)
        }
    }

    fun onInactive() {
        active = false
        checkInResumed = false
        passiveLocationJob?.cancel()
        passiveLocationJob = null
        recentUsageJob?.cancel()
        recentUsageJob = null
        mainHandler.removeCallbacks(boundaryRunnable)
        mainHandler.removeCallbacks(checkInBoundaryRunnable)
        unregisterTimeReceiver()
        calendarSource.onInactive()
        mediaSource.onInactive()
        bluetoothSource.onInactive()
        localSignalsSource?.onInactive()
        audioOutputSource.onInactive()
        screenshotRadarSource?.onInactive()
    }

    fun refreshPermissions() {
        onInactive()
        onActive()
    }

    private fun scheduleNextBoundary(
        nowMs: Long,
        prefs: OrbitPrefs,
        notifs: NotificationSnapshot,
        events: List<CalendarEventItem>,
        mindful: MindfulTimerSession?,
        keepActive: KeepActiveSession?,
        alarm: NextAlarmInfo?,
        focusTimer: FocusTimerSession?,
        parkedCar: ParkedCarSession?,
        lastUnpluggedAtMs: Long,
        latestClipboardItem: ClipboardItem?,
        placeCards: List<InstantPlaceCard>,
        freshScreenshot: FreshScreenshotItem?,
        navMemory: NavigationDestinationMemory?,
        usePrecomputedPickup: Boolean = false,
        precomputedPickup: PickupCodeItem? = null
    ) {
        if (!active) return
        val nextAt = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = nowMs,
            prefs = prefs,
            notifSnapshot = notifs,
            calendarEvents = events,
            mindfulSession = mindful,
            keepActiveSession = keepActive,
            nextAlarm = alarm,
            focusTimerSession = focusTimer,
            parkedCar = parkedCar,
            lastUnpluggedAtMs = lastUnpluggedAtMs,
            latestClipboardItem = latestClipboardItem,
            placeCards = placeCards,
            freshScreenshot = freshScreenshot,
            navMemory = navMemory,
            usePrecomputedPickup = usePrecomputedPickup,
            precomputedPickup = precomputedPickup
        )
        val delayMs = (nextAt - nowMs + 250L).coerceIn(500L, 6L * 60L * 60L * 1000L)
        mainHandler.post {
            mainHandler.removeCallbacks(boundaryRunnable)
            if (!active) return@post
            mainHandler.postDelayed(boundaryRunnable, delayMs)
        }
    }

    private fun scheduleNextCheckInBoundary(
        nowMs: Long,
        prefs: OrbitPrefs,
        parkedCar: ParkedCarSession?,
        notifs: NotificationSnapshot,
        liveActivityPackages: Set<String>,
        notes: List<com.orbit.launcher.core.QuickNote>,
        snoozeState: SmartCheckInSnoozeState
    ) {
        if (!active || !checkInResumed || !prefs.smartCheckInEnabled) {
            mainHandler.post { mainHandler.removeCallbacks(checkInBoundaryRunnable) }
            return
        }
        val nextAt = SmartCheckInEngine.nextThresholdWakeupMs(
            prefs = prefs,
            nowMs = nowMs,
            parkedCar = parkedCar,
            notifications = notifs.notifications,
            liveActivityPackages = liveActivityPackages,
            notes = notes,
            snoozeState = snoozeState
        )
        if (nextAt == Long.MAX_VALUE) {
            mainHandler.post { mainHandler.removeCallbacks(checkInBoundaryRunnable) }
            return
        }
        val delayMs = (nextAt - nowMs + 250L).coerceIn(500L, 6L * 60L * 60L * 1000L)
        mainHandler.post {
            mainHandler.removeCallbacks(checkInBoundaryRunnable)
            if (!active || !checkInResumed) return@post
            mainHandler.postDelayed(checkInBoundaryRunnable, delayMs)
        }
    }

    private fun registerTimeReceiver() {
        val ctx = context?.applicationContext ?: return
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                ctx,
                timeChangeReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
    }

    private fun unregisterTimeReceiver() {
        val ctx = context?.applicationContext ?: return
        if (!receiverRegistered) return
        receiverRegistered = false
        runCatching { ctx.unregisterReceiver(timeChangeReceiver) }
    }
}
