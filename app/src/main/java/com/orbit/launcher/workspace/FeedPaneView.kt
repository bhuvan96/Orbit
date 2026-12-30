package com.orbit.launcher.workspace

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.text.TextUtils
import android.util.AttributeSet
import android.util.SizeF
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.AudioOutputController
import com.orbit.launcher.smartspace.AudioOutputSnapshot
import com.orbit.launcher.smartspace.BluetoothDeviceBattery
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.CatchUpCapsuleEngine
import com.orbit.launcher.smartspace.DepartureBrief
import com.orbit.launcher.smartspace.MediaInfo
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import com.orbit.launcher.widgets.OrbitWidgetHost
import com.orbit.launcher.widgets.OrbitWidgetHostView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Left-swipe Cockpit Feed Pane.
 * Strictly dormant when off-screen: battery receiver and timer ticks run only while visible.
 */
class FeedPaneView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ScrollView(context, attrs) {

    private val contentCol = LinearLayout(context)
    private val agendaCard = LinearLayout(context)
    private val agendaHeaderTitle = TextView(context)
    private val agendaList = LinearLayout(context)
    private val widgetCard = FrameLayout(context)
    private val widgetPlaceholder = TextView(context)

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var widgetHost: OrbitWidgetHost? = null
    private var appWidgetManager: AppWidgetManager? = null
    private var boundWidgetId: Int = 0
    private var feedVisible = false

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

    private val noteEditorSheet: FeedNoteEditorSheet by lazy {
        FeedNoteEditorSheet(object : FeedNoteEditorSheet.Host {
            override val context get() = this@FeedPaneView.context
            override val palette get() = this@FeedPaneView.palette
            override fun postToView(action: () -> Unit) {
                this@FeedPaneView.post(action)
            }
            override fun onPickNoteImages(remaining: Int, callback: (List<String>) -> Unit) {
                onPickNoteImages?.invoke(remaining, callback)
            }
            override fun hasAttachLatestScreenshot(): Boolean = onAttachLatestScreenshot != null
            override fun onAttachLatestScreenshot(callback: (String?) -> Unit) {
                onAttachLatestScreenshot?.invoke(callback)
            }
            override fun onAddQuickNote(text: String, asTask: Boolean, attachments: List<String>) {
                onAddQuickNote?.invoke(text, asTask, attachments)
            }
            override fun onUpdateQuickNote(id: String, text: String, asTask: Boolean, attachments: List<String>) {
                onUpdateQuickNote?.invoke(id, text, asTask, attachments)
            }
        })
    }

    private val headerSection = FeedHeaderStatusSection(
        context = context,
        thumbExecutor = thumbExecutor,
        postToUi = { r -> post(r) },
        onOpenSettings = { onOpenSettings?.invoke() },
        onDepartureNavigate = { onDepartureNavigate?.invoke(it) },
        onDepartureOpenEvent = { onDepartureOpenEvent?.invoke(it) },
        onDepartureDismiss = { onDepartureDismiss?.invoke(it) },
        onOpenParkedCarDetails = { onOpenParkedCarDetails?.invoke() },
        onParkedCarQuickMeter = { onParkedCarQuickMeter?.invoke(it) },
        onParkedCarClear = { onParkedCarClear?.invoke() },
        parkedPhotoLoader = { parkedPhotoLoader }
    )

    private val controlsSection = FeedControlsSection(
        context = context,
        hostView = this,
        isFeedVisible = { feedVisible },
        onMediaOpen = { onMediaOpen?.invoke() },
        onMediaToggle = { onMediaToggle?.invoke() },
        onMediaNext = { onMediaNext?.invoke() },
        onOpenAudioOutput = {
            onOpenAudioOutput?.invoke() ?: AudioOutputController.openSystemOutputSwitcher(context)
        },
        onSelectFocusMode = { onSelectFocusMode?.invoke(it) },
        onStartQuickTimer = { d, p -> onStartQuickTimer?.invoke(d, p) },
        onToggleTimerPause = { onToggleTimerPause?.invoke() },
        onExtendTimer = { onExtendTimer?.invoke() },
        onStopTimer = { onStopTimer?.invoke() },
        onNextTimerPhase = { onNextTimerPhase?.invoke() }
    )

    private val digestSection = FeedDigestSectionView(
        context = context,
        onRemoveDigestPackage = { pkg -> onRemoveDigestPackage?.invoke(pkg) }
    )

    private val notesSection = FeedNotesSectionView(
        context = context,
        noteEditorSheet = { noteEditorSheet },
        onToggleNoteDone = { onToggleNoteDone?.invoke(it) },
        onToggleNotePinned = { onToggleNotePinned?.invoke(it) },
        onDeleteNote = { onDeleteNote?.invoke(it) }
    )

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            readBattery(intent)
        }
    }

    init {
        overScrollMode = OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        contentCol.orientation = LinearLayout.VERTICAL
        contentCol.setPadding(dp(16), dp(18), dp(16), dp(24))

        contentCol.addView(headerSection.headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        contentCol.addView(headerSection.statusStrip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        contentCol.addView(headerSection.departureCard, cardLp())
        contentCol.addView(headerSection.parkedCarCard, cardLp())
        contentCol.addView(controlsSection.mediaCard, cardLp())
        contentCol.addView(controlsSection.audioOutputCard, cardLp())
        contentCol.addView(controlsSection.focusCard, cardLp())
        contentCol.addView(controlsSection.timerCard, cardLp())
        buildAgendaCard()
        contentCol.addView(digestSection, cardLp())
        contentCol.addView(notesSection, cardLp())
        buildWidgetCard()
        addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        applyPalette(palette)
    }

    fun applySystemInsets(topInset: Int, bottomInset: Int) {
        contentCol.setPadding(dp(16), topInset + dp(16), dp(16), bottomInset + dp(24))
    }

    fun attachWidgetHost(host: OrbitWidgetHost, manager: AppWidgetManager) {
        this.widgetHost = host
        this.appWidgetManager = manager
    }

    fun onFeedVisible() {
        headerSection.refreshGreetingAndDate()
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
        headerSection.renderAllStatus()
        onRefreshAudioOutput?.invoke()
        controlsSection.renderTimerCard()
    }

    fun onFeedHidden() {
        if (!feedVisible) return
        feedVisible = false
        controlsSection.cancelTimerTick()
        runCatching { context.unregisterReceiver(batteryReceiver) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attachFeedWidgetCallbacks()
        if (feedVisible && windowVisibility == VISIBLE) controlsSection.renderTimerCard()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && feedVisible) controlsSection.renderTimerCard()
        else controlsSection.cancelTimerTick()
    }

    override fun onDetachedFromWindow() {
        controlsSection.cancelTimerTick()
        clearFeedWidgetCallbacks()
        super.onDetachedFromWindow()
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val cardBg = (0xDA shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val stroke = (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF)
        listOf(agendaCard, widgetCard).forEach { card ->
            card.background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(cardBg)
                setStroke(dp(1), stroke)
            }
        }
        agendaHeaderTitle.setTextColor(palette.primary)
        widgetPlaceholder.background = OrbitUi.rippleCard(0x00000000, dp(24).toFloat(), palette)
        widgetPlaceholder.setTextColor(palette.onSurfaceVariant)
        val widgetIcon = ContextCompat.getDrawable(context, R.drawable.ic_widgets)?.mutate()
        widgetIcon?.setBounds(0, 0, dp(18), dp(18))
        widgetIcon?.setTint(palette.primary)
        widgetPlaceholder.setCompoundDrawablesRelative(widgetIcon, null, null, null)

        headerSection.applyPalette(palette)
        controlsSection.applyPalette(palette)
        digestSection.applyPalette(palette)
        notesSection.applyPalette(palette)
    }

    fun updateFocusTimer(session: FocusTimerSession?) = controlsSection.updateFocusTimer(session)
    fun updateParkedCar(session: ParkedCarSession?) = headerSection.updateParkedCar(session)
    fun updateDepartureBrief(brief: DepartureBrief?) = headerSection.updateDepartureBrief(brief)
    fun updateFocusMode(mode: FocusMode) = controlsSection.updateFocusMode(mode)
    fun updateMedia(media: MediaInfo?) = controlsSection.updateMedia(media)
    fun updateBluetooth(devices: List<BluetoothDeviceBattery>) = headerSection.updateBluetooth(devices)
    fun updateAudioOutput(snapshot: AudioOutputSnapshot) = controlsSection.updateAudioOutput(snapshot)

    fun updateNotes(notes: List<QuickNote>) {
        // Private notes live exclusively inside the Biometric Private Vault
        notesSection.update(notes.filterNot { it.isPrivate })
    }

    fun updateQuietDigest(
        notifications: List<ActiveNotificationItem>,
        prefs: OrbitPrefs,
        effectiveFocusMode: FocusMode
    ) {
        val partition = CatchUpCapsuleEngine.partition(notifications, prefs, effectiveFocusMode)
        digestSection.update(partition, effectiveFocusMode)
    }

    fun updateAgenda(events: List<CalendarEventItem>) {
        agendaList.removeAllViews()
        if (events.isEmpty()) {
            agendaList.addView(TextView(context).apply {
                text = context.getString(R.string.ws_clear_schedule_for_the_next_24_hours)
                textSize = 13.5f
                setTextColor(palette.onSurfaceVariant)
            })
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
            col.addView(TextView(context).apply {
                text = ev.title
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurface)
            })
            col.addView(TextView(context).apply {
                text = "${fmt.format(Date(ev.startMs))} – ${fmt.format(Date(ev.endMs))}"
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
            })
            row.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (ev.meetingLink != null) {
                row.addView(TextView(context).apply {
                    text = context.getString(R.string.ws_join)
                    textSize = 12f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(dp(14), dp(6), dp(14), dp(6))
                    background = OrbitUi.rippleCard(palette.primaryContainer, dp(16).toFloat(), palette)
                    setTextColor(palette.onPrimaryContainer)
                    setOnClickListener {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(ev.meetingLink.url))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                })
            }
            agendaList.addView(row)
        }
    }

    private fun attachFeedWidgetCallbacks() {
        for (i in 1 until widgetCard.childCount) {
            val hv = widgetCard.getChildAt(i) as? OrbitWidgetHostView ?: continue
            hv.onWidgetLongPress = {
                OrbitUi.createBottomSheet(context, palette, context.getString(R.string.ws_dashboard_widget)) { sheet, col ->
                    col.addView(OrbitUi.sheetActionRow(context, palette, R.drawable.ic_widgets, context.getString(R.string.ws_replace_widget), pos = OrbitUi.SegmentPos.TOP, tintPrimary = true) {
                        sheet.dismiss()
                        onPickFeedWidget?.invoke()
                    })
                    col.addView(OrbitUi.sheetActionRow(context, palette, R.drawable.ic_delete, context.getString(R.string.ws_remove_widget), pos = OrbitUi.SegmentPos.BOTTOM, bottomMarginDp = 0) {
                        sheet.dismiss()
                        onRemoveFeedWidget?.invoke()
                    })
                }.show()
            }
        }
    }

    private fun clearFeedWidgetCallbacks() {
        for (i in 1 until widgetCard.childCount) {
            (widgetCard.getChildAt(i) as? OrbitWidgetHostView)?.clearCallbacks()
        }
    }

    fun updateFeedWidget(
        widgetId: Int,
        pendingBackup: com.orbit.launcher.core.WidgetProviderBackup? = null
    ) {
        if (widgetId == boundWidgetId && widgetId > 0 && widgetCard.childCount > 1) return
        boundWidgetId = widgetId
        clearFeedWidgetCallbacks()
        while (widgetCard.childCount > 1) widgetCard.removeViewAt(1)
        if (widgetId <= 0) {
            widgetPlaceholder.visibility = VISIBLE
            widgetPlaceholder.text = if (pendingBackup != null) {
                val label = pendingBackup.label.ifBlank { "Widget" }
                "Tap to restore $label"
            } else {
                context.getString(R.string.ws_pin_a_dashboard_widget)
            }
            widgetCard.layoutParams = widgetCard.layoutParams.apply { height = LayoutParams.WRAP_CONTENT }
            return
        }
        widgetPlaceholder.text = context.getString(R.string.ws_pin_a_dashboard_widget)
        val host = widgetHost ?: return
        val mgr = appWidgetManager ?: return
        val info = runCatching { mgr.getAppWidgetInfo(widgetId) }.getOrNull() ?: run {
            widgetPlaceholder.visibility = VISIBLE
            return
        }
        val hostView = runCatching {
            host.createView(context.applicationContext, widgetId, info) as OrbitWidgetHostView
        }.getOrNull() ?: return

        widgetPlaceholder.visibility = GONE
        widgetCard.layoutParams = widgetCard.layoutParams.apply { height = dp(200) }
        widgetCard.addView(hostView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        attachFeedWidgetCallbacks()
        val wDp = ((resources.displayMetrics.widthPixels - dp(48)) / resources.displayMetrics.density).roundToInt()
        runCatching { hostView.updateAppWidgetSize(Bundle(), listOf(SizeF(wDp.toFloat(), 200f))) }
    }

    private fun readBattery(intent: Intent?) {
        if (intent == null) return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) (level * 100f / scale).roundToInt() else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        headerSection.setBatteryState(pct, charging)
    }

    private fun buildAgendaCard() {
        agendaCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        agendaHeaderTitle.apply {
            text = context.getString(R.string.ws_upcoming_agenda)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, 0, dp(8))
        }
        agendaCard.addView(agendaHeaderTitle)
        agendaList.orientation = LinearLayout.VERTICAL
        agendaCard.addView(agendaList)
        contentCol.addView(agendaCard, cardLp())
    }

    private fun buildWidgetCard() {
        widgetPlaceholder.apply {
            text = context.getString(R.string.ws_pin_a_dashboard_widget)
            textSize = 13.5f
            gravity = Gravity.CENTER
            compoundDrawablePadding = dp(8)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(16), dp(18), dp(16), dp(18))
            setOnClickListener { onPickFeedWidget?.invoke() }
        }
        widgetCard.addView(widgetPlaceholder, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentCol.addView(widgetCard, cardLp())
    }

    private fun cardLp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }

    companion object {
        private val thumbExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "orbit-note-thumbs").apply { isDaemon = true }
        }
    }
}
