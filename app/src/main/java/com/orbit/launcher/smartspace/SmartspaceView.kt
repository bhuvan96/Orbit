package com.orbit.launcher.smartspace

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.core.FocusTimerMode
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.LiveProgressInfo
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PendingIntentHelper
import com.orbit.launcher.core.PlaceCardActionType
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.edge.ClipboardIntentAction
import com.orbit.launcher.keepactive.KeepActiveStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Kotlin formatter for the compact weather line above the date header.
 * Shows temperature, condition, and optional rain chance only (omits city, "Nearby", and AQI).
 */
object WeatherHeaderFormatter {
    fun format(
        temperatureLabel: String,
        conditionLabel: String,
        detailLabel: String
    ): String {
        val parts = ArrayList<String>(3)
        if (temperatureLabel.isNotBlank()) parts += temperatureLabel.trim()
        if (conditionLabel.isNotBlank()) parts += conditionLabel.trim()
        if (detailLabel.isNotBlank()) {
            detailLabel.split("•", "·").forEach { raw ->
                val token = raw.trim()
                if (token.startsWith("Rain", ignoreCase = true)) {
                    parts += token
                }
            }
        }
        return parts.joinToString(" • ")
    }
}

/**
 * Pixel "At a Glance+" Smartspace 2.0 header & contextual card strip:
 * - Clean date header
 * - Clean collapse when zero contextual cards exist (no static "Orbit Ready" clutter)
 * - Interactive swipeable cards with subtle dot indicators, one-tap Smartspace notification clear,
 *   and live Mindful / Keep-Active / Meeting / Alarm / Battery / Media / Live Activity support.
 */
class SmartspaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val weatherHeaderRow = LinearLayout(context)
    private val weatherHeaderIcon = ImageView(context)
    private val weatherHeaderText = TextView(context)
    private val dateLine = TextView(context)
    private val pillContainer = SwipeablePillLayout(context)
    private val iconView = ImageView(context)
    private val textColumn = LinearLayout(context)
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)
    private val liveProgressBar = LiveProgressBarView(context)
    private val outputChipWrap = FrameLayout(context)
    private val outputChip = TextView(context)
    private val actionChipWrap = FrameLayout(context)
    private val actionChip = TextView(context)
    private val dismissChipWrap = FrameLayout(context)
    private val dismissChip = TextView(context)
    private val dotsRow = LinearLayout(context)

    private var weatherHeader: SmartspaceCard.WeatherCard? = null
    private var cards: List<SmartspaceCard> = emptyList()
    private var currentIndex = 0
    private var userSelectedCard = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var palette: OrbitPalette = OrbitTheme.resolve(context)

    var onMediaToggle: (() -> Unit)? = null
    var onMediaNext: (() -> Unit)? = null
    var onOpenAudioOutput: (() -> Unit)? = null
    var onCancelMindfulTimer: ((String) -> Unit)? = null
    var onStopKeepActive: (() -> Unit)? = null
    var onResumeKeepActive: (() -> Unit)? = null
    var onExtendKeepActive: (() -> Unit)? = null
    var onExpandAppNotifications: ((packageName: String, anchorRectInWindow: Rect) -> Unit)? = null
    var onTogglePinnedNoteDone: ((String) -> Unit)? = null
    var onUnpinNote: ((String) -> Unit)? = null
    var onOpenWeather: (() -> Unit)? = null
    var onRefreshWeather: (() -> Unit)? = null
    var onToggleFocusTimerPause: (() -> Unit)? = null
    var onExtendFocusTimer: (() -> Unit)? = null
    var onStopFocusTimer: (() -> Unit)? = null
    var onNextFocusTimerPhase: (() -> Unit)? = null
    var onParkedCarClick: (() -> Unit)? = null
    var onParkedCarClear: (() -> Unit)? = null
    var onClipboardAction: ((SmartspaceCard.ClipboardActionCard) -> Unit)? = null
    var onClipboardDismiss: ((String) -> Unit)? = null
    var onDepartureNavigate: ((String) -> Unit)? = null
    var onDepartureDismiss: ((String) -> Unit)? = null
    var onPlacePassClick: ((SmartspaceCard.PlacePassCard) -> Unit)? = null
    var onPlacePassDismiss: ((String) -> Unit)? = null
    var onPickupCodeClick: ((SmartspaceCard.PickupCodeCard) -> Unit)? = null
    var onPickupCodeDismiss: ((String) -> Unit)? = null
    var onScreenshotRadarClick: ((SmartspaceCard.ScreenshotRadarCard) -> Unit)? = null
    var onScreenshotRadarDismiss: ((Long) -> Unit)? = null
    var onGhostActionClick: ((SmartspaceCard.GhostActionCard) -> Unit)? = null
    var onGhostActionDismiss: ((String) -> Unit)? = null

    private var hostActive = true
    private var timerTickScheduled = false
    private var lastCompletedTimerEndMs = 0L
    private val focusTimerTickRunnable = object : Runnable {
        override fun run() {
            timerTickScheduled = false
            val card = cards.getOrNull(currentIndex) as? SmartspaceCard.FocusTimerCard ?: return
            if (!hostActive || !isAttachedToWindow || windowVisibility != VISIBLE) return
            val nowMs = System.currentTimeMillis()
            if (!card.isPaused && nowMs >= card.endsAtMs) {
                renderFocusTimerCard(card)
            } else {
                updateFocusTimerVisuals(card)
                if (!card.isPaused) {
                    scheduleFocusTimerTick(card)
                }
            }
        }
    }

    fun setHostActive(active: Boolean) {
        if (hostActive == active) return
        hostActive = active
        if (active) {
            syncFocusTimerTickOnVisible()
        } else {
            cancelFocusTimerTick()
        }
    }

    private fun syncFocusTimerTickOnVisible() {
        val card = cards.getOrNull(currentIndex) as? SmartspaceCard.FocusTimerCard ?: return
        if (!hostActive || !isAttachedToWindow || windowVisibility != VISIBLE) return
        val nowMs = System.currentTimeMillis()
        if (!card.isPaused && nowMs >= card.endsAtMs) {
            renderFocusTimerCard(card)
        } else {
            updateFocusTimerVisuals(card)
            if (!card.isPaused) {
                scheduleFocusTimerTick(card)
            }
        }
    }

    private fun scheduleFocusTimerTick(card: SmartspaceCard.FocusTimerCard) {
        if (timerTickScheduled || !hostActive || !isAttachedToWindow || windowVisibility != VISIBLE) return
        val remMs = (card.endsAtMs - System.currentTimeMillis()).coerceAtLeast(0L)
        val delayMs = (remMs % 1000L).let { if (it == 0L) 1000L else it }.coerceIn(50L, 1000L)
        timerTickScheduled = true
        postDelayed(focusTimerTickRunnable, delayMs)
    }

    private fun cancelFocusTimerTick() {
        if (!timerTickScheduled) return
        timerTickScheduled = false
        removeCallbacks(focusTimerTickRunnable)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncFocusTimerTickOnVisible()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            syncFocusTimerTickOnVisible()
        } else {
            cancelFocusTimerTick()
        }
    }

    override fun onDetachedFromWindow() {
        cancelFocusTimerTick()
        super.onDetachedFromWindow()
    }

    init {
        orientation = VERTICAL
        setPadding(dp(4), dp(6), dp(4), dp(6))

        weatherHeaderRow.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            isClickable = true
            isFocusable = true
            setPadding(0, dp(2), dp(8), dp(2))
            setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TAP)
                onOpenWeather?.invoke() ?: onRefreshWeather?.invoke()
            }
            setOnLongClickListener {
                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                onRefreshWeather?.invoke()
                true
            }
        }
        weatherHeaderIcon.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_weather))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setColorFilter(OrbitTheme.homeLabelColor(palette))
        }
        weatherHeaderText.apply {
            textSize = 14.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            letterSpacing = 0.005f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(OrbitTheme.homeLabelColor(palette))
            setShadowLayer(4f, 0f, 1.5f, OrbitTheme.homeLabelShadowColor(palette))
        }
        weatherHeaderRow.addView(
            weatherHeaderIcon,
            LayoutParams(dp(17), dp(17)).apply { marginEnd = dp(6) }
        )
        weatherHeaderRow.addView(
            weatherHeaderText,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
        addView(weatherHeaderRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(2)
        })

        dateLine.apply {
            textSize = 18.5f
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
            minimumHeight = dp(60)
            setPadding(dp(14), dp(6), dp(12), dp(6))
        }

        iconView.apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
        }
        pillContainer.addView(iconView)

        textColumn.apply {
            orientation = VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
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
            maxWidth = dp(112)
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = dp(5)
            isDuplicateParentStateEnabled = true
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        outputChipWrap.apply {
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            visibility = GONE
            addView(
                outputChip,
                FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
        }
        pillContainer.addView(outputChipWrap, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
            marginStart = dp(4)
        })

        actionChip.apply {
            textSize = 12f
            isDuplicateParentStateEnabled = true
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        actionChipWrap.apply {
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            visibility = GONE
            addView(
                actionChip,
                FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
        }
        pillContainer.addView(actionChipWrap, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
            marginStart = dp(4)
        })

        dismissChip.apply {
            text = "×"
            textSize = 14.5f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        dismissChipWrap.apply {
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.cd_dismiss_smartspace_card)
            visibility = GONE
            addView(
                dismissChip,
                FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
            )
        }
        pillContainer.addView(dismissChipWrap, LayoutParams(dp(48), dp(48)).apply {
            marginStart = dp(2)
            marginEnd = -dp(6)
        })

        addView(pillContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        dotsRow.apply {
            orientation = HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minimumWidth = dp(48)
            minimumHeight = dp(32)
            contentDescription = "Cycle Smartspace cards"
            setPadding(dp(6), dp(6), dp(6), dp(4))
            visibility = GONE
            setOnClickListener { cycleCard(+1) }
        }
        addView(dotsRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        applyPalette(palette)
    }

    private val weatherHitRect = Rect()
    private val lastWeatherHitRect = Rect()

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        updateWeatherTouchDelegate()
    }

    private fun updateWeatherTouchDelegate() {
        if (weatherHeaderRow.visibility != VISIBLE || weatherHeaderRow.width <= 0 || weatherHeaderRow.height <= 0) {
            if (touchDelegate != null) {
                touchDelegate = null
                lastWeatherHitRect.setEmpty()
            }
            return
        }
        val minHitPx = dp(48)
        weatherHeaderRow.getHitRect(weatherHitRect)
        if (weatherHitRect.height() < minHitPx) {
            val extra = minHitPx - weatherHitRect.height()
            // Expand upward into Smartspace top padding so we reach 48dp without stealing taps from dateLine below
            weatherHitRect.top = (weatherHitRect.top - extra).coerceAtLeast(0)
            val maxBottom = if (dateLine.visibility == VISIBLE) dateLine.top else weatherHitRect.bottom + extra
            val remaining = (minHitPx - weatherHitRect.height()).coerceAtLeast(0)
            weatherHitRect.bottom = (weatherHitRect.bottom + remaining).coerceAtMost(maxBottom)
        }
        if (weatherHitRect == lastWeatherHitRect && touchDelegate != null) return
        lastWeatherHitRect.set(weatherHitRect)
        touchDelegate = TouchDelegate(Rect(weatherHitRect), weatherHeaderRow)
    }

    fun refreshDateHeader() {
        val formatted = SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date())
        if (dateLine.text?.toString() != formatted) {
            dateLine.text = formatted
        }
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val labelColor = OrbitTheme.homeLabelColor(palette)
        val shadowColor = OrbitTheme.homeLabelShadowColor(palette)
        weatherHeaderIcon.setColorFilter(labelColor)
        weatherHeaderText.setTextColor(labelColor)
        weatherHeaderText.setShadowLayer(4f, 0f, 1.5f, shadowColor)
        dateLine.setTextColor(labelColor)
        dateLine.setShadowLayer(4f, 0f, 1.5f, shadowColor)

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

        dismissChip.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(16).toFloat(), palette)
        dismissChip.setTextColor(palette.onSurfaceVariant)
        renderCurrent()
    }

    fun canSwipeCards(): Boolean =
        visibility == VISIBLE && pillContainer.visibility == VISIBLE && cards.size > 1

    fun isPointInSwipeArea(xInSmartspace: Float, yInSmartspace: Float): Boolean {
        if (!canSwipeCards()) return false
        val top = pillContainer.top.toFloat() - dp(6)
        val bottom = (if (dotsRow.visibility == VISIBLE) dotsRow.bottom else pillContainer.bottom).toFloat() + dp(8)
        val left = pillContainer.left.toFloat() - dp(6)
        val right = pillContainer.right.toFloat() + dp(6)
        return xInSmartspace in left..right && yInSmartspace in top..bottom
    }

    private fun cycleCard(delta: Int, fromDrag: Boolean = false) {
        if (cards.size <= 1) return
        currentIndex = (currentIndex + delta + cards.size) % cards.size
        userSelectedCard = currentIndex != 0
        OrbitUi.haptic(this, HapticPreset.TICK)
        renderCurrent()
        SpringPhysics.cancel(pillContainer, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(pillContainer, DynamicAnimation.ALPHA)
        pillContainer.animate().cancel()
        pillContainer.translationX = delta * dp(if (fromDrag) 32 else 22).toFloat()
        pillContainer.alpha = 0.65f
        SpringPhysics.animate(
            pillContainer,
            DynamicAnimation.TRANSLATION_X,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        SpringPhysics.animate(
            pillContainer,
            DynamicAnimation.ALPHA,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
    }

    fun submitCards(newCards: List<SmartspaceCard>) {
        val nextWeather = newCards.filterIsInstance<SmartspaceCard.WeatherCard>().firstOrNull()
        val filteredCards = newCards.filterNot { it is SmartspaceCard.WeatherCard }
        if (nextWeather == weatherHeader && filteredCards == cards) return

        weatherHeader = nextWeather
        renderWeatherHeader()

        if (filteredCards == cards) return
        val prevCards = cards
        val prevIndex = currentIndex
        val prevCard = prevCards.getOrNull(prevIndex)
        val prevIds = prevCards.mapTo(HashSet(prevCards.size)) { it.id }
        val prevMediaPlaying = prevCards.any { it is SmartspaceCard.MediaCard && it.isPlaying }
        cards = filteredCards
        currentIndex = SmartspaceSelection.resolveIndex(
            previousCard = prevCard,
            newCards = filteredCards,
            userManuallySelected = userSelectedCard,
            previousCardIds = prevIds,
            previousMediaPlaying = prevMediaPlaying,
            previousIndex = prevIndex
        )
        if (currentIndex == 0) userSelectedCard = false
        renderCurrent()
    }

    private fun renderWeatherHeader() {
        val weather = weatherHeader
        if (weather == null) {
            weatherHeaderRow.visibility = GONE
            if (touchDelegate != null) touchDelegate = null
            return
        }
        val line = WeatherHeaderFormatter.format(
            temperatureLabel = weather.temperatureLabel,
            conditionLabel = weather.conditionLabel,
            detailLabel = weather.detailLabel
        )
        weatherHeaderText.text = line
        weatherHeaderRow.contentDescription =
            "$line. Tap to open Weather, hold to refresh."
        weatherHeaderRow.visibility = VISIBLE
        post { updateWeatherTouchDelegate() }
    }

    fun resetToTopPriority() {
        if (currentIndex == 0 && !userSelectedCard) return
        currentIndex = 0
        userSelectedCard = false
        renderCurrent()
    }

    private fun renderDots() {
        if (cards.size <= 1) {
            dotsRow.visibility = GONE
            return
        }
        dotsRow.visibility = VISIBLE
        val activeColor = OrbitTheme.homeLabelColor(palette)
        val inactiveColor = (0x55 shl 24) or (activeColor and 0x00FFFFFF)
        val count = min(cards.size, 6)
        if (dotsRow.childCount != count) {
            dotsRow.removeAllViews()
            for (i in 0 until count) {
                val dot = View(context).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(3).toFloat()
                    }
                }
                dotsRow.addView(
                    dot,
                    LayoutParams(dp(5), dp(5)).apply {
                        if (i < count - 1) marginEnd = dp(5)
                    }
                )
            }
        }
        for (i in 0 until count) {
            val active = i == currentIndex
            val dot = dotsRow.getChildAt(i)
            (dot.background as? GradientDrawable)?.setColor(if (active) activeColor else inactiveColor)
            val lp = dot.layoutParams as LayoutParams
            val desiredW = if (active) dp(16) else dp(5)
            if (lp.width != desiredW) {
                lp.width = desiredW
                dot.layoutParams = lp
            }
        }
    }

    private fun renderFocusTimerCard(card: SmartspaceCard.FocusTimerCard) {
        iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_timer))
        titleView.fontFeatureSettings = "tnum"
        subtitleView.visibility = VISIBLE
        updateFocusTimerVisuals(card)

        val nowMs = System.currentTimeMillis()
        val done = card.isCompleted || (!card.isPaused && nowMs >= card.endsAtMs)
        if (done) {
            cancelFocusTimerTick()
            dismissChipWrap.visibility = GONE
            dismissChipWrap.setOnClickListener(null)
            if (lastCompletedTimerEndMs != card.endsAtMs) {
                lastCompletedTimerEndMs = card.endsAtMs
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
            }
            outputChipWrap.visibility = VISIBLE
            outputChip.setCompoundDrawablesRelative(null, null, null, null)
            outputChip.text = when (card.mode) {
                FocusTimerMode.POMODORO_FOCUS -> "${(card.breakDurationMs / 60_000L).coerceAtLeast(1)}m Break"
                FocusTimerMode.POMODORO_BREAK -> "Next Focus"
                FocusTimerMode.COUNTDOWN -> "Restart"
            }
            outputChipWrap.contentDescription = outputChip.text
            outputChipWrap.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                onNextFocusTimerPhase?.invoke()
            }
            actionChipWrap.visibility = VISIBLE
            actionChip.text = "Done"
            actionChipWrap.contentDescription = "Dismiss finished timer"
            actionChipWrap.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TICK)
                onStopFocusTimer?.invoke()
            }
            pillContainer.setOnClickListener { onNextFocusTimerPhase?.invoke() }
        } else {
            // Keep at most 2 right-side controls (+5m and Stop) so countdown/label never crowd on narrow screens;
            // tapping the pill toggles Pause/Resume directly.
            outputChipWrap.visibility = GONE
            outputChipWrap.setOnClickListener(null)
            actionChipWrap.visibility = VISIBLE
            actionChip.text = "+5m"
            actionChipWrap.contentDescription = "Add 5 minutes to timer"
            actionChipWrap.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TICK)
                onExtendFocusTimer?.invoke()
            }
            dismissChipWrap.visibility = VISIBLE
            dismissChipWrap.contentDescription = "Stop timer"
            dismissChipWrap.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                onStopFocusTimer?.invoke()
            }
            pillContainer.contentDescription = if (card.isPaused) "Resume timer" else "Pause timer"
            pillContainer.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TICK)
                onToggleFocusTimerPause?.invoke()
            }
            if (!card.isPaused) {
                scheduleFocusTimerTick(card)
            } else {
                cancelFocusTimerTick()
            }
        }
    }

    private fun updateFocusTimerVisuals(card: SmartspaceCard.FocusTimerCard) {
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
        titleView.text = if (done) {
            "$modeTitle done"
        } else {
            "${FocusTimerParser.formatMmSs(remMs)} • $modeTitle"
        }
        subtitleView.text = when {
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
        liveProgressBar.setProgressInfo(
            LiveProgressInfo(progress = if (done) 100 else pct, maxProgress = 100, indeterminate = false)
        )
        liveProgressBar.visibility = VISIBLE
    }

    private fun renderCurrent() {
        refreshDateHeader()

        val card = cards.getOrNull(currentIndex)
        if (card == null) {
            cancelFocusTimerTick()
            pillContainer.visibility = GONE
            dotsRow.visibility = GONE
            return
        }
        if (card !is SmartspaceCard.FocusTimerCard) {
            cancelFocusTimerTick()
        }
        pillContainer.visibility = VISIBLE
        renderDots()

        outputChipWrap.visibility = GONE
        outputChipWrap.setOnClickListener(null)
        outputChipWrap.contentDescription = null
        outputChip.setCompoundDrawablesRelative(null, null, null, null)
        actionChipWrap.visibility = GONE
        actionChipWrap.setOnClickListener(null)
        actionChipWrap.contentDescription = null
        actionChip.maxWidth = Int.MAX_VALUE
        dismissChipWrap.visibility = GONE
        dismissChipWrap.setOnClickListener(null)
        liveProgressBar.visibility = GONE
        titleView.fontFeatureSettings = null
        pillContainer.contentDescription = null
        pillContainer.setOnClickListener(null)
        pillContainer.setOnLongClickListener(null)

        when (card) {
            is SmartspaceCard.KeepActiveCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_timer))
                val stateTag = when (card.status) {
                    KeepActiveStatus.PAUSED_CALL -> "Paused (Call)"
                    KeepActiveStatus.PAUSED_SWITCHED_APP -> "Paused"
                    KeepActiveStatus.RUNNING -> if (card.shieldActive) "Pocket Shield" else "Active"
                }
                titleView.text = "${card.appLabel} • ${card.remainingMinutes}m left"
                subtitleView.text = "Keep Active • $stateTag • Tap to open"
                subtitleView.visibility = VISIBLE

                outputChipWrap.visibility = VISIBLE
                outputChip.text = "+10m"
                outputChipWrap.contentDescription = "Extend Keep Active by 10 minutes"
                outputChipWrap.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TICK)
                    onExtendKeepActive?.invoke()
                }
                actionChipWrap.visibility = VISIBLE
                actionChip.text = "Stop"
                actionChipWrap.contentDescription = "Stop Keep Active"
                actionChipWrap.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    onStopKeepActive?.invoke()
                }
                pillContainer.setOnClickListener { onResumeKeepActive?.invoke() }
            }

            is SmartspaceCard.MindfulTimerCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_timer))
                titleView.text = "${card.appLabel} • ${card.remainingMinutes}m left"
                subtitleView.text = "Mindful Pause timer active"
                subtitleView.visibility = VISIBLE
                actionChipWrap.visibility = VISIBLE
                actionChip.text = "End"
                actionChipWrap.contentDescription = "End Mindful Pause timer"
                actionChipWrap.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    onCancelMindfulTimer?.invoke(card.packageName)
                }
                pillContainer.setOnClickListener {
                    if (cards.size > 1) cycleCard(+1)
                }
            }

            is SmartspaceCard.FocusTimerCard -> {
                renderFocusTimerCard(card)
            }

            is SmartspaceCard.MeetingNowCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_video_call))
                titleView.text = card.title
                subtitleView.text = card.relativeLabel.ifBlank { formatTimeRange(card.startMs, card.endMs) }
                subtitleView.visibility = VISIBLE
                if (card.meetingLink != null) {
                    actionChipWrap.visibility = VISIBLE
                    actionChip.text = "Join ${card.meetingLink.provider}"
                    actionChipWrap.contentDescription = "Join ${card.meetingLink.provider} meeting"
                    actionChipWrap.setOnClickListener { openUrl(card.meetingLink.url) }
                }
                pillContainer.setOnClickListener { openCalendarEvent(card.eventId) }
            }

            is SmartspaceCard.LiveActivityCard -> {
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
                iconView.setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                titleView.text = card.title
                subtitleView.text = when {
                    card.text.isNotBlank() -> "${card.appLabel} • ${card.text}"
                    card.isCallOrMeeting -> "${card.appLabel} • Tap to return"
                    else -> card.appLabel
                }
                subtitleView.visibility = VISIBLE

                val copyCode = card.copyableCode
                val canDismissLive = !card.isOngoing && card.isClearable
                if (copyCode != null) {
                    outputChipWrap.visibility = VISIBLE
                    outputChip.text = copyCode.chipLabel
                    outputChipWrap.contentDescription = "Copy ${copyCode.chipLabel}"
                    val copyIcon = ContextCompat.getDrawable(context, R.drawable.ic_copy)?.mutate()
                    copyIcon?.setBounds(0, 0, dp(13), dp(13))
                    copyIcon?.setTint(palette.primary)
                    outputChip.setCompoundDrawablesRelative(copyIcon, null, null, null)
                    outputChipWrap.setOnClickListener {
                        OrbitUi.haptic(it, HapticPreset.CONFIRM)
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        val clip = ClipData.newPlainText("Orbit Code", copyCode.code).apply {
                            if (copyCode.isSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                description.extras = PersistableBundle().apply {
                                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                }
                            }
                        }
                        cm?.setPrimaryClip(clip)
                        val msg = if (copyCode.isSensitive) "PIN copied" else "Code copied"
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }

                val openLive = {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    PendingIntentHelper.sendOrLaunchPackage(context, card.contentIntent, card.packageName)
                    Unit
                }

                // Keep at most 2 right-side controls so narrow screens stay readable
                if (!(copyCode != null && canDismissLive)) {
                    actionChipWrap.visibility = VISIBLE
                    actionChip.maxLines = 1
                    actionChip.ellipsize = TextUtils.TruncateAt.END
                    actionChip.maxWidth = dp(96)
                    val liveChipLabel = card.chipText.ifBlank { if (card.isCallOrMeeting) "Return" else "LIVE" }
                    actionChip.text = liveChipLabel
                    actionChipWrap.contentDescription = "$liveChipLabel ${card.appLabel}"
                    actionChipWrap.setOnClickListener { openLive() }
                }

                if (canDismissLive) {
                    dismissChipWrap.visibility = VISIBLE
                    dismissChipWrap.contentDescription = "Dismiss ${card.appLabel} alert"
                    dismissChipWrap.setOnClickListener {
                        OrbitUi.haptic(it, HapticPreset.CONFIRM)
                        OrbitNotificationListener.dismissNotification(card.key)
                    }
                }

                val prog = card.progress
                if (prog != null && prog.isVisible) {
                    liveProgressBar.setProgressInfo(prog)
                    liveProgressBar.visibility = VISIBLE
                } else {
                    liveProgressBar.visibility = GONE
                }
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
                subtitleView.text = card.artist.ifBlank { "Tap to return • Hold to skip" }
                subtitleView.visibility = VISIBLE
                outputChipWrap.visibility = VISIBLE
                outputChip.text = card.outputDeviceName
                outputChipWrap.contentDescription = "${context.getString(R.string.cd_audio_output)}: ${card.outputDeviceName}"
                val chipIcon = ContextCompat.getDrawable(
                    context,
                    OrbitUi.audioKindIconRes(card.outputKind, card.outputDeviceName)
                )?.mutate()
                chipIcon?.setBounds(0, 0, dp(14), dp(14))
                chipIcon?.setTint(palette.primary)
                outputChip.setCompoundDrawablesRelative(chipIcon, null, null, null)
                outputChipWrap.setOnClickListener {
                    onOpenAudioOutput?.invoke() ?: AudioOutputController.openSystemOutputSwitcher(context)
                }
                actionChipWrap.visibility = VISIBLE
                actionChip.text = if (card.isPlaying) "Pause" else "Play"
                actionChipWrap.contentDescription = if (card.isPlaying) "Pause ${card.title}" else "Play ${card.title}"
                actionChipWrap.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TAP)
                    actionChip.scaleX = 0.92f
                    actionChip.scaleY = 0.92f
                    SpringPhysics.releaseBounce(actionChip)
                    onMediaToggle?.invoke()
                }
                pillContainer.contentDescription = "Return to ${card.title}. Long press for next track."
                pillContainer.setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    val opened = PendingIntentHelper.sendOrLaunchPackage(
                        context,
                        card.sessionActivity,
                        card.packageName
                    )
                    if (!opened) {
                        onMediaToggle?.invoke()
                    }
                }
                pillContainer.setOnLongClickListener {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    onMediaNext?.invoke()
                    true
                }
            }

            is SmartspaceCard.LiveNotificationCard -> {
                val activeOtp = card.otpCode?.takeIf { card.isFreshOtp && it.isNotBlank() }
                iconView.setImageDrawable(
                    ContextCompat.getDrawable(
                        context,
                        if (activeOtp != null) R.drawable.ic_lock else R.drawable.ic_sparkle
                    )
                )
                titleView.text = card.title
                val canExpand = card.extraCount > 0 && card.packageName.isNotBlank() && onExpandAppNotifications != null
                subtitleView.text = when {
                    activeOtp != null && card.extraCount > 0 ->
                        "Code $activeOtp • ${card.appLabel} (+${card.extraCount})"
                    activeOtp != null ->
                        "Code $activeOtp • ${card.appLabel}"
                    card.text.isNotBlank() ->
                        "${card.appLabel} • ${card.text}"
                    else -> card.appLabel
                }
                subtitleView.visibility = VISIBLE

                val expandAction = {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    val loc = IntArray(2)
                    pillContainer.getLocationInWindow(loc)
                    val rect = Rect(
                        loc[0],
                        loc[1],
                        loc[0] + pillContainer.width,
                        loc[1] + pillContainer.height
                    )
                    onExpandAppNotifications?.invoke(card.packageName, rect)
                }

                if (activeOtp != null) {
                    outputChipWrap.visibility = VISIBLE
                    outputChip.text = "Copy code"
                    outputChipWrap.contentDescription = "Copy sign-in code from ${card.appLabel}"
                    val copyIcon = ContextCompat.getDrawable(context, R.drawable.ic_copy)?.mutate()
                    copyIcon?.setBounds(0, 0, dp(13), dp(13))
                    copyIcon?.setTint(palette.primary)
                    outputChip.setCompoundDrawablesRelative(copyIcon, null, null, null)
                    outputChipWrap.setOnClickListener {
                        if (!pillContainer.wasRecentHorizontalMotion()) {
                            OrbitUi.haptic(it, HapticPreset.CONFIRM)
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            val clip = ClipData.newPlainText("Sign-in code", activeOtp).apply {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    description.extras = PersistableBundle().apply {
                                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                    }
                                }
                            }
                            cm?.setPrimaryClip(clip)
                            Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else if (canExpand) {
                    outputChipWrap.visibility = VISIBLE
                    outputChip.text = "+${card.extraCount} ▾"
                    outputChipWrap.contentDescription = "Expand ${card.extraCount + 1} notifications from ${card.appLabel}"
                    outputChipWrap.setOnClickListener {
                        if (!pillContainer.wasRecentHorizontalMotion()) {
                            expandAction()
                        }
                    }
                } else if (card.canReply && card.packageName.isNotBlank() && onExpandAppNotifications != null) {
                    outputChipWrap.visibility = VISIBLE
                    outputChip.text = "Reply"
                    outputChipWrap.contentDescription = "Quick reply or snooze ${card.appLabel}"
                    outputChipWrap.setOnClickListener {
                        if (!pillContainer.wasRecentHorizontalMotion()) {
                            expandAction()
                        }
                    }
                } else if (card.extraCount > 0) {
                    subtitleView.text = if (card.text.isNotBlank()) {
                        "${card.appLabel} (+${card.extraCount}) • ${card.text}"
                    } else {
                        "${card.appLabel} (+${card.extraCount})"
                    }
                }

                if (card.hasAnyClearable) {
                    val dismissAction = {
                        OrbitUi.haptic(this, HapticPreset.TICK)
                        if (card.packageName.isNotBlank()) {
                            OrbitNotificationListener.dismissPackageNotifications(
                                packageName = card.packageName,
                                fallbackKey = card.key.takeIf { it.isNotBlank() }
                            )
                        } else if (card.key.isNotBlank()) {
                            OrbitNotificationListener.dismissNotification(card.key)
                        }
                    }
                    dismissChipWrap.visibility = VISIBLE
                    dismissChipWrap.contentDescription = "Clear notifications from ${card.appLabel}"
                    dismissChipWrap.setOnClickListener {
                        if (!pillContainer.wasRecentHorizontalMotion()) {
                            dismissAction()
                        }
                    }
                }

                pillContainer.setOnClickListener {
                    if (canExpand) {
                        expandAction()
                    } else {
                        val launched = PendingIntentHelper.sendOrLaunchPackage(context, card.contentIntent, card.packageName)
                        if (launched && card.autoCancel && card.key.isNotBlank()) {
                            OrbitNotificationListener.dismissNotification(card.key)
                        }
                    }
                }
                if (card.packageName.isNotBlank() && onExpandAppNotifications != null) {
                    pillContainer.setOnLongClickListener {
                        if (!pillContainer.wasRecentHorizontalMotion()) {
                            expandAction()
                            true
                        } else false
                    }
                }
            }

            is SmartspaceCard.PinnedNoteCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_pin))
                val prefix = when {
                    card.isTask && card.done -> "☑ "
                    card.isTask -> "☐ "
                    else -> ""
                }
                titleView.text = "$prefix${card.text}"
                subtitleView.text = if (card.isTask) {
                    if (card.done) "Pinned task • Completed" else "Pinned task • Tap to check off"
                } else {
                    "Pinned note • Tap to copy"
                }
                subtitleView.visibility = VISIBLE

                actionChipWrap.visibility = VISIBLE
                actionChip.text = if (card.isTask) {
                    if (card.done) "Undo" else "Done"
                } else {
                    "Copy"
                }
                actionChipWrap.contentDescription = if (card.isTask) "Toggle pinned task done" else "Copy pinned note"
                val primaryNoteAction = {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    if (card.isTask) {
                        onTogglePinnedNoteDone?.invoke(card.noteId)
                    } else {
                        context.getSystemService(android.content.ClipboardManager::class.java)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText("Pinned Note", card.text))
                        android.widget.Toast.makeText(context, "Copied pinned note", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
                actionChipWrap.setOnClickListener { primaryNoteAction() }
                pillContainer.setOnClickListener { primaryNoteAction() }

                dismissChipWrap.visibility = VISIBLE
                dismissChipWrap.contentDescription = "Unpin note from Smartspace"
                dismissChipWrap.setOnClickListener {
                    if (!pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        onUnpinNote?.invoke(card.noteId)
                    }
                }
            }

            // Weather is always extracted into weatherHeaderRow above day & date in submitCards().
            is SmartspaceCard.WeatherCard -> Unit

            is SmartspaceCard.UpcomingEventCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_calendar))
                titleView.text = card.title
                val timePart = card.relativeLabel.ifBlank {
                    "At ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(card.startMs))}"
                }
                subtitleView.text = listOfNotNull(timePart, card.location?.takeIf { it.isNotBlank() }).joinToString(" • ")
                subtitleView.visibility = VISIBLE
                if (card.meetingLink != null) {
                    actionChipWrap.visibility = VISIBLE
                    actionChip.text = card.meetingLink.provider
                    actionChipWrap.contentDescription = "Join ${card.meetingLink.provider}"
                    actionChipWrap.setOnClickListener { openUrl(card.meetingLink.url) }
                }
                pillContainer.setOnClickListener { openCalendarEvent(card.eventId) }
            }

            is SmartspaceCard.NextAlarmCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_alarm))
                val alarmTime = SimpleDateFormat("EEE, h:mm a", Locale.getDefault()).format(Date(card.triggerTimeMs))
                titleView.text = "Alarm • $alarmTime"
                subtitleView.text = "Tap to manage alarms"
                subtitleView.visibility = VISIBLE
                pillContainer.setOnClickListener { openClockAlarms() }
            }

            is SmartspaceCard.BtBatteryCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_bluetooth))
                titleView.text = card.deviceName
                subtitleView.text = "Connected • ${card.batteryPercent}% battery • Tap to switch audio"
                subtitleView.visibility = VISIBLE
                actionChipWrap.visibility = VISIBLE
                actionChip.text = "${card.batteryPercent}%"
                actionChipWrap.contentDescription = "${context.getString(R.string.cd_audio_output)}: ${card.deviceName}"
                val openOutput = {
                    onOpenAudioOutput?.invoke() ?: AudioOutputController.openSystemOutputSwitcher(context)
                    Unit
                }
                actionChipWrap.setOnClickListener { openOutput() }
                pillContainer.setOnClickListener { openOutput() }
            }

            is SmartspaceCard.BatteryStatusCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_battery))
                if (card.isCharging) {
                    titleView.text = if (card.percent >= 100) "Charged • 100%" else "Charging • ${card.percent}%"
                    val etaMins = if (card.chargeTimeRemainingMs > 60_000L) {
                        (card.chargeTimeRemainingMs / 60_000L).toInt()
                    } else 0
                    subtitleView.text = when {
                        card.percent >= 100 -> "Battery full"
                        etaMins >= 60 -> "Full in ${etaMins / 60}h ${etaMins % 60}m"
                        etaMins > 0 -> "Full in ${etaMins}m"
                        else -> "Plugged in"
                    }
                } else {
                    titleView.text = "Low Battery • ${card.percent}%"
                    subtitleView.text = "Consider plugging in soon"
                }
                subtitleView.visibility = VISIBLE
                pillContainer.setOnClickListener { openBatterySettings() }
            }

            is SmartspaceCard.AmbientSongCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_music_note))
                titleView.text = card.songText
                subtitleView.text = "Now Playing nearby"
                subtitleView.visibility = VISIBLE
                pillContainer.setOnClickListener {
                    if (cards.size > 1) cycleCard(+1)
                }
            }

            is SmartspaceCard.ParkedCarCard -> {
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_ride))
                titleView.text = if (card.note.isNotBlank()) {
                    "${card.note} • ${card.elapsedLabel}"
                } else {
                    "Parked • ${card.elapsedLabel}"
                }
                subtitleView.text = listOfNotNull(
                    card.deviceName.takeIf { it.isNotBlank() },
                    card.meterLabel,
                    if (card.hasPhoto) "Photo saved" else null
                ).joinToString(" • ").ifBlank { "Tap Details to add pillar level or meter" }
                subtitleView.visibility = VISIBLE

                actionChipWrap.visibility = VISIBLE
                actionChip.text = if (card.note.isBlank() && !card.hasPhoto) "Snap / Tag" else "Details"
                actionChipWrap.contentDescription = "Open parked car details"
                actionChipWrap.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TAP)
                    onParkedCarClick?.invoke()
                }
                pillContainer.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TAP)
                    onParkedCarClick?.invoke()
                }

                dismissChipWrap.visibility = VISIBLE
                dismissChipWrap.contentDescription = "Clear parked car card"
                dismissChipWrap.setOnClickListener {
                    if (!pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        onParkedCarClear?.invoke()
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
                iconView.setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                titleView.text = card.title
                subtitleView.text = card.subtitle
                subtitleView.visibility = VISIBLE

                actionChipWrap.visibility = VISIBLE
                actionChip.text = card.chipLabel
                actionChipWrap.contentDescription = card.chipLabel
                val trigger = {
                    OrbitUi.haptic(actionChipWrap, HapticPreset.CONFIRM)
                    onClipboardAction?.invoke(card)
                    Unit
                }
                actionChipWrap.setOnClickListener { trigger() }
                pillContainer.setOnClickListener { trigger() }

                dismissChipWrap.visibility = VISIBLE
                dismissChipWrap.contentDescription = "Dismiss clipboard action"
                dismissChipWrap.setOnClickListener {
                    if (!pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        onClipboardDismiss?.invoke(card.clipText)
                    }
                }
            }

            is SmartspaceCard.DepartureCard -> {
                val brief = card.brief
                iconView.setImageDrawable(
                    ContextCompat.getDrawable(
                        context,
                        if (brief.hasWeatherAlert) R.drawable.ic_weather else R.drawable.ic_ride
                    )
                )
                titleView.text = brief.headline
                subtitleView.text = brief.summaryLine
                subtitleView.visibility = VISIBLE

                val navLocation = brief.nextEventLocation
                val eventId = brief.nextEventId
                if (!navLocation.isNullOrBlank()) {
                    actionChipWrap.visibility = VISIBLE
                    actionChip.text = "Navigate"
                    actionChipWrap.contentDescription = "Navigate to $navLocation"
                    val openNav = {
                        OrbitUi.haptic(actionChipWrap, HapticPreset.TAP)
                        onDepartureNavigate?.invoke(navLocation)
                        Unit
                    }
                    actionChipWrap.setOnClickListener { openNav() }
                    pillContainer.setOnClickListener { openNav() }
                } else if (eventId != null) {
                    actionChipWrap.visibility = VISIBLE
                    actionChip.text = "Event"
                    actionChipWrap.contentDescription = "Open ${brief.nextEventTitle ?: "event"}"
                    actionChipWrap.setOnClickListener { openCalendarEvent(eventId) }
                    pillContainer.setOnClickListener { openCalendarEvent(eventId) }
                }

                dismissChipWrap.visibility = VISIBLE
                dismissChipWrap.contentDescription = "Dismiss Before You Leave card"
                dismissChipWrap.setOnClickListener {
                    if (!pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        onDepartureDismiss?.invoke(brief.triggerId)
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
                iconView.setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                titleView.text = place.name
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
                subtitleView.text = listOfNotNull(
                    reasonLabel,
                    place.subtitle.takeIf { it.isNotBlank() }
                ).joinToString(" • ")
                subtitleView.visibility = VISIBLE

                actionChipWrap.visibility = VISIBLE
                actionChip.text = if (place.actionType == PlaceCardActionType.APP) "Open App" else "Show Pass"
                actionChipWrap.contentDescription = "${actionChip.text} for ${place.name}"
                val openPlace = {
                    OrbitUi.haptic(actionChipWrap, HapticPreset.CONFIRM)
                    onPlacePassClick?.invoke(card)
                    Unit
                }
                actionChipWrap.setOnClickListener { openPlace() }
                pillContainer.setOnClickListener { openPlace() }

                dismissChipWrap.visibility = VISIBLE
                dismissChipWrap.contentDescription = "Dismiss ${place.name}"
                dismissChipWrap.setOnClickListener {
                    if (!pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        onPlacePassDismiss?.invoke(place.id)
                    }
                }
            }

            is SmartspaceCard.PickupCodeCard -> {
                val item = card.item
                val iconRes = if (item.kindLabel == "Gate") R.drawable.ic_flight else R.drawable.ic_delivery
                iconView.setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                titleView.text = "${item.kindLabel}: ${item.code}"
                subtitleView.text = listOf(item.appLabel, item.summary)
                    .filter { it.isNotBlank() }
                    .joinToString(" • ")
                subtitleView.visibility = VISIBLE

                actionChipWrap.visibility = VISIBLE
                actionChip.text = "Show Large"
                actionChipWrap.contentDescription = "Show ${item.code} large"
                val openCode = {
                    OrbitUi.haptic(actionChipWrap, HapticPreset.CONFIRM)
                    onPickupCodeClick?.invoke(card)
                    Unit
                }
                actionChipWrap.setOnClickListener { openCode() }
                pillContainer.setOnClickListener { openCode() }

                dismissChipWrap.visibility = VISIBLE
                dismissChipWrap.contentDescription = "Dismiss pickup code"
                dismissChipWrap.setOnClickListener {
                    if (!pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        onPickupCodeDismiss?.invoke(item.key)
                    }
                }
            }

            is SmartspaceCard.ScreenshotRadarCard -> {
                val shot = card.item
                iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_image))
                titleView.text = "Recent Screenshot"
                subtitleView.text = "${shot.displayName} • Pass, share, or delete"
                subtitleView.visibility = VISIBLE

                actionChipWrap.visibility = VISIBLE
                actionChip.text = "Actions"
                actionChipWrap.contentDescription = "Open screenshot quick actions"
                val openShot = {
                    OrbitUi.haptic(actionChipWrap, HapticPreset.TAP)
                    onScreenshotRadarClick?.invoke(card)
                    Unit
                }
                actionChipWrap.setOnClickListener { openShot() }
                pillContainer.setOnClickListener { openShot() }

                dismissChipWrap.visibility = VISIBLE
                dismissChipWrap.contentDescription = "Dismiss screenshot radar"
                dismissChipWrap.setOnClickListener {
                    if (!pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        onScreenshotRadarDismiss?.invoke(shot.mediaId)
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
                iconView.setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                titleView.text = brief.title
                subtitleView.text = brief.subtitle
                subtitleView.visibility = VISIBLE

                actionChipWrap.visibility = VISIBLE
                actionChip.text = brief.primaryLabel
                actionChipWrap.contentDescription = brief.primaryLabel
                val triggerGhost = {
                    OrbitUi.haptic(actionChipWrap, HapticPreset.TAP)
                    onGhostActionClick?.invoke(card)
                    Unit
                }
                actionChipWrap.setOnClickListener { triggerGhost() }
                pillContainer.setOnClickListener { triggerGhost() }

                dismissChipWrap.visibility = VISIBLE
                dismissChipWrap.contentDescription = "Dismiss ${brief.title}"
                dismissChipWrap.setOnClickListener {
                    if (!pillContainer.wasRecentHorizontalMotion()) {
                        OrbitUi.haptic(it, HapticPreset.TICK)
                        onGhostActionDismiss?.invoke(brief.id)
                    }
                }
            }
        }
    }

    private fun openClockAlarms() {
        runCatching {
            context.startActivity(
                Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun openBatterySettings() {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_POWER_USAGE_SUMMARY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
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

    private inner class SwipeablePillLayout(context: Context) : LinearLayout(context) {
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var downRawX = 0f
        private var downRawY = 0f
        private var maxAbsDxInGesture = 0f
        private var dragging = false
        private var velocityTracker: VelocityTracker? = null

        fun wasRecentHorizontalMotion(): Boolean =
            dragging || maxAbsDxInGesture > dp(8).toFloat()

        private fun addRawMovement(ev: MotionEvent) {
            val tracker = velocityTracker ?: return
            val copy = MotionEvent.obtain(ev)
            copy.setLocation(ev.rawX, ev.rawY)
            tracker.addMovement(copy)
            copy.recycle()
        }

        private fun cancelSuperPressState(ev: MotionEvent) {
            cancelLongPress()
            isPressed = false
            val cancel = MotionEvent.obtain(ev)
            cancel.action = MotionEvent.ACTION_CANCEL
            super.onTouchEvent(cancel)
            cancel.recycle()
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (cards.size <= 1) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = ev.getPointerId(0)
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    maxAbsDxInGesture = 0f
                    dragging = false
                    SpringPhysics.cancel(this, DynamicAnimation.TRANSLATION_X)
                    SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
                    translationX = 0f
                    alpha = 1f
                    recycleTracker()
                    velocityTracker = VelocityTracker.obtain()
                    addRawMovement(ev)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return false
                }

                MotionEvent.ACTION_MOVE -> {
                    addRawMovement(ev)
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    maxAbsDxInGesture = max(maxAbsDxInGesture, abs(dx))
                    if (SmartspaceSwipeMath.shouldInterceptHorizontal(dx, dy, touchSlop.toFloat())) {
                        dragging = true
                        cancelLongPress()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    if (abs(dy) > touchSlop * 0.8f && abs(dy) > abs(dx) * 1.3f) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    dragging = false
                    recycleTracker()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (translationX != 0f || alpha != 1f) settleBack()
                }
            }
            return false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (cards.size <= 1) return super.onTouchEvent(event)
            addRawMovement(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    maxAbsDxInGesture = 0f
                    dragging = false
                    SpringPhysics.cancel(this, DynamicAnimation.TRANSLATION_X)
                    SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
                    translationX = 0f
                    alpha = 1f
                    recycleTracker()
                    velocityTracker = VelocityTracker.obtain()
                    addRawMovement(event)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return super.onTouchEvent(event) || true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    maxAbsDxInGesture = max(maxAbsDxInGesture, abs(dx))
                    if (!dragging) {
                        if (SmartspaceSwipeMath.shouldInterceptHorizontal(dx, dy, touchSlop.toFloat())) {
                            dragging = true
                            cancelSuperPressState(event)
                            parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (abs(dy) > touchSlop * 0.8f && abs(dy) > abs(dx) * 1.3f) {
                            parent?.requestDisallowInterceptTouchEvent(false)
                            return super.onTouchEvent(event)
                        } else {
                            return super.onTouchEvent(event)
                        }
                    }
                    val maxDrag = (width.takeIf { it > 0 }?.toFloat() ?: dp(280).toFloat()) * 0.35f
                    translationX = (dx * 0.52f).coerceIn(-maxDrag, maxDrag)
                    val progress = (abs(dx) / max(1f, maxDrag * 1.8f)).coerceIn(0f, 1f)
                    alpha = 1f - progress * 0.30f
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    val wasDragging = dragging
                    val dx = event.rawX - downRawX
                    maxAbsDxInGesture = max(maxAbsDxInGesture, abs(dx))
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    recycleTracker()
                    dragging = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (wasDragging) {
                        cancelSuperPressState(event)
                        val shouldFlip = SmartspaceSwipeMath.shouldCommitSwipe(
                            dx = dx,
                            velocityX = vx,
                            minDistancePx = dp(22).toFloat(),
                            minFlickDistancePx = dp(10).toFloat()
                        )
                        if (shouldFlip) {
                            cycleCard(if (dx < 0f) +1 else -1, fromDrag = true)
                        } else {
                            settleBack()
                        }
                        return true
                    }
                    if (translationX != 0f || alpha != 1f) settleBack()
                    return super.onTouchEvent(event)
                }

                MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = dragging
                    recycleTracker()
                    dragging = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (wasDragging || translationX != 0f || alpha != 1f) {
                        cancelSuperPressState(event)
                        settleBack()
                        return true
                    }
                    return super.onTouchEvent(event)
                }
            }
            return super.onTouchEvent(event)
        }

        private fun settleBack() {
            SpringPhysics.animate(
                this,
                DynamicAnimation.TRANSLATION_X,
                0f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
            SpringPhysics.animate(
                this,
                DynamicAnimation.ALPHA,
                1f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
        }

        private fun recycleTracker() {
            velocityTracker?.recycle()
            velocityTracker = null
        }

        override fun onDetachedFromWindow() {
            recycleTracker()
            super.onDetachedFromWindow()
        }
    }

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

                    val mutedColor = (0x3D shl 24) or (segColor and 0x00FFFFFF)
                    trackPaint.color = mutedColor
                    rect.set(segLeft, top, segRight, bottom)
                    canvas.drawRoundRect(rect, radius, radius, trackPaint)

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
