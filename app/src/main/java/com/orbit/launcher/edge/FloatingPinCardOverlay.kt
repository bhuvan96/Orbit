package com.orbit.launcher.edge

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.method.ScrollingMovementMethod
import android.view.ContextThemeWrapper
import android.view.GestureDetector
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
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.color.DynamicColors
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import kotlin.math.abs
import kotlin.math.roundToInt

internal class FloatingPinCardRootView(context: Context) : FrameLayout(context)

/**
 * Floating "Pin-Over-Any-App" Reference Card (WindowManager overlay).
 *
 * Supports pinning text clips/notes or a recent screenshot thumbnail above any app:
 * - Drag anywhere to reposition; swipe past screen edge to dismiss.
 * - Double-tap card or tap collapse button to shrink to a compact 44dp edge dot;
 *   tap dot to re-expand.
 * - Automatically hides while keyguard is locked or screen is off.
 */
class FloatingPinCardOverlay(
    context: Context,
    private val onDismissed: () -> Unit
) {
    sealed class PinContent {
        data class TextPin(val title: String, val text: String) : PinContent()
        data class ImagePin(val title: String, val bitmap: Bitmap) : PinContent()
    }

    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(WindowManager::class.java)

    private var rootView: FloatingPinCardRootView? = null
    private var expandedCard: LinearLayout? = null
    private var collapsedDot: FrameLayout? = null
    private var imageViewRef: ImageView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var ownedBitmap: Bitmap? = null

    private var isAttached = false
    private var isCollapsed = false
    private var isImageExpanded = false
    private var privacyHidden = false
    private var dragFrameScheduled = false
    private var dragFrameCallback: android.view.Choreographer.FrameCallback? = null
    private var screenW = 1080
    private var screenH = 2400
    private var topInset = 0
    private var bottomInset = 0

    private fun clearPendingDragFrame() {
        dragFrameCallback?.let { android.view.Choreographer.getInstance().removeFrameCallback(it) }
        dragFrameCallback = null
        dragFrameScheduled = false
    }

    private fun scheduleDragLayoutUpdate(root: View, lp: WindowManager.LayoutParams) {
        if (dragFrameScheduled) return
        dragFrameScheduled = true
        val cb = android.view.Choreographer.FrameCallback {
            dragFrameScheduled = false
            dragFrameCallback = null
            if (isAttached && rootView === root) {
                runCatching { windowManager?.updateViewLayout(root, lp) }
            }
        }
        dragFrameCallback = cb
        android.view.Choreographer.getInstance().postFrameCallback(cb)
    }

    val isShowing: Boolean get() = isAttached

    fun isImagePin(): Boolean = ownedBitmap != null

    @SuppressLint("ClickableViewAccessibility")
    fun show(
        content: PinContent,
        side: EdgeSide,
        initialPrivacyHidden: Boolean = false
    ): Boolean {
        dismiss(immediate = true)
        if (!Settings.canDrawOverlays(appContext) || windowManager == null) return false

        val themedCtx = DynamicColors.wrapContextIfAvailable(
            ContextThemeWrapper(appContext, R.style.Theme_Orbit_Settings)
        )
        val palette = OrbitTheme.resolve(themedCtx)
        val density = themedCtx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        refreshScreenBounds(dp(32))
        val blurSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)

        val root = FloatingPinCardRootView(themedCtx)
        val cardWidthPx = dp(236).coerceAtMost((screenW - dp(32)).coerceAtLeast(dp(200)))

        val card = buildExpandedCard(
            ctx = themedCtx,
            palette = palette,
            content = content,
            blurSupported = blurSupported,
            dp = ::dp
        )
        val dot = buildCollapsedDot(
            ctx = themedCtx,
            palette = palette,
            blurSupported = blurSupported,
            dp = ::dp
        ).apply {
            visibility = View.GONE
        }

        root.addView(
            card,
            FrameLayout.LayoutParams(cardWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        )
        root.addView(
            dot,
            FrameLayout.LayoutParams(dp(44), dp(44))
        )

        val initialX = if (side == EdgeSide.RIGHT) {
            (screenW - cardWidthPx - dp(12)).coerceAtLeast(dp(12))
        } else {
            dp(12)
        }
        val initialY = (topInset + dp(56)).coerceIn(topInset, (screenH - bottomInset - dp(140)).coerceAtLeast(topInset))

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

        installGestures(root, card, dot, content, lp, ::dp)

        privacyHidden = initialPrivacyHidden
        root.visibility = if (privacyHidden) View.GONE else View.VISIBLE

        val added = runCatching {
            windowManager.addView(root, lp)
            true
        }.getOrDefault(false)
        if (!added) {
            if (content is PinContent.ImagePin && !content.bitmap.isRecycled) {
                content.bitmap.recycle()
            }
            return false
        }

        rootView = root
        expandedCard = card
        collapsedDot = dot
        layoutParams = lp
        ownedBitmap = (content as? PinContent.ImagePin)?.bitmap
        isAttached = true
        isCollapsed = false
        isImageExpanded = false

        card.alpha = 0f
        card.scaleX = 0.92f
        card.scaleY = 0.92f
        card.animate().alpha(0.95f).scaleX(1f).scaleY(1f).setDuration(160L).start()
        return true
    }

    fun setPrivacyHidden(hidden: Boolean) {
        if (!isAttached || privacyHidden == hidden) return
        privacyHidden = hidden
        rootView?.visibility = if (hidden) View.GONE else View.VISIBLE
    }

    fun dismiss(immediate: Boolean = false) {
        if (!isAttached) return
        val root = rootView
        val imgView = imageViewRef
        val bmp = ownedBitmap
        rootView = null
        expandedCard = null
        collapsedDot = null
        imageViewRef = null
        layoutParams = null
        ownedBitmap = null
        isAttached = false
        clearPendingDragFrame()

        if (imgView != null) {
            imgView.setImageDrawable(null)
        }
        if (root != null) {
            var cleaned = false
            val cleanup = Runnable {
                if (cleaned) return@Runnable
                cleaned = true
                runCatching { windowManager?.removeViewImmediate(root) }
                if (bmp != null && !bmp.isRecycled) {
                    bmp.recycle()
                }
            }
            if (immediate) {
                root.animate().cancel()
                cleanup.run()
            } else {
                root.animate().cancel()
                root.animate()
                    .alpha(0f)
                    .scaleX(0.9f)
                    .scaleY(0.9f)
                    .setDuration(120L)
                    .setListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            cleanup.run()
                        }

                        override fun onAnimationCancel(animation: android.animation.Animator) {
                            cleanup.run()
                        }
                    })
                    .start()
                onDismissed()
                return
            }
        } else if (bmp != null && !bmp.isRecycled) {
            bmp.recycle()
        }
        onDismissed()
    }

    private fun buildExpandedCard(
        ctx: Context,
        palette: OrbitPalette,
        content: PinContent,
        blurSupported: Boolean,
        dp: (Int) -> Int
    ): LinearLayout {
        val titleText = when (content) {
            is PinContent.TextPin -> content.title
            is PinContent.ImagePin -> content.title
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            alpha = 0.95f
            elevation = dp(12).toFloat()
            setPadding(dp(11), dp(8), dp(9), dp(10))
            background = OrbitUi.frostedPanelDrawable(
                palette = palette,
                radiusPx = dp(20).toFloat(),
                strokePx = dp(1),
                elevated = true,
                blurActive = blurSupported
            )
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_pin))
            setColorFilter(palette.primary)
        }, LinearLayout.LayoutParams(dp(14), dp(14)).apply {
            marginEnd = dp(5)
        })
        headerRow.addView(TextView(ctx).apply {
            text = titleText
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.primary)
            maxLines = 1
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        if (content is PinContent.TextPin) {
            headerRow.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_copy))
                setColorFilter(palette.onSurfaceVariant)
                contentDescription = context.getString(R.string.ws_copy_pinned_text)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(5), dp(5), dp(5), dp(5))
                background = OrbitUi.rippleCard(0x00000000, dp(10).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    appContext.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Pinned Reference", content.text))
                    Toast.makeText(appContext, R.string.ws_copied_pinned_text, Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(dp(26), dp(26)))
        }

        headerRow.addView(TextView(ctx).apply {
            text = "–"
            textSize = 14f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
            contentDescription = context.getString(R.string.ws_collapse_pin_card)
            background = OrbitUi.rippleCard(0x00000000, dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                setCollapsed(true, dp)
            }
        }, LinearLayout.LayoutParams(dp(26), dp(26)).apply {
            marginStart = dp(2)
        })

        headerRow.addView(ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_close))
            setColorFilter(palette.onSurfaceVariant)
            contentDescription = context.getString(R.string.ws_dismiss_pin_card)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = OrbitUi.rippleCard(0x00000000, dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                dismiss(immediate = false)
            }
        }, LinearLayout.LayoutParams(dp(26), dp(26)).apply {
            marginStart = dp(2)
        })

        card.addView(
            headerRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        )

        when (content) {
            is PinContent.TextPin -> {
                card.addView(TextView(ctx).apply {
                    text = content.text
                    textSize = 13.5f
                    maxLines = 6
                    isVerticalScrollBarEnabled = true
                    movementMethod = ScrollingMovementMethod()
                    setTextColor(palette.onSurface)
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ))
            }
            is PinContent.ImagePin -> {
                val img = ImageView(ctx).apply {
                    setImageBitmap(content.bitmap)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    adjustViewBounds = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dp(12).toFloat())
                        }
                    }
                    clipToOutline = true
                }
                imageViewRef = img
                card.addView(
                    img,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(168)
                    )
                )
            }
        }
        return card
    }

    private fun buildCollapsedDot(
        ctx: Context,
        palette: OrbitPalette,
        blurSupported: Boolean,
        dp: (Int) -> Int
    ): FrameLayout {
        val dot = FrameLayout(ctx).apply {
            elevation = dp(10).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    if (blurSupported) {
                        (0xD8 shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
                    } else {
                        palette.surfaceContainerHigh
                    }
                )
                setStroke(dp(1), palette.primary)
            }
        }
        dot.addView(
            ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_pin))
                setColorFilter(palette.primary)
                contentDescription = context.getString(R.string.ws_expand_pinned_card)
            },
            FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
        )
        return dot
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installGestures(
        root: FloatingPinCardRootView,
        card: LinearLayout,
        dot: FrameLayout,
        content: PinContent,
        lp: WindowManager.LayoutParams,
        dp: (Int) -> Int
    ) {
        val touchSlop = ViewConfiguration.get(root.context).scaledTouchSlop.toFloat()
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        val detector = GestureDetector(
            root.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (!isCollapsed) {
                        OrbitUi.haptic(root, HapticPreset.TICK)
                        setCollapsed(true, dp)
                        return true
                    }
                    return false
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (isCollapsed) {
                        OrbitUi.haptic(root, HapticPreset.TICK)
                        setCollapsed(false, dp)
                        return true
                    }
                    if (content is PinContent.ImagePin) {
                        val img = imageViewRef ?: return false
                        isImageExpanded = !isImageExpanded
                        val targetH = dp(if (isImageExpanded) 296 else 168)
                        img.layoutParams = img.layoutParams.apply { height = targetH }
                        img.requestLayout()
                        return true
                    }
                    return false
                }
            }
        )

        root.setOnTouchListener { _, ev ->
            detector.onTouchEvent(ev)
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
                        val activeW = (if (isCollapsed) dot.width else card.width).coerceAtLeast(dp(44))
                        val activeH = (if (isCollapsed) dot.height else card.height).coerceAtLeast(dp(44))
                        lp.x = (startX + dx.roundToInt()).coerceIn(-activeW, screenW)
                        lp.y = (startY + dy.roundToInt()).coerceIn(
                            topInset,
                            (screenH - bottomInset - activeH).coerceAtLeast(topInset)
                        )
                        scheduleDragLayoutUpdate(root, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    clearPendingDragFrame()
                    if (dragging) {
                        val activeW = (if (isCollapsed) dot.width else card.width).coerceAtLeast(dp(44))
                        val dismissLeft = lp.x < -(activeW * 0.35f)
                        val dismissRight = lp.x > screenW - (activeW * 0.65f)
                        if (dismissLeft || dismissRight) {
                            OrbitUi.haptic(root, HapticPreset.TICK)
                            dismiss(immediate = false)
                        } else if (isCollapsed) {
                            val center = lp.x + activeW / 2
                            lp.x = if (center < screenW / 2) dp(10) else screenW - activeW - dp(10)
                            runCatching { windowManager?.updateViewLayout(root, lp) }
                        } else {
                            lp.x = lp.x.coerceIn(dp(8), (screenW - activeW - dp(8)).coerceAtLeast(dp(8)))
                            runCatching { windowManager?.updateViewLayout(root, lp) }
                        }
                    }
                    dragging = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    clearPendingDragFrame()
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun setCollapsed(collapsed: Boolean, dp: (Int) -> Int) {
        val root = rootView ?: return
        val card = expandedCard ?: return
        val dot = collapsedDot ?: return
        val lp = layoutParams ?: return
        isCollapsed = collapsed
        refreshScreenBounds(dp(32))

        if (collapsed) {
            val wasRight = (lp.x + card.width / 2) >= screenW / 2
            card.visibility = View.GONE
            dot.visibility = View.VISIBLE
            lp.x = if (wasRight) screenW - dp(44) - dp(10) else dp(10)
            lp.y = lp.y.coerceIn(topInset, (screenH - bottomInset - dp(44)).coerceAtLeast(topInset))
        } else {
            val cardW = dp(236).coerceAtMost((screenW - dp(32)).coerceAtLeast(dp(200)))
            val wasRight = lp.x >= screenW / 2
            dot.visibility = View.GONE
            card.visibility = View.VISIBLE
            lp.x = if (wasRight) (screenW - cardW - dp(12)).coerceAtLeast(dp(12)) else dp(12)
            lp.y = lp.y.coerceIn(topInset, (screenH - bottomInset - dp(160)).coerceAtLeast(topInset))
        }
        runCatching { windowManager?.updateViewLayout(root, lp) }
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
