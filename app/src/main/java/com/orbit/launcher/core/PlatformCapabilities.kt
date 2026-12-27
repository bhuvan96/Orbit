package com.orbit.launcher.core

import com.orbit.launcher.ui.OrbitUi
import android.app.ActivityOptions
import android.app.Notification
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Parcelable
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import android.view.WindowManager
import java.lang.reflect.Method

/**
 * Semantic haptic presets mapped to Android 14–17 Pixel tactile constants.
 */
enum class HapticPreset {
    TAP,
    TICK,
    GESTURE_START,
    GESTURE_END,
    CONFIRM,
    REJECT,
    LONG_PRESS
}

/**
 * A single colored segment in an Android 16/17 Notification.ProgressStyle Live Update.
 */
data class LiveProgressSegment(
    val length: Int,
    val color: Int? = null
)

/**
 * Normalized progress representation for Android 16–18 Live Updates & standard progress notifications.
 */
data class LiveProgressInfo(
    val progress: Int,
    val maxProgress: Int,
    val indeterminate: Boolean = false,
    val segments: List<LiveProgressSegment> = emptyList(),
    val milestonePositions: List<Float> = emptyList()
) {
    val fraction: Float
        get() = if (maxProgress > 0 && progress >= 0) {
            (progress.toFloat() / maxProgress.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    val isVisible: Boolean
        get() = indeterminate || (maxProgress > 0 && progress >= 0) || segments.isNotEmpty()
}

/**
 * Pure JVM-testable parser for Android 16–18 Notification.ProgressStyle and standard progress extras.
 */
object LiveUpdatesParser {

    private const val EXTRA_PROGRESS_SEGMENTS = "android.progressSegments"
    private const val EXTRA_PROGRESS_POINTS = "android.progressPoints"

    /**
     * Builds a validated [LiveProgressInfo] from raw primitive/segment/point inputs.
     * Safe against malformed or out-of-range notification payloads.
     */
    fun parseRaw(
        progress: Int,
        maxProgress: Int,
        indeterminate: Boolean,
        rawSegments: List<Pair<Int, Int?>> = emptyList(),
        rawPointPositions: List<Int> = emptyList()
    ): LiveProgressInfo? {
        val cleanSegments = rawSegments
            .filter { it.first > 0 }
            .take(12)
            .map { (len, color) ->
                val resolvedColor = color?.takeIf { it != Color.TRANSPARENT && it != 0 }
                LiveProgressSegment(length = len, color = resolvedColor)
            }

        val segmentSum = cleanSegments.sumOf { it.length }
        val effectiveMax = when {
            maxProgress > 0 -> maxProgress
            segmentSum > 0 -> segmentSum
            else -> 0
        }

        if (!indeterminate && effectiveMax <= 0) return null
        if (!indeterminate && progress < 0 && cleanSegments.isEmpty()) return null

        val clampedProgress = if (effectiveMax > 0) progress.coerceIn(0, effectiveMax) else 0
        val milestones = if (effectiveMax > 0) {
            rawPointPositions
                .asSequence()
                .filter { it in 0..effectiveMax }
                .map { (it.toFloat() / effectiveMax.toFloat()).coerceIn(0f, 1f) }
                .distinct()
                .sorted()
                .take(8)
                .toList()
        } else {
            emptyList()
        }

        return LiveProgressInfo(
            progress = clampedProgress,
            maxProgress = effectiveMax,
            indeterminate = indeterminate,
            segments = cleanSegments,
            milestonePositions = milestones
        )
    }

    /**
     * Extracts Android 16/17 ProgressStyle segments, milestone points, and standard EXTRA_PROGRESS
     * values from a live [Notification]. Uses read-only public getter reflection on API 36+ and
     * never mutates any static/final fields (Android 17 reflection compliance).
     */
    fun extract(notification: Notification?): LiveProgressInfo? {
        val extras = notification?.extras ?: return null
        return extractFromBundle(extras)
    }

    fun extractFromBundle(extras: Bundle?): LiveProgressInfo? {
        if (extras == null) return null
        val indeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        val hasProgress = extras.containsKey(Notification.EXTRA_PROGRESS)
        val rawProgress = if (hasProgress) extras.getInt(Notification.EXTRA_PROGRESS, -1) else -1
        val rawMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)

        val segments = ArrayList<Pair<Int, Int?>>()
        val points = ArrayList<Int>()

        if (Build.VERSION.SDK_INT >= PlatformCapabilities.API_ANDROID_16) {
            runCatching {
                val rawSegList = extras.getParcelableArrayList(EXTRA_PROGRESS_SEGMENTS, Parcelable::class.java)
                if (rawSegList != null) {
                    for (seg in rawSegList) {
                        val len = invokeIntGetter(seg, "getLength") ?: continue
                        val color = invokeIntGetter(seg, "getColor")
                        if (len > 0) segments += (len to color)
                    }
                }
            }
            runCatching {
                val rawPtList = extras.getParcelableArrayList(EXTRA_PROGRESS_POINTS, Parcelable::class.java)
                if (rawPtList != null) {
                    for (pt in rawPtList) {
                        val pos = invokeIntGetter(pt, "getPosition") ?: continue
                        if (pos >= 0) points += pos
                    }
                }
            }
        }

        return parseRaw(
            progress = rawProgress,
            maxProgress = rawMax,
            indeterminate = indeterminate,
            rawSegments = segments,
            rawPointPositions = points
        )
    }

    private fun invokeIntGetter(target: Any, methodName: String): Int? = runCatching {
        val method = target.javaClass.getMethod(methodName)
        (method.invoke(target) as? Number)?.toInt()
    }.getOrNull()
}

/**
 * Centralized Android 15 (API 35) / Android 16 (API 36) / Android 17 (API 37) / Android 18+
 * runtime capability layer. Keeps compileSdk stable while enabling flagship Pixel capabilities
 * safely with zero static-final field reflection.
 */
object PlatformCapabilities {

    const val API_ANDROID_15 = 35
    const val API_ANDROID_16 = 36
    const val API_ANDROID_17 = 37
    const val API_ANDROID_18 = 38

    /**
     * Android 16+ (API 36+) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS (= 3),
     * replacing deprecated MODE_BACKGROUND_ACTIVITY_START_ALLOWED on Android 16/17/18.
     */
    const val MODE_BAL_ALLOW_ALWAYS = 3

    val isAndroid15Plus: Boolean get() = Build.VERSION.SDK_INT >= API_ANDROID_15
    val isAndroid16Plus: Boolean get() = Build.VERSION.SDK_INT >= API_ANDROID_16
    val isAndroid17Plus: Boolean get() = Build.VERSION.SDK_INT >= API_ANDROID_17
    val isAndroid18Plus: Boolean get() = Build.VERSION.SDK_INT >= API_ANDROID_18

    /**
     * Builds sender-side ActivityOptions Bundle opting into Background Activity Launch (BAL)
     * across Android 14–18 without calling deprecated constants on API 36+.
     */
    fun createBalSenderOptionsBundle(): Bundle {
        val options = ActivityOptions.makeBasic()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val mode = if (Build.VERSION.SDK_INT >= API_ANDROID_16) {
                MODE_BAL_ALLOW_ALWAYS
            } else {
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
            options.setPendingIntentBackgroundActivityStartMode(mode)
        }
        return options.toBundle()
    }

    /**
     * Builds creator-side ActivityOptions Bundle delegating BAL privileges when creating
     * activity PendingIntents on Android 15–18 (API 35+).
     */
    fun createBalCreatorOptionsBundle(): Bundle? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return null
        val options = ActivityOptions.makeBasic()
        val mode = if (Build.VERSION.SDK_INT >= API_ANDROID_16) {
            MODE_BAL_ALLOW_ALWAYS
        } else {
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        }
        options.setPendingIntentCreatorBackgroundActivityStartMode(mode)
        return options.toBundle()
    }

    @Volatile
    private var zoomOutMethodChecked = false

    @Volatile
    private var zoomOutMethod: Method? = null

    @Volatile
    private var zoomOutPermitted = true

    fun isCrossWindowBlurSupported(context: Context): Boolean {
        val wm = context.getSystemService(WindowManager::class.java) ?: return false
        return runCatching { wm.isCrossWindowBlurEnabled }.getOrDefault(false)
    }

    /**
     * Android 15–18 Adaptive Refresh Rate (ARR): boosts the view's frame-rate category to HIGH
     * during active gestures, drags, and springs so Pixel LTPO stays locked at 120Hz.
     */
    fun requestHighRefreshRate(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            runCatching {
                view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
            }
        }
    }

    /**
     * Releases the ARR frame-rate boost back to DEFAULT so Pixel LTPO can drop to ultra-low Hz
     * at rest for zero idle battery drain.
     */
    fun clearRefreshRateHint(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            runCatching {
                view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            }
        }
    }

    /**
     * Resolves a semantic [HapticPreset] and [HapticIntensity] into the richest available
     * Android tactile constant across OEM vibration motors.
     */
    fun resolveHapticConstant(
        preset: HapticPreset,
        intensity: HapticIntensity = HapticIntensity.STANDARD
    ): Int {
        if (intensity == HapticIntensity.LIGHT) {
            return when (preset) {
                HapticPreset.LONG_PRESS -> HapticFeedbackConstants.CONTEXT_CLICK
                HapticPreset.REJECT -> HapticFeedbackConstants.CLOCK_TICK
                else -> HapticFeedbackConstants.CLOCK_TICK
            }
        }
        return when (preset) {
            HapticPreset.TAP -> HapticFeedbackConstants.CLOCK_TICK
            HapticPreset.TICK -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }
            HapticPreset.GESTURE_START -> HapticFeedbackConstants.GESTURE_START
            HapticPreset.GESTURE_END -> HapticFeedbackConstants.GESTURE_END
            HapticPreset.CONFIRM -> HapticFeedbackConstants.CONFIRM
            HapticPreset.REJECT -> HapticFeedbackConstants.REJECT
            HapticPreset.LONG_PRESS -> HapticFeedbackConstants.LONG_PRESS
        }
    }

    /**
     * Applies frosted-glass cross-window blur behind dialogs and bottom sheets
     * (Widget Picker, Audio Output, App Picker, Context menus) when blur is enabled and supported.
     */
    fun applyWindowBlurBehind(
        context: Context,
        window: Window?,
        blurRadiusPx: Int = 72,
        dimAmount: Float = 0.28f,
        enabled: Boolean = OrbitUi.blurEnabled
    ) {
        if (window == null) return
        val canBlur = enabled && isCrossWindowBlurSupported(context)
        runCatching {
            if (canBlur) {
                window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                val lp = window.attributes
                lp.flags = lp.flags or
                    WindowManager.LayoutParams.FLAG_BLUR_BEHIND or
                    WindowManager.LayoutParams.FLAG_DIM_BEHIND
                lp.blurBehindRadius = blurRadiusPx.coerceIn(0, 140)
                lp.dimAmount = dimAmount.coerceIn(0f, 0.7f)
                window.attributes = lp
            } else {
                val lp = window.attributes
                lp.blurBehindRadius = 0
                lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                window.attributes = lp
            }
        }
    }

    /**
     * Invokes WallpaperManager.setWallpaperZoomOut(IBinder, float) safely when permitted by the OS.
     * Permanently short-circuits if unavailable or restricted so there is zero repeated overhead.
     */
    fun setWallpaperZoomOutSafe(wm: WallpaperManager?, windowToken: IBinder?, zoom: Float): Boolean {
        if (wm == null || windowToken == null || !zoomOutPermitted) return false
        if (!zoomOutMethodChecked) {
            zoomOutMethodChecked = true
            zoomOutMethod = runCatching {
                WallpaperManager::class.java.getMethod(
                    "setWallpaperZoomOut",
                    IBinder::class.java,
                    Float::class.javaPrimitiveType
                )
            }.getOrNull()
        }
        val method = zoomOutMethod
        if (method == null) {
            zoomOutPermitted = false
            return false
        }
        return try {
            method.invoke(wm, windowToken, zoom.coerceIn(0f, 1f))
            true
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            if (cause is SecurityException ||
                cause is IllegalAccessException ||
                cause is NoSuchMethodException ||
                cause is UnsupportedOperationException
            ) {
                zoomOutPermitted = false
            }
            false
        }
    }
}
