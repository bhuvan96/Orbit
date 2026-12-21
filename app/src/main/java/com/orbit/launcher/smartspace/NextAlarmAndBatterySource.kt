package com.orbit.launcher.smartspace

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NextAlarmInfo(
    val triggerTimeMs: Long
)

data class BatteryStatusInfo(
    val percent: Int,
    val isCharging: Boolean,
    val chargeTimeRemainingMs: Long = -1L
)

/**
 * Strictly onActive/onInactive gated local source for Next Alarm (AlarmManager)
 * and Battery / Charging ETA (ACTION_BATTERY_CHANGED). Zero background wake locks.
 */
class LocalSystemSignalsSource(private val context: Context) {

    private val appContext = context.applicationContext
    private val _nextAlarm = MutableStateFlow<NextAlarmInfo?>(null)
    val nextAlarm: StateFlow<NextAlarmInfo?> = _nextAlarm.asStateFlow()

    private val _battery = MutableStateFlow<BatteryStatusInfo?>(null)
    val battery: StateFlow<BatteryStatusInfo?> = _battery.asStateFlow()

    private val _lastUnpluggedAtMs = MutableStateFlow(0L)
    val lastUnpluggedAtMs: StateFlow<Long> = _lastUnpluggedAtMs.asStateFlow()

    @Volatile
    private var lastObservedCharging: Boolean? = null

    @Volatile
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> parseBatteryIntent(intent)
                AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> refreshAlarm()
            }
        }
    }

    fun onActive() {
        refreshAlarm()
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
        }
        val sticky = runCatching {
            val intent = ContextCompat.registerReceiver(
                appContext,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            registered = true
            intent
        }.getOrNull()
        if (sticky != null) {
            parseBatteryIntent(sticky)
        } else {
            val batt = runCatching {
                appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            }.getOrNull()
            if (batt != null) parseBatteryIntent(batt)
        }
    }

    fun onInactive() {
        if (!registered) return
        registered = false
        runCatching { appContext.unregisterReceiver(receiver) }
    }

    fun refreshAlarm() {
        val am = appContext.getSystemService(AlarmManager::class.java)
        val info = runCatching { am?.nextAlarmClock }.getOrNull()
        _nextAlarm.value = info?.triggerTime?.takeIf { it > 0L }?.let { NextAlarmInfo(it) }
    }

    private fun parseBatteryIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (level < 0) return
        val pct = ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0
        if (lastObservedCharging == true && !charging) {
            _lastUnpluggedAtMs.value = System.currentTimeMillis()
        }
        lastObservedCharging = charging
        val rawEtaMs = if (charging && pct < 100 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                appContext.getSystemService(BatteryManager::class.java)?.computeChargeTimeRemaining() ?: -1L
            }.getOrDefault(-1L)
        } else {
            -1L
        }
        val quantizedEtaMs = quantizeChargeEtaMs(rawEtaMs)
        val next = BatteryStatusInfo(
            percent = pct,
            isCharging = charging,
            chargeTimeRemainingMs = quantizedEtaMs
        )
        if (_battery.value != next) {
            _battery.value = next
        }
    }

    companion object {
        /**
         * Quantizes sub-minute charge ETA readings down to whole minutes so StateFlow equality
         * does not re-emit and rebuild Smartspace on every minor ACTION_BATTERY_CHANGED jitter.
         */
        fun quantizeChargeEtaMs(rawEtaMs: Long): Long {
            if (rawEtaMs < 60_000L) return -1L
            return (rawEtaMs / 60_000L) * 60_000L
        }
    }
}
