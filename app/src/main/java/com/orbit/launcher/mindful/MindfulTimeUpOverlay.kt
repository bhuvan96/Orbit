package com.orbit.launcher.mindful

import android.animation.ValueAnimator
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
import android.view.animation.DecelerateInterpolator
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
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import kotlin.math.roundToInt

/**
 * Full-screen frosted/blurred Mindful overlay drawn directly over the active app
 * (e.g., Instagram or a deep-linked Threads window) via TYPE_APPLICATION_OVERLAY +
 * Android 12+ hardware cross-window blur.
 *
 * Supports two intentional modes:
 * 1. [show]: "Time's Up" check-in when a timed session finishes
 *    (Close & Go Home / +5 min / +15 min / Keep using).
 * 2. [showPauseCheckIn]: "Mindful Pause" entry check-in when a Mindful app is opened via
 *    deep link (e.g. Threads from Instagram), notification, or Recents
 *    (2-second breathing bar, Stay Focused / Open 5m / Open 15m / Just once).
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
    private var breathAnimator: ValueAnimator? = null
    private var currentTargetPackage: String? = null
    private var screenOffReceiverRegistered = false
    private var foregroundObserver: ((String) -> Unit)? = null

    @Volatile
    private var isAttached = false

    @Volatile
    private var isDismissing = false

    val isShowing: Boolean get() = isAttached

    fun isShowingFor(packageName: String): Boolean = isAttached && currentTargetPackage == packageName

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
    ): Boolean = showInternal(
        packageName = packageName,
        appLabel = appLabel,
        badgeText = "MINDFUL CHECK-IN",
        titleText = "${durationMinutes}m up in $appLabel",
        subtitleText = "Take a breath — Keep using stays open until you leave $appLabel",
        primaryLabel = "Close & Go Home",
        showBreathBar = false,
        backAction = onKeepUsing,
        onPrimary = onGoHome,
        choices = listOf(
            "+5 min" to { onExtend(5) },
            "+15 min" to { onExtend(15) },
            "Keep using" to onKeepUsing
        )
    )

    fun showPauseCheckIn(
        packageName: String,
        appLabel: String,
        reason: MindfulPauseReason = MindfulPauseReason.Manual(false),
        dailyUsageSummary: String? = null,
        onStayFocused: () -> Unit,
        onOpenTimed: (Int) -> Unit,
        onOpenOnce: (() -> Unit)? = null,
        onIgnoreToday: (() -> Unit)? = null,
        onNeverAutoPause: (() -> Unit)? = null
    ): Boolean = when (reason) {
        is MindfulPauseReason.Manual -> {
            val strict = reason.strictMode
            showInternal(
                packageName = packageName,
                appLabel = appLabel,
                badgeText = "MINDFUL PAUSE",
                titleText = "Pause before $appLabel",
                subtitleText = if (strict) {
                    "Night Wind-Down is active — take a slower breath before opening."
                } else {
                    "Take a 2-second breath — is opening this intentional?"
                },
                dailyUsageSummary = dailyUsageSummary,
                primaryLabel = "Stay Focused",
                showBreathBar = true,
                breathDurationMs = if (strict) STRICT_BREATH_DURATION_MS else BREATH_DURATION_MS,
                backAction = onStayFocused,
                onPrimary = onStayFocused,
                choices = buildList {
                    add("Open 5m" to { onOpenTimed(5) })
                    add("Open 15m" to { onOpenTimed(15) })
                    if (!strict && onOpenOnce != null) {
                        add("Just once" to onOpenOnce)
                    }
                },
                footerAction = null
            )
        }
        is MindfulPauseReason.DailyLimit -> showInternal(
            packageName = packageName,
            appLabel = appLabel,
            badgeText = "DAILY LIMIT REACHED",
            titleText = "Pause before $appLabel",
            subtitleText = CompulsiveCheckDetector.formatOverLimitReason(
                spentMinutes = reason.spentMinutes,
                limitMinutes = reason.limitMinutes
            ),
            dailyUsageSummary = dailyUsageSummary,
            primaryLabel = "Stay Focused",
            showBreathBar = true,
            breathDurationMs = BREATH_DURATION_MS,
            backAction = onStayFocused,
            onPrimary = onStayFocused,
            choices = buildList {
                add("Open 5m" to { onOpenTimed(5) })
                add("Open 15m" to { onOpenTimed(15) })
                if (onIgnoreToday != null) {
                    add("Ignore today" to onIgnoreToday)
                }
            },
            footerAction = onNeverAutoPause?.let { "Never auto-pause $appLabel" to it }
        )
    }

    private fun showInternal(
        packageName: String,
        appLabel: String,
        badgeText: String,
        titleText: String,
        subtitleText: String,
        dailyUsageSummary: String? = null,
        primaryLabel: String,
        showBreathBar: Boolean,
        breathDurationMs: Long = BREATH_DURATION_MS,
        backAction: () -> Unit,
        onPrimary: () -> Unit,
        choices: List<Pair<String, () -> Unit>>,
        footerAction: Pair<String, () -> Unit>? = null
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
                    dismiss(immediate = false) { backAction() }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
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
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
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
            text = badgeText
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
            text = titleText
            textSize = 20f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }
        val subtitleView = TextView(themedCtx).apply {
            text = subtitleText
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(palette.onSurfaceVariant)
            setPadding(dp(8), dp(6), dp(8), if (showBreathBar) dp(14) else dp(20))
        }
        card.addView(titleView)
        card.addView(subtitleView)

        if (!dailyUsageSummary.isNullOrBlank()) {
            val usageBadgeView = TextView(themedCtx).apply {
                text = dailyUsageSummary
                textSize = 12f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setTextColor(palette.onPrimaryContainer)
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(palette.primaryContainer)
                }
            }
            card.addView(usageBadgeView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(12)
            })
        }

        var breathTrack: FrameLayout? = null
        var breathFill: View? = null
        if (showBreathBar) {
            val track = FrameLayout(themedCtx).apply {
                clipToOutline = true
                background = GradientDrawable().apply {
                    cornerRadius = dp(3).toFloat()
                    setColor(palette.surfaceContainerHighest)
                }
            }
            val fill = View(themedCtx).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(3).toFloat()
                    setColor(palette.primary)
                }
            }
            track.addView(fill, FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT))
            card.addView(track, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(6)
            ).apply {
                bottomMargin = dp(18)
            })
            breathTrack = track
            breathFill = fill
        }

        // Primary CTA (always enabled immediately)
        val primaryBtn = TextView(themedCtx).apply {
            text = primaryLabel
            textSize = 15f
            gravity = Gravity.CENTER
            minHeight = dp(52)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(18).toFloat(), palette)
            setTextColor(palette.onPrimaryContainer)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                dismiss(immediate = false) { onPrimary() }
            }
        }
        card.addView(primaryBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(10)
        })

        // Secondary action row
        val choiceRow = LinearLayout(themedCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val gatedButtons = ArrayList<TextView>(choices.size + 1)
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
                if (showBreathBar) {
                    isEnabled = false
                    alpha = 0.42f
                }
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    dismiss(immediate = false) { action() }
                }
            }
            gatedButtons += btn
            choiceRow.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < choices.lastIndex) marginEnd = dp(8)
            })
        }
        card.addView(choiceRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        if (footerAction != null) {
            val footerBtn = TextView(themedCtx).apply {
                text = footerAction.first
                textSize = 12.5f
                gravity = Gravity.CENTER
                minHeight = dp(48)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = OrbitUi.rippleCard(0x00000000, dp(14).toFloat(), palette)
                setTextColor(palette.primary)
                if (showBreathBar) {
                    isEnabled = false
                    alpha = 0.42f
                }
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    dismiss(immediate = false) { footerAction.second() }
                }
            }
            gatedButtons += footerBtn
            card.addView(footerBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            })
        }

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

        if (showBreathBar && breathTrack != null && breathFill != null) {
            breathAnimator?.cancel()
            var actionsUnlocked = false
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
                    if (!actionsUnlocked && frac >= 0.85f) {
                        actionsUnlocked = true
                        gatedButtons.forEach { btn ->
                            btn.isEnabled = true
                            btn.alpha = 1f
                        }
                    }
                }
                start()
            }
        }

        return true
    }

    fun dismiss(immediate: Boolean = false, afterDismiss: (() -> Unit)? = null) {
        breathAnimator?.cancel()
        breathAnimator = null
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
        breathAnimator?.cancel()
        breathAnimator = null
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
        private const val BREATH_DURATION_MS = 2_200L
        private const val STRICT_BREATH_DURATION_MS = 3_200L
    }
}
