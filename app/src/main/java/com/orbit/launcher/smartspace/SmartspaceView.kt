package com.orbit.launcher.smartspace

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.TouchDelegate
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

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
 * At a Glance+ Smartspace 2.0 header & contextual card strip:
 * - Clean date header
 * - Clean collapse when zero contextual cards exist (no static "Orbit Ready" clutter)
 * - Interactive swipeable cards with subtle dot indicators, one-tap Smartspace notification clear,
 *   and live Mindful / Keep-Active / Meeting / Alarm / Battery / Media / Live Activity support.
 */
class SmartspaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val weatherHeaderRow = LinearLayout(context)
    private val weatherHeaderIcon = ImageView(context)
    private val weatherHeaderText = TextView(context)
    private val dateLine = TextView(context)
    private val pillContainer = SwipeablePillLayout(
        context = context,
        touchSlop = touchSlop,
        cardCountProvider = { cards.size },
        onCycleCard = { delta, fromDrag -> cycleCard(delta, fromDrag) }
    )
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

    private val cardViews = SmartspaceCardViews(
        pillContainer = pillContainer,
        iconView = iconView,
        titleView = titleView,
        subtitleView = subtitleView,
        liveProgressBar = liveProgressBar,
        outputChipWrap = outputChipWrap,
        outputChip = outputChip,
        actionChipWrap = actionChipWrap,
        actionChip = actionChip,
        dismissChipWrap = dismissChipWrap,
        dismissChip = dismissChip
    )

    private var weatherHeader: SmartspaceCard.WeatherCard? = null
    private var cards: List<SmartspaceCard> = emptyList()
    private var currentIndex = 0
    private var userSelectedCard = false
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

    private val cardCallbacks = object : SmartspaceCardCallbacks {
        override val onMediaToggle get() = this@SmartspaceView.onMediaToggle
        override val onMediaNext get() = this@SmartspaceView.onMediaNext
        override val onOpenAudioOutput get() = this@SmartspaceView.onOpenAudioOutput
        override val onCancelMindfulTimer get() = this@SmartspaceView.onCancelMindfulTimer
        override val onStopKeepActive get() = this@SmartspaceView.onStopKeepActive
        override val onResumeKeepActive get() = this@SmartspaceView.onResumeKeepActive
        override val onExtendKeepActive get() = this@SmartspaceView.onExtendKeepActive
        override val onExpandAppNotifications get() = this@SmartspaceView.onExpandAppNotifications
        override val onTogglePinnedNoteDone get() = this@SmartspaceView.onTogglePinnedNoteDone
        override val onUnpinNote get() = this@SmartspaceView.onUnpinNote
        override val onToggleFocusTimerPause get() = this@SmartspaceView.onToggleFocusTimerPause
        override val onExtendFocusTimer get() = this@SmartspaceView.onExtendFocusTimer
        override val onStopFocusTimer get() = this@SmartspaceView.onStopFocusTimer
        override val onNextFocusTimerPhase get() = this@SmartspaceView.onNextFocusTimerPhase
        override val onParkedCarClick get() = this@SmartspaceView.onParkedCarClick
        override val onParkedCarClear get() = this@SmartspaceView.onParkedCarClear
        override val onClipboardAction get() = this@SmartspaceView.onClipboardAction
        override val onClipboardDismiss get() = this@SmartspaceView.onClipboardDismiss
        override val onDepartureNavigate get() = this@SmartspaceView.onDepartureNavigate
        override val onDepartureDismiss get() = this@SmartspaceView.onDepartureDismiss
        override val onPlacePassClick get() = this@SmartspaceView.onPlacePassClick
        override val onPlacePassDismiss get() = this@SmartspaceView.onPlacePassDismiss
        override val onPickupCodeClick get() = this@SmartspaceView.onPickupCodeClick
        override val onPickupCodeDismiss get() = this@SmartspaceView.onPickupCodeDismiss
        override val onScreenshotRadarClick get() = this@SmartspaceView.onScreenshotRadarClick
        override val onScreenshotRadarDismiss get() = this@SmartspaceView.onScreenshotRadarDismiss
        override val onGhostActionClick get() = this@SmartspaceView.onGhostActionClick
        override val onGhostActionDismiss get() = this@SmartspaceView.onGhostActionDismiss
        override var lastCompletedTimerEndMs: Long
            get() = this@SmartspaceView.lastCompletedTimerEndMs
            set(value) { this@SmartspaceView.lastCompletedTimerEndMs = value }
        override fun cardCount(): Int = cards.size
        override fun cycleCard(delta: Int) = this@SmartspaceView.cycleCard(delta)
        override fun scheduleFocusTimerTick(card: SmartspaceCard.FocusTimerCard) =
            this@SmartspaceView.scheduleFocusTimerTick(card)
        override fun cancelFocusTimerTick() = this@SmartspaceView.cancelFocusTimerTick()
    }

    private val focusTimerTickRunnable = object : Runnable {
        override fun run() {
            timerTickScheduled = false
            val card = cards.getOrNull(currentIndex) as? SmartspaceCard.FocusTimerCard ?: return
            if (!hostActive || !isAttachedToWindow || windowVisibility != VISIBLE) return
            val nowMs = System.currentTimeMillis()
            if (!card.isPaused && nowMs >= card.endsAtMs) {
                SmartspaceMediaBarView.renderFocusTimerCard(context, this@SmartspaceView, cardViews, card, cardCallbacks)
            } else {
                SmartspaceMediaBarView.updateFocusTimerVisuals(cardViews, card)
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
            SmartspaceMediaBarView.renderFocusTimerCard(context, this, cardViews, card, cardCallbacks)
        } else {
            SmartspaceMediaBarView.updateFocusTimerVisuals(cardViews, card)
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
            setOnClickListener { SmartspaceIntents.openCalendarApp(context) }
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
            contentDescription = context.getString(R.string.ws_cycle_smartspace_cards)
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
        SmartspaceCardRenderer.render(context, this, cardViews, palette, card, cardCallbacks)
    }
}
