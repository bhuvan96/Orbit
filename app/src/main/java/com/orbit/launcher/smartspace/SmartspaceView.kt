package com.orbit.launcher.smartspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.provider.CalendarContract
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.LiveProgressInfo
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PendingIntentHelper
import com.orbit.launcher.core.SpringPhysics
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pixel "At a Glance+" header pill.
 * Shows date line + interactive contextual card strip (tap card to act, tap chip to cycle).
 */
class SmartspaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val dateLine = TextView(context)
    private val pillContainer = LinearLayout(context)
    private val iconView = ImageView(context)
    private val textColumn = LinearLayout(context)
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)
    private val liveProgressBar = LiveProgressBarView(context)
    private val outputChip = TextView(context)
    private val actionChip = TextView(context)
    private val nextCardChip = TextView(context)

    private var cards: List<SmartspaceCard> = emptyList()
    private var currentIndex = 0
    private var userSelectedCard = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    var onMediaToggle: (() -> Unit)? = null
    var onMediaNext: (() -> Unit)? = null
    var onOpenAudioOutput: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        setPadding(dp(4), dp(8), dp(4), dp(6))

        dateLine.apply {
            textSize = 18f
            letterSpacing = 0.005f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(OrbitTheme.homeLabelColor(palette))
            setShadowLayer(4f, 0f, 1.5f, OrbitTheme.homeLabelShadowColor(palette))
            text = SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date())
            setOnClickListener { openCalendarApp() }
        }
        addView(dateLine, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })

        pillContainer.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(14), dp(10), dp(12), dp(10))

            var downX = 0f
            var downY = 0f
            var swiped = false
            var disallowedParent = false
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                        swiped = false
                        disallowedParent = false
                        false
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.x - downX
                        val dy = event.y - downY
                        if (cards.size > 1 && !disallowedParent && abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.2f) {
                            disallowedParent = true
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        if (!swiped && cards.size > 1 && abs(dx) > dp(28) && abs(dx) > abs(dy) * 1.2f) {
                            swiped = true
                            cycleCard(if (dx < 0) +1 else -1)
                        }
                        swiped
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (disallowedParent) {
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                            disallowedParent = false
                        }
                        swiped
                    }

                    else -> false
                }
            }
        }

        iconView.apply {
            layoutParams = LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
        }
        pillContainer.addView(iconView)

        textColumn.orientation = VERTICAL
        titleView.apply {
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        subtitleView.apply {
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        textColumn.addView(titleView)
        textColumn.addView(subtitleView)
        liveProgressBar.visibility = GONE
        textColumn.addView(
            liveProgressBar,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(10)).apply {
                topMargin = dp(5)
            }
        )
        pillContainer.addView(textColumn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        outputChip.apply {
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(118)
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = dp(5)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = GONE
        }
        pillContainer.addView(outputChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6)
        })

        actionChip.apply {
            textSize = 12f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            visibility = GONE
        }
        pillContainer.addView(actionChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })

        nextCardChip.apply {
            textSize = 11f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = GONE
            setOnClickListener { cycleCard(+1) }
        }
        pillContainer.addView(nextCardChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6)
        })

        addView(pillContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        applyPalette(palette)
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        dateLine.setTextColor(OrbitTheme.homeLabelColor(palette))
        dateLine.setShadowLayer(4f, 0f, 1.5f, OrbitTheme.homeLabelShadowColor(palette))

        pillContainer.background = OrbitUi.frostedCard(
            palette = palette,
            radiusPx = dp(24).toFloat(),
            strokePx = dp(1),
            elevated = false
        )
        titleView.setTextColor(palette.onSurface)
        subtitleView.setTextColor(palette.onSurfaceVariant)
        iconView.setColorFilter(palette.primary)
        liveProgressBar.applyPalette(palette)

        outputChip.background = OrbitUi.rippleCard(
            fillColor = palette.surfaceContainerHighest,
            radiusPx = dp(16).toFloat(),
            palette = palette,
            strokeColor = (0x44 shl 24) or (palette.outlineVariant and 0x00FFFFFF),
            strokePx = dp(1)
        )
        outputChip.setTextColor(palette.onSurface)

        actionChip.background = OrbitUi.rippleCard(palette.primaryContainer, dp(18).toFloat(), palette)
        actionChip.setTextColor(palette.onPrimaryContainer)

        nextCardChip.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(16).toFloat(), palette)
        nextCardChip.setTextColor(palette.onSurfaceVariant)
        renderCurrent()
    }

    private fun cycleCard(delta: Int) {
        if (cards.size <= 1) return
        currentIndex = (currentIndex + delta + cards.size) % cards.size
        userSelectedCard = currentIndex != 0
        OrbitUi.haptic(this, HapticPreset.TICK)
        renderCurrent()
    }

    fun submitCards(newCards: List<SmartspaceCard>) {
        if (newCards == cards) return
        val prevCard = cards.getOrNull(currentIndex)
        cards = newCards
        currentIndex = SmartspaceSelection.resolveIndex(prevCard, newCards, userSelectedCard)
        if (currentIndex == 0) userSelectedCard = false
        renderCurrent()
    }

    fun resetToTopPriority() {
        currentIndex = 0
        userSelectedCard = false
        renderCurrent()
    }

    private fun renderCurrent() {
        dateLine.text = SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date())
        val card = cards.getOrNull(currentIndex)
        if (card == null) {
            pillContainer.visibility = GONE
            return
        }
        pillContainer.visibility = VISIBLE
        nextCardChip.visibility = if (cards.size > 1) VISIBLE else GONE
        nextCardChip.text = "${currentIndex + 1}/${cards.size}"

        outputChip.visibility = GONE
        outputChip.setOnClickListener(null)
        outputChip.setCompoundDrawablesRelative(null, null, null, null)
        actionChip.visibility = GONE
        actionChip.setOnClickListener(null)
        liveProgressBar.visibility = GONE
        pillContainer.setOnClickListener(null)

        when (card) {
            is SmartspaceCard.OtpCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_copy))
                titleView.text = "Code ${card.code}"
                subtitleView.text = "From ${card.sourceApp}"
                subtitleView.visibility = VISIBLE
                actionChip.visibility = VISIBLE
                actionChip.text = "Copy"
                val copyAction = {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("OTP", card.code))
                    OrbitNotificationListener.dismissOtp()
                    Toast.makeText(context, "Copied ${card.code}", Toast.LENGTH_SHORT).show()
                }
                actionChip.setOnClickListener { copyAction() }
                pillContainer.setOnClickListener { copyAction() }
            }

            is SmartspaceCard.MeetingNowCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_video_call))
                titleView.text = card.title
                subtitleView.text = formatTimeRange(card.startMs, card.endMs)
                subtitleView.visibility = VISIBLE
                if (card.meetingLink != null) {
                    actionChip.visibility = VISIBLE
                    actionChip.text = "Join ${card.meetingLink.provider}"
                    actionChip.setOnClickListener { openUrl(card.meetingLink.url) }
                }
                pillContainer.setOnClickListener { openCalendarEvent(card.eventId) }
            }

            is SmartspaceCard.LiveActivityCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_sparkle))
                titleView.text = card.title
                subtitleView.text = if (card.text.isNotBlank()) "${card.appLabel} • ${card.text}" else card.appLabel
                subtitleView.visibility = VISIBLE
                actionChip.visibility = VISIBLE
                actionChip.maxLines = 1
                actionChip.ellipsize = TextUtils.TruncateAt.END
                actionChip.maxWidth = dp(104)
                actionChip.text = card.chipText.ifBlank { "LIVE" }
                val prog = card.progress
                if (prog != null && prog.isVisible) {
                    liveProgressBar.setProgressInfo(prog)
                    liveProgressBar.visibility = VISIBLE
                } else {
                    liveProgressBar.visibility = GONE
                }
                val openLive = {
                    PendingIntentHelper.sendOrLaunchPackage(context, card.contentIntent, card.packageName)
                    Unit
                }
                actionChip.setOnClickListener { openLive() }
                pillContainer.setOnClickListener { openLive() }
            }

            is SmartspaceCard.MediaCard -> {
                iconView.setImageDrawable(
                    ContextCompat.getDrawable(
                        context,
                        if (card.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                    )
                )
                titleView.text = card.title
                subtitleView.text = card.artist.ifBlank { "Now Playing" }
                subtitleView.visibility = VISIBLE
                outputChip.visibility = VISIBLE
                outputChip.text = card.outputDeviceName
                val chipIcon = ContextCompat.getDrawable(
                    context,
                    OrbitUi.audioKindIconRes(card.outputKind, card.outputDeviceName)
                )?.mutate()
                chipIcon?.setBounds(0, 0, dp(14), dp(14))
                chipIcon?.setTint(palette.primary)
                outputChip.setCompoundDrawablesRelative(chipIcon, null, null, null)
                outputChip.setOnClickListener {
                    onOpenAudioOutput?.invoke() ?: AudioOutputController.openSystemOutputSwitcher(context)
                }
                actionChip.visibility = VISIBLE
                actionChip.text = if (card.isPlaying) "Pause" else "Play"
                actionChip.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TAP)
                    it.scaleX = 0.92f
                    it.scaleY = 0.92f
                    SpringPhysics.releaseBounce(it)
                    onMediaToggle?.invoke()
                }
                pillContainer.setOnClickListener { onMediaNext?.invoke() }
            }

            is SmartspaceCard.LiveNotificationCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_sparkle))
                titleView.text = card.title
                subtitleView.text = if (card.text.isNotBlank()) "${card.appLabel} • ${card.text}" else card.appLabel
                subtitleView.visibility = VISIBLE
                pillContainer.setOnClickListener {
                    val launched = PendingIntentHelper.sendOrLaunchPackage(context, card.contentIntent, card.packageName)
                    if (launched) {
                        if (card.packageName.isNotBlank()) {
                            OrbitNotificationListener.dismissPackageNotifications(
                                packageName = card.packageName,
                                fallbackKey = card.key.takeIf { card.autoCancel && it.isNotBlank() }
                            )
                        } else if (card.autoCancel && card.key.isNotBlank()) {
                            OrbitNotificationListener.dismissNotification(card.key)
                        }
                    }
                }
            }

            is SmartspaceCard.UpcomingEventCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_calendar))
                titleView.text = card.title
                val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(card.startMs))
                subtitleView.text = listOfNotNull("At $time", card.location?.takeIf { it.isNotBlank() }).joinToString(" • ")
                subtitleView.visibility = VISIBLE
                if (card.meetingLink != null) {
                    actionChip.visibility = VISIBLE
                    actionChip.text = card.meetingLink.provider
                    actionChip.setOnClickListener { openUrl(card.meetingLink.url) }
                }
                pillContainer.setOnClickListener { openCalendarEvent(card.eventId) }
            }

            is SmartspaceCard.BtBatteryCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_bluetooth))
                titleView.text = card.deviceName
                subtitleView.text = "Connected • ${card.batteryPercent}% battery • Tap to switch audio"
                subtitleView.visibility = VISIBLE
                actionChip.visibility = VISIBLE
                actionChip.text = "${card.batteryPercent}%"
                val openOutput = {
                    onOpenAudioOutput?.invoke() ?: AudioOutputController.openSystemOutputSwitcher(context)
                    Unit
                }
                actionChip.setOnClickListener { openOutput() }
                pillContainer.setOnClickListener { openOutput() }
            }

            is SmartspaceCard.AmbientDateCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_sparkle))
                if (!card.ambientSong.isNullOrBlank()) {
                    titleView.text = card.ambientSong
                    subtitleView.text = "Now Playing nearby"
                    subtitleView.visibility = VISIBLE
                } else {
                    titleView.text = "Orbit Ready"
                    subtitleView.text = "Swipe down to search • Swipe right for Feed"
                    subtitleView.visibility = VISIBLE
                }
                pillContainer.setOnClickListener {
                    if (cards.size > 1) cycleCard(+1) else openCalendarApp()
                }
            }
        }
    }

    private fun openUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun openCalendarEvent(eventId: Long) {
        runCatching {
            val uri = CalendarContract.Events.CONTENT_URI.buildUpon().appendPath(eventId.toString()).build()
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { openCalendarApp() }
    }

    private fun openCalendarApp() {
        runCatching {
            val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build()
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun formatTimeRange(startMs: Long, endMs: Long): String {
        val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        return "${fmt.format(Date(startMs))} – ${fmt.format(Date(endMs))}"
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    /**
     * Pure-View Android 16–18 Live Updates segmented progress track with milestone checkpoints.
     * Draws smoothly with zero idle battery overhead (no background animation loop).
     */
    private class LiveProgressBarView(context: Context) : View(context) {
        private var info: LiveProgressInfo? = null
        private var palette: OrbitPalette = OrbitTheme.resolve(context)

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()

        fun applyPalette(palette: OrbitPalette) {
            this.palette = palette
            invalidate()
        }

        fun setProgressInfo(progressInfo: LiveProgressInfo) {
            if (info == progressInfo) return
            info = progressInfo
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val data = info ?: return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val density = resources.displayMetrics.density
            val trackH = max(3.5f * density, h * 0.48f)
            val cy = h * 0.5f
            val top = cy - trackH * 0.5f
            val bottom = cy + trackH * 0.5f
            val radius = trackH * 0.5f

            val baseTrackColor = (0x55 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
            trackPaint.color = baseTrackColor
            haloPaint.color = palette.surfaceContainerHigh

            if (data.indeterminate) {
                rect.set(0f, top, w, bottom)
                canvas.drawRoundRect(rect, radius, radius, trackPaint)
                fillPaint.color = palette.primary
                // Crisp Material 3 Expressive 3-dash active indicator
                val dashGap = 4f * density
                val dashW = (w - dashGap * 2f) * 0.24f
                var cursor = w * 0.10f
                repeat(3) { idx ->
                    val end = min(w, cursor + dashW * if (idx == 1) 1.25f else 0.85f)
                    rect.set(cursor, top, end, bottom)
                    canvas.drawRoundRect(rect, radius, radius, fillPaint)
                    cursor = end + dashGap
                }
                return
            }

            val fraction = data.fraction.coerceIn(0f, 1f)
            val filledX = w * fraction

            if (data.segments.isNotEmpty()) {
                val totalLen = data.segments.sumOf { it.length }.coerceAtLeast(1)
                val gap = if (data.segments.size > 1) 2f * density else 0f
                val usableW = max(1f, w - gap * (data.segments.size - 1))
                var cursor = 0f

                for ((idx, seg) in data.segments.withIndex()) {
                    val segW = usableW * (seg.length.toFloat() / totalLen.toFloat())
                    val segLeft = cursor
                    val segRight = if (idx == data.segments.lastIndex) w else min(w, cursor + segW)
                    val segColor = seg.color ?: palette.primary

                    // Draw remaining muted track for this segment
                    val mutedColor = (0x3D shl 24) or (segColor and 0x00FFFFFF)
                    trackPaint.color = mutedColor
                    rect.set(segLeft, top, segRight, bottom)
                    canvas.drawRoundRect(rect, radius, radius, trackPaint)

                    // Draw active completed portion inside this segment
                    val activeRight = min(segRight, filledX)
                    if (activeRight > segLeft + 0.5f) {
                        fillPaint.color = segColor
                        rect.set(segLeft, top, activeRight, bottom)
                        canvas.drawRoundRect(rect, radius, radius, fillPaint)
                    }
                    cursor = segRight + gap
                }
            } else {
                rect.set(0f, top, w, bottom)
                canvas.drawRoundRect(rect, radius, radius, trackPaint)
                if (filledX > 0.5f) {
                    fillPaint.color = palette.primary
                    rect.set(0f, top, max(trackH, filledX), bottom)
                    canvas.drawRoundRect(rect, radius, radius, fillPaint)
                }
            }

            // Milestone checkpoint dots
            if (data.milestonePositions.isNotEmpty()) {
                val dotR = min(h * 0.40f, 3.6f * density)
                val haloR = dotR + 1.2f * density
                for (pos in data.milestonePositions) {
                    val mx = (pos * w).coerceIn(haloR, w - haloR)
                    val reached = pos <= fraction + 0.005f
                    canvas.drawCircle(mx, cy, haloR, haloPaint)
                    dotPaint.color = if (reached) palette.primary else palette.outlineVariant
                    canvas.drawCircle(mx, cy, dotR, dotPaint)
                }
            }
        }
    }
}
