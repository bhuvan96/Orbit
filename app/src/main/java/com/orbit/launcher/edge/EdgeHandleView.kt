package com.orbit.launcher.edge

import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.PhoneMetricsEngine
import com.orbit.launcher.core.SpringPhysics
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Slim translucent overlay edge pill (`18dp` touch target wrapping a `4dp` visual pill)
 * anchored to the right or left screen edge.
 *
 * Registers bounded (`<= 200dp`) system gesture exclusion strictly on its own bounding box
 * so Android's native Back gesture keeps working smoothly everywhere else along the screen edge.
 */
class EdgeFlickHandleView(
    context: Context,
    private val onTrigger: () -> Unit,
    private val onCmdTab: () -> Unit = {}
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val minFlickPx = dp(22).toFloat()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val pillView = View(context)
    private val pillBg = GradientDrawable().apply {
        cornerRadius = dp(999).toFloat()
    }

    private var currentSide: EdgeSide = EdgeSide.RIGHT
    private var restingAlpha: Float = 0.52f
    private var cmdTabEnabled: Boolean = true
    private var lastAppliedFillColor: Int = 0
    private var lastAppliedStrokeColor: Int = 0
    private var hasAppliedVisuals: Boolean = false
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var movedBeyondSlop: Boolean = false
    private var triggered: Boolean = false

    private val restorePulseRunnable = Runnable {
        if (isAttachedToWindow) {
            resetPillTransform(animate = true)
        }
    }

    init {
        isClickable = true
        isFocusable = false
        clipChildren = false
        clipToPadding = false
        pillView.background = pillBg
        addView(
            pillView,
            LayoutParams(dp(4), LayoutParams.MATCH_PARENT, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
                marginEnd = dp(2)
            }
        )
    }

    private var curvedEdgeInsetDp: Int = 0

    fun applyVisuals(
        palette: OrbitPalette,
        side: EdgeSide,
        opacityPercent: Int,
        cmdTabEnabled: Boolean = true,
        curvedEdgeInsetDp: Int = 0
    ) {
        val nextAlpha = (EdgeFlickPolicy.clampOpacityPercent(opacityPercent) / 100f).coerceIn(0.20f, 0.92f)
        val fillBase = blendColors(palette.onSurface, palette.primary, 0.35f)
        val fillColor = (0xE8 shl 24) or (fillBase and 0x00FFFFFF)
        val strokeBase = if (palette.isNightMode) palette.outlineVariant else palette.surface
        val strokeColor = (0x70 shl 24) or (strokeBase and 0x00FFFFFF)
        val safeInsetDp = curvedEdgeInsetDp.coerceIn(0, 8)

        if (hasAppliedVisuals &&
            currentSide == side &&
            restingAlpha == nextAlpha &&
            this.cmdTabEnabled == cmdTabEnabled &&
            this.curvedEdgeInsetDp == safeInsetDp &&
            lastAppliedFillColor == fillColor &&
            lastAppliedStrokeColor == strokeColor
        ) {
            return
        }

        hasAppliedVisuals = true
        currentSide = side
        this.cmdTabEnabled = cmdTabEnabled
        this.curvedEdgeInsetDp = safeInsetDp
        restingAlpha = nextAlpha
        lastAppliedFillColor = fillColor
        lastAppliedStrokeColor = strokeColor

        pillBg.setColor(fillColor)
        pillBg.setStroke(dp(1), strokeColor)

        val lp = pillView.layoutParams as LayoutParams
        val desiredGravity = (if (side == EdgeSide.RIGHT) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
        val edgeMarginPx = dp(2 + safeInsetDp)
        val desiredEnd = if (side == EdgeSide.RIGHT) edgeMarginPx else 0
        val desiredStart = if (side == EdgeSide.LEFT) edgeMarginPx else 0
        if (lp.gravity != desiredGravity || lp.marginEnd != desiredEnd || lp.marginStart != desiredStart) {
            lp.gravity = desiredGravity
            lp.marginEnd = desiredEnd
            lp.marginStart = desiredStart
            pillView.layoutParams = lp
        }
        pillView.alpha = restingAlpha
        updateGestureExclusion()
    }

    fun pulseHighlight() {
        mainHandler.removeCallbacks(restorePulseRunnable)
        SpringPhysics.animate(
            pillView,
            DynamicAnimation.SCALE_X,
            1.8f,
            dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY,
            stiffness = SpringForce.STIFFNESS_HIGH
        )
        SpringPhysics.animate(
            pillView,
            DynamicAnimation.ALPHA,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_HIGH
        )
        mainHandler.postDelayed(restorePulseRunnable, 450L)
    }

    private var lastExclusionRect: Rect? = null

    /**
     * Re-applies bounded system gesture exclusion (clamped strictly <= 200dp per Android's cap)
     * whenever the handle's vertical position, height, or side changes.
     */
    fun updateGestureExclusion() {
        if (width <= 0 || height <= 0) return
        val clampedH = PhoneMetricsEngine.clampGestureExclusionHeightPx(height, density)
        val topOffset = ((height - clampedH) / 2).coerceAtLeast(0)
        val nextRect = Rect(0, topOffset, width, topOffset + clampedH)
        if (nextRect == lastExclusionRect) return
        lastExclusionRect = nextRect
        ViewCompat.setSystemGestureExclusionRects(this, listOf(nextRect))
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == View.GONE || visibility == View.INVISIBLE) {
            mainHandler.removeCallbacks(restorePulseRunnable)
            SpringPhysics.cancel(pillView, DynamicAnimation.SCALE_X)
            SpringPhysics.cancel(pillView, DynamicAnimation.ALPHA)
            SpringPhysics.cancel(pillView, DynamicAnimation.TRANSLATION_X)
            SpringPhysics.cancel(pillView, DynamicAnimation.TRANSLATION_Y)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            updateGestureExclusion()
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (width > 0 && height > 0) {
            updateGestureExclusion()
        }
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(restorePulseRunnable)
        lastExclusionRect = null
        SpringPhysics.cancel(pillView, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(pillView, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(pillView, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(pillView, DynamicAnimation.TRANSLATION_Y)
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mainHandler.removeCallbacks(restorePulseRunnable)
                downX = event.rawX
                downY = event.rawY
                movedBeyondSlop = false
                triggered = false
                OrbitUi.haptic(this, HapticPreset.TICK)
                SpringPhysics.animate(
                    pillView,
                    DynamicAnimation.SCALE_X,
                    1.45f,
                    stiffness = SpringForce.STIFFNESS_HIGH
                )
                SpringPhysics.animate(
                    pillView,
                    DynamicAnimation.ALPHA,
                    1f,
                    stiffness = SpringForce.STIFFNESS_HIGH
                )
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (triggered) return true
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                    movedBeyondSlop = true
                }
                val maxShift = dp(6).toFloat()
                pillView.translationX = when (currentSide) {
                    EdgeSide.RIGHT -> (dx * 0.35f).coerceIn(-maxShift, 0f)
                    EdgeSide.LEFT -> (dx * 0.35f).coerceIn(0f, maxShift)
                }
                pillView.translationY = if (cmdTabEnabled) {
                    (dy * 0.30f).coerceIn(-dp(12).toFloat(), dp(6).toFloat())
                } else {
                    0f
                }
                when (
                    EdgeFlickPolicy.classifyHandleSwipe(
                        side = currentSide,
                        dxPx = dx,
                        dyPx = dy,
                        minFlickPx = minFlickPx,
                        cmdTabEnabled = cmdTabEnabled
                    )
                ) {
                    EdgeHandleGesture.CMD_TAB_PREVIOUS -> {
                        triggered = true
                        OrbitUi.haptic(this, HapticPreset.CONFIRM)
                        resetPillTransform(animate = true)
                        onCmdTab()
                    }
                    EdgeHandleGesture.OPEN_PANEL -> {
                        triggered = true
                        OrbitUi.haptic(this, HapticPreset.CONFIRM)
                        resetPillTransform(animate = true)
                        onTrigger()
                    }
                    EdgeHandleGesture.NONE -> Unit
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                val shouldOpenOnTap = !triggered && !movedBeyondSlop
                val fallbackGesture = if (!triggered && movedBeyondSlop) {
                    EdgeFlickPolicy.classifyHandleSwipe(
                        side = currentSide,
                        dxPx = dx,
                        dyPx = dy,
                        minFlickPx = minFlickPx * 0.72f,
                        cmdTabEnabled = cmdTabEnabled
                    )
                } else {
                    EdgeHandleGesture.NONE
                }
                resetPillTransform(animate = true)
                when {
                    shouldOpenOnTap -> {
                        OrbitUi.haptic(this, HapticPreset.TICK)
                        onTrigger()
                    }
                    fallbackGesture == EdgeHandleGesture.CMD_TAB_PREVIOUS -> {
                        OrbitUi.haptic(this, HapticPreset.CONFIRM)
                        onCmdTab()
                    }
                    fallbackGesture == EdgeHandleGesture.OPEN_PANEL -> {
                        OrbitUi.haptic(this, HapticPreset.CONFIRM)
                        onTrigger()
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                resetPillTransform(animate = true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun resetPillTransform(animate: Boolean) {
        if (!animate) {
            SpringPhysics.cancel(pillView, DynamicAnimation.TRANSLATION_X)
            SpringPhysics.cancel(pillView, DynamicAnimation.TRANSLATION_Y)
            SpringPhysics.cancel(pillView, DynamicAnimation.SCALE_X)
            SpringPhysics.cancel(pillView, DynamicAnimation.ALPHA)
            pillView.translationX = 0f
            pillView.translationY = 0f
            pillView.scaleX = 1f
            pillView.alpha = restingAlpha
            return
        }
        SpringPhysics.animate(
            pillView,
            DynamicAnimation.TRANSLATION_X,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_HIGH
        )
        SpringPhysics.animate(
            pillView,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_HIGH
        )
        SpringPhysics.animate(
            pillView,
            DynamicAnimation.SCALE_X,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        SpringPhysics.animate(
            pillView,
            DynamicAnimation.ALPHA,
            restingAlpha,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
    }


    private fun blendColors(a: Int, b: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val r = (Color.red(a) * inv + Color.red(b) * ratio).roundToInt().coerceIn(0, 255)
        val g = (Color.green(a) * inv + Color.green(b) * ratio).roundToInt().coerceIn(0, 255)
        val bl = (Color.blue(a) * inv + Color.blue(b) * ratio).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, bl)
    }
}
