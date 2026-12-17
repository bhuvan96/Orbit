package com.orbit.launcher.mindful

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.orbit.launcher.OrbitApp

class MindfulTimerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext as? OrbitApp ?: return
        val manager = app.graph.mindfulTimer
        val pkg = intent?.getStringExtra(MindfulTimerManager.EXTRA_PACKAGE).orEmpty()
        val label = intent?.getStringExtra(MindfulTimerManager.EXTRA_LABEL).orEmpty().ifBlank { pkg }
        val minutes = intent?.getIntExtra(MindfulTimerManager.EXTRA_MINUTES, 5) ?: 5

        when (intent?.action) {
            ACTION_MINDFUL_EXPIRED -> {
                if (pkg.isNotBlank()) {
                    manager.onAlarmFired(pkg, label, minutes)
                }
            }

            ACTION_MINDFUL_GO_HOME -> {
                manager.cancelSession(pkg.takeIf { it.isNotBlank() })
                manager.navigateHome()
            }

            ACTION_MINDFUL_EXTEND_5M -> {
                if (pkg.isNotBlank()) {
                    manager.startSession(pkg, label, 5)
                }
            }
        }
    }

    companion object {
        const val ACTION_MINDFUL_EXPIRED = "com.orbit.launcher.action.MINDFUL_EXPIRED"
        const val ACTION_MINDFUL_GO_HOME = "com.orbit.launcher.action.MINDFUL_GO_HOME"
        const val ACTION_MINDFUL_EXTEND_5M = "com.orbit.launcher.action.MINDFUL_EXTEND_5M"
    }
}
