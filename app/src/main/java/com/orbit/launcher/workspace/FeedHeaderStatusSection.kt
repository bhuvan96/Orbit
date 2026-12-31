package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.smartspace.AudioRouteKind
import com.orbit.launcher.smartspace.BluetoothDeviceBattery
import com.orbit.launcher.smartspace.DepartureBrief
import com.orbit.launcher.smartspace.DepartureTriggerReason
import com.orbit.launcher.smartspace.ParkedCarPolicy
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.math.roundToInt

/**
 * Owns the Feed header greeting/settings button, battery & Bluetooth status strip,
 * Departure Brief card, and Parked Car card.
 */
internal class FeedHeaderStatusSection(
    private val context: Context,
    private val thumbExecutor: Executor,
    private val postToUi: (Runnable) -> Unit,
    private val onToggleEditMode: () -> Unit = {},
    private val onOpenSettings: () -> Unit,
    private val onDepartureNavigate: (String) -> Unit,
    private val onDepartureOpenEvent: (Long) -> Unit,
    private val onDepartureDismiss: (String) -> Unit,
    private val onOpenParkedCarDetails: () -> Unit,
    private val onParkedCarQuickMeter: (Int) -> Unit,
    private val onParkedCarClear: () -> Unit,
    private val parkedPhotoLoader: () -> ((String) -> Bitmap?)?
) {
    val headerRow = LinearLayout(context)
    val statusStrip = WrapChipLayout(context)
    val departureCard = LinearLayout(context)
    val parkedCarCard = LinearLayout(context)

    private val headerTitle = TextView(context)
    private val headerDate = TextView(context)
    internal val headerEditBtn = ImageView(context)
    private val headerSettingsBtn = ImageView(context)

    private val departureIcon = ImageView(context)
    private val departureTitle = TextView(context)
    private val departureSubtitle = TextView(context)
    private val departureMetaStrip = WrapChipLayout(context)
    private val departureActionRow = LinearLayout(context)

    private val parkedCarIcon = ImageView(context)
    private val parkedCarTitle = TextView(context)
    private val parkedCarSubtitle = TextView(context)
    private val parkedCarThumb = ImageView(context)
    private val parkedCarChipRow = LinearLayout(context)

    private var palette = OrbitTheme.resolve(context)
    private var editMode = false
    private var batteryPct = -1
    private var isCharging = false
    private var btDevices: List<BluetoothDeviceBattery> = emptyList()
    private var currentDepartureBrief: DepartureBrief? = null
    private var currentParkedCar: ParkedCarSession? = null
    private var loadedParkedPhotoName: String? = null
    private var loadedParkedPhotoBitmap: Bitmap? = null

    init {
        buildHeader()
        buildDepartureCard()
        buildParkedCarCard()
        refreshGreetingAndDate()
    }

    fun setEditMode(editing: Boolean) {
        if (editMode == editing) return
        editMode = editing
        syncEditBtnVisual()
    }

    private fun syncEditBtnVisual() {
        val homeColor = OrbitTheme.homeLabelColor(palette)
        headerEditBtn.setImageDrawable(
            ContextCompat.getDrawable(context, if (editMode) R.drawable.ic_check else R.drawable.ic_reorder)
        )
        headerEditBtn.contentDescription = context.getString(
            if (editMode) R.string.ws_done_editing_feed else R.string.ws_edit_feed_sections
        )
        val bgColor = if (editMode) {
            palette.primaryContainer
        } else {
            (0x55 shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        }
        headerEditBtn.background = OrbitUi.rippleCard(bgColor, context.dp(24).toFloat(), palette)
        headerEditBtn.setColorFilter(if (editMode) palette.onPrimaryContainer else homeColor)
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
        syncEditBtnVisual()
        val gearBg = (0x55 shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        headerSettingsBtn.background = OrbitUi.rippleCard(gearBg, context.dp(24).toFloat(), palette)
        headerSettingsBtn.setColorFilter(homeColor)
        parkedCarIcon.setColorFilter(palette.primary)

        val cardBg = (0xDA shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val stroke = (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF)
        listOf(departureCard, parkedCarCard).forEach { card ->
            card.background = GradientDrawable().apply {
                cornerRadius = context.dp(24).toFloat()
                setColor(cardBg)
                setStroke(context.dp(1), stroke)
            }
        }
        renderDeviceStrip()
        renderDepartureCard()
        renderParkedCarCard()
    }

    fun refreshGreetingAndDate() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        headerTitle.text = when (hour) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
        headerDate.text = SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date())
    }

    fun setBatteryState(pct: Int, charging: Boolean) {
        batteryPct = pct
        isCharging = charging
        renderDeviceStrip()
    }

    fun updateBluetooth(devices: List<BluetoothDeviceBattery>) {
        btDevices = devices
        renderDeviceStrip()
    }

    fun updateDepartureBrief(brief: DepartureBrief?) {
        currentDepartureBrief = brief
        renderDepartureCard()
    }

    fun updateParkedCar(session: ParkedCarSession?) {
        currentParkedCar = session
        renderParkedCarCard()
    }

    fun renderAllStatus() {
        renderDeviceStrip()
        renderDepartureCard()
        renderParkedCarCard()
    }

    private fun buildHeader() {
        headerRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        headerTitle.apply {
            textSize = 25f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        headerDate.textSize = 13.5f
        col.addView(headerTitle)
        col.addView(headerDate)
        headerEditBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_reorder))
            contentDescription = context.getString(R.string.ws_edit_feed_sections)
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                onToggleEditMode()
            }
        }
        headerSettingsBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_settings))
            contentDescription = context.getString(R.string.cd_open_settings)
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            setOnClickListener { onOpenSettings() }
        }
        headerRow.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(headerEditBtn, LinearLayout.LayoutParams(context.dp(48), context.dp(48)).apply {
            marginEnd = context.dp(8)
        })
        headerRow.addView(headerSettingsBtn, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
    }

    private fun buildDepartureCard() {
        departureCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
            visibility = View.GONE
        }
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        departureTitle.apply {
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        departureSubtitle.apply {
            textSize = 12f
            setPadding(0, context.dp(2), 0, 0)
        }
        textCol.addView(departureTitle)
        textCol.addView(departureSubtitle)
        topRow.addView(departureIcon, LinearLayout.LayoutParams(context.dp(22), context.dp(22)).apply { marginEnd = context.dp(10) })
        topRow.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        departureCard.addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        departureMetaStrip.setPadding(0, context.dp(10), 0, 0)
        departureCard.addView(departureMetaStrip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        departureActionRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(10), 0, 0)
        }
        departureCard.addView(departureActionRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun buildParkedCarCard() {
        parkedCarCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
            visibility = View.GONE
        }
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        parkedCarIcon.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_ride))
        val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        parkedCarTitle.apply {
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        parkedCarSubtitle.apply {
            textSize = 12f
            setPadding(0, context.dp(2), 0, 0)
        }
        textCol.addView(parkedCarTitle)
        textCol.addView(parkedCarSubtitle)
        parkedCarThumb.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, context.dp(12).toFloat())
                }
            }
            clipToOutline = true
            setOnClickListener { onOpenParkedCarDetails() }
        }
        topRow.addView(parkedCarIcon, LinearLayout.LayoutParams(context.dp(22), context.dp(22)).apply { marginEnd = context.dp(10) })
        topRow.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(parkedCarThumb, LinearLayout.LayoutParams(context.dp(56), context.dp(56)).apply { marginStart = context.dp(10) })
        parkedCarCard.addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        parkedCarChipRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(10), 0, 0)
        }
        parkedCarCard.addView(parkedCarChipRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun renderDeviceStrip() {
        statusStrip.removeAllViews()
        if (batteryPct >= 0) {
            val label = if (isCharging) "Phone $batteryPct% • Charging" else "Phone $batteryPct%"
            statusStrip.addView(buildStatusPill(R.drawable.ic_battery, label))
        }
        btDevices.forEach { dev ->
            val iconRes = OrbitUi.audioKindIconRes(
                if (dev.name.lowercase().contains("watch")) AudioRouteKind.WATCH else AudioRouteKind.BLUETOOTH_AUDIO,
                dev.name
            )
            statusStrip.addView(buildStatusPill(iconRes, "${dev.name} ${dev.batteryPercent}%"))
        }
        statusStrip.visibility = if (statusStrip.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun renderDepartureCard() {
        val brief = currentDepartureBrief
        if (brief == null) {
            departureCard.visibility = View.GONE
            return
        }
        departureCard.visibility = View.VISIBLE
        departureIcon.setImageDrawable(
            ContextCompat.getDrawable(context, if (brief.hasWeatherAlert) R.drawable.ic_weather else R.drawable.ic_ride)
        )
        departureIcon.setColorFilter(if (brief.hasWeatherAlert) palette.error else palette.primary)
        departureTitle.text = brief.headline
        departureTitle.setTextColor(palette.onSurface)
        departureSubtitle.text = listOfNotNull(
            brief.nextEventTitle,
            brief.nextEventRelativeLabel,
            brief.nextEventLocation
        ).joinToString(" • ").ifBlank {
            if (brief.reason == DepartureTriggerReason.MORNING_UNPLUG) "Morning readiness snapshot" else "Ready to head out"
        }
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
            buildStatusPill(R.drawable.ic_weather, label).also { pill ->
                if (brief.hasWeatherAlert) pill.setTextColor(palette.error)
                departureMetaStrip.addView(pill)
            }
        }
        departureMetaStrip.visibility = if (departureMetaStrip.childCount > 0) View.VISIBLE else View.GONE

        departureActionRow.removeAllViews()
        val navLoc = brief.nextEventLocation
        val eventId = brief.nextEventId
        if (!navLoc.isNullOrBlank()) {
            addActionChip(departureActionRow, "Navigate", true, false) { onDepartureNavigate(navLoc) }
        } else if (eventId != null) {
            addActionChip(departureActionRow, "Open Event", true, false) { onDepartureOpenEvent(eventId) }
        }
        addActionChip(departureActionRow, "Dismiss", false, true) { onDepartureDismiss(brief.triggerId) }
    }

    private fun renderParkedCarCard() {
        val session = currentParkedCar
        if (session == null) {
            parkedCarCard.visibility = View.GONE
            parkedCarThumb.setImageDrawable(null)
            loadedParkedPhotoBitmap?.takeIf { !it.isRecycled }?.recycle()
            loadedParkedPhotoBitmap = null
            loadedParkedPhotoName = null
            return
        }
        parkedCarCard.visibility = View.VISIBLE
        val nowMs = System.currentTimeMillis()
        val elapsed = ParkedCarPolicy.formatParkedElapsed(session.parkedAtMs, nowMs)
        val meterLabel = ParkedCarPolicy.formatMeterRemaining(session.meterEndsAtMs, nowMs)
        parkedCarTitle.text = if (session.note.isNotBlank()) "Parked • ${session.note}" else "Parked • $elapsed"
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
            parkedCarThumb.visibility = View.GONE
            loadedParkedPhotoBitmap?.takeIf { !it.isRecycled }?.recycle()
            loadedParkedPhotoBitmap = null
            loadedParkedPhotoName = null
        } else if (photoName == loadedParkedPhotoName && loadedParkedPhotoBitmap?.isRecycled == false) {
            parkedCarThumb.setImageBitmap(loadedParkedPhotoBitmap)
            parkedCarThumb.visibility = View.VISIBLE
        } else {
            val loader = parkedPhotoLoader()
            if (loader != null) {
                loadedParkedPhotoName = photoName
                thumbExecutor.execute {
                    val bmp = loader(photoName)
                    postToUi(Runnable {
                        if (currentParkedCar?.photoFileName == photoName && bmp != null) {
                            val prev = loadedParkedPhotoBitmap
                            loadedParkedPhotoBitmap = bmp
                            parkedCarThumb.setImageBitmap(bmp)
                            parkedCarThumb.visibility = View.VISIBLE
                            if (prev != null && prev != bmp && !prev.isRecycled) prev.recycle()
                        } else if (bmp != null && !bmp.isRecycled) {
                            bmp.recycle()
                        }
                    })
                }
            }
        }

        parkedCarChipRow.removeAllViews()
        addActionChip(parkedCarChipRow, "30m", false, false) { onParkedCarQuickMeter(30) }
        addActionChip(parkedCarChipRow, "1h", false, false) { onParkedCarQuickMeter(60) }
        addActionChip(parkedCarChipRow, "Photo/Note", true, false) { onOpenParkedCarDetails() }
        addActionChip(parkedCarChipRow, "I'm back", false, true) { onParkedCarClear() }
    }

    private fun addActionChip(row: LinearLayout, label: String, accent: Boolean, last: Boolean, onClick: () -> Unit) {
        val chip = TextView(context).apply {
            text = label
            textSize = 11.5f
            gravity = Gravity.CENTER
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(8), context.dp(7), context.dp(8), context.dp(7))
            background = OrbitUi.rippleCard(
                fillColor = if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
                radiusPx = context.dp(14).toFloat(),
                palette = palette
            )
            setTextColor(if (accent) palette.onPrimaryContainer else palette.onSurface)
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
        }
        row.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (!last) marginEnd = context.dp(6)
        })
    }

    private fun buildStatusPill(iconRes: Int, label: String): TextView = TextView(context).apply {
        text = label
        textSize = 12f
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
        compoundDrawablePadding = context.dp(5)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(context.dp(10), context.dp(6), context.dp(10), context.dp(6))
        val bg = (0xCC shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        background = GradientDrawable().apply {
            cornerRadius = context.dp(14).toFloat()
            setColor(bg)
            setStroke(context.dp(1), (0x28 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        setTextColor(palette.onSurface)
        val d = ContextCompat.getDrawable(context, iconRes)?.mutate()
        d?.setBounds(0, 0, context.dp(14), context.dp(14))
        d?.setTint(palette.primary)
        setCompoundDrawablesRelative(d, null, null, null)
    }

    internal class WrapChipLayout(context: Context) : ViewGroup(context) {
        private val spacingPx = (8 * context.resources.displayMetrics.density).roundToInt()
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxW = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
            val availW = (maxW - paddingLeft - paddingRight).coerceAtLeast(1)
            var x = 0; var y = 0; var rowH = 0
            val cwSpec = MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST)
            val chSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                child.measure(cwSpec, chSpec)
                if (x > 0 && x + child.measuredWidth > availW) {
                    x = 0; y += rowH + spacingPx; rowH = 0
                }
                x += child.measuredWidth + spacingPx
                rowH = maxOf(rowH, child.measuredHeight)
            }
            setMeasuredDimension(maxW, resolveSize(paddingTop + y + rowH + paddingBottom, heightMeasureSpec))
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val availW = (r - l - paddingLeft - paddingRight).coerceAtLeast(1)
            var x = paddingLeft; var y = paddingTop; var rowH = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                if (x > paddingLeft && x - paddingLeft + child.measuredWidth > availW) {
                    x = paddingLeft; y += rowH + spacingPx; rowH = 0
                }
                child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
                x += child.measuredWidth + spacingPx
                rowH = maxOf(rowH, child.measuredHeight)
            }
        }
    }
}
