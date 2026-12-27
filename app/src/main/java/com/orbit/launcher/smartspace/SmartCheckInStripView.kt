package com.orbit.launcher.smartspace

import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SpringPhysics

/**
 * Whisper-quiet, single-line frosted Smart Check-In strip placed right below Smartspace.
 *
 * - Collapses completely to [GONE] (0dp) whenever no high-confidence prompt or Undo banner is active.
 * - Enforces full 48dp × 48dp minimum touch targets on Yes / No / Undo controls via expanded
 *   clickable wrappers around compact visual chips.
 * - Adapts automatically to OrbitPalette (all 6 accent modes, Light/Dark, wallpaper contrast),
 *   RTL layouts, 1.5x font scale, and narrow 320dp viewports.
 */
class SmartCheckInStripView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val pillRow = LinearLayout(context)
    private val iconView = ImageView(context)
    private val promptText = TextView(context)

    private val yesWrap = FrameLayout(context)
    private val yesChip = TextView(context)
    private val noWrap = FrameLayout(context)
    private val noChip = TextView(context)
    private val undoWrap = FrameLayout(context)
    private val undoChip = TextView(context)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var currentPrompt: SmartCheckInPrompt? = null
    private var activeUndoMessage: String? = null
    private var activeUndoAction: (() -> Unit)? = null
    private var activeUndoExpireAction: (() -> Unit)? = null
    private val undoTimeoutRunnable = Runnable {
        val onExpire = activeUndoExpireAction
        clearUndoInternal(notifyChanged = true)
        onExpire?.invoke()
    }

    var onYesClick: ((SmartCheckInPrompt) -> Unit)? = null
    var onNoClick: ((SmartCheckInPrompt) -> Unit)? = null
    var onVisibilityStateChanged: (() -> Unit)? = null

    init {
        tag = "smart_check_in_strip"
        clipChildren = false
        clipToPadding = false
        visibility = GONE

        pillRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44)
            setPadding(dp(12), dp(2), dp(4), dp(2))
            clipChildren = false
            clipToPadding = false
        }

        iconView.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pillRow.addView(
            iconView,
            LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(8)
            }
        )

        promptText.apply {
            textSize = 13f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlignment = TEXT_ALIGNMENT_VIEW_START
            setLineSpacing(0f, 1.05f)
        }
        pillRow.addView(
            promptText,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
        )

        yesChip.apply {
            text = context.getString(R.string.ws_yes)
            textSize = 12.5f
            maxLines = 1
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            isDuplicateParentStateEnabled = true
        }
        yesWrap.apply {
            tag = "smart_check_in_yes"
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            addView(yesChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            setOnClickListener {
                val prompt = currentPrompt ?: return@setOnClickListener
                OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                onYesClick?.invoke(prompt)
            }
        }
        pillRow.addView(yesWrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        noChip.apply {
            text = context.getString(R.string.ws_no)
            textSize = 12.5f
            maxLines = 1
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(11), dp(5), dp(11), dp(5))
            isDuplicateParentStateEnabled = true
        }
        noWrap.apply {
            tag = "smart_check_in_no"
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            addView(noChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            setOnClickListener {
                val prompt = currentPrompt ?: return@setOnClickListener
                OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                onNoClick?.invoke(prompt)
            }
        }
        pillRow.addView(noWrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        undoChip.apply {
            text = context.getString(R.string.ws_undo)
            textSize = 12.5f
            maxLines = 1
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            isDuplicateParentStateEnabled = true
        }
        undoWrap.apply {
            tag = "smart_check_in_undo"
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            visibility = GONE
            contentDescription = context.getString(R.string.ws_undo_last_smart_check_in_action)
            addView(undoChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            setOnClickListener {
                val undo = activeUndoAction ?: return@setOnClickListener
                OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                clearUndoInternal(notifyChanged = false)
                undo.invoke()
                renderState(animateReveal = false)
                onVisibilityStateChanged?.invoke()
            }
        }
        pillRow.addView(undoWrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        addView(pillRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        applyPalette(palette)
    }

    fun hasActiveContent(): Boolean = currentPrompt != null || activeUndoMessage != null

    fun currentPrompt(): SmartCheckInPrompt? = currentPrompt

    fun submitPrompt(prompt: SmartCheckInPrompt?) {
        val wasActive = hasActiveContent()
        val prevId = currentPrompt?.id
        currentPrompt = prompt
        renderState(animateReveal = !wasActive && hasActiveContent())
        if (wasActive != hasActiveContent() || prevId != prompt?.id) {
            onVisibilityStateChanged?.invoke()
        }
    }

    /**
     * Temporarily displays a 5-second Undo pill in place of the check-in strip after a destructive
     * "Yes" resolution (e.g. clearing a parked car or completing a pinned task).
     */
    fun showUndoBanner(
        message: String,
        durationMs: Long = 5_000L,
        onUndo: () -> Unit,
        onExpiredWithoutUndo: (() -> Unit)? = null
    ) {
        val prevExpire = activeUndoExpireAction
        mainHandler.removeCallbacks(undoTimeoutRunnable)
        if (prevExpire != null && activeUndoMessage != null) {
            // Flush any previous pending expiration before replacing it
            activeUndoExpireAction = null
            prevExpire.invoke()
        }
        val wasActive = hasActiveContent()
        activeUndoMessage = message
        activeUndoAction = onUndo
        activeUndoExpireAction = onExpiredWithoutUndo
        renderState(animateReveal = !wasActive)
        mainHandler.postDelayed(undoTimeoutRunnable, durationMs.coerceAtLeast(1_000L))
        onVisibilityStateChanged?.invoke()
    }

    /**
     * Dismisses any active Undo banner immediately (e.g. on Activity onStop), firing its
     * expiration callback so deferred cleanup cannot leak.
     */
    fun flushPendingUndoOnStop() {
        val onExpire = activeUndoExpireAction
        if (activeUndoMessage != null || onExpire != null) {
            clearUndoInternal(notifyChanged = true)
            onExpire?.invoke()
        }
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val bgAlpha = if (palette.isNightMode) 0xD2 else 0xEC
        val bgColor = (bgAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val strokeAlpha = if (palette.isNightMode) 0x42 else 0x30
        val strokeColor = (strokeAlpha shl 24) or (palette.outlineVariant and 0x00FFFFFF)

        pillRow.background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(bgColor)
            setStroke(dp(1), strokeColor)
        }

        iconView.setColorFilter(palette.primary)
        promptText.setTextColor(palette.onSurface)

        yesChip.background = OrbitUi.rippleCard(palette.primaryContainer, dp(14).toFloat(), palette)
        yesChip.setTextColor(palette.onPrimaryContainer)

        val noAlpha = if (palette.isNightMode) 0x8A else 0xB8
        val noBg = (noAlpha shl 24) or (palette.surfaceContainerHighest and 0x00FFFFFF)
        noChip.background = OrbitUi.rippleCard(noBg, dp(14).toFloat(), palette)
        noChip.setTextColor(palette.onSurfaceVariant)

        undoChip.background = OrbitUi.rippleCard(palette.primaryContainer, dp(14).toFloat(), palette)
        undoChip.setTextColor(palette.onPrimaryContainer)
    }

    private fun clearUndoInternal(notifyChanged: Boolean) {
        mainHandler.removeCallbacks(undoTimeoutRunnable)
        activeUndoMessage = null
        activeUndoAction = null
        activeUndoExpireAction = null
        renderState(animateReveal = false)
        if (notifyChanged) {
            onVisibilityStateChanged?.invoke()
        }
    }

    private fun renderState(animateReveal: Boolean) {
        val undoMsg = activeUndoMessage
        if (undoMsg != null) {
            iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
            iconView.setColorFilter(palette.primary)
            promptText.text = undoMsg
            yesWrap.visibility = GONE
            noWrap.visibility = GONE
            undoWrap.visibility = VISIBLE
            if (visibility != VISIBLE) {
                visibility = VISIBLE
            }
            if (animateReveal) {
                animateEntrance()
            } else {
                alpha = 1f
                translationY = 0f
            }
            return
        }

        val prompt = currentPrompt
        if (prompt == null) {
            yesWrap.visibility = GONE
            noWrap.visibility = GONE
            undoWrap.visibility = GONE
            visibility = GONE
            alpha = 1f
            translationY = 0f
            return
        }

        val iconRes = when (prompt.kind) {
            SmartCheckInKind.EXPIRED_PARKING_METER -> R.drawable.ic_timer
            SmartCheckInKind.STALE_PARKED_CAR -> R.drawable.ic_ride
            SmartCheckInKind.HANGING_NOTIFICATION -> R.drawable.ic_sparkle
            SmartCheckInKind.STALE_PINNED_NOTE -> R.drawable.ic_note
            SmartCheckInKind.LATE_NIGHT_WORK_FOCUS -> R.drawable.ic_shield
        }
        iconView.setImageDrawable(ContextCompat.getDrawable(context, iconRes))
        iconView.setColorFilter(palette.primary)
        promptText.text = prompt.promptText
        yesWrap.contentDescription = prompt.yesContentDesc
        noWrap.contentDescription = prompt.noContentDesc
        yesWrap.visibility = VISIBLE
        noWrap.visibility = VISIBLE
        undoWrap.visibility = GONE

        val wasGone = visibility != VISIBLE
        visibility = VISIBLE
        if (animateReveal && wasGone) {
            animateEntrance()
        } else {
            alpha = 1f
            translationY = 0f
        }
    }

    private fun animateEntrance() {
        alpha = 0f
        translationY = -dp(6).toFloat()
        animate().alpha(1f).setDuration(180L).start()
        SpringPhysics.animate(
            this,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        mainHandler.removeCallbacks(undoTimeoutRunnable)
    }

}
