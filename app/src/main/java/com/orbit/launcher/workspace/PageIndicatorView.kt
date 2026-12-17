package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure JVM-testable coordinate math for iOS-style page indicator touch scrubbing and tap stepping.
 */
object PageIndicatorScrubMath {
    fun touchXToPageFloat(
        localX: Float,
        trackStartX: Float,
        trackEndX: Float,
        pageCount: Int
    ): Float {
        if (pageCount <= 1) return 0f
        val span = (trackEndX - trackStartX).coerceAtLeast(1f)
        val fraction = ((localX - trackStartX) / span).coerceIn(0f, 1f)
        return fraction * (pageCount - 1)
    }

    fun touchXToPageIndex(
        localX: Float,
        trackStartX: Float,
        trackEndX: Float,
        pageCount: Int
    ): Int = touchXToPageFloat(localX, trackStartX, trackEndX, pageCount)
        .roundToInt()
        .coerceIn(0, (pageCount - 1).coerceAtLeast(0))

    fun resolveTapTarget(
        localX: Float,
        trackStartX: Float,
        trackEndX: Float,
        pageCount: Int,
        currentIndex: Int
    ): Int {
        if (pageCount <= 1) return 0
        val safeCur = currentIndex.coerceIn(0, pageCount - 1)
        val direct = touchXToPageIndex(localX, trackStartX, trackEndX, pageCount)
        if (direct != safeCur) return direct
        val midX = (trackStartX + trackEndX) * 0.5f
        return if (localX >= midX) {
            (safeCur + 1).coerceAtMost(pageCount - 1)
        } else {
            (safeCur - 1).coerceAtLeast(0)
        }
    }
}

/**
 * Compact horizontal page indicator pill shown above the persistent Dock and Edit Mode bar
 * whenever Orbit has more than one Home screen.
 * Supports iOS-style continuous touch-and-slide scrubbing across screens with haptic ticks,
 * frosted capsule expansion, and single-tap page stepping.
 */
class PageIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val pillContainer = LinearLayout(context)
    private val dotViews = ArrayList<View>(6)
    private val dotDrawables = ArrayList<GradientDrawable>(6)
    private val pillBgDrawable = GradientDrawable()

    private var pageCount = 1
    private var selectedIndex = 0
    private var palette: OrbitPalette = OrbitTheme.resolve(context)

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val mainHandler = Handler(Looper.getMainLooper())
    private var downX = 0f
    private var downY = 0f
    private var scrubbing = false
    private var lastScrubIndex = 0
    private var pointerActive = false

    private val enterScrubRunnable = Runnable {
        if (pointerActive && !scrubbing && pageCount > 1) {
            beginScrub(downX)
        }
    }

    var onPageSelected: ((Int) -> Unit)? = null
    var onScrubStart: (() -> Unit)? = null
    var onScrubProgress: ((pageFloat: Float, nearestPage: Int) -> Unit)? = null
    var onScrubEnd: ((targetPage: Int) -> Unit)? = null

    init {
        clipChildren = false
        clipToPadding = false
        minimumHeight = dp(34)
        visibility = GONE
        isClickable = true
        isFocusable = true
        contentDescription = "Home screen pages"

        pillContainer.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = pillBgDrawable
        }
        addView(
            pillContainer,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
        applyPillStyle(activeScrub = false)
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        applyPillStyle(activeScrub = scrubbing)
        updateDotVisuals()
    }

    fun setState(count: Int, selected: Int) {
        val safeCount = count.coerceAtLeast(1)
        val safeSel = selected.coerceIn(0, safeCount - 1)
        val countChanged = safeCount != pageCount
        if (!countChanged && safeSel == selectedIndex) return
        pageCount = safeCount
        selectedIndex = safeSel
        if (countChanged) {
            rebuildDots()
        } else {
            updateDotVisuals()
        }
    }

    private fun applyPillStyle(activeScrub: Boolean) {
        pillBgDrawable.cornerRadius = dp(16).toFloat()
        if (activeScrub) {
            val fillAlpha = if (palette.isNightMode) 0xCC else 0xE6
            val strokeAlpha = if (palette.isNightMode) 0x48 else 0x36
            pillBgDrawable.setColor((fillAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            pillBgDrawable.setStroke(dp(1), (strokeAlpha shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        } else {
            val fillAlpha = if (palette.isNightMode) 0x3A else 0x46
            pillBgDrawable.setColor((fillAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            pillBgDrawable.setStroke(0, Color.TRANSPARENT)
        }
    }

    private fun rebuildDots() {
        if (pageCount <= 1) {
            cancelActiveScrub(notifyEnd = false)
            visibility = GONE
            pillContainer.removeAllViews()
            dotViews.clear()
            dotDrawables.clear()
            return
        }
        visibility = VISIBLE
        pillContainer.removeAllViews()
        dotViews.clear()
        dotDrawables.clear()

        for (i in 0 until pageCount) {
            val drawable = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
            }
            val dot = View(context).apply {
                background = drawable
                isClickable = false
                isFocusable = false
            }
            val lp = LinearLayout.LayoutParams(
                if (i == selectedIndex) dp(18) else dp(6),
                dp(6)
            ).apply {
                if (i > 0) marginStart = dp(8)
            }
            pillContainer.addView(dot, lp)
            dotViews += dot
            dotDrawables += drawable
        }
        updateDotVisuals()
    }

    private fun updateDotVisuals() {
        if (dotViews.isEmpty()) return
        val activeColor = if (scrubbing) {
            palette.primary
        } else if (palette.isDarkWallpaperText) {
            palette.primary
        } else {
            Color.WHITE
        }
        val inactiveColor = if (palette.isDarkWallpaperText || scrubbing) {
            (0x5A shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF)
        } else {
            0x66FFFFFF
        }

        for (i in dotViews.indices) {
            val isCurrent = i == selectedIndex
            dotDrawables[i].setColor(if (isCurrent) activeColor else inactiveColor)
            val lp = dotViews[i].layoutParams as LinearLayout.LayoutParams
            val desiredW = if (isCurrent) dp(18) else dp(6)
            if (lp.width != desiredW) {
                lp.width = desiredW
                dotViews[i].layoutParams = lp
            }
        }
    }

    private fun trackBounds(): Pair<Float, Float> {
        val left = (pillContainer.left + pillContainer.paddingLeft).toFloat()
        val right = (pillContainer.right - pillContainer.paddingRight).toFloat()
        return if (right > left + 4f) {
            left to right
        } else {
            val fallbackPad = dp(24).toFloat()
            fallbackPad to (width - fallbackPad).coerceAtLeast(fallbackPad + 1f)
        }
    }

    private fun isPointNearPill(x: Float, y: Float): Boolean {
        val slopX = dp(24).toFloat()
        val slopY = dp(12).toFloat()
        return x >= pillContainer.left - slopX &&
            x <= pillContainer.right + slopX &&
            y >= -slopY &&
            y <= height + slopY
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (pageCount <= 1 || visibility != VISIBLE) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!isPointNearPill(event.x, event.y)) return false
                pointerActive = true
                downX = event.x
                downY = event.y
                scrubbing = false
                lastScrubIndex = selectedIndex
                parent?.requestDisallowInterceptTouchEvent(true)
                mainHandler.removeCallbacks(enterScrubRunnable)
                mainHandler.postDelayed(enterScrubRunnable, SCRUB_HOLD_MS)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!pointerActive) return false
                val dx = event.x - downX
                val dy = event.y - downY
                if (!scrubbing) {
                    if (abs(dy) > touchSlop * 1.4f && abs(dy) > abs(dx) * 1.4f) {
                        // User is swiping vertically (e.g. opening App Drawer) — yield cleanly
                        mainHandler.removeCallbacks(enterScrubRunnable)
                        pointerActive = false
                        parent?.requestDisallowInterceptTouchEvent(false)
                        return false
                    }
                    if (abs(dx) >= touchSlop * 0.35f) {
                        mainHandler.removeCallbacks(enterScrubRunnable)
                        beginScrub(event.x)
                    } else {
                        return true
                    }
                }
                if (scrubbing) {
                    updateScrubAt(event.x)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!pointerActive) return false
                mainHandler.removeCallbacks(enterScrubRunnable)
                pointerActive = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (scrubbing) {
                    val (startX, endX) = trackBounds()
                    val finalIdx = PageIndicatorScrubMath.touchXToPageIndex(event.x, startX, endX, pageCount)
                    finishScrub(finalIdx)
                } else {
                    val (startX, endX) = trackBounds()
                    val tapTarget = PageIndicatorScrubMath.resolveTapTarget(
                        localX = event.x,
                        trackStartX = startX,
                        trackEndX = endX,
                        pageCount = pageCount,
                        currentIndex = selectedIndex
                    )
                    if (tapTarget != selectedIndex) {
                        OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                        selectedIndex = tapTarget
                        updateDotVisuals()
                        onPageSelected?.invoke(tapTarget)
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (!pointerActive && !scrubbing) return false
                cancelActiveScrub(notifyEnd = true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun beginScrub(initialX: Float) {
        scrubbing = true
        lastScrubIndex = selectedIndex
        applyPillStyle(activeScrub = true)
        updateDotVisuals()
        OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
        SpringPhysics.animate(
            pillContainer,
            DynamicAnimation.SCALE_X,
            1.08f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_HIGH
        )
        SpringPhysics.animate(
            pillContainer,
            DynamicAnimation.SCALE_Y,
            1.14f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_HIGH
        )
        onScrubStart?.invoke()
        updateScrubAt(initialX)
    }

    private fun updateScrubAt(x: Float) {
        val (startX, endX) = trackBounds()
        val pageFloat = PageIndicatorScrubMath.touchXToPageFloat(x, startX, endX, pageCount)
        val nearest = pageFloat.roundToInt().coerceIn(0, pageCount - 1)
        if (nearest != lastScrubIndex) {
            lastScrubIndex = nearest
            selectedIndex = nearest
            updateDotVisuals()
            OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
        }
        onScrubProgress?.invoke(pageFloat, nearest)
    }

    private fun finishScrub(targetPage: Int) {
        val safeTarget = targetPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        scrubbing = false
        selectedIndex = safeTarget
        applyPillStyle(activeScrub = false)
        updateDotVisuals()
        SpringPhysics.animate(
            pillContainer,
            DynamicAnimation.SCALE_X,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        SpringPhysics.animate(
            pillContainer,
            DynamicAnimation.SCALE_Y,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        onScrubEnd?.invoke(safeTarget)
    }

    private fun cancelActiveScrub(notifyEnd: Boolean) {
        mainHandler.removeCallbacks(enterScrubRunnable)
        pointerActive = false
        parent?.requestDisallowInterceptTouchEvent(false)
        if (!scrubbing) return
        scrubbing = false
        applyPillStyle(activeScrub = false)
        updateDotVisuals()
        SpringPhysics.resetTransforms(pillContainer)
        if (notifyEnd) {
            onScrubEnd?.invoke(selectedIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0)))
        }
    }

    override fun onDetachedFromWindow() {
        cancelActiveScrub(notifyEnd = true)
        super.onDetachedFromWindow()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val SCRUB_HOLD_MS = 110L
    }
}
