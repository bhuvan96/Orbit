package com.orbit.launcher.keepactive

import com.orbit.launcher.R
import com.orbit.launcher.ui.dp
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.ui.OrbitUi
import kotlin.math.roundToInt

/**
 * Full-screen OLED pure-black (#000000) Pocket Touch-Shield overlay:
 * - Intercepts 100% of accidental fabric/leg touches while the target app stays active underneath.
 * - Drops window brightness to 1% (0.01f) + FLAG_KEEP_SCREEN_ON.
 * - Uses Proximity Sensor guard so pocket fabric cannot accidentally trigger the hold-to-unlock pill.
 * - Gently shifts the dim desk readout every 2 minutes for OLED burn-in protection.
 * - Supports brief touch-passthrough windows (~900ms) while remaining visually pure black so
 *   micro-scroll engagement pulses reach the target app underneath without flashing the screen.
 */
class PocketTouchShieldOverlay(
    private val context: Context,
    private val onUnlockRequested: () -> Unit,
    private val onStopRequested: () -> Unit
) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(WindowManager::class.java)
    private val sensorManager = appContext.getSystemService(SensorManager::class.java)
    private val proximitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: FrameLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var statusTitle: TextView? = null
    private var statusMeta: TextView? = null
    private var hintLabel: TextView? = null
    private var centerGroup: LinearLayout? = null
    private var unlockFill: View? = null
    private var unlockPill: FrameLayout? = null

    private var holdAnimator: ValueAnimator? = null
    private var burnInShiftIndex = 0
    @Volatile
    private var isCoveredInPocket = false
    @Volatile
    private var isAttached = false

    private val hideHintRunnable = Runnable {
        hintLabel?.animate()?.alpha(0f)?.setDuration(250L)?.start()
    }

    private val burnInShiftRunnable = object : Runnable {
        override fun run() {
            if (!isAttached) return
            burnInShiftIndex = (burnInShiftIndex + 1) % 3
            val dy = when (burnInShiftIndex) {
                0 -> 0f
                1 -> -appContext.dp(26).toFloat()
                else -> appContext.dp(26).toFloat()
            }
            centerGroup?.animate()?.translationY(dy)?.setDuration(600L)?.start()
            mainHandler.postDelayed(this, 120_000L)
        }
    }

    private val proximityListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            val sensor = proximitySensor ?: return
            val dist = event?.values?.firstOrNull() ?: return
            isCoveredInPocket = dist < sensor.maximumRange.coerceAtMost(5f)
            if (isCoveredInPocket) {
                cancelHoldUnlock()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    val isShowing: Boolean get() = isAttached

    fun show(session: KeepActiveSession, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (isAttached) {
            updateStatus(session, nowMs)
            return true
        }
        if (!Settings.canDrawOverlays(appContext) || windowManager == null) {
            return false
        }

        val root = ShieldRootView(appContext) {
            reassertDimWindowParams()
        }.apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
            keepScreenOn = true
            setOnClickListener {
                // Single tap does NOT unlock — protects against pocket fabric taps!
                if (isCoveredInPocket) {
                    showTempHint("Top sensor covered — uncover to unlock")
                } else {
                    showTempHint("Hold 1.5s below to unlock")
                }
            }
        }

        val group = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(appContext.dp(24), 0, appContext.dp(24), 0)
        }

        val title = TextView(appContext).apply {
            textSize = 15f
            setTextColor(0x55FFFFFF)
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        val meta = TextView(appContext).apply {
            textSize = 12f
            setTextColor(0x3DFFFFFF)
            gravity = Gravity.CENTER
            setPadding(0, appContext.dp(6), 0, 0)
        }
        val hint = TextView(appContext).apply {
            textSize = 12f
            setTextColor(0x66FFFFFF)
            gravity = Gravity.CENTER
            alpha = 0f
            setPadding(0, appContext.dp(16), 0, 0)
        }
        group.addView(title)
        group.addView(meta)
        group.addView(hint)
        root.addView(
            group,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        // Bottom deliberate Hold-to-Unlock + Stop controls
        val bottomCol = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(appContext.dp(28), 0, appContext.dp(28), appContext.dp(42))
        }

        val pill = FrameLayout(appContext).apply {
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = appContext.dp(24).toFloat()
                setColor(0x18FFFFFF)
                setStroke(appContext.dp(1), 0x33FFFFFF)
            }
        }
        val fill = View(appContext).apply {
            background = GradientDrawable().apply {
                cornerRadius = appContext.dp(24).toFloat()
                setColor(0x44FFFFFF)
            }
        }
        val unlockLabel = TextView(appContext).apply {
            text = appContext.getString(R.string.ws_hold_1_5s_to_unlock)
            textSize = 13f
            setTextColor(0x77FFFFFF)
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        pill.addView(fill, FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT))
        pill.addView(
            unlockLabel,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        pill.setOnTouchListener { _, event ->
            if (isCoveredInPocket) {
                cancelHoldUnlock()
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    showTempHint("Top sensor covered — uncover to unlock")
                }
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startHoldUnlock()
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelHoldUnlock()
                    true
                }

                else -> true
            }
        }

        val stopText = TextView(appContext).apply {
            text = appContext.getString(R.string.ws_long_press_here_to_end_session)
            textSize = 11.5f
            setTextColor(0x40FFFFFF)
            gravity = Gravity.CENTER
            setPadding(appContext.dp(16), appContext.dp(14), appContext.dp(16), appContext.dp(10))
            setOnLongClickListener {
                if (isCoveredInPocket) {
                    showTempHint("Top sensor covered — uncover to stop")
                    return@setOnLongClickListener true
                }
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                onStopRequested()
                true
            }
        }

        bottomCol.addView(pill, LinearLayout.LayoutParams(appContext.dp(220), appContext.dp(48)))
        bottomCol.addView(stopText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(
            bottomCol,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            screenBrightness = SHIELD_DIM_BRIGHTNESS
            buttonBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
            screenOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val added = runCatching {
            windowManager.addView(root, params)
            true
        }.getOrDefault(false)

        if (!added) return false

        rootView = root
        layoutParams = params
        statusTitle = title
        statusMeta = meta
        hintLabel = hint
        centerGroup = group
        unlockFill = fill
        unlockPill = pill
        isAttached = true

        if (proximitySensor != null) {
            runCatching {
                sensorManager?.registerListener(
                    proximityListener,
                    proximitySensor,
                    SensorManager.SENSOR_DELAY_NORMAL
                )
            }
        }
        updateStatus(session, nowMs)
        mainHandler.removeCallbacks(burnInShiftRunnable)
        mainHandler.postDelayed(burnInShiftRunnable, 120_000L)
        return true
    }

    fun updateStatus(session: KeepActiveSession, nowMs: Long = System.currentTimeMillis()) {
        if (!isAttached) return
        val timeText = KeepActivePolicy.formatRemainingMinutesLabel(session.remainingMs(nowMs))
        statusTitle?.text = "${session.appLabel} Active • $timeText"
        val pulseText = when {
            session.status == KeepActiveStatus.PAUSED_SWITCHED_APP -> "Paused (app switched)"
            session.status == KeepActiveStatus.PAUSED_CALL -> "Paused for call"
            session.microScrollEnabled -> "Pocket Shield ON • Pulse every ${session.pulseIntervalMinutes}m"
            else -> "Pocket Shield ON • Screen Awake"
        }
        statusMeta?.text = pulseText
    }

    /**
     * Temporarily allows touch events to pass through to the app underneath during a ~900ms
     * micro-scroll pulse while keeping the screen visually pure black (#000000).
     */
    fun setTouchPassthrough(passthrough: Boolean) {
        val root = rootView ?: return
        val params = layoutParams ?: return
        if (!isAttached) return
        val nextFlags = if (passthrough) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (nextFlags != params.flags) {
            params.flags = nextFlags
            params.screenBrightness = SHIELD_DIM_BRIGHTNESS
            params.buttonBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
            params.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            runCatching { windowManager?.updateViewLayout(root, params) }
        }
    }

    private fun reassertDimWindowParams() {
        val root = rootView ?: return
        val params = layoutParams ?: return
        if (!isAttached) return
        params.screenBrightness = SHIELD_DIM_BRIGHTNESS
        params.buttonBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
        params.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        runCatching { windowManager?.updateViewLayout(root, params) }
    }

    fun dismiss() {
        cancelHoldUnlock()
        mainHandler.removeCallbacks(hideHintRunnable)
        mainHandler.removeCallbacks(burnInShiftRunnable)
        runCatching { sensorManager?.unregisterListener(proximityListener) }
        isCoveredInPocket = false
        val root = rootView
        rootView = null
        layoutParams = null
        statusTitle = null
        statusMeta = null
        hintLabel = null
        centerGroup = null
        unlockFill = null
        unlockPill = null
        if (isAttached && root != null) {
            isAttached = false
            runCatching { windowManager?.removeViewImmediate(root) }
        } else {
            isAttached = false
        }
    }

    private fun startHoldUnlock() {
        cancelHoldUnlock()
        val pill = unlockPill ?: return
        val fill = unlockFill ?: return
        val maxW = pill.width.coerceAtLeast(appContext.dp(220))
        OrbitUi.haptic(pill, HapticPreset.TICK)
        holdAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = UNLOCK_HOLD_MS
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val frac = anim.animatedValue as Float
                fill.layoutParams = fill.layoutParams.apply {
                    width = (maxW * frac).roundToInt()
                }
                fill.requestLayout()
                if (frac >= 1f && isAttached && !isCoveredInPocket) {
                    OrbitUi.haptic(pill, HapticPreset.CONFIRM)
                    mainHandler.post { onUnlockRequested() }
                }
            }
            start()
        }
    }

    private fun cancelHoldUnlock() {
        holdAnimator?.cancel()
        holdAnimator = null
        unlockFill?.let { fill ->
            fill.layoutParams = fill.layoutParams.apply { width = 0 }
            fill.requestLayout()
        }
    }

    private fun showTempHint(msg: String) {
        val label = hintLabel ?: return
        label.text = msg
        mainHandler.removeCallbacks(hideHintRunnable)
        label.animate().alpha(1f).setDuration(150L).start()
        mainHandler.postDelayed(hideHintRunnable, 1300L)
    }


    private class ShieldRootView(
        context: Context,
        private val onConfigChangedCallback: () -> Unit
    ) : FrameLayout(context) {
        override fun onConfigurationChanged(newConfig: Configuration?) {
            super.onConfigurationChanged(newConfig)
            onConfigChangedCallback()
        }
    }

    companion object {
        private const val UNLOCK_HOLD_MS = 1500L
        private const val SHIELD_DIM_BRIGHTNESS = 0.01f
    }
}
