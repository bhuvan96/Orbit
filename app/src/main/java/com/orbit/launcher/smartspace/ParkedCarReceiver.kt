package com.orbit.launcher.smartspace

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.orbit.launcher.OrbitApp

class ParkedCarReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        if (intent?.action != ParkedCarController.ACTION_METER_EXPIRED) return
        val endsAtMs = intent.getLongExtra(ParkedCarController.EXTRA_METER_ENDS_AT_MS, 0L)
        val app = ctx.applicationContext as? OrbitApp ?: return
        app.graph.parkedCarController.onMeterAlarmFired(endsAtMs)
    }
}
