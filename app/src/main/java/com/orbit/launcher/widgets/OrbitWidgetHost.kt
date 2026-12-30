package com.orbit.launcher.widgets

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.AbsListView
import android.widget.AdapterViewAnimator
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.ScrollView
import androidx.core.view.ScrollingView
import com.orbit.launcher.ui.OrbitUi
import kotlin.math.abs

class OrbitWidgetHost(context: Context, hostId: Int = HOST_ID) : AppWidgetHost(context, hostId) {

    private val listenLock = Any()
    private var listenRefCount = 0

    fun acquireListening() {
        val shouldStart = synchronized(listenLock) {
            listenRefCount++ == 0
        }
        if (shouldStart) {
            runCatching { startListening() }
        }
    }

    fun releaseListening() {
        val shouldStop = synchronized(listenLock) {
            if (listenRefCount <= 0) {
                false
            } else {
                --listenRefCount == 0
            }
        }
        if (shouldStop) {
            runCatching { stopListening() }
        }
    }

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
    private var longPressArmed = false
    private var longPressFired = false
    private var longPressScheduled = false
    private var aligningRemoteChild = false

    var onWidgetLongPress: (() -> Unit)? = null
    var onWidgetLongPressArmed: ((rawX: Float, rawY: Float) -> Unit)? = null
    var onWidgetLongPressRelease: (() -> Unit)? = null
    var onWidgetDragAway: ((rawX: Float, rawY: Float) -> Boolean)? = null

    private val longPressRunnable = Runnable {
        val scheduled = longPressScheduled
        longPressScheduled = false
        if (scheduled && isAttachedToWindow && hasWindowFocus() &&
            (onWidgetLongPressArmed != null || onWidgetLongPress != null)
        ) {
            longPressFired = true
            OrbitUi.haptic(this, HapticFeedbackConstants.LONG_PRESS)
            if (onWidgetLongPressArmed != null) {
                longPressArmed = true
                onWidgetLongPressArmed?.invoke(downX, downY)
            } else {
                onWidgetLongPress?.invoke()
            }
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

    override fun setAppWidget(appWidgetId: Int, info: AppWidgetProviderInfo?) {
        super.setAppWidget(appWidgetId, info)
        setPadding(0, 0, 0, 0)
    }

    override fun updateAppWidget(remoteViews: RemoteViews?) {
        com.orbit.launcher.core.OrbitLog.runLogged("WidgetHost", "updateAppWidget") {
            super.updateAppWidget(remoteViews)
        }
        setPadding(0, 0, 0, 0)
        // Re-assert corner clip and zero framework default padding after API 31+ RemoteViews updates
        post {
            setPadding(0, 0, 0, 0)
            alignRemoteViewsChild()
            outlineProvider = roundedOutline
            clipToOutline = true
            invalidateOutline()
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        alignRemoteViewsChild()
    }

    private fun alignRemoteViewsChild() {
        if (aligningRemoteChild || childCount == 0 || width <= 0 || height <= 0) return
        val fullWidthTol = (8 * resources.displayMetrics.density).toInt()
        val wantGravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        val updates = ArrayList<Pair<View, FrameLayout.LayoutParams>>(2)
        var parent: ViewGroup = this
        for (depth in 0 until 3) {
            if (parent.childCount != 1) break
            val child = parent.getChildAt(0) ?: break
            val lp = child.layoutParams as? FrameLayout.LayoutParams
            val fullWidth = child.width > 0 && child.width >= width - fullWidthTol
            val partialHeight = child.height in (height / 2) until (height - 2)
            if (lp != null && fullWidth && (partialHeight || lp.height != ViewGroup.LayoutParams.MATCH_PARENT || lp.gravity != wantGravity)) {
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                lp.gravity = wantGravity
                updates += child to lp
            }
            parent = child as? ViewGroup ?: break
        }
        if (updates.isNotEmpty()) {
            aligningRemoteChild = true
            post {
                aligningRemoteChild = false
                for ((child, lp) in updates) {
                    if (child.isAttachedToWindow) child.layoutParams = lp
                }
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressArmed = false
                longPressFired = false
                downX = ev.rawX
                downY = ev.rawY
                cancelPendingLongPress()
                if (onWidgetLongPressArmed != null || onWidgetLongPress != null) {
                    longPressScheduled = true
                    mainHandler.postDelayed(longPressRunnable, 340L)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (longPressArmed) {
                    if (abs(ev.rawX - downX) > touchSlop * 0.45f || abs(ev.rawY - downY) > touchSlop * 0.45f) {
                        longPressArmed = false
                        val started = onWidgetDragAway?.invoke(ev.rawX, ev.rawY) == true
                        if (started) {
                            val cancel = MotionEvent.obtain(ev)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            return true
                        }
                    }
                    return true
                }
                if (longPressScheduled &&
                    (abs(ev.rawX - downX) > touchSlop * 0.55f || abs(ev.rawY - downY) > touchSlop * 0.55f)
                ) {
                    cancelPendingLongPress()
                }
            }

            MotionEvent.ACTION_UP -> {
                cancelPendingLongPress()
                if (longPressArmed) {
                    longPressArmed = false
                    onWidgetLongPressRelease?.invoke()
                    val cancel = MotionEvent.obtain(ev)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    return true
                }
            }

            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                longPressArmed = false
                cancelPendingLongPress()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        return when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> false
            MotionEvent.ACTION_MOVE -> longPressFired || longPressArmed
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val intercept = longPressFired || longPressArmed
                longPressFired = false
                longPressArmed = false
                intercept
            }
            else -> false
        }
    }

    override fun onDetachedFromWindow() {
        longPressArmed = false
        cancelPendingLongPress()
        super.onDetachedFromWindow()
    }

    fun cancelLongPressCheck() {
        longPressArmed = false
        cancelPendingLongPress()
    }

    fun clearCallbacks() {
        cancelLongPressCheck()
        onWidgetLongPress = null
        onWidgetLongPressArmed = null
        onWidgetLongPressRelease = null
        onWidgetDragAway = null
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

    fun canScrollVerticallyAt(xInHost: Float, yInHost: Float, dy: Int): Boolean {
        return hasVerticallyScrollableDescendantAt(this, xInHost, yInHost, -dy)
    }

    private fun isScrollableVerticalContainer(view: View): Boolean =
        view is AbsListView || view is ScrollView || view is AdapterViewAnimator || view is ScrollingView

    private fun hasVerticallyScrollableDescendant(view: View, scrollDirection: Int): Boolean {
        if (view.visibility != VISIBLE) return false
        if (view !== this && isScrollableVerticalContainer(view) && view.canScrollVertically(scrollDirection)) {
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

    private fun hasVerticallyScrollableDescendantAt(
        view: View,
        xInView: Float,
        yInView: Float,
        scrollDirection: Int
    ): Boolean {
        if (view.visibility != VISIBLE) return false
        if (view !== this && isScrollableVerticalContainer(view) && view.canScrollVertically(scrollDirection)) {
            return true
        }
        if (view is ViewGroup) {
            val sx = xInView + view.scrollX
            val sy = yInView + view.scrollY
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                if (child.visibility != VISIBLE) continue
                val left = child.left + child.translationX
                val top = child.top + child.translationY
                val right = child.right + child.translationX
                val bottom = child.bottom + child.translationY
                if (sx >= left && sx <= right && sy >= top && sy <= bottom) {
                    if (hasVerticallyScrollableDescendantAt(child, sx - left, sy - top, scrollDirection)) {
                        return true
                    }
                }
            }
        }
        return false
    }
}
