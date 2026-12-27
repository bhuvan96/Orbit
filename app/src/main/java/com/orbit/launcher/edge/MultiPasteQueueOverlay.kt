package com.orbit.launcher.edge

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.color.DynamicColors
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure Kotlin state machine for sequential Multi-Paste Queue.
 * Index 0 is assumed already copied when the queue starts.
 */
class MultiPasteQueueState(rawItems: List<String>) {
    private val items: List<String> = rawItems
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .take(MAX_ITEMS)
        .toList()

    private var index = 0

    val total: Int get() = items.size
    val copiedCount: Int get() = if (items.isEmpty()) 0 else (index + 1).coerceAtMost(items.size)
    val hasNext: Boolean get() = index + 1 < items.size

    fun peekNext(): String? = items.getOrNull(index + 1)

    fun advance(): String? {
        if (!hasNext) return null
        index++
        return items[index]
    }

    companion object {
        const val MAX_ITEMS = 5
    }
}

internal class MultiPastePillRootView(context: Context) : FrameLayout(context)

/**
 * Floating draggable "Next (k/N)" pill over any app for rapid sequential pasting
 * into multi-field forms, logins, and addresses.
 */
class MultiPasteQueueOverlay(
    context: Context,
    private val onDismissed: () -> Unit
) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: MultiPastePillRootView? = null
    private var pillLabelView: TextView? = null
    private var nextIconView: ImageView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var state: MultiPasteQueueState? = null

    private var isAttached = false
    private var privacyHidden = false
    private var screenW = 1080
    private var screenH = 2400
    private var topInset = 0
    private var bottomInset = 0

    private val autoDismissRunnable = Runnable {
        dismiss(immediate = false)
    }

    val isShowing: Boolean get() = isAttached

    @SuppressLint("ClickableViewAccessibility")
    fun show(
        items: List<String>,
        side: EdgeSide,
        initialPrivacyHidden: Boolean = false
    ): Boolean {
        dismiss(immediate = true)
        val queueState = MultiPasteQueueState(items)
        if (queueState.total < 2) return false
        if (!Settings.canDrawOverlays(appContext) || windowManager == null) return false

        state = queueState

        val themedCtx = DynamicColors.wrapContextIfAvailable(
            ContextThemeWrapper(appContext, R.style.Theme_Orbit_Settings)
        )
        val palette = OrbitTheme.resolve(themedCtx)
        val density = themedCtx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        refreshScreenBounds(dp(32))
        val blurSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)

        val root = MultiPastePillRootView(themedCtx)
        val pill = LinearLayout(themedCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            elevation = dp(12).toFloat()
            setPadding(dp(12), dp(8), dp(8), dp(8))
            background = OrbitUi.frostedPanelDrawable(
                palette = palette,
                radiusPx = dp(999).toFloat(),
                strokePx = dp(1),
                elevated = true,
                blurActive = blurSupported
            )
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        val label = TextView(themedCtx).apply {
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }
        pillLabelView = label

        val nextIcon = ImageView(themedCtx).apply {
            setImageDrawable(ContextCompat.getDrawable(themedCtx, R.drawable.ic_next))
            setColorFilter(palette.primary)
            contentDescription = context.getString(R.string.ws_copy_next_item)
        }
        nextIconView = nextIcon

        val closeBtn = ImageView(themedCtx).apply {
            setImageDrawable(ContextCompat.getDrawable(themedCtx, R.drawable.ic_close))
            setColorFilter(palette.onSurfaceVariant)
            contentDescription = context.getString(R.string.ws_close_queue)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = OrbitUi.rippleCard(0x00000000, dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                dismiss(immediate = true)
            }
        }

        pill.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        pill.addView(nextIcon, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
            marginStart = dp(6)
            marginEnd = dp(4)
        })
        pill.addView(closeBtn, LinearLayout.LayoutParams(dp(26), dp(26)))

        val maxPillWidth = dp(248).coerceAtMost((screenW - dp(32)).coerceAtLeast(dp(190)))
        root.addView(pill, FrameLayout.LayoutParams(maxPillWidth, FrameLayout.LayoutParams.WRAP_CONTENT))

        val initialX = if (side == EdgeSide.RIGHT) {
            (screenW - maxPillWidth - dp(12)).coerceAtLeast(dp(12))
        } else {
            dp(12)
        }
        val initialY = (topInset + dp(64)).coerceIn(topInset, (screenH - bottomInset - dp(72)).coerceAtLeast(topInset))

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        val touchSlop = ViewConfiguration.get(themedCtx).scaledTouchSlop.toFloat()
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        pill.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val pw = pill.width.coerceAtLeast(maxPillWidth)
                        val ph = pill.height.coerceAtLeast(dp(44))
                        lp.x = (startX + dx.roundToInt()).coerceIn(-pw, screenW)
                        lp.y = (startY + dy.roundToInt()).coerceIn(
                            topInset,
                            (screenH - bottomInset - ph).coerceAtLeast(topInset)
                        )
                        runCatching { windowManager.updateViewLayout(root, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        val pw = pill.width.coerceAtLeast(maxPillWidth)
                        if (lp.x < -(pw * 0.35f) || lp.x > screenW - (pw * 0.65f)) {
                            OrbitUi.haptic(v, HapticPreset.TICK)
                            dismiss(immediate = true)
                        } else {
                            lp.x = lp.x.coerceIn(dp(8), (screenW - pw - dp(8)).coerceAtLeast(dp(8)))
                            runCatching { windowManager.updateViewLayout(root, lp) }
                        }
                    } else {
                        advanceQueue(v)
                    }
                    dragging = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    true
                }
                else -> false
            }
        }

        updatePillLabel(queueState)
        privacyHidden = initialPrivacyHidden
        root.visibility = if (privacyHidden) View.GONE else View.VISIBLE

        val added = runCatching {
            windowManager.addView(root, lp)
            true
        }.getOrDefault(false)
        if (!added) return false

        rootView = root
        layoutParams = lp
        isAttached = true
        return true
    }

    fun setPrivacyHidden(hidden: Boolean) {
        if (!isAttached || privacyHidden == hidden) return
        privacyHidden = hidden
        rootView?.visibility = if (hidden) View.GONE else View.VISIBLE
    }

    fun dismiss(immediate: Boolean = false) {
        mainHandler.removeCallbacks(autoDismissRunnable)
        if (!isAttached) return
        val root = rootView
        rootView = null
        pillLabelView = null
        nextIconView = null
        layoutParams = null
        state = null
        isAttached = false

        if (root != null) {
            if (immediate) {
                runCatching { windowManager?.removeViewImmediate(root) }
            } else {
                root.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(120L).withEndAction {
                    runCatching { windowManager?.removeViewImmediate(root) }
                }.start()
                onDismissed()
                return
            }
        }
        onDismissed()
    }

    private fun advanceQueue(anchor: View) {
        val q = state ?: return
        val nextText = q.advance() ?: return
        appContext.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Queue Clip", nextText))
        OrbitUi.haptic(anchor, HapticPreset.CONFIRM)
        updatePillLabel(q)
        if (!q.hasNext) {
            nextIconView?.visibility = View.GONE
            mainHandler.removeCallbacks(autoDismissRunnable)
            mainHandler.postDelayed(autoDismissRunnable, 700L)
        }
    }

    private fun updatePillLabel(q: MultiPasteQueueState) {
        val next = q.peekNext()
        if (next != null) {
            val singleLine = next.replace('\n', ' ').trim()
            pillLabelView?.text = "Next (${q.copiedCount + 1}/${q.total}): $singleLine"
        } else {
            pillLabelView?.text = "Copied ${q.total}/${q.total} ✓"
        }
    }

    private fun refreshScreenBounds(fallbackInsetPx: Int) {
        val metrics = windowManager?.currentWindowMetrics
        if (metrics != null) {
            screenW = metrics.bounds.width()
            screenH = metrics.bounds.height()
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            topInset = insets.top
            bottomInset = insets.bottom
        } else {
            val dm = appContext.resources.displayMetrics
            screenW = dm.widthPixels
            screenH = dm.heightPixels
            topInset = fallbackInsetPx
            bottomInset = fallbackInsetPx
        }
    }
}
