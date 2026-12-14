package com.orbit.launcher.smartspace

import com.orbit.launcher.core.OrbitStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * Orchestrates all Smartspace sources under strict onStart/onStop gating.
 * Zero wake locks, zero polling timers when inactive.
 */
class SmartspaceEngine(
    private val store: OrbitStore,
    val calendarSource: CalendarSource,
    val mediaSource: MediaSource,
    val bluetoothSource: BluetoothBatterySource,
    val audioOutputSource: AudioOutputSource
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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
        )
    ) { (prefs, notifs, events), (media, bt, audioOut) ->
        SmartspacePrioritizer.buildCards(
            nowMs = System.currentTimeMillis(),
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
        val prefs = store.prefs.value
        if (prefs.smartspaceShowCalendar) calendarSource.onActive()
        if (prefs.smartspaceShowMedia) mediaSource.onActive()
        if (prefs.smartspaceShowBluetooth) bluetoothSource.onActive()
        audioOutputSource.onActive()
    }

    fun onInactive() {
        calendarSource.onInactive()
        mediaSource.onInactive()
        bluetoothSource.onInactive()
        audioOutputSource.onInactive()
    }

    fun refreshPermissions() {
        onInactive()
        onActive()
    }
}
