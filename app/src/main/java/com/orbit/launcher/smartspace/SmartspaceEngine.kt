package com.orbit.launcher.smartspace

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStore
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
 * - OTP expiry (3 minutes)
 * - Pixel Now Playing ambient song TTL (10 minutes)
 * - Upcoming calendar event lead/start/end boundaries (including 15-min pre-meeting lead)
 * - Local midnight rollover for the AmbientDateCard
 */
object SmartspaceBoundaryScheduler {

    fun nextWakeupMs(
        nowMs: Long,
        prefs: OrbitPrefs,
        notifSnapshot: NotificationSnapshot,
        calendarEvents: List<CalendarEventItem>,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        var earliest = nextMidnightMs(nowMs, timeZone)

        val otp = notifSnapshot.otpAlert
        if (prefs.smartspaceShowNotifications && otp != null) {
            val otpExpiry = otp.capturedAtMs + OrbitNotificationListener.OTP_TTL_MS + 1L
            if (otpExpiry > nowMs && otpExpiry < earliest) {
                earliest = otpExpiry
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
 * Orchestrates all Smartspace sources under strict onStart/onStop gating.
 * Uses a single exact boundary wakeup while active; zero wake locks and zero polling when inactive.
 */
class SmartspaceEngine(
    private val store: OrbitStore,
    val calendarSource: CalendarSource,
    val mediaSource: MediaSource,
    val bluetoothSource: BluetoothBatterySource,
    val audioOutputSource: AudioOutputSource,
    private val context: Context? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clockTick = MutableStateFlow(System.currentTimeMillis())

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
        }
    }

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
        clockTick
    ) { (prefs, notifs, events), (media, bt, audioOut), _ ->
        val nowMs = System.currentTimeMillis()
        if (active) {
            audioOutputSource.setMediaDiscoveryActive(media != null)
        }
        scheduleNextBoundary(nowMs, prefs, notifs, events)
        SmartspacePrioritizer.buildCards(
            nowMs = nowMs,
            prefs = prefs,
            notifSnapshot = notifs,
            calendarEvents = events,
            media = media,
            btDevices = bt,
            audioOutput = audioOut
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 1000L),
        initialValue = listOf(SmartspaceCard.AmbientDateCard(dateText = ""))
    )

    fun onActive() {
        active = true
        val prefs = store.prefs.value
        if (prefs.smartspaceShowCalendar) calendarSource.onActive()
        if (prefs.smartspaceShowMedia) mediaSource.onActive()
        if (prefs.smartspaceShowBluetooth) bluetoothSource.onActive()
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
        events: List<CalendarEventItem>
    ) {
        mainHandler.removeCallbacks(boundaryRunnable)
        if (!active) return
        val nextAt = SmartspaceBoundaryScheduler.nextWakeupMs(nowMs, prefs, notifs, events)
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
