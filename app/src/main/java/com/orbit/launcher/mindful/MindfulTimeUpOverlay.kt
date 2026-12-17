package com.orbit.launcher.mindful

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.color.DynamicColors
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import kotlin.math.roundToInt

/**
 * Full-screen frosted/blurred Mindful Time-Up overlay drawn directly over the active timed app
 * (e.g., Instagram) via TYPE_APPLICATION_OVERLAY + Android 12+ hardware cross-window blur.
 *
 * Mirrors Orbit's Mindful Pause card language and lets the user deliberately choose:
 * - Close & Go Home (primary)
 * - +5 min (starts a fresh 5-minute Mindful timer and unblurs the app)
 * - +15 min (starts a fresh 15-minute Mindful timer and unblurs the app)
 * - Keep Using (dismisses the check-in with no further timer)
 *
 * Safety & zero-drain guarantees:
 * - Zero background services, zero polling loops, zero lingering receivers.
 * - Auto-dismisses immediately on ACTION_SCREEN_OFF, hardware Back key, returning Home,
 *   or switching to a different app / incoming call.
 */
class MindfulTimeUpOverlay(context: Context) {

    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: FrameLayout? = null
    private var cardView: LinearLayout? = null
    private var currentTargetPackage: String? = null
    private var screenOffReceiverRegistered = false
    private var foregroundObserver: ((String) -> Unit)? = null

    @Volatile
    private var isAttached = false

    @Volatile
    private var isDismissing = false

    val isShowing: Boolean get() = isAttached

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                dismiss(immediate = true)
            }
        }
    }

    fun show(
        packageName: String,
        appLabel: String,
        durationMinutes: Int,
        onGoHome: () -> Unit,
        onExtend: (Int) -> Unit,
        onKeepUsing: () -> Unit
    ): Boolean {
        if (!Settings.canDrawOverlays(appContext) || windowManager == null) {
            return false
        }
        if (isAttached) {
            dismiss(immediate = true)
        }

        val themedCtx = DynamicColors.wrapContextIfAvailable(
            ContextThemeWrapper(appContext, R.style.Theme_Orbit_Settings)
        )
        val palette = OrbitTheme.resolve(themedCtx)
        val density = themedCtx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val supportsCrossWindowBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)

        val root = object : FrameLayout(themedCtx) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    dismiss(immediate = false) { onKeepUsing() }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            // Crisp translucent veil over hardware blur, or rich frosted scrim when system blurs are off
            val scrimColor = when {
                supportsCrossWindowBlur && palette.isNightMode -> 0x58080A0F
                supportsCrossWindowBlur -> 0x48EDF0F7
                palette.isNightMode -> 0xD6080A0F.toInt()
                else -> 0xD2E8ECF4.toInt()
            }
            setBackgroundColor(scrimColor)
        }

        val card = LinearLayout(themedCtx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(24), dp(22), dp(20))
            elevation = dp(18).toFloat()
            background = OrbitUi.frostedPanelDrawable(
                palette = palette,
                radiusPx = dp(28).toFloat(),
                strokePx = dp(1),
                elevated = true,
                blurActive = supportsCrossWindowBlur
            )
        }

        // App icon (with graceful fallback to timer icon)
        val appIconDrawable = runCatching {
            appContext.packageManager.getApplicationIcon(packageName)
        }.getOrNull() ?: ContextCompat.getDrawable(themedCtx, R.drawable.ic_timer)?.mutate()?.apply {
            setTint(palette.primary)
        }
        val iconView = ImageView(themedCtx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(appIconDrawable)
            contentDescription = "$appLabel icon"
        }
        card.addView(iconView, LinearLayout.LayoutParams(dp(58), dp(58)).apply {
            bottomMargin = dp(12)
        })

        // Calm status badge pill
        val badgeView = TextView(themedCtx).apply {
            text = "MINDFUL CHECK-IN"
            textSize = 11f
            letterSpacing = 0.08f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.primary)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor((0x24 shl 24) or (palette.primary and 0x00FFFFFF))
            }
        }
        card.addView(badgeView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(10)
        })

        val titleView = TextView(themedCtx).apply {
            text = "${durationMinutes}m up in $appLabel"
            textSize = 20f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }
        val subtitleView = TextView(themedCtx).apply {
            text = "Take a breath — what would you like to do?"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(palette.onSurfaceVariant)
            setPadding(dp(8), dp(6), dp(8), dp(20))
        }
        card.addView(titleView)
        card.addView(subtitleView)

        // Primary CTA: Close & Go Home
        val goHomeBtn = TextView(themedCtx).apply {
            text = "Close & Go Home"
            textSize = 15f
            gravity = Gravity.CENTER
            minHeight = dp(52)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(18).toFloat(), palette)
            setTextColor(palette.onPrimaryContainer)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                dismiss(immediate = false) { onGoHome() }
            }
        }
        card.addView(goHomeBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(10)
        })

        // Secondary action row: +5 min | +15 min | Keep using
        val choiceRow = LinearLayout(themedCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val choices = listOf(
            "+5 min" to { onExtend(5) },
            "+15 min" to { onExtend(15) },
            "Keep using" to { onKeepUsing() }
        )
        choices.forEachIndexed { idx, (label, action) ->
            val btn = TextView(themedCtx).apply {
                text = label
                textSize = 13f
                gravity = Gravity.CENTER
                minHeight = dp(48)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(8), dp(12), dp(8), dp(12))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
                setTextColor(palette.onSurfaceVariant)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    dismiss(immediate = false) { action() }
                }
            }
            choiceRow.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < choices.lastIndex) marginEnd = dp(8)
            })
        }
        card.addView(choiceRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val screenW = themedCtx.resources.displayMetrics.widthPixels
        val maxCardW = dp(440)
        val cardWidth = if (screenW > maxCardW + dp(48)) maxCardW else FrameLayout.LayoutParams.MATCH_PARENT
        root.addView(
            card,
            FrameLayout.LayoutParams(cardWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                marginStart = dp(24)
                marginEnd = dp(24)
            }
        )

        var windowFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_DIM_BEHIND
        if (supportsCrossWindowBlur) {
            windowFlags = windowFlags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            windowFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            dimAmount = if (supportsCrossWindowBlur) {
                if (palette.isNightMode) 0.28f else 0.16f
            } else {
                0.42f
            }
            if (supportsCrossWindowBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = BLUR_BEHIND_RADIUS_PX
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        // Prepare gentle entrance animation before attaching
        root.alpha = 0f
        card.scaleX = 0.88f
        card.scaleY = 0.88f

        val added = runCatching {
            windowManager.addView(root, params)
            true
        }.getOrDefault(false)
        if (!added) return false

        rootView = root
        cardView = card
        currentTargetPackage = packageName
        isAttached = true
        isDismissing = false

        registerSafetyGuards(packageName)
        root.requestFocus()

        SpringPhysics.animate(root, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY)

        return true
    }

    fun dismiss(immediate: Boolean = false, afterDismiss: (() -> Unit)? = null) {
        if (!isAttached) {
            afterDismiss?.invoke()
            return
        }
        if (isDismissing && !immediate) return
        isDismissing = true
        unregisterSafetyGuards()

        val root = rootView
        val card = cardView
        if (immediate || root == null || card == null) {
            detachNow()
            afterDismiss?.invoke()
            return
        }

        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 0.92f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 0.92f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(
            root,
            DynamicAnimation.ALPHA,
            0f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            onEnd = {
                detachNow()
                afterDismiss?.invoke()
            }
        )
    }

    private fun detachNow() {
        unregisterSafetyGuards()
        val root = rootView
        rootView = null
        cardView = null
        currentTargetPackage = null
        isAttached = false
        isDismissing = false
        if (root != null) {
            runCatching { windowManager?.removeViewImmediate(root) }
        }
    }

    private fun registerSafetyGuards(targetPkg: String) {
        if (!screenOffReceiverRegistered) {
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    screenOffReceiver,
                    IntentFilter(Intent.ACTION_SCREEN_OFF),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                screenOffReceiverRegistered = true
            }
        }
        val observer: (String) -> Unit = { fgPkg ->
            // Ignore our own overlay window package and the target app itself;
            // auto-dismiss immediately if the user switches to any other app or an incoming call appears.
            if (isAttached && fgPkg != targetPkg && fgPkg != appContext.packageName) {
                mainHandler.post { dismiss(immediate = true) }
            }
        }
        foregroundObserver = observer
        OrbitAccessibilityService.addForegroundObserver(observer)
    }

    private fun unregisterSafetyGuards() {
        if (screenOffReceiverRegistered) {
            screenOffReceiverRegistered = false
            runCatching { appContext.unregisterReceiver(screenOffReceiver) }
        }
        foregroundObserver?.let {
            OrbitAccessibilityService.removeForegroundObserver(it)
            foregroundObserver = null
        }
    }

    companion object {
        private const val BLUR_BEHIND_RADIUS_PX = 64
    }
}
