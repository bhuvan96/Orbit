package com.orbit.launcher.workspace

import com.orbit.launcher.R
import com.orbit.launcher.ui.dp
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.mindful.CompulsiveCheckDetector
import com.orbit.launcher.mindful.MindfulPauseReason
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SpringPhysics
import kotlin.math.roundToInt

/**
 * Calming Mindful Pause overlay shown before opening distraction apps.
 * Uses a single foreground ValueAnimator cancelled immediately on close (zero background work).
 */
class MindfulPauseOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val scrim = View(context)
    private val card = LinearLayout(context)
    private val iconView = ImageView(context)
    internal val badgeView = TextView(context)
    internal val titleView = TextView(context)
    internal val subtitleView = TextView(context)
    internal val usageBadgeView = TextView(context)
    private val breathTrack = FrameLayout(context)
    private val breathFill = View(context)
    private val stayFocusedBtn = TextView(context)
    private val openRow = LinearLayout(context)
    private val open5mBtn = TextView(context)
    private val open15mBtn = TextView(context)
    internal val openOnceBtn = TextView(context)
    internal val neverAutoPauseBtn = TextView(context)
    private val overlayHintBtn = TextView(context)

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var pendingEntry: AppEntry? = null
    private var pendingAnchor: View? = null
    private var breathAnimator: ValueAnimator? = null
    private var thirdButtonActsAsIgnoreToday = false

    var onBlurProgress: ((Float) -> Unit)? = null
    var onProceedLaunch: ((AppEntry, View?, Int) -> Unit)? = null
    var onIgnoreToday: ((AppEntry, View?) -> Unit)? = null
    var onNeverAutoPause: ((AppEntry, View?) -> Unit)? = null
    var onClosed: (() -> Unit)? = null

    private var closing = false

    val isOpen: Boolean get() = visibility == VISIBLE && !closing

    init {
        visibility = GONE
        isClickable = true
        isFocusable = true

        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scrim.setOnClickListener { close() }

        card.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(24), dp(22), dp(20))
            elevation = dp(14).toFloat()
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        iconView.scaleType = ImageView.ScaleType.FIT_CENTER
        card.addView(iconView, LinearLayout.LayoutParams(dp(58), dp(58)).apply {
            bottomMargin = dp(12)
        })

        badgeView.apply {
            text = "MINDFUL PAUSE"
            textSize = 11f
            letterSpacing = 0.08f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        card.addView(badgeView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(10)
        })

        titleView.apply {
            textSize = 19f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        subtitleView.apply {
            text = context.getString(R.string.ws_take_a_2_second_breath_is_opening_this_inten)
            textSize = 13.5f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(14))
        }
        card.addView(titleView)
        card.addView(subtitleView)

        usageBadgeView.apply {
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            visibility = GONE
        }
        card.addView(usageBadgeView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(12)
        })

        breathTrack.apply {
            clipToOutline = true
        }
        breathTrack.addView(breathFill, FrameLayout.LayoutParams(0, LayoutParams.MATCH_PARENT))
        card.addView(breathTrack, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(6)).apply {
            bottomMargin = dp(18)
        })

        stayFocusedBtn.apply {
            text = context.getString(R.string.ws_stay_focused)
            textSize = 14.5f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                close()
            }
        }
        card.addView(stayFocusedBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        openRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        open5mBtn.text = context.getString(R.string.ws_open_5m)
        open15mBtn.text = context.getString(R.string.ws_open_15m)
        openOnceBtn.text = context.getString(R.string.ws_just_once)
        listOf(
            open5mBtn to 5,
            open15mBtn to 15,
            openOnceBtn to 0
        ).forEachIndexed { idx, (btn, mins) ->
            btn.apply {
                textSize = 12.5f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(8), dp(10), dp(8), dp(10))
                setOnClickListener {
                    if (mins == 0 && thirdButtonActsAsIgnoreToday) {
                        ignoreToday()
                    } else {
                        proceed(mins)
                    }
                }
            }
            openRow.addView(btn, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < 2) marginEnd = dp(6)
            })
        }
        card.addView(openRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        neverAutoPauseBtn.apply {
            textSize = 12.5f
            gravity = Gravity.CENTER
            minHeight = dp(48)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = GONE
            setOnClickListener { neverAutoPause() }
        }
        card.addView(neverAutoPauseBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        overlayHintBtn.apply {
            text = context.getString(R.string.ws_enable_overlay_to_blur_app_when_time_s_up)
            textSize = 12f
            gravity = Gravity.CENTER
            minHeight = dp(48)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = GONE
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
        card.addView(overlayHintBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        addView(
            card,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                marginStart = dp(24)
                marginEnd = dp(24)
            }
        )

        applyPalette(palette)
    }

    fun applyPalette(palette: OrbitPalette, blurActive: Boolean = OrbitUi.blurEnabled) {
        this.palette = palette
        scrim.setBackgroundColor(OrbitUi.overlayScrimColor(palette, OrbitUi.OverlayScrimStyle.MODAL_CARD, blurActive))
        card.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(28).toFloat(),
            strokePx = dp(1),
            elevated = false,
            blurActive = blurActive
        )
        badgeView.setTextColor(palette.primary)
        badgeView.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor((0x24 shl 24) or (palette.primary and 0x00FFFFFF))
        }
        titleView.setTextColor(palette.onSurface)
        subtitleView.setTextColor(palette.onSurfaceVariant)
        usageBadgeView.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(palette.primaryContainer)
        }
        usageBadgeView.setTextColor(palette.onPrimaryContainer)
        breathTrack.background = GradientDrawable().apply {
            cornerRadius = dp(3).toFloat()
            setColor(palette.surfaceContainerHighest)
        }
        breathFill.background = GradientDrawable().apply {
            cornerRadius = dp(3).toFloat()
            setColor(palette.primary)
        }
        stayFocusedBtn.background = OrbitUi.rippleCard(palette.primaryContainer, dp(18).toFloat(), palette)
        stayFocusedBtn.setTextColor(palette.onPrimaryContainer)
        listOf(open5mBtn, open15mBtn, openOnceBtn).forEach { btn ->
            btn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
            btn.setTextColor(palette.onSurfaceVariant)
        }
        neverAutoPauseBtn.background = OrbitUi.rippleCard(0x00000000, dp(14).toFloat(), palette)
        neverAutoPauseBtn.setTextColor(palette.primary)
        overlayHintBtn.background = OrbitUi.rippleCard(0x00000000, dp(14).toFloat(), palette)
        overlayHintBtn.setTextColor(palette.primary)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val maxCardW = dp(460)
        val lp = card.layoutParams as? LayoutParams ?: return
        val desiredW = if (w > maxCardW + dp(48)) maxCardW else LayoutParams.MATCH_PARENT
        if (lp.width != desiredW) {
            lp.width = desiredW
            lp.gravity = Gravity.CENTER
            card.layoutParams = lp
        }
    }

    fun open(
        entry: AppEntry,
        anchor: View?,
        iconPipeline: IconPipeline,
        dailyUsageSummary: String? = null,
        strictMode: Boolean = false,
        customSubtitle: String? = null,
        reason: MindfulPauseReason = MindfulPauseReason.Manual(strictMode)
    ) {
        PlatformCapabilities.requestHighRefreshRate(this)
        pendingEntry = entry
        pendingAnchor = anchor
        titleView.text = "Pause before ${entry.label}"
        val breathDurationMs: Long
        when (reason) {
            is MindfulPauseReason.DailyLimit -> {
                badgeView.text = "DAILY LIMIT REACHED"
                badgeView.visibility = VISIBLE
                subtitleView.text = CompulsiveCheckDetector.formatOverLimitReason(
                    spentMinutes = reason.spentMinutes,
                    limitMinutes = reason.limitMinutes
                )
                thirdButtonActsAsIgnoreToday = true
                openOnceBtn.text = "Ignore today"
                openOnceBtn.visibility = VISIBLE
                neverAutoPauseBtn.text = "Never auto-pause ${entry.label}"
                neverAutoPauseBtn.visibility = VISIBLE
                breathDurationMs = 2200L
            }
            is MindfulPauseReason.Manual -> {
                val effStrict = reason.strictMode || strictMode
                badgeView.text = "MINDFUL PAUSE"
                badgeView.visibility = VISIBLE
                subtitleView.text = when {
                    !customSubtitle.isNullOrBlank() -> customSubtitle
                    effStrict -> "Night Wind-Down is active — take a slower breath before opening."
                    else -> "Take a 2-second breath — is opening this intentional?"
                }
                thirdButtonActsAsIgnoreToday = false
                openOnceBtn.text = context.getString(R.string.ws_just_once)
                openOnceBtn.visibility = if (effStrict) GONE else VISIBLE
                neverAutoPauseBtn.visibility = GONE
                breathDurationMs = if (effStrict) 3200L else 2200L
            }
        }
        if (!dailyUsageSummary.isNullOrBlank()) {
            usageBadgeView.text = dailyUsageSummary
            usageBadgeView.visibility = VISIBLE
        } else {
            usageBadgeView.visibility = GONE
        }
        stayFocusedBtn.text = context.getString(R.string.ws_stay_focused)
        open5mBtn.text = context.getString(R.string.ws_open_5m)
        open15mBtn.text = context.getString(R.string.ws_open_15m)
        breathTrack.visibility = VISIBLE
        iconView.visibility = VISIBLE
        overlayHintBtn.visibility = if (Settings.canDrawOverlays(context)) GONE else VISIBLE
        iconPipeline.bind(iconView, entry, dp(58))

        closing = false
        scrim.isClickable = true
        breathFill.layoutParams = breathFill.layoutParams.apply { width = 0 }
        breathFill.requestLayout()
        visibility = VISIBLE
        alpha = 0f
        card.scaleX = 0.88f
        card.scaleY = 0.88f
        card.translationX = 0f
        setActionsReady(false)

        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY)
        SpringPhysics.animate(
            card,
            DynamicAnimation.SCALE_Y,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY,
            onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
        )

        breathAnimator?.cancel()
        breathAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = breathDurationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val frac = anim.animatedValue as Float
                val w = breathTrack.width
                if (w > 0) {
                    breathFill.layoutParams = breathFill.layoutParams.apply {
                        width = (w * frac).roundToInt().coerceAtLeast(1)
                    }
                    breathFill.requestLayout()
                }
                if (frac >= 0.85f && !open5mBtn.isEnabled) {
                    setActionsReady(true)
                }
            }
            start()
        }
    }

    fun openTimeUp(
        entry: AppEntry?,
        appLabel: String,
        durationMinutes: Int,
        iconPipeline: IconPipeline
    ) {
        PlatformCapabilities.requestHighRefreshRate(this)
        breathAnimator?.cancel()
        breathAnimator = null
        pendingEntry = entry
        pendingAnchor = null
        thirdButtonActsAsIgnoreToday = false
        badgeView.text = "MINDFUL CHECK-IN"
        badgeView.visibility = VISIBLE
        titleView.text = "${durationMinutes}m up in $appLabel"
        subtitleView.text = context.getString(R.string.ws_nice_job_pausing_ready_to_stay_on_home_or_ex)
        stayFocusedBtn.text = context.getString(R.string.ws_stay_on_home)
        open5mBtn.text = context.getString(R.string.ws_str_5_min)
        open15mBtn.text = context.getString(R.string.ws_str_15_min)
        openOnceBtn.visibility = GONE
        neverAutoPauseBtn.visibility = GONE
        usageBadgeView.visibility = GONE
        breathTrack.visibility = GONE
        overlayHintBtn.visibility = GONE
        if (entry != null) {
            iconView.visibility = VISIBLE
            iconPipeline.bind(iconView, entry, dp(58))
        } else {
            iconView.visibility = GONE
        }

        closing = false
        scrim.isClickable = true
        visibility = VISIBLE
        alpha = 0f
        card.scaleX = 0.88f
        card.scaleY = 0.88f
        card.translationX = 0f
        setActionsReady(entry != null)

        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY)
        SpringPhysics.animate(
            card,
            DynamicAnimation.SCALE_Y,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY,
            onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
        )
    }

    internal fun setActionsReady(ready: Boolean) {
        val alphaVal = if (ready) 1f else 0.42f
        listOf(open5mBtn, open15mBtn, openOnceBtn, neverAutoPauseBtn).forEach { btn ->
            btn.isEnabled = ready
            btn.alpha = alphaVal
        }
    }

    private fun proceed(graceMinutes: Int) {
        val entry = pendingEntry ?: return
        val anchor = pendingAnchor
        OrbitUi.haptic(this, HapticPreset.TAP)
        close {
            onProceedLaunch?.invoke(entry, anchor, graceMinutes)
        }
    }

    private fun ignoreToday() {
        val entry = pendingEntry ?: return
        val anchor = pendingAnchor
        OrbitUi.haptic(this, HapticPreset.TAP)
        close {
            onIgnoreToday?.invoke(entry, anchor)
        }
    }

    private fun neverAutoPause() {
        val entry = pendingEntry ?: return
        val anchor = pendingAnchor
        OrbitUi.haptic(this, HapticPreset.TAP)
        close {
            onNeverAutoPause?.invoke(entry, anchor)
        }
    }

    fun close(afterClose: (() -> Unit)? = null) {
        if (visibility != VISIBLE || closing) return
        closing = true
        scrim.isClickable = false
        PlatformCapabilities.requestHighRefreshRate(this)
        breathAnimator?.cancel()
        breathAnimator = null
        pendingEntry = null
        pendingAnchor = null

        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 0.9f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 0.9f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            0f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            onUpdate = { v -> if (closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) },
            onEnd = { canceled ->
                PlatformCapabilities.clearRefreshRateHint(this)
                if (!canceled && closing) {
                    closing = false
                    visibility = GONE
                    alpha = 1f
                    card.scaleX = 1f
                    card.scaleY = 1f
                    card.translationX = 0f
                    onBlurProgress?.invoke(0f)
                    onClosed?.invoke()
                    afterClose?.invoke()
                }
            }
        )
    }

    fun finishCloseImmediate() {
        if (!closing) return
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
        PlatformCapabilities.clearRefreshRateHint(this)
        closing = false
        visibility = GONE
        alpha = 1f
        card.scaleX = 1f
        card.scaleY = 1f
        card.translationX = 0f
        onBlurProgress?.invoke(0f)
        onClosed?.invoke()
    }

    fun onPredictiveBackStart() {
        if (!isOpen) return
        PlatformCapabilities.requestHighRefreshRate(this)
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
    }

    fun onPredictiveBackProgress(progress: Float, fromLeftEdge: Boolean) {
        if (!isOpen) return
        val p = progress.coerceIn(0f, 1f)
        val scale = 1f - 0.12f * p
        val dir = if (fromLeftEdge) 1f else -1f
        card.scaleX = scale
        card.scaleY = scale
        card.translationX = dir * dp(24) * p
        val nextAlpha = (1f - 0.38f * p).coerceIn(0.4f, 1f)
        alpha = nextAlpha
        onBlurProgress?.invoke(nextAlpha)
    }

    fun onPredictiveBackCancel() {
        if (!isOpen) return
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            card,
            DynamicAnimation.TRANSLATION_X,
            0f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
        )
    }

}
