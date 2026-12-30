package com.orbit.launcher.core

import android.app.Activity
import android.graphics.RenderEffect
import android.graphics.Shader
import android.view.View
import android.view.WindowManager
import java.util.function.Consumer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure JVM-testable blur curves and quantization rules shared between intra-window GPU RenderEffect
 * (workspace icons/widgets/dock) and cross-window SurfaceFlinger wallpaper blur so both layers
 * match visually at every screen density without flooding WindowManager IPCs.
 */
object BlurCurveMath {
    private const val WORKSPACE_RADIUS_DP = 13f
    private const val MIN_WORKSPACE_RADIUS_PX = 28f
    private const val MAX_WORKSPACE_RADIUS_PX = 40f
    private const val WORKSPACE_STEP_PX = 1.5f

    private const val WINDOW_BLUR_DP = 36f
    private const val MIN_WINDOW_BLUR_PX = 88
    private const val MAX_WINDOW_BLUR_PX = 112
    private const val WINDOW_STEP_PX = 6

    private const val MIN_WINDOW_DIM_AMOUNT = 0.02f
    private const val MAX_WINDOW_DIM_AMOUNT = 0.08f

    private const val CLEAR_THRESHOLD = 0.01f
    private const val FULL_SNAP_THRESHOLD = 0.99f

    fun maxWorkspaceRadiusPx(density: Float): Float =
        (WORKSPACE_RADIUS_DP * density.coerceAtLeast(1f)).coerceIn(MIN_WORKSPACE_RADIUS_PX, MAX_WORKSPACE_RADIUS_PX)

    fun maxWindowBlurPx(density: Float): Int =
        (WINDOW_BLUR_DP * density.coerceAtLeast(1f)).roundToInt().coerceIn(MIN_WINDOW_BLUR_PX, MAX_WINDOW_BLUR_PX)

    fun computeWorkspaceRadiusPx(progress: Float, density: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        if (p <= CLEAR_THRESHOLD) return 0f
        val maxR = maxWorkspaceRadiusPx(density)
        return if (p >= FULL_SNAP_THRESHOLD) maxR else p * maxR
    }

    fun computeWindowBlurPx(progress: Float, density: Float): Int {
        val p = progress.coerceIn(0f, 1f)
        if (p <= CLEAR_THRESHOLD) return 0
        val maxW = maxWindowBlurPx(density)
        return if (p >= FULL_SNAP_THRESHOLD) maxW else (p * maxW).roundToInt().coerceIn(1, maxW)
    }

    /**
     * Subtle non-zero window dim amount paired with FLAG_BLUR_BEHIND so Android's Dimmer /
     * SurfaceFlinger always keeps the behind-window blur layer visible over the system wallpaper
     * (when FLAG_DIM_BEHIND is omitted on a wallpaper-backed launcher with backgroundDimEnabled=false,
     * dimAmount resolves to 0f and SurfaceFlinger/SmoothDimmer can skip blurring the wallpaper).
     */
    fun computeWindowDimAmount(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        if (p <= CLEAR_THRESHOLD) return 0f
        if (p >= FULL_SNAP_THRESHOLD) return MAX_WINDOW_DIM_AMOUNT
        return (MIN_WINDOW_DIM_AMOUNT + (MAX_WINDOW_DIM_AMOUNT - MIN_WINDOW_DIM_AMOUNT) * p)
            .coerceIn(MIN_WINDOW_DIM_AMOUNT, MAX_WINDOW_DIM_AMOUNT)
    }

    fun shouldUpdateWorkspaceRadius(lastRadius: Float, nextRadius: Float, maxRadius: Float): Boolean {
        if (lastRadius < 0f) return true
        if (nextRadius <= 0f) return lastRadius != 0f
        if (lastRadius <= 0f) return true
        if (nextRadius >= maxRadius - 0.1f && lastRadius < maxRadius) return true
        return abs(nextRadius - lastRadius) >= WORKSPACE_STEP_PX
    }

    fun shouldUpdateWindowBlur(lastBlurPx: Int, nextBlurPx: Int, maxBlurPx: Int): Boolean {
        if (lastBlurPx < 0) return true
        if (nextBlurPx == 0) return lastBlurPx != 0
        if (lastBlurPx == 0) return true
        if (nextBlurPx == maxBlurPx && lastBlurPx != maxBlurPx) return true
        return abs(nextBlurPx - lastBlurPx) >= WINDOW_STEP_PX
    }

    /**
     * Pure-Kotlin decision for whether hardware blur (RenderEffect + FLAG_BLUR_BEHIND)
     * should run based on user [BlurStyle], legacy [blurEnabled] switch, OS capability,
     * and [BlurCapabilityTier] from [OemCompatProfile].
     */
    fun resolveHardwareBlurAllowed(
        style: BlurStyle,
        blurEnabled: Boolean,
        crossWindowBlurAvailable: Boolean,
        oemTier: BlurCapabilityTier
    ): Boolean {
        if (!blurEnabled || !crossWindowBlurAvailable) return false
        return when (style) {
            BlurStyle.AUTO -> oemTier == BlurCapabilityTier.FULL_HARDWARE_BLUR
            BlurStyle.HARDWARE -> true
            BlurStyle.FROSTED_SCRIM,
            BlurStyle.SOLID -> false
        }
    }
}

/**
 * Hardware blur engine for Pixel overlays.
 * Synchronizes density-matched GPU RenderEffect blur on workspace views with a single
 * SurfaceFlinger cross-window wallpaper blur pass (FLAG_BLUR_BEHIND + subtle FLAG_DIM_BEHIND)
 * so both workspace icons and the underlying system wallpaper blur together smoothly.
 *
 * When the OS disables cross-window blur (e.g., Battery Saver or Developer Options), both
 * wallpaper blur and isolated workspace RenderEffect blur stand down together so overlays
 * never show blurry icons over a razor-sharp wallpaper.
 */
class BlurEngine(
    private val activity: Activity,
    private vararg val workspaceTargets: View
) {
    private val windowManager: WindowManager? = activity.getSystemService(WindowManager::class.java)
    private val oemHardwareBlurEligible: Boolean = OemCompatProfile.current(activity).oemHardwareBlurEligible
    private var lastRadius = 0f
    private var lastWindowBlurPx = 0
    private var lastNotifiedProgress = 0f
    private var desiredProgress = 0f
    private var enabled = true
    private var blurStyle: BlurStyle = BlurStyle.AUTO
    private var crossWindowBlurAvailable: Boolean = queryCrossWindowBlurEnabled()
    private var blurFlagApplied = false
    private var listenerRegistered = false
    private var progressListener: ((Float) -> Unit)? = null
    private var availabilityListener: ((Boolean) -> Unit)? = null

    private val crossWindowBlurListener = Consumer<Boolean> { available ->
        updateCrossWindowBlurAvailability(available)
    }

    val isEffectiveBlurActive: Boolean
        get() = BlurCurveMath.resolveHardwareBlurAllowed(
            style = blurStyle,
            blurEnabled = enabled,
            crossWindowBlurAvailable = crossWindowBlurAvailable,
            oemTier = if (oemHardwareBlurEligible) {
                BlurCapabilityTier.FULL_HARDWARE_BLUR
            } else {
                BlurCapabilityTier.FROSTED_SCRIM_ONLY
            }
        )

    fun attach() {
        if (listenerRegistered) return
        val wm = windowManager ?: return
        runCatching {
            wm.addCrossWindowBlurEnabledListener(activity.mainExecutor, crossWindowBlurListener)
            listenerRegistered = true
        }
        updateCrossWindowBlurAvailability(queryCrossWindowBlurEnabled())
    }

    fun destroy() {
        if (listenerRegistered) {
            listenerRegistered = false
            runCatching { windowManager?.removeCrossWindowBlurEnabledListener(crossWindowBlurListener) }
        }
        clear()
    }

    fun setProgressListener(listener: ((Float) -> Unit)?) {
        progressListener = listener
    }

    fun setAvailabilityListener(listener: ((Boolean) -> Unit)?) {
        availabilityListener = listener
    }

    /**
     * Updates user blur preference. Returns true if [isEffectiveBlurActive] changed and
     * [availabilityListener] was notified.
     */
    fun setEnabled(enabled: Boolean): Boolean {
        return setBlurConfig(enabled = enabled, style = blurStyle)
    }

    fun setBlurConfig(enabled: Boolean, style: BlurStyle): Boolean {
        if (this.enabled == enabled && this.blurStyle == style) return false
        val prevEffective = isEffectiveBlurActive
        this.enabled = enabled
        this.blurStyle = style
        val effectiveChanged = prevEffective != isEffectiveBlurActive
        if (effectiveChanged) {
            availabilityListener?.invoke(isEffectiveBlurActive)
        }
        if (!isEffectiveBlurActive) {
            clearHardwareEffects(resetDesired = false)
        } else if (desiredProgress > 0.01f) {
            applyProgressInternal(desiredProgress, force = true)
        }
        return effectiveChanged
    }

    fun setProgress(progress: Float) {
        val clamped = progress.coerceIn(0f, 1f)
        desiredProgress = clamped
        if (!enabled || clamped <= 0.01f) {
            clear(resetDesired = clamped <= 0.01f)
            return
        }
        applyProgressInternal(clamped, force = false)
    }

    /**
     * Re-applies hardware blur after lifecycle resume if an overlay remained open.
     */
    fun resync(activeProgress: Float) {
        updateCrossWindowBlurAvailability(queryCrossWindowBlurEnabled())
        val clamped = activeProgress.coerceIn(0f, 1f)
        desiredProgress = clamped
        if (!enabled || clamped <= 0.01f) {
            clear(resetDesired = true)
            return
        }
        applyProgressInternal(clamped, force = true)
    }

    private fun updateCrossWindowBlurAvailability(available: Boolean) {
        if (crossWindowBlurAvailable == available) return
        val prevEffective = isEffectiveBlurActive
        crossWindowBlurAvailable = available
        if (prevEffective != isEffectiveBlurActive) {
            availabilityListener?.invoke(isEffectiveBlurActive)
        }
        if (!available) {
            clearHardwareEffects(resetDesired = false)
        } else if (desiredProgress > 0.01f && enabled) {
            applyProgressInternal(desiredProgress, force = true)
        }
    }

    fun clear() {
        clear(resetDesired = true)
    }

    private fun clear(resetDesired: Boolean) {
        if (resetDesired) {
            desiredProgress = 0f
        }
        if (lastNotifiedProgress != 0f) {
            lastNotifiedProgress = 0f
            progressListener?.invoke(0f)
        }
        clearHardwareEffects(resetDesired = resetDesired)
    }

    private fun applyProgressInternal(clamped: Float, force: Boolean) {
        if (clamped != lastNotifiedProgress) {
            lastNotifiedProgress = clamped
            progressListener?.invoke(clamped)
        }

        if (!isEffectiveBlurActive) {
            clearHardwareEffects(resetDesired = false)
            return
        }

        val density = activity.resources.displayMetrics.density
        val maxWorkspaceR = BlurCurveMath.maxWorkspaceRadiusPx(density)
        val nextRadius = BlurCurveMath.computeWorkspaceRadiusPx(clamped, density)
        if (force || BlurCurveMath.shouldUpdateWorkspaceRadius(lastRadius, nextRadius, maxWorkspaceR)) {
            lastRadius = nextRadius
            val effect = if (nextRadius > 0f) {
                RenderEffect.createBlurEffect(nextRadius, nextRadius, Shader.TileMode.CLAMP)
            } else {
                null
            }
            workspaceTargets.forEach { it.setRenderEffect(effect) }
        }

        val maxWinBlur = BlurCurveMath.maxWindowBlurPx(density)
        val nextWinBlur = BlurCurveMath.computeWindowBlurPx(clamped, density)
        if (force || BlurCurveMath.shouldUpdateWindowBlur(lastWindowBlurPx, nextWinBlur, maxWinBlur)) {
            val nextDimAmount = BlurCurveMath.computeWindowDimAmount(clamped)
            applyWindowBlurRadius(nextWinBlur, nextDimAmount)
        }
    }

    private fun applyWindowBlurRadius(winBlurPx: Int, dimAmount: Float) {
        lastWindowBlurPx = winBlurPx
        if (winBlurPx > 0) {
            runCatching {
                val window = activity.window
                val requiredFlags =
                    WindowManager.LayoutParams.FLAG_BLUR_BEHIND or
                        WindowManager.LayoutParams.FLAG_DIM_BEHIND
                val current = window.attributes
                val needsFlags = (current.flags and requiredFlags) != requiredFlags
                if (needsFlags || current.blurBehindRadius != winBlurPx || abs(current.dimAmount - dimAmount) >= 0.005f) {
                    val lp = WindowManager.LayoutParams().apply { copyFrom(current) }
                    lp.flags = lp.flags or requiredFlags
                    lp.blurBehindRadius = winBlurPx
                    lp.dimAmount = dimAmount
                    window.attributes = lp
                }
                blurFlagApplied = true
            }
        } else if (blurFlagApplied) {
            runCatching {
                val window = activity.window
                val clearMask =
                    WindowManager.LayoutParams.FLAG_BLUR_BEHIND or
                        WindowManager.LayoutParams.FLAG_DIM_BEHIND
                val lp = WindowManager.LayoutParams().apply { copyFrom(window.attributes) }
                lp.blurBehindRadius = 0
                lp.dimAmount = 0f
                lp.flags = lp.flags and clearMask.inv()
                window.attributes = lp
                blurFlagApplied = false
            }
        }
    }

    private fun clearHardwareEffects(resetDesired: Boolean) {
        if (resetDesired) desiredProgress = 0f
        if (lastRadius == 0f && lastWindowBlurPx == 0 && !blurFlagApplied) return
        lastRadius = 0f
        workspaceTargets.forEach { it.setRenderEffect(null) }
        applyWindowBlurRadius(0, 0f)
    }

    private fun queryCrossWindowBlurEnabled(): Boolean =
        runCatching { windowManager?.isCrossWindowBlurEnabled == true }.getOrDefault(false)
}
