package com.orbit.launcher.core

import android.app.Activity
import android.app.WallpaperManager
import android.view.View
import kotlin.math.abs

/**
 * Pure JVM-testable math for continuous horizontal wallpaper parallax and overlay zoom-out depth.
 */
object WallpaperParallaxMath {

    /**
     * Maps ViewPager2 [position] and [positionOffset] across [totalPages] into a normalized
     * horizontal wallpaper offset in [0f, 1f]. Single-page layouts stay centered at 0.5f.
     */
    fun computeHorizontalOffset(
        position: Int,
        positionOffset: Float,
        totalPages: Int
    ): Float {
        if (totalPages <= 1) return 0.5f
        val maxSpan = (totalPages - 1).toFloat()
        val continuous = (position.toFloat() + positionOffset.coerceIn(0f, 1f)).coerceIn(0f, maxSpan)
        return (continuous / maxSpan).coerceIn(0f, 1f)
    }

    /**
     * Computes the wallpaper zoom-out factor for an active overlay progress in [0f, 1f].
     * Scales gently up to [maxZoom] so overlays gain depth without jarring background jumps.
     */
    fun computeZoomOut(
        overlayProgress: Float,
        enabled: Boolean,
        maxZoom: Float = 0.65f
    ): Float {
        if (!enabled) return 0f
        val p = overlayProgress.coerceIn(0f, 1f)
        if (p <= 0.01f) return 0f
        return (p * maxZoom).coerceIn(0f, 1f)
    }

    /**
     * Returns true when the delta between [lastValue] and [nextValue] exceeds [epsilon],
     * or when returning exactly to an endpoint (0f / 0.5f / 1f).
     */
    fun shouldDispatch(lastValue: Float, nextValue: Float, epsilon: Float = 0.0025f): Boolean {
        if (lastValue.isNaN()) return true
        if (abs(nextValue - lastValue) >= epsilon) return true
        val atEdge = nextValue == 0f || nextValue == 1f || nextValue == 0.5f
        return atEdge && nextValue != lastValue
    }
}

/**
 * Drives live wallpaper horizontal parallax across Home/Feed pages and synchronized wallpaper
 * zoom-out behind blurred overlays, resetting strictly to 0f on idle/onPause so Quickstep Recents
 * renders cleanly.
 */
class WallpaperDepthEngine(
    private val activity: Activity,
    private val anchorView: View
) {
    private val wallpaperManager: WallpaperManager? =
        runCatching { WallpaperManager.getInstance(activity.applicationContext) }.getOrNull()

    private val oemAllowsZoomOut: Boolean =
        OemCompatProfile.classifyFamily(android.os.Build.MANUFACTURER, android.os.Build.BRAND) != OemFamily.SAMSUNG

    @Volatile
    private var liveWallpaperActive: Boolean = queryLiveWallpaperActive()

    private var parallaxEnabled = true
    private var zoomEnabled = true
    private var lastOffsetX = Float.NaN
    private var lastPageCount = -1
    private var lastZoom = 0f

    private fun queryLiveWallpaperActive(): Boolean =
        runCatching { wallpaperManager?.wallpaperInfo != null }.getOrDefault(false)

    fun refreshWallpaperState() {
        liveWallpaperActive = queryLiveWallpaperActive()
        if (liveWallpaperActive) clearZoom()
    }

    fun setParallaxEnabled(enabled: Boolean) {
        if (parallaxEnabled == enabled) return
        parallaxEnabled = enabled
        if (!enabled) {
            dispatchOffset(0.5f, force = true)
        }
    }

    fun setZoomEnabled(enabled: Boolean) {
        zoomEnabled = enabled
        if (!enabled) clearZoom()
    }

    fun onPageScrolled(position: Int, positionOffset: Float, totalPages: Int) {
        if (!parallaxEnabled) return
        val safeTotal = totalPages.coerceAtLeast(1)
        if (safeTotal != lastPageCount) {
            lastPageCount = safeTotal
            val xStep = if (safeTotal > 1) 1f / (safeTotal - 1).toFloat() else 1f
            runCatching { wallpaperManager?.setWallpaperOffsetSteps(xStep, 1f) }
        }
        val nextX = WallpaperParallaxMath.computeHorizontalOffset(position, positionOffset, safeTotal)
        dispatchOffset(nextX, force = false)
    }

    fun setOverlayProgress(progress: Float) {
        val allowZoom = zoomEnabled && oemAllowsZoomOut && !liveWallpaperActive
        val targetZoom = WallpaperParallaxMath.computeZoomOut(progress, allowZoom)
        if (!WallpaperParallaxMath.shouldDispatch(lastZoom, targetZoom, epsilon = 0.008f)) return
        val token = anchorView.windowToken ?: activity.window?.decorView?.windowToken ?: return
        lastZoom = targetZoom
        PlatformCapabilities.setWallpaperZoomOutSafe(wallpaperManager, token, targetZoom)
    }

    fun clearZoom() {
        if (lastZoom == 0f) return
        lastZoom = 0f
        val token = anchorView.windowToken ?: activity.window?.decorView?.windowToken ?: return
        PlatformCapabilities.setWallpaperZoomOutSafe(wallpaperManager, token, 0f)
    }

    private fun dispatchOffset(offsetX: Float, force: Boolean) {
        if (!force && !WallpaperParallaxMath.shouldDispatch(lastOffsetX, offsetX)) return
        val token = anchorView.windowToken ?: activity.window?.decorView?.windowToken ?: return
        lastOffsetX = offsetX
        runCatching {
            wallpaperManager?.setWallpaperOffsets(token, offsetX, 0.5f)
        }
    }
}
