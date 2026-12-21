package com.orbit.launcher.workspace

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Bundle
import android.text.TextUtils
import android.util.AttributeSet
import android.util.SizeF
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.FocusTimerMode
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.NoteAttachmentStore
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.AudioOutputController
import com.orbit.launcher.smartspace.AudioOutputSnapshot
import com.orbit.launcher.smartspace.AudioRouteKind
import com.orbit.launcher.smartspace.BluetoothDeviceBattery
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.CatchUpCapsuleEngine
import com.orbit.launcher.smartspace.CatchUpPartition
import com.orbit.launcher.smartspace.DepartureBrief
import com.orbit.launcher.smartspace.DepartureTriggerReason
import com.orbit.launcher.smartspace.FocusTimerParser
import com.orbit.launcher.smartspace.MediaInfo
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.ParkedCarPolicy
import com.orbit.launcher.core.PendingIntentHelper
import com.orbit.launcher.widgets.OrbitWidgetHost
import com.orbit.launcher.widgets.OrbitWidgetHostView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Left-swipe Cockpit Feed Pane.
 * Strictly dormant when off-screen: battery receiver and widget host rendering run only while visible.
 */
class FeedPaneView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ScrollView(context, attrs) {

    private val contentCol = LinearLayout(context)
    private val headerRow = LinearLayout(context)
    private val headerTitle = TextView(context)
    private val headerDate = TextView(context)
    private val headerSettingsBtn = ImageView(context)

    private val statusStrip = WrapChipLayout(context)

    private val departureCard = LinearLayout(context)
    private val departureIcon = ImageView(context)
    private val departureTitle = TextView(context)
    private val departureSubtitle = TextView(context)
    private val departureMetaStrip = WrapChipLayout(context)
    private val departureActionRow = LinearLayout(context)
    private var currentDepartureBrief: DepartureBrief? = null

    private val parkedCarCard = LinearLayout(context)
    private val parkedCarTitle = TextView(context)
    private val parkedCarSubtitle = TextView(context)
    private val parkedCarThumb = ImageView(context)
    private val parkedCarChipRow = LinearLayout(context)
    private var currentParkedCar: ParkedCarSession? = null
    private var loadedParkedPhotoName: String? = null
    private var loadedParkedPhotoBitmap: Bitmap? = null

    private val mediaCard = LinearLayout(context)
    private val mediaArt = ImageView(context)
    private val mediaTitle = TextView(context)
    private val mediaArtist = TextView(context)
    private val mediaPlayBtn = ImageView(context)
    private val mediaNextBtn = ImageView(context)

    private val audioOutputCard = LinearLayout(context)
    private val audioOutputIcon = ImageView(context)
    private val audioOutputTitle = TextView(context)
    private val audioSwitchBtn = TextView(context)

    private val focusCard = LinearLayout(context)
    private val focusTitle = TextView(context)
    private val focusChipRow = LinearLayout(context)
    private val focusDescView = TextView(context)

    private val timerCard = LinearLayout(context)
    private val timerHeaderTitle = TextView(context)
    private val timerStatusBadge = TextView(context)
    private val timerChipRow = LinearLayout(context)
    private val timerSubtitleView = TextView(context)

    private val agendaCard = LinearLayout(context)
    private val agendaHeaderTitle = TextView(context)
    private val agendaList = LinearLayout(context)

    private val digestCard = LinearLayout(context)
    private val digestHeaderTitle = TextView(context)
    private val digestClearBtn = TextView(context)
    private val digestClearWrap = FrameLayout(context)
    private val digestList = LinearLayout(context)
    private var digestExpanded = false
    private var currentCapsulePartition = CatchUpPartition(emptyList(), emptyList(), 0, false)
    private var currentCapsuleFocusMode: FocusMode = FocusMode.ALL

    private val notesCard = LinearLayout(context)
    private val notesHeaderTitle = TextView(context)
    private val notesShareBtn = ImageView(context)
    private val notesAddBtn = TextView(context)
    private val notesList = LinearLayout(context)
    private val notesSelectionBar = WrapChipLayout(context)
    private val notesEditSelBtn = TextView(context)
    private val notesSelectAllBtn = TextView(context)
    private val notesKeepSelBtn = TextView(context)
    private val notesCopySelBtn = TextView(context)
    private val notesShareSelBtn = TextView(context)
    private val notesCancelSelBtn = TextView(context)

    private val widgetCard = FrameLayout(context)
    private val widgetPlaceholder = TextView(context)

    private var palette = OrbitTheme.resolve(context)
    private var widgetHost: OrbitWidgetHost? = null
    private var appWidgetManager: AppWidgetManager? = null
    private var boundWidgetId: Int = 0
    private var feedVisible = false

    private var batteryPct = -1
    private var isCharging = false
    private var btDevices: List<BluetoothDeviceBattery> = emptyList()
    private var latestAudioSnapshot: AudioOutputSnapshot = AudioOutputSnapshot()
    private var currentFocusMode: FocusMode = FocusMode.ALL
    private var currentFocusTimer: FocusTimerSession? = null
    private var timerTickScheduled = false
    private val timerStatusBadgeBg = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
    }
    private var currentNotes: List<QuickNote> = emptyList()
    private var notesSelectionMode = false
    private val selectedNoteIds = LinkedHashSet<String>()
    private val noteRowHolders = ArrayList<NoteRowHolder>()
    private var lastNotePaletteHash: Int = 0

    private class NoteRowHolder(
        val noteId: String,
        val container: LinearLayout,
        val checkCircle: FrameLayout,
        val checkIcon: ImageView,
        val label: TextView,
        val pinBtn: ImageView,
        val sendExternal: ImageView,
        val deleteBtn: ImageView,
        var strip: LinearLayout? = null,
        val attachmentPaths: List<String>,
        var boundNote: QuickNote
    )

    var onMediaToggle: (() -> Unit)? = null
    var onMediaNext: (() -> Unit)? = null
    var onMediaOpen: (() -> Unit)? = null
    var onAddQuickNote: ((String, Boolean, List<String>) -> Unit)? = null
    var onUpdateQuickNote: ((String, String, Boolean, List<String>) -> Unit)? = null
    var onPickNoteImages: ((Int, (List<String>) -> Unit) -> Unit)? = null
    var onAttachLatestScreenshot: (((String?) -> Unit) -> Unit)? = null
    var onToggleNoteDone: ((String) -> Unit)? = null
    var onToggleNotePinned: ((String) -> Unit)? = null
    var onDeleteNote: ((String) -> Unit)? = null
    var onRemoveDigestPackage: ((String) -> Unit)? = null
    var onPickFeedWidget: (() -> Unit)? = null
    var onRemoveFeedWidget: (() -> Unit)? = null
    var onOpenAudioOutput: (() -> Unit)? = null
    var onRefreshAudioOutput: (() -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null
    var onSelectFocusMode: ((FocusMode) -> Unit)? = null
    var onStartQuickTimer: ((durationMs: Long, isPomodoro: Boolean) -> Unit)? = null
    var onToggleTimerPause: (() -> Unit)? = null
    var onExtendTimer: (() -> Unit)? = null
    var onStopTimer: (() -> Unit)? = null
    var onNextTimerPhase: (() -> Unit)? = null
    var onOpenParkedCarDetails: (() -> Unit)? = null
    var onParkedCarQuickMeter: ((Int) -> Unit)? = null
    var onParkedCarClear: (() -> Unit)? = null
    var parkedPhotoLoader: ((String) -> Bitmap?)? = null
    var onDepartureNavigate: ((String) -> Unit)? = null
    var onDepartureOpenEvent: ((Long) -> Unit)? = null
    var onDepartureDismiss: ((String) -> Unit)? = null

    private val feedTimerTickRunnable = object : Runnable {
        override fun run() {
            timerTickScheduled = false
            val session = currentFocusTimer ?: return
            if (!feedVisible || !isAttachedToWindow) return
            updateTimerHeaderAndSubtitle(session)
            if (!session.isPaused && !session.isCompleted(System.currentTimeMillis())) {
                scheduleFeedTimerTick()
            } else if (session.isCompleted(System.currentTimeMillis())) {
                renderTimerCard()
            }
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            readBattery(intent)
            renderDeviceStrip()
        }
    }

    init {
        overScrollMode = OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false

        contentCol.orientation = LinearLayout.VERTICAL
        contentCol.setPadding(dp(16), dp(18), dp(16), dp(24))

        buildHeader()
        buildStatusStrip()
        buildDepartureCard()
        buildParkedCarCard()
        buildMediaCard()
        buildAudioOutputCard()
        buildFocusCard()
        buildTimerCard()
        buildAgendaCard()
        buildDigestCard()
        buildNotesCard()
        buildWidgetCard()

        addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        applyPalette(palette)
        refreshGreetingAndDate()
    }

    fun applySystemInsets(topInset: Int, bottomInset: Int) {
        contentCol.setPadding(dp(16), topInset + dp(16), dp(16), bottomInset + dp(24))
    }

    fun attachWidgetHost(host: OrbitWidgetHost, manager: AppWidgetManager) {
        this.widgetHost = host
        this.appWidgetManager = manager
    }

    fun onFeedVisible() {
        refreshGreetingAndDate()
        if (feedVisible) return
        feedVisible = true
        val sticky = runCatching {
            ContextCompat.registerReceiver(
                context,
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.getOrNull()
        readBattery(sticky)
        renderDeviceStrip()
        renderDepartureCard()
        renderParkedCarCard()
        onRefreshAudioOutput?.invoke()
        renderTimerCard()
    }

    fun onFeedHidden() {
        if (!feedVisible) return
        feedVisible = false
        cancelFeedTimerTick()
        runCatching { context.unregisterReceiver(batteryReceiver) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (feedVisible && windowVisibility == VISIBLE) {
            renderTimerCard()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && feedVisible) {
            renderTimerCard()
        } else {
            cancelFeedTimerTick()
        }
    }

    override fun onDetachedFromWindow() {
        cancelFeedTimerTick()
        super.onDetachedFromWindow()
    }

    private fun scheduleFeedTimerTick() {
        if (timerTickScheduled || !feedVisible || !isAttachedToWindow || windowVisibility != VISIBLE) return
        val session = currentFocusTimer ?: return
        if (session.isPaused) return
        val remMs = session.remainingMs(System.currentTimeMillis())
        val delayMs = (remMs % 1000L).let { if (it == 0L) 1000L else it }.coerceIn(50L, 1000L)
        timerTickScheduled = true
        postDelayed(feedTimerTickRunnable, delayMs)
    }

    private fun cancelFeedTimerTick() {
        if (!timerTickScheduled) return
        timerTickScheduled = false
        removeCallbacks(feedTimerTickRunnable)
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val homeColor = OrbitTheme.homeLabelColor(palette)
        val shadowColor = OrbitTheme.homeLabelShadowColor(palette)

        headerTitle.setTextColor(homeColor)
        headerTitle.setShadowLayer(4f, 0f, 1.5f, shadowColor)
        headerDate.setTextColor(homeColor)
        headerDate.alpha = 0.85f
        headerDate.setShadowLayer(3f, 0f, 1f, shadowColor)

        val gearBg = (0x55 shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        headerSettingsBtn.background = OrbitUi.rippleCard(gearBg, dp(24).toFloat(), palette)
        headerSettingsBtn.setColorFilter(homeColor)

        val cardBg = (0xDA shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val stroke = (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF)
        listOf(departureCard, parkedCarCard, focusCard, timerCard, agendaCard, digestCard, notesCard, widgetCard).forEach { card ->
            card.background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(cardBg)
                setStroke(dp(1), stroke)
            }
        }
        mediaCard.background = OrbitUi.rippleCard(
            cardBg,
            dp(24).toFloat(),
            palette,
            strokeColor = stroke,
            strokePx = dp(1)
        )
        focusTitle.setTextColor(palette.primary)
        focusDescView.setTextColor(palette.onSurfaceVariant)
        timerHeaderTitle.setTextColor(palette.primary)
        timerSubtitleView.setTextColor(palette.onSurfaceVariant)
        audioOutputCard.background = OrbitUi.rippleCard(
            cardBg,
            dp(24).toFloat(),
            palette,
            strokeColor = stroke,
            strokePx = dp(1)
        )
        mediaTitle.setTextColor(palette.onSurface)
        mediaArtist.setTextColor(palette.onSurfaceVariant)
        mediaPlayBtn.background = OrbitUi.rippleCard(palette.primaryContainer, dp(24).toFloat(), palette)
        mediaPlayBtn.setColorFilter(palette.onPrimaryContainer)
        mediaNextBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(24).toFloat(), palette)
        mediaNextBtn.setColorFilter(palette.onSurface)

        audioOutputIcon.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.primaryContainer)
        }
        audioOutputIcon.setColorFilter(palette.onPrimaryContainer)
        audioOutputTitle.setTextColor(palette.onSurface)
        audioSwitchBtn.background = OrbitUi.rippleCard(palette.primaryContainer, dp(16).toFloat(), palette)
        audioSwitchBtn.setTextColor(palette.onPrimaryContainer)

        agendaHeaderTitle.setTextColor(palette.primary)
        digestHeaderTitle.setTextColor(palette.primary)
        digestClearBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(16).toFloat(), palette)
        digestClearBtn.setTextColor(palette.primary)
        renderDigest()
        notesHeaderTitle.setTextColor(palette.primary)
        notesShareBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(24).toFloat(), palette)
        notesShareBtn.setColorFilter(palette.primary)
        notesAddBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(16).toFloat(), palette)
        notesAddBtn.setTextColor(palette.primary)
        notesEditSelBtn.background = OrbitUi.rippleCard(palette.primaryContainer, dp(14).toFloat(), palette)
        notesEditSelBtn.setTextColor(palette.onPrimaryContainer)
        notesSelectAllBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
        notesSelectAllBtn.setTextColor(palette.onSurface)
        notesKeepSelBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
        notesKeepSelBtn.setTextColor(palette.onSurface)
        notesCopySelBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
        notesCopySelBtn.setTextColor(palette.onSurface)
        notesShareSelBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
        notesShareSelBtn.setTextColor(palette.onSurface)
        notesCancelSelBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
        notesCancelSelBtn.setTextColor(palette.onSurfaceVariant)
        renderNotes()

        widgetPlaceholder.background = OrbitUi.rippleCard(0x00000000, dp(24).toFloat(), palette)
        widgetPlaceholder.setTextColor(palette.onSurfaceVariant)
        val widgetIcon = ContextCompat.getDrawable(context, R.drawable.ic_widgets)?.mutate()
        widgetIcon?.setBounds(0, 0, dp(18), dp(18))
        widgetIcon?.setTint(palette.primary)
        widgetPlaceholder.setCompoundDrawablesRelative(widgetIcon, null, null, null)

        renderDeviceStrip()
        renderDepartureCard()
        renderParkedCarCard()
        renderAudioOutput()
        renderFocusChips()
        renderTimerCard()
    }

    fun updateFocusTimer(session: FocusTimerSession?) {
        currentFocusTimer = session
        renderTimerCard()
    }

    fun updateParkedCar(session: ParkedCarSession?) {
        currentParkedCar = session
        renderParkedCarCard()
    }

    fun updateDepartureBrief(brief: DepartureBrief?) {
        currentDepartureBrief = brief
        renderDepartureCard()
    }

    private fun buildDepartureCard() {
        departureCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            visibility = GONE
        }
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        departureTitle.apply {
            textSize = 14f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        departureSubtitle.apply {
            textSize = 12f
            setPadding(0, dp(2), 0, 0)
        }
        textCol.addView(departureTitle)
        textCol.addView(departureSubtitle)
        topRow.addView(departureIcon, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) })
        topRow.addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        departureCard.addView(topRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        departureMetaStrip.apply {
            setPadding(0, dp(10), 0, 0)
        }
        departureCard.addView(departureMetaStrip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        departureActionRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        departureCard.addView(departureActionRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentCol.addView(departureCard, cardLp())
    }

    private fun renderDepartureCard() {
        val brief = currentDepartureBrief
        if (brief == null) {
            departureCard.visibility = GONE
            return
        }
        departureCard.visibility = VISIBLE
        departureIcon.setImageDrawable(
            ContextCompat.getDrawable(
                context,
                if (brief.hasWeatherAlert) R.drawable.ic_weather else R.drawable.ic_ride
            )
        )
        departureIcon.setColorFilter(if (brief.hasWeatherAlert) palette.error else palette.primary)
        departureTitle.text = brief.headline
        departureTitle.setTextColor(palette.onSurface)

        val detail = listOfNotNull(
            brief.nextEventTitle,
            brief.nextEventRelativeLabel,
            brief.nextEventLocation
        ).joinToString(" • ").ifBlank {
            if (brief.reason == DepartureTriggerReason.MORNING_UNPLUG) {
                "Morning readiness snapshot"
            } else {
                "Ready to head out"
            }
        }
        departureSubtitle.text = detail
        departureSubtitle.setTextColor(palette.onSurfaceVariant)

        departureMetaStrip.removeAllViews()
        brief.phoneBatteryPct?.let { pct ->
            departureMetaStrip.addView(buildStatusPill(R.drawable.ic_battery, "Phone $pct%"))
        }
        brief.accessoryBatteries.forEach { (name, pct) ->
            val iconRes = OrbitUi.audioKindIconRes(
                if (name.lowercase().contains("watch")) AudioRouteKind.WATCH else AudioRouteKind.BLUETOOTH_AUDIO,
                name
            )
            departureMetaStrip.addView(buildStatusPill(iconRes, "$name $pct%"))
        }
        brief.weatherLabel?.let { label ->
            val pill = buildStatusPill(R.drawable.ic_weather, label)
            if (brief.hasWeatherAlert) {
                pill.setTextColor(palette.error)
            }
            departureMetaStrip.addView(pill)
        }
        departureMetaStrip.visibility = if (departureMetaStrip.childCount > 0) VISIBLE else GONE

        departureActionRow.removeAllViews()
        fun addChip(label: String, accent: Boolean, last: Boolean, onClick: () -> Unit) {
            val chip = TextView(context).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 1
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = OrbitUi.rippleCard(
                    fillColor = if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = dp(14).toFloat(),
                    palette = palette
                )
                setTextColor(if (accent) palette.onPrimaryContainer else palette.onSurface)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    onClick()
                }
            }
            departureActionRow.addView(
                chip,
                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (!last) marginEnd = dp(6)
                }
            )
        }
        val navLoc = brief.nextEventLocation
        val eventId = brief.nextEventId
        val hasPrimary = !navLoc.isNullOrBlank() || eventId != null
        if (!navLoc.isNullOrBlank()) {
            addChip("Navigate", accent = true, last = false) { onDepartureNavigate?.invoke(navLoc) }
        } else if (eventId != null) {
            addChip("Open Event", accent = true, last = false) { onDepartureOpenEvent?.invoke(eventId) }
        }
        addChip("Dismiss", accent = false, last = !hasPrimary || true) {
            onDepartureDismiss?.invoke(brief.triggerId)
        }
    }

    private fun buildParkedCarCard() {
        parkedCarCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            visibility = GONE
        }
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_ride))
            setColorFilter(palette.primary)
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        parkedCarTitle.apply {
            textSize = 14f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        parkedCarSubtitle.apply {
            textSize = 12f
            setPadding(0, dp(2), 0, 0)
        }
        textCol.addView(parkedCarTitle)
        textCol.addView(parkedCarSubtitle)

        parkedCarThumb.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = GONE
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(12).toFloat())
                }
            }
            clipToOutline = true
            setOnClickListener { onOpenParkedCarDetails?.invoke() }
        }

        topRow.addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) })
        topRow.addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(parkedCarThumb, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginStart = dp(10) })

        parkedCarCard.addView(topRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        parkedCarChipRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        parkedCarCard.addView(parkedCarChipRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentCol.addView(parkedCarCard, cardLp())
    }

    private fun renderParkedCarCard() {
        val session = currentParkedCar
        if (session == null) {
            parkedCarCard.visibility = GONE
            parkedCarThumb.setImageDrawable(null)
            loadedParkedPhotoBitmap?.takeIf { !it.isRecycled }?.recycle()
            loadedParkedPhotoBitmap = null
            loadedParkedPhotoName = null
            return
        }
        parkedCarCard.visibility = VISIBLE
        val nowMs = System.currentTimeMillis()
        val elapsed = ParkedCarPolicy.formatParkedElapsed(session.parkedAtMs, nowMs)
        val meterLabel = ParkedCarPolicy.formatMeterRemaining(session.meterEndsAtMs, nowMs)

        parkedCarTitle.text = if (session.note.isNotBlank()) {
            "Parked • ${session.note}"
        } else {
            "Parked • $elapsed"
        }
        parkedCarTitle.setTextColor(palette.onSurface)

        parkedCarSubtitle.text = listOfNotNull(
            session.deviceName.takeIf { it.isNotBlank() },
            if (session.note.isNotBlank()) elapsed else null,
            meterLabel
        ).joinToString(" • ").ifBlank { elapsed }
        parkedCarSubtitle.setTextColor(
            if (ParkedCarPolicy.isMeterUrgent(session.meterEndsAtMs, nowMs)) palette.error else palette.onSurfaceVariant
        )

        val photoName = session.photoFileName
        if (photoName.isNullOrBlank()) {
            parkedCarThumb.setImageDrawable(null)
            parkedCarThumb.visibility = GONE
            loadedParkedPhotoBitmap?.takeIf { !it.isRecycled }?.recycle()
            loadedParkedPhotoBitmap = null
            loadedParkedPhotoName = null
        } else if (photoName == loadedParkedPhotoName && loadedParkedPhotoBitmap?.isRecycled == false) {
            parkedCarThumb.setImageBitmap(loadedParkedPhotoBitmap)
            parkedCarThumb.visibility = VISIBLE
        } else {
            val loader = parkedPhotoLoader
            if (loader != null) {
                loadedParkedPhotoName = photoName
                thumbExecutor.execute {
                    val bmp = loader(photoName)
                    post {
                        if (currentParkedCar?.photoFileName == photoName && bmp != null) {
                            val prev = loadedParkedPhotoBitmap
                            loadedParkedPhotoBitmap = bmp
                            parkedCarThumb.setImageBitmap(bmp)
                            parkedCarThumb.visibility = VISIBLE
                            if (prev != null && prev != bmp && !prev.isRecycled) prev.recycle()
                        } else if (bmp != null && !bmp.isRecycled) {
                            bmp.recycle()
                        }
                    }
                }
            }
        }

        parkedCarChipRow.removeAllViews()
        fun addMeterChip(label: String, accent: Boolean, last: Boolean, onClick: () -> Unit) {
            val chip = TextView(context).apply {
                text = label
                textSize = 11.5f
                gravity = Gravity.CENTER
                maxLines = 1
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(8), dp(7), dp(8), dp(7))
                background = OrbitUi.rippleCard(
                    fillColor = if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = dp(14).toFloat(),
                    palette = palette
                )
                setTextColor(if (accent) palette.onPrimaryContainer else palette.onSurface)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    onClick()
                }
            }
            parkedCarChipRow.addView(
                chip,
                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (!last) marginEnd = dp(6)
                }
            )
        }
        addMeterChip("30m", accent = false, last = false) { onParkedCarQuickMeter?.invoke(30) }
        addMeterChip("1h", accent = false, last = false) { onParkedCarQuickMeter?.invoke(60) }
        addMeterChip("Photo/Note", accent = true, last = false) { onOpenParkedCarDetails?.invoke() }
        addMeterChip("I'm back", accent = false, last = true) { onParkedCarClear?.invoke() }
    }

    fun updateFocusMode(mode: FocusMode) {
        if (currentFocusMode == mode) return
        currentFocusMode = mode
        renderFocusChips()
    }

    private fun renderFocusChips() {
        focusDescView.text = FocusModeFilter.description(currentFocusMode)
        focusChipRow.removeAllViews()
        FocusMode.values().forEachIndexed { idx, mode ->
            val selected = mode == currentFocusMode
            val chip = TextView(context).apply {
                text = FocusModeFilter.label(mode)
                textSize = 12.5f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(8), dp(7), dp(8), dp(7))
                background = OrbitUi.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = dp(16).toFloat(),
                    palette = palette
                )
                setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    updateFocusMode(mode)
                    onSelectFocusMode?.invoke(mode)
                }
            }
            focusChipRow.addView(chip, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < FocusMode.values().lastIndex) marginEnd = dp(6)
            })
        }
    }

    fun updateMedia(media: MediaInfo?) {
        if (media == null) {
            mediaCard.visibility = GONE
            return
        }
        mediaCard.visibility = VISIBLE
        mediaTitle.text = media.title
        mediaArtist.text = media.artist.ifBlank { "Playing" }
        if (media.art != null) {
            mediaArt.setImageBitmap(media.art)
        } else {
            mediaArt.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_sparkle))
        }
        mediaPlayBtn.setImageDrawable(
            ContextCompat.getDrawable(context, if (media.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        )
    }

    fun updateAgenda(events: List<CalendarEventItem>) {
        agendaList.removeAllViews()
        if (events.isEmpty()) {
            val empty = TextView(context).apply {
                text = "Clear schedule for the next 24 hours"
                textSize = 13.5f
                setTextColor(palette.onSurfaceVariant)
            }
            agendaList.addView(empty)
            return
        }
        val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        for (ev in events.take(3)) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val title = TextView(context).apply {
                text = ev.title
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurface)
            }
            val time = TextView(context).apply {
                text = "${fmt.format(Date(ev.startMs))} – ${fmt.format(Date(ev.endMs))}"
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
            }
            col.addView(title)
            col.addView(time)
            row.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (ev.meetingLink != null) {
                val join = TextView(context).apply {
                    text = "Join"
                    textSize = 12f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setPadding(dp(14), dp(6), dp(14), dp(6))
                    background = OrbitUi.rippleCard(palette.primaryContainer, dp(16).toFloat(), palette)
                    setTextColor(palette.onPrimaryContainer)
                    setOnClickListener {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, android.net.Uri.parse(ev.meetingLink.url))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }
                row.addView(join)
            }
            agendaList.addView(row)
        }
    }

    fun updateNotes(notes: List<QuickNote>) {
        // Private notes live exclusively inside the Biometric Private Vault
        val publicNotes = notes.filterNot { it.isPrivate }
        currentNotes = publicNotes
        val validIds = publicNotes.mapTo(HashSet()) { it.id }
        selectedNoteIds.retainAll(validIds)
        if (publicNotes.isEmpty()) {
            notesSelectionMode = false
            selectedNoteIds.clear()
        }
        renderNotes()
    }

    fun updateQuietDigest(
        notifications: List<ActiveNotificationItem>,
        prefs: OrbitPrefs,
        effectiveFocusMode: FocusMode
    ) {
        currentCapsuleFocusMode = effectiveFocusMode
        currentCapsulePartition = CatchUpCapsuleEngine.partition(
            notifications = notifications,
            prefs = prefs,
            effectiveFocusMode = effectiveFocusMode
        )
        renderDigest()
    }

    private fun renderDigest() {
        val groups = currentCapsulePartition.capsuleGroups
        if (groups.isEmpty()) {
            digestCard.visibility = GONE
            digestList.removeAllViews()
            return
        }
        digestCard.visibility = VISIBLE
        val count = currentCapsulePartition.totalCapsuleCount
        val arrow = if (digestExpanded) "▴" else "▾"
        digestHeaderTitle.text = if (currentCapsulePartition.isFocusCaptureActive) {
            "Catch-Up Capsule • $count (${FocusModeFilter.label(currentCapsuleFocusMode)}) $arrow"
        } else {
            "Quiet Digest • $count $arrow"
        }
        val anyClearable = groups.any { it.hasAnyClearable }
        digestClearWrap.visibility = if (anyClearable) VISIBLE else GONE
        digestList.removeAllViews()
        if (!digestExpanded) {
            val summaryApps = groups.take(3).joinToString(", ") { "${it.appLabel} (${it.items.size})" }
            val preview = TextView(context).apply {
                text = "${groups.size} app${if (groups.size == 1) "" else "s"} held quietly: $summaryApps"
                textSize = 13f
                setTextColor(palette.onSurfaceVariant)
            }
            digestList.addView(preview)
            return
        }

        for (group in groups.take(10)) {
            val lead = group.items.first()
            val openLatest = { anchor: View ->
                OrbitUi.haptic(anchor, HapticFeedbackConstants.KEYBOARD_TAP)
                val launched = PendingIntentHelper.sendOrLaunchPackage(
                    context = context,
                    pendingIntent = lead.contentIntent,
                    packageName = group.packageName
                )
                if (launched && lead.autoCancel && lead.key.isNotBlank()) {
                    OrbitNotificationListener.dismissNotification(lead.key)
                }
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(4), dp(8))
                isClickable = true
                isFocusable = true
                background = OrbitUi.rippleCard(palette.surface, dp(14).toFloat(), palette)
                setOnClickListener { openLatest(it) }
            }
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val title = TextView(context).apply {
                text = "${group.appLabel} • ${group.items.size}"
                textSize = 13.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onSurface)
            }
            col.addView(title)
            val previewText = listOfNotNull(
                lead.title.takeIf { it.isNotBlank() },
                lead.text.takeIf { it.isNotBlank() }
            ).joinToString(": ")
            if (previewText.isNotBlank()) {
                val sub = TextView(context).apply {
                    text = previewText
                    textSize = 12f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(palette.onSurfaceVariant)
                }
                col.addView(sub)
            }
            row.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })

            fun addCapsuleActionPill(
                label: String,
                cd: String,
                accent: Boolean,
                onClick: (View) -> Unit
            ) {
                val wrap = FrameLayout(context).apply {
                    minimumWidth = dp(44)
                    minimumHeight = dp(48)
                    isClickable = true
                    isFocusable = true
                    contentDescription = cd
                    setOnClickListener(onClick)
                }
                val pill = TextView(context).apply {
                    text = label
                    textSize = 11f
                    gravity = Gravity.CENTER
                    isDuplicateParentStateEnabled = true
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    setTextColor(if (accent) palette.onPrimaryContainer else palette.primary)
                    background = OrbitUi.rippleCard(
                        if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
                        dp(10).toFloat(),
                        palette
                    )
                }
                wrap.addView(pill, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                row.addView(wrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
            }

            addCapsuleActionPill(
                label = "Open",
                cd = "Open ${group.appLabel}",
                accent = true,
                onClick = openLatest
            )
            if (group.hasAnyClearable) {
                addCapsuleActionPill(
                    label = "Clear",
                    cd = "Clear ${group.appLabel} notifications",
                    accent = false
                ) { v ->
                    OrbitUi.haptic(v, HapticFeedbackConstants.CONFIRM)
                    val keys = group.items.mapNotNull { item ->
                        item.key.takeIf { k -> k.isNotBlank() && (item.isClearable || item.autoCancel) }
                    }
                    if (keys.isNotEmpty()) {
                        OrbitNotificationListener.dismissNotifications(keys)
                    }
                }
            }
            if (group.isManualDigest) {
                addCapsuleActionPill(
                    label = "Restore",
                    cd = "Remove ${group.appLabel} from Quiet Digest",
                    accent = false
                ) { v ->
                    OrbitUi.haptic(v, HapticFeedbackConstants.KEYBOARD_TAP)
                    onRemoveDigestPackage?.invoke(group.packageName)
                    Toast.makeText(context, "${group.appLabel} restored to Smartspace", Toast.LENGTH_SHORT).show()
                }
            }

            digestList.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            })
        }
    }

    private fun bindNoteRowHolder(holder: NoteRowHolder, note: QuickNote) {
        holder.boundNote = note
        val isSelected = note.id in selectedNoteIds

        holder.container.background = if (notesSelectionMode) {
            GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(if (isSelected) (0x24 shl 24) or (palette.primary and 0x00FFFFFF) else 0x00000000)
            }
        } else {
            null
        }

        if (notesSelectionMode) {
            holder.checkCircle.visibility = VISIBLE
            holder.checkCircle.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (isSelected) {
                    setColor(palette.primaryContainer)
                } else {
                    setColor(0x00000000)
                    setStroke(dp(1), palette.outlineVariant)
                }
            }
            holder.checkIcon.visibility = if (isSelected) VISIBLE else INVISIBLE
        } else {
            holder.checkCircle.visibility = GONE
        }

        val displayBody = note.text.ifBlank {
            if (note.attachmentPaths.size == 1) "Photo" else "${note.attachmentPaths.size} photos"
        }
        val prefix = when {
            note.isTask && note.done -> "☑ "
            note.isTask -> "☐ "
            else -> "• "
        }
        val nextText = "$prefix$displayBody"
        if (holder.label.text?.toString() != nextText) {
            holder.label.text = nextText
        }
        holder.label.setTextColor(
            if (note.done || note.text.isBlank()) palette.onSurfaceVariant else palette.onSurface
        )

        val actionVis = if (notesSelectionMode) GONE else VISIBLE
        holder.pinBtn.visibility = actionVis
        holder.pinBtn.setColorFilter(if (note.pinned) palette.primary else palette.onSurfaceVariant)
        holder.pinBtn.alpha = if (note.pinned) 1f else 0.55f
        holder.pinBtn.contentDescription = if (note.pinned) "Unpin from Smartspace" else "Pin to Smartspace"
        holder.sendExternal.visibility = actionVis
        holder.sendExternal.contentDescription = if (note.isTask) "Send task to Google Tasks" else "Send note to Google Keep"
        holder.deleteBtn.visibility = actionVis

        holder.strip?.setPadding(if (notesSelectionMode) dp(32) else dp(12), dp(6), 0, dp(2))
    }

    private fun renderNotes() {
        notesShareBtn.visibility = if (currentNotes.isNotEmpty()) VISIBLE else GONE
        if (currentNotes.isEmpty()) {
            noteRowHolders.clear()
            notesList.removeAllViews()
            notesSelectionBar.visibility = GONE
            val hint = TextView(context).apply {
                text = context.getString(R.string.empty_notes_hint)
                textSize = 13f
                setTextColor(palette.onSurfaceVariant)
            }
            notesList.addView(hint)
            return
        }

        val visibleNotes = currentNotes.take(20)
        val paletteHash = palette.hashCode()
        val canUpdateInPlace = lastNotePaletteHash == paletteHash &&
            noteRowHolders.size == visibleNotes.size &&
            noteRowHolders.indices.all { i ->
                noteRowHolders[i].noteId == visibleNotes[i].id &&
                    noteRowHolders[i].attachmentPaths == visibleNotes[i].attachmentPaths
            }

        if (canUpdateInPlace) {
            for (i in visibleNotes.indices) {
                bindNoteRowHolder(noteRowHolders[i], visibleNotes[i])
            }
        } else {
            noteRowHolders.clear()
            notesList.removeAllViews()
            lastNotePaletteHash = paletteHash

            for (note in visibleNotes) {
                val itemContainer = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(6), dp(7), dp(4), dp(7))
                }
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val checkCircle = FrameLayout(context)
                val checkIcon = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
                    setColorFilter(palette.onPrimaryContainer)
                }
                checkCircle.addView(checkIcon, FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER))
                row.addView(checkCircle, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) })

                val label = TextView(context).apply {
                    textSize = 14f
                }
                val pinBtn = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_pin))
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                    background = OrbitUi.rippleCard(0x00000000, dp(24).toFloat(), palette)
                }
                val sendExternal = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_open_in_new))
                    setColorFilter(palette.primary)
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                    background = OrbitUi.rippleCard(0x00000000, dp(24).toFloat(), palette)
                }
                val del = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
                    setColorFilter(palette.onSurfaceVariant)
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                    contentDescription = "Delete item"
                    background = OrbitUi.rippleCard(0x00000000, dp(24).toFloat(), palette)
                }
                row.addView(label, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                row.addView(pinBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
                row.addView(sendExternal, LinearLayout.LayoutParams(dp(48), dp(48)))
                row.addView(del, LinearLayout.LayoutParams(dp(48), dp(48)))
                itemContainer.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

                val holder = NoteRowHolder(
                    noteId = note.id,
                    container = itemContainer,
                    checkCircle = checkCircle,
                    checkIcon = checkIcon,
                    label = label,
                    pinBtn = pinBtn,
                    sendExternal = sendExternal,
                    deleteBtn = del,
                    attachmentPaths = note.attachmentPaths,
                    boundNote = note
                )

                val toggleSelect = {
                    val cur = holder.boundNote
                    if (!notesSelectionMode) {
                        notesSelectionMode = true
                        selectedNoteIds.clear()
                        selectedNoteIds += cur.id
                    } else {
                        if (!selectedNoteIds.remove(cur.id)) {
                            selectedNoteIds += cur.id
                        }
                    }
                    renderNotes()
                }
                itemContainer.setOnClickListener {
                    val cur = holder.boundNote
                    if (notesSelectionMode) {
                        toggleSelect()
                    } else if (cur.isTask) {
                        onToggleNoteDone?.invoke(cur.id)
                    } else if (cur.text.isNotBlank()) {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Note", cur.text))
                        Toast.makeText(context, "Copied note", Toast.LENGTH_SHORT).show()
                    } else if (cur.attachmentPaths.isNotEmpty()) {
                        showAttachmentPreviewSheet(cur, cur.attachmentPaths.first())
                    }
                }
                itemContainer.setOnLongClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.LONG_PRESS)
                    val cur = holder.boundNote
                    if (!notesSelectionMode) {
                        notesSelectionMode = true
                        selectedNoteIds.clear()
                        selectedNoteIds += cur.id
                    } else {
                        toggleSelect()
                    }
                    renderNotes()
                    true
                }
                pinBtn.setOnClickListener {
                    OrbitUi.haptic(pinBtn, HapticFeedbackConstants.KEYBOARD_TAP)
                    val cur = holder.boundNote
                    onToggleNotePinned?.invoke(cur.id)
                    Toast.makeText(
                        context,
                        if (cur.pinned) "Unpinned from Smartspace" else "Pinned to Smartspace",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                sendExternal.setOnClickListener {
                    OrbitUi.haptic(sendExternal, HapticFeedbackConstants.KEYBOARD_TAP)
                    val cur = holder.boundNote
                    if (cur.isTask) {
                        ShareHelper.sendToGoogleTasks(
                            context,
                            cur.text,
                            hasAttachments = cur.attachmentPaths.isNotEmpty()
                        )
                    } else {
                        val uris = NoteAttachmentStore.toContentUris(context, cur.attachmentPaths)
                        ShareHelper.sendToGoogleKeep(context, cur.text, imageUris = uris)
                    }
                }
                del.setOnClickListener { onDeleteNote?.invoke(holder.boundNote.id) }

                if (note.attachmentPaths.isNotEmpty()) {
                    val stripScroll = HorizontalScrollView(context).apply {
                        isHorizontalScrollBarEnabled = false
                        overScrollMode = OVER_SCROLL_NEVER
                    }
                    val strip = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    holder.strip = strip
                    note.attachmentPaths.forEachIndexed { idx, fileName ->
                        val thumb = buildRoundedThumbImage(dp(56), dp(12))
                        bindAttachmentThumbnail(thumb, fileName, maxPx = 192)
                        thumb.contentDescription = "Attached photo ${idx + 1}"
                        thumb.setOnClickListener {
                            if (notesSelectionMode) {
                                toggleSelect()
                            } else {
                                showAttachmentPreviewSheet(holder.boundNote, fileName)
                            }
                        }
                        strip.addView(
                            thumb,
                            LinearLayout.LayoutParams(dp(56), dp(56)).apply {
                                if (idx < note.attachmentPaths.lastIndex) marginEnd = dp(8)
                            }
                        )
                    }
                    stripScroll.addView(strip)
                    itemContainer.addView(
                        stripScroll,
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    )
                }

                bindNoteRowHolder(holder, note)
                noteRowHolders += holder
                notesList.addView(itemContainer)
            }
        }

        if (notesSelectionMode) {
            notesSelectionBar.visibility = VISIBLE
            val selCount = selectedNoteIds.size
            val allSelected = visibleNotes.isNotEmpty() && visibleNotes.all { it.id in selectedNoteIds }
            notesEditSelBtn.visibility = if (selCount == 1) VISIBLE else GONE
            notesSelectAllBtn.text = if (allSelected) "None" else "All"
            notesKeepSelBtn.isEnabled = selCount > 0
            notesKeepSelBtn.alpha = if (selCount > 0) 1f else 0.45f
            notesKeepSelBtn.text = if (selCount > 0) "Keep ($selCount)" else "Keep"
            notesCopySelBtn.isEnabled = selCount > 0
            notesCopySelBtn.alpha = if (selCount > 0) 1f else 0.45f
            notesShareSelBtn.isEnabled = selCount > 0
            notesShareSelBtn.alpha = if (selCount > 0) 1f else 0.45f
            notesShareSelBtn.text = if (selCount > 0) "Share ($selCount)" else "Share"
        } else {
            notesSelectionBar.visibility = GONE
        }
    }

    fun updateFeedWidget(widgetId: Int) {
        if (widgetId == boundWidgetId && widgetCard.childCount > 1) return
        boundWidgetId = widgetId
        while (widgetCard.childCount > 1) {
            widgetCard.removeViewAt(1)
        }
        if (widgetId <= 0) {
            widgetPlaceholder.visibility = VISIBLE
            widgetCard.layoutParams = widgetCard.layoutParams.apply { height = LayoutParams.WRAP_CONTENT }
            return
        }
        val host = widgetHost ?: return
        val mgr = appWidgetManager ?: return
        val info = runCatching { mgr.getAppWidgetInfo(widgetId) }.getOrNull() ?: run {
            widgetPlaceholder.visibility = VISIBLE
            return
        }
        val hostView = runCatching {
            host.createView(context.applicationContext, widgetId, info) as OrbitWidgetHostView
        }.getOrNull() ?: return

        hostView.onWidgetLongPress = {
            OrbitUi.createBottomSheet(
                context = context,
                palette = palette,
                title = "Dashboard Widget"
            ) { sheet, col ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_widgets,
                        title = "Replace Widget",
                        pos = OrbitUi.SegmentPos.TOP,
                        tintPrimary = true
                    ) {
                        sheet.dismiss()
                        onPickFeedWidget?.invoke()
                    }
                )
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_delete,
                        title = "Remove Widget",
                        pos = OrbitUi.SegmentPos.BOTTOM,
                        bottomMarginDp = 0
                    ) {
                        sheet.dismiss()
                        onRemoveFeedWidget?.invoke()
                    }
                )
            }.show()
        }
        widgetPlaceholder.visibility = GONE
        widgetCard.layoutParams = widgetCard.layoutParams.apply { height = dp(200) }
        widgetCard.addView(hostView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val wDp = ((resources.displayMetrics.widthPixels - dp(48)) / resources.displayMetrics.density).roundToInt()
        runCatching { hostView.updateAppWidgetSize(Bundle(), listOf(SizeF(wDp.toFloat(), 200f))) }
    }

    fun updateBluetooth(devices: List<BluetoothDeviceBattery>) {
        btDevices = devices
        renderDeviceStrip()
    }

    fun updateAudioOutput(snapshot: AudioOutputSnapshot) {
        latestAudioSnapshot = snapshot
        renderAudioOutput()
    }

    private fun renderAudioOutput() {
        val activeName = latestAudioSnapshot.activeDeviceName.ifBlank { "Phone" }
        audioOutputTitle.text = "Audio Output • $activeName"
        val activeKind = latestAudioSnapshot.devices.firstOrNull { it.isActive }?.kind ?: AudioRouteKind.PHONE
        val iconRes = OrbitUi.audioKindIconRes(activeKind, activeName)
        audioOutputIcon.setImageDrawable(ContextCompat.getDrawable(context, iconRes))
        audioOutputIcon.setColorFilter(palette.onPrimaryContainer)
    }

    private fun readBattery(intent: Intent?) {
        if (intent == null) return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level >= 0 && scale > 0) {
            batteryPct = (level * 100f / scale).roundToInt()
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun renderDeviceStrip() {
        statusStrip.removeAllViews()
        if (batteryPct >= 0) {
            val label = if (isCharging) "Pixel $batteryPct% • Charging" else "Pixel $batteryPct%"
            statusStrip.addView(buildStatusPill(R.drawable.ic_battery, label))
        }
        btDevices.forEach { dev ->
            val iconRes = OrbitUi.audioKindIconRes(
                if (dev.name.lowercase().contains("watch")) AudioRouteKind.WATCH else AudioRouteKind.BLUETOOTH_AUDIO,
                dev.name
            )
            statusStrip.addView(buildStatusPill(iconRes, "${dev.name} ${dev.batteryPercent}%"))
        }
        statusStrip.visibility = if (statusStrip.childCount > 0) VISIBLE else GONE
    }

    private fun buildStatusPill(iconRes: Int, label: String): TextView = TextView(context).apply {
        text = label
        textSize = 12f
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
        compoundDrawablePadding = dp(5)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        val bg = (0xCC shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(bg)
            setStroke(dp(1), (0x28 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        setTextColor(palette.onSurface)
        val d = ContextCompat.getDrawable(context, iconRes)?.mutate()
        d?.setBounds(0, 0, dp(14), dp(14))
        d?.setTint(palette.primary)
        setCompoundDrawablesRelative(d, null, null, null)
    }

    private fun refreshGreetingAndDate() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        headerTitle.text = when (hour) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
        headerDate.text = SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date())
    }

    private fun buildHeader() {
        headerRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        headerTitle.apply {
            textSize = 25f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        headerDate.apply {
            textSize = 13.5f
        }
        col.addView(headerTitle)
        col.addView(headerDate)

        headerSettingsBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_settings))
            contentDescription = context.getString(R.string.cd_open_settings)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { onOpenSettings?.invoke() }
        }
        headerRow.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(headerSettingsBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        contentCol.addView(headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })
    }

    private fun buildStatusStrip() {
        contentCol.addView(statusStrip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })
    }

    private fun buildMediaCard() {
        mediaCard.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            visibility = GONE
            contentDescription = "Return to playing media"
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                onMediaOpen?.invoke()
            }
        }
        mediaArt.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(14).toFloat())
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(12) }
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        mediaTitle.apply {
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        mediaArtist.apply {
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(mediaTitle)
        col.addView(mediaArtist)
        mediaPlayBtn.apply {
            contentDescription = context.getString(R.string.cd_media_play_pause)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                it.scaleX = 0.90f
                it.scaleY = 0.90f
                SpringPhysics.releaseBounce(it)
                onMediaToggle?.invoke()
            }
        }
        mediaNextBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_next))
            contentDescription = context.getString(R.string.cd_media_next)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                onMediaNext?.invoke()
            }
        }
        mediaCard.addView(mediaArt)
        mediaCard.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        mediaCard.addView(mediaPlayBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(6) })
        mediaCard.addView(mediaNextBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        contentCol.addView(mediaCard, cardLp())
    }

    private fun buildAudioOutputCard() {
        val openSheet = {
            onOpenAudioOutput?.invoke() ?: AudioOutputController.openSystemOutputSwitcher(context)
        }
        audioOutputCard.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { openSheet() }
        }
        audioOutputIcon.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_phone))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        audioOutputTitle.apply {
            text = "Audio Output • Phone"
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        audioSwitchBtn.apply {
            text = "Switch"
            textSize = 12.5f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(14), dp(7), dp(14), dp(7))
        }
        val audioSwitchWrap = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            contentDescription = context.getString(R.string.cd_audio_output)
            setOnClickListener { openSheet() }
            addView(
                audioSwitchBtn,
                FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
        }
        audioOutputCard.addView(audioOutputIcon, LinearLayout.LayoutParams(dp(36), dp(36)).apply {
            marginEnd = dp(12)
        })
        audioOutputCard.addView(audioOutputTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        audioOutputCard.addView(audioSwitchWrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
            marginStart = dp(8)
        })
        contentCol.addView(audioOutputCard, cardLp())
    }

    private fun buildFocusCard() {
        focusCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(14))
        }
        focusTitle.apply {
            text = "Focus Mode"
            textSize = 13f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(0, 0, 0, dp(8))
        }
        focusChipRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        focusCard.addView(focusTitle)
        focusCard.addView(focusChipRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        focusDescView.apply {
            textSize = 12f
            setPadding(0, dp(8), 0, 0)
        }
        focusCard.addView(focusDescView)
        contentCol.addView(focusCard, cardLp())
        renderFocusChips()
    }

    private fun buildTimerCard() {
        timerCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(14))
        }
        val hdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        timerHeaderTitle.apply {
            text = "Focus Timer"
            textSize = 13f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        timerStatusBadge.apply {
            textSize = 12.5f
            fontFeatureSettings = "tnum"
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(10), dp(3), dp(10), dp(3))
            visibility = GONE
        }
        hdr.addView(timerHeaderTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(timerStatusBadge, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        timerCard.addView(hdr, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        timerChipRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        timerCard.addView(timerChipRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        timerSubtitleView.apply {
            textSize = 12f
            setPadding(0, dp(8), 0, 0)
        }
        timerCard.addView(timerSubtitleView)
        contentCol.addView(timerCard, cardLp())
        renderTimerCard()
    }

    private fun updateTimerHeaderAndSubtitle(session: FocusTimerSession?) {
        if (session == null || session.durationMs <= 0L) {
            timerStatusBadge.visibility = GONE
            timerSubtitleView.text = "Shows live in Smartspace • or type /timer or /pomo"
            return
        }
        val nowMs = System.currentTimeMillis()
        val done = session.isCompleted(nowMs)
        val remMs = session.remainingMs(nowMs)
        val modeLabel = when (session.mode) {
            FocusTimerMode.POMODORO_FOCUS -> if (session.label.isNotBlank()) session.label else "Pomodoro Focus"
            FocusTimerMode.POMODORO_BREAK -> "Pomodoro Break"
            FocusTimerMode.COUNTDOWN -> if (session.label.isNotBlank()) session.label else "Countdown"
        }
        timerStatusBadge.visibility = VISIBLE
        timerStatusBadge.text = if (done) "Done" else FocusTimerParser.formatMmSs(remMs)
        timerStatusBadgeBg.setColor(
            if (done || !session.isPaused) palette.primaryContainer else palette.surfaceContainerHighest
        )
        if (timerStatusBadge.background !== timerStatusBadgeBg) {
            timerStatusBadge.background = timerStatusBadgeBg
        }
        timerStatusBadge.setTextColor(
            if (done || !session.isPaused) palette.onPrimaryContainer else palette.onSurfaceVariant
        )
        timerSubtitleView.text = when {
            done && session.mode == FocusTimerMode.POMODORO_FOCUS ->
                "$modeLabel finished • Ready for a ${(session.breakDurationMs / 60_000L).coerceAtLeast(1)}m break"
            done && session.mode == FocusTimerMode.POMODORO_BREAK ->
                "Break finished • Ready for next focus session"
            done -> "$modeLabel finished"
            session.isPaused -> "$modeLabel paused"
            else -> "$modeLabel running in Smartspace"
        }
    }

    private fun renderTimerCard() {
        val session = currentFocusTimer
        updateTimerHeaderAndSubtitle(session)
        timerChipRow.removeAllViews()

        fun addActionPill(label: String, accent: Boolean, isLast: Boolean, onClick: () -> Unit) {
            val wrap = FrameLayout(context).apply {
                isClickable = true
                isFocusable = true
                contentDescription = label
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    onClick()
                }
            }
            val chip = TextView(context).apply {
                text = label
                textSize = 12.5f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                isDuplicateParentStateEnabled = true
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = OrbitUi.rippleCard(
                    fillColor = if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = dp(16).toFloat(),
                    palette = palette
                )
                setTextColor(if (accent) palette.onPrimaryContainer else palette.onSurface)
            }
            wrap.addView(chip, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            timerChipRow.addView(
                wrap,
                LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    if (!isLast) marginEnd = dp(6)
                }
            )
        }

        if (session == null || session.durationMs <= 0L) {
            cancelFeedTimerTick()
            addActionPill("5m", accent = false, isLast = false) { onStartQuickTimer?.invoke(5L * 60_000L, false) }
            addActionPill("10m", accent = false, isLast = false) { onStartQuickTimer?.invoke(10L * 60_000L, false) }
            addActionPill("15m", accent = false, isLast = false) { onStartQuickTimer?.invoke(15L * 60_000L, false) }
            addActionPill("25m Pomo", accent = true, isLast = true) { onStartQuickTimer?.invoke(25L * 60_000L, true) }
            return
        }

        val done = session.isCompleted(System.currentTimeMillis())
        if (done) {
            cancelFeedTimerTick()
            val nextLabel = when (session.mode) {
                FocusTimerMode.POMODORO_FOCUS -> "${(session.breakDurationMs / 60_000L).coerceAtLeast(1)}m Break"
                FocusTimerMode.POMODORO_BREAK -> "Next Focus"
                FocusTimerMode.COUNTDOWN -> "Restart"
            }
            addActionPill(nextLabel, accent = true, isLast = false) { onNextTimerPhase?.invoke() }
            addActionPill("Done", accent = false, isLast = true) { onStopTimer?.invoke() }
        } else {
            addActionPill(if (session.isPaused) "Resume" else "Pause", accent = true, isLast = false) {
                onToggleTimerPause?.invoke()
            }
            addActionPill("+5m", accent = false, isLast = false) { onExtendTimer?.invoke() }
            addActionPill("Stop", accent = false, isLast = true) { onStopTimer?.invoke() }
            if (!session.isPaused && feedVisible) {
                scheduleFeedTimerTick()
            } else {
                cancelFeedTimerTick()
            }
        }
    }

    private fun buildAgendaCard() {
        agendaCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        agendaHeaderTitle.apply {
            text = "Upcoming Agenda"
            textSize = 13f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(0, 0, 0, dp(8))
        }
        agendaCard.addView(agendaHeaderTitle)
        agendaList.orientation = LinearLayout.VERTICAL
        agendaCard.addView(agendaList)
        contentCol.addView(agendaCard, cardLp())
    }

    private fun buildDigestCard() {
        digestCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(12), dp(14))
            visibility = GONE
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                digestExpanded = !digestExpanded
                renderDigest()
            }
        }
        digestHeaderTitle.apply {
            text = "Catch-Up Capsule"
            textSize = 13f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        digestClearBtn.apply {
            text = "Clear All"
            textSize = 12f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        digestClearWrap.apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            contentDescription = "Clear all Catch-Up Capsule notifications"
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.CONFIRM)
                val keys = currentCapsulePartition.capsuleGroups
                    .flatMap { group -> group.items }
                    .mapNotNull { item ->
                        item.key.takeIf { k -> k.isNotBlank() && (item.isClearable || item.autoCancel) }
                    }
                if (keys.isNotEmpty()) {
                    OrbitNotificationListener.dismissNotifications(keys)
                }
            }
            removeAllViews()
            addView(digestClearBtn, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        header.addView(digestHeaderTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(digestClearWrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        digestCard.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        digestList.orientation = LinearLayout.VERTICAL
        digestCard.addView(digestList, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentCol.addView(digestCard, cardLp())
    }

    private fun buildNotesCard() {
        notesCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        notesHeaderTitle.apply {
            text = "Quick Notes & Tasks"
            textSize = 13f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(0, 0, 0, dp(8))
        }
        notesShareBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_share))
            setPadding(dp(14), dp(14), dp(14), dp(14))
            contentDescription = "Select & Share Notes"
            visibility = GONE
            setOnClickListener {
                if (currentNotes.size == 1 && !notesSelectionMode) {
                    ShareHelper.shareNotes(context, currentNotes, "Share Note")
                } else {
                    notesSelectionMode = !notesSelectionMode
                    selectedNoteIds.clear()
                    renderNotes()
                }
            }
        }
        notesAddBtn.apply {
            text = "+ Add"
            textSize = 12.5f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        val notesAddWrap = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            contentDescription = "Add quick note or task"
            setOnClickListener { showAddNoteSheet() }
            addView(
                notesAddBtn,
                FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
        }
        header.addView(notesHeaderTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(notesShareBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(2) })
        header.addView(notesAddWrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        notesCard.addView(header)
        notesList.orientation = LinearLayout.VERTICAL
        notesCard.addView(notesList)

        notesSelectionBar.apply {
            setPadding(0, dp(10), 0, 0)
            visibility = GONE
        }
        fun styleBarBtn(tv: TextView, label: String) = tv.apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        styleBarBtn(notesEditSelBtn, "Edit").setOnClickListener {
            val targetId = selectedNoteIds.singleOrNull() ?: return@setOnClickListener
            val target = currentNotes.firstOrNull { n -> n.id == targetId } ?: return@setOnClickListener
            OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
            notesSelectionMode = false
            selectedNoteIds.clear()
            renderNotes()
            showAddNoteSheet(editingNote = target)
        }
        styleBarBtn(notesSelectAllBtn, "All").setOnClickListener {
            val visible = currentNotes.take(20)
            val allSelected = visible.isNotEmpty() && visible.all { it.id in selectedNoteIds }
            selectedNoteIds.clear()
            if (!allSelected) selectedNoteIds.addAll(visible.map { it.id })
            renderNotes()
        }
        styleBarBtn(notesKeepSelBtn, "Keep").setOnClickListener {
            val chosen = currentNotes.filter { it.id in selectedNoteIds }
            if (chosen.isNotEmpty()) {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                ShareHelper.sendNotesToGoogleKeep(context, chosen)
                notesSelectionMode = false
                selectedNoteIds.clear()
                renderNotes()
            }
        }
        styleBarBtn(notesCopySelBtn, "Copy").setOnClickListener {
            val chosen = currentNotes.filter { it.id in selectedNoteIds }
            val text = ShareHelper.formatNotesForShare(chosen)
            if (text.isNotEmpty()) {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Notes", text))
                Toast.makeText(context, "Copied ${chosen.size} items", Toast.LENGTH_SHORT).show()
                notesSelectionMode = false
                selectedNoteIds.clear()
                renderNotes()
            }
        }
        styleBarBtn(notesShareSelBtn, "Share").setOnClickListener {
            val chosen = currentNotes.filter { it.id in selectedNoteIds }
            if (chosen.isNotEmpty() && ShareHelper.shareNotes(context, chosen, "Share ${chosen.size} items")) {
                notesSelectionMode = false
                selectedNoteIds.clear()
                renderNotes()
            }
        }
        styleBarBtn(notesCancelSelBtn, "Cancel").setOnClickListener {
            notesSelectionMode = false
            selectedNoteIds.clear()
            renderNotes()
        }
        notesSelectionBar.addView(notesEditSelBtn)
        notesSelectionBar.addView(notesSelectAllBtn)
        notesSelectionBar.addView(notesKeepSelBtn)
        notesSelectionBar.addView(notesCopySelBtn)
        notesSelectionBar.addView(notesShareSelBtn)
        notesSelectionBar.addView(notesCancelSelBtn)
        notesCard.addView(notesSelectionBar)

        contentCol.addView(notesCard, cardLp())
    }

    private fun buildWidgetCard() {
        widgetPlaceholder.apply {
            text = "Pin a Dashboard Widget"
            textSize = 13.5f
            gravity = Gravity.CENTER
            compoundDrawablePadding = dp(8)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(16), dp(18), dp(16), dp(18))
            setOnClickListener { onPickFeedWidget?.invoke() }
        }
        widgetCard.addView(widgetPlaceholder, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentCol.addView(widgetCard, cardLp())
    }

    private fun buildRoundedThumbImage(sizePx: Int, radiusPx: Int): ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        setBackgroundColor(palette.surfaceContainerHighest)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx.toFloat())
            }
        }
        minimumWidth = sizePx
        minimumHeight = sizePx
    }

    private fun bindAttachmentThumbnail(imageView: ImageView, fileName: String, maxPx: Int = 256) {
        imageView.tag = fileName
        val cached = NoteAttachmentStore.peekThumbnail(fileName, maxPx)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            return
        }
        imageView.setImageDrawable(null)
        val appCtx = context.applicationContext
        thumbExecutor.execute {
            val bmp = NoteAttachmentStore.loadThumbnail(appCtx, fileName, maxPx)
            imageView.post {
                if (imageView.tag == fileName && bmp != null && !bmp.isRecycled) {
                    imageView.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun showAttachmentPreviewSheet(note: QuickNote, fileName: String) {
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = if (note.isTask) "Task Photo" else "Note Photo",
            subtitle = note.text.takeIf { it.isNotBlank() }
        ) { sheet, col ->
            val preview = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                clipToOutline = true
                setBackgroundColor(palette.surfaceContainerHighest)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, dp(18).toFloat())
                    }
                }
                contentDescription = "Photo preview"
            }
            preview.tag = fileName
            val appCtx = context.applicationContext
            thumbExecutor.execute {
                val bmp = NoteAttachmentStore.loadPreviewBitmap(appCtx, fileName, maxPx = 1440)
                preview.post {
                    if (preview.tag == fileName && bmp != null && !bmp.isRecycled) {
                        preview.setImageBitmap(bmp)
                    }
                }
            }
            col.addView(
                preview,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(320)
                ).apply { bottomMargin = dp(14) }
            )

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun previewBtn(label: String, fillColor: Int, textColor: Int): TextView = TextView(context).apply {
                text = label
                textSize = 13.5f
                gravity = Gravity.CENTER
                minHeight = dp(48)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(14), dp(11), dp(14), dp(11))
                background = OrbitUi.rippleCard(fillColor, dp(18).toFloat(), palette)
                setTextColor(textColor)
            }
            val keepBtn = previewBtn("Send to Keep", palette.primaryContainer, palette.onPrimaryContainer).apply {
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val uri = NoteAttachmentStore.toContentUri(context, fileName)
                    sheet.dismiss()
                    ShareHelper.sendToGoogleKeep(context, note.text, imageUris = listOfNotNull(uri))
                }
            }
            val shareBtn = previewBtn("Share", palette.surfaceContainerHighest, palette.onSurface).apply {
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val uri = NoteAttachmentStore.toContentUri(context, fileName)
                    sheet.dismiss()
                    ShareHelper.shareTextAndImages(context, note.text, listOfNotNull(uri), "Share Photo")
                }
            }
            btnRow.addView(
                keepBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            )
            btnRow.addView(
                shareBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            col.addView(btnRow)
        }.show()
    }

    private fun showAddNoteSheet(editingNote: QuickNote? = null) {
        var dialogInput: EditText? = null
        var alsoSaveLocally = editingNote != null
        val originalAttachments = editingNote?.attachmentPaths?.toSet().orEmpty()
        val draftAttachments = ArrayList<String>(editingNote?.attachmentPaths.orEmpty())
        var committedDraft = false
        val sheet = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = when {
                editingNote == null -> "Quick Capture"
                editingNote.isTask -> "Edit Task"
                else -> "Edit Note"
            },
            subtitle = if (editingNote == null) {
                "Save in Orbit or hand off offline to Keep & Tasks"
            } else {
                "Update text, photos, or hand off offline to Keep & Tasks"
            }
        ) { sheet, col ->
            val input = AppCompatEditText(context).apply {
                hint = "Write or paste a note, task, or photo…"
                if (editingNote != null && editingNote.text.isNotEmpty()) {
                    setText(editingNote.text)
                    setSelection(editingNote.text.length)
                }
                textSize = 15f
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                    android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or
                    android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 2
                maxLines = 5
                gravity = Gravity.TOP or Gravity.START
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(16), dp(13), dp(16), dp(13))
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(palette.surfaceContainerHighest)
                }
            }
            col.addView(
                input,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            )

            val attachStroke = (0x30 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
            val attachToolbar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun buildChip(label: String, iconRes: Int): TextView = TextView(context).apply {
                text = label
                textSize = 12.5f
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(40)
                compoundDrawablePadding = dp(6)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = OrbitUi.rippleCard(
                    fillColor = palette.surfaceContainerHigh,
                    radiusPx = dp(16).toFloat(),
                    palette = palette,
                    strokeColor = attachStroke,
                    strokePx = dp(1)
                )
                setTextColor(palette.onSurface)
                val icon = ContextCompat.getDrawable(context, iconRes)?.mutate()
                icon?.setBounds(0, 0, dp(16), dp(16))
                icon?.setTint(palette.primary)
                setCompoundDrawablesRelative(icon, null, null, null)
            }

            val draftThumbScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = OVER_SCROLL_NEVER
                visibility = GONE
            }
            val draftThumbStrip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, dp(4))
            }
            draftThumbScroll.addView(draftThumbStrip)

            val attachCountLabel = TextView(context).apply {
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
                visibility = GONE
            }

            lateinit var renderDraftThumbs: () -> Unit
            renderDraftThumbs = {
                draftThumbStrip.removeAllViews()
                if (draftAttachments.isEmpty()) {
                    draftThumbScroll.visibility = GONE
                    attachCountLabel.visibility = GONE
                } else {
                    draftThumbScroll.visibility = VISIBLE
                    attachCountLabel.visibility = VISIBLE
                    attachCountLabel.text = "${draftAttachments.size}/${NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE}"
                    draftAttachments.forEachIndexed { idx, fileName ->
                        val holder = FrameLayout(context)
                        val thumb = buildRoundedThumbImage(dp(68), dp(14))
                        bindAttachmentThumbnail(thumb, fileName, maxPx = 256)
                        thumb.contentDescription = "Draft photo ${idx + 1}"
                        holder.addView(thumb, FrameLayout.LayoutParams(dp(68), dp(68)))

                        val removeBtn = ImageView(context).apply {
                            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
                            setColorFilter(palette.onPrimaryContainer)
                            setPadding(dp(4), dp(4), dp(4), dp(4))
                            contentDescription = "Remove photo"
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor((0xE6 shl 24) or (palette.primaryContainer and 0x00FFFFFF))
                            }
                            setOnClickListener {
                                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                                if (draftAttachments.remove(fileName)) {
                                    // Preserve original attachments on disk until Edit is saved so Cancel never loses photos
                                    if (fileName !in originalAttachments) {
                                        val appCtx = context.applicationContext
                                        thumbExecutor.execute {
                                            NoteAttachmentStore.deleteFiles(appCtx, listOf(fileName))
                                        }
                                    }
                                    renderDraftThumbs()
                                }
                            }
                        }
                        holder.addView(
                            removeBtn,
                            FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END).apply {
                                topMargin = dp(4)
                                marginEnd = dp(4)
                            }
                        )
                        draftThumbStrip.addView(
                            holder,
                            LinearLayout.LayoutParams(dp(68), dp(68)).apply {
                                if (idx < draftAttachments.lastIndex) marginEnd = dp(8)
                            }
                        )
                    }
                }
            }

            fun importImagesFromClip(clip: ClipData?, keepAliveToken: Any? = null): Boolean {
                val remaining = NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE - draftAttachments.size
                if (remaining <= 0) {
                    Toast.makeText(
                        context,
                        "Up to ${NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE} photos per note",
                        Toast.LENGTH_SHORT
                    ).show()
                    return false
                }
                val opened = NoteAttachmentStore.openImageDescriptorsFromClip(context, clip, remaining)
                if (opened.isEmpty()) return false
                val appCtx = context.applicationContext
                thumbExecutor.execute {
                    // Hold keepAliveToken (ContentInfoCompat) until descriptors finish copying
                    val tokenRef = keepAliveToken
                    val added = NoteAttachmentStore.importOpenedDescriptors(appCtx, opened, remaining)
                    tokenRef?.hashCode()
                    post {
                        if (added.isNotEmpty() && sheet.isShowing) {
                            val slotsNow = NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE - draftAttachments.size
                            val accepted = added.take(slotsNow.coerceAtLeast(0))
                            val overflow = added.drop(accepted.size)
                            if (overflow.isNotEmpty()) {
                                thumbExecutor.execute { NoteAttachmentStore.deleteFiles(appCtx, overflow) }
                            }
                            if (accepted.isNotEmpty()) {
                                OrbitUi.haptic(input, HapticFeedbackConstants.KEYBOARD_TAP)
                                draftAttachments.addAll(accepted)
                                renderDraftThumbs()
                            }
                        } else if (added.isNotEmpty()) {
                            thumbExecutor.execute { NoteAttachmentStore.deleteFiles(appCtx, added) }
                        }
                    }
                }
                return true
            }

            // Accept pasted screenshots/photos from Gboard/Samsung keyboard clipboard bar,
            // long-press Paste, and drag-and-drop directly into the Quick Capture input box.
            ViewCompat.setOnReceiveContentListener(input, arrayOf("image/*")) { _, payload ->
                val split = payload.partition { item -> item.uri != null }
                val uriContent = split.first
                val remainingText = split.second
                if (uriContent != null) {
                    importImagesFromClip(uriContent.clip, keepAliveToken = uriContent)
                }
                remainingText
            }

            val addPhotosBtn = buildChip("Add photos", R.drawable.ic_image).apply {
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val remaining = NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE - draftAttachments.size
                    if (remaining <= 0) {
                        Toast.makeText(
                            context,
                            "Up to ${NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE} photos per note",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnClickListener
                    }
                    val imm = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    imm?.hideSoftInputFromWindow(input.windowToken, 0)
                    onPickNoteImages?.invoke(remaining) { added ->
                        if (added.isNotEmpty() && sheet.isShowing) {
                            draftAttachments.addAll(added.take(remaining))
                            renderDraftThumbs()
                        } else if (added.isNotEmpty() && !sheet.isShowing) {
                            val appCtx = context.applicationContext
                            thumbExecutor.execute { NoteAttachmentStore.deleteFiles(appCtx, added) }
                        }
                    }
                }
            }
            attachToolbar.addView(
                addPhotosBtn,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
            )

            if (NoteAttachmentStore.hasClipboardImage(context)) {
                val pastePhotoBtn = buildChip("Paste", R.drawable.ic_copy).apply {
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        val clip = runCatching { cm?.primaryClip }.getOrNull()
                        if (!importImagesFromClip(clip)) {
                            if (draftAttachments.size < NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE) {
                                Toast.makeText(context, "No copied photo in clipboard", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                attachToolbar.addView(
                    pastePhotoBtn,
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8)
                    }
                )
            }

            if (ScreenshotHelper.hasMediaReadPermission(context) && onAttachLatestScreenshot != null) {
                val latestBtn = buildChip("Latest", R.drawable.ic_sparkle).apply {
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        if (draftAttachments.size >= NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE) {
                            Toast.makeText(
                                context,
                                "Up to ${NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE} photos per note",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@setOnClickListener
                        }
                        onAttachLatestScreenshot?.invoke { savedName ->
                            if (savedName == null) {
                                Toast.makeText(context, "No recent screenshot found", Toast.LENGTH_SHORT).show()
                            } else if (sheet.isShowing) {
                                draftAttachments.add(savedName)
                                renderDraftThumbs()
                            } else {
                                val appCtx = context.applicationContext
                                thumbExecutor.execute { NoteAttachmentStore.deleteFiles(appCtx, listOf(savedName)) }
                            }
                        }
                    }
                }
                attachToolbar.addView(
                    latestBtn,
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8)
                    }
                )
            }

            attachToolbar.addView(
                View(context),
                LinearLayout.LayoutParams(0, 1, 1f)
            )
            attachToolbar.addView(attachCountLabel)
            col.addView(
                attachToolbar,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            )
            col.addView(
                draftThumbScroll,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            )
            if (draftAttachments.isNotEmpty()) {
                renderDraftThumbs()
            }

            fun buildActionButton(
                label: String,
                iconRes: Int,
                fillColor: Int,
                textColor: Int,
                iconTint: Int,
                strokeColor: Int = 0
            ): TextView = TextView(context).apply {
                text = label
                textSize = 13.5f
                gravity = Gravity.CENTER
                minHeight = dp(48)
                compoundDrawablePadding = dp(7)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(14), dp(11), dp(14), dp(11))
                background = OrbitUi.rippleCard(
                    fillColor = fillColor,
                    radiusPx = dp(18).toFloat(),
                    palette = palette,
                    strokeColor = strokeColor,
                    strokePx = if (strokeColor != 0) dp(1) else 0
                )
                setTextColor(textColor)
                val icon = ContextCompat.getDrawable(context, iconRes)?.mutate()
                icon?.setBounds(0, 0, dp(16), dp(16))
                icon?.setTint(iconTint)
                setCompoundDrawablesRelative(icon, null, null, null)
            }

            fun commitLocal(asTask: Boolean, raw: String) {
                val attachments = draftAttachments.toList()
                if (editingNote != null) {
                    onUpdateQuickNote?.invoke(editingNote.id, raw, asTask, attachments)
                } else {
                    onAddQuickNote?.invoke(raw, asTask, attachments)
                }
            }

            val notePrimary = editingNote != null && !editingNote.isTask
            val taskPrimary = editingNote == null || editingNote.isTask

            val localBtnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val saveNote = buildActionButton(
                label = "Save Note",
                iconRes = R.drawable.ic_note,
                fillColor = if (notePrimary) palette.primaryContainer else palette.surfaceContainerHighest,
                textColor = if (notePrimary) palette.onPrimaryContainer else palette.onSurface,
                iconTint = if (notePrimary) palette.onPrimaryContainer else palette.primary
            ).apply {
                setOnClickListener {
                    val raw = input.text?.toString().orEmpty().trim()
                    if (raw.isEmpty() && draftAttachments.isEmpty()) {
                        Toast.makeText(context, "Add text or a photo first", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    committedDraft = true
                    sheet.dismiss()
                    commitLocal(asTask = false, raw = raw)
                }
            }
            val saveTask = buildActionButton(
                label = "Save Task",
                iconRes = R.drawable.ic_check,
                fillColor = if (taskPrimary) palette.primaryContainer else palette.surfaceContainerHighest,
                textColor = if (taskPrimary) palette.onPrimaryContainer else palette.onSurface,
                iconTint = if (taskPrimary) palette.onPrimaryContainer else palette.primary
            ).apply {
                setOnClickListener {
                    val raw = input.text?.toString().orEmpty().trim()
                    if (raw.isEmpty() && draftAttachments.isEmpty()) {
                        Toast.makeText(context, "Add text or a photo first", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    committedDraft = true
                    sheet.dismiss()
                    commitLocal(asTask = true, raw = raw)
                }
            }
            localBtnRow.addView(
                saveNote,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            )
            localBtnRow.addView(
                saveTask,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            col.addView(localBtnRow)

            val handoffHeaderRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(14), dp(2), dp(8))
            }
            val handoffCaption = TextView(context).apply {
                text = "Direct offline handoff"
                textSize = 12f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onSurfaceVariant)
            }
            val keepCopyToggle = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = OrbitUi.rippleCard(0x00000000, dp(14).toFloat(), palette)
            }
            val toggleCircle = FrameLayout(context)
            val toggleCheck = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
                setColorFilter(palette.onPrimaryContainer)
            }
            toggleCircle.addView(toggleCheck, FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER))
            val toggleLabel = TextView(context).apply {
                text = "Also save in Orbit"
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
            }
            fun syncToggleVisual() {
                toggleCircle.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (alsoSaveLocally) {
                        setColor(palette.primaryContainer)
                    } else {
                        setColor(0x00000000)
                        setStroke(dp(1), palette.outlineVariant)
                    }
                }
                toggleCheck.visibility = if (alsoSaveLocally) VISIBLE else INVISIBLE
                toggleLabel.setTextColor(if (alsoSaveLocally) palette.onSurface else palette.onSurfaceVariant)
            }
            syncToggleVisual()
            keepCopyToggle.addView(toggleCircle, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(6) })
            keepCopyToggle.addView(toggleLabel)
            keepCopyToggle.setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                alsoSaveLocally = !alsoSaveLocally
                syncToggleVisual()
            }
            handoffHeaderRow.addView(handoffCaption, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            handoffHeaderRow.addView(keepCopyToggle)
            col.addView(handoffHeaderRow)

            val handoffStroke = (0x34 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
            val handoffBtnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val sendKeepBtn = buildActionButton(
                label = "Google Keep",
                iconRes = R.drawable.ic_open_in_new,
                fillColor = palette.surfaceContainerHigh,
                textColor = palette.onSurface,
                iconTint = palette.primary,
                strokeColor = handoffStroke
            ).apply {
                setOnClickListener {
                    val raw = input.text?.toString().orEmpty().trim()
                    if (raw.isEmpty() && draftAttachments.isEmpty()) {
                        Toast.makeText(context, "Add text or a photo first", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    committedDraft = true
                    val attachments = draftAttachments.toList()
                    if (alsoSaveLocally) {
                        commitLocal(asTask = false, raw = raw)
                    }
                    val uris = NoteAttachmentStore.toContentUris(context, attachments)
                    sheet.dismiss()
                    ShareHelper.sendToGoogleKeep(context, raw, imageUris = uris)
                }
            }
            val sendTasksBtn = buildActionButton(
                label = "Google Tasks",
                iconRes = R.drawable.ic_open_in_new,
                fillColor = palette.surfaceContainerHigh,
                textColor = palette.onSurface,
                iconTint = palette.primary,
                strokeColor = handoffStroke
            ).apply {
                setOnClickListener {
                    val raw = input.text?.toString().orEmpty().trim()
                    if (raw.isEmpty() && draftAttachments.isEmpty()) {
                        Toast.makeText(context, "Enter a task first", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val attachments = draftAttachments.toList()
                    if (raw.isEmpty()) {
                        ShareHelper.sendToGoogleTasks(context, raw, hasAttachments = true)
                        return@setOnClickListener
                    }
                    if (alsoSaveLocally) {
                        committedDraft = true
                        commitLocal(asTask = true, raw = raw)
                    }
                    sheet.dismiss()
                    ShareHelper.sendToGoogleTasks(context, raw, hasAttachments = attachments.isNotEmpty())
                }
            }
            handoffBtnRow.addView(
                sendKeepBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            )
            handoffBtnRow.addView(
                sendTasksBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            col.addView(handoffBtnRow)
            dialogInput = input
        }
        sheet.setOnDismissListener {
            if (!committedDraft) {
                val newlyAddedUnused = draftAttachments.filterNot { it in originalAttachments }
                if (newlyAddedUnused.isNotEmpty()) {
                    val appCtx = context.applicationContext
                    thumbExecutor.execute { NoteAttachmentStore.deleteFiles(appCtx, newlyAddedUnused) }
                }
            }
        }
        sheet.show()
        dialogInput?.let { et ->
            et.requestFocus()
            et.postDelayed({
                val imm = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                imm?.showSoftInput(et, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }, 90L)
        }
    }

    private fun cardLp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        }

    private class WrapChipLayout(context: Context) : ViewGroup(context) {
        private val spacingPx = (8 * context.resources.displayMetrics.density).roundToInt()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxW = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
            val availW = (maxW - paddingLeft - paddingRight).coerceAtLeast(1)
            var x = 0
            var y = 0
            var rowH = 0
            val childWidthSpec = MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST)
            val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                child.measure(childWidthSpec, childHeightSpec)
                val cw = child.measuredWidth
                val ch = child.measuredHeight
                if (x > 0 && x + cw > availW) {
                    x = 0
                    y += rowH + spacingPx
                    rowH = 0
                }
                x += cw + spacingPx
                rowH = maxOf(rowH, ch)
            }
            val totalH = paddingTop + y + rowH + paddingBottom
            setMeasuredDimension(maxW, resolveSize(totalH, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val availW = (r - l - paddingLeft - paddingRight).coerceAtLeast(1)
            var x = paddingLeft
            var y = paddingTop
            var rowH = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                val cw = child.measuredWidth
                val ch = child.measuredHeight
                if (x > paddingLeft && x - paddingLeft + cw > availW) {
                    x = paddingLeft
                    y += rowH + spacingPx
                    rowH = 0
                }
                child.layout(x, y, x + cw, y + ch)
                x += cw + spacingPx
                rowH = maxOf(rowH, ch)
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    companion object {
        private val thumbExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "orbit-note-thumbs").apply { isDaemon = true }
        }
    }
}
