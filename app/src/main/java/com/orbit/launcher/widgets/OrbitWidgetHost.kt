package com.orbit.launcher.widgets

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.RemoteViews
import kotlin.math.abs

class OrbitWidgetHost(context: Context, hostId: Int = HOST_ID) : AppWidgetHost(context, hostId) {

    override fun onCreateView(
        context: Context,
        appWidgetId: Int,
        appWidget: AppWidgetProviderInfo?
    ): AppWidgetHostView = OrbitWidgetHostView(context.applicationContext)

    companion object {
        const val HOST_ID = 0x0B17
    }
}

/**
 * Android 17-safe AppWidgetHostView:
 * - Never consumes ACTION_DOWN or hijacks normal widget taps.
 * - Uses a delayed long-press check cancelled by movement > touchSlop.
 * - Re-asserts M3 expressive 24dp corner clipping after RemoteViews updates.
 */
class OrbitWidgetHostView(context: Context) : AppWidgetHostView(context) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cornerRadiusPx = 24f * resources.displayMetrics.density

    private var downX = 0f
    private var downY = 0f
    private var longPressFired = false
    private var longPressScheduled = false

    var onWidgetLongPress: (() -> Unit)? = null

    private val longPressRunnable = Runnable {
        val scheduled = longPressScheduled
        longPressScheduled = false
        if (scheduled && isAttachedToWindow && hasWindowFocus() && onWidgetLongPress != null) {
            longPressFired = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onWidgetLongPress?.invoke()
        }
    }

    private val roundedOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
        }
    }

    init {
        setPadding(0, 0, 0, 0)
        outlineProvider = roundedOutline
        clipToOutline = true
    }

    override fun updateAppWidget(remoteViews: RemoteViews?) {
        super.updateAppWidget(remoteViews)
        // Re-assert corner clip after API 31+ framework RemoteViews application
        post {
            outlineProvider = roundedOutline
            clipToOutline = true
            invalidateOutline()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressFired = false
                downX = ev.rawX
                downY = ev.rawY
                cancelPendingLongPress()
                if (onWidgetLongPress != null) {
                    longPressScheduled = true
                    mainHandler.postDelayed(
                        longPressRunnable,
                        ViewConfiguration.getLongPressTimeout().toLong() + 80L
                    )
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (longPressScheduled &&
                    (abs(ev.rawX - downX) > touchSlop * 0.55f || abs(ev.rawY - downY) > touchSlop * 0.55f)
                ) {
                    cancelPendingLongPress()
                }
            }

            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelPendingLongPress()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        return when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> false
            MotionEvent.ACTION_MOVE -> longPressFired
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val intercept = longPressFired
                longPressFired = false
                intercept
            }
            else -> false
        }
    }

    override fun onDetachedFromWindow() {
        cancelPendingLongPress()
        super.onDetachedFromWindow()
    }

    fun cancelLongPressCheck() {
        cancelPendingLongPress()
    }

    private fun cancelPendingLongPress() {
        if (longPressScheduled) {
            mainHandler.removeCallbacks(longPressRunnable)
            longPressScheduled = false
        }
    }

    fun canScrollVerticallyInDirection(dy: Int): Boolean {
        return hasVerticallyScrollableDescendant(this, -dy)
    }

    private fun hasVerticallyScrollableDescendant(view: View, scrollDirection: Int): Boolean {
        if (view !== this && view.canScrollVertically(scrollDirection)) {
            return true
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (hasVerticallyScrollableDescendant(view.getChildAt(i), scrollDirection)) {
                    return true
                }
            }
        }
        return false
    }
}
