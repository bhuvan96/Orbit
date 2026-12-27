package com.orbit.launcher.smartspace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.LinearLayout
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.core.LiveProgressInfo
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.ui.dp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Horizontal swipeable Smartspace pill container with velocity-aware snapping and spring settle.
 */
internal class SwipeablePillLayout(
    context: Context,
    private val touchSlop: Int,
    private val cardCountProvider: () -> Int,
    private val onCycleCard: (delta: Int, fromDrag: Boolean) -> Unit
) : LinearLayout(context) {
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
        if (cardCountProvider() <= 1) return false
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
        if (cardCountProvider() <= 1) return super.onTouchEvent(event)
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
                        onCycleCard(if (dx < 0f) +1 else -1, true)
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
internal class LiveProgressBarView(context: Context) : View(context) {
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
