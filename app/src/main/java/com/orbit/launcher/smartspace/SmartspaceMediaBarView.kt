package com.orbit.launcher.smartspace

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.view.View
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.FocusTimerMode
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.LiveProgressInfo
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.PendingIntentHelper
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

internal object SmartspaceIntents {
    fun openClockAlarms(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openBatterySettings(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_POWER_USAGE_SUMMARY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openUrl(ctx: Context, url: String) {
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun openCalendarEvent(ctx: Context, eventId: Long) {
        runCatching {
            val uri = CalendarContract.Events.CONTENT_URI.buildUpon().appendPath(eventId.toString()).build()
            ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { openCalendarApp(ctx) }
    }

    fun openCalendarApp(ctx: Context) {
        runCatching {
            val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build()
            ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun formatTimeRange(startMs: Long, endMs: Long): String {
        val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        return "${fmt.format(Date(startMs))} – ${fmt.format(Date(endMs))}"
    }
}

internal object SmartspaceMediaBarView {

    fun renderFocusTimerCard(
        ctx: Context,
        hostView: View,
        views: SmartspaceCardViews,
        card: SmartspaceCard.FocusTimerCard,
        callbacks: SmartspaceCardCallbacks
    ) {
        views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_timer))
        views.titleView.fontFeatureSettings = "tnum"
        views.subtitleView.visibility = View.VISIBLE
        updateFocusTimerVisuals(views, card)

        val nowMs = System.currentTimeMillis()
        val done = card.isCompleted || (!card.isPaused && nowMs >= card.endsAtMs)
        if (done) {
            callbacks.cancelFocusTimerTick()
            views.dismissChipWrap.visibility = View.GONE
            views.dismissChipWrap.setOnClickListener(null)
            if (callbacks.lastCompletedTimerEndMs != card.endsAtMs) {
                callbacks.lastCompletedTimerEndMs = card.endsAtMs
                OrbitUi.haptic(hostView, HapticPreset.CONFIRM)
            }
            views.outputChipWrap.visibility = View.VISIBLE
            views.outputChip.setCompoundDrawablesRelative(null, null, null, null)
            views.outputChip.text = when (card.mode) {
                FocusTimerMode.POMODORO_FOCUS -> "${(card.breakDurationMs / 60_000L).coerceAtLeast(1)}m Break"
                FocusTimerMode.POMODORO_BREAK -> "Next Focus"
                FocusTimerMode.COUNTDOWN -> "Restart"
            }
            views.outputChipWrap.contentDescription = views.outputChip.text
            views.outputChipWrap.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                callbacks.onNextFocusTimerPhase?.invoke()
            }
            views.actionChipWrap.visibility = View.VISIBLE
            views.actionChip.text = ctx.getString(R.string.ws_done)
            views.actionChipWrap.contentDescription = ctx.getString(R.string.ws_dismiss_finished_timer)
            views.actionChipWrap.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TICK)
                callbacks.onStopFocusTimer?.invoke()
            }
            views.pillContainer.setOnClickListener { callbacks.onNextFocusTimerPhase?.invoke() }
        } else {
            // Keep at most 2 right-side controls (+5m and Stop) so countdown/label never crowd on narrow screens;
            // tapping the pill toggles Pause/Resume directly.
            views.outputChipWrap.visibility = View.GONE
            views.outputChipWrap.setOnClickListener(null)
            views.actionChipWrap.visibility = View.VISIBLE
            views.actionChip.text = ctx.getString(R.string.ws_str_5m)
            views.actionChipWrap.contentDescription = ctx.getString(R.string.ws_add_5_minutes_to_timer)
            views.actionChipWrap.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TICK)
                callbacks.onExtendFocusTimer?.invoke()
            }
            views.dismissChipWrap.visibility = View.VISIBLE
            views.dismissChipWrap.contentDescription = ctx.getString(R.string.ws_stop_timer)
            views.dismissChipWrap.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                callbacks.onStopFocusTimer?.invoke()
            }
            views.pillContainer.contentDescription = if (card.isPaused) "Resume timer" else "Pause timer"
            views.pillContainer.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TICK)
                callbacks.onToggleFocusTimerPause?.invoke()
            }
            if (!card.isPaused) {
                callbacks.scheduleFocusTimerTick(card)
            } else {
                callbacks.cancelFocusTimerTick()
            }
        }
    }

    fun updateFocusTimerVisuals(views: SmartspaceCardViews, card: SmartspaceCard.FocusTimerCard) {
        val nowMs = System.currentTimeMillis()
        val cap = card.durationMs.coerceAtLeast(0L)
        val remMs = if (card.isPaused) {
            card.pausedRemainingMs.coerceIn(0L, cap)
        } else {
            (card.endsAtMs - nowMs).coerceIn(0L, cap)
        }
        val done = card.isCompleted || (!card.isPaused && nowMs >= card.endsAtMs)
        val modeTitle = when (card.mode) {
            FocusTimerMode.POMODORO_FOCUS -> if (card.label.isNotBlank()) card.label else "Focus"
            FocusTimerMode.POMODORO_BREAK -> "Break"
            FocusTimerMode.COUNTDOWN -> if (card.label.isNotBlank()) card.label else "Timer"
        }
        views.titleView.text = if (done) {
            "$modeTitle done"
        } else {
            "${FocusTimerParser.formatMmSs(remMs)} • $modeTitle"
        }
        views.subtitleView.text = when {
            done && card.mode == FocusTimerMode.POMODORO_FOCUS ->
                "Session complete • Tap to start break"
            done && card.mode == FocusTimerMode.POMODORO_BREAK ->
                "Break complete • Ready for next focus"
            done -> "Countdown finished"
            card.isPaused -> "Paused • Tap to resume"
            card.mode == FocusTimerMode.POMODORO_FOCUS ->
                if (card.completedPomodoros > 0) "Pomodoro #${card.completedPomodoros + 1} • Tap to pause" else "Pomodoro • Tap to pause"
            card.mode == FocusTimerMode.POMODORO_BREAK -> "Break • Tap to pause"
            else -> "${FocusTimerParser.formatDurationCompact(card.durationMs)} • Tap to pause"
        }
        val pct = if (card.durationMs > 0L) {
            ((1f - (remMs.toFloat() / card.durationMs.toFloat())).coerceIn(0f, 1f) * 100f).roundToInt()
        } else {
            100
        }
        views.liveProgressBar.setProgressInfo(
            LiveProgressInfo(progress = if (done) 100 else pct, maxProgress = 100, indeterminate = false)
        )
        views.liveProgressBar.visibility = View.VISIBLE
    }

    fun renderMediaCard(
        ctx: Context,
        hostView: View,
        views: SmartspaceCardViews,
        palette: OrbitPalette,
        card: SmartspaceCard.MediaCard,
        callbacks: SmartspaceCardCallbacks
    ) {
        views.iconView.setImageDrawable(
            ContextCompat.getDrawable(
                ctx,
                if (card.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
            )
        )
        views.titleView.text = card.title
        views.subtitleView.text = card.artist.ifBlank { "Tap to return • Hold to skip" }
        views.subtitleView.visibility = View.VISIBLE
        views.outputChipWrap.visibility = View.VISIBLE
        views.outputChip.text = card.outputDeviceName
        views.outputChipWrap.contentDescription = "${ctx.getString(R.string.cd_audio_output)}: ${card.outputDeviceName}"
        val chipIcon = ContextCompat.getDrawable(
            ctx,
            OrbitUi.audioKindIconRes(card.outputKind, card.outputDeviceName)
        )?.mutate()
        chipIcon?.setBounds(0, 0, ctx.dp(14), ctx.dp(14))
        chipIcon?.setTint(palette.primary)
        views.outputChip.setCompoundDrawablesRelative(chipIcon, null, null, null)
        views.outputChipWrap.setOnClickListener {
            callbacks.onOpenAudioOutput?.invoke() ?: AudioOutputController.openSystemOutputSwitcher(ctx)
        }
        views.actionChipWrap.visibility = View.VISIBLE
        views.actionChip.text = if (card.isPlaying) "Pause" else "Play"
        views.actionChipWrap.contentDescription = if (card.isPlaying) "Pause ${card.title}" else "Play ${card.title}"
        views.actionChipWrap.setOnClickListener {
            OrbitUi.haptic(it, HapticPreset.TAP)
            views.actionChip.scaleX = 0.92f
            views.actionChip.scaleY = 0.92f
            SpringPhysics.releaseBounce(views.actionChip)
            callbacks.onMediaToggle?.invoke()
        }
        views.pillContainer.contentDescription = "Return to ${card.title}. Long press for next track."
        views.pillContainer.setOnClickListener {
            OrbitUi.haptic(hostView, HapticPreset.TAP)
            val opened = PendingIntentHelper.sendOrLaunchPackage(
                ctx,
                card.sessionActivity,
                card.packageName
            )
            if (!opened) {
                callbacks.onMediaToggle?.invoke()
            }
        }
        views.pillContainer.setOnLongClickListener {
            OrbitUi.haptic(hostView, HapticPreset.CONFIRM)
            callbacks.onMediaNext?.invoke()
            true
        }
    }

    fun renderBtBatteryCard(
        ctx: Context,
        views: SmartspaceCardViews,
        card: SmartspaceCard.BtBatteryCard,
        callbacks: SmartspaceCardCallbacks
    ) {
        views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_bluetooth))
        views.titleView.text = card.deviceName
        views.subtitleView.text = "Connected • ${card.batteryPercent}% battery • Tap to switch audio"
        views.subtitleView.visibility = View.VISIBLE
        views.actionChipWrap.visibility = View.VISIBLE
        views.actionChip.text = "${card.batteryPercent}%"
        views.actionChipWrap.contentDescription = "${ctx.getString(R.string.cd_audio_output)}: ${card.deviceName}"
        val openOutput = {
            callbacks.onOpenAudioOutput?.invoke() ?: AudioOutputController.openSystemOutputSwitcher(ctx)
            Unit
        }
        views.actionChipWrap.setOnClickListener { openOutput() }
        views.pillContainer.setOnClickListener { openOutput() }
    }

    fun renderBatteryStatusCard(
        ctx: Context,
        views: SmartspaceCardViews,
        card: SmartspaceCard.BatteryStatusCard
    ) {
        views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_battery))
        if (card.isCharging) {
            views.titleView.text = if (card.percent >= 100) "Charged • 100%" else "Charging • ${card.percent}%"
            val etaMins = if (card.chargeTimeRemainingMs > 60_000L) {
                (card.chargeTimeRemainingMs / 60_000L).toInt()
            } else 0
            views.subtitleView.text = when {
                card.percent >= 100 -> "Battery full"
                etaMins >= 60 -> "Full in ${etaMins / 60}h ${etaMins % 60}m"
                etaMins > 0 -> "Full in ${etaMins}m"
                else -> "Plugged in"
            }
        } else {
            views.titleView.text = "Low Battery • ${card.percent}%"
            views.subtitleView.text = ctx.getString(R.string.ws_consider_plugging_in_soon)
        }
        views.subtitleView.visibility = View.VISIBLE
        views.pillContainer.setOnClickListener { SmartspaceIntents.openBatterySettings(ctx) }
    }

    fun renderAmbientSongCard(
        ctx: Context,
        views: SmartspaceCardViews,
        card: SmartspaceCard.AmbientSongCard,
        callbacks: SmartspaceCardCallbacks
    ) {
        views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_music_note))
        views.titleView.text = card.songText
        views.subtitleView.text = ctx.getString(R.string.ws_now_playing_nearby)
        views.subtitleView.visibility = View.VISIBLE
        views.pillContainer.setOnClickListener {
            if (callbacks.cardCount() > 1) callbacks.cycleCard(+1)
        }
    }
}
