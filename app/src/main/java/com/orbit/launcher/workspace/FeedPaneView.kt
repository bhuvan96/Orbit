package com.orbit.launcher.workspace

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.smartspace.AudioOutputController
import com.orbit.launcher.smartspace.AudioOutputSnapshot
import com.orbit.launcher.smartspace.AudioRouteKind
import com.orbit.launcher.smartspace.BluetoothDeviceBattery
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.MediaInfo
import com.orbit.launcher.widgets.OrbitWidgetHost
import com.orbit.launcher.widgets.OrbitWidgetHostView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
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

    private val agendaCard = LinearLayout(context)
    private val agendaHeaderTitle = TextView(context)
    private val agendaList = LinearLayout(context)

    private val notesCard = LinearLayout(context)
    private val notesHeaderTitle = TextView(context)
    private val notesShareBtn = ImageView(context)
    private val notesAddBtn = TextView(context)
    private val notesList = LinearLayout(context)
    private val notesSelectionBar = LinearLayout(context)
    private val notesSelectAllBtn = TextView(context)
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
    private var currentNotes: List<QuickNote> = emptyList()
    private var notesSelectionMode = false
    private val selectedNoteIds = LinkedHashSet<String>()

    var onMediaToggle: (() -> Unit)? = null
    var onMediaNext: (() -> Unit)? = null
    var onAddQuickNote: ((String, Boolean) -> Unit)? = null
    var onToggleNoteDone: ((String) -> Unit)? = null
    var onDeleteNote: ((String) -> Unit)? = null
    var onPickFeedWidget: (() -> Unit)? = null
    var onRemoveFeedWidget: (() -> Unit)? = null
    var onOpenAudioOutput: (() -> Unit)? = null
    var onRefreshAudioOutput: (() -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null
    var onSelectFocusMode: ((FocusMode) -> Unit)? = null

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
        buildMediaCard()
        buildAudioOutputCard()
        buildFocusCard()
        buildAgendaCard()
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
        onRefreshAudioOutput?.invoke()
    }

    fun onFeedHidden() {
        if (!feedVisible) return
        feedVisible = false
        runCatching { context.unregisterReceiver(batteryReceiver) }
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
        headerSettingsBtn.background = OrbitUi.rippleCard(gearBg, dp(19).toFloat(), palette)
        headerSettingsBtn.setColorFilter(homeColor)

        val cardBg = (0xDA shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val stroke = (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF)
        listOf(mediaCard, focusCard, agendaCard, notesCard, widgetCard).forEach { card ->
            card.background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(cardBg)
                setStroke(dp(1), stroke)
            }
        }
        focusTitle.setTextColor(palette.primary)
        focusDescView.setTextColor(palette.onSurfaceVariant)
        audioOutputCard.background = OrbitUi.rippleCard(
            cardBg,
            dp(24).toFloat(),
            palette,
            strokeColor = stroke,
            strokePx = dp(1)
        )
        mediaTitle.setTextColor(palette.onSurface)
        mediaArtist.setTextColor(palette.onSurfaceVariant)
        mediaPlayBtn.background = OrbitUi.rippleCard(palette.primaryContainer, dp(20).toFloat(), palette)
        mediaPlayBtn.setColorFilter(palette.onPrimaryContainer)
        mediaNextBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(18).toFloat(), palette)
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
        notesHeaderTitle.setTextColor(palette.primary)
        notesShareBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
        notesShareBtn.setColorFilter(palette.primary)
        notesAddBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
        notesAddBtn.setTextColor(palette.primary)
        notesSelectAllBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
        notesSelectAllBtn.setTextColor(palette.onSurface)
        notesCopySelBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
        notesCopySelBtn.setTextColor(palette.onSurface)
        notesShareSelBtn.background = OrbitUi.rippleCard(palette.primaryContainer, dp(14).toFloat(), palette)
        notesShareSelBtn.setTextColor(palette.onPrimaryContainer)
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
        renderAudioOutput()
        renderFocusChips()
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
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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
        currentNotes = notes
        val validIds = notes.mapTo(HashSet()) { it.id }
        selectedNoteIds.retainAll(validIds)
        if (notes.isEmpty()) {
            notesSelectionMode = false
            selectedNoteIds.clear()
        }
        renderNotes()
    }

    private fun renderNotes() {
        notesList.removeAllViews()
        notesShareBtn.visibility = if (currentNotes.isNotEmpty()) VISIBLE else GONE
        if (currentNotes.isEmpty()) {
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
        for (note in visibleNotes) {
            val isSelected = note.id in selectedNoteIds
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(7), dp(4), dp(7))
                if (notesSelectionMode) {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(if (isSelected) (0x24 shl 24) or (palette.primary and 0x00FFFFFF) else 0x00000000)
                    }
                }
            }
            if (notesSelectionMode) {
                val checkCircle = FrameLayout(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (isSelected) {
                            setColor(palette.primaryContainer)
                        } else {
                            setColor(0x00000000)
                            setStroke(dp(1), palette.outlineVariant)
                        }
                    }
                }
                val checkIcon = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
                    setColorFilter(palette.onPrimaryContainer)
                    visibility = if (isSelected) VISIBLE else INVISIBLE
                }
                checkCircle.addView(checkIcon, FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER))
                row.addView(checkCircle, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) })
            }
            val label = TextView(context).apply {
                val prefix = when {
                    note.isTask && note.done -> "☑ "
                    note.isTask -> "☐ "
                    else -> "• "
                }
                text = "$prefix${note.text}"
                textSize = 14f
                setTextColor(if (note.done) palette.onSurfaceVariant else palette.onSurface)
            }
            val toggleSelect = {
                if (!notesSelectionMode) {
                    notesSelectionMode = true
                    selectedNoteIds.clear()
                    selectedNoteIds += note.id
                } else {
                    if (!selectedNoteIds.remove(note.id)) {
                        selectedNoteIds += note.id
                    }
                }
                renderNotes()
            }
            row.setOnClickListener {
                if (notesSelectionMode) {
                    toggleSelect()
                } else if (note.isTask) {
                    onToggleNoteDone?.invoke(note.id)
                } else {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Note", note.text))
                    Toast.makeText(context, "Copied note", Toast.LENGTH_SHORT).show()
                }
            }
            row.setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (!notesSelectionMode) {
                    notesSelectionMode = true
                    selectedNoteIds.clear()
                    selectedNoteIds += note.id
                } else {
                    toggleSelect()
                }
                renderNotes()
                true
            }
            val del = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
                setColorFilter(palette.onSurfaceVariant)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                background = OrbitUi.rippleCard(0x00000000, dp(14).toFloat(), palette)
                visibility = if (notesSelectionMode) GONE else VISIBLE
                setOnClickListener { onDeleteNote?.invoke(note.id) }
            }
            row.addView(label, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(del, LinearLayout.LayoutParams(dp(28), dp(28)))
            notesList.addView(row)
        }

        if (notesSelectionMode) {
            notesSelectionBar.visibility = VISIBLE
            val selCount = selectedNoteIds.size
            val allSelected = visibleNotes.isNotEmpty() && visibleNotes.all { it.id in selectedNoteIds }
            notesSelectAllBtn.text = if (allSelected) "None" else "All"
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
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { onOpenSettings?.invoke() }
        }
        headerRow.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(headerSettingsBtn, LinearLayout.LayoutParams(dp(38), dp(38)))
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
            setPadding(dp(9), dp(9), dp(9), dp(9))
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                it.scaleX = 0.90f
                it.scaleY = 0.90f
                SpringPhysics.releaseBounce(it)
                onMediaToggle?.invoke()
            }
        }
        mediaNextBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_next))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onMediaNext?.invoke()
            }
        }
        mediaCard.addView(mediaArt)
        mediaCard.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        mediaCard.addView(mediaPlayBtn, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) })
        mediaCard.addView(mediaNextBtn, LinearLayout.LayoutParams(dp(36), dp(36)))
        contentCol.addView(mediaCard, cardLp())
    }

    private fun buildAudioOutputCard() {
        val openSheet = {
            onOpenAudioOutput?.invoke() ?: AudioOutputController.openSystemOutputSwitcher(context)
        }
        audioOutputCard.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { openSheet() }
        }
        audioOutputIcon.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_phone))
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
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener { openSheet() }
        }
        audioOutputCard.addView(audioOutputIcon, LinearLayout.LayoutParams(dp(36), dp(36)).apply {
            marginEnd = dp(12)
        })
        audioOutputCard.addView(audioOutputTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        audioOutputCard.addView(audioSwitchBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(10)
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
            setPadding(dp(7), dp(7), dp(7), dp(7))
            contentDescription = "Select & Share Notes"
            visibility = GONE
            setOnClickListener {
                if (currentNotes.size == 1 && !notesSelectionMode) {
                    ShareHelper.shareText(context, ShareHelper.formatNotesForShare(currentNotes), "Share Note")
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
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(11), dp(5), dp(11), dp(5))
            setOnClickListener { showAddNoteSheet() }
        }
        header.addView(notesHeaderTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(notesShareBtn, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(6) })
        header.addView(notesAddBtn)
        notesCard.addView(header)
        notesList.orientation = LinearLayout.VERTICAL
        notesCard.addView(notesList)

        notesSelectionBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
            visibility = GONE
        }
        fun styleBarBtn(tv: TextView, label: String) = tv.apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(11), dp(7), dp(11), dp(7))
        }
        styleBarBtn(notesSelectAllBtn, "All").setOnClickListener {
            val visible = currentNotes.take(20)
            val allSelected = visible.isNotEmpty() && visible.all { it.id in selectedNoteIds }
            selectedNoteIds.clear()
            if (!allSelected) selectedNoteIds.addAll(visible.map { it.id })
            renderNotes()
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
            val text = ShareHelper.formatNotesForShare(chosen)
            if (text.isNotEmpty()) {
                ShareHelper.shareText(context, text, "Share ${chosen.size} items")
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
        val barLp = { endMargin: Int ->
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(endMargin)
            }
        }
        notesSelectionBar.addView(notesSelectAllBtn, barLp(6))
        notesSelectionBar.addView(notesCopySelBtn, barLp(6))
        notesSelectionBar.addView(notesShareSelBtn, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        notesSelectionBar.addView(notesCancelSelBtn, barLp(0))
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

    private fun showAddNoteSheet() {
        var dialogInput: EditText? = null
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Quick Capture",
            subtitle = "Save a local task or quick note"
        ) { sheet, col ->
            val input = EditText(context).apply {
                hint = "Write a quick note or task…"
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
                ).apply { bottomMargin = dp(12) }
            )

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }
            val saveNote = TextView(context).apply {
                text = "Save Note"
                textSize = 13.5f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(18).toFloat(), palette)
                setTextColor(palette.onSurface)
                setOnClickListener {
                    sheet.dismiss()
                    onAddQuickNote?.invoke(input.text?.toString().orEmpty(), false)
                }
            }
            val saveTask = TextView(context).apply {
                text = "Save Task"
                textSize = 13.5f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = OrbitUi.rippleCard(palette.primaryContainer, dp(18).toFloat(), palette)
                setTextColor(palette.onPrimaryContainer)
                setOnClickListener {
                    sheet.dismiss()
                    onAddQuickNote?.invoke(input.text?.toString().orEmpty(), true)
                }
            }
            btnRow.addView(
                saveNote,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
            )
            btnRow.addView(saveTask)
            col.addView(btnRow)
            dialogInput = input
        }.show()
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
}
