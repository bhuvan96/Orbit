package com.orbit.launcher.smartspace

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.orbit.launcher.OrbitApp
import kotlinx.coroutines.launch

class FocusTimerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext as? OrbitApp ?: return
        val pending = goAsync()
        val endsAt = intent.getLongExtra(FocusTimerController.EXTRA_ENDS_AT_MS, 0L)
        val mode = intent.getStringExtra(FocusTimerController.EXTRA_MODE)
        val label = intent.getStringExtra(FocusTimerController.EXTRA_LABEL)
        val breakMs = intent.getLongExtra(
            FocusTimerController.EXTRA_BREAK_MS,
            FocusTimerParser.DEFAULT_POMO_BREAK_MS
        )

        app.graph.processScope.launch {
            try {
                app.graph.store.awaitLoaded()
                val controller = app.graph.focusTimer
                when (action) {
                    ACTION_FOCUS_TIMER_COMPLETED -> {
                        controller.onCompletionAlarmFired(endsAt, mode, label, breakMs)
                    }
                    ACTION_FOCUS_TIMER_EXTEND_5M -> {
                        controller.extendBy(5L * 60L * 1000L)
                    }
                    ACTION_FOCUS_TIMER_NEXT_PHASE -> {
                        controller.startNextPomodoroPhase()
                    }
                    ACTION_FOCUS_TIMER_STOP -> {
                        controller.stop()
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FOCUS_TIMER_COMPLETED = "com.orbit.launcher.action.FOCUS_TIMER_COMPLETED"
        const val ACTION_FOCUS_TIMER_EXTEND_5M = "com.orbit.launcher.action.FOCUS_TIMER_EXTEND_5M"
        const val ACTION_FOCUS_TIMER_NEXT_PHASE = "com.orbit.launcher.action.FOCUS_TIMER_NEXT_PHASE"
        const val ACTION_FOCUS_TIMER_STOP = "com.orbit.launcher.action.FOCUS_TIMER_STOP"
    }
}
