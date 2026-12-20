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
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.keepactive.KeepActiveRegistry
import com.orbit.launcher.keepactive.KeepActiveSession
import com.orbit.launcher.mindful.MindfulTimerManager
import com.orbit.launcher.mindful.MindfulTimerSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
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
        timeZone: TimeZone = TimeZone.getDefault()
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
    private val context: Context? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clockTick = MutableStateFlow(System.currentTimeMillis())
    val dateTick: StateFlow<Long> get() = clockTick

    @Volatile
    private var active = false
    private var receiverRegistered = false

    private val boundaryRunnable = Runnable {
        if (active) {
            clockTick.value = System.currentTimeMillis()
        }
    }

    private val timeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (!active) return
            clockTick.value = System.currentTimeMillis()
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

    val contextModes: StateFlow<ActiveContextModes> = combine(
        store.prefs,
        calendarSource.events,
        audioOutputSource.snapshot,
        bluetoothSource.devices,
        clockTick
    ) { prefs, events, audioOut, btDevices, _ ->
        val audioConnected = audioOut.activeKind != AudioRouteKind.PHONE || btDevices.isNotEmpty()
        ContextModeEngine.evaluate(
            prefs = prefs,
            nowMs = System.currentTimeMillis(),
            audioConnected = audioConnected,
            calendarEvents = events
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 1000L),
        initialValue = ActiveContextModes()
    )

    val cards: StateFlow<List<SmartspaceCard>> = combine(
        combine(
            store.prefs,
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
        clockTick
    ) { (prefs, notifs, events), (media, bt, audioOut), (mindful, keepActive, alarm), (batt, notes, extraTriple), _ ->
        val (weather, focusTimer, parkedCar) = extraTriple
        val nowMs = System.currentTimeMillis()
        if (active) {
            audioOutputSource.setMediaDiscoveryActive(media != null)
        }
        scheduleNextBoundary(nowMs, prefs, notifs, events, mindful, keepActive, alarm, focusTimer, parkedCar)
        SmartspacePrioritizer.buildCards(
            nowMs = nowMs,
            prefs = prefs,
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
            parkedCar = parkedCar
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 1000L),
        initialValue = emptyList()
    )

    fun onActive() {
        active = true
        val prefs = store.prefs.value
        if (prefs.smartspaceShowCalendar) calendarSource.onActive()
        if (prefs.smartspaceShowMedia) mediaSource.onActive()
        if (prefs.smartspaceShowBluetooth) bluetoothSource.onActive()
        if (prefs.smartspaceShowAlarm || prefs.smartspaceShowBattery) {
            localSignalsSource?.onActive()
        }
        audioOutputSource.onActive(fullDiscovery = mediaSource.media.value != null)
        registerTimeReceiver()
        clockTick.value = System.currentTimeMillis()
    }

    fun onInactive() {
        active = false
        mainHandler.removeCallbacks(boundaryRunnable)
        unregisterTimeReceiver()
        calendarSource.onInactive()
        mediaSource.onInactive()
        bluetoothSource.onInactive()
        localSignalsSource?.onInactive()
        audioOutputSource.onInactive()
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
        parkedCar: ParkedCarSession?
    ) {
        mainHandler.removeCallbacks(boundaryRunnable)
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
            parkedCar = parkedCar
        )
        val delayMs = (nextAt - nowMs + 250L).coerceIn(500L, 6L * 60L * 60L * 1000L)
        mainHandler.postDelayed(boundaryRunnable, delayMs)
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
