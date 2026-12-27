package com.orbit.launcher.smartspace

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.PersistableBundle
import android.text.TextUtils
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.PendingIntentHelper
import com.orbit.launcher.core.PlaceCardActionType
import com.orbit.launcher.edge.ClipboardIntentAction
import com.orbit.launcher.keepactive.KeepActiveStatus
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class SmartspaceCardViews(
    val pillContainer: SwipeablePillLayout,
    val iconView: ImageView,
    val titleView: TextView,
    val subtitleView: TextView,
    val liveProgressBar: LiveProgressBarView,
    val outputChipWrap: FrameLayout,
    val outputChip: TextView,
    val actionChipWrap: FrameLayout,
    val actionChip: TextView,
    val dismissChipWrap: FrameLayout,
    val dismissChip: TextView
)

internal interface SmartspaceCardCallbacks {
    val onMediaToggle: (() -> Unit)?
    val onMediaNext: (() -> Unit)?
    val onOpenAudioOutput: (() -> Unit)?
    val onCancelMindfulTimer: ((String) -> Unit)?
    val onStopKeepActive: (() -> Unit)?
    val onResumeKeepActive: (() -> Unit)?
    val onExtendKeepActive: (() -> Unit)?
    val onExpandAppNotifications: ((packageName: String, anchorRectInWindow: Rect) -> Unit)?
    val onTogglePinnedNoteDone: ((String) -> Unit)?
    val onUnpinNote: ((String) -> Unit)?
    val onToggleFocusTimerPause: (() -> Unit)?
    val onExtendFocusTimer: (() -> Unit)?
    val onStopFocusTimer: (() -> Unit)?
    val onNextFocusTimerPhase: (() -> Unit)?
    val onParkedCarClick: (() -> Unit)?
    val onParkedCarClear: (() -> Unit)?
    val onClipboardAction: ((SmartspaceCard.ClipboardActionCard) -> Unit)?
    val onClipboardDismiss: ((String) -> Unit)?
    val onDepartureNavigate: ((String) -> Unit)?
    val onDepartureDismiss: ((String) -> Unit)?
    val onPlacePassClick: ((SmartspaceCard.PlacePassCard) -> Unit)?
    val onPlacePassDismiss: ((String) -> Unit)?
    val onPickupCodeClick: ((SmartspaceCard.PickupCodeCard) -> Unit)?
    val onPickupCodeDismiss: ((String) -> Unit)?
    val onScreenshotRadarClick: ((SmartspaceCard.ScreenshotRadarCard) -> Unit)?
    val onScreenshotRadarDismiss: ((Long) -> Unit)?
    val onGhostActionClick: ((SmartspaceCard.GhostActionCard) -> Unit)?
    val onGhostActionDismiss: ((String) -> Unit)?
    var lastCompletedTimerEndMs: Long
    fun cardCount(): Int
    fun cycleCard(delta: Int)
    fun scheduleFocusTimerTick(card: SmartspaceCard.FocusTimerCard)
    fun cancelFocusTimerTick()
}

internal object SmartspaceCardRenderer {

    fun render(
        ctx: Context,
        hostView: View,
        views: SmartspaceCardViews,
        palette: OrbitPalette,
        card: SmartspaceCard,
        callbacks: SmartspaceCardCallbacks
    ) {
        views.outputChipWrap.visibility = View.GONE
        views.outputChipWrap.setOnClickListener(null)
        views.outputChipWrap.contentDescription = null
        views.outputChip.setCompoundDrawablesRelative(null, null, null, null)
        views.actionChipWrap.visibility = View.GONE
        views.actionChipWrap.setOnClickListener(null)
        views.actionChipWrap.contentDescription = null
        views.actionChip.maxWidth = Int.MAX_VALUE
        views.dismissChipWrap.visibility = View.GONE
        views.dismissChipWrap.setOnClickListener(null)
        views.liveProgressBar.visibility = View.GONE
        views.titleView.fontFeatureSettings = null
        views.pillContainer.contentDescription = null
        views.pillContainer.setOnClickListener(null)
        views.pillContainer.setOnLongClickListener(null)

        when (card) {
            is SmartspaceCard.KeepActiveCard -> {
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_timer))
                val stateTag = when (card.status) {
                    KeepActiveStatus.PAUSED_CALL -> "Paused (Call)"
                    KeepActiveStatus.PAUSED_SWITCHED_APP -> "Paused"
                    KeepActiveStatus.RUNNING -> if (card.shieldActive) "Pocket Shield" else "Active"
                }
                views.titleView.text = "${card.appLabel} • ${card.remainingMinutes}m left"
                views.subtitleView.text = "Keep Active • $stateTag • Tap to open"
                views.subtitleView.visibility = View.VISIBLE

                views.outputChipWrap.visibility = View.VISIBLE
                views.outputChip.text = ctx.getString(R.string.ws_str_10m)
                views.outputChipWrap.contentDescription = ctx.getString(R.string.ws_extend_keep_active_by_10_minutes)
                views.outputChipWrap.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TICK)
                    callbacks.onExtendKeepActive?.invoke()
                }
                views.actionChipWrap.visibility = View.VISIBLE
                views.actionChip.text = ctx.getString(R.string.ws_stop)
                views.actionChipWrap.contentDescription = ctx.getString(R.string.ws_stop_keep_active)
                views.actionChipWrap.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    callbacks.onStopKeepActive?.invoke()
                }
                views.pillContainer.setOnClickListener { callbacks.onResumeKeepActive?.invoke() }
            }

            is SmartspaceCard.MindfulTimerCard -> {
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_timer))
                views.titleView.text = "${card.appLabel} • ${card.remainingMinutes}m left"
                views.subtitleView.text = ctx.getString(R.string.ws_mindful_pause_timer_active)
                views.subtitleView.visibility = View.VISIBLE
                views.actionChipWrap.visibility = View.VISIBLE
                views.actionChip.text = ctx.getString(R.string.ws_end)
                views.actionChipWrap.contentDescription = ctx.getString(R.string.ws_end_mindful_pause_timer)
                views.actionChipWrap.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    callbacks.onCancelMindfulTimer?.invoke(card.packageName)
                }
                views.pillContainer.setOnClickListener {
                    if (callbacks.cardCount() > 1) callbacks.cycleCard(+1)
                }
            }

            is SmartspaceCard.FocusTimerCard ->
                SmartspaceMediaBarView.renderFocusTimerCard(ctx, hostView, views, card, callbacks)

            is SmartspaceCard.MeetingNowCard -> {
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_video_call))
                views.titleView.text = card.title
                views.subtitleView.text = card.relativeLabel.ifBlank { SmartspaceIntents.formatTimeRange(card.startMs, card.endMs) }
                views.subtitleView.visibility = View.VISIBLE
                if (card.meetingLink != null) {
                    views.actionChipWrap.visibility = View.VISIBLE
                    views.actionChip.text = "Join ${card.meetingLink.provider}"
                    views.actionChipWrap.contentDescription = "Join ${card.meetingLink.provider} meeting"
                    views.actionChipWrap.setOnClickListener { SmartspaceIntents.openUrl(ctx, card.meetingLink.url) }
                }
                views.pillContainer.setOnClickListener { SmartspaceIntents.openCalendarEvent(ctx, card.eventId) }
            }

            is SmartspaceCard.LiveActivityCard ->
                renderLiveActivityCard(ctx, hostView, views, palette, card)

            is SmartspaceCard.MediaCard ->
                SmartspaceMediaBarView.renderMediaCard(ctx, hostView, views, palette, card, callbacks)

            is SmartspaceCard.LiveNotificationCard ->
                renderLiveNotificationCard(ctx, hostView, views, palette, card, callbacks)

            is SmartspaceCard.PinnedNoteCard ->
                renderPinnedNoteCard(ctx, hostView, views, card, callbacks)

            // Weather is always extracted into weatherHeaderRow above day & date in SmartspaceView.submitCards().
            is SmartspaceCard.WeatherCard -> Unit

            is SmartspaceCard.UpcomingEventCard -> {
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_calendar))
                views.titleView.text = card.title
                val timePart = card.relativeLabel.ifBlank {
                    "At ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(card.startMs))}"
                }
                views.subtitleView.text = listOfNotNull(timePart, card.location?.takeIf { it.isNotBlank() }).joinToString(" • ")
                views.subtitleView.visibility = View.VISIBLE
                if (card.meetingLink != null) {
                    views.actionChipWrap.visibility = View.VISIBLE
                    views.actionChip.text = card.meetingLink.provider
                    views.actionChipWrap.contentDescription = "Join ${card.meetingLink.provider}"
                    views.actionChipWrap.setOnClickListener { SmartspaceIntents.openUrl(ctx, card.meetingLink.url) }
                }
                views.pillContainer.setOnClickListener { SmartspaceIntents.openCalendarEvent(ctx, card.eventId) }
            }

            is SmartspaceCard.NextAlarmCard -> {
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_alarm))
                val alarmTime = SimpleDateFormat("EEE, h:mm a", Locale.getDefault()).format(Date(card.triggerTimeMs))
                views.titleView.text = "Alarm • $alarmTime"
                views.subtitleView.text = ctx.getString(R.string.ws_tap_to_manage_alarms)
                views.subtitleView.visibility = View.VISIBLE
                views.pillContainer.setOnClickListener { SmartspaceIntents.openClockAlarms(ctx) }
            }

            is SmartspaceCard.BtBatteryCard ->
                SmartspaceMediaBarView.renderBtBatteryCard(ctx, views, card, callbacks)

            is SmartspaceCard.BatteryStatusCard ->
                SmartspaceMediaBarView.renderBatteryStatusCard(ctx, views, card)

            is SmartspaceCard.AmbientSongCard ->
                SmartspaceMediaBarView.renderAmbientSongCard(ctx, views, card, callbacks)

            is SmartspaceCard.ParkedCarCard -> {
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_ride))
                views.titleView.text = if (card.note.isNotBlank()) {
                    "${card.note} • ${card.elapsedLabel}"
                } else {
                    "Parked • ${card.elapsedLabel}"
                }
                views.subtitleView.text = listOfNotNull(
                    card.deviceName.takeIf { it.isNotBlank() },
                    card.meterLabel,
                    if (card.hasPhoto) "Photo saved" else null
                ).joinToString(" • ").ifBlank { "Tap Details to add pillar level or meter" }
                views.subtitleView.visibility = View.VISIBLE

                views.actionChipWrap.visibility = View.VISIBLE
                views.actionChip.text = if (card.note.isBlank() && !card.hasPhoto) "Snap / Tag" else "Details"
                views.actionChipWrap.contentDescription = ctx.getString(R.string.ws_open_parked_car_details)
                views.actionChipWrap.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TAP)
                    callbacks.onParkedCarClick?.invoke()
                }
                views.pillContainer.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TAP)
                    callbacks.onParkedCarClick?.invoke()
                }

                views.dismissChipWrap.visibility = View.VISIBLE
                views.dismissChipWrap.contentDescription = ctx.getString(R.string.ws_clear_parked_car_card)
                views.dismissChipWrap.setOnClickListener {
                    if (!views.pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        callbacks.onParkedCarClear?.invoke()
                    }
                }
            }

            is SmartspaceCard.ClipboardActionCard -> {
                val iconRes = when (card.action) {
                    is ClipboardIntentAction.CleanAndShare -> R.drawable.ic_share
                    is ClipboardIntentAction.InstantAnswer -> R.drawable.ic_sparkle
                    is ClipboardIntentAction.NavigateAddress -> R.drawable.ic_north_west
                    is ClipboardIntentAction.PinCode -> R.drawable.ic_pin
                    is ClipboardIntentAction.ShowQr -> R.drawable.ic_qr_code
                }
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                views.titleView.text = card.title
                views.subtitleView.text = card.subtitle
                views.subtitleView.visibility = View.VISIBLE

                views.actionChipWrap.visibility = View.VISIBLE
                views.actionChip.text = card.chipLabel
                views.actionChipWrap.contentDescription = card.chipLabel
                val trigger = {
                    OrbitUi.haptic(views.actionChipWrap, HapticPreset.CONFIRM)
                    callbacks.onClipboardAction?.invoke(card)
                    Unit
                }
                views.actionChipWrap.setOnClickListener { trigger() }
                views.pillContainer.setOnClickListener { trigger() }

                views.dismissChipWrap.visibility = View.VISIBLE
                views.dismissChipWrap.contentDescription = ctx.getString(R.string.ws_dismiss_clipboard_action)
                views.dismissChipWrap.setOnClickListener {
                    if (!views.pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        callbacks.onClipboardDismiss?.invoke(card.clipText)
                    }
                }
            }

            is SmartspaceCard.DepartureCard -> {
                val brief = card.brief
                views.iconView.setImageDrawable(
                    ContextCompat.getDrawable(
                        ctx,
                        if (brief.hasWeatherAlert) R.drawable.ic_weather else R.drawable.ic_ride
                    )
                )
                views.titleView.text = brief.headline
                views.subtitleView.text = brief.summaryLine
                views.subtitleView.visibility = View.VISIBLE

                val navLocation = brief.nextEventLocation
                val eventId = brief.nextEventId
                if (!navLocation.isNullOrBlank()) {
                    views.actionChipWrap.visibility = View.VISIBLE
                    views.actionChip.text = ctx.getString(R.string.ws_navigate)
                    views.actionChipWrap.contentDescription = "Navigate to $navLocation"
                    val openNav = {
                        OrbitUi.haptic(views.actionChipWrap, HapticPreset.TAP)
                        callbacks.onDepartureNavigate?.invoke(navLocation)
                        Unit
                    }
                    views.actionChipWrap.setOnClickListener { openNav() }
                    views.pillContainer.setOnClickListener { openNav() }
                } else if (eventId != null) {
                    views.actionChipWrap.visibility = View.VISIBLE
                    views.actionChip.text = ctx.getString(R.string.ws_event)
                    views.actionChipWrap.contentDescription = "Open ${brief.nextEventTitle ?: "event"}"
                    views.actionChipWrap.setOnClickListener { SmartspaceIntents.openCalendarEvent(ctx, eventId) }
                    views.pillContainer.setOnClickListener { SmartspaceIntents.openCalendarEvent(ctx, eventId) }
                }

                views.dismissChipWrap.visibility = View.VISIBLE
                views.dismissChipWrap.contentDescription = ctx.getString(R.string.ws_dismiss_before_you_leave_card)
                views.dismissChipWrap.setOnClickListener {
                    if (!views.pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        callbacks.onDepartureDismiss?.invoke(brief.triggerId)
                    }
                }
            }

            is SmartspaceCard.PlacePassCard -> {
                val match = card.match
                val place = match.card
                val iconRes = when (place.actionType) {
                    PlaceCardActionType.APP -> R.drawable.ic_north_west
                    PlaceCardActionType.QR_TEXT, PlaceCardActionType.PASS_IMAGE -> R.drawable.ic_qr_code
                }
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                views.titleView.text = place.name
                val reasonLabel = when (match.reason) {
                    PlaceMatchReason.NEARBY -> buildString {
                        if (!match.matchedBranchLabel.isNullOrBlank()) {
                            append(match.matchedBranchLabel).append(" • ")
                        }
                        append(match.distanceMeters?.let { "Nearby (~${it}m)" } ?: "Nearby")
                    }
                    PlaceMatchReason.NAVIGATED_TO -> "Navigated here"
                    PlaceMatchReason.CALENDAR_EVENT -> match.matchedEventTitle?.takeIf { it.isNotBlank() }
                        ?.let { "For $it" } ?: "Scheduled"
                    PlaceMatchReason.ANY_BRANCH_NEARBY -> "Nearby • ${match.matchedBranchLabel ?: "Branch"}"
                }
                views.subtitleView.text = listOfNotNull(
                    reasonLabel,
                    place.subtitle.takeIf { it.isNotBlank() }
                ).joinToString(" • ")
                views.subtitleView.visibility = View.VISIBLE

                views.actionChipWrap.visibility = View.VISIBLE
                views.actionChip.text = if (place.actionType == PlaceCardActionType.APP) "Open App" else "Show Pass"
                views.actionChipWrap.contentDescription = "${views.actionChip.text} for ${place.name}"
                val openPlace = {
                    OrbitUi.haptic(views.actionChipWrap, HapticPreset.CONFIRM)
                    callbacks.onPlacePassClick?.invoke(card)
                    Unit
                }
                views.actionChipWrap.setOnClickListener { openPlace() }
                views.pillContainer.setOnClickListener { openPlace() }

                views.dismissChipWrap.visibility = View.VISIBLE
                views.dismissChipWrap.contentDescription = "Dismiss ${place.name}"
                views.dismissChipWrap.setOnClickListener {
                    if (!views.pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        callbacks.onPlacePassDismiss?.invoke(place.id)
                    }
                }
            }

            is SmartspaceCard.PickupCodeCard -> {
                val item = card.item
                val iconRes = if (item.kindLabel == "Gate") R.drawable.ic_flight else R.drawable.ic_delivery
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                views.titleView.text = "${item.kindLabel}: ${item.code}"
                views.subtitleView.text = listOf(item.appLabel, item.summary)
                    .filter { it.isNotBlank() }
                    .joinToString(" • ")
                views.subtitleView.visibility = View.VISIBLE

                views.actionChipWrap.visibility = View.VISIBLE
                views.actionChip.text = ctx.getString(R.string.ws_show_large)
                views.actionChipWrap.contentDescription = "Show ${item.code} large"
                val openCode = {
                    OrbitUi.haptic(views.actionChipWrap, HapticPreset.CONFIRM)
                    callbacks.onPickupCodeClick?.invoke(card)
                    Unit
                }
                views.actionChipWrap.setOnClickListener { openCode() }
                views.pillContainer.setOnClickListener { openCode() }

                views.dismissChipWrap.visibility = View.VISIBLE
                views.dismissChipWrap.contentDescription = ctx.getString(R.string.ws_dismiss_pickup_code)
                views.dismissChipWrap.setOnClickListener {
                    if (!views.pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        callbacks.onPickupCodeDismiss?.invoke(item.key)
                    }
                }
            }

            is SmartspaceCard.ScreenshotRadarCard -> {
                val shot = card.item
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_image))
                views.titleView.text = ctx.getString(R.string.ws_recent_screenshot)
                views.subtitleView.text = "${shot.displayName} • Pass, share, or delete"
                views.subtitleView.visibility = View.VISIBLE

                views.actionChipWrap.visibility = View.VISIBLE
                views.actionChip.text = ctx.getString(R.string.ws_actions)
                views.actionChipWrap.contentDescription = ctx.getString(R.string.ws_open_screenshot_quick_actions)
                val openShot = {
                    OrbitUi.haptic(views.actionChipWrap, HapticPreset.TAP)
                    callbacks.onScreenshotRadarClick?.invoke(card)
                    Unit
                }
                views.actionChipWrap.setOnClickListener { openShot() }
                views.pillContainer.setOnClickListener { openShot() }

                views.dismissChipWrap.visibility = View.VISIBLE
                views.dismissChipWrap.contentDescription = ctx.getString(R.string.ws_dismiss_screenshot_radar)
                views.dismissChipWrap.setOnClickListener {
                    if (!views.pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        callbacks.onScreenshotRadarDismiss?.invoke(shot.mediaId)
                    }
                }
            }

            is SmartspaceCard.GhostActionCard -> {
                val brief = card.brief
                val iconRes = when (brief.kind) {
                    GhostContextKind.TRAVEL_EVENT -> R.drawable.ic_flight
                    GhostContextKind.AUDIO_CONNECTED -> R.drawable.ic_headphones
                    GhostContextKind.WORK_FOCUS -> R.drawable.ic_sparkle
                }
                views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                views.titleView.text = brief.title
                views.subtitleView.text = brief.subtitle
                views.subtitleView.visibility = View.VISIBLE

                views.actionChipWrap.visibility = View.VISIBLE
                views.actionChip.text = brief.primaryLabel
                views.actionChipWrap.contentDescription = brief.primaryLabel
                val triggerGhost = {
                    OrbitUi.haptic(views.actionChipWrap, HapticPreset.TAP)
                    callbacks.onGhostActionClick?.invoke(card)
                    Unit
                }
                views.actionChipWrap.setOnClickListener { triggerGhost() }
                views.pillContainer.setOnClickListener { triggerGhost() }

                views.dismissChipWrap.visibility = View.VISIBLE
                views.dismissChipWrap.contentDescription = "Dismiss ${brief.title}"
                views.dismissChipWrap.setOnClickListener {
                    if (!views.pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        callbacks.onGhostActionDismiss?.invoke(brief.id)
                    }
                }
            }
        }
    }

    private fun renderLiveActivityCard(
        ctx: Context,
        hostView: View,
        views: SmartspaceCardViews,
        palette: OrbitPalette,
        card: SmartspaceCard.LiveActivityCard
    ) {
        val iconRes = when {
            card.isCallOrMeeting && OrbitNotificationListener.isConferencingPackage(card.packageName) ->
                R.drawable.ic_video_call
            card.isCallOrMeeting || card.chipText.equals("CALL", ignoreCase = true) ->
                R.drawable.ic_phone
            card.kind == LiveActivityKind.RIDE -> R.drawable.ic_ride
            card.kind == LiveActivityKind.DELIVERY || card.kind == LiveActivityKind.PACKAGE ->
                R.drawable.ic_delivery
            card.kind == LiveActivityKind.FLIGHT -> R.drawable.ic_flight
            card.kind == LiveActivityKind.TIMER || card.chipText.equals("TIMER", ignoreCase = true) ->
                R.drawable.ic_timer
            else -> R.drawable.ic_sparkle
        }
        views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
        views.titleView.text = card.title
        views.subtitleView.text = when {
            card.text.isNotBlank() -> "${card.appLabel} • ${card.text}"
            card.isCallOrMeeting -> "${card.appLabel} • Tap to return"
            else -> card.appLabel
        }
        views.subtitleView.visibility = View.VISIBLE

        val copyCode = card.copyableCode
        val canDismissLive = !card.isOngoing && card.isClearable
        if (copyCode != null) {
            views.outputChipWrap.visibility = View.VISIBLE
            views.outputChip.text = copyCode.chipLabel
            views.outputChipWrap.contentDescription = "Copy ${copyCode.chipLabel}"
            val copyIcon = ContextCompat.getDrawable(ctx, R.drawable.ic_copy)?.mutate()
            copyIcon?.setBounds(0, 0, ctx.dp(13), ctx.dp(13))
            copyIcon?.setTint(palette.primary)
            views.outputChip.setCompoundDrawablesRelative(copyIcon, null, null, null)
            views.outputChipWrap.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                val cm = ctx.getSystemService(ClipboardManager::class.java)
                val clip = ClipData.newPlainText("Orbit Code", copyCode.code).apply {
                    if (copyCode.isSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                    }
                }
                cm?.setPrimaryClip(clip)
                val msg = if (copyCode.isSensitive) "PIN copied" else "Code copied"
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            }
        }

        val openLive = {
            OrbitUi.haptic(hostView, HapticPreset.TAP)
            PendingIntentHelper.sendOrLaunchPackage(ctx, card.contentIntent, card.packageName)
            Unit
        }

        // Keep at most 2 right-side controls so narrow screens stay readable
        if (!(copyCode != null && canDismissLive)) {
            views.actionChipWrap.visibility = View.VISIBLE
            views.actionChip.maxLines = 1
            views.actionChip.ellipsize = TextUtils.TruncateAt.END
            views.actionChip.maxWidth = ctx.dp(96)
            val liveChipLabel = card.chipText.ifBlank { if (card.isCallOrMeeting) "Return" else "LIVE" }
            views.actionChip.text = liveChipLabel
            views.actionChipWrap.contentDescription = "$liveChipLabel ${card.appLabel}"
            views.actionChipWrap.setOnClickListener { openLive() }
        }

        if (canDismissLive) {
            views.dismissChipWrap.visibility = View.VISIBLE
            views.dismissChipWrap.contentDescription = "Dismiss ${card.appLabel} alert"
            views.dismissChipWrap.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                OrbitNotificationListener.dismissNotification(card.key)
            }
        }

        val prog = card.progress
        if (prog != null && prog.isVisible) {
            views.liveProgressBar.setProgressInfo(prog)
            views.liveProgressBar.visibility = View.VISIBLE
        } else {
            views.liveProgressBar.visibility = View.GONE
        }
        views.pillContainer.setOnClickListener { openLive() }
    }

    private fun renderLiveNotificationCard(
        ctx: Context,
        hostView: View,
        views: SmartspaceCardViews,
        palette: OrbitPalette,
        card: SmartspaceCard.LiveNotificationCard,
        callbacks: SmartspaceCardCallbacks
    ) {
        val activeOtp = card.otpCode?.takeIf { card.isFreshOtp && it.isNotBlank() }
        views.iconView.setImageDrawable(
            ContextCompat.getDrawable(
                ctx,
                if (activeOtp != null) R.drawable.ic_lock else R.drawable.ic_sparkle
            )
        )
        views.titleView.text = card.title
        val canExpand = card.extraCount > 0 && card.packageName.isNotBlank() && callbacks.onExpandAppNotifications != null
        views.subtitleView.text = when {
            activeOtp != null && card.extraCount > 0 ->
                "Code $activeOtp • ${card.appLabel} (+${card.extraCount})"
            activeOtp != null ->
                "Code $activeOtp • ${card.appLabel}"
            card.text.isNotBlank() ->
                "${card.appLabel} • ${card.text}"
            else -> card.appLabel
        }
        views.subtitleView.visibility = View.VISIBLE

        val expandAction = {
            OrbitUi.haptic(hostView, HapticPreset.TAP)
            val loc = IntArray(2)
            views.pillContainer.getLocationInWindow(loc)
            val rect = Rect(
                loc[0],
                loc[1],
                loc[0] + views.pillContainer.width,
                loc[1] + views.pillContainer.height
            )
            callbacks.onExpandAppNotifications?.invoke(card.packageName, rect)
        }

        if (activeOtp != null) {
            views.outputChipWrap.visibility = View.VISIBLE
            views.outputChip.text = ctx.getString(R.string.ws_copy_code)
            views.outputChipWrap.contentDescription = "Copy sign-in code from ${card.appLabel}"
            val copyIcon = ContextCompat.getDrawable(ctx, R.drawable.ic_copy)?.mutate()
            copyIcon?.setBounds(0, 0, ctx.dp(13), ctx.dp(13))
            copyIcon?.setTint(palette.primary)
            views.outputChip.setCompoundDrawablesRelative(copyIcon, null, null, null)
            views.outputChipWrap.setOnClickListener {
                if (!views.pillContainer.wasRecentHorizontalMotion()) {
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    val cm = ctx.getSystemService(ClipboardManager::class.java)
                    val clip = ClipData.newPlainText("Sign-in code", activeOtp).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            description.extras = PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        }
                    }
                    cm?.setPrimaryClip(clip)
                    Toast.makeText(ctx, R.string.ws_code_copied, Toast.LENGTH_SHORT).show()
                }
            }
        } else if (canExpand) {
            views.outputChipWrap.visibility = View.VISIBLE
            views.outputChip.text = "+${card.extraCount} ▾"
            views.outputChipWrap.contentDescription = "Expand ${card.extraCount + 1} notifications from ${card.appLabel}"
            views.outputChipWrap.setOnClickListener {
                if (!views.pillContainer.wasRecentHorizontalMotion()) {
                    expandAction()
                }
            }
        } else if (card.canReply && card.packageName.isNotBlank() && callbacks.onExpandAppNotifications != null) {
            views.outputChipWrap.visibility = View.VISIBLE
            views.outputChip.text = ctx.getString(R.string.ws_reply)
            views.outputChipWrap.contentDescription = "Quick reply or snooze ${card.appLabel}"
            views.outputChipWrap.setOnClickListener {
                if (!views.pillContainer.wasRecentHorizontalMotion()) {
                    expandAction()
                }
            }
        } else if (card.extraCount > 0) {
            views.subtitleView.text = if (card.text.isNotBlank()) {
                "${card.appLabel} (+${card.extraCount}) • ${card.text}"
            } else {
                "${card.appLabel} (+${card.extraCount})"
            }
        }

        if (card.hasAnyClearable) {
            val dismissAction = {
                OrbitUi.haptic(hostView, HapticPreset.TICK)
                if (card.packageName.isNotBlank()) {
                    OrbitNotificationListener.dismissPackageNotifications(
                        packageName = card.packageName,
                        fallbackKey = card.key.takeIf { it.isNotBlank() }
                    )
                } else if (card.key.isNotBlank()) {
                    OrbitNotificationListener.dismissNotification(card.key)
                }
            }
            views.dismissChipWrap.visibility = View.VISIBLE
            views.dismissChipWrap.contentDescription = "Clear notifications from ${card.appLabel}"
            views.dismissChipWrap.setOnClickListener {
                if (!views.pillContainer.wasRecentHorizontalMotion()) {
                    dismissAction()
                }
            }
        }

        views.pillContainer.setOnClickListener {
            if (canExpand) {
                expandAction()
            } else {
                val launched = PendingIntentHelper.sendOrLaunchPackage(ctx, card.contentIntent, card.packageName)
                if (launched && card.autoCancel && card.key.isNotBlank()) {
                    OrbitNotificationListener.dismissNotification(card.key)
                }
            }
        }
        if (card.packageName.isNotBlank() && callbacks.onExpandAppNotifications != null) {
            views.pillContainer.setOnLongClickListener {
                if (!views.pillContainer.wasRecentHorizontalMotion()) {
                    expandAction()
                    true
                } else false
            }
        }
    }

    private fun renderPinnedNoteCard(
        ctx: Context,
        hostView: View,
        views: SmartspaceCardViews,
        card: SmartspaceCard.PinnedNoteCard,
        callbacks: SmartspaceCardCallbacks
    ) {
        views.iconView.setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_pin))
        val prefix = when {
            card.isTask && card.done -> "☑ "
            card.isTask -> "☐ "
            else -> ""
        }
        views.titleView.text = "$prefix${card.text}"
        views.subtitleView.text = if (card.isTask) {
            if (card.done) "Pinned task • Completed" else "Pinned task • Tap to check off"
        } else {
            "Pinned note • Tap to copy"
        }
        views.subtitleView.visibility = View.VISIBLE

        views.actionChipWrap.visibility = View.VISIBLE
        views.actionChip.text = if (card.isTask) {
            if (card.done) "Undo" else "Done"
        } else {
            "Copy"
        }
        views.actionChipWrap.contentDescription = if (card.isTask) "Toggle pinned task done" else "Copy pinned note"
        val primaryNoteAction = {
            OrbitUi.haptic(hostView, HapticPreset.CONFIRM)
            if (card.isTask) {
                callbacks.onTogglePinnedNoteDone?.invoke(card.noteId)
            } else {
                ctx.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Pinned Note", card.text))
                Toast.makeText(ctx, "Copied pinned note", Toast.LENGTH_SHORT).show()
            }
        }
        views.actionChipWrap.setOnClickListener { primaryNoteAction() }
        views.pillContainer.setOnClickListener { primaryNoteAction() }

        views.dismissChipWrap.visibility = View.VISIBLE
        views.dismissChipWrap.contentDescription = ctx.getString(R.string.ws_unpin_note_from_smartspace)
        views.dismissChipWrap.setOnClickListener {
            if (!views.pillContainer.wasRecentHorizontalMotion()) {
                OrbitUi.haptic(it, HapticPreset.TICK)
                callbacks.onUnpinNote?.invoke(card.noteId)
            }
        }
    }
}
